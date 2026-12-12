package com.rex.tunnel

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** VPN state, the log, and the Xray config builder. One process, so the screens read this directly. */
object Core {
    const val OFF = 0
    const val CONNECTING = 1
    const val ON = 2

    @Volatile var state = OFF
    @Volatile var since = 0L
    var name = ""
    val logs = ArrayList<String>()
    private val listeners = ArrayList<() -> Unit>()
    val main = Handler(Looper.getMainLooper())
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun listen(f: () -> Unit) { listeners.add(f) }
    fun unlisten(f: () -> Unit) { listeners.remove(f) }
    fun changed() = main.post { listeners.toList().forEach { it() } }

    /** Locked config running: these words are hidden in the log; quiet = only short status lines. */
    @Volatile var mask: List<String> = listOf()
    @Volatile var quiet = false
    private val QUIET_OK = listOf("Connected", "Connecting", "Disconnected", "Reconnect", "Connection lost", "Ping", "Locked", "Note", "VPN permission", "No config", "Starting", "[ping]", "Proxy tethering")

    fun log(s0: String) {
        if (quiet && QUIET_OK.none { s0.startsWith(it) }) return
        var s = s0
        for (m in mask) if (m.length >= 3) s = s.replace(m, "•••", true)
        synchronized(logs) {
            logs.add("[" + fmt.format(Date()) + "] " + s)
            while (logs.size > 400) logs.removeAt(0)
        }
        changed()
    }

    fun go(s: Int) { state = s; if (s == ON) since = System.currentTimeMillis(); changed() }

    // ---- settings ----
    fun mtu(c: Context) = (Store.str(c, "mtu", "1500").toIntOrNull() ?: 1500).coerceIn(1280, 9000).let { if (game(c)) minOf(it, 1400) else it }

    /** Game mode: low ping first. Mux, Fragment and the QUIC block are skipped, smaller packets (MTU 1400). */
    fun game(c: Context) = Store.flag(c, "game", false)
    private fun mux(c: Context) = Store.flag(c, "mux", false) && !game(c)
    /** Auto-reconnect (default on): retry every 3 s after a failure, restart when the server stops answering. */
    fun auto(c: Context) = Store.flag(c, "autore", true)
    fun testUrl(c: Context) = Store.str(c, "testurl", "https://www.gstatic.com/generate_204")

    // live traffic of this connection (set by the VPN service every second)
    @Volatile var rxSpeed = 0L
    @Volatile var txSpeed = 0L
    @Volatile var sessRx = 0L
    @Volatile var sessTx = 0L
    @Volatile var livePing = -1
    @Volatile var live = false

    /** This phone's addresses on Wi-Fi / hotspot (what other devices type as the proxy). */
    fun hotspotIps(): List<String> = try {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") && !it.name.startsWith("rmnet") && !it.name.startsWith("ccmni") && !it.name.startsWith("dummy") }
            .flatMap { i -> i.inetAddresses.toList().filterIsInstance<java.net.Inet4Address>().map { it.hostAddress ?: "" } }.filter { it.isNotEmpty() }.distinct()
    } catch (e: Exception) { listOf() }

    fun dns(c: Context) = listOf(Store.str(c, "dns1", "1.1.1.1"), Store.str(c, "dns2", "1.0.0.1")).filter { it.isNotBlank() }

    /** Full Xray config. tun = with the TUN inbound (VPN), else outbounds only (ping test). */
    fun config(c: Context, n: Node, tun: Boolean, localPort: Int = 0, more: List<Int> = listOf()): String {
        val frag = Store.flag(c, "frag", false) && !game(c)
        val o = JSONObject()
        o.put("log", JSONObject().put("loglevel", Store.str(c, "loglevel", "warning")))
        o.put("stats", JSONObject())
        o.put("policy", JSONObject()
            .put("levels", JSONObject().put("8", JSONObject().put("handshake", 4).put("connIdle", 300).put("uplinkOnly", 1).put("downlinkOnly", 1)))
            .put("system", JSONObject().put("statsOutboundUplink", true).put("statsOutboundDownlink", true)))
        val sniff = JSONObject().put("enabled", Store.flag(c, "sniff", true)).put("destOverride", JSONArray(listOf("http", "tls", "quic"))).put("routeOnly", true)
        val ins = JSONArray()
        if (tun) {
            ins.put(JSONObject().put("tag", "tun").put("protocol", "tun")
                .put("settings", JSONObject().put("name", "xray0").put("MTU", mtu(c)).put("userLevel", 8)).put("sniffing", sniff))
            val share = Store.flag(c, "share", false)
            // The local SOCKS / HTTP ports are opened only for proxy tethering. Otherwise any app on the phone could
            // find them (VPN detection) or use them to get around the per-app choice.
            if (share) ins.put(JSONObject().put("tag", "socks").put("listen", if (share) "0.0.0.0" else "127.0.0.1")
                .put("port", Store.str(c, "socks", "10808").toIntOrNull() ?: 10808).put("protocol", "socks")
                .put("settings", JSONObject().put("auth", "noauth").put("udp", true).put("userLevel", 8)).put("sniffing", sniff))
            // HTTP proxy too (phones and TVs on the hotspot often only have an HTTP proxy setting)
            if (share) ins.put(JSONObject().put("tag", "http").put("listen", if (share) "0.0.0.0" else "127.0.0.1")
                .put("port", Store.str(c, "http", "10809").toIntOrNull() ?: 10809).put("protocol", "http")
                .put("settings", JSONObject().put("userLevel", 8)).put("sniffing", sniff))
        }
        o.put("inbounds", ins)
        val outs = JSONArray()
        val tcpOnly = localPort > 0 && n.type in setOf("dnstt", "vay", "slip")   // SSH carries TCP only
        val rules = JSONArray()
        val plain = n.plain && localPort == 0
        // VLESS / Trojan without TLS (your own server, e.g. port 80 / CDN): Xray 26 only allows them to a local address.
        // So the config points at 127.0.0.1, and its connection is dialed through "fwd-out", which redirects it to the
        // real server. No extra port, and it works for the ping test too.
        val pob = (if (plain) n.viaLocal(80) else n).outbound(mux(c), frag && !plain && localPort == 0 && n.type !in setOf("hy2", "wg"), localPort)
        if (plain) {
            val st = pob.optJSONObject("streamSettings") ?: JSONObject().also { pob.put("streamSettings", it) }
            st.put("sockopt", (st.optJSONObject("sockopt") ?: JSONObject()).put("dialerProxy", "fwd-out"))
        }
        if (localPort == 0 && n.type !in setOf("hy2", "wg")) {
            val st = pob.optJSONObject("streamSettings") ?: JSONObject().also { pob.put("streamSettings", it) }
            st.put("sockopt", (st.optJSONObject("sockopt") ?: JSONObject()).put("tcpKeepAliveIdle", 30).put("tcpKeepAliveInterval", 15))
        }
        outs.put(pob)
        // parallel DNS tunnels: one outbound per local port, Xray spreads the connections over them
        more.forEachIndexed { i, mp -> outs.put(n.outbound(mux(c), false, mp).put("tag", "proxy-" + (i + 2))) }
        if (plain) outs.put(JSONObject().put("tag", "fwd-out").put("protocol", "freedom")
            .put("settings", JSONObject().put("redirect", (if (n.addr.contains(':')) "[" + n.addr + "]" else n.addr) + ":" + n.port).put("domainStrategy", "UseIP")))
        if (tcpOnly || tun) outs.put(JSONObject().put("tag", "dns-out").put("protocol", "dns")
            .put("settings", JSONObject().put("nonIPQuery", if (tcpOnly) "reject" else "skip"))
            .also { d -> if (!tcpOnly) d.put("streamSettings", JSONObject().put("sockopt", JSONObject().put("dialerProxy", "proxy"))) })   // other lookups also go through the tunnel
        outs.put(JSONObject().put("tag", "direct").put("protocol", "freedom").put("settings", JSONObject().put("domainStrategy", "UseIP")))
        outs.put(JSONObject().put("tag", "block").put("protocol", "blackhole"))
        if (frag) outs.put(JSONObject().put("tag", "fragment").put("protocol", "freedom")
            .put("settings", JSONObject().put("fragment", JSONObject().put("packets", Store.str(c, "frag_p", "tlshello"))
                .put("length", Store.str(c, "frag_l", "50-100")).put("interval", Store.str(c, "frag_i", "10-20")))))
        o.put("outbounds", outs)
        val ds = if (tcpOnly) dns(c).map { "tcp://$it" } else dns(c)   // SSH carries TCP only: DNS over TCP
        o.put("dns", JSONObject().put("servers", JSONArray(ds)).put("queryStrategy", if (Store.flag(c, "ipv6", false)) "UseIP" else "UseIPv4"))
        if (tcpOnly || tun) rules.put(JSONObject().put("type", "field").put("network", "udp").put("port", "53").put("outboundTag", "dns-out"))
        userRules(c, rules)
        if (Store.flag(c, "quic", false) && !game(c)) rules.put(JSONObject().put("type", "field").put("network", "udp").put("port", "443").put("outboundTag", "block"))
        if (Store.flag(c, "lan", true)) rules.put(JSONObject().put("type", "field").put("outboundTag", "direct")
            .put("ip", JSONArray(listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8", "169.254.0.0/16", "fc00::/7", "fe80::/10"))))
        val rt = JSONObject().put("domainStrategy", Store.str(c, "dstrat", "AsIs"))
        if (more.isNotEmpty()) {
            rules.put(JSONObject().put("type", "field").put("network", "tcp,udp").put("balancerTag", "tunnels"))
            rt.put("balancers", JSONArray().put(JSONObject().put("tag", "tunnels").put("selector", JSONArray().put("proxy")).put("strategy", JSONObject().put("type", "roundRobin"))))
        }
        o.put("routing", rt.put("rules", rules))
        return o.toString()
    }

    @Volatile private var envReady = false
    @Synchronized fun env(c: Context) {
        if (envReady) return
        try { libv2ray.Libv2ray.initCoreEnv(c.filesDir.absolutePath, ""); envReady = true; log("Xray core " + libv2ray.Libv2ray.checkVersionX()) } catch (e: Throwable) { log("Xray core: " + (e.message ?: "error")) }
    }

    /** Self-signed TLS (allowInsecure in the link): Xray now wants the certificate pin instead, so read it from the server once and keep it. */
    fun pinned(c: Context, p: Profile): Node? {
        val n = p.node ?: return null
        env(c)
        if (n.sec != "tls" || !n.insecure || n.pcs.isNotEmpty()) return n
        val r = try {
            JSONObject(libv2ray.Libv2ray.fetchTlsCertSha256(JSONObject().put("address", n.addr).put("port", n.port)
                .put("serverName", n.sni.ifEmpty { n.host.ifEmpty { n.addr } }).put("timeoutMs", 8000).toString()))
        } catch (e: Throwable) { JSONObject().put("error", e.message ?: "error") }
        val sha = r.optString("sha256")
        if (sha.isEmpty()) { log("Could not read the server certificate: " + r.optString("error")); return n }
        n.pcs = sha
        val all = Store.profiles(c)
        all.firstOrNull { it.id == p.id }?.link = n.toLink()
        Store.saveProfiles(c, all)
        log("Pinned the server certificate (" + sha.take(12) + "…)")
        return n
    }

    /** Real delay through the config (ms), -1 when it does not connect. */
    fun ping(c: Context, n: Node): Int = pingWhy(c, n).first

    /** Delay (ms) and a short reason when it fails, for the small label in the list. */
    fun pingWhy(c: Context, n: Node): Pair<Int, String> {
        if (Helper.needs(n)) return helperPing(c, n)
        if (n.type == "ovpn") return tcpPing(n)
        return try {
            env(c)
            val ms = libv2ray.Libv2ray.measureOutboundDelay(config(c, n, false), testUrl(c)).toInt()
            ms to (if (ms > 0) "" else "timeout")
        } catch (e: Throwable) {
            val m = e.message ?: e.javaClass.simpleName
            log("Ping " + n.name + ": " + m.take(160))
            -1 to when {
                m.contains("without TLS", true) -> "no TLS: blocked by Xray"
                m.contains("timeout", true) || m.contains("deadline", true) -> "timeout"
                m.contains("refused", true) -> "refused"
                m.contains("no such host", true) || m.contains("lookup", true) -> "DNS error"
                m.contains("certificate", true) || m.contains("x509", true) -> "certificate error"
                m.contains("config", true) -> "config error"
                else -> "error"
            }
        }
    }

    /** OpenVPN: time to open a TCP connection to the server (or its HTTP proxy). */
    private fun tcpPing(n: Node): Pair<Int, String> {
        if (n.net != "tcp") return -1 to "UDP: connect to test"
        return try {
            val a = java.net.InetSocketAddress(java.net.InetAddress.getByName(n.addr), n.port)
            var best = -1
            repeat(2) {
                val t0 = System.nanoTime()
                java.net.Socket().use { it.connect(a, 5000) }
                val ms = ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
                if (best < 0 || ms < best) best = ms
            }
            best to ""
        } catch (e: java.net.UnknownHostException) { -1 to "DNS error" } catch (e: java.net.ConnectException) { -1 to "refused" } catch (e: Exception) { -1 to "timeout" }
    }

    private val helperSlots = java.util.concurrent.Semaphore(2)

    /** DNS tunnels and UDP Custom: start the engine for a moment (quietly), measure through it, stop it. */
    private fun helperPing(c: Context, n: Node): Pair<Int, String> {
        helperSlots.acquire()
        val h = Helper.of(c, n, true) ?: run { helperSlots.release(); return -1 to "unknown type" }
        return try {
            env(c)
            h.start()
            val ms = libv2ray.Libv2ray.measureOutboundDelay(config(c, n, false, h.port), testUrl(c)).toInt()
            ms to (if (ms > 0) "" else "timeout")
        } catch (e: Throwable) {
            val m = e.message ?: ""
            -1 to when {
                m.contains("login", true) || m.contains("Auth", true) -> "login failed"
                m.contains("did not start") || m.contains("stopped") -> "tunnel failed"
                m.contains("public key", true) -> "no public key"
                m.contains("timeout", true) || m.contains("deadline", true) -> "timeout"
                else -> "failed"
            }
        } finally { try { h.stop() } catch (e: Throwable) { }; helperSlots.release() }
    }

    /** Delay of a real request through the running VPN (local socks inbound), ms. */
    /** The running Xray (set by the VPN service): pings go through it directly, no local port needed. */
    @Volatile var running: libv2ray.CoreController? = null

    fun tunnelPing(c: Context, tries: Int = 1): Int {
        val k = running ?: return -1
        var best = -1
        repeat(tries) {
            try { val ms = k.measureDelay(testUrl(c)).toInt(); if (ms > 0 && (best < 0 || ms < best)) best = ms } catch (e: Throwable) { }
        }
        return best
    }

    // ---------------------------------------------------------------- rules (sidebar → Rules)

    val geoFile get() = "geosite.dat"
    fun hasGeo(c: Context) = java.io.File(c.filesDir, geoFile).length() > 100_000

    /** Download the domain lists for Block Ads (v2fly domain-list-community, ~2 MB). Returns an error or null. */
    fun downloadGeo(c: Context): String? = try {
        val tmp = java.io.File(c.filesDir, "$geoFile.part")
        val h = URL("https://github.com/v2fly/domain-list-community/releases/latest/download/dlc.dat").openConnection() as HttpURLConnection
        h.connectTimeout = 15000; h.readTimeout = 30000; h.instanceFollowRedirects = true
        h.setRequestProperty("User-Agent", "ReXTunnel")
        if (h.responseCode != 200) throw Exception("HTTP " + h.responseCode)
        h.inputStream.use { i -> tmp.outputStream().use { i.copyTo(it) } }
        if (tmp.length() < 100_000) { tmp.delete(); throw Exception("download incomplete") }
        tmp.renameTo(java.io.File(c.filesDir, geoFile))
        null
    } catch (e: Exception) { e.message ?: "download failed" }

    /** "a.com, b.com 1.2.3.0/24 geosite:x" → domains and IPs for an Xray rule. */
    private fun ruleList(t: String): Pair<List<String>, List<String>> {
        val doms = mutableListOf<String>(); val ips = mutableListOf<String>()
        for (w in t.split(Regex("[\\s,;]+")).map { it.trim().trim('.') }.filter { it.isNotEmpty() }) {
            when {
                Regex("^[0-9a-fA-F:.]+(/\\d+)?$").matches(w) && (w.contains(':') || w.count { it == '.' } == 3) -> ips.add(w)
                w.startsWith("geosite:") -> { if (geoReady) doms.add(w) }
                w.contains(':') -> doms.add(w)   // domain: full: regexp: keyword:
                else -> doms.add("domain:" + w.lowercase())
            }
        }
        return doms to ips
    }
    @Volatile private var geoReady = false

    private fun userRules(c: Context, rules: JSONArray) {
        geoReady = hasGeo(c)
        fun add(t: String, out: String) {
            val (d, i) = ruleList(t)
            if (d.isNotEmpty()) rules.put(JSONObject().put("type", "field").put("domain", JSONArray(d)).put("outboundTag", out))
            if (i.isNotEmpty()) rules.put(JSONObject().put("type", "field").put("ip", JSONArray(i)).put("outboundTag", out))
        }
        add(Store.str(c, "r_proxy", ""), "proxy")    // always through the VPN (wins over the rest)
        add(Store.str(c, "r_block", ""), "block")
        if (Store.flag(c, "r_ads", false) && geoReady) rules.put(JSONObject().put("type", "field").put("domain", JSONArray().put("geosite:category-ads-all")).put("outboundTag", "block"))
        // torrent: TCP only. On UDP the sniffer can take game traffic for torrent (PUBG etc. would break)
        if (Store.flag(c, "r_bt", false)) rules.put(JSONObject().put("type", "field").put("network", "tcp").put("protocol", JSONArray().put("bittorrent")).put("outboundTag", "block"))
        add(Store.str(c, "r_direct", ""), "direct")
        val local = mutableListOf<String>()
        if (Store.flag(c, "r_sa", false)) local.add("regexp:\\.sa$")
        if (Store.flag(c, "r_pk", false)) local.add("regexp:\\.pk$")
        if (local.isNotEmpty()) rules.put(JSONObject().put("type", "field").put("domain", JSONArray(local)).put("outboundTag", "direct"))
    }

    /** Download a subscription and read its links. A self-signed panel certificate is trusted on first use and pinned. */
    /** upload, download, total, expire from the last subscription fetch (null if the server did not send them). */
    @Volatile var subInfo: LongArray? = null

    fun fetchSub(url: String, pin: String): Pair<List<Node>, String> {
        subInfo = null
        fun get(tm: javax.net.ssl.X509TrustManager?): String {
            val c = URL(url).openConnection() as HttpURLConnection
            if (tm != null && c is javax.net.ssl.HttpsURLConnection) {
                val ctx = javax.net.ssl.SSLContext.getInstance("TLS")
                ctx.init(null, arrayOf(tm), null)
                c.sslSocketFactory = ctx.socketFactory
                c.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
            }
            c.connectTimeout = 15000
            c.readTimeout = 20000
            c.setRequestProperty("User-Agent", "ReXTunnel")
            try {
                if (c.responseCode != 200) throw Exception("HTTP " + c.responseCode)
                subInfo = c.getHeaderField("Subscription-Userinfo")?.let { h ->
                    val m = h.split(";").mapNotNull { kv -> kv.split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim().lowercase() to (it[1].trim().toDoubleOrNull()?.toLong() ?: 0L) } }.toMap()
                    longArrayOf(m["upload"] ?: 0, m["download"] ?: 0, m["total"] ?: 0, m["expire"] ?: 0)
                }
                return c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            } finally { c.disconnect() }
        }
        if (pin.isEmpty()) try { return Node.parseMany(get(null)) to "" } catch (e: javax.net.ssl.SSLException) { }
        var seen = ""
        val tm = object : javax.net.ssl.X509TrustManager {
            override fun checkClientTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) {
                val d = java.security.MessageDigest.getInstance("SHA-256").digest(chain!![0].encoded).joinToString("") { "%02x".format(it) }
                seen = d
                if (pin.isNotEmpty() && d != pin) throw java.security.cert.CertificateException("The panel certificate changed")
            }
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = arrayOf()
        }
        return Node.parseMany(get(tm)) to seen
    }
}
