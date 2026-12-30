package com.nova.navigation

import android.app.Notification
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkRequest
import android.os.Build
import okhttp3.OkHttpClient
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Build 216: small helpers so the same code also runs on Android 5 (Nova A5). On Android 8 and newer they do exactly what the old code did. */
object Compat {
    /** Notification builder: Android 8+ needs a channel id, older versions do not know it. */
    fun nb(c: Context, channel: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, channel) else Notification.Builder(c)

    /** Network callback for the default network (Android 7+), or for any internet network on older versions. */
    fun watchNet(cm: ConnectivityManager, cb: ConnectivityManager.NetworkCallback) {
        if (Build.VERSION.SDK_INT >= 24) cm.registerDefaultNetworkCallback(cb)
        else cm.registerNetworkCallback(NetworkRequest.Builder().addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb)
    }

    /** OkHttp builder. On Android 7.0 and older the phone does not know the Let's Encrypt root, so it is added here (public certificate, in res/raw). */
    fun http(): OkHttpClient.Builder {
        val b = OkHttpClient.Builder()
        if (Build.VERSION.SDK_INT < 25) {
            try {
                val app = NovaApp.instance ?: return b
                val cf = CertificateFactory.getInstance("X.509")
                val extra = app.resources.openRawResource(R.raw.isrg_root_x1).use { cf.generateCertificate(it) as X509Certificate }
                val ks = KeyStore.getInstance(KeyStore.getDefaultType()); ks.load(null, null); ks.setCertificateEntry("isrg", extra)
                val own = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); own.init(ks)
                val sys = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); sys.init(null as KeyStore?)
                val a = sys.trustManagers.filterIsInstance<X509TrustManager>().first()
                val e = own.trustManagers.filterIsInstance<X509TrustManager>().first()
                val both = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = a.checkClientTrusted(chain, authType)
                    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                        try { a.checkServerTrusted(chain, authType) } catch (_: Exception) { e.checkServerTrusted(chain, authType) }
                    }
                    override fun getAcceptedIssuers(): Array<X509Certificate> = a.acceptedIssuers + e.acceptedIssuers
                }
                val ctx = SSLContext.getInstance("TLS"); ctx.init(null, arrayOf(both), null)
                b.sslSocketFactory(ctx.socketFactory, both)
            } catch (t: Throwable) { NovaLog.warn("NET", "Old-Android certificate not added: ${t.message}") }
        }
        return b
    }

    /** The network the phone uses now (Android 6+); on Android 5 the first connected network that has internet. */
    fun activeNet(cm: ConnectivityManager): android.net.Network? {
        if (Build.VERSION.SDK_INT >= 23) return cm.activeNetwork
        @Suppress("DEPRECATION")
        for (n in cm.allNetworks) {
            val ok = try { cm.getNetworkInfo(n)?.isConnected == true && cm.getNetworkCapabilities(n)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true } catch (_: Throwable) { false }
            if (ok) return n
        }
        return null
    }
    fun canDraw(c: Context): Boolean = Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(c)
    fun ignoringBattery(c: Context): Boolean = Build.VERSION.SDK_INT < 23 || (c.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(c.packageName)
    fun canInstall(c: Context): Boolean = Build.VERSION.SDK_INT < 26 || c.packageManager.canRequestPackageInstalls()
    fun perm(c: Context, p: String): Boolean = androidx.core.content.ContextCompat.checkSelfPermission(c, p) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** PBKDF2 with HMAC-SHA256. Android 8+ has it built in; Android 5 to 7 do not, so Nova computes it itself (same result, a few seconds slower). */
    fun pbkdf2Sha256(pw: String, salt: ByteArray, iter: Int, bits: Int): ByteArray {
        if (Build.VERSION.SDK_INT >= 26) {
            val f = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            return f.generateSecret(javax.crypto.spec.PBEKeySpec(pw.toCharArray(), salt, iter, bits)).encoded
        }
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(pw.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val n = bits / 8
        val out = ByteArray(n)
        var block = 1
        var pos = 0
        while (pos < n) {
            mac.update(salt)
            mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
            var u = mac.doFinal()
            val t = u.copyOf()
            for (i in 1 until iter) {
                u = mac.doFinal(u)
                for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
            }
            val take = minOf(t.size, n - pos)
            System.arraycopy(t, 0, out, pos, take)
            pos += take
            block++
        }
        return out
    }
}
