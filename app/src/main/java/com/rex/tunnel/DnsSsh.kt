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
class DnsSsh(private val c: Context, private val n: Node) : Helper {
    private var proc: Process? = null
    private var session: Session? = null
    private var server: ServerSocket? = null
    @Volatile private var running = false
    override var port = 0
        private set
    override val alive: Boolean get() = running && proc?.isAlive == true && session?.isConnected == true

    private fun cmd(bin: String, res: String, local: Int): List<String> = when (n.type) {
        "dnstt" -> listOf(bin, "-udp", res, "-pubkey", n.pbk, n.ns, "127.0.0.1:$local")
        "vay" -> listOf(bin, "-udp", res, "-pubkey", n.pbk, "-domain", n.ns, "-listen", "127.0.0.1:$local", "-log-level", "warning")
        else -> listOf(bin, "--tcp-listen-port", local.toString(), "--resolver", res, "--domain", n.ns)
    }

    override fun start() {
        val lib = mapOf("dnstt" to "libdnstt.so", "vay" to "libvaydns.so", "slip" to "libslipstream.so")[n.type] ?: throw Exception("unknown tunnel")
        val bin = File(c.applicationInfo.nativeLibraryDir, lib)
        if (!bin.exists()) throw Exception(Node.DNS[n.type] + " engine is missing in this build")
        if (n.type != "slip" && n.pbk.isEmpty()) throw Exception("The public key is missing")
        val rh = n.res.substringBeforeLast(':', n.res).trim('[', ']')
        val rp = n.res.substringAfterLast(':', "53").toIntOrNull() ?: 53
        val rip = InetAddress.getByName(rh).hostAddress ?: rh
        val res = (if (rip.contains(':')) "[$rip]" else rip) + ":" + rp
        val local = UdpCustom.freePort()
        Core.log(Node.DNS[n.type] + " · " + n.ns + " via " + res)
        val p = ProcessBuilder(cmd(bin.absolutePath, res, local)).redirectErrorStream(true).start()
        proc = p
        Thread { try { p.inputStream.bufferedReader().forEachLine { l -> val s = l.trim(); if (s.isNotEmpty() && !s.contains("debug", true)) Core.log(Node.DNS[n.type] + ": " + s.take(160)) } } catch (e: Exception) { } }.start()
        val t0 = System.currentTimeMillis()
        while (!UdpCustom.open(local)) {
            if (!p.isAlive) throw Exception(Node.DNS[n.type] + " stopped")
            if (System.currentTimeMillis() - t0 > 10000) { stop(); throw Exception(Node.DNS[n.type] + " did not start") }
            Thread.sleep(200)
        }
        val user = n.id.substringBefore(':'); val pw = n.id.substringAfter(':', "")
        val ses = JSch().getSession(user, "127.0.0.1", local)
        ses.setPassword(pw)
        ses.setConfig("StrictHostKeyChecking", "no")
        ses.setConfig("PreferredAuthentications", "password,keyboard-interactive")
        ses.setConfig("compression.s2c", "none")
        ses.setConfig("compression.c2s", "none")
        ses.setServerAliveInterval(20000)
        ses.setServerAliveCountMax(4)
        try { ses.connect(45000) } catch (e: Exception) { stop(); throw Exception("SSH login over " + Node.DNS[n.type] + ": " + (e.message ?: "failed")) }
        session = ses
        Core.log("SSH login OK · $user (" + Node.DNS[n.type] + ")")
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

    private fun pump(a: InputStream, b: OutputStream) {
        val buf = ByteArray(16384)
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
