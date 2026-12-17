package com.rex.tunnel

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.SslErrorHandler
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Speed test inside the app. No address or site name is ever shown:
 * the loading screen is only a 0-100% count, then the page opens.
 *
 * This app is excluded from its own TUN (its engines dial out directly), so a
 * plain WebView would measure the direct connection, not the VPN. When
 * connected through Xray, WebView traffic is therefore sent through the
 * authenticated loopback SOCKS inbound (the same one the leak test uses,
 * forced via the proxy outbound) using AndroidX WebKit's ProxyController.
 * The SOCKS credentials never leave the process: a tiny loopback CONNECT
 * proxy, alive only while this screen is open, adds them on the way through.
 *
 * OpenVPN sessions have no such inbound, so there the test opens in the
 * phone's browser instead (the browser is inside the tunnel) rather than
 * silently measuring the direct connection.
 */
class SpeedActivity : Base() {
    private var web: WebView? = null
    private var proxy: LocalConnectProxy? = null
    private var proxyApplied = false
    private lateinit var errBox: LinearLayout
    private lateinit var loadBox: LinearLayout
    private lateinit var loadPct: android.widget.TextView
    private var shownPct = 0
    private var pageDone = false
    private val watchdog = Handler(Looper.getMainLooper())
    private val timeout = Runnable {
        if (!pageDone && !isFinishing && !isDestroyed) showError()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.background = pageBg()

        val frame = FrameLayout(this)
        val w = WebView(this)
        web = w
        w.settings.apply {
            javaScriptEnabled = true              // the speed page needs JS; no JS bridge is exposed
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            builtInZoomControls = true
            displayZoomControls = false
            loadWithOverviewMode = true
            useWideViewPort = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                showProgress(newProgress)
            }
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, req: WebResourceRequest?): Boolean {
                val u = req?.url ?: return false
                if (u.scheme == "https" && SpeedHosts.isSpeedHost(u.host)) return false
                // Anything else (help links etc.) goes to the real browser.
                try { startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { }
                return true
            }
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                if (url != null && url != "about:blank") { pageDone = false; showProgress(1); armWatchdog() }
            }
            override fun onReceivedError(view: WebView?, req: WebResourceRequest?, err: WebResourceError?) {
                if (req?.isForMainFrame == true) showError()
            }
            override fun onReceivedHttpError(view: WebView?, req: WebResourceRequest?, resp: WebResourceResponse?) {
                if (req?.isForMainFrame == true && (resp?.statusCode ?: 0) >= 400) showError()
            }
            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, err: SslError?) {
                handler?.cancel(); showError()
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null && url != "about:blank") {
                    pageDone = true; watchdog.removeCallbacks(timeout)
                    errBox.visibility = View.GONE; showProgress(100)
                }
            }
        }
        frame.addView(w, FrameLayout.LayoutParams(MATCH, MATCH))

        // Loading screen: ONLY the 0-100% count. No line, no icon, no name.
        loadBox = LinearLayout(this)
        loadBox.orientation = LinearLayout.VERTICAL
        loadBox.gravity = Gravity.CENTER
        loadBox.background = pageBg()
        loadPct = label("0%", 56f, C.text, true).also { it.gravity = Gravity.CENTER }
        loadBox.addView(loadPct)
        frame.addView(loadBox, FrameLayout.LayoutParams(MATCH, MATCH))

        errBox = LinearLayout(this)
        errBox.orientation = LinearLayout.VERTICAL
        errBox.gravity = Gravity.CENTER
        errBox.setPadding(dp(28), dp(28), dp(28), dp(28))
        errBox.visibility = View.GONE
        errBox.background = pageBg()
        errBox.addView(label("Could not load", 17f, C.text, true).also { it.gravity = Gravity.CENTER })
        errBox.addView(label("Check the connection, then try again.", 13f, C.muted).also {
            it.gravity = Gravity.CENTER; it.setPadding(0, dp(8), 0, dp(18))
        })
        errBox.addView(label("Try again", 15f, C.onAccent, true).also {
            it.gravity = Gravity.CENTER
            it.background = box(C.accent, dp(14).toFloat())
            it.setPadding(dp(26), dp(12), dp(26), dp(12))
            it.setOnClickListener { retry() }
        })
        frame.addView(errBox, FrameLayout.LayoutParams(MATCH, MATCH))
        root.addView(frame, lp(MATCH, 0, 1f))
        root.safeArea()
        setContentView(root)
        start()
    }

    /** 0→100 loading overlay; only moves forward, hides at 100. */
    private fun showProgress(p: Int) {
        shownPct = SpeedLoad.next(shownPct, p)
        if (::loadBox.isInitialized) {
            loadPct.text = "$shownPct%"
            loadBox.visibility = if (shownPct >= 100) View.GONE else View.VISIBLE
        }
    }

    private fun armWatchdog() {
        watchdog.removeCallbacks(timeout)
        watchdog.postDelayed(timeout, 35_000)
    }

    private fun showError() {
        watchdog.removeCallbacks(timeout)
        if (::loadBox.isInitialized) loadBox.visibility = View.GONE
        errBox.visibility = View.VISIBLE
    }

    private fun retry() {
        errBox.visibility = View.GONE
        pageDone = false; shownPct = 0; showProgress(1); armWatchdog()
        val w = web ?: return
        if (w.url.isNullOrEmpty() || w.url == "about:blank") start() else w.reload()
    }

    private fun start() {
        val w = web ?: return
        val connected = Core.state == Core.ON
        when {
            connected && Core.testProxyPort > 0 -> {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                    openBrowser(); finish(); return
                }
                val p = LocalConnectProxy(Core.testProxyPort, Core.testProxyUser, Core.testProxyPass)
                val port = p.start()
                if (port <= 0) { openBrowser(); finish(); return }
                proxy = p
                val cfg = ProxyConfig.Builder().addProxyRule(SpeedLoad.proxyRule(port)).build()
                ProxyController.getInstance().setProxyOverride(cfg, { it.run() }) {
                    proxyApplied = true
                    runOnUiThread { if (!isFinishing && !isDestroyed) { showProgress(1); armWatchdog(); w.loadUrl(SpeedHosts.URL) } }
                }
            }
            connected -> {
                // OpenVPN: no loopback inbound, and this app bypasses its own TUN,
                // so an in-app page would measure direct. The browser is tunnelled.
                openBrowser(); finish()
            }
            Core.state == Core.CONNECTING || Core.state == Core.BLOCKED -> {
                // Never silently measure direct while connecting/blocked (kill switch).
                toast("VPN is not connected yet"); finish()
            }
            else -> {
                clearProxy { if (!isFinishing && !isDestroyed) { showProgress(1); armWatchdog(); w.loadUrl(SpeedHosts.URL) } }
            }
        }
    }

    private fun openBrowser() {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SpeedHosts.URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (e: Exception) { toast("No browser found") }
    }

    private fun clearProxy(done: () -> Unit) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE))
            ProxyController.getInstance().clearProxyOverride({ it.run() }) { proxyApplied = false; runOnUiThread(done) }
        else done()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val w = web
        if (w != null && w.canGoBack()) w.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        watchdog.removeCallbacks(timeout)
        web?.let { w ->
            w.stopLoading()
            w.loadUrl("about:blank")
            w.clearHistory()
            w.clearCache(true)
            w.removeAllViews()
            w.destroy()
        }
        web = null
        CookieManager.getInstance().removeAllCookies(null)
        if (proxyApplied && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE))
            ProxyController.getInstance().clearProxyOverride({ it.run() }) { }
        proxy?.stop(); proxy = null
        super.onDestroy()
    }

}

/** Loading % + proxy rule, pure and unit-tested. */
internal object SpeedLoad {
    /** Monotonic 0..100: never jumps back, clamps bad values. */
    fun next(shown: Int, incoming: Int): Int =
        maxOf(shown.coerceIn(0, 100), incoming.coerceIn(0, 100))

    /**
     * The loopback hop is an HTTP CONNECT proxy (LocalConnectProxy), so the
     * WebView rule must be http:// — a socks:// rule made WebView speak
     * SOCKS5 to an HTTP proxy and the speed page never loaded.
     */
    fun proxyRule(port: Int): String = "http://127.0.0.1:$port"
}

/**
 * fast.com (Netflix) only: the page stays on fast.com, and the loopback proxy
 * carries nothing but fast.com and the Netflix test servers it measures
 * against, so no other app can use this hop to reach anything else.
 */
internal object SpeedHosts {
    const val URL = "https://fast.com/"
    private val PROXY_SUFFIXES = listOf("fast.com", "nflxvideo.net", "nflxext.com", "nflximg.net", "nflxso.net")
    private fun under(h: String, d: String) = h == d || h.endsWith(".$d")
    /** Page navigation: fast.com and its subdomains. */
    fun isSpeedHost(host: String?): Boolean {
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        return under(h, "fast.com")
    }
    /** Loopback proxy targets: fast.com plus Netflix's test-server domains. */
    fun proxyAllowed(host: String?): Boolean {
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        return PROXY_SUFFIXES.any { under(h, it) }
    }
}

/**
 * Loopback HTTP CONNECT proxy (random port, only while the speed screen is
 * open) that forwards through the authenticated SOCKS5 test inbound, adding
 * the per-session credentials inside the process. WebView's ProxyController
 * cannot carry SOCKS credentials, hence this hop.
 */
internal class LocalConnectProxy(private val socksPort: Int, private val user: String, private val pass: String) {
    @Volatile private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }

    fun start(): Int = try {
        val s = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        server = s
        pool.execute {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (e: Exception) { break }
                pool.execute { handle(c) }
            }
        }
        s.localPort
    } catch (e: Exception) { -1 }

    fun stop() {
        try { server?.close() } catch (e: Exception) { }
        server = null
        pool.shutdownNow()
    }

    private fun handle(client: Socket) {
        var upstream: Socket? = null
        try {
            client.soTimeout = 30_000
            val head = readHead(client.getInputStream()) ?: return
            val first = head.lineSequence().firstOrNull() ?: return
            val parts = first.split(' ')
            if (parts.size < 2) return
            val target = parseTarget(parts[0], parts[1]) ?: run {
                client.getOutputStream().write("HTTP/1.1 405 Method Not Allowed\r\n\r\n".toByteArray()); return
            }
            if (!SpeedHosts.proxyAllowed(target.first)) {
                client.getOutputStream().write("HTTP/1.1 403 Forbidden\r\n\r\n".toByteArray()); return
            }
            val up = Socket("127.0.0.1", socksPort)
            upstream = up
            up.soTimeout = 30_000
            socks5Connect(up, user, pass, target.first, target.second)
            up.soTimeout = 0; client.soTimeout = 0
            if (parts[0].equals("CONNECT", true)) {
                client.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                client.getOutputStream().flush()
            } else {
                // Plain HTTP absolute-form: rewrite to origin-form and forward the head.
                val uri = Uri.parse(parts[1])
                val path = (uri.encodedPath?.ifEmpty { "/" } ?: "/") + (uri.encodedQuery?.let { "?$it" } ?: "")
                val lines = head.split("\r\n").toMutableList()
                lines[0] = parts[0] + " " + path + " " + (parts.getOrNull(2) ?: "HTTP/1.1")
                up.getOutputStream().write(lines.joinToString("\r\n").toByteArray())
                up.getOutputStream().flush()
            }
            val t = Thread { pipe(up.getInputStream(), client.getOutputStream()) }.apply { isDaemon = true; start() }
            pipe(client.getInputStream(), up.getOutputStream())
            t.join(2_000)
        } catch (e: Exception) {
            try { client.getOutputStream().write("HTTP/1.1 502 Bad Gateway\r\n\r\n".toByteArray()) } catch (e2: Exception) { }
        } finally {
            try { upstream?.close() } catch (e: Exception) { }
            try { client.close() } catch (e: Exception) { }
        }
    }

    private fun pipe(inp: InputStream, out: OutputStream) {
        val buf = ByteArray(64 * 1024)
        try {
            while (true) {
                val n = inp.read(buf)
                if (n < 0) break
                out.write(buf, 0, n); out.flush()
            }
        } catch (e: Exception) { }
        try { out.flush() } catch (e: Exception) { }
    }

    /** Read request head byte-by-byte so no tunnel bytes are swallowed. */
    private fun readHead(inp: InputStream): String? {
        val sb = StringBuilder()
        var matched = 0
        while (sb.length < 32_768) {
            val b = inp.read()
            if (b < 0) return null
            sb.append(b.toChar())
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> return sb.toString()
                else -> if (b == '\r'.code) 1 else 0
            }
        }
        return null
    }

    private fun socks5Connect(s: Socket, user: String, pass: String, host: String, port: Int) {
        val out = s.getOutputStream(); val inp = s.getInputStream()
        val auth = user.isNotEmpty()
        out.write(if (auth) byteArrayOf(5, 2, 0, 2) else byteArrayOf(5, 1, 0)); out.flush()
        val sel = ByteArray(2); readFully(inp, sel)
        if (sel[0].toInt() != 5) throw Exception("socks version")
        if (sel[1].toInt() == 2) {
            val u = user.toByteArray(); val p = pass.toByteArray()
            out.write(byteArrayOf(1, u.size.toByte()) + u + byteArrayOf(p.size.toByte()) + p); out.flush()
            val r = ByteArray(2); readFully(inp, r)
            if (r[1].toInt() != 0) throw Exception("socks auth")
        } else if (sel[1].toInt() != 0) throw Exception("socks method")
        val hb = host.toByteArray(Charsets.UTF_8)
        require(hb.size <= 255)
        out.write(byteArrayOf(5, 1, 0, 3, hb.size.toByte()) + hb +
            byteArrayOf((port ushr 8).toByte(), port.toByte())); out.flush()
        val head = ByteArray(4); readFully(inp, head)
        if (head[1].toInt() != 0) throw Exception("socks connect " + head[1])
        val skip = when (head[3].toInt()) {
            1 -> 4; 4 -> 16
            3 -> { val l = inp.read(); if (l < 0) throw Exception("socks addr"); l }
            else -> throw Exception("socks addr type")
        }
        readFully(inp, ByteArray(skip + 2))
    }

    private fun readFully(inp: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = inp.read(buf, off, buf.size - off)
            if (n < 0) throw Exception("eof")
            off += n
        }
    }

    companion object {
        /** CONNECT host:port, or absolute http(s) URI → (host, port). Pure, unit-tested. */
        internal fun parseTarget(method: String, target: String): Pair<String, Int>? {
            if (method.equals("CONNECT", true)) {
                val i = target.lastIndexOf(':')
                if (i <= 0) return null
                val host = target.substring(0, i).trim('[', ']')
                val port = target.substring(i + 1).toIntOrNull() ?: return null
                return if (host.isNotEmpty() && port in 1..65535) host to port else null
            }
            val uri = try { java.net.URI(target) } catch (e: Exception) { return null }
            val host = uri.host ?: return null
            val port = if (uri.port > 0) uri.port else if (uri.scheme == "https") 443 else 80
            return host to port
        }
    }
}
