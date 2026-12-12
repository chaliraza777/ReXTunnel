package com.rex.tunnel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The VPN. Xray configs: Android makes the TUN device, Xray reads it (its own TUN inbound). OpenVPN configs: the
 * OpenVPN engine asks for the TUN device itself (see [Ovpn]).
 *
 * Each connection is a session with its own number. Disconnect ends the session at once: anything still starting
 * for an old session notices the number changed and stops what it made, so nothing keeps running in the background.
 */
class TunService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private var core: CoreController? = null
    private var helper: Helper? = null
    private var ovpn: Ovpn? = null
    @Volatile private var on = false
    @Volatile private var gen = 0
    private val lock = Any()
    private val events = LinkedBlockingQueue<String>()
    private var netCb: ConnectivityManager.NetworkCallback? = null

    private class Stopped : Exception("stopped")
    /** A problem that trying again will not fix (no engine, locked config, missing key…). */
    private class Fatal(m: String) : Exception(m)

    companion object {
        const val START = "com.rex.tunnel.START"
        const val STOP = "com.rex.tunnel.STOP"
        const val RESTART = "com.rex.tunnel.RESTART"
        const val SWITCH = "com.rex.tunnel.SWITCH"
        private const val CH = "vpn"

        fun start(c: Context) {
            val i = Intent(c, TunService::class.java).setAction(START)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        fun stop(c: Context) { try { c.startService(Intent(c, TunService::class.java).setAction(STOP)) } catch (e: Exception) { } }

        /** Another config was selected while connected: move to it now. */
        fun switchTo(c: Context) {
            val i = Intent(c, TunService::class.java).setAction(SWITCH)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        /** Settings that change the connection (Game mode): reconnect now if connected. */
        fun restart(c: Context) {
            if (Core.state == Core.OFF) return
            val i = Intent(c, TunService::class.java).setAction(RESTART)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> { shutdown("Disconnected by user"); return START_NOT_STICKY }
            RESTART -> { foreground("Reconnecting…"); if (on) events.offer("restart") else begin(); return START_STICKY }
            SWITCH -> {
                if (on) shutdown("Switching config…")
                foreground("Connecting…")
                begin()
                return START_STICKY
            }
        }
        // already connecting / connected: a second tap does not start a second engine
        foreground(if (on && Core.state == Core.ON) "Connected · " + Core.name else "Connecting…")
        if (on) return START_STICKY
        begin()
        return START_STICKY
    }

    override fun onRevoke() { shutdown("VPN permission was taken by another app") }
    override fun onDestroy() { shutdown(null); super.onDestroy() }

    private fun alive(g: Int) = on && gen == g

    private fun begin() {
        val g: Int
        synchronized(lock) { on = true; g = ++gen }
        events.clear()
        Thread { session(g) }.start()
    }

    // ---------------------------------------------------------------- session

    private fun session(g: Int) {
        Core.env(this)
        Procs.reap(this)
        val p = Store.selected(this)
        Core.go(Core.CONNECTING)
        val n = p?.let { Core.pinned(this, it) }
        if (n == null) { Core.log("No config selected"); if (alive(g)) shutdown(null); return }
        Core.name = n.name
        Core.quiet = false
        Core.live = Store.flag(this, "live", false)
        Core.mask = if (n.locked) listOf(n.addr, n.host, n.sni, n.ns, n.id, n.id.substringBefore(':'), n.id.substringAfter(':', ""), n.pbk, n.path, n.res.substringBeforeLast(':'))
            .filter { it.length >= 3 }.distinct().sortedByDescending { it.length } else listOf()
        n.lock?.let { lk ->
            val why = Lock.check(this, lk)
            if (why != null) { Core.log("Locked: $why"); if (alive(g)) shutdown(null); return }
            if (lk.optString("note").isNotEmpty()) Core.log("Note: " + lk.optString("note"))
            Core.quiet = lk.optBoolean("log")
        }
        if (n.locked) Core.log("Starting · " + n.name + " · locked config " + n.label)
        else Core.log("Starting · " + n.name + " · " + n.addr + ":" + n.port + " " + n.label)
        if (Core.game(this)) {
            Core.log("Game mode on: low ping settings")
            if (n.type in Node.DNS) Core.log("Game mode: SSH over DNS can not carry game traffic (UDP). For games use WireGuard, Hysteria2 or UDP Custom.")
        }
        profId = p?.id ?: ""
        watchNetwork(g)
        watchScreen(g)
        var tries = 0
        while (alive(g)) {
            try {
                connectOnce(g, n)
                break
            } catch (e: Stopped) { return
            } catch (e: Throwable) {
                if (!alive(g)) return
                Core.log("Error: " + (e.message ?: e.javaClass.simpleName))
                if (e is Fatal || !Core.auto(this)) { shutdown(null); return }
                tries++
                Core.go(Core.CONNECTING)
                foreground("Reconnecting… (try $tries)")
                Core.log("Reconnecting in 3 s… (try $tries)")
                stopEngines()
                if (!pause(g, 3000)) return
            }
        }
        if (!alive(g)) return
        events.removeIf { it != "restart" }   // network news from while it was connecting is already handled
        meter(g)
        val ms = if (ovpn != null) -1 else Core.tunnelPing(this)
        if (ovpn == null) Core.log(if (ms > 0) "Ping $ms ms" else "Ping test failed (the server may still work)")
        supervise(g, n)
    }

    /** Wait up to [ms]; false if the session ended meanwhile. Network events are kept for supervise(). */
    private fun pause(g: Int, ms: Long): Boolean {
        val t0 = System.currentTimeMillis()
        while (alive(g) && System.currentTimeMillis() - t0 < ms) Thread.sleep(100)
        return alive(g)
    }

    /** One full start: VPN interface (kept across retries), local engine if the config needs one, Xray. */
    private fun connectOnce(g: Int, n: Node) {
        if (n.type == "ovpn") { ovpnUp(g, n); return }
        val fd = synchronized(lock) {
            if (!alive(g)) throw Stopped()
            tun ?: establishXray(n).also { tun = it }
        }
        val c = synchronized(lock) {
            if (!alive(g)) throw Stopped()
            core ?: Libv2ray.newCoreController(object : CoreCallbackHandler {
                override fun startup(): Long { return 0 }
                override fun shutdown(): Long { return 0 }
                override fun onEmitStatus(p0: Long, p1: String?): Long { if (!p1.isNullOrEmpty()) Core.log(p1); return 0 }
            }).also { core = it }
        }
        try { if (c.isRunning) c.stopLoop() } catch (e: Throwable) { }
        var port = 0
        if (Helper.needs(n)) port = helperUp(g, n)
        if (!alive(g)) throw Stopped()
        c.startLoop(Core.config(this, n, true, port, helper?.ports?.drop(1) ?: listOf()), fd.fd)
        if (!c.isRunning) throw Exception("Xray did not start")
        if (!alive(g)) { try { c.stopLoop() } catch (e: Throwable) { }; throw Stopped() }
        Core.running = c
        connected(n)
    }

    private fun connected(n: Node) {
        Core.go(Core.ON)
        Core.log("Connected")
        if (Store.flag(this, "share", false) && n.type != "ovpn") {
            val ips = Core.hotspotIps()
            if (ips.isEmpty()) Core.log("Proxy tethering on: turn on the hotspot, then see Settings → Proxy tethering")
            else for (ip in ips) Core.log("Proxy tethering · HTTP " + ip + ":" + Store.str(this, "http", "10809") + " · SOCKS5 " + ip + ":" + Store.str(this, "socks", "10808"))
        }
        foreground("Connected")
        QuickTile.refresh(this)
        RexWidget.refresh(this)
    }

    /** Apps that use the VPN: all but this app (its engines go out directly), or the per-app choice. */
    private fun apps(b: Builder) {
        val mode = Store.str(this, "apps_mode", "off")
        val apps = Store.str(this, "apps", "").split(",").map { it.trim() }.filter { it.isNotEmpty() && it != packageName }
        if (mode == "only" && apps.isNotEmpty()) { for (a in apps) try { b.addAllowedApplication(a) } catch (e: Exception) { } }
        else {
            b.addDisallowedApplication(packageName)
            if (mode == "bypass") for (a in apps) try { b.addDisallowedApplication(a) } catch (e: Exception) { }
        }
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
        b.setConfigureIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
    }

    private fun establishXray(n: Node): ParcelFileDescriptor {
        val b = Builder()
        b.setSession(n.name.ifEmpty { "ReX Tunnel" })
        b.setMtu(Core.mtu(this))
        b.addAddress("10.10.14.1", 30)
        b.addRoute("0.0.0.0", 0)
        if (Store.flag(this, "ipv6", false)) { b.addAddress("fd66:6:6::1", 126); b.addRoute("::", 0) }
        for (d in Core.dns(this)) try { b.addDnsServer(d) } catch (e: Exception) { }
        apps(b)
        return b.establish() ?: throw Exception("Android did not give a VPN interface")
    }

    /** Start the local helper (a few tries) and return its SOCKS port. The helper is known to the session before
     *  it starts, so a disconnect in the middle stops it too. */
    private fun helperUp(g: Int, n: Node): Int {
        var last: Exception? = null
        for (t in 1..3) {
            if (!alive(g)) throw Stopped()
            val h = Helper.of(this, n) ?: throw Fatal("unknown type")
            synchronized(lock) { if (!alive(g)) throw Stopped(); helper = h }
            try {
                h.start()
                if (!alive(g)) { h.stop(); throw Stopped() }
                return h.port
            } catch (e: Stopped) { throw e
            } catch (e: Exception) {
                h.stop()
                if (!alive(g)) throw Stopped()
                val m = e.message ?: e.javaClass.simpleName
                if (m.contains("missing") || m.contains("public key", true)) throw Fatal(m)
                last = e
                Core.log("Try $t: $m")
                if (!pause(g, 2000)) throw Stopped()
            }
        }
        throw last ?: Exception("failed")
    }

    // ---------------------------------------------------------------- OpenVPN

    private fun ovpnUp(g: Int, n: Node) {
        val o = Ovpn(this, n, { s -> openOvpnTun(g, n, s) }, { fd -> protect(fd) }) { st ->
            when (st) {
                "CONNECTED" -> if (alive(g) && Core.state != Core.ON) connected(n)
                "RECONNECTING" -> if (alive(g)) { Core.go(Core.CONNECTING); foreground("Reconnecting…") }
                "LOST" -> if (alive(g)) events.offer("engine")
            }
        }
        synchronized(lock) { if (!alive(g)) throw Stopped(); ovpn = o }
        try { o.start() } catch (e: Exception) {
            o.stop()
            if (!alive(g)) throw Stopped()
            val m = e.message ?: "OpenVPN failed"
            if (m.contains("missing") || m.contains("not supported") || m.contains("Options error")) throw Fatal(m)
            throw e
        }
        if (!alive(g)) { o.stop(); throw Stopped() }
        if (Core.state != Core.ON) connected(n)
    }

    /** OpenVPN asks for the VPN interface with its address, routes and DNS: make it, close the old one after. */
    private fun openOvpnTun(g: Int, n: Node, s: Ovpn.Spec): ParcelFileDescriptor? = synchronized(lock) {
        if (!alive(g)) return null
        try {
            val b = Builder()
            b.setSession(n.name.ifEmpty { "ReX Tunnel" })
            b.setMtu(s.mtu.coerceIn(1280, 1500))
            b.addAddress(s.ip, s.prefix)
            if (s.ip6.isNotEmpty()) try { b.addAddress(s.ip6, s.prefix6) } catch (e: Exception) { }
            if (s.routes.isEmpty()) b.addRoute("0.0.0.0", 0)
            for ((a, p) in s.routes) try { b.addRoute(a, p) } catch (e: Exception) { Core.log("OpenVPN: route $a/$p skipped") }
            for ((a, p) in s.routes6) try { b.addRoute(a, p) } catch (e: Exception) { }
            for (d in s.dns.ifEmpty { Core.dns(this) }) try { b.addDnsServer(d) } catch (e: Exception) { }
            if (s.domain.isNotEmpty()) try { b.addSearchDomain(s.domain) } catch (e: Exception) { }
            apps(b)
            val fd = b.establish() ?: return null
            val old = tun
            tun = fd
            try { old?.close() } catch (e: Exception) { }
            Core.log("VPN address " + s.ip + "/" + s.prefix + " · DNS " + s.dns.ifEmpty { Core.dns(this) }.joinToString(", "))
            fd
        } catch (e: Exception) { Core.log("OpenVPN: VPN interface: " + (e.message ?: "error")); null }
    }

    // ---------------------------------------------------------------- staying connected

    /**
     * Connected: every 3 s check the engine, every 15 s a small request through the tunnel. Wi-Fi ↔ mobile data and
     * a dead link are handled here: reconnect in seconds instead of hanging until the app is cleared.
     */
    private fun supervise(g: Int, n: Node) {
        var k = 0; var fails = 0
        while (alive(g)) {
            val ev = events.poll(3, TimeUnit.SECONDS)
            if (!alive(g)) return
            when (ev) {
                "lost" -> { Core.go(Core.CONNECTING); foreground("Waiting for internet…"); Core.log("No internet: waiting…"); continue }
                "net" -> {
                    Thread.sleep(1000); while (events.peek() == "net") events.poll()
                    if (!alive(g)) return
                    if (ovpn != null) { Core.log("Network changed: OpenVPN reconnects"); ovpn?.networkChange(); continue }
                    reconnect(g, n, "Network changed, reconnecting…"); fails = 0; continue
                }
                "restart" -> { reconnect(g, n, "Reconnecting with the new settings…"); fails = 0; continue }
                "wake" -> {
                    if (!Core.auto(this) || Core.state != Core.ON) continue
                    val h0 = helper; val o0 = ovpn
                    val dead = when {
                        o0 != null -> !o0.alive || !o0.connected
                        h0 != null && !h0.alive -> true
                        else -> Core.tunnelPing(this, 1) <= 0 && Core.tunnelPing(this, 1) <= 0
                    }
                    if (dead && alive(g)) { reconnect(g, n, "Phone woke up, connection was lost: reconnecting…"); fails = 0 }
                    else if (o0 != null && o0.connected) o0.networkChange()
                    continue
                }
                "engine" -> { if (Core.auto(this)) reconnect(g, n, "Connection lost, reconnecting…"); continue }
            }
            val h = helper; val o = ovpn
            if ((h != null && !h.alive) || (o != null && !o.alive)) {
                if (Core.auto(this) || h != null) reconnect(g, n, "Connection lost, reconnecting…") else { shutdown("OpenVPN stopped"); return }
                fails = 0; continue
            }
            if (o == null && Core.auto(this) && ++k % 5 == 0 && Core.state == Core.ON && !pinging) {
                if (Core.tunnelPing(this, 1) > 0) fails = 0
                else if (++fails >= 3 && hasNet) { reconnect(g, n, "No reply from the server for 45 s, reconnecting…"); fails = 0 }
            }
        }
    }

    private fun reconnect(g: Int, n: Node, why: String) {
        Core.log(why)
        Core.go(Core.CONNECTING)
        foreground("Reconnecting…")
        RexWidget.refresh(this); QuickTile.refresh(this)
        var t = 0
        while (alive(g)) {
            stopEngines()
            try { connectOnce(g, n); Core.log("Reconnected"); return }
            catch (e: Stopped) { return }
            catch (e: Throwable) {
                if (!alive(g)) return
                t++
                Core.log("Reconnect failed: " + (e.message ?: "") + " · again in 3 s (try $t)")
                if (e is Fatal) { shutdown(null); return }
                if (!pause(g, 3000)) return
            }
        }
    }

    @Volatile private var hasNet = true

    private var screenRx: android.content.BroadcastReceiver? = null

    /** Screen off for more than 2 minutes, then on: the tunnel may have died while the phone slept. */
    private fun watchScreen(g: Int) {
        unwatchScreen()
        var off = 0L
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (!alive(g)) return
                when (i.action) {
                    Intent.ACTION_SCREEN_OFF -> off = System.currentTimeMillis()
                    Intent.ACTION_SCREEN_ON -> { if (off > 0 && System.currentTimeMillis() - off > 120_000) events.offer("wake"); off = 0 }
                }
            }
        }
        try {
            val f = android.content.IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) }
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(r, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(r, f)
            screenRx = r
        } catch (e: Exception) { }
    }

    private fun unwatchScreen() {
        val r = screenRx ?: return
        screenRx = null
        try { unregisterReceiver(r) } catch (e: Exception) { }
    }

    /**
     * Wi-Fi ↔ mobile data. A change counts only when the phone's real network (not a VPN) gets a different
     * interface or address: Android also reports small updates of the same network, and those must not reconnect.
     */
    private fun watchNetwork(g: Int) {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        unwatchNetwork()
        var lastKey = ""
        var lost = false
        fun isVpn(net: Network) = try { cm.getNetworkCapabilities(net)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true } catch (e: Exception) { false }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(net: Network) {
                if (!alive(g) || isVpn(net)) return
                hasNet = true
                try { setUnderlyingNetworks(arrayOf(net)) } catch (e: Exception) { }
            }
            override fun onLinkPropertiesChanged(net: Network, lp: android.net.LinkProperties) {
                if (!alive(g) || isVpn(net)) return
                val key = (lp.interfaceName ?: "") + " " + lp.linkAddresses.map { it.address }.filterIsInstance<java.net.Inet4Address>().map { it.hostAddress ?: "" }.sorted().joinToString(",")
                if (key.isBlank()) return
                val was = lastKey; lastKey = key
                if ((was.isNotEmpty() && was != key) || lost) { Core.log("Network changed (" + (lp.interfaceName ?: "?") + ")"); events.offer("net") }
                lost = false
            }
            override fun onLost(net: Network) {
                if (!alive(g) || isVpn(net)) return
                hasNet = false; lost = true; lastKey = ""
                events.offer("lost")
            }
        }
        try { cm.registerDefaultNetworkCallback(cb); netCb = cb } catch (e: Exception) { }
    }

    private fun unwatchNetwork() {
        val cb = netCb ?: return
        netCb = null
        try { (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(cb) } catch (e: Exception) { }
    }

    /** Stop the engines of the current try (the VPN interface stays, so apps do not leak to the open internet). */
    private fun stopEngines() {
        var h: Helper? = null; var o: Ovpn? = null
        synchronized(lock) { h = helper; helper = null; o = ovpn; ovpn = null }
        try { h?.stop() } catch (e: Throwable) { }
        try { o?.stop() } catch (e: Throwable) { }
        Core.running = null
        try { core?.let { if (it.isRunning) it.stopLoop() } } catch (e: Throwable) { }
    }

    // ---------------------------------------------------------------- traffic

    private var profId = ""
    @Volatile private var pinging = false
    private var savedBytes = 0L

    /** Every second: speed and data of what your apps send through the config (Xray's own counters, or OpenVPN's). */
    private fun meter(g: Int) {
        savedBytes = 0; Core.sessRx = 0; Core.sessTx = 0
        try { core?.queryAllOutboundTrafficStats() } catch (e: Throwable) { }   // start from zero
        Thread {
            var k = 0
            var orx = -1L; var otx = -1L
            while (alive(g)) {
                Thread.sleep(1000)
                if (!alive(g)) break
                var r = 0L; var t = 0L; var dr = 0L; var dt = 0L
                val o = ovpn
                if (o != null) {
                    if (orx >= 0 && o.rx >= orx) { r = o.rx - orx; t = o.tx - otx }
                    orx = o.rx; otx = o.tx
                } else {
                    orx = -1; otx = -1
                    try {
                        for (e in (core?.queryAllOutboundTrafficStats() ?: "").split(';')) {
                            val f = e.split(','); if (f.size != 3) continue
                            val v = f[2].toLongOrNull() ?: 0
                            if (f[0] == "direct") { if (f[1] == "downlink") dr += v else if (f[1] == "uplink") dt += v; continue }
                            if (!f[0].startsWith("proxy")) continue
                            if (f[1] == "downlink") r += v else if (f[1] == "uplink") t += v
                        }
                    } catch (e: Throwable) { }
                }
                Core.rxSpeed = r; Core.txSpeed = t; directRx = dr; directTx = dt
                Core.sessRx += r; Core.sessTx += t
                if (Core.state == Core.ON) notifySpeed()
                if (++k % 30 == 0) saveUsage()
                // live ping: ⚡ in the log (every 2 s, written to the log), or Game mode (every 4 s, shown only)
                val game = Core.game(this)
                if ((Core.live && k % 2 == 0 || game && !Core.live && k % 4 == 0) && o == null && Core.state == Core.ON && !pinging) {
                    pinging = true
                    Thread {
                        val ms = Core.tunnelPing(this, 1)
                        if (alive(g)) {
                            Core.livePing = ms
                            if (Core.live) Core.log(if (ms > 0) "[ping] Reply: status=204 time=${ms}ms" else "[ping] Request timed out")
                            Core.changed()
                        }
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
    @Volatile private var directRx = 0L
    @Volatile private var directTx = 0L

    /** "[Group] config name" (no group shown for the Default list). */
    private fun title(): String {
        val p = Store.selected(this)
        val g = p?.group?.let { id -> if (id == "default") null else Store.groups(this).firstOrNull { it.id == id }?.name }
        val n = Core.name.ifEmpty { "ReX Tunnel" }
        return if (g.isNullOrEmpty()) n else "[$g] $n"
    }

    private fun notifySpeed() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val dn = Core.rxSpeed; val up = Core.txSpeed
        val sp = maxOf(dn, up); if (sp > peak) peak = sp
        val px = "Proxy:  ↑ " + Store.size(up) + "/s   ↓ " + Store.size(dn) + "/s" + if (Core.livePing > 0) "   · " + Core.livePing + " ms" else ""
        val dc = "Direct:  ↑ " + Store.size(directTx) + "/s   ↓ " + Store.size(directRx) + "/s"
        val sub = "↑ " + Store.size(Core.sessTx) + "  ↓ " + Store.size(Core.sessRx)
        val b = builder(title(), px)
        b.setStyle(Notification.BigTextStyle().bigText(px + "\n" + dc)).setSubText(sub)
        if (Store.flag(this, "nspeed", true)) b.setProgress(100, ((sp * 100) / peak).toInt().coerceIn(0, 100), false)
        nm.notify(1, b.build())
    }

    // ---------------------------------------------------------------- stop

    /**
     * Disconnect. The session ends at once (state, notification, buttons); engines and Xray are stopped on a
     * background thread, so a slow engine can never freeze the app. Every engine program is killed for sure.
     */
    private fun shutdown(why: String?) {
        var t: ParcelFileDescriptor? = null; var c: CoreController? = null; var h: Helper? = null; var o: Ovpn? = null
        synchronized(lock) {
            if (on) { saveUsage(); profId = "" }
            on = false
            gen++
            t = tun; tun = null; c = core; core = null; h = helper; helper = null; o = ovpn; ovpn = null
        }
        unwatchNetwork()
        unwatchScreen()
        events.clear()
        Core.running = null
        Core.rxSpeed = 0; Core.txSpeed = 0; Core.livePing = -1
        if (Core.state != Core.OFF) { Core.go(Core.OFF); if (why != null) Core.log(why) }
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (e: Throwable) { }
        QuickTile.refresh(this)
        RexWidget.refresh(this)
        Thread {
            try { h?.stop() } catch (e: Throwable) { }
            try { o?.stop() } catch (e: Throwable) { }
            try { c?.stopLoop() } catch (e: Throwable) { }
            try { t?.close() } catch (e: Throwable) { }
            if (!on) Procs.stopAll()
            if (!on) try { stopSelf() } catch (e: Throwable) { }
        }.start()
    }

    private fun builder(title: String, text: String): Notification.Builder {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, "VPN", NotificationManager.IMPORTANCE_LOW).also { it.setShowBadge(false) })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, TunService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val sw = PendingIntent.getActivity(this, 2, Intent(this, SwitchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val re = PendingIntent.getService(this, 3, Intent(this, TunService::class.java).setAction(RESTART), PendingIntent.FLAG_IMMUTABLE)
        val ok = Core.state == Core.ON
        val nb = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH) else @Suppress("DEPRECATION") Notification.Builder(this)
        nb.setSmallIcon(if (ok) R.drawable.ic_stat else R.drawable.ic_stat_wait).setContentTitle(title).setContentText(text).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setShowWhen(Core.state == Core.ON).setWhen(Core.since).setUsesChronometer(Core.state == Core.ON).setColor(if (ok) 0xFF1BAE6B.toInt() else 0xFFF0B44C.toInt())
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .addAction(Notification.Action.Builder(null, "Switch", sw).build())
            .addAction(Notification.Action.Builder(null, "Reconnect", re).build())
        return nb
    }

    private fun foreground(text: String) {
        val n = builder(if (Core.name.isEmpty()) "ReX Tunnel" else title(), text).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, n)
    }
}
