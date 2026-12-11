package com.rex.tunnel

import android.content.Context
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * SSH over a DNS tunnel: the tunnel client (dnstt, VayDNS or Slipstream, run as a small program) gives a local TCP port
 * that reaches the server's SSH; we log in over it and give Xray a local SOCKS5 port (TCP; DNS goes over TCP).
 */
class DnsSsh(private val c: Context, private val n: Node, private val resOne: String? = null, private val quiet: Boolean = false, private val tag: String = "") : Helper {
    private val direct = n.type == "ssh"   // SSH TLS / SSH WS TLS / SSH WS: no DNS engine, the socket goes straight to the server
    private val nm = if (direct) Node.SSHMODES[n.mode] ?: "SSH" else Node.TUNNELS[n.type] ?: n.type
    private val ssh = n.type != "v2dns"   // V2Ray + DNS: Xray talks VLESS straight into the tunnel
    private var proc: Process? = null
    private var session: Session? = null
    private var server: ServerSocket? = null
    @Volatile private var running = false
    override var port = 0
        private set
    override val alive: Boolean get() = running && (direct || proc?.isAlive == true) && (!ssh || session?.isConnected == true)

    /** How the queries reach the resolver: -udp host:53, -dot host:853 or -doh https://… */
    private fun transport(res: String, raw: String): List<String> = when (n.dnsMode) {
        "dot" -> listOf("-dot", if (res.substringAfterLast(':', "") == "53") res.substringBeforeLast(':') + ":853" else res)
        "doh" -> listOf("-doh", if (raw.startsWith("https://")) raw else "https://" + res.substringBeforeLast(':') + "/dns-query")
        else -> listOf("-udp", res)
    }

    /** host[:port] or https://host/… → ip:port (looked up once, so the engine does not need DNS itself). */
    private fun resolve(r: String): String {
        val r0 = if (r.startsWith("https://")) r.removePrefix("https://").substringBefore('/') else r
        val rh = (if (r0.contains(':') && !r0.startsWith("[") && r0.count { it == ':' } == 1) r0.substringBeforeLast(':') else r0.substringBeforeLast("]:", r0)).trim('[', ']')
        val rp = (if (r0.contains("]:") || (r0.count { it == ':' } == 1)) r0.substringAfterLast(':', "") else "").toIntOrNull() ?: if (n.dnsMode == "dot") 853 else if (n.dnsMode == "doh") 443 else 53
        val rip = InetAddress.getByName(rh).hostAddress ?: rh
        return (if (rip.contains(':')) "[$rip]" else rip) + ":" + rp
    }

    /** VayDNS tuning for slow, far resolvers: longer per-query wait, more workers, bigger queues (fewer drops = faster). */
    private val vayTune = listOf("-udp-timeout", "1500ms", "-udp-workers", "200", "-queue-size", "1024")

    private fun cmd(bin: String, res: List<String>, raw: String, local: Int): List<String> = when {
        n.type == "slip" -> listOf(bin, "--tcp-listen-port", local.toString(), "--tcp-listen-host", "127.0.0.1") +
            res.flatMap { listOf(if (n.authMode) "--authoritative" else "--resolver", it) } +
            listOf("--domain", n.ns, "--keep-alive-interval", n.keep.coerceIn(100, 65000).toString(), "--congestion-control", n.cc.ifEmpty { "bbr" }) +
            (if (n.gso) listOf("--gso") else listOf())
        n.type == "vay" || n.fast -> listOf(bin) + transport(res[0], raw) + listOf("-pubkey", n.pbk, "-domain", n.ns, "-listen", "127.0.0.1:$local", "-log-level", "warning") +
            (if (n.type == "vay") listOf("-record-type", n.rtype) else listOf("-dnstt-compat")) +
            (if (n.qlen > 0) listOf("-max-qname-len", n.qlen.toString()) else listOf()) +
            (if (n.rps > 0) listOf("-rps", n.rps.toString()) else listOf()) + (if (n.dnsMode == "udp") vayTune else listOf())
        else -> listOf(bin) + transport(res[0], raw) + listOf("-pubkey", n.pbk, n.ns, "127.0.0.1:$local")
    }

    private fun say(t: String) { if (!quiet) Core.log(t) }

    /**
     * Straight to your server: TLS (SNI = the server's own name) and / or a fixed WebSocket upgrade (Host = the server's own name),
     * then SSH inside. No payload, no other host.
     */
    private fun openDirect(): java.net.Socket {
        val host = n.addr
        val isName = host.any { it.isLetter() } && !host.contains(':')
        var sk: java.net.Socket = java.net.Socket()
        sk.tcpNoDelay = true
        sk.connect(java.net.InetSocketAddress(host, n.port), 15000)
        if (n.mode == "tls" || n.mode == "wstls") {
            val tm = object : javax.net.ssl.X509TrustManager {   // panel certs can be self-signed: SSH itself is encrypted and checks the login
                override fun checkClientTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<out java.security.cert.X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = arrayOf()
            }
            val ctx = javax.net.ssl.SSLContext.getInstance("TLS"); ctx.init(null, arrayOf(tm), null)
            val ts = ctx.socketFactory.createSocket(sk, host, n.port, true) as javax.net.ssl.SSLSocket
            if (isName) ts.sslParameters = ts.sslParameters.also { it.serverNames = listOf(javax.net.ssl.SNIHostName(host)) }
            ts.soTimeout = 20000
            ts.startHandshake()
            ts.soTimeout = 0
            say("TLS · SNI " + (if (isName) host else "(none, IP address)") + " · " + ts.session.protocol + " · " + ts.session.cipherSuite)
            sk = ts
        }
        if (n.mode == "ws" || n.mode == "wstls") {
            val key = android.util.Base64.encodeToString(ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }, android.util.Base64.NO_WRAP)
            val req = Node.sshPayload(host, key)
            say("Payload: " + Node.sshPayload(host).replace("\r\n", "[crlf]").removeSuffix("[crlf][crlf]") + "[crlf][crlf]")
            sk.getOutputStream().apply { write(req.toByteArray()); flush() }
            val i = sk.getInputStream(); val h = StringBuilder()
            sk.soTimeout = 20000
            while (!h.endsWith("\r\n\r\n")) { val b = i.read(); if (b < 0) throw Exception("the server closed the connection"); h.append(b.toChar()); if (h.length > 8192) throw Exception("bad server reply") }
            sk.soTimeout = 0
            val code = h.lineSequence().first().split(' ').getOrNull(1) ?: ""
            if (code != "101" && code != "200") throw Exception("server answered " + h.lineSequence().first().take(60))
            say("Server reply: " + h.lineSequence().first().take(80))
        }
        return sk
    }

    override fun start() {
        if (direct) { startSsh(null); return }
        val lib = when { n.type == "slip" -> "libslipstream.so"; n.type == "vay" || n.fast -> "libvaydns.so"; else -> "libdnstt.so" }
        val bin = File(c.applicationInfo.nativeLibraryDir, lib)
        if (!bin.exists()) throw Exception(nm + " engine is missing in this build")
        if (n.type != "slip" && n.pbk.isEmpty()) throw Exception("The public key is missing")
        val raws = if (n.type == "slip") n.resList else listOf(resOne ?: n.resList[0])
        val res = raws.map { resolve(it) }
        val local = UdpCustom.freePort()
        say(nm + tag + " · " + n.ns + " via " + res.joinToString(", ") + if (n.fast && n.type != "vay") " (fast engine)" else "")
        val p = ProcessBuilder(cmd(bin.absolutePath, res, raws[0], local)).redirectErrorStream(true).start()
        proc = p
        Thread { try { p.inputStream.bufferedReader().forEachLine { l -> val s = l.trim(); if (s.isNotEmpty() && !s.contains("debug", true)) say(nm + tag + ": " + s.take(160)) } } catch (e: Exception) { } }.start()
        val t0 = System.currentTimeMillis()
        while (!UdpCustom.open(local)) {
            if (!p.isAlive) throw Exception(nm + " stopped")
            if (System.currentTimeMillis() - t0 > 10000) { stop(); throw Exception(nm + " did not start") }
            Thread.sleep(200)
        }
        if (!ssh) {   // V2Ray + DNS: Xray connects VLESS to this port itself
            port = local
            running = true
            say("$nm$tag tunnel ready")
            return
        }
        startSsh(local)
    }

    private fun startSsh(local: Int?) {
        val user = n.id.substringBefore(':'); val pw = n.id.substringAfter(':', "")
        val ses = if (local != null) JSch().getSession(user, "127.0.0.1", local) else JSch().getSession(user, n.addr, n.port).also { se ->
            say(nm + " · " + n.addr + ":" + n.port)
            se.setSocketFactory(object : com.jcraft.jsch.SocketFactory {
                override fun createSocket(host: String?, port: Int): java.net.Socket = try { openDirect() } catch (e: Exception) { throw java.io.IOException(nm + ": " + (e.message ?: "failed")) }
                override fun getInputStream(socket: java.net.Socket): InputStream = socket.getInputStream()
                override fun getOutputStream(socket: java.net.Socket): OutputStream = socket.getOutputStream()
            })
        }
        ses.setPassword(pw)
        ses.setConfig("StrictHostKeyChecking", "no")
        ses.setConfig("PreferredAuthentications", "password,keyboard-interactive")
        ses.setConfig("compression.s2c", "none")
        ses.setConfig("compression.c2s", "none")
        // fast ciphers first (AES-GCM uses the phone's AES hardware)
        val ciph = "aes128-gcm@openssh.com,aes256-gcm@openssh.com,aes128-ctr,chacha20-poly1305@openssh.com,aes256-ctr"
        ses.setConfig("cipher.s2c", ciph); ses.setConfig("cipher.c2s", ciph)
        ses.setServerAliveInterval(20000)
        ses.setServerAliveCountMax(4)
        try { ses.connect(45000) } catch (e: Exception) { stop(); throw Exception("SSH login over " + nm + ": " + (e.message ?: "failed")) }
        session = ses
        say("SSH login OK$tag · $user (" + nm + ")")
        val ss = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        server = ss
        port = ss.localPort
        running = true
        Thread { accept(ss) }.start()
    }

    override fun stop() {
        running = false
        try { server?.close() } catch (e: Exception) { }
        try { session?.disconnect() } catch (e: Exception) { }
        try { proc?.destroy() } catch (e: Exception) { }
        proc = null
    }

    private fun accept(ss: ServerSocket) {
        while (running) {
            val s = try { ss.accept() } catch (e: Exception) { break }
            Thread { client(s) }.start()
        }
    }

    /** SOCKS5, no auth, CONNECT only: each connection is one SSH direct-tcpip channel. */
    private fun client(s: Socket) {
        try {
            s.tcpNoDelay = true
            val i = s.getInputStream(); val o = s.getOutputStream()
            if (i.read() != 5) { s.close(); return }
            val nm = i.read(); repeat(nm) { i.read() }
            o.write(byteArrayOf(5, 0)); o.flush()
            if (i.read() != 5) { s.close(); return }
            val cmd = i.read(); i.read()
            val host = when (i.read()) {
                1 -> ByteArray(4).also { readFull(i, it) }.joinToString(".") { (it.toInt() and 255).toString() }
                3 -> String(ByteArray(i.read()).also { readFull(i, it) })
                4 -> InetAddress.getByAddress(ByteArray(16).also { readFull(i, it) }).hostAddress ?: ""
                else -> { s.close(); return }
            }
            val port = (i.read() shl 8) or i.read()
            if (cmd != 1) { o.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0)); o.flush(); s.close(); return }
            val ses = session ?: run { s.close(); return }
            val ch = ses.openChannel("direct-tcpip") as ChannelDirectTCPIP
            bigWindow(ch)
            ch.setHost(host)
            ch.setPort(port)
            val ci = ch.inputStream
            val co = ch.outputStream
            ch.connect(20000)
            o.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0)); o.flush()
            val t = Thread { pump(ci, o); try { s.shutdownOutput() } catch (e: Exception) { } }
            t.start()
            pump(i, co)
            try { co.close() } catch (e: Exception) { }
            t.join(30000)
            ch.disconnect()
        } catch (e: Exception) {
        } finally { try { s.close() } catch (e: Exception) { } }
    }

    /**
     * JSch opens each forwarded connection with only a 128 KB window: over a DNS tunnel (300-500 ms round trip)
     * that caps one download at a few hundred KB/s. A 4 MB window and 32 KB packets let it go as fast as the tunnel.
     */
    private fun bigWindow(ch: com.jcraft.jsch.Channel) {
        try {
            val k = com.jcraft.jsch.Channel::class.java
            fun call(m: String, v: Int) = k.getDeclaredMethod(m, Int::class.javaPrimitiveType).also { it.isAccessible = true }.invoke(ch, v)
            call("setLocalWindowSizeMax", 4 shl 20)
            call("setLocalWindowSize", 4 shl 20)
            call("setLocalPacketSize", 0x8000)
        } catch (e: Throwable) { }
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
        } catch (e: Exception) { }
    }

    private fun readFull(i: InputStream, b: ByteArray) {
        var o = 0
        while (o < b.size) { val k = i.read(b, o, b.size - o); if (k < 0) throw Exception("eof"); o += k }
    }
}
