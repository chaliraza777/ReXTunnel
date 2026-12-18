package com.rex.tunnel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.widget.RemoteViews
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Notification Switch: the new session may begin only after the old teardown
 * finished, only for the newest switch, and only if nothing else started.
 * A STOP or a newer Switch bumps the sequence and cancels a pending begin.
 */
/**
 * Reconnect tries and wait, from Settings (Ali's design): "Reconnect tries" 10 (default) or
 * Unlimited, "Wait between tries" 3 s (default), 5 s or 10 s. Pure parts unit-tested.
 */
/**
 * Battery saving while connected (pure, unit-tested): with the screen off the speed meter
 * ticks every 5 s instead of 1 s, live/game ping stops, and the "is the server still
 * answering" check runs every 60 s instead of 15 s. Traffic totals stay exact.
 */
internal object Battery {
    fun meterSecs(screenOn: Boolean): Int = if (screenOn) 1 else 5
    /** supervise() polls every 3 s: 5 polls = 15 s, 20 polls = 60 s. */
    fun healthEvery(screenOn: Boolean): Int = if (screenOn) 5 else 20
}

internal object RetryWait {
    fun waitMs(setting: String): Long = when (setting.trim()) { "5 s" -> 5_000L; "10 s" -> 10_000L; else -> 3_000L }
    /** 0 = unlimited. */
    fun maxTries(setting: String): Int = if (setting.trim().equals("Unlimited", true)) 0 else 10
    /** Out of tries? */
    fun exhausted(tries: Int, max: Int): Boolean = max > 0 && tries >= max
    /** Unlimited tries in a long outage: let the WakeLock go between tries (taken again once connected). */
    fun longWait(tries: Int): Boolean = tries > 10
    fun ms(c: android.content.Context): Long = waitMs(Store.str(c, "retry_wait", "3 s"))
    fun max(c: android.content.Context): Int = maxTries(Store.str(c, "retry_max", "10"))
}

internal fun switchShouldBegin(beginToken: Int?, switchSeq: Int, on: Boolean): Boolean =
    beginToken != null && beginToken == switchSeq && !on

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
    /** Notification Switch sequence: only the newest switch may begin after teardown. */
    @Volatile private var switchSeq = 0
    private val lock = Any()
    private val events = LinkedBlockingQueue<String>()
    private var netCb: ConnectivityManager.NetworkCallback? = null
    private var wakeLock: PowerManager.WakeLock? = null

    /** WakeLock (Settings, default ON): partial lock while a session runs,
     *  released on disconnect/stop/failure so it never drains idle battery. */
    private fun acquireWakeLock() {
        if (!Store.flag(this, "wakelock", false)) return   // battery: off by default (a VPN service stays alive without it)
        try {
            val wl = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ReXTunnel:vpn").also {
                    it.setReferenceCounted(false); wakeLock = it
                }
            if (!wl.isHeld) { wl.acquire(12 * 60 * 60 * 1000L); Core.log("WakeLock acquired") }
        } catch (e: Exception) { }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) { it.release(); Core.log("WakeLock released") } }
        } catch (e: Exception) { }
    }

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
            STOP -> { switchSeq++; shutdown("Disconnected by user", manual = true); return START_NOT_STICKY }
            RESTART -> { foreground("Reconnecting…"); if (on && Core.state != Core.BLOCKED) events.offer("restart") else begin(); return START_STICKY }
            SWITCH -> {
                // Root cause of "Switch from notification does not connect":
                // shutdown() stops the old engines on a background thread, and
                // begin() used to run at once, so the old teardown (Xray
                // stopLoop / helper stop / TUN close) landed on the NEW
                // session and killed it. Now the new session begins only
                // after the old teardown has fully finished (see shutdown).
                val token = ++switchSeq
                foreground("Connecting…")
                if (on) shutdown("Switching config…", manual = true, keepForeground = true, beginToken = token)
                else begin()
                return START_STICKY
            }
        }
        // already connecting / connected: a second tap does not start a second engine
        foreground(if (on && Core.state == Core.ON) "Connected · " + Core.name else "Connecting…")
        if (on && Core.state == Core.BLOCKED) { begin(); return START_STICKY }   // tap while kill-switch blocked = retry now
        if (on) return START_STICKY
        begin()
        return START_STICKY
    }

    override fun onRevoke() { shutdown("VPN permission was taken by another app", revoked = true) }

    /** App swiped away from recents: disconnected → logs cleared with it; connected → VPN (and its log) keep running. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (Core.shouldClearLogsOnTaskRemoved(Core.state)) { Core.clearLogs(); stopSelf() }
        super.onTaskRemoved(rootIntent)
    }
    override fun onDestroy() { shutdown(null, manual = true); super.onDestroy() }

    private fun alive(g: Int) = on && gen == g

    @Volatile private var sessionNode: Node? = null

    private fun begin() {
        val g: Int
        synchronized(lock) { on = true; g = ++gen }
        // Fresh credentials for the loopback test SOCKS inbound (leak test).
        if (Core.testProxyPort == 0) {
            Core.testProxyPort = try { java.net.ServerSocket(0).use { it.localPort } } catch (e: Exception) { 0 }
            Core.testProxyUser = "rex"
            Core.testProxyPass = java.util.UUID.randomUUID().toString().replace("-", "")
        }
        events.clear()
        acquireWakeLock()
        Thread { session(g) }.start()
    }

    // ---------------------------------------------------------------- session

    private fun session(g: Int) {
        Lock.arm(this)
        Core.env(this)
        Procs.reap(this)
        val p = Store.selected(this)
        Core.go(Core.CONNECTING)
        val n = p?.let { Core.pinned(this, it) }
        if (n == null) { Core.log("No config selected"); if (alive(g)) shutdown(null); return }
        Core.name = n.displayName
        Core.quiet = false
        Core.live = Store.flag(this, "live", false)
        Core.mask = if (n.locked) listOf(n.addr, n.host, n.sni, n.ns, n.id, n.id.substringBefore(':'), n.id.substringAfter(':', ""), n.pbk, n.path, n.payload, n.proxyHost, n.res.substringBeforeLast(':'))
            .filter { it.length >= 3 }.distinct().sortedByDescending { it.length } else listOf()
        if (n.locked && n.lock == null) {   // legacy file, or this APK failed the signature gate: never decrypted
            Core.log("Locked: " + n.lockWhy.ifEmpty { Lock.ORIGINAL_WHY })
            if (alive(g)) shutdown(null); return
        }
        n.lock?.let { lk ->
            val why = Lock.check(this, lk)
            if (why != null) { Core.log("Locked: $why"); if (alive(g)) shutdown(null); return }
            if (lk.optString("note").isNotEmpty()) Core.log("Note: " + lk.optString("note"))
            Core.quiet = lk.optBoolean("log")
        }
        if (n.locked) Core.log("Starting · " + n.displayName + " · locked config " + n.label)
        else Core.log("Starting · " + n.displayName + " · " + n.addr + ":" + n.port + " " + n.label)
        Core.log("Starting service")
        Core.log(SshLog.usingConfig(n.displayName, n.addr, n.port,
            if (n.type == "ssh") "ssh" else n.type, n.locked))
        if (n.type != "ovpn") Core.log(SshLog.dnsResolution(Core.dns(this)))
        if (Core.game(this)) {
            Core.log("Game mode on: low ping settings")
            if (n.type in Node.DNS) Core.log("Game mode: SSH over DNS can not carry game traffic (UDP). For games use WireGuard, Hysteria2 or UDP Custom.")
        }
        if (Store.onlyModeEmpty(Store.str(this, "apps_mode", "off"), Store.str(this, "apps", ""), packageName)) {
            // Fail safe: tunnelling "only this app" would loop the engines into their own TUN,
            // and tunnelling everything would break the per-app promise. Refuse, with the reason.
            Core.log("Per-app proxy: 'Only selected apps' is on but no apps are selected. Choose apps in Settings, or set per-app proxy to Off.")
            if (alive(g)) shutdown(null); return
        }
        profId = p?.id ?: ""
        sessionNode = n
        if (n.type == "ovpn") { Core.testProxyPort = 0; Core.testProxyUser = ""; Core.testProxyPass = "" } // no Xray inbound to serve leak test
        if (Core.killSwitch(this)) Core.log("Kill switch on: if the VPN drops, traffic stays blocked until it reconnects or you disconnect")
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
                val em = e.message ?: e.javaClass.simpleName
                Core.log(if (AuthFail.isAuth(em)) em else "Error: " + em)
                if (e is Fatal || !Core.auto(this)) { shutdown(null, retry = e !is Fatal); return }
                tries++
                if (RetryWait.exhausted(tries, RetryWait.max(this))) {
                    shutdown("Could not connect after $tries tries. Tap connect to try again (Settings → Reconnect tries).", retry = false); return
                }
                Core.go(Core.CONNECTING)
                foreground("Reconnecting… (try $tries)")
                val wait = RetryWait.ms(this)
                Core.log("Reconnecting in ${wait / 1000} s… (try $tries)")
                stopEngines()
                if (RetryWait.longWait(tries)) releaseWakeLock()   // long outage: let the phone sleep between tries
                if (!pause(g, wait, wakeOnNet = true)) return
                events.removeIf { it == "net" || it == "wake" }   // this pause already reacted to them
            }
        }
        if (!alive(g)) return
        acquireWakeLock()
        events.removeIf { it != "restart" }   // network news from while it was connecting is already handled
        meter(g)
        val ms = if (ovpn != null) -1 else Core.tunnelPing(this)
        if (ovpn == null) Core.log(if (ms > 0) "Ping $ms ms" else "Ping test failed (the server may still work)")
        supervise(g, n)
    }

    /** Wait up to [ms]; false if the session ended meanwhile. Network events are kept for supervise(). */
    private fun pause(g: Int, ms: Long, wakeOnNet: Boolean = false): Boolean {
        val t0 = System.currentTimeMillis()
        while (alive(g) && System.currentTimeMillis() - t0 < ms) {
            // network back / screen on: try at once instead of waiting out a long back-off
            if (wakeOnNet && events.any { it == "net" || it == "wake" }) break
            Thread.sleep(100)
        }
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
                override fun onEmitStatus(p0: Long, p1: String?): Long {
                    if (!p1.isNullOrEmpty()) Core.log(AuthFail.clearOrNull("proxy", p1) ?: p1); return 0 }
            }).also { core = it }
        }
        try { if (c.isRunning) c.stopLoop() } catch (e: Throwable) { }
        var port = 0
        if (Helper.needs(n)) port = helperUp(g, n)
        else Core.log("Connecting to server " + (if (n.locked) "•••" else SshTransport.hostPort(n.addr, n.port)) + " " + n.label)
        if (!alive(g)) throw Stopped()
        Core.log(SshLog.customDns(Core.dns(this)))
        Core.log("Starting DNS forwarder")
        Core.tetherSkip = false
        val more = helper?.ports?.drop(1) ?: listOf()
        val share = Store.flag(this, "share", false)
        try { c.startLoop(Core.config(this, n, true, port, more), fd.fd) }
        catch (e: Throwable) { if (!share || e is Stopped) throw e; Core.log("Proxy tethering: " + (e.message ?: "could not open its ports")) }
        if (!c.isRunning && share && alive(g)) {
            // The tethering ports could not be opened (taken by another app): connect without
            // tethering instead of failing the whole VPN.
            Core.tetherSkip = true
            Core.log("Proxy tethering is off for this connection: its ports are busy. Close the other VPN/proxy app or change the ports in Settings")
            try { if (c.isRunning) c.stopLoop() } catch (e: Throwable) { }
            c.startLoop(Core.config(this, n, true, port, more), fd.fd)
        }
        if (!c.isRunning) throw Exception("Xray did not start")
        if (share && !Core.tetherSkip) {
            // Proxy tethering inbounds (the only local proxy listeners in this architecture;
            // they bind 0.0.0.0 for hotspot devices, there is no 127.0.0.1 HTTP proxy).
            Core.log("HTTP proxy listening on 0.0.0.0:" + Core.tetherHttp)
            Core.log("SOCKS proxy listening on 0.0.0.0:" + Core.tetherSocks)
        }
        if (!alive(g)) { try { c.stopLoop() } catch (e: Throwable) { }; throw Stopped() }
        Core.running = c
        connected(n)
    }

    private fun connected(n: Node) {
        Core.go(Core.ON)
        Core.log("VPN service started")
        Core.log("Connected")
        if (Store.flag(this, "share", false) && n.type == "ovpn") Core.log("Proxy tethering works with Xray / SSH configs, not OpenVPN")
        if (Store.flag(this, "share", false) && n.type != "ovpn" && !Core.tetherSkip) {
            val ips = Core.hotspotIps()
            if (ips.isEmpty()) Core.log("Proxy tethering on: turn on the hotspot, then see Settings → Proxy tethering")
            else {
                val socksPort = Core.tetherSocks
                val httpPort = Core.tetherHttp
                Core.log("Proxy tethering enabled")
                for (ip in ips) {
                    Core.log("Proxy tethering · Type: HTTP, Address: " + ip + ":" + httpPort)
                    Core.log("Proxy tethering · Type: SOCKS, Address: " + ip + ":" + socksPort)
                }
                Core.log(if (Store.flag(this, "share_auth", false)) "Proxy tethering · login " + Store.shareUser(this) + " (password in Settings)"
                    else "Proxy tethering · no password (anyone on the hotspot can use it)")
            }
        }
        Core.log("Checking UDP support...")
        val h = helper
        if (h != null && (n.type == "ssh" || n.type == "socks")) {
            // Real udpgw probe off the connect path: opens 127.0.0.1:<udpgw port> on
            // the server and round-trips a DNS datagram before claiming UDP works.
            Thread {
                val line = try { h.probeUdp() } catch (e: Exception) { null }
                Core.log(line ?: SshLog.udpInfo(n.type, n.net))
            }.apply { isDaemon = true }.start()
        } else Core.log(SshLog.udpInfo(n.type, n.net))
        foreground("Connected")
        QuickTile.refresh(this)
        RexWidget.refresh(this)
    }

    /** Apps that use the VPN: all but this app (its engines go out directly), or the per-app choice. */
    private fun apps(b: Builder) {
        val mode = Store.str(this, "apps_mode", "off")
        val apps = Store.selectedApps(Store.str(this, "apps", ""), packageName)
        if (mode == "only") {
            // Empty selection is refused in session() before this; never fall back to all apps here.
            for (a in apps) try { b.addAllowedApplication(a) } catch (e: Exception) { }
        }
        else {
            b.addDisallowedApplication(packageName)
            if (mode == "bypass") for (a in apps) try { b.addDisallowedApplication(a) } catch (e: Exception) { }
        }
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
        b.setConfigureIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
    }

    private fun establishXray(n: Node): ParcelFileDescriptor {
        Core.log("Preparing VPN routes")
        Core.log("VPN routes: 0.0.0.0/0, ::/0 · MTU " + Core.mtu(this) + " · DNS " + Core.dns(this).joinToString(", "))
        val b = Builder()
        b.setSession(n.name.ifEmpty { "ReX Tunnel" })
        b.setMtu(Core.mtu(this))
        b.addAddress("10.10.14.1", 30)
        b.addRoute("0.0.0.0", 0)
        // IPv6 always enters the TUN: with IPv6 on it is tunnelled, with it off Xray has no IPv6
        // outbound for it (UseIPv4), so it is blocked instead of leaking around the VPN.
        b.addAddress("fd66:6:6::1", 126); b.addRoute("::", 0)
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
                if (AuthFail.isAuth(m) || m.contains("missing") || m.contains("public key", true)) throw Fatal(m)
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
            if (AuthFail.isAuth(m) || m.contains("missing") || m.contains("not supported") || m.contains("Options error")) throw Fatal(m)
            throw e
        }
        if (!alive(g)) { o.stop(); throw Stopped() }
        if (Core.state != Core.ON) connected(n)
    }

    /** OpenVPN asks for the VPN interface with its address, routes and DNS: make it, close the old one after. */
    private fun openOvpnTun(g: Int, n: Node, s: Ovpn.Spec): ParcelFileDescriptor? = synchronized(lock) {
        if (!alive(g)) return null
        try {
            Core.log("Preparing VPN routes")
            Core.log(SshLog.customDns(s.dns.ifEmpty { Core.dns(this) }))
            val b = Builder()
            b.setSession(n.name.ifEmpty { "ReX Tunnel" })
            b.setMtu(s.mtu.coerceIn(1280, 1500))
            b.addAddress(s.ip, s.prefix)
            if (s.ip6.isNotEmpty()) try { b.addAddress(s.ip6, s.prefix6) } catch (e: Exception) { }
            else try { b.addAddress("fd66:6:6::1", 126); b.addRoute("::", 0) } catch (e: Exception) { }   // no IPv6 from the server: block it, do not leak it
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
                    if (!Core.auto(this)) { shutdown("Network changed and auto reconnect is off: disconnected"); return }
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
                "engine" -> {
                    if (Core.auto(this)) reconnect(g, n, "Connection lost, reconnecting…")
                    else { shutdown("Connection lost and auto reconnect is off: disconnected"); return }
                    continue
                }
            }
            val h = helper; val o = ovpn
            if ((h != null && !h.alive) || (o != null && !o.alive)) {
                if (Core.auto(this)) reconnect(g, n, "Connection lost, reconnecting…")
                else { shutdown("Connection lost and auto reconnect is off: disconnected"); return }
                fails = 0; continue
            }
            if (o == null && Core.auto(this) && ++k % Battery.healthEvery(screenOn()) == 0 && Core.state == Core.ON && !pinging) {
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
            try { connectOnce(g, n); acquireWakeLock(); Core.log("Reconnected"); return }
            catch (e: Stopped) { return }
            catch (e: Throwable) {
                if (!alive(g)) return
                t++
                val rm = e.message ?: ""
                val wait = RetryWait.ms(this)
                if (e is Fatal) { Core.log(if (AuthFail.isAuth(rm)) rm else "Reconnect failed: $rm"); shutdown(null, retry = false); return }
                if (RetryWait.exhausted(t, RetryWait.max(this))) {
                    Core.log(if (AuthFail.isAuth(rm)) rm else "Reconnect failed: $rm")
                    shutdown("Could not reconnect after $t tries. Tap connect to try again (Settings → Reconnect tries).", retry = false); return
                }
                Core.log(if (AuthFail.isAuth(rm)) rm else "Reconnect failed: " + rm + " · again in ${wait / 1000} s (try $t)")
                if (RetryWait.longWait(t)) releaseWakeLock()
                if (!pause(g, wait, wakeOnNet = true)) return
                events.removeIf { it == "net" || it == "wake" }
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
    // Daily usage history bookkeeping (deltas since the last save)
    private var savedRx = 0L; private var savedTx = 0L
    private var onSec = 0L; private var savedOnSec = 0L
    private var contSec = 0L; private var histPeak = 0L

    /** Every second: speed and data of what your apps send through the config (Xray's own counters, or OpenVPN's). */
    private fun meter(g: Int) {
        savedBytes = 0; savedRx = 0; savedTx = 0; onSec = 0; savedOnSec = 0; contSec = 0; histPeak = 0
        Core.sessRx = 0; Core.sessTx = 0; Core.histSavedRx = 0; Core.histSavedTx = 0; peak = 1
        try { core?.queryAllOutboundTrafficStats() } catch (e: Throwable) { }   // start from zero
        Thread {
            var k = 0
            var orx = -1L; var otx = -1L
            while (alive(g)) {
                val awake = screenOn()
                val secs = Battery.meterSecs(awake)
                Thread.sleep(secs * 1000L)
                if (!alive(g)) break
                var r = 0L; var t = 0L; var dr = 0L; var dt = 0L
                val o = ovpn
                if (o != null) {
                    // counters restart on an OpenVPN reconnect: a step back is not negative traffic
                    if (orx >= 0 && o.rx >= orx && o.tx >= otx) { r = o.rx - orx; t = o.tx - otx }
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
                if (!alive(g)) break   // a dead session's meter must not write into the next session
                Core.rxSpeed = r / secs; Core.txSpeed = t / secs; directRx = dr / secs; directTx = dt / secs
                Core.sessRx += r; Core.sessTx += t
                if ((r + t) / secs > histPeak) histPeak = (r + t) / secs
                if (Core.state == Core.ON) { onSec += secs; contSec += secs }
                else if (Core.state == Core.OFF) contSec = 0
                if (Core.state == Core.ON) notifySpeed()
                k += secs
                if (k % 30 < secs) saveUsage(g)
                // live ping: ⚡ in the log (every 2 s, written to the log), or Game mode (every 4 s, shown only)
                val game = Core.game(this)
                // battery: no live/game ping while the screen is off
                if (awake && (Core.live && k % 2 == 0 || game && !Core.live && k % 4 == 0) && o == null && Core.state == Core.ON && !pinging) {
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

    @Synchronized private fun saveUsage(g: Int = gen) {
        if (g != gen || profId.isEmpty()) return
        val total = Core.sessRx + Core.sessTx
        Store.addUsed(this, profId, Core.sessRx - savedRx, Core.sessTx - savedTx)   // ↓/↑ split for the config row
        savedBytes = total
        // Same deltas into the daily history (server/protocol split for the
        // Usage card). Locked configs record only a generic name.
        val node = Store.profiles(this).firstOrNull { it.id == profId }?.node
        val server = node?.displayName ?: Core.name
        val proto = node?.label?.trim('(', ')') ?: ""
        Store.recordUsage(this, Core.sessRx - savedRx, Core.sessTx - savedTx,
            onSec - savedOnSec, contSec, histPeak, server, proto)
        savedRx = Core.sessRx; savedTx = Core.sessTx; savedOnSec = onSec
        Core.histSavedRx = savedRx; Core.histSavedTx = savedTx
    }

    private var peak = 1L
    @Volatile private var flagCodeCache: String? = null
    @Volatile private var flagForId = ""
    @Volatile private var flagBusy = false

    /** Country code for the notification flag: name first, cached lookup next, locked = name only.
     *  Null = unknown, shown as the plain globe. */
    private fun notifFlagCode(): String? {
        val prof = Store.selected(this)
        val n = prof?.node
        Geo.codeFromName(n?.name)?.let { return it }
        if (prof == null || n == null || n.locked || Lock.isLockedLink(prof.link)) return null
        if (flagForId == prof.id) flagCodeCache?.let { return it }
        val host = n.addr.trim(); if (host.isEmpty()) return null
        val cached = Store.geoCache(this, host)
        if (cached?.code != null) { flagForId = prof.id; flagCodeCache = cached.code; return cached.code }
        if (!flagBusy) {
            flagBusy = true
            Thread {
                val code = Geo.lookupCode(host)
                Store.putGeoCache(this, host, code)
                flagForId = prof.id; flagCodeCache = code; flagBusy = false
                if (Core.state == Core.ON) notifySpeed()
            }.start()
        }
        return cached?.code
    }

    private var flagBmpKey = ""
    private var flagBmp: Bitmap? = null

    /** Small plain rectangular flag for the card's right side (Ali: plain
     *  flag, not round, no border): the flag emoji drawn as-is on a
     *  transparent rectangle — no circle clip, no disc, no ring.
     *  Cached — redrawn only when the flag changes, never per second. */
    private fun plainFlag(emoji: String): Bitmap? {
        if (emoji == flagBmpKey) flagBmp?.let { return it }
        val bmp = try {
            val w = 128; val h = 96   // rectangular, like a real flag
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val cv = Canvas(b)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.textSize = h.toFloat()
            var glyph = emoji
            var bounds = Rect().also { p.getTextBounds(glyph, 0, glyph.length, it) }
            if (bounds.width() <= 0) {   // glyph missing on this device: globe instead
                glyph = Geo.GLOBE
                bounds = Rect().also { p.getTextBounds(glyph, 0, glyph.length, it) }
            }
            if (bounds.width() > 0 && bounds.height() > 0) {
                // Fit the whole emoji inside the rectangle (contain, never
                // cropped into a circle) and centre it.
                val scale = minOf(w.toFloat() / bounds.width(), h.toFloat() / bounds.height())
                cv.translate(w / 2f, h / 2f); cv.scale(scale, scale)
                cv.drawText(glyph, -bounds.exactCenterX(), -bounds.exactCenterY(), p)
            }
            b
        } catch (e: Throwable) { null }
        flagBmpKey = emoji; flagBmp = bmp
        return bmp
    }

    /** Custom notification card, NekoBox-style: config name + Proxy/Direct lines on the
     *  left, plain rectangular flag on the right. Totals + timer stay in the decorated header
     *  (subText + chronometer), so the card carries no redundant totals line.
     *  Text colours are set explicitly for the system dark/light card (defaults rendered too dark). */
    private fun cardViews(name: String, text: String, waiting: Boolean = false): RemoteViews {
        val rv = RemoteViews(packageName, R.layout.notif_wave)
        val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        rv.setTextViewText(R.id.n_title, name)
        rv.setTextViewText(R.id.n_text, text)
        rv.setTextColor(R.id.n_title, if (night) 0xFFFFFFFF.toInt() else 0xFF14181F.toInt())
        rv.setTextColor(R.id.n_text, if (night) 0xFFD9DEE8.toInt() else 0xFF3A4152.toInt())
        plainFlag(Geo.flag(notifFlagCode()))?.let { rv.setImageViewBitmap(R.id.n_flag, it) }
        return rv
    }
    @Volatile private var directRx = 0L
    @Volatile private var directTx = 0L

    /** "[Group] config name" (no group shown for the Default list) — the card's name line. */
    private fun nameTitle(): String {
        val p = Store.selected(this)
        val g = p?.group?.let { id -> if (id == "default") null else Store.groups(this).firstOrNull { it.id == id }?.name }
        val n = Core.name.ifEmpty { "ReX Tunnel" }
        return if (g.isNullOrEmpty()) n else "[$g] $n"
    }

    /** Flag emoji + name, for the plain (non-custom-card) notification title. */
    private fun title(): String = Geo.flag(notifFlagCode()) + "  " + nameTitle()

    private var lastNotifKey = ""

    private fun screenOn(): Boolean = try {
        (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
    } catch (e: Throwable) { true }

    private fun notifySpeed() {
        if (!on || !NotifGate.shouldShow(Core.state)) return
        // Battery: no notification work at all while the screen is off (the system
        // chronometer keeps the timer by itself); lastNotifKey stays stale, so the
        // first tick after screen-on reposts fresh content.
        val interactive = try {
            (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
        } catch (e: Throwable) { true }
        if (!interactive) return
        val dn = Core.rxSpeed; val up = Core.txSpeed
        val sp = maxOf(dn, up); if (sp > peak) peak = sp
        val px = notifSpeedLine("Proxy", Store.size(up) + "/s", Store.size(dn) + "/s")
        val dc = notifSpeedLine("Direct", Store.size(directTx) + "/s", Store.size(directRx) + "/s")
        val sub = "↑ " + Store.size(Core.sessTx) + "  ↓ " + Store.size(Core.sessRx)
        val t = title()
        // …and none for unchanged content.
        val key = t + "|" + px + "|" + dc + "|" + sub
        if (!NotifGate.shouldPost(interactive, key != lastNotifKey)) return
        lastNotifKey = key
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val b = builder(t, px)
        b.setSubText(sub)   // header keeps session totals; chronometer keeps the timer
        if (Store.flag(this, "nspeed", true)) {
            try {
                val rv = cardViews(nameTitle(), px + "\n" + dc)
                b.setStyle(Notification.DecoratedCustomViewStyle())
                    .setCustomContentView(rv).setCustomBigContentView(rv)
            } catch (e: Throwable) {
                b.setStyle(Notification.BigTextStyle().bigText(px + "\n" + dc))   // OEM fallback
            }
        } else b.setStyle(Notification.BigTextStyle().bigText(px + "\n" + dc))
        // Re-check right before posting: a disconnect that landed while this
        // card was being built must not leave a standing notification.
        if (!on || !NotifGate.shouldShow(Core.state)) return
        nm.notify(1, b.build())
    }

    // ---------------------------------------------------------------- stop

    /**
     * Disconnect. The session ends at once (state, notification, buttons); engines and Xray are stopped on a
     * background thread, so a slow engine can never freeze the app. Every engine program is killed for sure.
     */
    private fun shutdown(why: String?, manual: Boolean = false, revoked: Boolean = false, retry: Boolean = true,
                         keepForeground: Boolean = false, beginToken: Int? = null) {
        // Kill switch: an unplanned drop keeps the TUN up blackholing traffic (engines stopped,
        // routes retained) instead of leaking direct. Manual disconnect always releases it.
        if (Core.shouldBlock(Core.killSwitch(this), manual, revoked) && (tun != null || sessionNode != null)) {
            var h: Helper? = null; var o: Ovpn? = null; var c: CoreController? = null
            synchronized(lock) {
                if (on) { saveUsage() }
                gen++
                on = true
                h = helper; helper = null; o = ovpn; ovpn = null; c = core; core = null
                if (tun == null) sessionNode?.let { n -> try { tun = establishXray(n) } catch (e: Throwable) { } }
            }
            unwatchNetwork(); unwatchScreen(); events.clear()
            Core.running = null
            Core.rxSpeed = 0; Core.txSpeed = 0; Core.livePing = -1
            releaseWakeLock()
            if (why != null) Core.log(why)
            Core.name = ""; Core.quiet = false; Core.mask = listOf()
            Core.go(Core.BLOCKED)
            Core.log("🛡 Kill switch: VPN dropped — internet is BLOCKED (no leak). " +
                if (retry && Core.auto(this)) "Reconnecting…" else "Tap disconnect to restore internet, or connect again.")
            foreground("🛡 Kill switch: traffic blocked")
            QuickTile.refresh(this); RexWidget.refresh(this)
            Thread {
                try { h?.stop() } catch (e: Throwable) { }
                try { o?.stop() } catch (e: Throwable) { }
                try { c?.stopLoop() } catch (e: Throwable) { }
            }.start()
            if (retry && Core.auto(this)) Thread {
                Thread.sleep(10_000)
                if (on && Core.state == Core.BLOCKED) begin()
            }.apply { isDaemon = true }.start()
            return
        }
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
        releaseWakeLock()
        Core.running = null
        Core.testProxyPort = 0; Core.testProxyUser = ""; Core.testProxyPass = ""
        Core.rxSpeed = 0; Core.txSpeed = 0; Core.livePing = -1
        // Session over: reason line, then the separator line once, so the next
        // connect's logs are visibly a new session. Repeated shutdowns (state
        // already OFF) add nothing; the kill-switch BLOCKED path above returns
        // earlier without a separator because that session has not ended yet.
        if (Core.state != Core.OFF) {
            Core.go(Core.OFF)
            if (why != null) Core.log(why)
            Core.logDisconnectSeparator()
        }
        Core.name = ""; Core.quiet = false; Core.mask = listOf()
        if (!keepForeground) {
            try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (e: Throwable) { }
            // Explicit cancel too: speed reposts use nm.notify(1), which can
            // outlive stopForeground and stand there after disconnect.
            try { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(1) } catch (e: Throwable) { }
        }
        lastNotifKey = ""
        QuickTile.refresh(this)
        RexWidget.refresh(this)
        Thread {
            try { h?.stop() } catch (e: Throwable) { }
            try { o?.stop() } catch (e: Throwable) { }
            try { c?.stopLoop() } catch (e: Throwable) { }
            try { t?.close() } catch (e: Throwable) { }
            // Switch: old engines are fully stopped now, so the new config
            // can connect without the teardown killing it. A STOP (or a
            // newer Switch) meanwhile bumps switchSeq and cancels this.
            if (switchShouldBegin(beginToken, switchSeq, on)) {
                foreground("Connecting…")
                begin()
            } else if (!on) {
                Procs.stopAll()
                try { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(1) } catch (e: Throwable) { }
                try { stopSelf() } catch (e: Throwable) { }
            }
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
        val t = if (Core.name.isEmpty()) "ReX Tunnel" else title()
        val b = builder(t, text)
        if (Store.flag(this, "nspeed", true)) try {
            val rv = cardViews(if (Core.name.isEmpty()) "ReX Tunnel" else nameTitle(), text, waiting = Core.state != Core.ON)
            b.setStyle(Notification.DecoratedCustomViewStyle()).setCustomContentView(rv).setCustomBigContentView(rv)
        } catch (e: Throwable) { }
        val n = b.build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, n)
    }
}
