package com.rex.tunnel

import android.content.Context
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UserInfo
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * SSH helpers shared by the SSH-over-DNS tunnels (SlowDNS, VayDNS, Slipstream):
 * host-key fingerprints, log lines, server-message rendering and the local SOCKS5 bridge.
 * ReX Tunnel has no direct / WS / TLS / payload SSH: SSH only runs inside a DNS tunnel.
 */
object SshTransport {
    /** OpenSSH-style host-key fingerprint: SHA256:<base64 of the SHA-256 of the key blob, no padding>. */
    fun fingerprint(key: ByteArray): String =
        "SHA256:" + java.util.Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(key))

    /** Canonical host-key fingerprint: accept a missing "SHA256:" prefix and "=" padding. */
    fun normalizeFingerprint(fp: String): String {
        val t = fp.trim().trimEnd('=')
        return if (t.isEmpty() || t.startsWith("SHA256:")) t else "SHA256:$t"
    }

    /**
     * Read HTTP response headers byte by byte (nothing after them is consumed), accepting
     * CRLF, LF-only and mixed line endings (some proxies/injectors answer with "\n\n").
     * Returns the status line.
     */
    fun readHttpHeaders(inp: InputStream): String {
        val sb = StringBuilder()
        var lineEmpty = true   // at the start of a line, nothing but a possible CR seen yet
        while (sb.length < 65536) {
            val v = inp.read()
            if (v < 0) throw IOException("Connection closed during handshake")
            val ch = v.toChar()
            sb.append(ch)
            when (ch) {
                '\n' -> { if (lineEmpty) break; lineEmpty = true }
                '\r' -> {}
                else -> lineEmpty = false
            }
        }
        return sb.lineSequence().firstOrNull()?.trimEnd('\r') ?: ""
    }

    /** host:port with IPv6 literals bracketed, for CONNECT targets and Host headers. */
    fun hostPort(host: String, port: Int): String =
        (if (host.contains(':') && !host.startsWith("[")) "[$host]" else host) + ":" + port
}

/**
 * NetMod-style connection-log lines: pure formatting + masking (unit-tested in SshLogTest).
 * Every line still goes through Core.log, which adds the [HH:mm:ss] timestamp and, for a
 * locked config, replaces the locked server/host/SNI/payload/proxy words with •••.
 * Defence in depth: locked values are never even put into these strings, the payload is
 * logged only for non-locked configs, and passwords are masked wherever they could appear.
 */
object SshLog {
    /** Replace every secret (passwords, credentials) with •••. Short secrets (<2) are skipped:
     *  replacing a 1-char "password" would blank half the log; payloads never carry it anyway. */
    fun maskSecrets(text: String, secrets: List<String>): String {
        var t = text
        for (sec in secrets.filter { it.length >= 2 }.distinct().sortedByDescending { it.length })
            t = t.replace(sec, "•••")
        return t
    }

    /** Server-controlled text (banner / auth message): printable only, capped, secrets masked. */
    fun sanitize(text: String, secrets: List<String> = listOf(), max: Int = 300): String {
        val clean = text.map { ch -> if (ch == '\t') ' ' else if (ch.code in 32..126 || ch.code > 160) ch else '·' }
            .joinToString("").trim()
        val capped = if (clean.length > max) clean.take(max) + "…" else clean
        return maskSecrets(capped, secrets)
    }

    /** "Using config <name>, address <host:port>, protocol ssh" (address hidden when locked). */
    fun usingConfig(name: String, addr: String, port: Int, protocol: String, locked: Boolean): String =
        "Using config " + name.ifEmpty { "config" } + ", address " +
            (if (locked) "•••" else SshTransport.hostPort(addr, port)) + ", protocol " + protocol

    fun dnsResolution(servers: List<String>): String =
        "DNS resolution of outbound connection via (" + servers.joinToString(", ") + ")"

    fun customDns(servers: List<String>): String = "Using custom DNS [" + servers.joinToString(", ") + "]"

    /** SSLSocket session protocol ("TLSv1.3") in NetMod spelling ("TLS 1.3"). */
    fun sslVersion(protocol: String?): String {
        val v = protocol?.trim().orEmpty()
        val pretty = when {
            v.startsWith("TLSv", true) -> "TLS " + v.substring(4)
            v.startsWith("SSLv", true) -> "SSL " + v.substring(4)
            v.isEmpty() -> "unknown"
            else -> v
        }
        return "SSL version: " + pretty
    }

    /**
     * The response line expected before the rest of the payload is sent (respPos=pre_request).
     * A full "HTTP/…" expectation is used as written, a bare status gets the HTTP/1.0 prefix,
     * and no expectation means the NetMod default.
     */
    fun responsePreRequest(respStatus: String): String {
        val want = respStatus.trim()
        val line = when {
            want.isEmpty() -> "HTTP/1.0 200 Connection established"
            want.startsWith("HTTP/", true) -> want
            else -> "HTTP/1.0 " + want
        }
        return "Sending response pre request: " + line
    }

    /**
     * "Sending payload:" + the actual payload sent (placeholders already expanded), one log
     * line per payload line. Locked configs: nothing at all. Password masked, size capped.
     */
    fun payloadLines(expanded: String, locked: Boolean, secrets: List<String> = listOf(), rest: Boolean = false): List<String> {
        if (locked || expanded.isEmpty()) return listOf()
        val capped = if (expanded.length > 2000) expanded.take(2000) + "\n… (payload truncated in log)" else expanded
        val body = capped.split("\n").map { sanitize(it.trimEnd('\r'), secrets, 500) }.dropLastWhile { it.isEmpty() }
        if (body.isEmpty()) return listOf()
        return listOf(if (rest) "Sending payload (rest):" else "Sending payload:") + body
    }

    /** "Server message: <line>" per non-empty banner/auth-message line, sanitized + masked.
     *  Banner HTML is kept in the stored line (the log UI renders it in colour via
     *  [BannerHtml]; copy-log strips it back to plain text), so the cap is generous —
     *  truncating mid-tag would leave raw markup showing. */
    fun serverMessageLines(message: String?, secrets: List<String> = listOf()): List<String> =
        message.orEmpty().split("\n").map { sanitize(it.trimEnd('\r'), secrets, 1200) }
            .filter { it.isNotEmpty() && BannerHtml.plain(it).isNotEmpty() }.take(8)
            .map { "Server message: " + it }

    /** Honest UDP verdict per config type (SSH/DNS tunnels carry TCP only; see Core.config tcpOnly). */
    fun udpInfo(type: String, net: String = ""): String = when (type) {
        "ssh", "dnstt", "vay", "slip", "v2dns" ->
            "INFO: UDP is not supported over this SSH tunnel (TCP only); DNS is forwarded over TCP, other UDP will not pass"
        "hy2" -> "INFO: server support UDP (Hysteria2 is UDP-based)"
        "wg" -> "INFO: server support UDP (WireGuard is UDP-based)"
        "udp" -> "INFO: server support UDP (UDP Custom relays UDP)"
        "ovpn" -> if (net == "tcp") "INFO: UDP inside the OpenVPN tunnel is carried over its TCP connection"
                  else "INFO: server support UDP (OpenVPN over UDP)"
        else -> "INFO: UDP is forwarded through the Xray outbound; whether it passes depends on the server"
    }
}

/**
 * Safe mini-renderer for SSH server banners, which panels send as HTML:
 * `<br><font size="6"><big><b>🚀 <font color="#0ea5e9">R</font>… Panel 🚀</b></big></font><br>`.
 * NetMod renders that in colour; we parse a safe subset into plain text + style spans for
 * the log UI — no WebView, no JS, no external resources, ever. Supported: <br>, <b>/<strong>,
 * <i>/<em>, <u>, <big>, <small>, <font color/size>, <span style="color/font-weight/…">,
 * block tags as line breaks, HTML entities decoded. Every other tag
 * is stripped (script/style/comment content dropped entirely); malformed markup degrades to clean
 * plain text and never throws. Pure Kotlin, unit-tested in SshLogTest.
 */
object BannerHtml {
    data class Span(val start: Int, val end: Int, val color: Int? = null,
                    val bold: Boolean = false, val italic: Boolean = false,
                    val underline: Boolean = false, val scale: Float = 1f)
    data class Parsed(val text: String, val spans: List<Span>)

    private data class Style(val color: Int? = null, val bold: Boolean = false,
                             val italic: Boolean = false, val underline: Boolean = false,
                             val scale: Float = 1f)

    // Quoted attribute values may contain '>' without ending the tag early.
    private val TAG = Regex("""<\s*(/?)\s*([a-zA-Z][a-zA-Z0-9]*)\b((?:[^>"']|"[^"]*"|'[^']*')*)>""")
    private val BLOCK = setOf("p", "div", "li", "tr", "h1", "h2", "h3", "h4", "h5", "h6",
        "blockquote", "section", "article", "header", "footer", "table", "ul", "ol")
    private val ATTR = Regex("""([a-zA-Z-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
    private val NAMED = mapOf(
        "red" to 0xFFE53935.toInt(), "green" to 0xFF43A047.toInt(), "blue" to 0xFF1E88E5.toInt(),
        "yellow" to 0xFFFDD835.toInt(), "orange" to 0xFFFB8C00.toInt(), "purple" to 0xFF8E24AA.toInt(),
        "pink" to 0xFFEC407A.toInt(), "cyan" to 0xFF00ACC1.toInt(), "teal" to 0xFF00897B.toInt(),
        "lime" to 0xFF7CB342.toInt(), "white" to 0xFFFFFFFF.toInt(), "black" to 0xFF000000.toInt(),
        "gray" to 0xFF757575.toInt(), "grey" to 0xFF757575.toInt(), "gold" to 0xFFFFB300.toInt(),
        "magenta" to 0xFFD81B60.toInt(), "brown" to 0xFF6D4C41.toInt(),
        "aqua" to 0xFF00ACC1.toInt(), "fuchsia" to 0xFFD81B60.toInt(), "silver" to 0xFFBDBDBD.toInt(),
        "maroon" to 0xFF7F1D1D.toInt(), "olive" to 0xFF827717.toInt(), "navy" to 0xFF1A237E.toInt(),
        "violet" to 0xFF8B5CF6.toInt(), "indigo" to 0xFF3949AB.toInt(), "crimson" to 0xFFC62828.toInt(),
        "coral" to 0xFFFF7043.toInt(), "salmon" to 0xFFFF8A65.toInt(), "khaki" to 0xFFC0CA33.toInt(),
        "turquoise" to 0xFF26A69A.toInt(), "skyblue" to 0xFF29B6F6.toInt(),
        "lightgreen" to 0xFF66BB6A.toInt(), "darkred" to 0xFFB71C1C.toInt(),
        "lightblue" to 0xFF4FC3F7.toInt(), "hotpink" to 0xFFEC407A.toInt())

    /** "#rgb" / "#rrggbb" / "#aarrggbb" / rgb() / rgba() / a colour name -> ARGB int, else null.
     *  Entities in the attribute (color="&#35;0ea5e9") are decoded first. */
    fun parseColor(v: String): Int? {
        val t = decodeEntities(v).trim().lowercase().trim('"', '\'')
        NAMED[t]?.let { return it }
        Regex("""rgba?\(\s*(\d{1,3})\s*,\s*(\d{1,3})\s*,\s*(\d{1,3})(?:\s*,\s*([\d.]+))?\s*\)""")
            .matchEntire(t)?.let { m ->
                val (r, g, b) = m.groupValues.drop(1).take(3).map { it.toInt().coerceIn(0, 255) }
                val a = m.groupValues[4].toFloatOrNull()?.let { (it.coerceIn(0f, 1f) * 255).toInt() } ?: 255
                // A fully transparent banner colour would hide the text: treat as opaque.
                return ((if (a == 0) 255 else a) shl 24) or (r shl 16) or (g shl 8) or b
            }
        if (!t.startsWith("#")) return null
        val h = t.substring(1)
        if (h.isEmpty() || h.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
        return try {
            when (h.length) {
                3 -> (0xFF000000.toInt() or
                    ((h[0].digitToInt(16) * 17) shl 16) or
                    ((h[1].digitToInt(16) * 17) shl 8) or (h[2].digitToInt(16) * 17))
                6 -> 0xFF000000.toInt() or h.toInt(16)
                8 -> h.toLong(16).toInt()
                else -> null
            }
        } catch (e: Exception) { null }
    }

    private val ENTITIES = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "nbsp" to " ", "copy" to "©", "reg" to "®", "trade" to "™",
        "hellip" to "…", "mdash" to "—", "ndash" to "–", "bull" to "•",
        "middot" to "·", "laquo" to "«", "raquo" to "»", "deg" to "°",
        "plusmn" to "±", "times" to "×", "divide" to "÷", "euro" to "€",
        "pound" to "£", "yen" to "¥", "cent" to "¢", "sect" to "§",
        "check" to "✓", "cross" to "✗", "star" to "★", "heart" to "♥",
        "rarr" to "→", "larr" to "←", "uarr" to "↑", "darr" to "↓",
        "iexcl" to "¡", "iquest" to "¿", "szlig" to "ß", "micro" to "µ",
        "sup2" to "²", "sup3" to "³", "frac12" to "½", "ensp" to " ", "emsp" to " ")

    /**
     * Decode HTML entities so none show raw in the log: named (known ones; an
     * unknown &name; is dropped rather than shown broken), decimal/hex numeric
     * (emoji included), with or without the trailing ';' panels often omit.
     * A bare '&' that is not entity-shaped ("R&D fast") is kept as-is, and
     * decoding is single-pass: &amp;lt; becomes the literal text &lt;.
     */
    private fun decodeEntities(s: String): String {
        if (!s.contains('&')) return s
        return Regex("""&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]{1,31});?""").replace(s) { m ->
            val e = m.groupValues[1]
            val closed = m.value.endsWith(";")
            when {
                e.startsWith("#x", true) -> codePoint(e.substring(2).toIntOrNull(16))
                e.startsWith("#") -> codePoint(e.substring(1).toIntOrNull())
                else -> ENTITIES[e.lowercase()] ?: if (closed) "" else m.value
            }
        }
    }

    private fun codePoint(cp: Int?): String =
        cp?.takeIf { it in 32..0x10FFFF && it !in 0xD800..0xDFFF }
            ?.let { String(Character.toChars(it)) } ?: ""

    /**
     * A banner colour that would be invisible on this theme (near-white text on
     * the light theme, near-black on dark) falls back to the normal log text
     * colour; every other panel colour is kept exactly as sent.
     */
    fun readableColor(color: Int, lightTheme: Boolean, fallback: Int): Int {
        val r = (color shr 16) and 0xFF; val g = (color shr 8) and 0xFF; val b = color and 0xFF
        val lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
        return if ((lightTheme && lum > 0.92) || (!lightTheme && lum < 0.08)) fallback else color
    }

    /** <font size="1..7">, also relative size="+2" / "-1" around the base 3. */
    private fun fontScale(size: String?): Float {
        val t = size?.trim().orEmpty()
        val n = when {
            t.startsWith("+") -> 3 + (t.drop(1).toIntOrNull() ?: 0)
            t.startsWith("-") -> 3 - (t.drop(1).toIntOrNull() ?: 0)
            else -> t.toIntOrNull() ?: 3
        }.coerceIn(1, 7)
        return when (n) { 1 -> 0.75f; 2 -> 0.85f; 3 -> 1f; 4 -> 1.15f; 5 -> 1.35f; 6 -> 1.6f; else -> 1.9f }
    }

    /** <span style="color:…;font-weight:bold;font-style:italic;…"> safe subset. */
    private fun spanStyle(style: String?): Style {
        val st = style.orEmpty()
        fun prop(name: String): String? =
            Regex(name + """\s*:\s*([^;]+)""", RegexOption.IGNORE_CASE)
                .find(st)?.groupValues?.get(1)?.trim()?.lowercase()
        val size = prop("font-size")
        val scale = when {
            size == null -> 1f
            size.endsWith("px") -> ((size.dropLast(2).toFloatOrNull() ?: 14f) / 14f).coerceIn(0.6f, 2.2f)
            size.endsWith("em") || size.endsWith("%") ->
                (size.dropLast(if (size.endsWith("em")) 2 else 1).toFloatOrNull()
                    ?.let { if (size.endsWith("%")) it / 100f else it } ?: 1f).coerceIn(0.6f, 2.2f)
            size == "large" || size == "x-large" || size == "xx-large" -> 1.3f
            size == "small" || size == "x-small" -> 0.85f
            else -> 1f
        }
        val weight = prop("font-weight")
        return Style(
            color = prop("color")?.let { parseColor(it) },
            bold = weight == "bold" || weight == "bolder" || (weight?.toIntOrNull() ?: 0) >= 600,
            italic = prop("font-style") == "italic" || prop("font-style") == "oblique",
            underline = prop("text-decoration")?.contains("underline") == true,
            scale = scale)
    }

    fun parse(html0: String): Parsed {
        // A length cap can cut the banner mid-tag or mid-entity: drop that broken
        // tail instead of showing raw markup. A lone '<' in text is untouched.
        var html = html0.replace(Regex("""<\s*/?\s*[a-zA-Z][^>]*$"""), "")
        Regex("""&([a-zA-Z]{2,})$""").find(html)?.let { m ->
            if (ENTITIES.keys.any { it.startsWith(m.groupValues[1].lowercase()) && it != m.groupValues[1].lowercase() })
                html = html.substring(0, m.range.first)
        }
        val out = StringBuilder()
        val spans = ArrayList<Span>()
        val stack = ArrayList<Pair<String, Style>>()   // open supported tags, innermost last
        fun current(): Style {
            var st = Style()
            for ((_, d) in stack) st = Style(
                color = d.color ?: st.color, bold = st.bold || d.bold,
                italic = st.italic || d.italic, underline = st.underline || d.underline,
                scale = (st.scale * d.scale).coerceIn(0.6f, 2.2f))
            return st
        }
        fun text(raw: String) {
            val t = decodeEntities(raw)
            if (t.isEmpty()) return
            val start = out.length
            out.append(t)
            val st = current()
            if (st != Style()) spans.add(Span(start, out.length, st.color, st.bold, st.italic, st.underline, st.scale))
        }
        fun newline() { if (!out.endsWith("\n\n")) text("\n") }
        // Block boundary: one line break, never a blank line from open+close pairs.
        fun blockNewline() { if (out.isNotEmpty() && !out.endsWith("\n")) text("\n") }
        var i = 0
        var skipUntil: String? = null   // inside <script>/<style>: drop everything
        while (i < html.length) {
            val lt = html.indexOf('<', i)
            if (lt < 0) { if (skipUntil == null) text(html.substring(i)); break }
            if (lt > i && skipUntil == null) text(html.substring(i, lt))
            if (skipUntil == null && (html.startsWith("<!--", lt) || html.startsWith("<!", lt) ||
                    html.startsWith("<?", lt))) {
                val end = if (html.startsWith("<!--", lt)) html.indexOf("-->", lt + 4)
                          else html.indexOf('>', lt + 2)
                i = if (end < 0) html.length else end + if (html.startsWith("<!--", lt)) 3 else 1
                continue
            }
            val m = TAG.find(html, lt)
            if (m == null || m.range.first != lt) {   // a lone '<' is just text
                if (skipUntil == null) text("<")
                i = lt + 1
                continue
            }
            i = m.range.last + 1
            val closing = m.groupValues[1] == "/"
            val tag = m.groupValues[2].lowercase()
            val attrs = ATTR.findAll(m.groupValues[3]).associate {
                it.groupValues[1].lowercase() to
                    it.groupValues[2].ifEmpty { it.groupValues[3].ifEmpty { it.groupValues[4] } }
            }
            if (skipUntil != null) {
                if (closing && tag == skipUntil) skipUntil = null
                continue
            }
            when {
                !closing && (tag == "script" || tag == "style") -> skipUntil = tag
                tag == "br" || tag == "hr" -> if (!closing) newline()
                tag in BLOCK -> blockNewline()
                closing -> {   // pop to the matching open tag; stray closers are ignored
                    val idx = stack.indexOfLast { it.first == tag }
                    if (idx >= 0) while (stack.size > idx) stack.removeAt(stack.size - 1)
                }
                else -> {
                    val delta = when (tag) {
                        "b", "strong" -> Style(bold = true)
                        "i", "em" -> Style(italic = true)
                        "u" -> Style(underline = true)
                        "big" -> Style(scale = 1.3f)
                        "small" -> Style(scale = 0.85f)
                        "font" -> Style(
                            color = attrs["color"]?.let { parseColor(it) },
                            scale = fontScale(attrs["size"]))
                        "span" -> spanStyle(attrs["style"])
                        else -> null   // unknown tag: strip it, keep its text
                    }
                    if (delta != null && !m.groupValues[3].trimEnd().endsWith("/"))
                        stack.add(tag to delta)
                }
            }
        }
        // Trim blank edges (banners love leading/trailing <br>) and shift spans to match.
        var s = out.toString()
        val lead = s.length - s.trimStart('\n', ' ', '\t').length
        s = s.trim('\n', ' ', '\t')
        if (s.isEmpty()) return Parsed("", listOf())
        val kept = spans.mapNotNull { sp ->
            val a = (sp.start - lead).coerceIn(0, s.length)
            val b = (sp.end - lead).coerceIn(0, s.length)
            if (b > a) sp.copy(start = a, end = b) else null
        }
        return Parsed(s, kept)
    }

    /** Clean plain text of a banner (tags stripped, <br> -> newline). */
    fun plain(html: String): String = parse(html).text

    /** A stored log line as it should be copied: server-message HTML becomes plain text. */
    fun plainLogLine(line: String): String {
        val marker = "Server message: "
        val at = line.indexOf(marker)
        if (at < 0) return line
        return line.substring(0, at + marker.length) + plain(line.substring(at + marker.length))
    }
}

/**
 * Host-key pinning: the first key seen for a server is pinned (and its fingerprint logged);
 * a different key later refuses the connection. A fingerprint in the config (hk=) wins over the stored pin.
 */
class PinningHostKeyRepository(
    private val c: Context,
    private val id: String,
    private val expected: String,
    private val quiet: Boolean = false,
) : HostKeyRepository {
    override fun check(host: String?, key: ByteArray?): Int {
        if (key == null) return HostKeyRepository.CHANGED
        val fp = SshTransport.fingerprint(key)
        if (!quiet) Core.log("Fingerprint: $fp")
        val want = SshTransport.normalizeFingerprint(expected.ifEmpty { Store.str(c, "ssh_hk_$id", "") })
        if (want.isEmpty()) {
            Store.setStr(c, "ssh_hk_$id", fp)
            if (!quiet) Core.log("SSH host key pinned on first use: $fp (check it against your server)")
            return HostKeyRepository.OK
        }
        if (want == fp) return HostKeyRepository.OK
        if (!quiet) Core.log("SSH host key CHANGED for $id: pinned $want, server sent $fp — refusing")
        return HostKeyRepository.CHANGED
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) {}
    override fun remove(host: String?, type: String?) {}
    override fun remove(host: String?, type: String?, key: ByteArray?) {}
    override fun getHostKey(): Array<HostKey> = arrayOf()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = arrayOf()
    override fun getKnownHostsRepositoryID(): String = "rextunnel-pin-$id"
}

/** One opened TCP stream to a destination (SSH channel or SOCKS5 CONNECT). */
class TcpConn(val inp: InputStream, val out: OutputStream, val close: () -> Unit)

/** Local SOCKS5 (no auth) for Xray: CONNECT opens one SSH direct-tcpip channel (or a
 *  SOCKS5 CONNECT for plain SOCKS configs); UDP ASSOCIATE relays via badvpn-udpgw
 *  when a [relay] is given, so game/voice UDP works over SSH like NetMod. */
class SshSocks(
    private val session: () -> Session?,
    private val openTcp: ((String, Int) -> TcpConn)? = null,
    val relay: UdpRelay? = null,
) {
    private var server: ServerSocket? = null
    @Volatile private var running = false
    var port = 0
        private set

    fun start() {
        val ss = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        server = ss
        port = ss.localPort
        running = true
        Thread {
            while (running) {
                val s = try { ss.accept() } catch (e: Exception) { break }
                Thread { client(s) }.start()
            }
        }.start()
    }

    fun stop() {
        running = false
        try { server?.close() } catch (e: Exception) {}
        server = null
        try { relay?.stop() } catch (e: Exception) {}
    }

    private fun client(s: Socket) {
        try {
            s.tcpNoDelay = true
            val i = s.getInputStream(); val o = s.getOutputStream()
            if (i.read() != 5) { s.close(); return }
            val nm = i.read(); if (nm < 0) { s.close(); return }; repeat(nm) { i.read() }
            o.write(byteArrayOf(5, 0)); o.flush()
            if (i.read() != 5) { s.close(); return }
            val cmd = i.read(); i.read()
            val host = when (i.read()) {
                1 -> ByteArray(4).also { readFull(i, it) }.joinToString(".") { (it.toInt() and 255).toString() }
                3 -> { val len = i.read(); if (len <= 0) { s.close(); return }
                    String(ByteArray(len).also { readFull(i, it) }, Charsets.UTF_8) }
                4 -> InetAddress.getByAddress(ByteArray(16).also { readFull(i, it) }).hostAddress ?: ""
                else -> { s.close(); return }
            }
            val pHi = i.read(); val pLo = i.read()
            if (pHi < 0 || pLo < 0) { s.close(); return }
            val port = (pHi shl 8) or pLo
            fun reply(code: Int) { try { o.write(byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0, 0, 0)); o.flush() } catch (e: Exception) {} }
            if (cmd == 3) {   // UDP ASSOCIATE -> badvpn-udpgw relay
                val assoc = relay?.associate() ?: run { reply(7); s.close(); return }
                val (udpSock, udpPort) = assoc
                o.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1,
                    (udpPort shr 8).toByte(), udpPort.toByte())); o.flush()
                try { while (i.read() >= 0) {} } catch (e: Exception) {}   // association lives with the control connection
                try { udpSock.close() } catch (e: Exception) {}
                s.close(); return
            }
            if (cmd != 1) { reply(7); s.close(); return }
            val conn = try {
                openTcp?.invoke(host, port) ?: run {
                    val ses = session() ?: run { reply(1); s.close(); return }
                    val ch = ses.openChannel("direct-tcpip") as ChannelDirectTCPIP
                    bigWindow(ch)
                    ch.setHost(host)
                    ch.setPort(port)
                    val ci = ch.inputStream
                    val co = ch.outputStream
                    try { ch.connect(20000) } catch (e: Exception) { reply(5); throw e }
                    TcpConn(ci, co) { try { ch.disconnect() } catch (e: Exception) {} }
                }
            } catch (e: Exception) { reply(5); throw e }
            o.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0)); o.flush()
            val t = Thread { pump(conn.inp, o); try { s.shutdownOutput() } catch (e: Exception) {} }
            t.start()
            pump(i, conn.out)
            try { conn.out.close() } catch (e: Exception) {}
            t.join(30000)
            conn.close()
        } catch (e: Exception) {
        } finally { try { s.close() } catch (e: Exception) {} }
    }

    /** JSch's default 128 KB channel window caps throughput on high-latency links; 4 MB / 32 KB packets fix that. */
    private fun bigWindow(ch: com.jcraft.jsch.Channel) {
        try {
            val k = com.jcraft.jsch.Channel::class.java
            fun call(m: String, v: Int) = k.getDeclaredMethod(m, Int::class.javaPrimitiveType).also { it.isAccessible = true }.invoke(ch, v)
            call("setLocalWindowSizeMax", 4 shl 20)
            call("setLocalWindowSize", 4 shl 20)
            call("setLocalPacketSize", 0x8000)
        } catch (e: Throwable) {}
    }

    private fun pump(a: InputStream, b: OutputStream) {
        val buf = ByteArray(65536)
        try {
            while (true) {
                val k = a.read(buf)
                if (k < 0) break
                b.write(buf, 0, k)
                b.flush()
            }
        } catch (e: Exception) {}
    }

    private fun readFull(i: InputStream, b: ByteArray) {
        var o = 0
        while (o < b.size) { val k = i.read(b, o, b.size - o); if (k < 0) throw IOException("eof"); o += k }
    }
}

/**
 * Answers keyboard-interactive prompts with the config password. Without a UserInfo JSch
 * cannot do keyboard-interactive at all, and servers that offer only that method (PAM-backed
 * OpenSSH, some panels) would reject a correct password.
 */
class PasswordUserInfo(
    private val pw: String,
    private val onMessage: (String) -> Unit = {},
) : UserInfo, com.jcraft.jsch.UIKeyboardInteractive {
    override fun getPassword(): String = pw
    override fun promptPassword(message: String?): Boolean = true
    override fun promptPassphrase(message: String?): Boolean = false
    override fun getPassphrase(): String? = null
    override fun promptYesNo(message: String?): Boolean = false
    override fun showMessage(message: String?) { if (!message.isNullOrBlank()) try { onMessage(message) } catch (e: Exception) {} }
    override fun promptKeyboardInteractive(
        destination: String?, name: String?, instruction: String?,
        prompt: Array<out String>?, echo: BooleanArray?,
    ): Array<String> {
        // The panel's keyboard-interactive name/instruction is its server message.
        val msg = listOf(name, instruction).filter { !it.isNullOrBlank() }.joinToString("\n")
        if (msg.isNotEmpty()) try { onMessage(msg) } catch (e: Exception) {}
        return Array(prompt?.size ?: 0) { pw }
    }
}
