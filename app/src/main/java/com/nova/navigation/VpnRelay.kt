package com.nova.navigation

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Base64
import org.json.JSONObject
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Build 115: whole-phone internet through Nova.
 * Receiving phone: NovaVpn gives a virtual network card; this object reads the packets of every app, ends the TCP connections itself
 * (a small TCP stack) and sends the data as encrypted lines "ish" (vo, vd, vc, vq, vu) over the code link to the sharing phone.
 * Sharing phone: opens the real TCP/UDP connections and sends the answers back (vk, vno, vx, vz, vr).
 * Only trusted phones, only the encrypted code link, never local-network addresses, never port 25.
 */
object VpnRelay {
    private const val SEG = 1300
    private const val MAX_FLOWS = 300
    private const val M = 0xFFFFFFFFL

    // ---------------------------------------------------------------- receiving phone (client)
    private class Seg(val seq: Long, val data: ByteArray, val fin: Boolean) {
        var at = 0L; var tries = 0
        fun end(): Long = (seq + data.size + (if (fin) 1 else 0)) and M
    }
    private class Flow(val key: String, val id: String, val srcIp: Int, val srcPort: Int, val dstIp: Int, val dstPort: Int, val prov: CarLink.Peer) {
        @Volatile var state = 0           // 0 waiting for the other phone, 1 open, 3 closed
        var iss = 0L; var rcvNxt = 0L; var sndNxt = 0L; var win = 65535
        val out = java.util.ArrayDeque<ByteArray>()
        val inflight = ArrayList<Seg>()
        var finQueued = false; var finSent = false; var finAcked = false; var appFin = false
        val born = System.currentTimeMillis(); @Volatile var last = born
    }
    private class UFlow(val srcIp: Int, val srcPort: Int, val dstIp: Int, val dstPort: Int) { @Volatile var last = 0L }

    @Volatile private var ctx: Context? = null
    @Volatile private var tunOut: FileOutputStream? = null
    @Volatile private var alive = false
    private val wlock = Any()
    private val flows = ConcurrentHashMap<String, Flow>()
    private val byId = ConcurrentHashMap<String, Flow>()
    private val uflows = ConcurrentHashMap<String, UFlow>()
    private val idc = AtomicInteger((System.currentTimeMillis() / 1000).toInt() and 0xFFFFFF)
    private var ipId = 1
    @Volatile var note = ""
    @Volatile var sent = 0L
    @Volatile var received = 0L

    fun active(): Boolean = alive
    fun flowCount(): Int = flows.size

    fun attach(c: Context, pfd: ParcelFileDescriptor) {
        ctx = c.applicationContext
        val inp = FileInputStream(pfd.fileDescriptor)
        tunOut = FileOutputStream(pfd.fileDescriptor)
        flows.clear(); byId.clear(); uflows.clear()
        sent = 0; received = 0
        alive = true
        note = "Whole-phone internet is on"
        NovaLog.info("VPN", "Whole-phone internet started")
        Thread({ readLoop(inp) }, "nova-vpn-rx").start()
        Thread({ timerLoop() }, "nova-vpn-timer").start()
    }

    fun detach() {
        if (!alive) return
        alive = false
        for (f in flows.values.toList()) closeFlow(f, true, true)
        flows.clear(); byId.clear(); uflows.clear()
        tunOut = null
        note = "Whole-phone internet is off"
        NovaLog.info("VPN", "Whole-phone internet stopped")
    }

    private fun readLoop(inp: FileInputStream) {
        val buf = ByteArray(32768)
        try {
            while (alive) {
                val n = inp.read(buf)
                if (n < 0) break
                if (n == 0) continue
                try { handle(buf, n) } catch (e: Throwable) { NovaLog.warn("VPN", "A packet was skipped: ${e.javaClass.simpleName} ${e.message}") }
            }
        } catch (e: Throwable) { if (alive) NovaLog.warn("VPN", "Reading the virtual network ended: ${e.message}") }
        if (alive) NovaVpn.stop()
    }

    private fun timerLoop() {
        while (alive) {
            try { Thread.sleep(500) } catch (_: Throwable) {}
            val now = System.currentTimeMillis()
            for (f in flows.values.toList()) {
                try {
                    if (f.state == 3) { flows.remove(f.key, f); continue }
                    if (!CarLink.isConnected(f.prov)) { closeFlow(f, false, true); continue }
                    if (f.state == 0 && now - f.born > 20000) { closeFlow(f, true, true); continue }
                    if (now - f.last > 180000) { closeFlow(f, true, true); continue }
                    var dead = false
                    synchronized(f) {
                        for (s in f.inflight) if (now - s.at > 1500) {
                            s.tries++
                            if (s.tries > 10) { dead = true; break }
                            s.at = now
                            writeTun(tcpPacket(f.dstIp, f.srcIp, f.dstPort, f.srcPort, s.seq, f.rcvNxt, if (s.fin) 0x11 else 0x18, s.data, false))
                        }
                        if (f.finAcked && (f.appFin || now - f.last > 10000)) f.state = 3
                    }
                    if (dead) closeFlow(f, true, true)
                } catch (_: Throwable) {}
            }
            for ((k, u) in uflows) if (now - u.last > 60000) uflows.remove(k)
        }
    }

    // ---- packet helpers
    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xff) shl 8) or (b[o + 1].toInt() and 0xff)
    private fun i32(b: ByteArray, o: Int) = ((b[o].toInt() and 0xff) shl 24) or ((b[o + 1].toInt() and 0xff) shl 16) or ((b[o + 2].toInt() and 0xff) shl 8) or (b[o + 3].toInt() and 0xff)
    private fun u32(b: ByteArray, o: Int): Long = i32(b, o).toLong() and M
    private fun put16(b: ByteArray, o: Int, v: Int) { b[o] = (v shr 8).toByte(); b[o + 1] = v.toByte() }
    private fun put32(b: ByteArray, o: Int, v: Int) { b[o] = (v shr 24).toByte(); b[o + 1] = (v shr 16).toByte(); b[o + 2] = (v shr 8).toByte(); b[o + 3] = v.toByte() }
    private fun ipStr(a: Int) = "${(a ushr 24) and 255}.${(a ushr 16) and 255}.${(a ushr 8) and 255}.${a and 255}"
    private fun sd(a: Long, b: Long): Int = (a - b).toInt()

    private fun csum(b: ByteArray, off: Int, len: Int, init: Long): Int {
        var s = init; var i = off; val end = off + len
        while (i + 1 < end) { s += ((b[i].toInt() and 0xff) shl 8) or (b[i + 1].toInt() and 0xff); i += 2 }
        if (i < end) s += (b[i].toInt() and 0xff) shl 8
        while ((s shr 16) != 0L) s = (s and 0xffff) + (s shr 16)
        return (s.inv() and 0xffff).toInt()
    }

    private fun ipHeader(b: ByteArray, n: Int, proto: Int, src: Int, dst: Int) {
        b[0] = 0x45; put16(b, 2, n)
        ipId = (ipId + 1) and 0xffff
        put16(b, 4, ipId); b[6] = 0x40; b[8] = 64; b[9] = proto.toByte()
        put32(b, 12, src); put32(b, 16, dst)
        put16(b, 10, csum(b, 0, 20, 0))
    }

    private fun tcpPacket(src: Int, dst: Int, sp: Int, dp: Int, seq: Long, ack: Long, flags: Int, data: ByteArray?, mss: Boolean): ByteArray {
        val dl = data?.size ?: 0
        val th = if (mss) 24 else 20
        val n = 20 + th + dl
        val b = ByteArray(n)
        val o = 20
        put16(b, o, sp); put16(b, o + 2, dp); put32(b, o + 4, seq.toInt()); put32(b, o + 8, ack.toInt())
        b[o + 12] = ((th / 4) shl 4).toByte(); b[o + 13] = flags.toByte(); put16(b, o + 14, 65535)
        if (mss) { b[o + 20] = 2; b[o + 21] = 4; put16(b, o + 22, SEG) }
        if (data != null && dl > 0) System.arraycopy(data, 0, b, o + th, dl)
        var s = 0L
        s += (src ushr 16) and 0xffff; s += src and 0xffff; s += (dst ushr 16) and 0xffff; s += dst and 0xffff; s += 6; s += (th + dl)
        put16(b, o + 16, csum(b, o, th + dl, s))
        ipHeader(b, n, 6, src, dst)
        return b
    }

    private fun udpPacket(src: Int, dst: Int, sp: Int, dp: Int, data: ByteArray): ByteArray {
        val n = 28 + data.size
        val b = ByteArray(n)
        put16(b, 20, sp); put16(b, 22, dp); put16(b, 24, 8 + data.size)
        System.arraycopy(data, 0, b, 28, data.size)
        var s = 0L
        s += (src ushr 16) and 0xffff; s += src and 0xffff; s += (dst ushr 16) and 0xffff; s += dst and 0xffff; s += 17; s += (8 + data.size)
        var c = csum(b, 20, 8 + data.size, s)
        if (c == 0) c = 0xffff
        put16(b, 26, c)
        ipHeader(b, n, 17, src, dst)
        return b
    }

    private fun writeTun(b: ByteArray) {
        try { synchronized(wlock) { tunOut?.write(b) } } catch (_: Throwable) {}
    }

    private fun handle(b: ByteArray, n: Int) {
        if (n < 20 || (b[0].toInt() shr 4) != 4) return
        val ihl = (b[0].toInt() and 15) * 4
        val total = minOf(u16(b, 2), n)
        if (ihl < 20 || total < ihl) return
        if ((u16(b, 6) and 0x3fff) != 0) return
        val proto = b[9].toInt() and 255
        val src = i32(b, 12); val dst = i32(b, 16)
        if (proto == 6) tcpIn(b, ihl, total, src, dst)
        else if (proto == 17) udpIn(b, ihl, total, src, dst)
    }

    private fun rstFor(src: Int, dst: Int, sp: Int, dp: Int, seq: Long, ack: Long, fl: Int, dl: Int) {
        if ((fl and 16) != 0) writeTun(tcpPacket(dst, src, dp, sp, ack, 0, 0x04, null, false))
        else {
            val a = (seq + dl + (if ((fl and 2) != 0) 1 else 0) + (if ((fl and 1) != 0) 1 else 0)) and M
            writeTun(tcpPacket(dst, src, dp, sp, 0, a, 0x14, null, false))
        }
    }

    private fun sendAck(f: Flow) = writeTun(tcpPacket(f.dstIp, f.srcIp, f.dstPort, f.srcPort, f.sndNxt, f.rcvNxt, 0x10, null, false))
    private fun synAck(f: Flow) = writeTun(tcpPacket(f.dstIp, f.srcIp, f.dstPort, f.srcPort, f.iss, f.rcvNxt, 0x12, null, true))

    private fun toServer(f: Flow, j: JSONObject): Boolean = CarLink.sendTo(f.prov, j)

    private fun tcpIn(b: ByteArray, ihl: Int, total: Int, src: Int, dst: Int) {
        val c = ctx ?: return
        if (total < ihl + 20) return
        val sp = u16(b, ihl); val dp = u16(b, ihl + 2)
        val seq = u32(b, ihl + 4); val ack = u32(b, ihl + 8)
        val off = ((b[ihl + 12].toInt() and 0xf0) shr 4) * 4
        val fl = b[ihl + 13].toInt() and 0xff
        val win = u16(b, ihl + 14)
        if (off < 20 || total < ihl + off) return
        val dl = total - ihl - off
        val key = "$sp>${ipStr(dst)}:$dp"
        val syn = (fl and 2) != 0; val ackF = (fl and 16) != 0; val fin = (fl and 1) != 0; val rst = (fl and 4) != 0
        if (syn && !ackF) {
            val old = flows[key]
            if (old != null && old.state != 3 && old.rcvNxt == ((seq + 1) and M)) {
                synchronized(old) { if (old.state == 1 && old.sndNxt == ((old.iss + 1) and M)) synAck(old) }
                return
            }
            if (old != null) closeFlow(old, true, false)
            val prov = NetShare.provider(c)
            if (prov == null) { note = "No linked phone can give internet now"; rstFor(src, dst, sp, dp, seq, ack, fl, dl); return }
            if (flows.size >= MAX_FLOWS) { rstFor(src, dst, sp, dp, seq, ack, fl, dl); return }
            val id = "t" + idc.incrementAndGet()
            val f = Flow(key, id, src, sp, dst, dp, prov)
            f.rcvNxt = (seq + 1) and M
            f.iss = (Math.random() * 4.0e9).toLong() and M
            flows[key] = f; byId[id] = f
            toServer(f, JSONObject().put("ish", "vo").put("id", id).put("ip", ipStr(dst)).put("port", dp))
            return
        }
        val f = flows[key]
        if (f == null || f.state == 3) { if (!rst) rstFor(src, dst, sp, dp, seq, ack, fl, dl); return }
        if (rst) { closeFlow(f, true, false); return }
        var data: ByteArray? = null
        var half = false
        synchronized(f) {
            if (f.state == 0) return
            f.last = System.currentTimeMillis()
            if (ackF) onAck(f, ack, win)
            if (dl > 0) {
                if (seq == f.rcvNxt) {
                    data = b.copyOfRange(ihl + off, ihl + off + dl)
                    f.rcvNxt = (f.rcvNxt + dl) and M
                }
                sendAck(f)
            }
            if (fin) {
                if (((seq + dl) and M) == f.rcvNxt && !f.appFin) { f.appFin = true; f.rcvNxt = (f.rcvNxt + 1) and M; half = true }
                sendAck(f)
            }
            pump(f)
        }
        val d = data
        if (d != null) {
            sent += d.size
            NetShare.account(f.prov, d.size.toLong(), 0, false)
            toServer(f, JSONObject().put("ish", "vd").put("id", f.id).put("b", Base64.encodeToString(d, Base64.NO_WRAP)))
        }
        if (half) toServer(f, JSONObject().put("ish", "vc").put("id", f.id))
    }

    private fun onAck(f: Flow, ack: Long, win: Int) {
        f.win = win
        val it = f.inflight.iterator()
        while (it.hasNext()) { val s = it.next(); if (sd(s.end(), ack) <= 0) it.remove() }
        if (f.finSent && ack == f.sndNxt) f.finAcked = true
    }

    /** Sends queued data to the app within its window. Call with the flow locked. */
    private fun pump(f: Flow) {
        if (f.state != 1) return
        var infl = 0
        for (s in f.inflight) infl += s.data.size
        val cap = maxOf(minOf(f.win, 32768), SEG)
        val now = System.currentTimeMillis()
        while (f.out.isNotEmpty() && infl < cap) {
            val d = f.out.poll() ?: break
            val seg = Seg(f.sndNxt, d, false); seg.at = now
            f.inflight.add(seg)
            f.sndNxt = (f.sndNxt + d.size) and M
            infl += d.size
            writeTun(tcpPacket(f.dstIp, f.srcIp, f.dstPort, f.srcPort, seg.seq, f.rcvNxt, 0x18, d, false))
        }
        if (f.out.isEmpty() && f.finQueued && !f.finSent) {
            val seg = Seg(f.sndNxt, ByteArray(0), true); seg.at = now
            f.inflight.add(seg)
            f.sndNxt = (f.sndNxt + 1) and M
            f.finSent = true
            writeTun(tcpPacket(f.dstIp, f.srcIp, f.dstPort, f.srcPort, seg.seq, f.rcvNxt, 0x11, null, false))
        }
    }

    private fun closeFlow(f: Flow, tellServer: Boolean, rstApp: Boolean) {
        if (f.state == 3) return
        val wasOpen = f.state
        f.state = 3
        flows.remove(f.key, f); byId.remove(f.id, f)
        if (rstApp) {
            if (wasOpen == 1) writeTun(tcpPacket(f.dstIp, f.srcIp, f.dstPort, f.srcPort, f.sndNxt, f.rcvNxt, 0x14, null, false))
            else writeTun(tcpPacket(f.dstIp, f.srcIp, f.dstPort, f.srcPort, 0, f.rcvNxt, 0x14, null, false))
        }
        if (tellServer) try { toServer(f, JSONObject().put("ish", "vq").put("id", f.id)) } catch (_: Throwable) {}
    }

    private fun udpIn(b: ByteArray, ihl: Int, total: Int, src: Int, dst: Int) {
        val c = ctx ?: return
        if (total < ihl + 8) return
        val sp = u16(b, ihl); val dp = u16(b, ihl + 2)
        val dl = minOf(u16(b, ihl + 4), total - ihl) - 8
        if (dl < 0) return
        if (dp == 443 || ((dst ushr 24) and 255) >= 224) return    // QUIC is dropped so apps use normal https; multicast and broadcast are not shared
        val prov = NetShare.provider(c) ?: return
        val id = "u$sp>${ipStr(dst)}:$dp"
        val u = uflows.getOrPut(id) { UFlow(src, sp, dst, dp) }
        u.last = System.currentTimeMillis()
        val data = b.copyOfRange(ihl + 8, ihl + 8 + dl)
        sent += dl
        NetShare.account(prov, dl.toLong(), 0, false)
        CarLink.sendTo(prov, JSONObject().put("ish", "vu").put("id", id).put("ip", ipStr(dst)).put("port", dp).put("b", Base64.encodeToString(data, Base64.NO_WRAP)))
    }

    // ---------------------------------------------------------------- lines from the other phone
    fun onLine(c: Context, j: JSONObject, p: CarLink.Peer) {
        when (j.optString("ish")) {
            "vo", "vd", "vc", "vq", "vu" -> serverSide(c, j, p)
            "vk", "vno", "vx", "vz", "vr" -> clientSide(j, p)
        }
    }

    private fun clientSide(j: JSONObject, p: CarLink.Peer) {
        val id = j.optString("id")
        when (j.optString("ish")) {
            "vk" -> byId[id]?.let { f ->
                synchronized(f) {
                    if (f.state == 0) { f.state = 1; f.sndNxt = (f.iss + 1) and M; f.last = System.currentTimeMillis(); synAck(f) }
                }
            }
            "vno" -> byId[id]?.let { f ->
                note = j.optString("why", "refused")
                NovaLog.warn("VPN", "${p.name} refused ${ipStr(f.dstIp)}:${f.dstPort}: $note")
                closeFlow(f, false, true)
            }
            "vx" -> byId[id]?.let { f ->
                val d = Base64.decode(j.optString("b"), Base64.NO_WRAP)
                received += d.size
                NetShare.account(p, 0, d.size.toLong(), false)
                synchronized(f) {
                    if (f.state == 1) {
                        f.last = System.currentTimeMillis()
                        var o = 0
                        while (o < d.size) { val e = minOf(d.size, o + SEG); f.out.add(d.copyOfRange(o, e)); o = e }
                        pump(f)
                    }
                }
            }
            "vz" -> byId[id]?.let { f -> synchronized(f) { if (f.state == 1) { f.finQueued = true; pump(f) } } }
            "vr" -> uflows[id]?.let { u ->
                val d = Base64.decode(j.optString("b"), Base64.NO_WRAP)
                received += d.size
                NetShare.account(p, 0, d.size.toLong(), false)
                u.last = System.currentTimeMillis()
                writeTun(udpPacket(u.dstIp, u.srcIp, u.dstPort, u.srcPort, d))
            }
        }
    }

    // ---------------------------------------------------------------- sharing phone (server)
    private class SConn(val s: Socket) { val q = LinkedBlockingQueue<ByteArray>() }
    private val sconns = ConcurrentHashMap<String, SConn>()
    private val sudp = ConcurrentHashMap<String, DatagramSocket>()
    private val spool = Executors.newCachedThreadPool()
    private val sched = Executors.newSingleThreadScheduledExecutor()
    @Volatile var servedFlows = 0

    private fun allowed(c: Context, p: CarLink.Peer): Boolean {
        val ph = LinkedPhones.get(c, p.addr)
        return Prefs.netShareOn(c) && Prefs.vpnServe(c) && ph != null && ph.trusted && ph.netOut && p.key != null && Room.isMember(c, p.addr) && NetShare.hasInternet(c)
    }

    private fun blocked(a: InetAddress) = a.isAnyLocalAddress || a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isMulticastAddress

    private fun serverSide(c: Context, j: JSONObject, p: CarLink.Peer) {
        val id = j.optString("id")
        val key = p.addr + "/" + id
        when (j.optString("ish")) {
            "vo" -> spool.execute { try { openConn(c, j, p, key, id) } catch (e: Throwable) { CarLink.sendTo(p, JSONObject().put("ish", "vno").put("id", id).put("why", "failed: " + e.javaClass.simpleName)) } }
            "vd" -> sconns[key]?.let { val d = Base64.decode(j.optString("b"), Base64.NO_WRAP); NetShare.account(p, 0, d.size.toLong(), true); it.q.add(d) }
            "vc" -> sconns[key]?.q?.add(ByteArray(0))
            "vq" -> sconns.remove(key)?.let { try { it.s.close() } catch (_: Throwable) {}; it.q.add(ByteArray(0)) }
            "vu" -> spool.execute { try { udpOut(c, j, p, key, id) } catch (_: Throwable) {} }
        }
    }

    private fun openConn(c: Context, j: JSONObject, p: CarLink.Peer, key: String, id: String) {
        fun no(why: String) { CarLink.sendTo(p, JSONObject().put("ish", "vno").put("id", id).put("why", why)) }
        if (!allowed(c, p)) { no("${CarLink.myDeviceName()} does not share its internet for all apps with this phone (Settings 23.8 and Linked phones)"); return }
        val port = j.optInt("port")
        val addr = try { InetAddress.getByName(j.optString("ip")) } catch (_: Throwable) { no("bad address"); return }
        if (blocked(addr) || port == 25 || port <= 0 || port > 65535) { no("Local network addresses and port 25 are not shared"); return }
        if (sconns.size >= 400) { no("Too many connections"); return }
        val s = Socket()
        try { s.tcpNoDelay = true; s.connect(InetSocketAddress(addr, port), 10000) }
        catch (e: Throwable) { try { s.close() } catch (_: Throwable) {}; no("could not connect to ${j.optString("ip")}:$port"); return }
        sconns.remove(key)?.let { try { it.s.close() } catch (_: Throwable) {}; it.q.add(ByteArray(0)) }
        val sc = SConn(s)
        sconns[key] = sc
        servedFlows++
        CarLink.sendTo(p, JSONObject().put("ish", "vk").put("id", id))
        spool.execute {
            try {
                val os = s.getOutputStream()
                while (true) {
                    val d = sc.q.take()
                    if (d.isEmpty()) { try { s.shutdownOutput() } catch (_: Throwable) {}; break }
                    os.write(d); os.flush()
                }
            } catch (_: Throwable) {}
        }
        spool.execute {
            try {
                s.soTimeout = 300000
                val ins = s.getInputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    NetShare.account(p, n.toLong(), 0, true)
                    if (!CarLink.sendTo(p, JSONObject().put("ish", "vx").put("id", id).put("b", Base64.encodeToString(buf, 0, n, Base64.NO_WRAP)))) break
                }
            } catch (_: Throwable) {}
            CarLink.sendTo(p, JSONObject().put("ish", "vz").put("id", id))
            sched.schedule(Runnable { if (sconns.remove(key, sc)) { try { s.close() } catch (_: Throwable) {}; sc.q.add(ByteArray(0)) } }, 60L, TimeUnit.SECONDS)
        }
    }

    private fun udpOut(c: Context, j: JSONObject, p: CarLink.Peer, key: String, id: String) {
        if (!allowed(c, p)) return
        val port = j.optInt("port")
        val addr = try { InetAddress.getByName(j.optString("ip")) } catch (_: Throwable) { return }
        if (blocked(addr) || port <= 0 || port > 65535) return
        val data = Base64.decode(j.optString("b"), Base64.NO_WRAP)
        NetShare.account(p, 0, data.size.toLong(), true)
        var ds = sudp[key]
        if (ds == null) {
            if (sudp.size >= 200) return
            val nd = DatagramSocket()
            nd.connect(InetSocketAddress(addr, port))
            nd.soTimeout = if (port == 53) 5000 else 60000
            sudp[key] = nd
            ds = nd
            spool.execute {
                try {
                    val buf = ByteArray(4096)
                    while (true) {
                        val pk = DatagramPacket(buf, buf.size)
                        nd.receive(pk)
                        NetShare.account(p, pk.length.toLong(), 0, true)
                        CarLink.sendTo(p, JSONObject().put("ish", "vr").put("id", id).put("b", Base64.encodeToString(buf, 0, pk.length, Base64.NO_WRAP)))
                        if (port == 53) break
                    }
                } catch (_: Throwable) {}
                sudp.remove(key, nd)
                try { nd.close() } catch (_: Throwable) {}
            }
        }
        ds.send(DatagramPacket(data, data.size))
    }
}
