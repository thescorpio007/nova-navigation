package com.nova.navigation

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Build 115: the "Nova helper". Does nothing until the person presses the button on the Internet sharing page; then, for 25 s, it looks
 * for the Bluetooth tethering switch on the Android tethering screen and taps it once. It reads no other screen and stores nothing.
 */
class NovaAccess : AccessibilityService() {
    companion object {
        @Volatile var armedUntil = 0L
        @Volatile var status = ""
        @Volatile var instance: NovaAccess? = null
        @Volatile var clicked = false

        fun enabled(c: Context): Boolean {
            val s = try { Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) } catch (_: Throwable) { null } ?: return false
            return s.contains(c.packageName + "/") && s.contains("NovaAccess")
        }

        fun arm() { armedUntil = System.currentTimeMillis() + 25000; clicked = false; status = "Waiting for the tethering screen…" }
        fun connected() = instance != null
    }

    private val h = Handler(Looper.getMainLooper())
    private val labels = listOf("Bluetooth tethering", "Bluetooth tether", "Partage de connexion Bluetooth", "Partage via Bluetooth", "تقاسم الإنترنت عبر البلوتوث", "الاتصال عبر البلوتوث", "Bluetooth-Tethering")

    override fun onServiceConnected() { instance = this }
    override fun onInterrupt() {}
    override fun onUnbind(intent: Intent?): Boolean { if (instance === this) instance = null; return super.onUnbind(intent) }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e == null || System.currentTimeMillis() > armedUntil || clicked) return
        try { attempt() } catch (t: Throwable) { status = "Helper error: ${t.javaClass.simpleName}" }
    }

    private fun findSwitch(n: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (n == null) return null
        if (n.isCheckable) return n
        if (depth == 0) return null
        for (i in 0 until n.childCount) { val r = findSwitch(n.getChild(i), depth - 1); if (r != null) return r }
        return null
    }

    private fun locate(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (l in labels) {
            val nodes = root.findAccessibilityNodeInfosByText(l)
            if (nodes.isNullOrEmpty()) continue
            for (node in nodes) {
                var cur: AccessibilityNodeInfo? = node
                var up = 0
                while (cur != null && up < 6) {
                    val sw = findSwitch(cur, 3)
                    if (sw != null) return sw
                    cur = cur.parent; up++
                }
            }
        }
        return null
    }

    private fun clickUp(n: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = n
        var up = 0
        while (cur != null && up < 5) {
            if (cur.isClickable && cur.isEnabled && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent; up++
        }
        return false
    }

    private fun attempt() {
        val root = rootInActiveWindow ?: return
        val sw = locate(root) ?: return
        if (sw.isChecked) { finish("Bluetooth tethering is already on"); return }
        if (!sw.isEnabled) { status = "The Bluetooth tethering switch is greyed out. Switch Bluetooth on first."; return }
        clicked = true
        val ok = clickUp(sw)
        if (!ok) { clicked = false; status = "Nova found the switch but Android did not accept the tap"; return }
        status = "Tapped Bluetooth tethering…"
        h.postDelayed({
            try {
                val r2 = rootInActiveWindow
                val s2 = if (r2 != null) locate(r2) else null
                if (s2 != null && s2.isChecked) finish("Bluetooth tethering is on now")
                else finish("Tapped, but the switch does not show as on. Check the screen.")
            } catch (_: Throwable) { finish("Tapped Bluetooth tethering") }
        }, 1200)
    }

    private fun finish(msg: String) {
        status = msg
        armedUntil = 0
        NovaLog.info("ACCESS", msg)
        try {
            val i = Intent(this, NetShareActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            h.postDelayed({ try { startActivity(i) } catch (_: Throwable) {} }, 600)
        } catch (_: Throwable) {}
    }
}
