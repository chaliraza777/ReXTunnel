package com.rex.tunnel

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder

/** One server config: VLESS, VMess, Trojan, Shadowsocks, Hysteria2 or WireGuard (all run by the Xray core). */
class Node {
    var type = "vless"          // vless | vmess | trojan | ss | hy2 | wg | udp (UDP Custom) | dnstt | vay | slip (SSH over a DNS tunnel)
    var name = ""
    var lockBlob = ""           // rext:// locked config: the sealed link (what is saved and shared)
    var lock: org.json.JSONObject? = null
    val locked get() = lockBlob.isNotEmpty()
    var addr = ""
    var port = 443
    var id = ""                 // UUID, or password for trojan / ss
    var method = ""             // ss cipher, or vmess security
    var flow = ""
    var net = "tcp"             // tcp | ws | grpc | xhttp | httpupgrade
    var path = ""
    var host = ""
    var mode = ""               // xhttp mode / grpc multi
    var sec = "none"            // none | tls | reality
    var sni = ""
    var fp = ""
    var alpn = ""
    var pbk = ""
    var sid = ""
    var spx = ""
    var pcs = ""                // pinned certificate sha256 (ReXUI)
    var insecure = false
    var obfs = ""               // hy2: salamander password
    var hop = ""                // hy2: port hopping range, e.g. 20000-30000
    var wgIp = ""               // wg: this phone's tunnel address, e.g. 10.66.0.2/32
    var psk = ""                // wg: preshared key
    var mtu = 1420              // wg
    var ns = ""                 // dns tunnels: the tunnel domain (NS)
    var res = "1.1.1.1:53"      // dns tunnels: the DNS resolver
    var dnsMode = "udp"         // dns tunnels: udp | dot | doh (how the queries reach the resolver)
    var rtype = "txt"           // VayDNS: record type (must match the server)
    var qlen = 0                // VayDNS: max query name length, 0 = default
    var rps = 0                 // VayDNS: queries per second, 0 = unlimited
    var keep = 400              // Slipstream: QUIC keep-alive (ms)
    var cc = "bbr"              // Slipstream: congestion control (bbr | dcubic); BBR is much faster over DNS
    var authMode = false        // Slipstream: --authoritative
    var gso = false             // Slipstream: --gso
    var fast = false            // SlowDNS / V2Ray+DNS: run the VayDNS engine in dnstt-compatible mode (tunable, often faster)
    var venc = "none"           // VLESS Encryption (ReXUI "VLESS Encryption"): "none" or the client key string
    var extra = ""              // XHTTP extra (JSON, from the link)
    var par = 1                 // DNS tunnels: parallel tunnels (more resolvers / sessions, Xray spreads connections)
    /** All resolvers (the resolver box can hold several, comma separated). */
    val resList: List<String> get() = res.split(',', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("1.1.1.1:53") }

    val label: String get() {
        if (type == "hy2") return "(Hysteria2" + (if (hop.isNotEmpty()) " + hop" else "") + ")"
        if (type == "wg") return "(WireGuard)"
        if (type == "ovpn") return "(OpenVPN " + net.uppercase() + ")"
        if (type == "udp") return "(UDP Custom)"
        if (type in DNS) return "(SSH · " + DNS[type] + ")"
        if (type == "v2dns") return "(V2Ray + DNS)"
        if (type == "socks") return "(SOCKS5" + (if (sec == "tls") " + TLS" else "") + ")"
        if (type == "http") return "(HTTP proxy" + (if (sec == "tls") " + TLS" else "") + ")"
        val t = mapOf("vless" to "VLESS", "vmess" to "VMess", "trojan" to "Trojan", "ss" to "Shadowsocks")[type] ?: type
        val n = if (net == "tcp" || net == "raw") "" else " " + net.uppercase()
        val s = when (sec) { "tls" -> " + TLS"; "reality" -> " + Reality"; else -> if (type == "vless" && venc != "none" && venc.isNotEmpty()) " + Encryption" else if (type == "vless" || type == "trojan") " · no TLS" else "" }
        return "($t$n$s)"
    }

    /** Back to a share link (vless://, vmess://, trojan://, ss://). */
    fun toLink(): String {
        if (locked) return lockBlob
        val nm = enc(name)
        if (type == "ovpn") return "ovpn://" + Base64.encodeToString(extra.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING) + "#$nm"
        if (type == "vmess") {
            val o = JSONObject().put("v", "2").put("ps", name).put("add", addr).put("port", port.toString()).put("id", id).put("aid", "0")
                .put("scy", method.ifEmpty { "auto" }).put("net", net).put("type", "none").put("host", host).put("path", path)
                .put("tls", if (sec == "tls") "tls" else "").put("sni", sni).put("alpn", alpn).put("fp", fp)
            return "vmess://" + Base64.encodeToString(o.toString().toByteArray(), Base64.NO_WRAP)
        }
        if (type == "hy2") {
            val q = LinkedHashMap<String, String>()
            if (sni.isNotEmpty()) q["sni"] = sni
            q["insecure"] = if (insecure) "1" else "0"
            if (pcs.isNotEmpty()) q["pinSHA256"] = pcs
            if (obfs.isNotEmpty()) { q["obfs"] = "salamander"; q["obfs-password"] = obfs }
            val ui = id.split(':').joinToString(":") { enc(it) }
            return "hysteria2://$ui@${hostPart()}:$port" + (if (hop.isNotEmpty()) ",$hop" else "") + "/?" + q.entries.joinToString("&") { it.key + "=" + enc(it.value) } + "#$nm"
        }
        if (type in TUNNELS) {
            val ui = id.split(':').joinToString(":") { enc(it) }
            val q = LinkedHashMap<String, String>()
            q["ns"] = ns; q["res"] = res
            if (pbk.isNotEmpty()) q["pubkey"] = pbk
            if (dnsMode != "udp") q["mode"] = dnsMode
            if (rtype != "txt") q["rt"] = rtype
            if (qlen > 0) q["ql"] = qlen.toString()
            if (rps > 0) q["rps"] = rps.toString()
            if (keep != 400) q["ka"] = keep.toString()
            if (cc != "bbr") q["cc"] = cc
            if (authMode) q["auth"] = "1"
            if (gso) q["gso"] = "1"
            if (fast) q["fe"] = "1"
            if (par > 1) q["par"] = par.toString()
            return "rexdns://$type/$ui@${hostPart()}?" + q.entries.joinToString("&") { it.key + "=" + enc(it.value) } + "#$nm"
        }
        if (type == "udp") {
            val ui = id.split(':').joinToString(":") { enc(it) }
            return "udpcustom://${hostPart()}:$port@$ui#$nm"   // same order as the panel line: host:port@user:pass
        }
        if (type == "wg") {
            val q = LinkedHashMap<String, String>()
            q["publickey"] = pbk
            q["address"] = wgIp
            if (psk.isNotEmpty()) q["presharedkey"] = psk
            q["mtu"] = mtu.toString()
            return "wireguard://${enc(id)}@${hostPart()}:$port?" + q.entries.joinToString("&") { it.key + "=" + enc(it.value) } + "#$nm"
        }
        if (type == "socks" || type == "http") {
            val q = if (sec == "tls") "?security=tls" + (if (sni.isNotEmpty()) "&sni=" + enc(sni) else "") else ""
            val ui = if (id.isEmpty()) "" else if (type == "socks") Base64.encodeToString(id.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING) + "@" else id.split(':').joinToString(":") { enc(it) } + "@"
            return "$type://$ui${hostPart()}:$port$q#$nm"
        }
        if (type == "ss") {
            val ui = Base64.encodeToString("$method:$id".toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)
            return "ss://$ui@${hostPart()}:$port#$nm"
        }
        val q = LinkedHashMap<String, String>()
        if (type == "vless") q["encryption"] = venc.ifEmpty { "none" }
        if (flow.isNotEmpty()) q["flow"] = flow
        q["security"] = sec
        if (sni.isNotEmpty()) q["sni"] = sni
        if (fp.isNotEmpty()) q["fp"] = fp
        if (alpn.isNotEmpty()) q["alpn"] = alpn
        if (pbk.isNotEmpty()) q["pbk"] = pbk
        if (sid.isNotEmpty()) q["sid"] = sid
        if (spx.isNotEmpty()) q["spx"] = spx
        if (pcs.isNotEmpty()) q["pcs"] = pcs
        if (insecure) q["allowInsecure"] = "1"
        q["type"] = net
        if (host.isNotEmpty()) q["host"] = host
        if (net == "grpc") { if (path.isNotEmpty()) q["serviceName"] = path } else if (path.isNotEmpty()) q["path"] = path
        if (mode.isNotEmpty()) q["mode"] = mode
        if (extra.isNotEmpty()) q["extra"] = extra
        val qs = q.entries.joinToString("&") { it.key + "=" + enc(it.value) }
        return "$type://${enc(id)}@${hostPart()}:$port?$qs#$nm"
    }

    private fun hostPart() = if (addr.contains(':') && !addr.startsWith("[")) "[$addr]" else addr

    /** Xray outbound (tag "proxy"). localPort > 0: a local helper (SSH over a DNS tunnel, UDP Custom) gives SOCKS there. */
    fun outbound(mux: Boolean, fragment: Boolean, localPort: Int = 0): JSONObject {
        if (localPort > 0 && type == "v2dns") {
            // V2Ray + DNS: VLESS (no TLS, the DNS tunnel is encrypted) to the local dnstt port; Mux keeps it to one stream
            val s = JSONObject().put("address", "127.0.0.1").put("port", localPort).put("id", id).put("encryption", "none")
            return JSONObject().put("tag", "proxy").put("protocol", "vless").put("settings", s)
                .put("streamSettings", JSONObject().put("network", "raw"))
                .put("mux", JSONObject().put("enabled", true).put("concurrency", 16).put("xudpConcurrency", 16).put("xudpProxyUDP443", "reject"))
        }
        if (localPort > 0) return JSONObject().put("tag", "proxy").put("protocol", "socks")
            .put("settings", JSONObject().put("address", "127.0.0.1").put("port", localPort))
        if (type == "hy2") {
            val t = JSONObject().put("serverName", sni.ifEmpty { addr }).put("alpn", JSONArray(listOf("h3")))
            if (pcs.isNotEmpty()) t.put("pinnedPeerCertSha256", pcs)
            val st = JSONObject().put("network", "hysteria").put("security", "tls").put("tlsSettings", t)
                .put("hysteriaSettings", JSONObject().put("version", 2).put("auth", id))
            val masks = JSONArray()
            if (obfs.isNotEmpty()) masks.put(JSONObject().put("type", "salamander").put("settings", JSONObject().put("password", obfs)))
            if (hop.isNotEmpty()) masks.put(JSONObject().put("type", "udphop").put("settings", JSONObject().put("mode", "intervallocal,intervalremote").put("interval", "30").put("remotePorts", hop)))
            if (masks.length() > 0) st.put("finalmask", JSONObject().put("udp", masks))
            return JSONObject().put("tag", "proxy").put("protocol", "hysteria")
                .put("settings", JSONObject().put("version", 2).put("address", addr).put("port", port)).put("streamSettings", st)
        }
        if (type == "wg") {
            val peer = JSONObject().put("publicKey", pbk).put("endpoint", hostPart() + ":" + port).put("allowedIPs", JSONArray(listOf("0.0.0.0/0", "::/0")))
            if (psk.isNotEmpty()) peer.put("preSharedKey", psk)
            return JSONObject().put("tag", "proxy").put("protocol", "wireguard").put("settings", JSONObject().put("secretKey", id)
                .put("address", JSONArray(wgIp.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { if (it.contains('/')) it else "$it/32" }))
                .put("peers", JSONArray().put(peer)).put("mtu", mtu).put("noKernelTun", true))
        }
        val s = JSONObject().put("address", addr).put("port", port)
        when (type) {
            "vless" -> { s.put("id", id).put("encryption", venc.ifEmpty { "none" }); if (flow.isNotEmpty()) s.put("flow", flow) }
            "socks", "http" -> if (id.isNotEmpty()) s.put("user", id.substringBefore(':')).put("pass", id.substringAfter(':', ""))
            "vmess" -> s.put("id", id).put("security", method.ifEmpty { "auto" })
            "trojan" -> s.put("password", id)
            "ss" -> s.put("method", method).put("password", id)
        }
        val st = JSONObject().put("network", if (net == "tcp") "raw" else net)
        when (net) {
            "ws" -> st.put("wsSettings", JSONObject().put("path", path.ifEmpty { "/" }).put("host", host))
            "httpupgrade" -> st.put("httpupgradeSettings", JSONObject().put("path", path.ifEmpty { "/" }).put("host", host))
            "grpc" -> st.put("grpcSettings", JSONObject().put("serviceName", path).put("multiMode", mode == "multi"))
            "xhttp" -> st.put("xhttpSettings", JSONObject().put("path", path.ifEmpty { "/" }).put("host", host).put("mode", mode.ifEmpty { "auto" })
                .also { x -> if (extra.isNotEmpty()) try { x.put("extra", JSONObject(extra)) } catch (e: Exception) { } })
        }
        val name = sni.ifEmpty { host.ifEmpty { addr } }
        if (sec == "tls") {
            val t = JSONObject().put("serverName", name)
            if (fp.isNotEmpty()) t.put("fingerprint", fp)
            if (alpn.isNotEmpty()) t.put("alpn", JSONArray(alpn.split(',').map { it.trim() }.filter { it.isNotEmpty() }))
            if (pcs.isNotEmpty()) t.put("pinnedPeerCertSha256", pcs)   // Xray 26.11+: no allowInsecure, a pin instead
            st.put("security", "tls").put("tlsSettings", t)
        } else if (sec == "reality") {
            st.put("security", "reality").put("realitySettings", JSONObject().put("serverName", name).put("fingerprint", fp.ifEmpty { "chrome" })
                .put("publicKey", pbk).put("shortId", sid).put("spiderX", spx))
        }
        if (fragment) st.put("sockopt", JSONObject().put("dialerProxy", "fragment"))
        val o = JSONObject().put("tag", "proxy").put("protocol", if (type == "ss") "shadowsocks" else type).put("settings", s).put("streamSettings", st)
        if (mux && flow.isEmpty() && net != "xhttp" && type in setOf("vless", "vmess", "trojan")) o.put("mux", JSONObject().put("enabled", true).put("concurrency", 8).put("xudpConcurrency", 16).put("xudpProxyUDP443", "reject"))
        return o
    }

    /** VLESS / Trojan without TLS or Reality: Xray 26 refuses these to a public address, so they go through a local forwarder. */
    val plain: Boolean get() = ((type == "vless" && venc.ifEmpty { "none" } == "none") || type == "trojan" || type == "socks" || type == "http") && sec == "none"

    /** The same config, aimed at a local forwarder (127.0.0.1:p) that passes the bytes to the real server. */
    fun viaLocal(p: Int): Node {
        val n = parse(toLink()) ?: return this
        if (n.host.isEmpty() && n.net != "tcp" && n.net != "grpc") n.host = addr
        n.addr = "127.0.0.1"; n.port = p
        return n
    }

    fun toJson(): JSONObject = JSONObject().put("link", toLink())

    companion object {
        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        fun dec(s: String?): String = try { URLDecoder.decode(s ?: "", "UTF-8") } catch (e: Exception) { s ?: "" }

        private fun b64(s: String): String? = try {
            val t = s.trim().replace('-', '+').replace('_', '/')
            String(Base64.decode(t + "=".repeat((4 - t.length % 4) % 4), Base64.DEFAULT), Charsets.UTF_8)
        } catch (e: Exception) { null }

        /** Read a share link. Null if it is not one we know. */
        fun parse(link0: String): Node? {
            val link = link0.trim()
            return try {
                when {
                    link.startsWith("vmess://") -> vmess(link)
                    link.startsWith("vless://") || link.startsWith("trojan://") -> std(link)
                    link.startsWith("ss://") -> ss(link)
                    link.startsWith("hysteria2://") || link.startsWith("hy2://") -> hy2(link)
                    link.startsWith("wireguard://") || link.startsWith("wg://") -> wg(link)
                    link.startsWith("slipnet://") -> slipnet(link)
                    link.startsWith("rexdns://") -> rexdns(link)
                    link.startsWith("ovpn://") -> ovpnConf(b64(link.substringAfter("://").substringBefore('#')) ?: return null, dec(link.substringAfter('#', "")))
                    link.startsWith("rext://") -> Lock.open(link)?.let { o -> parse(o.optString("l"))?.also { n -> if (n.locked) return null; n.lockBlob = link.substringBefore('#'); n.lock = o } }
                    link.startsWith("socks://") || link.startsWith("socks5://") || link.startsWith("http://") -> proxy(link)
                    link.startsWith("udpcustom://") -> udpLine(link.substringAfter("://").substringBefore('#'), dec(link.substringAfter('#', "")))
                    !link.contains("://") && link.contains('@') -> udpLine(link, "")
                    else -> null
                }
            } catch (e: Exception) { null }
        }

        private fun vmess(link: String): Node? {
            val j = JSONObject(b64(link.substring(8)) ?: return null)
            val n = Node()
            n.type = "vmess"
            n.name = j.optString("ps")
            n.addr = j.optString("add")
            n.port = j.optString("port").toIntOrNull() ?: 443
            n.id = j.optString("id")
            n.method = j.optString("scy", "auto")
            n.net = j.optString("net", "tcp").ifEmpty { "tcp" }
            n.host = j.optString("host")
            n.path = j.optString("path")
            n.sec = if (j.optString("tls") == "tls") "tls" else "none"
            n.sni = j.optString("sni")
            n.alpn = j.optString("alpn")
            n.fp = j.optString("fp")
            return n
        }

        private fun std(link: String): Node? {
            val u = Uri.parse(link)
            val n = Node()
            n.type = u.scheme ?: return null
            n.id = dec(u.encodedUserInfo)
            n.addr = (u.host ?: return null).trim('[', ']')
            n.port = if (u.port > 0) u.port else 443
            n.name = dec(u.encodedFragment)
            fun q(k: String) = u.getQueryParameter(k) ?: ""
            n.flow = q("flow")
            n.sec = q("security").ifEmpty { if (n.type == "trojan") "tls" else "none" }
            n.sni = q("sni").ifEmpty { q("peer") }
            n.fp = q("fp")
            n.alpn = q("alpn")
            n.pbk = q("pbk")
            n.sid = q("sid")
            n.spx = q("spx")
            n.pcs = q("pcs")
            n.insecure = q("allowInsecure") == "1" || q("insecure") == "1"
            n.net = q("type").ifEmpty { "tcp" }.let { if (it == "raw") "tcp" else it }
            n.host = q("host")
            n.path = if (n.net == "grpc") q("serviceName") else q("path")
            n.mode = q("mode")
            n.extra = q("extra")
            if (n.type == "vless") n.venc = q("encryption").ifEmpty { "none" }
            return n
        }

        /** socks://base64(user:pass)@host:port#name (v2rayNG), socks5://user:pass@…, http://user:pass@host:port#name */
        private fun proxy(link: String): Node? {
            val u = Uri.parse(link)
            val n = Node()
            n.type = if (u.scheme == "http") "http" else "socks"
            n.addr = (u.host ?: return null).trim('[', ']')
            if (u.port <= 0) return null
            if (n.type == "http" && (u.path ?: "").trim('/').isNotEmpty()) return null   // a web / subscription link, not a proxy
            n.port = u.port
            val ui = u.encodedUserInfo ?: ""
            n.id = if (ui.isEmpty()) "" else if (ui.contains(':')) ui.split(':').joinToString(":") { dec(it) } else (b64(dec(ui))?.takeIf { it.contains(':') } ?: dec(ui))
            n.sec = if (u.getQueryParameter("security") == "tls") "tls" else "none"
            n.sni = u.getQueryParameter("sni") ?: ""
            n.name = dec(u.encodedFragment)
            return n
        }

        /** hysteria2://user:pass@host:443[,20000-30000]/?sni=&insecure=&pinSHA256=&obfs=salamander&obfs-password=#name */
        private fun hy2(link: String): Node? {
            val n = Node()
            n.type = "hy2"
            var b = link.substringAfter("://")
            if (b.contains('#')) { n.name = dec(b.substringAfter('#')); b = b.substringBefore('#') }
            val qs = if (b.contains('?')) b.substringAfter('?') else ""
            b = b.substringBefore('?').trimEnd('/')
            val at = b.lastIndexOf('@')
            if (at < 0) return null
            n.id = b.substring(0, at).split(':').joinToString(":") { dec(it) }
            var hp = b.substring(at + 1)
            val ports: String
            if (hp.startsWith("[")) { n.addr = hp.substring(1, hp.indexOf(']')); ports = hp.substringAfter("]:", "443") }
            else { n.addr = hp.substringBefore(':'); ports = hp.substringAfter(':', "443") }
            val first = ports.split(',').first()
            n.port = first.substringBefore('-').toIntOrNull() ?: 443
            n.hop = ports.split(',').drop(1).joinToString(",").ifEmpty { if (first.contains('-')) first else "" }
            val q = qs.split('&').filter { it.contains('=') }.associate { it.substringBefore('=') to dec(it.substringAfter('=')) }
            n.sni = q["sni"] ?: q["peer"] ?: ""
            n.insecure = q["insecure"] == "1"
            n.pcs = (q["pinSHA256"] ?: "").replace(":", "").lowercase()
            if ((q["obfs"] ?: "") == "salamander") n.obfs = q["obfs-password"] ?: ""
            if (n.addr.isEmpty() || n.id.isEmpty()) return null
            return n
        }

        /** wireguard://privatekey@host:port?publickey=&address=&presharedkey=&mtu=#name */
        private fun wg(link: String): Node? {
            val u = Uri.parse(link.replaceFirst("wg://", "wireguard://"))
            val n = Node()
            n.type = "wg"
            n.id = dec(u.encodedUserInfo)
            n.addr = (u.host ?: return null).trim('[', ']')
            n.port = if (u.port > 0) u.port else 51820
            n.name = dec(u.encodedFragment)
            fun q(k: String) = u.getQueryParameter(k) ?: ""
            n.pbk = q("publickey").ifEmpty { q("publicKey") }
            n.wgIp = q("address").ifEmpty { q("ip") }
            n.psk = q("presharedkey")
            n.mtu = q("mtu").toIntOrNull() ?: 1420
            if (n.id.isEmpty() || n.pbk.isEmpty()) return null
            return n
        }

        /** SSH over SlowDNS (DNSTT), VayDNS or Slipstream. */
        val DNS = linkedMapOf("dnstt" to "SlowDNS", "vay" to "VayDNS", "slip" to "Slipstream")
        /** Every DNS tunnel type: the SSH ones and V2Ray + DNS (VLESS inside dnstt, ReXUI "DNS users"). */
        val TUNNELS = LinkedHashMap(DNS).also { it["v2dns"] = "V2Ray + DNS" }
        val RTYPES = listOf("txt", "cname", "a", "aaaa", "mx", "ns", "srv", "caa", "null")

        /** slipnet:// link from ReXUI / SlipGate (base64 of fields joined by |): the SSH-over-DNS kinds. */
        private fun slipnet(link: String): Node? {
            val f = (b64(link.substringAfter("://").substringBefore('#')) ?: return null).split('|')
            if (f.size < 20) return null
            val n = Node()
            n.type = when (f[2]) { "slipstream" -> "slip"; "vaydns" -> "vay"; "dnstt" -> "dnstt"; else -> return null }
            if (!f[1].endsWith("_ssh")) return null
            n.ns = f[3]
            n.res = f[4].split(':').take(2).joinToString(":").ifEmpty { "1.1.1.1:53" }
            n.pbk = f[11]
            n.id = f[12] + ":" + f[13]
            n.addr = f[19].ifEmpty { f[3] }
            n.port = f[17].toIntOrNull() ?: 22
            if (n.type == "slip") { n.keep = f[6].toIntOrNull()?.coerceIn(100, 65000) ?: 400; if (f[7] == "bbr" || f[7] == "dcubic") n.cc = f[7] }
            if (n.type == "vay") f.getOrNull(37)?.lowercase()?.takeIf { it in RTYPES }?.let { n.rtype = it }
            n.name = f[12] + " · " + DNS[n.type]
            if (n.ns.isEmpty() || f[12].isEmpty()) return null
            return n
        }

        /** Our own link: rexdns://dnstt/user:pass@server?ns=&res=&pubkey=#name */
        private fun rexdns(link: String): Node? {
            val u = Uri.parse(link)
            val n = Node()
            n.type = u.host ?: return null
            if (n.type !in TUNNELS) return null
            val rest = (u.encodedPath ?: "").trimStart('/')
            val at = rest.lastIndexOf('@')
            if (at < 0) return null
            n.id = rest.substring(0, at).split(':').joinToString(":") { dec(it) }
            n.addr = dec(rest.substring(at + 1))
            fun q(k: String) = u.getQueryParameter(k) ?: ""
            n.ns = q("ns"); n.res = q("res").ifEmpty { "1.1.1.1:53" }; n.pbk = q("pubkey")
            n.dnsMode = q("mode").ifEmpty { "udp" }; n.rtype = q("rt").ifEmpty { "txt" }
            n.qlen = q("ql").toIntOrNull() ?: 0; n.rps = q("rps").toIntOrNull() ?: 0
            n.keep = q("ka").toIntOrNull() ?: 400; n.cc = q("cc").ifEmpty { "bbr" }; n.authMode = q("auth") == "1"; n.gso = q("gso") == "1"
            n.fast = q("fe") == "1"; n.par = (q("par").toIntOrNull() ?: 1).coerceIn(1, 4)
            n.name = dec(u.encodedFragment)
            return if (n.ns.isEmpty()) null else n
        }

        /** UDP Custom (HTTP Custom format): host:1-65535@user:pass, or host:36712@user:pass. */
        fun udpLine(line: String, name: String): Node? {
            val t = line.trim()
            val at = t.indexOf('@')
            if (at < 0) return null
            var hp = t.substring(0, at); var auth = t.substring(at + 1)
            // Older links were written the other way round (user:pass@host:port): put the host back on the left.
            fun looksHost(x: String): Boolean {
                val h = if (x.startsWith("[")) x.substring(1, (x.indexOf(']') + 1).coerceAtLeast(1)) else x.substringBefore(':')
                return h.contains('.') || x.startsWith("[")
            }
            if (!looksHost(hp) && looksHost(auth)) { val k = hp; hp = auth; auth = k }
            if (!auth.contains(':')) return null
            val n = Node()
            n.type = "udp"
            n.id = auth.split(':').joinToString(":") { dec(it) }
            if (hp.startsWith("[")) { n.addr = hp.substring(1, hp.indexOf(']')) } else n.addr = hp.substringBefore(':')
            val ps = if (hp.startsWith("[")) hp.substringAfter("]:", "") else hp.substringAfter(':', "")
            n.port = if (ps.isEmpty() || ps.contains('-')) 36712 else ps.toIntOrNull() ?: 36712   // a range = any port; ReXUI listens on 36712
            if (n.addr.isEmpty() || n.addr.contains(' ')) return null
            n.name = name.ifEmpty { n.id.substringBefore(':') + " · UDP Custom" }
            return n
        }

        /** A WireGuard .conf ([Interface] + [Peer]). */
        fun wgConf(t: String, name: String = "WireGuard"): Node? {
            if (!t.contains("[Interface]", true) || !t.contains("[Peer]", true)) return null
            val n = Node()
            n.type = "wg"
            n.name = name
            var sec = ""
            for (l0 in t.lines()) {
                val l = l0.trim()
                if (l.startsWith("[")) { sec = l.lowercase(); continue }
                if (!l.contains('=')) continue
                val k = l.substringBefore('=').trim().lowercase(); val v = l.substringAfter('=').trim()
                if (sec == "[interface]") when (k) { "privatekey" -> n.id = v; "address" -> n.wgIp = v; "mtu" -> n.mtu = v.toIntOrNull() ?: 1420 }
                if (sec == "[peer]") when (k) {
                    "publickey" -> n.pbk = v; "presharedkey" -> n.psk = v
                    "endpoint" -> { n.addr = v.substringBeforeLast(':').trim('[', ']'); n.port = v.substringAfterLast(':').toIntOrNull() ?: 51820 }
                }
            }
            if (n.id.isEmpty() || n.pbk.isEmpty() || n.addr.isEmpty()) return null
            return n
        }

        private fun ss(link: String): Node? {
            val n = Node()
            n.type = "ss"
            var body = link.substring(5)
            val hash = body.indexOf('#')
            if (hash >= 0) { n.name = dec(body.substring(hash + 1)); body = body.substring(0, hash) }
            body = body.substringBefore('?').substringBefore('/')
            val at = body.lastIndexOf('@')
            val (ui, hp) = if (at >= 0) {
                val user = dec(body.substring(0, at))
                (if (user.contains(':')) user else b64(user) ?: return null) to body.substring(at + 1)
            } else {
                val all = b64(body) ?: return null
                val a = all.lastIndexOf('@')
                if (a < 0) return null
                all.substring(0, a) to all.substring(a + 1)
            }
            n.method = ui.substringBefore(':')
            n.id = ui.substringAfter(':')
            n.addr = hp.substringBeforeLast(':').trim('[', ']')
            n.port = hp.substringAfterLast(':').toIntOrNull() ?: return null
            return n
        }

        /** An OpenVPN .ovpn file (as the panel gives it): kept whole, run as it is. Name from its first comment line. */
        fun ovpnConf(text: String, name: String): Node? {
            val t = text.replace("\r", "")
            val ls = t.lines().map { it.trim() }
            val rem = ls.firstOrNull { it.startsWith("remote ") }?.split(Regex("\\s+")) ?: return null
            if (!(t.contains("<ca>") || ls.any { it.startsWith("ca ") }) || ls.none { it == "client" || it.startsWith("tls-client") || it.startsWith("pull") }) return null
            val n = Node()
            n.type = "ovpn"
            n.extra = t.trim() + "\n"
            val px = ls.firstOrNull { it.startsWith("http-proxy ") }?.split(Regex("\\s+"))
            n.addr = (px?.getOrNull(1) ?: rem.getOrNull(1) ?: "").trim('[', ']')
            n.port = (px?.getOrNull(2) ?: rem.getOrNull(2))?.toIntOrNull() ?: 1194
            val proto = (rem.getOrNull(3) ?: ls.firstOrNull { it.startsWith("proto ") }?.substringAfter("proto ")?.trim() ?: "udp").lowercase()
            n.net = if (proto.startsWith("tcp") || px != null) "tcp" else "udp"
            n.name = name.ifEmpty { ls.firstOrNull { it.startsWith("#") && it.length > 2 }?.trimStart('#', ' ')?.take(60) ?: ("OpenVPN " + n.addr) }
            return n
        }

        /** All links in a text (one per line), or in its base64 form (subscriptions). */
        fun parseMany(text: String): List<Node> {
            ovpnConf(text, "")?.let { return listOf(it) }
            wgConf(text)?.let { return listOf(it) }
            var t = text.trim()
            if (!t.contains("://")) {
                val direct = t.lines().mapNotNull { udpLine(it, "") }
                if (direct.isNotEmpty()) return direct
                t = b64(t.replace("\n", "").replace("\r", "")) ?: return listOf()
            }
            return t.split('\n', '\r', ' ').mapNotNull { if (it.contains("://") || (it.contains('@') && it.contains(':'))) parse(it) else null }
        }
    }
}
