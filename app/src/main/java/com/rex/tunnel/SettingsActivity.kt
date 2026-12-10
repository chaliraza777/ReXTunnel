package com.rex.tunnel

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** Settings: general, DNS, Xray options. Changes are used on the next connect. */
class SettingsActivity : Base() {
    private lateinit var pane: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        val bar = LinearLayout(this)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(8), dp(12), dp(8), dp(4))
        val back = label("←", 22f, C.accent, true)
        back.gravity = Gravity.CENTER
        back.setOnClickListener { finish() }
        bar.addView(back, lp(dp(44), dp(44)))
        bar.addView(label("Settings", 18f, C.text, true))
        root.addView(bar)
        pane = LinearLayout(this)
        pane.orientation = LinearLayout.VERTICAL
        pane.setPadding(0, 0, 0, dp(30))
        val sv = ScrollView(this)
        sv.addView(pane)
        root.addView(sv, lp(MATCH, 0, 1f))
        root.safeArea()
        setContentView(root)
        draw()
    }

    private fun sec(t: String) { pane.addView(label(t, 13f, C.coral, true).also { it.setPadding(dp(18), dp(18), 0, dp(4)) }) }

    private fun row(t: String, sub: String, sw: Boolean?, go: () -> Unit) {
        val r = LinearLayout(this)
        r.gravity = Gravity.CENTER_VERTICAL
        r.background = press(C.bg, 0f)
        r.setPadding(dp(18), dp(11), dp(18), dp(11))
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.addView(label(t, 15f, C.text))
        if (sub.isNotEmpty()) c.addView(label(sub, 12f, C.muted))
        r.addView(c, lp(0, WRAP, 1f))
        if (sw != null) {
            val s = LinearLayout(this)
            s.gravity = if (sw) Gravity.END else Gravity.START
            s.background = box(if (sw) C.deep else C.line, dp(12).toFloat())
            s.setPadding(dp(3), dp(3), dp(3), dp(3))
            val k = View(this)
            k.background = box(if (sw) -0x1 else C.muted, dp(9).toFloat())
            s.addView(k, lp(dp(18), dp(18)))
            r.addView(s, lp(dp(44), dp(24)))
        }
        r.setOnClickListener { go() }
        pane.addView(r)
    }

    private fun tog(k: String, d: Boolean, t: String, sub: String) = row(t, sub, Store.flag(this, k, d)) { Store.setFlag(this, k, !Store.flag(this, k, d)); draw() }

    private fun txt(k: String, d: String, t: String, num: Boolean = false) = row(t, Store.str(this, k, d), null) {
        val e = input(t, Store.str(this, k, d), if (num) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT)
        AlertDialog.Builder(this).setTitle(t).setView(e)
            .setPositiveButton("Save") { _, _ -> Store.setStr(this, k, e.text.toString().trim().ifEmpty { d }); draw() }
            .setNegativeButton("Cancel", null).show()
    }

    /** This phone's addresses on Wi-Fi / hotspot (what other devices type as the proxy). */
    private fun myIps(): List<String> = try {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") && !it.name.startsWith("rmnet") && !it.name.startsWith("ccmni") }
            .flatMap { i -> i.inetAddresses.toList().filterIsInstance<java.net.Inet4Address>().map { it.hostAddress ?: "" } }.filter { it.isNotEmpty() }.distinct()
    } catch (e: Exception) { listOf() }

    private fun draw() {
        pane.removeAllViews()
        sec("General")
        tog("ipv6", false, "Enable IPv6", "Your server must support IPv6")
        tog("lan", true, "Bypass LAN", "Reach your router, printer and camera directly")
        sec("Proxy tethering (hotspot)")
        tog("share", false, "Share the VPN on the hotspot", "Other devices on your Wi-Fi hotspot use this phone's proxy")
        txt("socks", "10808", "SOCKS5 port", true)
        txt("http", "10809", "HTTP proxy port", true)
        if (Store.flag(this, "share", false)) {
            val ips = myIps()
            row(if (ips.isEmpty()) "Turn on the hotspot" else "Set on the other device", if (ips.isEmpty()) "No hotspot / Wi-Fi address found yet"
                else ips.joinToString("\n") { "HTTP proxy  $it : " + Store.str(this, "http", "10809") + "\nSOCKS5  $it : " + Store.str(this, "socks", "10808") }, null) { draw() }
            row("Note", "Reconnect the VPN after changing these. Works while the VPN is connected.", null) { }
        }
        sec("Network")
        row("Battery optimization", "Keep the VPN alive in the background", null) {
            try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) } catch (e: Exception) {
                try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (x: Exception) { }
            }
        }
        sec("DNS")
        txt("dns1", "1.1.1.1", "DNS primary")
        txt("dns2", "1.0.0.1", "DNS secondary")
        sec("Xray options")
        tog("sniff", true, "Content sniffing", "Better routing by domain name")
        tog("mux", false, "Enable Mux", "Many connections in one tunnel (not with Vision or XHTTP)")
        tog("frag", false, "Enable Fragment", "Split the TLS hello: can help on strict networks")
        if (Store.flag(this, "frag", false)) {
            txt("frag_p", "tlshello", "Fragment packets")
            txt("frag_l", "50-100", "Fragment length")
            txt("frag_i", "10-20", "Fragment interval (ms)")
        }
        sec("Appearance")
        row("Theme", if (C.light) "Light" else "Dark", null) { Store.setFlag(this, "light", !C.light); recreate() }
        sec("About")
        row("ReX Tunnel " + (try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }), "github.com/chaliraza777/ReXTunnel", null) {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/chaliraza777/ReXTunnel"))) } catch (e: Exception) { }
        }
    }
}
