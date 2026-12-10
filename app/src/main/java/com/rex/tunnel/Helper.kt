package com.rex.tunnel

/**
 * A local helper that some config types need before Xray can send traffic: it opens a SOCKS port on 127.0.0.1
 * (SSH over a DNS tunnel, UDP Custom). Xray then sends everything to that port. VLESS, VMess, Trojan, Shadowsocks,
 * Hysteria2 and WireGuard need none: Xray talks to the server itself.
 */
interface Helper {
    val port: Int
    val alive: Boolean
    fun start()
    fun stop()

    companion object {
        fun needs(n: Node) = n.type == "udp" || n.type in Node.TUNNELS
        fun of(c: android.content.Context, n: Node): Helper? = when (n.type) {
            "udp" -> UdpCustom(c, n)
            "dnstt", "vay", "slip", "v2dns" -> DnsSsh(c, n)
            else -> null
        }
    }
}
