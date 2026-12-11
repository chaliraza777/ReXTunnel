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
    private val nm = Node.TUNNELS[n.type] ?: n.type
    private val ssh = n.type != "v2dns"   // V2Ray + DNS: Xray talks VLESS straight into the tunnel
    private var proc: Process? = null
    private var session: Session? = null
    private var server: ServerSocket? = null
    @Volatile private var running = false
    @Volatile private var dead = false   // stop() was called: a start still in progress must not leave anything running
    override var port = 0
        private set
    override val alive: Boolean get() = running && proc?.isAlive == true && (!ssh || session?.isConnected == true)

    /** How the queries reach the resolver: -udp host:53, -dot host:853 or -doh https://… */
    private var mode = n.dnsMode
    private fun transport(res: String, raw: String): List<String> = when (mode) {
        "dot" -> listOf("-dot", if (res.substringAfterLast(':', "") == "53") res.substringBeforeLast(':') + ":853" else res)
        "doh" -> listOf("-doh", if (raw.startsWith("https://")) raw else "https://" + dohHost(res.substringBeforeLast(':')) + "/dns-query")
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
            (if (n.rps > 0) listOf("-rps", n.rps.toString()) else listOf()) + (if (mode == "udp") vayTune else listOf())
        else -> listOf(bin) + transport(res[0], raw) + listOf("-pubkey", n.pbk, n.ns, "127.0.0.1:$local")
    }

    private fun say(t: String) { if (!quiet) Core.log(t) }

    /** Resolvers whose certificate covers their IP, so DNS over HTTPS works straight to the IP. Others: Cloudflare. */
    private fun dohHost(ip: String): String = if (ip in setOf("1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4", "9.9.9.9", "149.112.112.112", "94.140.14.14", "94.140.15.15")) ip else "1.1.1.1"

    /** Does the resolver answer a query for the tunnel domain on UDP 53? (2 tries, 2.5 s each) */
    private fun probe(res: String, ns: String): Boolean {
        if (ns.isEmpty()) return true
        val host = res.substringBeforeLast(':').trim('[', ']'); val port = res.substringAfterLast(':').toIntOrNull() ?: 53
        val rnd = java.util.Random()
        val q = java.io.ByteArrayOutputStream()
        val id = rnd.nextInt(65536)
        q.write(id shr 8); q.write(id and 255); q.write(1); q.write(0); q.write(0); q.write(1); repeat(6) { q.write(0) }
        val label = (1..10).map { "abcdefghijklmnopqrstuvwxyz234567"[rnd.nextInt(32)] }.joinToString("")
        for (part in listOf(label) + ns.trim('.').split('.')) { val b = part.toByteArray(); q.write(b.size); q.write(b) }
        q.write(0); q.write(0); q.write(16); q.write(0); q.write(1)   // TXT, IN
        val pkt = q.toByteArray()
        return try {
            java.net.DatagramSocket().use { s ->
                s.soTimeout = 2500
                val to = java.net.InetSocketAddress(InetAddress.getByName(host), port)
                repeat(2) {
                    s.send(java.net.DatagramPacket(pkt, pkt.size, to))
                    val buf = ByteArray(1500); val r = java.net.DatagramPacket(buf, buf.size)
                    try {
                        while (true) { s.receive(r); if (r.length >= 12 && ((buf[0].toInt() and 255) shl 8 or (buf[1].toInt() and 255)) == id) return true }
                    } catch (e: java.net.SocketTimeoutException) { }
                }
                false
            }
        } catch (e: Exception) { true }   // could not even try (no network yet): leave it to the engine
    }

    override fun start() {
        val lib = when { n.type == "slip" -> "libslipstream.so"; n.type == "vay" || n.fast -> "libvaydns.so"; else -> "libdnstt.so" }
        val bin = File(c.applicationInfo.nativeLibraryDir, lib)
        if (!bin.exists()) throw Exception(nm + " engine is missing in this build")
        if (n.type != "slip" && n.pbk.isEmpty()) throw Exception("The public key is missing")
        val raws = if (n.type == "slip") n.resList else listOf(resOne ?: n.resList[0])
        val res = raws.map { resolve(it) }
        // Auto: many Wi-Fi routers and home ISPs take over port 53 and break the tunnel. If the resolver gives no
        // answer on UDP 53, use DNS over HTTPS (port 443) instead. Slipstream talks UDP only.
        mode = n.dnsMode
        if (mode == "udp" && n.type != "slip" && !probe(res[0], n.ns)) {
            mode = "doh"
            say(nm + tag + ": no answer on UDP 53 (this network blocks it) → using DNS over HTTPS")
        }
        val local = UdpCustom.freePort()
        say(nm + tag + " · " + n.ns + " via " + res.joinToString(", ") + if (n.fast && n.type != "vay") " (fast engine)" else "")
        val p = Procs.add(ProcessBuilder(cmd(bin.absolutePath, res, raws[0], local)).redirectErrorStream(true).start())
        proc = p
        if (dead) { Procs.stop(p); throw Exception("stopped") }
        Thread { try { p.inputStream.bufferedReader().forEachLine { l -> val s = l.trim(); if (s.isNotEmpty() && !s.contains("debug", true)) say(nm + tag + ": " + s.take(160)) } } catch (e: Exception) { } }.start()
        val t0 = System.currentTimeMillis()
        while (!UdpCustom.open(local)) {
            if (!p.isAlive) { stop(); throw Exception(nm + " stopped") }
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

    private fun startSsh(local: Int) {
        if (dead) throw Exception("stopped")
        val user = n.id.substringBefore(':'); val pw = n.id.substringAfter(':', "")
        val ses = JSch().getSession(user, "127.0.0.1", local)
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
        if (dead) { ses.disconnect(); throw Exception("stopped") }
        say("SSH login OK$tag · $user (" + nm + ")")
        val ss = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        server = ss
        port = ss.localPort
        running = true
        Thread { accept(ss) }.start()
    }

    override fun stop() {
        dead = true
        running = false
        try { server?.close() } catch (e: Exception) { }
        try { session?.disconnect() } catch (e: Exception) { }
        val p = proc; proc = null
        Procs.stop(p)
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
