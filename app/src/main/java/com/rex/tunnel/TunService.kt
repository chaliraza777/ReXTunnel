package com.rex.tunnel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray

/** The VPN: Android makes the TUN device, Xray reads it (its own TUN inbound) and sends everything through the config. */
class TunService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private var core: CoreController? = null
    private var helper: Helper? = null
    @Volatile private var on = false
    private val stopper = Any()

    companion object {
        const val START = "com.rex.tunnel.START"
        const val STOP = "com.rex.tunnel.STOP"
        private const val CH = "vpn"

        fun start(c: Context) {
            val i = Intent(c, TunService::class.java).setAction(START)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        fun stop(c: Context) { c.startService(Intent(c, TunService::class.java).setAction(STOP)) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { shutdown("Disconnected by user"); return START_NOT_STICKY }
        foreground("Connecting…")
        Thread { begin() }.start()
        return START_STICKY
    }

    override fun onRevoke() { shutdown("VPN permission was taken by another app") }
    override fun onDestroy() { shutdown(null); super.onDestroy() }

    private fun begin() {
        Core.env(this)
        val p = Store.selected(this)
        Core.go(Core.CONNECTING)
        val n = p?.let { Core.pinned(this, it) }
        if (n == null) { Core.log("No config selected"); shutdown(null); return }
        Core.name = n.name
        Core.quiet = false
        Core.live = Store.flag(this, "live", false)
        Core.mask = if (n.locked) listOf(n.addr, n.host, n.sni, n.ns, n.id, n.id.substringBefore(':'), n.id.substringAfter(':', ""), n.pbk, n.path, n.res.substringBeforeLast(':'))
            .filter { it.length >= 3 }.distinct().sortedByDescending { it.length } else listOf()
        n.lock?.let { lk ->
            val why = Lock.check(this, lk)
            if (why != null) { Core.log("Locked: $why"); shutdown(null); return }
            if (lk.optString("note").isNotEmpty()) Core.log("Note: " + lk.optString("note"))
            Core.quiet = lk.optBoolean("log")
        }
        if (n.locked) Core.log("Starting · " + n.name + " · locked config " + n.label)
        else Core.log("Starting · " + n.name + " · " + n.addr + ":" + n.port + " " + n.label)
        try {
            val b = Builder()
            b.setSession(n.name.ifEmpty { "ReX Tunnel" })
            b.setMtu(Core.mtu(this))
            b.addAddress("10.10.14.1", 30)
            b.addRoute("0.0.0.0", 0)
            if (Store.flag(this, "ipv6", false)) { b.addAddress("fd66:6:6::1", 126); b.addRoute("::", 0) }
            for (d in Core.dns(this)) try { b.addDnsServer(d) } catch (e: Exception) { }
            // Xray's own connections go out directly, not into the tunnel. Per-app: only some apps, or all but some.
            val mode = Store.str(this, "apps_mode", "off")
            val apps = Store.str(this, "apps", "").split(",").map { it.trim() }.filter { it.isNotEmpty() && it != packageName }
            if (mode == "only" && apps.isNotEmpty()) { for (a in apps) try { b.addAllowedApplication(a) } catch (e: Exception) { } }
            else {
                b.addDisallowedApplication(packageName)
                if (mode == "bypass") for (a in apps) try { b.addDisallowedApplication(a) } catch (e: Exception) { }
            }
            if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
            b.setConfigureIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            val fd = b.establish() ?: throw Exception("Android did not give a VPN interface")
            tun = fd
            val c = Libv2ray.newCoreController(object : CoreCallbackHandler {
                override fun startup(): Long { return 0 }
                override fun shutdown(): Long { return 0 }
                override fun onEmitStatus(p0: Long, p1: String?): Long { if (!p1.isNullOrEmpty()) Core.log(p1); return 0 }
            })
            core = c
            on = true
            var port = 0
            if (Helper.needs(n)) port = helperUp(n)
            c.startLoop(Core.config(this, n, true, port, helper?.ports?.drop(1) ?: listOf()), fd.fd)
            if (!c.isRunning) throw Exception("Xray did not start")
            Core.go(Core.ON)
            Core.log("Connected")
            if (Store.flag(this, "share", false)) {
                val ips = Core.hotspotIps()
                if (ips.isEmpty()) Core.log("Proxy tethering on: turn on the hotspot, then see Settings → Proxy tethering")
                else for (ip in ips) Core.log("Proxy tethering · HTTP " + ip + ":" + Store.str(this, "http", "10809") + " · SOCKS5 " + ip + ":" + Store.str(this, "socks", "10808"))
            }
            foreground("Connected · " + n.name)
            profId = p?.id ?: ""
            QuickTile.refresh(this)
            RexWidget.refresh(this)
            meter()
            val ms = Core.tunnelPing(this)
            Core.log(if (ms > 0) "Ping $ms ms" else "Ping test failed (the server may still work)")
            if (Helper.needs(n)) watch(n, fd)
        } catch (e: Throwable) {
            Core.log("Error: " + (e.message ?: e.javaClass.simpleName))
            shutdown(null)
        }
    }

    /** Start the local helper (a few tries) and return its SOCKS port. */
    private fun helperUp(n: Node): Int {
        var last: Exception? = null
        for (t in 1..3) {
            if (!on) throw Exception("stopped")
            try {
                val h = Helper.of(this, n) ?: throw Exception("unknown type")
                h.start()
                helper = h
                return h.port
            } catch (e: Exception) {
                last = e
                Core.log("Try $t: " + (e.message ?: e.javaClass.simpleName))
                Thread.sleep(2000)
            }
        }
        throw last ?: Exception("failed")
    }

    /** The helper drops (network change, server restart): start it again and restart Xray on the same VPN interface. */
    private fun watch(n: Node, fd: ParcelFileDescriptor) {
        Thread {
            while (on) {
                Thread.sleep(3000)
                if (!on) break
                if (helper?.alive == true) continue
                Core.log("Connection lost, reconnecting…")
                Core.go(Core.CONNECTING)
                try {
                    helper?.stop()
                    try { core?.stopLoop() } catch (e: Throwable) { }
                    val port = helperUp(n)
                    core?.startLoop(Core.config(this, n, true, port, helper?.ports?.drop(1) ?: listOf()), fd.fd)
                    Core.go(Core.ON)
                    Core.log("Reconnected")
                } catch (e: Exception) {
                    if (on) Core.log("Reconnect failed: " + (e.message ?: "") + " · trying again")
                }
            }
        }.start()
    }

    private var profId = ""
    @Volatile private var pinging = false
    private var savedBytes = 0L

    /** Every second: speed and data of this session (this app's traffic = the tunnel's traffic to the server). */
    /** Every second: speed and data of what your apps send through the config (Xray's own counters, not DNS / SSH overhead). */
    private fun meter() {
        savedBytes = 0; Core.sessRx = 0; Core.sessTx = 0
        try { core?.queryAllOutboundTrafficStats() } catch (e: Throwable) { }   // start from zero
        Thread {
            var k = 0
            while (on) {
                Thread.sleep(1000)
                if (!on) break
                var r = 0L; var t = 0L
                try {
                    for (e in (core?.queryAllOutboundTrafficStats() ?: "").split(';')) {
                        val f = e.split(','); if (f.size != 3 || !f[0].startsWith("proxy")) continue
                        val v = f[2].toLongOrNull() ?: 0
                        if (f[1] == "downlink") r += v else if (f[1] == "uplink") t += v
                    }
                } catch (e: Throwable) { }
                Core.rxSpeed = r; Core.txSpeed = t
                Core.sessRx += r; Core.sessTx += t
                if (Core.state == Core.ON) notifySpeed()
                if (++k % 30 == 0) saveUsage()
                if (Core.live && k % 2 == 0 && Core.state == Core.ON && !pinging) {
                    pinging = true
                    Thread {
                        val ms = Core.tunnelPing(this, 1)
                        if (Core.live && on) { Core.livePing = ms; Core.log(if (ms > 0) "[ping] Reply: status=204 time=${ms}ms" else "[ping] Request timed out") }
                        pinging = false
                    }.start()
                }
            }
        }.start()
    }

    @Synchronized private fun saveUsage() {
        if (profId.isEmpty()) return
        val total = Core.sessRx + Core.sessTx
        Store.addUsed(this, profId, total - savedBytes)
        savedBytes = total
    }

    private var peak = 1L
    private fun notifySpeed() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val dn = Core.rxSpeed; val up = Core.txSpeed
        val sp = maxOf(dn, up); if (sp > peak) peak = sp
        val text = "↓ " + Store.size(dn) + "/s   ↑ " + Store.size(up) + "/s"
        val sub = "Session " + Store.size(Core.sessRx + Core.sessTx) + "  (↓ " + Store.size(Core.sessRx) + " · ↑ " + Store.size(Core.sessTx) + ")"
        val b = builder(Core.name.ifEmpty { "ReX Tunnel" }, text + if (Core.livePing > 0) "   · " + Core.livePing + " ms" else "")
        b.setStyle(Notification.BigTextStyle().bigText(text + "\n" + sub)).setSubText(sub)
        if (Store.flag(this, "nspeed", true)) b.setProgress(100, ((sp * 100) / peak).toInt().coerceIn(0, 100), false)
        nm.notify(1, b.build())
    }

    private fun shutdown(why: String?) {
        if (on) { saveUsage(); profId = "" }
        on = false
        Core.rxSpeed = 0; Core.txSpeed = 0
        try { helper?.stop() } catch (e: Throwable) { }
        helper = null
        synchronized(stopper) {
            try { core?.stopLoop() } catch (e: Throwable) { }
            core = null
            try { tun?.close() } catch (e: Throwable) { }
            tun = null
        }
        if (Core.state != Core.OFF) { Core.go(Core.OFF); if (why != null) Core.log(why) }
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (e: Throwable) { }
        QuickTile.refresh(this)
        RexWidget.refresh(this)
        stopSelf()
    }

    private fun builder(title: String, text: String): Notification.Builder {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, "VPN", NotificationManager.IMPORTANCE_LOW).also { it.setShowBadge(false) })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, TunService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val nb = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH) else @Suppress("DEPRECATION") Notification.Builder(this)
        nb.setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setShowWhen(Core.state == Core.ON).setWhen(Core.since).setUsesChronometer(Core.state == Core.ON).setColor(0xFF8B7CF8.toInt())
            .addAction(Notification.Action.Builder(null, "Disconnect", stop).build())
        return nb
    }

    private fun foreground(text: String) {
        val n = builder("ReX Tunnel", text).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, n)
    }
}
