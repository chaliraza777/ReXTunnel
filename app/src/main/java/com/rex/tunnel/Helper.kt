package com.rex.tunnel

/**
 * A local helper that some config types need before Xray can send traffic: it opens a SOCKS port on 127.0.0.1
 * (SSH over a DNS tunnel, UDP Custom). Xray then sends everything to that port. VLESS, VMess, Trojan, Shadowsocks,
 * Hysteria2 and WireGuard need none: Xray talks to the server itself.
 */
interface Helper {
    val port: Int
    val ports: List<Int> get() = listOf(port)
    val alive: Boolean
    fun start()
    fun stop()

    companion object {
        fun needs(n: Node) = n.type == "udp" || n.type in Node.TUNNELS
        fun of(c: android.content.Context, n: Node, quiet: Boolean = false): Helper? = when (n.type) {
            "udp" -> UdpCustom(c, n)
            "slip" -> DnsSsh(c, n, quiet = quiet)          // Slipstream uses all resolvers itself (multipath)
            "dnstt", "vay", "v2dns" -> if (n.par > 1 && !quiet) Multi(c, n) else DnsSsh(c, n, quiet = quiet)
            else -> null
        }
    }
}

/** Parallel DNS tunnels: N engines (resolvers taken in turn), Xray spreads the connections over their ports. */
class Multi(private val c: android.content.Context, private val n: Node) : Helper {
    private val list = mutableListOf<DnsSsh>()
    private val all = java.util.Collections.synchronizedList(mutableListOf<DnsSsh>())   // every engine started, so stop() can end them even mid-start
    override val port: Int get() = list.firstOrNull()?.port ?: 0
    override val ports: List<Int> get() = list.map { it.port }
    override val alive: Boolean get() = list.isNotEmpty() && list.all { it.alive }

    override fun start() {
        val rs = n.resList
        val ts = (0 until n.par.coerceIn(1, 4)).map { i ->
            val h = DnsSsh(c, n, rs[i % rs.size], tag = " #" + (i + 1)).also { all.add(it) }
            Thread { try { h.start() } catch (e: Exception) { Core.log("Tunnel #" + (i + 1) + ": " + (e.message ?: "failed")) } } to h
        }
        ts.forEach { it.first.start() }
        ts.forEach { it.first.join(70000) }
        list.clear(); list.addAll(ts.map { it.second }.filter { it.alive })
        if (list.isEmpty()) { stop(); throw Exception("No tunnel started") }
        if (list.size < ts.size) Core.log("Using " + list.size + " of " + ts.size + " tunnels")
        ts.map { it.second }.filter { !it.alive }.forEach { it.stop() }
    }

    override fun stop() { all.toList().forEach { try { it.stop() } catch (e: Exception) { } }; all.clear(); list.clear() }
}
