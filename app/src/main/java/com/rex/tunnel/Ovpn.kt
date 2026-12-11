package com.rex.tunnel

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileDescriptor

/**
 * OpenVPN: the real OpenVPN 2.6 client (libovpn.so, built for Android) runs the imported .ovpn file as it is.
 * Built the Android way: it does not open the VPN itself. Over its management socket it tells us the address,
 * routes and DNS, then asks for the VPN interface (OPENTUN) and we hand it the file descriptor.
 */
class Ovpn(
    private val c: Context,
    private val n: Node,
    private val openTun: (Spec) -> ParcelFileDescriptor?,
    private val protect: (Int) -> Boolean,
    private val onState: (String) -> Unit,
) {
    /** What OpenVPN wants on the VPN interface. */
    class Spec {
        var ip = ""; var prefix = 32; var mtu = 1500; var ip6 = ""; var prefix6 = 128; var domain = ""
        val routes = mutableListOf<Pair<String, Int>>()
        val routes6 = mutableListOf<Pair<String, Int>>()
        val dns = mutableListOf<String>()
        fun sig() = listOf(ip, prefix, mtu, ip6, prefix6, domain, routes, routes6, dns).toString()
    }

    @Volatile var rx = 0L; private set
    @Volatile var tx = 0L; private set
    @Volatile var connected = false; private set
    @Volatile var failed: String? = null; private set
    @Volatile private var dead = false
    private var proc: Process? = null
    private var sock: LocalSocket? = null
    private var cur = Spec()
    private var lastSig = ""
    private var haveTun = false
    private val out = Any()

    val alive: Boolean get() = !dead && proc?.isAlive == true

    /** Start and wait until connected (or a clear failure). Throws with a short reason. */
    fun start(waitMs: Long = 45000) {
        val bin = File(c.applicationInfo.nativeLibraryDir, "libovpn.so")
        if (!bin.exists()) throw Exception("OpenVPN engine is missing in this build")
        val cfg = File(c.filesDir, "ovpn.conf")
        cfg.writeText(clean(n.extra))
        val ms = File(c.filesDir, "ovpn.sock"); ms.delete()
        val p = Procs.add(ProcessBuilder(bin.absolutePath, "--config", cfg.absolutePath, "--management", ms.absolutePath, "unix",
            "--management-hold", "--management-query-passwords", "--ifconfig-nowarn", "--verb", "3")
            .directory(c.filesDir).redirectErrorStream(true).start())
        proc = p
        if (dead) { Procs.stop(p); throw Exception("stopped") }
        Thread { try { p.inputStream.bufferedReader().forEachLine { logLine(it) } } catch (e: Exception) { } }.start()
        val t0 = System.currentTimeMillis()
        while (!ms.exists()) {
            if (!p.isAlive || dead) { stop(); throw Exception(failed ?: "OpenVPN stopped (see the log)") }
            if (System.currentTimeMillis() - t0 > 8000) { stop(); throw Exception("OpenVPN did not start") }
            Thread.sleep(100)
        }
        val s = LocalSocket()
        s.connect(LocalSocketAddress(ms.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
        sock = s
        Thread { reader(s) }.start()
        send("bytecount 1\nstate on\nhold release\n")
        while (!connected) {
            failed?.let { stop(); throw Exception(it) }
            if (!p.isAlive || dead) { stop(); throw Exception(failed ?: "OpenVPN stopped (see the log)") }
            if (System.currentTimeMillis() - t0 > waitMs) { stop(); throw Exception("OpenVPN did not connect (server not reachable?)") }
            Thread.sleep(150)
        }
    }

    /** Wi-Fi ↔ mobile data. TCP: the old connection died with the old network, so restart it now (about 1 s; the VPN
     *  interface is kept). UDP: OpenVPN moves the same session to the new network. */
    fun networkChange() { try { send(if (n.net == "tcp") "signal SIGUSR1\n" else "network-change\n") } catch (e: Exception) { } }

    fun stop() {
        dead = true
        connected = false
        try { send("signal SIGTERM\n") } catch (e: Exception) { }
        val p = proc; proc = null
        Procs.stop(p, 2000)
        try { sock?.close() } catch (e: Exception) { }
        sock = null
    }

    private fun send(t: String, fd: FileDescriptor? = null) = synchronized(out) {
        val s = sock ?: return@synchronized
        if (fd != null) s.setFileDescriptorsForSend(arrayOf(fd))
        s.outputStream.write(t.toByteArray()); s.outputStream.flush()
        if (fd != null) s.setFileDescriptorsForSend(null)
    }

    private fun reader(s: LocalSocket) {
        val sb = StringBuilder()
        val buf = ByteArray(4096)
        var fds: Array<FileDescriptor>? = null
        try {
            val i = s.inputStream
            while (!dead) {
                val k = i.read(buf)
                if (k <= 0) break
                s.ancillaryFileDescriptors?.let { fds = it }
                sb.append(String(buf, 0, k, Charsets.UTF_8))
                while (true) {
                    val nl = sb.indexOf("\n"); if (nl < 0) break
                    val l = sb.substring(0, nl).trim(); sb.delete(0, nl + 1)
                    if (l.startsWith(">NEED-OK:")) { needOk(l, fds); if (l.contains("'PROTECTFD'")) fds = null }
                    else if (l.startsWith("PROTECTFD:")) { protectAll(fds); fds = null }   // answer to network-change
                    else line(l)
                }
            }
        } catch (e: Exception) { }
        if (!dead) { connected = false; onState("LOST") }
    }

    private fun needOk(l: String, fds: Array<FileDescriptor>?) {
        val m = Regex(">NEED-OK:Need '(\\w+)' confirmation MSG:(.*)").find(l) ?: return
        val k = m.groupValues[1]; val v = m.groupValues[2].trim()
        val f = v.split(' ').filter { it.isNotEmpty() }
        try {
            when (k) {
                "PROTECTFD" -> protectAll(fds)
                "IFCONFIG" -> {   // ip netmask-or-peer mtu topology
                    cur.ip = f[0]
                    cur.mtu = f.getOrNull(2)?.toIntOrNull() ?: 1500
                    cur.prefix = if (f.getOrNull(3) == "subnet") prefix(f[1]) else 32
                }
                "IFCONFIG6" -> { cur.ip6 = v.substringBefore('/'); cur.prefix6 = v.substringAfter('/', "128").substringBefore(' ').toIntOrNull() ?: 128 }
                "ROUTE" -> { val p = prefix(f[1]); cur.routes.add(network(f[0], p) to p) }
                "ROUTE6" -> { val a = f[0]; cur.routes6.add(a.substringBefore('/') to (a.substringAfter('/', "128").toIntOrNull() ?: 128)) }
                "DNSSERVER", "DNS6SERVER" -> cur.dns.add(f[0])
                "DNSDOMAIN" -> cur.domain = f[0]
                "PERSIST_TUN_ACTION" -> {
                    val keep = haveTun && cur.sig() == lastSig
                    send("needok 'PERSIST_TUN_ACTION' " + (if (keep) "NOACTION" else "OPEN_BEFORE_CLOSE") + "\n")
                    if (keep) cur = Spec()
                    return
                }
                "OPENTUN" -> {
                    val pfd = openTun(cur)
                    if (pfd == null) { send("needok 'OPENTUN' cancel\n"); failed = "Android did not give a VPN interface"; return }
                    send("needok 'OPENTUN' ok\n", pfd.fileDescriptor)
                    lastSig = cur.sig(); haveTun = true; cur = Spec()
                    return
                }
            }
        } catch (e: Exception) { Core.log("OpenVPN: " + k + ": " + (e.message ?: "error")) }
        send("needok '$k' ok\n")
    }

    /** Keep OpenVPN's own socket out of the VPN, then close our copy of it. */
    private fun protectAll(fds: Array<FileDescriptor>?) {
        fds?.forEach { fd ->
            try { ParcelFileDescriptor.dup(fd).use { protect(it.fd) } } catch (e: Exception) { }
            try { android.system.Os.close(fd) } catch (e: Exception) { }
        }
    }

    private fun line(l: String) {
        when {
            l.startsWith(">HOLD:") -> send("hold release\n")   // also after every restart
            l.startsWith(">BYTECOUNT:") -> { val p = l.substringAfter(':').split(','); rx = p.getOrNull(0)?.toLongOrNull() ?: rx; tx = p.getOrNull(1)?.toLongOrNull() ?: tx }
            l.startsWith(">STATE:") -> {
                val st = l.substringAfter(':').split(',').getOrNull(1) ?: return
                when (st) {
                    "CONNECTED" -> { connected = true; onState("CONNECTED") }
                    "RECONNECTING" -> { connected = false; onState("RECONNECTING") }
                }
            }
            l.startsWith(">PASSWORD:Verification Failed") -> failed = "OpenVPN login failed"
            l.startsWith(">PASSWORD:Need") -> failed = "This .ovpn file needs a username / password or a key passphrase (not supported)"
            l.startsWith(">FATAL:") -> failed = "OpenVPN: " + l.substringAfter(':').take(150)
        }
    }

    /** OpenVPN's own output: keep what helps (errors, connected), hide the noise. */
    private fun logLine(l0: String) {
        val l = l0.replace(Regex("^\\S+ \\S+ "), "").trim()   // drop the date
        if (l.isEmpty()) return
        val keep = listOf("ERROR", "error", "failed", "Failed", "refused", "timeout", "Timeout", "TLS Error", "AUTH_FAILED", "Initialization Sequence Completed",
            "Peer Connection Initiated", "Restart", "Connection reset", "Data Channel:", "Exiting", "Options error", "Cannot")
        if (keep.any { l.contains(it) }) Core.log("OpenVPN: " + l.take(170))
        if (l.contains("Options error")) failed = "OpenVPN: " + l.substringAfter("Options error:").trim().take(150)
    }

    companion object {
        /** Directives that run programs, open files or change who OpenVPN is: never from an imported file. */
        private val BAD = setOf("up", "down", "script-security", "plugin", "management", "management-client", "management-hold",
            "management-query-passwords", "management-external-key", "management-external-cert", "log", "log-append", "daemon", "cd", "chroot",
            "user", "group", "writepid", "status", "tls-verify", "route-up", "route-pre-down", "ipchange", "learn-address", "auth-user-pass-verify",
            "client-connect", "client-disconnect", "tls-export-cert", "dev-node", "iproute", "config", "syslog", "echo", "setenv-safe", "machine-readable-output")

        fun clean(t: String): String {
            val out = StringBuilder()
            var inBlock = false
            for (raw in t.replace("\r", "").lines()) {
                val l = raw.trim()
                if (inBlock) { out.append(raw).append('\n'); if (l.startsWith("</")) inBlock = false; continue }
                if (l.startsWith("<") && !l.startsWith("</")) { inBlock = true; out.append(raw).append('\n'); continue }
                val k = l.split(Regex("\\s+")).firstOrNull()?.trimStart('-')?.lowercase() ?: ""
                if (k in BAD) continue
                out.append(raw).append('\n')
            }
            return out.toString()
        }

        fun prefix(mask: String): Int = try {
            java.net.InetAddress.getByName(mask).address.sumOf { Integer.bitCount(it.toInt() and 255) }
        } catch (e: Exception) { 32 }

        fun network(ip: String, p: Int): String = try {
            val b = java.net.InetAddress.getByName(ip).address
            for (i in b.indices) { val bits = (p - i * 8).coerceIn(0, 8); b[i] = (b[i].toInt() and (0xFF shl (8 - bits))).toByte() }
            java.net.InetAddress.getByAddress(b).hostAddress ?: ip
        } catch (e: Exception) { ip }
    }
}
