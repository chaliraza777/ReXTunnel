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
        Core.log("Starting · " + n.name + " · " + n.addr + ":" + n.port + " " + n.label)
        try {
            val b = Builder()
            b.setSession(n.name.ifEmpty { "ReX Tunnel" })
            b.setMtu(1500)
            b.addAddress("10.10.14.1", 30)
            b.addRoute("0.0.0.0", 0)
            if (Store.flag(this, "ipv6", false)) { b.addAddress("fd66:6:6::1", 126); b.addRoute("::", 0) }
            for (d in Core.dns(this)) try { b.addDnsServer(d) } catch (e: Exception) { }
            b.addDisallowedApplication(packageName)   // Xray's own connections go out directly, not into the tunnel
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
            c.startLoop(Core.config(this, n, true, port), fd.fd)
            if (!c.isRunning) throw Exception("Xray did not start")
            Core.go(Core.ON)
            Core.log("Connected")
            foreground("Connected · " + n.name)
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
                    core?.startLoop(Core.config(this, n, true, port), fd.fd)
                    Core.go(Core.ON)
                    Core.log("Reconnected")
                } catch (e: Exception) {
                    if (on) Core.log("Reconnect failed: " + (e.message ?: "") + " · trying again")
                }
            }
        }.start()
    }

    private fun shutdown(why: String?) {
        on = false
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
        stopSelf()
    }

    private fun foreground(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, "VPN", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, TunService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val nb = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH) else @Suppress("DEPRECATION") Notification.Builder(this)
        val n = nb.setSmallIcon(R.drawable.ic_stat).setContentTitle("ReX Tunnel").setContentText(text).setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Disconnect", stop).build()).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, n)
    }
}
