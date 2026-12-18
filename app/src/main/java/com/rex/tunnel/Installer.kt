package com.rex.tunnel

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/** Internet for the app's own requests (update check, update download).
 *  The app is kept out of its own VPN, so on phones where the plain internet is blocked
 *  while the VPN runs ("Block connections without VPN", no direct route) the request goes
 *  through the tunnel instead (the app's private loopback test proxy), then straight. */
object Net {
    fun <T> fetch(url: String, ua: String, follow: Boolean = true, block: (HttpURLConnection) -> T): T {
        val tunnel = Core.state == Core.ON && Core.testProxyPort > 0
        var last: Throwable? = null
        for (route in if (tunnel) listOf("tunnel", "direct") else listOf("direct")) {
            var lp: LocalConnectProxy? = null
            try {
                val h = if (route == "tunnel") {
                    lp = LocalConnectProxy(Core.testProxyPort, Core.testProxyUser, Core.testProxyPass)
                    val p = lp.start()
                    if (p <= 0) throw Exception("no local proxy")
                    URL(url).openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", p))) as HttpURLConnection
                } else URL(url).openConnection() as HttpURLConnection
                h.connectTimeout = 10_000; h.readTimeout = 20_000
                h.instanceFollowRedirects = follow
                h.setRequestProperty("User-Agent", ua)
                try { return block(h) } finally { h.disconnect() }
            } catch (e: Throwable) { last = e } finally { lp?.stop() }
        }
        throw last ?: Exception("no internet")
    }
}

/** Update inside the app: download, install, and the downloaded file is deleted. */
object Installer {
    /** false = the phone first needs "Install unknown apps" for this app (settings opened). */
    fun allowed(a: Activity): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(a, "Allow ReX Tunnel to install updates, then tap Update again", Toast.LENGTH_LONG).show()
            try { a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName))) } catch (e: Exception) { }
            return false
        }
        return true
    }

    /** Downloads [apk] (progress 0..100, -1 = unknown size) and hands it to the installer. */
    fun run(a: Activity, apk: String, cancel: () -> Boolean, progress: (Int, Long) -> Unit, done: (String?) -> Unit) {
        Thread {
            val f = File(a.cacheDir, "update.apk")
            var err: String? = null
            try {
                Net.fetch(apk, "ReXTunnel-Updater") { h ->
                    if (h.responseCode != 200) throw Exception("HTTP " + h.responseCode)
                    val total = h.contentLengthLong
                    f.delete()
                    h.inputStream.use { inp -> f.outputStream().use { out ->
                        val b = ByteArray(65536); var got = 0L; var last = -2
                        while (true) {
                            if (cancel()) throw Exception("cancelled")
                            val n = inp.read(b); if (n < 0) break
                            out.write(b, 0, n); got += n
                            val pct = if (total > 0) (got * 100 / total).toInt() else -1
                            if (pct != last) { last = pct; val g = got; Core.main.post { progress(pct, g) } }
                        }
                        if (total > 0 && got < total) throw Exception("download cut off")
                    } }
                }
                val pi = a.packageManager.packageInstaller
                val sp = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                sp.setAppPackageName(a.packageName)
                if (Build.VERSION.SDK_INT >= 31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                val sid = pi.createSession(sp)
                pi.openSession(sid).use { s ->
                    s.openWrite("base.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out, 65536) }; s.fsync(out) }
                    val fl = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    s.commit(PendingIntent.getBroadcast(a, sid, Intent(a, Receiver::class.java), fl).intentSender)
                }
            } catch (e: Throwable) {
                err = if (e.message == "cancelled") "" else "Update failed: " + (e.message ?: "download error")
            } finally { f.delete() }   // the downloaded APK never stays on the phone
            Core.main.post { done(err) }
        }.start()
    }

    /** The installer answers here: ask the user to confirm, or say what went wrong. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    if (confirm != null) { confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); try { c.startActivity(confirm) } catch (e: Exception) { } }
                }
                PackageInstaller.STATUS_SUCCESS -> { }
                else -> if (st != PackageInstaller.STATUS_FAILURE_ABORTED)
                    Toast.makeText(c, "Update not installed" + (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.let { ": $it" } ?: ""), Toast.LENGTH_LONG).show()
            }
        }
    }
}
