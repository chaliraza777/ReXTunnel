package com.rex.tunnel

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.UUID

/** Edit a config (or write a new one by hand). Host / SNI may only be your own server (same domain or IP as the address). */
class EditActivity : Base() {
    private lateinit var n: Node
    private var pid: String? = null
    private var group = "default"
    private var origSni = ""
    private var origHost = ""
    private lateinit var pane: LinearLayout
    private val f = HashMap<String, EditText>()
    private lateinit var msg: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pid = intent.getStringExtra("id")
        val p = pid?.let { id -> Store.profiles(this).firstOrNull { it.id == id } }
        n = p?.node ?: Node().also { it.type = intent.getStringExtra("type") ?: "vless"; if (it.type == "ssh") it.mode = "tls"; if (it.type == "trojan") it.sec = "tls"; if (it.type == "udp") it.port = 36712; if (it.type == "ss") it.method = "2022-blake3-aes-128-gcm"; if (it.type == "wg") it.port = 51820 }
        if (n.locked) { toast("Locked config: it can't be edited"); finish(); return }
        group = p?.group ?: (intent.getStringExtra("group") ?: "default")
        origSni = n.sni; origHost = n.host

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        val bar = LinearLayout(this)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(8), dp(12), dp(8), dp(8))
        bar.addView(top("✕") { finish() })
        bar.addView(label(if (p == null) "New config" else "Edit config", 18f, C.text, true).also { it.setPadding(dp(8), 0, 0, 0) }, lp(0, WRAP, 1f))
        val pi = Ico(this, "paste"); pi.background = press(0, dp(22).toFloat()); pi.setOnClickListener { pasteIn() }
        bar.addView(pi, lp(dp(44), dp(44)))
        bar.addView(top("✓") { save() })
        root.addView(bar)
        pane = LinearLayout(this)
        pane.orientation = LinearLayout.VERTICAL
        pane.setPadding(dp(16), 0, dp(16), dp(40))
        val sv = ScrollView(this)
        sv.addView(pane)
        root.addView(sv, lp(MATCH, 0, 1f))
        root.safeArea()
        setContentView(root)
        draw()
    }

    private fun top(t: String, go: () -> Unit): TextView {
        val v = label(t, 22f, C.accent, true)
        v.gravity = Gravity.CENTER
        v.background = press(0, dp(22).toFloat())
        v.setOnClickListener { go() }
        v.layoutParams = lp(dp(44), dp(44))
        return v
    }

    private fun read() {
        fun g(k: String) = f[k]?.text?.toString()?.trim()
        g("name")?.let { n.name = it }
        g("addr")?.let { n.addr = it }
        g("port")?.toIntOrNull()?.let { n.port = it }
        g("id")?.let { n.id = it }
        g("method")?.let { n.method = it }
        g("flow")?.let { n.flow = it }
        g("venc")?.let { n.venc = it.ifEmpty { "none" } }
        g("path")?.let { n.path = it }
        g("host")?.let { n.host = it }
        g("sni")?.let { n.sni = it }
        g("fp")?.let { n.fp = it }
        g("alpn")?.let { n.alpn = it }
        g("pbk")?.let { n.pbk = it }
        g("sid")?.let { n.sid = it }
        g("obfs")?.let { n.obfs = it }
        g("hop")?.let { n.hop = it.replace(" ", "") }
        g("pcs")?.let { n.pcs = it.replace(":", "").lowercase() }
        g("wgip")?.let { n.wgIp = it }
        g("psk")?.let { n.psk = it }
        g("mtu")?.toIntOrNull()?.let { n.mtu = it }
        g("ns")?.let { n.ns = it }
        g("res")?.let { n.res = it.ifEmpty { "1.1.1.1:53" } }
        g("ql")?.toIntOrNull()?.let { n.qlen = it }
        g("rps")?.toIntOrNull()?.let { n.rps = it }
        g("keep")?.toIntOrNull()?.let { n.keep = it }
    }

    private fun title(t: String) = pane.addView(label(t, 13f, C.text, true).also { it.setPadding(dp(4), dp(14), 0, dp(5)) })
    private fun note(t: String) = pane.addView(label(t, 12f, C.muted).also { it.setPadding(dp(4), dp(4), 0, 0) })

    private fun field(k: String, title: String, v: String, num: Boolean = false, hint: String = "") {
        title(title)
        val e = input(hint, v, if (num) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        f[k] = e
        pane.addView(e)
    }

    /** One box with the current choice; tap it to pick another (like a dropdown). */
    private fun choice(title: String, opts: List<Pair<String, String>>, cur: String, set: (String) -> Unit) {
        title(title)
        val r = LinearLayout(this)
        r.gravity = Gravity.CENTER_VERTICAL
        r.background = press(C.card, dp(12).toFloat(), C.line, 1)
        r.setPadding(dp(14), dp(13), dp(14), dp(13))
        r.addView(label(opts.firstOrNull { it.first == cur }?.second ?: cur, 15f, C.text), lp(0, WRAP, 1f))
        r.addView(label("▾", 16f, C.accent))
        r.setOnClickListener {
            read()
            val names = opts.map { it.second }.toTypedArray()
            AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(names, opts.indexOfFirst { it.first == cur }) { d, w -> d.dismiss(); set(opts[w].first); draw() }
                .show()
        }
        pane.addView(r, lp(MATCH, WRAP))
    }

    /** A yes / no row with a switch. */
    private fun toggle(title: String, sub: String, on: Boolean, set: (Boolean) -> Unit) {
        val r = LinearLayout(this)
        r.gravity = Gravity.CENTER_VERTICAL
        r.setPadding(dp(4), dp(14), dp(4), dp(4))
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.addView(label(title, 14f, C.text, true))
        c.addView(label(sub, 12f, C.muted))
        r.addView(c, lp(0, WRAP, 1f))
        val sw = LinearLayout(this)
        sw.gravity = if (on) Gravity.END else Gravity.START
        sw.background = box(if (on) C.accent else C.line, dp(12).toFloat())
        sw.setPadding(dp(3), dp(3), dp(3), dp(3))
        sw.addView(android.view.View(this).also { it.background = box(-0x1, dp(9).toFloat()) }, lp(dp(18), dp(18)))
        r.addView(sw, lp(dp(44), dp(24)))
        r.setOnClickListener { read(); set(!on); draw() }
        pane.addView(r, lp(MATCH, WRAP))
    }

    /** Quick picks under a field. */
    private fun picks(k: String, vals: List<String>, multi: Boolean = false) {
        val hs = HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        val r = LinearLayout(this)
        r.setPadding(0, dp(6), 0, 0)
        for (v in vals) {
            val cur = f[k]?.text?.toString()?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: listOf()
            val c = chip(v, if (multi) v in cur else f[k]?.text?.toString() == v)
            c.setOnClickListener {
                if (!multi) { f[k]?.setText(v); return@setOnClickListener }
                val now = f[k]?.text?.toString()?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toMutableList() ?: mutableListOf()
                if (v in now) { if (now.size > 1) now.remove(v) } else now.add(v)
                f[k]?.setText(now.joinToString(", "))
                read(); draw()
            }
            r.addView(c, lp(WRAP, WRAP).also { it.marginEnd = dp(6) })
        }
        hs.addView(r)
        pane.addView(hs)
    }

    private fun draw() {
        pane.removeAllViews()
        f.clear()
        choice("Protocol", listOf("vless" to "VLESS", "vmess" to "VMess", "trojan" to "Trojan", "ss" to "Shadowsocks", "ssh" to "SSH (TLS / WS)", "socks" to "SOCKS5", "http" to "HTTP proxy", "hy2" to "Hysteria2", "wg" to "WireGuard", "udp" to "UDP Custom", "dnstt" to "SSH · SlowDNS (DNSTT)", "vay" to "SSH · VayDNS", "slip" to "SSH · Slipstream", "v2dns" to "V2Ray + DNS"), n.type) {
            val def = mapOf("wg" to 51820, "udp" to 36712, "socks" to 1080, "http" to 8080)
            if (n.port == (def[n.type] ?: 443)) n.port = def[it] ?: 443
            n.type = it
        }
        field("name", "Remarks", n.name, hint = "My server")
        if (n.type in Node.TUNNELS) { drawUdp(); return }   // DNS tunnels: no address / port, the domain is enough
        field("addr", "Server address", n.addr, hint = "vpn.example.com")
        field("port", "Port", n.port.toString(), true)
        if (n.type == "hy2" || n.type == "wg" || n.type == "udp") { drawUdp(); return }
        when (n.type) {
            "vless" -> { field("id", "UUID", n.id); field("flow", "Flow (empty or xtls-rprx-vision)", n.flow); field("venc", "Encryption (none, or the VLESS Encryption key from your panel)", n.venc.ifEmpty { "none" }) }
            "ssh" -> {
                field("id", "Username:password", n.id, hint = "user:password")
                val md = n.mode.takeIf { it in Node.SSHMODES } ?: "tls"
                choice("Connection", Node.SSHMODES.map { it.key to it.value + when (it.key) { "tls" -> " (port 443)"; "wstls" -> " (port 443 / 2083)"; else -> " (port 80 / 8880)" } }, md) { n.mode = it; draw() }
                val h = n.addr.ifEmpty { "your.server" }
                val nameOk = h.any { it.isLetter() } && !h.contains(':')
                if (md != "ws") locked("TLS (SNI)", if (nameOk) h else "No SNI (IP address)")
                if (md != "tls") locked("Payload", Node.sshPayload(h).replace("\r\n", "[crlf]\n").trimEnd())
                note("Locked: the best settings for your server are set by the app (SNI and Host = your server's own name).")
            }
            "socks", "http" -> { field("id", "Username:password (empty = no login)", n.id, hint = "user:password"); choice("Security", listOf("none" to "None", "tls" to "TLS"), n.sec) { n.sec = it }; if (n.sec == "tls") field("sni", "SNI (your server, empty = address)", n.sni) }
            "vmess" -> { field("id", "UUID", n.id); field("method", "Security (auto, aes-128-gcm, chacha20-poly1305, none)", n.method.ifEmpty { "auto" }) }
            "trojan" -> field("id", "Password", n.id)
            "ss" -> { field("method", "Method", n.method); field("id", "Password", n.id) }
        }
        if (n.type !in setOf("ss", "socks", "http", "ssh")) {
            choice("Transport", listOf("tcp" to "TCP", "ws" to "WebSocket", "grpc" to "gRPC", "xhttp" to "XHTTP", "httpupgrade" to "HTTPUpgrade"), n.net) { n.net = it }
            if (n.net != "tcp") {
                field("path", if (n.net == "grpc") "Service name" else "Path", n.path, hint = if (n.net == "grpc") "grpc" else "/")
                if (n.net != "grpc") field("host", "Host (your server, empty = address)", n.host)
            }
            choice("Security", listOf("none" to "None", "tls" to "TLS", "reality" to "Reality"), n.sec) { n.sec = it }
            if (n.sec != "none") {
                field("sni", "SNI (your server, empty = address)", n.sni)
                field("fp", "Fingerprint (chrome, firefox, safari…)", n.fp.ifEmpty { "chrome" })
                if (n.sec == "tls") field("alpn", "ALPN (h2,http/1.1)", n.alpn)
                if (n.sec == "reality") { field("pbk", "Public key", n.pbk); field("sid", "Short ID", n.sid) }
            }
        }
        msg = label("", 13f, C.red)
        msg.setPadding(dp(4), dp(14), 0, 0)
        pane.addView(msg)
        val raw = label("", 11f, C.muted)
        raw.typeface = android.graphics.Typeface.MONOSPACE
        raw.setTextIsSelectable(true)
        raw.setPadding(dp(4), dp(14), 0, 0)
        raw.text = try { n.toLink() } catch (e: Exception) { "" }
        pane.addView(label("Link", 12f, C.muted).also { it.setPadding(dp(4), dp(16), 0, 0) })
        pane.addView(raw)
        val b = button("✓  Save", true)
        b.setOnClickListener { save() }
        pane.addView(b, lp(MATCH, WRAP).also { it.topMargin = dp(18) })
    }

    /** Hysteria2 and WireGuard (UDP, run by Xray). */
    private fun drawUdp() {
        if (n.type == "hy2") {
            field("id", "Password (user:password)", n.id)
            field("sni", "SNI (your server, empty = address)", n.sni)
            field("hop", "Port hopping (empty = off, e.g. 20000-30000)", n.hop)
            field("obfs", "Obfuscation password (salamander, empty = off)", n.obfs)
            field("pcs", "Certificate pin SHA-256 (self-signed server)", n.pcs)
        } else if (n.type == "udp") {
            field("id", "Username:password", n.id, hint = "user:password")
        } else if (n.type in Node.TUNNELS) {
            field("ns", "Tunnel domain", n.ns, hint = "t.example.com")
            note(Node.TUNNELS[n.type] + " domain (the NS record of your server)")
            if (n.type != "slip") { field("pbk", "Public key", n.pbk, hint = "hex"); note("The server's public key (ReXUI: Settings → DNS)") }
            if (n.type != "slip") choice("DNS transport", listOf("udp" to "UDP", "dot" to "DoT (DNS over TLS)", "doh" to "DoH (DNS over HTTPS)"), n.dnsMode) { n.dnsMode = it }
            field("res", "DNS resolver(s)", n.res, hint = "1.1.1.1:53, 8.8.8.8:53")
            picks("res", if (n.dnsMode == "doh") listOf("https://cloudflare-dns.com/dns-query", "https://dns.google/dns-query") else listOf("1.1.1.1:53", "8.8.8.8:53", "9.9.9.9:53", "208.67.222.222:53", "1.0.0.1:53", "8.8.4.4:53"), true)
            note("IP or domain (host:port). Tap to add / remove: several resolvers, comma separated" + if (n.type == "slip") " — Slipstream uses them all at once (multipath)." else " — parallel tunnels use them in turn.")
            if (n.type != "slip") {
                choice("Parallel tunnels", listOf("1" to "1 (normal)", "2" to "2 · faster", "3" to "3 · faster", "4" to "4 · fastest"), n.par.toString()) { n.par = it.toInt() }
                note(if (n.type == "v2dns") "More tunnels at once = more speed for browsing and downloads (Xray spreads the connections)."
                    else "Each tunnel is one more SSH login: your user's connection limit must allow it.")
            }
            if (n.type == "dnstt" || n.type == "v2dns") {
                toggle("Fast engine", "VayDNS engine in dnstt mode: longer waits, more workers, query length below. Works with the same server.", n.fast) { n.fast = it; draw() }
                if (n.fast) choice("Query length", listOf("0" to "Default (101)", "60" to "60 · strict networks", "101" to "101 · balanced", "150" to "150", "200" to "200", "253" to "253 · maximum"), n.qlen.toString()) { n.qlen = it.toInt() }
            }
            when (n.type) {
                "vay" -> {
                    choice("Response record type", Node.RTYPES.map { it to it.uppercase() }, n.rtype) { n.rtype = it }
                    note("Must match the server. Try CNAME or A if TXT is blocked.")
                    choice("Query length", listOf("0" to "Default (101)", "60" to "60 · strict networks", "101" to "101 · balanced", "150" to "150", "200" to "200", "253" to "253 · maximum (fastest upload)"), n.qlen.toString()) { n.qlen = it.toInt() }
                    note("Longer queries carry more data each; lower it if the resolver drops them.")
                    field("rps", "Query rate limit (q/s, 0 = unlimited)", n.rps.toString(), true)
                }
                "dnstt", "v2dns" -> note("Record type: TXT (dnstt uses only TXT)")
                "slip" -> {
                    field("keep", "Keep-alive interval (ms)", n.keep.toString(), true)
                    choice("Congestion control", listOf("bbr" to "BBR (fast)", "dcubic" to "DCUBIC"), n.cc) { n.cc = it }
                    toggle("Authoritative mode", "The resolver above is your server itself (--authoritative)", n.authMode) { n.authMode = it }
                    toggle("GSO", "Generic Segmentation Offload, faster on some phones (--gso)", n.gso) { n.gso = it }
                }
            }
            if (n.type == "v2dns") { field("id", "UUID", n.id); note("The V2Ray UUID of your DNS user. Tip: copy its vless:// link and tap the paste icon at the top.") }
            else field("id", "SSH username:password", n.id, hint = "user:password")
        } else {
            field("id", "Private key", n.id)
            field("wgip", "Address (e.g. 10.66.0.2/32)", n.wgIp)
            field("pbk", "Peer public key", n.pbk)
            field("psk", "Preshared key (optional)", n.psk)
            field("mtu", "MTU", n.mtu.toString(), true)
        }
        msg = label("", 13f, C.red)
        msg.setPadding(dp(4), dp(14), 0, 0)
        pane.addView(msg)
        val b = button("✓  Save", true)
        b.setOnClickListener { save() }
        pane.addView(b, lp(MATCH, WRAP).also { it.topMargin = dp(18) })
    }

    /** Your own server: the same name or IP as the address, or a name under the same domain (vpn2.example.com and cdn.example.com). */
    private fun own(h: String, addr: String): Boolean {
        val a = h.lowercase().trim().trimEnd('.'); val b = addr.lowercase().trim()
        if (a.isEmpty() || a == b) return true
        fun base(x: String) = if (x.any { it.isLetter() }) x.split('.').takeLast(2).joinToString(".") else x
        return a.any { it.isLetter() } && b.any { it.isLetter() } && base(a) == base(b)
    }

    /** HTTP Custom-style paste: a V2Ray link fills the UUID of V2Ray + DNS; any other link loads the whole config. */
    private fun pasteIn() {
        read()
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim() ?: ""
        if (t.isEmpty()) { toast("The clipboard is empty"); return }
        val m = Node.parseMany(t).firstOrNull()
        when {
            m != null && m.locked -> toast("Locked configs can't be opened here")
            m != null && n.type == "v2dns" && m.type in setOf("vless", "vmess") -> {
                n.id = m.id
                if (n.name.isEmpty()) n.name = m.name
                toast("UUID filled from the V2Ray link"); draw()
            }
            m != null -> {
                val keep = n.name
                n = m
                if (n.name.isEmpty()) n.name = keep
                origSni = n.sni; origHost = n.host
                toast("Loaded " + n.label); draw()
            }
            Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$").matches(t) && n.type in setOf("vless", "vmess", "v2dns") -> { n.id = t; toast("UUID pasted"); draw() }
            Regex("^[0-9a-fA-F]{64}$").matches(t) && n.type in Node.TUNNELS -> { n.pbk = t.lowercase(); toast("Public key pasted"); draw() }
            else -> toast("No config, UUID or key in the clipboard")
        }
    }

    /** A read-only box with a lock: shows what the app uses, can't be edited. */
    private fun locked(t: String, v: String) {
        val r = LinearLayout(this)
        r.gravity = Gravity.CENTER_VERTICAL
        r.addView(label(t, 13f, C.text, true), lp(0, WRAP, 1f))
        r.addView(label("🔒 locked", 11f, C.muted))
        r.setPadding(dp(4), dp(14), dp(4), dp(6))
        pane.addView(r)
        val x = label(v, 13f, C.muted)
        x.typeface = android.graphics.Typeface.MONOSPACE
        x.setTextIsSelectable(true)
        x.background = box(C.card, dp(12).toFloat(), C.line, 1)
        x.setPadding(dp(14), dp(12), dp(14), dp(12))
        pane.addView(x, lp(MATCH, WRAP))
    }

    private fun save() {
        read()
        if (n.type == "ssh" && n.mode !in Node.SSHMODES) n.mode = "tls"
        if (n.type in Node.TUNNELS) { n.addr = n.ns; if (n.port !in 1..65535) n.port = 22 }
        if (n.addr.isEmpty()) { msg.text = "Write the server address"; return }
        if (n.port !in 1..65535) { msg.text = "Port must be 1 to 65535"; return }
        if (n.id.isEmpty() && n.type !in setOf("socks", "http")) { msg.text = when (n.type) { "vless", "vmess", "v2dns" -> "Write the UUID"; "wg" -> "Write the private key"; else -> "Write the password" }; return }
        if (n.type == "wg" && (n.pbk.isEmpty() || n.wgIp.isEmpty())) { msg.text = "Write the address and the peer public key"; return }
        if ((n.type == "udp" || n.type == "ssh" || n.type in Node.DNS) && !n.id.contains(':')) { msg.text = "Write username:password"; return }
        if (n.type in Node.TUNNELS && n.ns.isEmpty()) { msg.text = "Write the tunnel domain"; return }
        if (n.type in Node.TUNNELS && n.type != "slip" && n.pbk.isEmpty()) { msg.text = "Write the public key"; return }
        if ((n.sni != origSni && !own(n.sni, n.addr)) || (n.host != origHost && !own(n.host, n.addr))) {
            msg.text = "Host and SNI can only be your own server (" + n.addr + " or a name under the same domain)"; return
        }
        val l = Store.profiles(this)
        val link = n.toLink()
        val p = l.firstOrNull { it.id == pid }
        if (p != null) { p.link = link; p.ping = -1 } else { val id = UUID.randomUUID().toString(); l.add(Profile(id, group, link)); Store.select(this, id) }
        Store.saveProfiles(this, l)
        toast("Saved")
        finish()
    }
}
