package com.rex.tunnel

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.util.UUID
import java.util.concurrent.Executors

/** Configs (with subscription tabs) on the first page, the log on the second (swipe), play / stop at the bottom. */
class MainActivity : Base() {
    companion object {
        const val CONNECT = "com.rex.tunnel.CONNECT"
        const val TOGGLE = "com.rex.tunnel.TOGGLE"
        const val PING = "com.rex.tunnel.PING"
    }
    private val pool = Executors.newFixedThreadPool(6)
    private var list = listOf<Profile>()
    private lateinit var tabs: LinearLayout
    private lateinit var cfgList: ListView
    private lateinit var logList: ListView
    private lateinit var empty: TextView
    private lateinit var fab: TextView
    private lateinit var status: TextView
    private lateinit var dots: List<View>
    private val ad = CfgAd()
    private val logAd = LogAd()
    private val ui = Handler(Looper.getMainLooper())
    private var lastRx = -1L
    private var lastTx = -1L

    private val scan = registerForActivityResult(ScanContract()) { r -> r.contents?.let { importText(it) } }
    private val openFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { u -> u?.let { readUri(it) } }
    private var pendingSave = ""
    private val saveFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")) { u ->
        if (u != null) try { contentResolver.openOutputStream(u)?.use { it.write(pendingSave.toByteArray()) }; toast("Saved") } catch (e: Exception) { toast("Could not save: " + (e.message ?: "")) }
    }

    /** A config file (txt, conf, rext…) from the file picker, "Open with" or a share. */
    private fun readUri(u: android.net.Uri) {
        val t = try { contentResolver.openInputStream(u)?.use { String(it.readBytes().take(2_000_000).toByteArray(), Charsets.UTF_8) } } catch (e: Exception) { null }
        if (t.isNullOrBlank()) { toast("Could not read the file"); return }
        importText(t)
    }

    private fun saveText(name: String, text: String) {
        pendingSave = text
        saveFile.launch(name.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifEmpty { "config" } + ".txt")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.tab = Store.str(this, "tab", "default")   // remember the last subscription tab across restarts
        maybeCheckUpdate()
        val frame = FrameLayout(this)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        frame.addView(root, FrameLayout.LayoutParams(MATCH, MATCH))

        // top bar
        val bar = LinearLayout(this)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(6), dp(10), dp(4), dp(4))
        bar.addView(ico("menu") { drawer(true) })
        bar.addView(label("ReX Tunnel", 19f, C.text, true).also { it.setPadding(dp(8), 0, 0, 0) }, lp(0, WRAP, 1f))
        bar.addView(ico("paste") { importClipboard() })
        bar.addView(ico("qr") { scanQr() })
        bar.addView(ico("pulse") { pingAll() })
        bar.addView(ico("plus") { addMenu() })
        val more = ico("more") { }
        more.setOnClickListener { moreMenu(more) }
        bar.addView(more)
        root.addView(bar)

        // subscription tabs
        val hs = HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        tabs = LinearLayout(this)
        tabs.gravity = Gravity.CENTER_VERTICAL
        tabs.setPadding(dp(12), dp(6), dp(12), dp(6))
        hs.addView(tabs)
        root.addView(hs)
        subCard = LinearLayout(this)
        subCard.orientation = LinearLayout.VERTICAL
        root.addView(subCard, lp(MATCH, WRAP).also { it.setMargins(dp(14), 0, dp(14), dp(6)) })

        // page dots
        val dr = LinearLayout(this)
        dr.gravity = Gravity.CENTER
        val d1 = View(this); val d2 = View(this)
        dr.addView(d1, lp(dp(18), dp(6)).also { it.marginEnd = dp(6) })
        dr.addView(d2, lp(dp(6), dp(6)))
        dots = listOf(d1, d2)
        root.addView(dr, lp(MATCH, WRAP).also { it.bottomMargin = dp(4) })

        // pages: configs | logs
        cfgList = ListView(this)
        cfgList.adapter = ad
        cfgList.divider = null
        cfgList.dividerHeight = 0
        cfgList.setPadding(dp(12), 0, dp(12), dp(110))
        cfgList.clipToPadding = false
        cfgList.setSelector(android.R.color.transparent)
        empty = label("", 14f, C.muted)
        empty.gravity = Gravity.CENTER
        empty.setPadding(dp(30), dp(60), dp(30), 0)
        val p1 = FrameLayout(this)
        swipe = androidx.swiperefreshlayout.widget.SwipeRefreshLayout(this)
        swipe.setColorSchemeColors(C.accent)
        swipe.setProgressBackgroundColorSchemeColor(C.card)
        swipe.addView(cfgList)
        swipe.setOnRefreshListener { pullRefresh() }
        p1.addView(swipe, FrameLayout.LayoutParams(MATCH, MATCH))
        p1.addView(empty, FrameLayout.LayoutParams(MATCH, WRAP))

        val p2 = LinearLayout(this)
        p2.orientation = LinearLayout.VERTICAL
        val lb = LinearLayout(this)
        lb.gravity = Gravity.CENTER_VERTICAL
        lb.setPadding(dp(16), 0, dp(8), dp(4))
        lb.addView(label("Logs", 15f, C.text, true), lp(0, WRAP, 1f))
        val lv = label("⚡", 17f, C.amber, true)
        lv.gravity = Gravity.CENTER
        lv.setOnClickListener { liveTap() }
        liveBtn = lv
        lb.addView(lv, lp(dp(36), dp(36)).also { it.marginEnd = dp(4) })
        lb.addView(rowIco("copy", C.accent) { copyText(synchronized(Core.logs) { Core.logs.joinToString("\n") }) })
        lb.addView(rowIco("trash", C.red) { synchronized(Core.logs) { Core.logs.clear() }; Core.changed() })
        p2.addView(lb)
        logList = ListView(this)
        logList.adapter = logAd
        logList.divider = null
        logList.setPadding(dp(14), 0, dp(14), dp(110))
        logList.clipToPadding = false
        logList.transcriptMode = ListView.TRANSCRIPT_MODE_ALWAYS_SCROLL
        p2.addView(logList, lp(MATCH, 0, 1f))

        val pager = ViewPager2(this)
        val pages = listOf<View>(p1, p2)
        pager.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = 2
            override fun getItemViewType(position: Int) = position
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val v = pages[viewType]
                (v.parent as? ViewGroup)?.removeView(v)
                v.layoutParams = RecyclerView.LayoutParams(MATCH, MATCH)
                return object : RecyclerView.ViewHolder(v) {}
            }
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {}
        }
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) { drawDots(position) }
        })
        this.pager = pager
        root.addView(pager, lp(MATCH, 0, 1f))

        // status line
        status = label("", 12f, C.muted)
        status.setPadding(dp(16), dp(8), dp(90), dp(14))
        root.addView(status)

        // play / stop
        fab = label("▶", 27f, C.onAccent, true)
        fab.gravity = Gravity.CENTER
        fab.background = fabBg(C.deep, C.accent)
        fab.elevation = dp(12).toFloat()
        fab.setPadding(0, 0, 0, dp(1))
        fab.setOnClickListener { toggle() }
        frame.addView(fab, FrameLayout.LayoutParams(dp(66), dp(66), Gravity.BOTTOM or Gravity.END).also { it.setMargins(0, 0, dp(20), dp(24)) })

        // 🎮 Game mode, above ▶
        val gm = label("🎮", 19f, C.text, true)
        gm.gravity = Gravity.CENTER
        gm.elevation = dp(8).toFloat()
        gm.setOnClickListener { gameTap() }
        gm.setOnLongClickListener { gameInfo(); true }
        gameBtn = gm
        frame.addView(gm, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.BOTTOM or Gravity.END).also { it.setMargins(0, 0, dp(31), dp(102)) })
        drawGame()

        drawerView = buildDrawer(frame)
        frame.safeArea()
        setContentView(frame)
        drawDots(0)
        Core.live = Store.flag(this, "live", false)
        drawLive()
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
        handleIntent(intent)
    }

    private var pager: ViewPager2? = null
    private var gameBtn: TextView? = null

    /** 🎮 Game mode on / off. Connected: reconnects with the new settings in a second. */
    private fun gameTap() {
        val on = !Core.game(this)
        Store.setFlag(this, "game", on)
        drawGame()
        val n = Store.selected(this)?.node
        toast(if (!on) "Game mode off" else if (n != null && n.type in Node.DNS) "Game mode on · this SSH DNS config can not carry games: use WireGuard / Hysteria2" else "Game mode on: low ping")
        Core.log(if (on) "Game mode on" else "Game mode off")
        if (Core.state != Core.OFF) TunService.restart(this)
    }

    private fun gameInfo() {
        AlertDialog.Builder(this).setTitle("🎮 Game mode").setMessage(
            "Low ping first, for PUBG, Free Fire, COD…\n\n• Mux off (game packets never wait behind downloads)\n• Fragment off\n• UDP never blocked\n• Smaller packets (MTU 1400)\n• Live ping on the main screen\n\nBest: WireGuard, Hysteria2, UDP Custom. Good: VLESS, VMess, Trojan, Shadowsocks. SSH over DNS can not carry games.\n\nTurning it off brings back your own settings.")
            .setPositiveButton("OK", null).show()
    }

    private fun drawGame() {
        val b = gameBtn ?: return
        val on = Core.game(this)
        b.background = fabBg(if (on) C.amber else C.card, if (on) C.amber else C.line)
        b.alpha = if (on) 1f else 0.9f
    }
    private lateinit var subCard: LinearLayout
    private var liveBtn: TextView? = null

    /** ⚡ in the log header: continuous ping (every 2 s through the tunnel, written in the log) on / off. */
    private fun liveTap() {
        Core.live = !Core.live
        Store.setFlag(this, "live", Core.live)
        if (!Core.live) Core.livePing = -1
        Core.log(if (Core.live) "[ping] Continuous ping on" + (if (Core.state != Core.ON) " (starts when connected)" else "") else "[ping] Continuous ping off")
        drawLive()
    }

    private fun drawLive() {
        val b = liveBtn ?: return
        b.setTextColor(if (Core.live) C.onAccent else C.amber)
        b.background = box(if (Core.live) C.amber else (C.amber and 0x00FFFFFF) or 0x22000000, dp(18).toFloat())
    }
    private lateinit var swipe: androidx.swiperefreshlayout.widget.SwipeRefreshLayout
    private var drawerView: FrameLayout? = null
    private val errs = HashMap<String, String>()

    private fun ico(kind: String, go: () -> Unit): View {
        val v = Ico(this, kind)
        v.background = press(0x00000000, dp(20).toFloat())
        v.setOnClickListener { go() }
        v.layoutParams = lp(dp(44), dp(44))
        return v
    }

    /** Pull down: update this subscription (the Default tab: ping test). */
    private fun pullRefresh() {
        val g = Store.groups(this).firstOrNull { it.id == Store.tab && it.id != "default" }
        if (g != null) update(g) else { pingAll(); swipe.isRefreshing = false }
    }

    /** A menu row: line icon + text (used by the ⋮ menu and the side menu). */
    private fun menuRow(kind: String, t: String, sub: String = "", tint: Int = C.accent, go: () -> Unit): View {
        val r = LinearLayout(this)
        r.gravity = Gravity.CENTER_VERTICAL
        r.setPadding(dp(14), dp(10), dp(18), dp(10))
        r.background = press(0x00000000, dp(10).toFloat())
        val ib = FrameLayout(this)
        ib.background = box((tint and 0x00FFFFFF) or 0x22000000, dp(10).toFloat())
        val ic = Ico(this, kind); ic.color = tint
        ib.addView(ic, FrameLayout.LayoutParams(dp(34), dp(34)))
        r.addView(ib, lp(dp(34), dp(34)))
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(14), 0, 0, 0)
        c.addView(label(t, 15f, C.text))
        if (sub.isNotEmpty()) c.addView(label(sub, 11f, C.muted))
        r.addView(c, lp(0, WRAP, 1f))
        r.setOnClickListener { go() }
        return r
    }

    /** ⋮ menu (top right): rounded card with icons. */
    private fun moreMenu(anchor: View) {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.background = box(C.card, dp(16).toFloat(), C.line, 1)
        col.elevation = dp(12).toFloat()
        col.setPadding(dp(6), dp(6), dp(6), dp(6))
        val pw = android.widget.PopupWindow(col, dp(250), WRAP, true)
        fun add(k: String, t: String, tint: Int = C.accent, go: () -> Unit) = col.addView(menuRow(k, t, "", tint) { pw.dismiss(); go() }, lp(MATCH, WRAP))
        val g = Store.groups(this).firstOrNull { it.id == Store.tab && it.id != "default" }
        add("bolt", "Ping all", C.green) { pingAll() }
        add("sort", "Sort by ping") { sortByPing() }
        if (g != null) add("refresh", "Update subscription") { update(g) }
        add("link", "Add subscription") { addSub() }
        add("log", "Import from file") { openFile.launch(arrayOf("*/*")) }
        add("share", "Export this tab to file") {
            val lines = list.filter { it.node?.locked != true }.mapNotNull { it.node?.toLink() ?: it.link }   // locked configs are never exported
            if (lines.isEmpty()) toast("Nothing to export here") else saveText(Store.groups(this).firstOrNull { it.id == Store.tab }?.name ?: "configs", lines.joinToString("\n"))
        }
        add("trash", "Delete configs that failed", C.red) { deleteFailed() }
        pw.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        pw.elevation = dp(12).toFloat()
        pw.animationStyle = android.R.style.Animation_Dialog
        pw.showAsDropDown(anchor, -dp(206), -dp(4))
    }

    private fun sortByPing() {
        val all = Store.profiles(this)
        val mine = all.filter { it.group == Store.tab }.sortedBy { if (it.ping > 0) it.ping else Int.MAX_VALUE }
        Store.saveProfiles(this, all.filter { it.group != Store.tab } + mine)
        reload()
    }

    private fun deleteFailed() {
        val bad = list.filter { it.ping == 0 || errs.containsKey(it.id) }
        if (bad.isEmpty()) { toast("Run Ping all first"); return }
        AlertDialog.Builder(this).setMessage("Delete " + bad.size + " config(s) that failed the ping test?").setPositiveButton("Delete") { _, _ ->
            val ids = bad.map { it.id }.toSet()
            Store.saveProfiles(this, Store.profiles(this).filter { it.id !in ids }); reload()
        }.setNegativeButton("Cancel", null).show()
    }

    /** Side menu from the left: header card (status + selected config), then rows with icons. */
    private var drawerHead: LinearLayout? = null
    private fun buildDrawer(frame: FrameLayout): FrameLayout {
        val over = FrameLayout(this)
        over.setBackgroundColor(0x99000000.toInt())
        over.visibility = View.GONE
        over.setOnClickListener { drawer(false) }
        val panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        val pbg = android.graphics.drawable.GradientDrawable().also { it.setColor(C.bg); val r = dp(22).toFloat(); it.cornerRadii = floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f) }
        panel.background = pbg
        panel.isClickable = true
        panel.elevation = dp(16).toFloat()
        panel.setPadding(dp(12), dp(34), dp(12), dp(16))
        val v = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }

        // header
        val head = LinearLayout(this)
        head.orientation = LinearLayout.VERTICAL
        head.background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(C.deep, C.accent)).also { it.cornerRadius = dp(18).toFloat() }
        head.setPadding(dp(16), dp(16), dp(16), dp(16))
        val hr = LinearLayout(this)
        hr.gravity = Gravity.CENTER_VERTICAL
        val logo = ImageView(this)
        logo.setImageResource(R.drawable.logo)
        logo.background = box(0x33FFFFFF, dp(14).toFloat())
        logo.setPadding(dp(6), dp(6), dp(6), dp(6))
        hr.addView(logo, lp(dp(46), dp(46)))
        val tc = LinearLayout(this)
        tc.orientation = LinearLayout.VERTICAL
        tc.setPadding(dp(12), 0, 0, 0)
        tc.addView(label("ReX Tunnel", 19f, C.onAccent, true))
        tc.addView(label("v$v", 12f, 0xCCFFFFFF.toInt()))
        hr.addView(tc, lp(0, WRAP, 1f))
        head.addView(hr)
        val st = LinearLayout(this)
        st.orientation = LinearLayout.VERTICAL
        st.background = box(0x26FFFFFF, dp(12).toFloat())
        st.setPadding(dp(12), dp(9), dp(12), dp(9))
        head.addView(st, lp(MATCH, WRAP).also { it.topMargin = dp(14) })
        drawerHead = st
        panel.addView(head, lp(MATCH, WRAP))

        val items = LinearLayout(this)
        items.orientation = LinearLayout.VERTICAL
        items.setPadding(0, dp(10), 0, 0)
        fun item(k: String, t: String, sub: String = "", tint: Int = C.accent, go: () -> Unit) = items.addView(menuRow(k, t, sub, tint) { drawer(false); go() }, lp(MATCH, WRAP))
        fun sec(t: String) = items.addView(label(t.uppercase(), 11f, C.muted, true).also { it.setPadding(dp(16), dp(12), 0, dp(4)); it.letterSpacing = 0.08f })
        sec("Configs")
        item("plus", "Add config") { addMenu() }
        item("link", "Add subscription") { addSub() }
        item("bolt", "Ping all", "Real delay through each config", C.green) { pingAll() }
        sec("Tools")
        item("globe", "What's my IP?", "IP, country and ISP") { myIp() }
        item("tile", "Add quick toggle", "Connect from the quick panel") { QuickTile.askAdd(this) { toast(it) } }
        item("log", "Logs") { pager?.setCurrentItem(1, true) }
        item("id", "My device ID", "For configs locked to this phone") { showDeviceId() }
        sec("App")
        item(if (C.light) "moon" else "sun", if (C.light) "Dark theme" else "Light theme") { Store.setFlag(this, "light", !C.light); recreate() }
        item("globe", "Rules", "Block ads / torrent, sites direct or through the VPN") { startActivity(Intent(this, SettingsActivity::class.java).putExtra("page", "rules")) }
        item("gear", "Settings") { startActivity(Intent(this, SettingsActivity::class.java)) }
        item("info", "About") {
            AlertDialog.Builder(this).setTitle("ReX Tunnel $v")
                .setMessage("A simple VPN client for your own servers (ReXUI and any V2Ray panel).\nOpen source (GPL-3.0): github.com/chaliraza777/ReXTunnel\n© 2026 Ali (chaliraza777)")
                .setPositiveButton("OK", null).show()
        }
        val sv = android.widget.ScrollView(this)
        sv.isVerticalScrollBarEnabled = false
        sv.addView(items)
        panel.addView(sv, lp(MATCH, 0, 1f))
        panel.addView(label("For your own servers only", 11f, C.muted).also { it.gravity = Gravity.CENTER; it.setPadding(0, dp(8), 0, 0) }, lp(MATCH, WRAP))
        over.addView(panel, FrameLayout.LayoutParams(dp(300), MATCH, Gravity.START))
        frame.addView(over, FrameLayout.LayoutParams(MATCH, MATCH))
        return over
    }

    private fun drawHead() {
        val st = drawerHead ?: return
        st.removeAllViews()
        val n = Store.selected(this)?.node
        val (t, col) = when (Core.state) { Core.ON -> "● Connected" to 0xFF7CF5BE.toInt(); Core.CONNECTING -> "● Connecting…" to 0xFFFFD98A.toInt(); else -> "○ Not connected" to C.onAccent }
        st.addView(label(t, 13f, col, true))
        st.addView(label(n?.name?.ifEmpty { "No name" } ?: "No config selected", 13f, C.onAccent).also { it.maxLines = 1; it.ellipsize = TextUtils.TruncateAt.END })
        if (n != null) st.addView(label(n.label + (if (Core.state == Core.ON) "  ·  " + Store.size(Core.sessRx + Core.sessTx) else ""), 11f, 0xCCFFFFFF.toInt()))
    }

    private fun drawer(open: Boolean) {
        val o = drawerView ?: return
        val panel = o.getChildAt(0)
        if (open) {
            drawHead()
            o.visibility = View.VISIBLE
            panel.translationX = -dp(300).toFloat()
            panel.animate().translationX(0f).setDuration(180).start()
            o.alpha = 0f; o.animate().alpha(1f).setDuration(180).start()
        } else {
            panel.animate().translationX(-dp(300).toFloat()).setDuration(160).start()
            o.animate().alpha(0f).setDuration(160).withEndAction { o.visibility = View.GONE }.start()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawerView?.visibility == View.VISIBLE) { drawer(false); return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }
    private val onCore: () -> Unit = { drawState(); logAd.notifyDataSetChanged() }

    override fun onResume() { super.onResume(); Core.listen(onCore); reload(); drawState(); ui.post(tick); drawGame(); autoUsage() }

    /** Data used / limit / days left from the panel, refreshed quietly (configs are not touched). */
    private fun autoUsage() {
        val now = System.currentTimeMillis()
        val due = Store.groups(this).filter { it.id != "default" && it.url.isNotEmpty() && now - (Store.str(this, "usage_at_" + it.id, "0").toLongOrNull() ?: 0) > 30 * 60_000L }
        if (due.isEmpty()) return
        due.forEach { Store.setStr(this, "usage_at_" + it.id, now.toString()) }
        pool.execute {
            for (g in due) {   // one at a time: Core.subInfo holds the last answer
                val info = try { synchronized(Core) { Core.fetchSub(g.url, g.pin); Core.subInfo } } catch (e: Throwable) { null } ?: continue
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    val gs = Store.groups(this); gs.firstOrNull { it.id == g.id }?.let { x -> x.up = info[0]; x.down = info[1]; x.total = info[2]; x.expire = info[3] }
                    Store.saveGroups(this, gs)
                    if (Store.tab == g.id) drawSubCard(gs.firstOrNull { it.id == g.id })
                }
            }
        }
    }
    override fun onPause() { super.onPause(); Core.unlisten(onCore); ui.removeCallbacks(tick) }
    override fun onDestroy() { super.onDestroy(); pool.shutdownNow() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }

    /** Links shared to the app (or opened from a browser). */
    private fun handleIntent(i: Intent?) {
        val stream = if (i?.action == Intent.ACTION_SEND) @Suppress("DEPRECATION") (i.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)) else null
        if (stream != null) { readUri(stream); return }
        if (i?.action == Intent.ACTION_VIEW && (i.data?.scheme == "content" || i.data?.scheme == "file")) { i.data?.let { readUri(it) }; return }
        when (i?.action) {
            CONNECT -> { if (Core.state == Core.OFF) toggle(); return }
            TOGGLE -> { toggle(); return }
            PING -> { ui.postDelayed({ pingAll() }, 300); return }
        }
        val t = i?.getStringExtra(Intent.EXTRA_TEXT) ?: i?.dataString ?: return
        if (t.contains("://")) importText(t)
    }

    private fun icon(t: String, go: () -> Unit): TextView {
        val v = label(t, 18f, C.accent)
        v.gravity = Gravity.CENTER
        v.background = press(0x00000000, dp(20).toFloat())
        v.setOnClickListener { go() }
        v.layoutParams = lp(dp(40), dp(40))
        return v
    }

    private fun drawDots(p: Int) {
        dots.forEachIndexed { i, v ->
            v.background = box(if (i == p) C.accent else C.line, dp(3).toFloat())
            v.layoutParams = (v.layoutParams as LinearLayout.LayoutParams).also { it.width = dp(if (i == p) 18 else 6) }
        }
    }

    /** Quiet update check at most once a day; a newer version shows a tappable banner (toast). */
    private fun maybeCheckUpdate() {
        val now = System.currentTimeMillis()
        val last = Store.str(this, "upchk", "0").toLongOrNull() ?: 0
        if (now - last < 86_400_000L) return
        Store.setStr(this, "upchk", now.toString())
        Update.check(this) { info ->
            if (!isFinishing && info != null && info.newer) {
                AlertDialog.Builder(this).setTitle("Update available")
                    .setMessage("ReX Tunnel v" + info.latest + " is available (you have v" + info.current + ").")
                    .setPositiveButton("Download") { _, _ -> try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(info.url))) } catch (e: Exception) {} }
                    .setNegativeButton("Later", null).show()
            }
        }
    }

    // ---- list ----
    private fun reload() {
        val groups = Store.groups(this)
        if (groups.none { it.id == Store.tab }) Store.tab = "default"
        Store.setStr(this, "tab", Store.tab)
        tabs.removeAllViews()
        val add = label("＋", 18f, C.onAccent, true)
        add.gravity = Gravity.CENTER
        add.background = press(C.accent, dp(12).toFloat())
        add.setOnClickListener { addSub() }
        tabs.addView(add, lp(dp(36), dp(36)).also { it.marginEnd = dp(8) })
        for (g in groups) {
            val c = chip(g.name, g.id == Store.tab)
            c.setOnClickListener { Store.tab = g.id; reload() }
            c.setOnLongClickListener { groupMenu(g); true }
            tabs.addView(c, lp(WRAP, WRAP).also { it.marginEnd = dp(6) })
        }
        drawSubCard(groups.firstOrNull { it.id == Store.tab })
        list = Store.profiles(this).filter { it.group == Store.tab }
        empty.text = if (list.isEmpty()) (if (Store.tab == "default") "No configs yet.\n\nCopy a link (vless, vmess, trojan, ss, hysteria2, wireguard, UDP Custom) or a WireGuard file and tap 📋,\nscan a QR (▦), or add a subscription with ＋." else "This subscription is empty. Long press its tab to update it.") else ""
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        ad.notifyDataSetChanged()
    }

    /** A round gradient background for the connect button, with a soft ring. */
    private fun fabBg(a: Int, b: Int): android.graphics.drawable.GradientDrawable {
        val g = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(a, b))
        g.shape = android.graphics.drawable.GradientDrawable.OVAL
        g.setStroke(dp(3), 0x33FFFFFF)
        return g
    }

    private fun drawState() {
        val on = Core.state == Core.ON
        fab.text = if (Core.state == Core.OFF) "▶" else "■"
        fab.background = when (Core.state) {
            Core.ON -> fabBg(0xFF1BAE6B.toInt(), C.green)
            Core.CONNECTING -> fabBg(0xFFCF8A1E.toInt(), C.amber)
            else -> fabBg(C.deep, C.accent)
        }
        if (Core.state == Core.OFF) status.text = "Not connected" + (Store.selected(this)?.node?.let { " · " + it.name } ?: "")
        else if (Core.state == Core.CONNECTING) status.text = "Connecting · " + Core.name
        ad.notifyDataSetChanged()
        if (drawerView?.visibility == View.VISIBLE) drawHead()
        drawLive()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (Core.state == Core.ON) {
                val s = (System.currentTimeMillis() - Core.since) / 1000
                val t = String.format("%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
                val sp = "   ↓ " + speed(Core.rxSpeed.toDouble()) + "   ↑ " + speed(Core.txSpeed.toDouble())
                val pg = if (Core.live || Core.game(this@MainActivity)) "   · " + (if (Core.livePing > 0) "${Core.livePing} ms" else "ping…") else ""
                status.text = "● Connected · $t$sp   · " + Store.size(Core.sessRx + Core.sessTx) + pg
                status.setTextColor(C.green)
            } else { lastRx = -1; status.setTextColor(C.muted) }
            ui.postDelayed(this, 1000)
        }
    }

    // ---- connect ----
    private fun toggle() {
        if (Core.state != Core.OFF) { TunService.stop(this); return }
        if (Store.selected(this) == null) { toast("Choose a config first"); return }
        val i = VpnService.prepare(this)
        if (i != null) {
            @Suppress("DEPRECATION") startActivityForResult(i, 7)
        } else go()
    }

    private fun go() { TunService.start(this); pager?.setCurrentItem(1, true) }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 7 && resultCode == RESULT_OK) go()
    }

    // ---- import ----
    private fun importClipboard() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: ""
        if (t.isBlank()) { toast("The clipboard is empty"); return }
        importText(t)
    }

    private fun importText(t: String) {
        val s = t.trim()
        if ((s.startsWith("http://") && Node.parse(s) == null) || s.startsWith("https://")) { addSub(s); return }
        val nodes = Node.parseMany(s)
        if (nodes.isEmpty()) { toast("No config found (vless, vmess, trojan, ss, hysteria2, wireguard, .ovpn)"); return }
        val g = "default"
        Store.add(this, g, nodes)
        Store.tab = g
        Core.log("Imported " + nodes.size + " config(s)")
        toast("Added " + nodes.size)
        reload()
        if (nodes.size == 1 && nodes[0].type == "ovpn") { Store.profiles(this).lastOrNull()?.let { Store.select(this, it.id) }; toast("OpenVPN config added: tap ▶ to connect"); ad.notifyDataSetChanged() }
        else if (nodes.size == 1 && nodes[0].locked) lockInfo(nodes[0])
        else if (nodes.size == 1) Store.profiles(this).lastOrNull()?.let { startActivity(Intent(this, EditActivity::class.java).putExtra("id", it.id)) }
    }

    private fun scanQr() {
        scan.launch(ScanOptions().setPrompt("Scan a config or subscription QR").setBeepEnabled(false).setOrientationLocked(true).setCaptureActivity(Scan::class.java))
    }

    private fun addMenu() {
        sheet("Add config", listOf(
            Item("link", "Add subscription") { addSub() },
            Item("paste", "Import from clipboard") { importClipboard() },
            Item("qr", "Scan QR code") { scanQr() },
            Item("log", "Import from file") { openFile.launch(arrayOf("*/*")) },
            Item("edit", "Add manual config", C.accent) { manual("vless") },
        ))
    }

    private fun manual(type: String) { startActivity(Intent(this, EditActivity::class.java).putExtra("type", type).putExtra("group", "default")) }

    private fun addSub(url0: String = "") {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        val nm = input("Name (for example Greencloud)")
        val url = input("Subscription link (https://…/sub/…)", url0, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        box.addView(nm)
        box.addView(url, lp(MATCH, WRAP).also { it.topMargin = dp(10) })
        AlertDialog.Builder(this).setTitle("Add subscription").setView(box)
            .setPositiveButton("Add") { _, _ ->
                val u = url.text.toString().trim()
                if (!u.startsWith("https://")) { toast("The link must start with https://"); return@setPositiveButton }
                val g = Group(UUID.randomUUID().toString(), nm.text.toString().trim().ifEmpty { try { java.net.URL(u).host.substringBefore('.') } catch (e: Exception) { "Sub" } }, u)
                val gs = Store.groups(this); gs.add(g); Store.saveGroups(this, gs)
                Store.tab = g.id
                reload()
                update(g)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun update(g: Group) {
        Core.log("Updating " + g.name + "…")
        toast("Updating " + g.name + "…")
        pool.execute {
            var info: LongArray? = null
            val r = try { synchronized(Core) { Core.fetchSub(g.url, g.pin).also { info = Core.subInfo } } } catch (e: Throwable) { null to (e.message ?: "error") }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                swipe.isRefreshing = false
                val nodes = r.first
                if (nodes == null) { Core.log("Update failed: " + r.second); toast("Update failed: " + r.second); return@runOnUiThread }
                if (g.pin.isEmpty() && r.second.isNotEmpty()) {
                    val gs = Store.groups(this); gs.firstOrNull { it.id == g.id }?.pin = r.second; Store.saveGroups(this, gs)
                    Core.log("Saved the panel certificate of " + g.name)
                }
                info?.let { u ->
                    val gs = Store.groups(this); gs.firstOrNull { it.id == g.id }?.let { x -> x.up = u[0]; x.down = u[1]; x.total = u[2]; x.expire = u[3] }; Store.saveGroups(this, gs)
                }
                val l = Store.profiles(this).filter { it.group != g.id }.toMutableList()
                Store.saveProfiles(this, l)
                Store.add(this, g.id, nodes)
                Core.log(g.name + ": " + nodes.size + " config(s)")
                toast(g.name + ": " + nodes.size + " config(s)")
                reload()
            }
        }
    }

    private fun groupMenu(g: Group) {
        if (g.id == "default") return
        sheet(g.name, listOf(
            Item("refresh", "Update") { update(g) },
            Item("edit", "Rename") {
                val e = input("Name", g.name)
                AlertDialog.Builder(this).setTitle("Rename").setView(e.also { it.setPadding(dp(14), dp(11), dp(14), dp(11)) })
                    .setPositiveButton("Save") { _, _ -> val gs = Store.groups(this); gs.firstOrNull { it.id == g.id }?.name = e.text.toString().trim().ifEmpty { g.name }; Store.saveGroups(this, gs); reload() }
                    .setNegativeButton("Cancel", null).show()
            },
            Item("copy", "Copy link") { copyText(g.url) },
            Item("trash", "Delete", C.red) {
                AlertDialog.Builder(this).setMessage("Delete " + g.name + " and its configs?").setPositiveButton("Delete") { _, _ ->
                    Store.saveGroups(this, Store.groups(this).filter { it.id != g.id })
                    Store.saveProfiles(this, Store.profiles(this).filter { it.group != g.id })
                    Store.tab = "default"; reload()
                }.setNegativeButton("Cancel", null).show()
            },
        ))
    }

    private fun pingAll() {
        val l = list
        if (l.isEmpty()) return
        Core.log("Ping test: " + l.size + " config(s)")
        for (p in l) {
            p.ping = -2
            errs.remove(p.id)
            pool.execute {
                val n = Core.pinned(this, p)
                val busy = Core.state == Core.ON && Store.selected(this)?.id == p.id && n != null && Helper.needs(n)
                val (ms, why) = if (n == null) -1 to "bad link" else if (busy) Core.tunnelPing(this).let { it to (if (it > 0) "" else "timeout") } else Core.pingWhy(this, n)
                runOnUiThread {
                    if (ms <= 0) errs[p.id] = why.ifEmpty { "timeout" } else errs.remove(p.id)
                    val v = if (ms > 0) ms else 0   // 0 = failed (kept), -1 = not tested
                    val all = Store.profiles(this); all.firstOrNull { it.id == p.id }?.ping = v; Store.saveProfiles(this, all)
                    p.ping = v; ad.notifyDataSetChanged()
                }
            }
        }
        ad.notifyDataSetChanged()
    }

    private fun copyText(t: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("ReXTunnel", t))
        if (Build.VERSION.SDK_INT < 33) toast("Copied")
    }

    private fun share(p: Profile) {
        val n = p.node
        if (n?.locked == true) { lockInfo(n); return }   // a locked config is never shareable or copyable
        val link = n?.toLink() ?: p.link
        if (n?.type == "ovpn") {   // OpenVPN: the .ovpn file itself
            sheet(n.name, listOf(
                Item("log", "Save as .ovpn file") { pendingSave = n.extra; saveFile.launch(n.name.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifEmpty { "config" } + ".ovpn") },
                Item("share", "Share link") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), null)) },
            ))
            return
        }
        val items = mutableListOf(
            Item("copy", "Copy link") { copyText(link) },
            Item("qr", "Show QR") { showQr(link) },
            Item("share", "Share") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), null)) },
            Item("log", "Save to file") { saveText(n?.name ?: "config", link) },
        )
        if (n != null) items.add(Item("lock", "Export locked config", C.amber) { exportLocked(n) })
        sheet(n?.name ?: "", items)
    }

    private fun lockInfo(n: Node) {
        val o = n.lock ?: return
        val t = Lock.rules(o).joinToString("\n") { "• $it" } + (if (o.optString("note").isNotEmpty()) "\n\nNote: " + o.optString("note") else "")
        AlertDialog.Builder(this).setTitle("🔒 " + n.name.ifEmpty { "Locked config" }).setMessage(t).setPositiveButton("OK", null).show()
    }

    private fun showDeviceId() {
        val id = Lock.deviceId(this)
        AlertDialog.Builder(this).setTitle("My device ID").setMessage(id + "\n\nSend this to the config owner if your config must be locked to this phone.")
            .setPositiveButton("Copy") { _, _ -> copyText(id) }.setNegativeButton("Close", null).show()
    }

    /** NetMod-style export: the link is sealed (server hidden) with the rules you tick. */
    private fun exportLocked(n0: Node) {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(20), dp(6), dp(20), dp(4))
        fun cap(t: String) = col.addView(label(t, 12f, C.muted, true).also { it.setPadding(dp(2), dp(12), 0, dp(4)) })
        cap("NAME")
        val nm = input("Config name", n0.name); col.addView(nm)
        cap("LOCKS")
        fun cb(t: String, on: Boolean = false): android.widget.CheckBox {
            val b = android.widget.CheckBox(this); b.text = t; b.isChecked = on; b.setTextColor(C.text); b.textSize = 15f
            b.buttonTintList = android.content.res.ColorStateList.valueOf(C.accent)
            col.addView(b); return b
        }
        cb("Hide server details (always on)", true).isEnabled = false
        cb("Original app only: no modded / re-signed APK (always on)", true).isEnabled = false
        val root = cb("Block rooted phones")
        val snf = cb("Block packet sniffers (HttpCanary, PCAPdroid…)")
        val vm = cb("Block virtual apps (VMOS, Parallel Space, emulators)")
        val lg = cb("Hide logs")
        val wf = cb("Mobile data only (block Wi-Fi)")
        val hwB = cb("Lock to device ID")
        val hw = input("Device ID(s), comma separated"); hw.visibility = View.GONE; col.addView(hw)
        hwB.setOnCheckedChangeListener { _, on -> hw.visibility = if (on) View.VISIBLE else View.GONE }
        val exB = cb("Set expiry")
        val days = input("Days from today", "30", InputType.TYPE_CLASS_NUMBER); days.visibility = View.GONE; col.addView(days)
        exB.setOnCheckedChangeListener { _, on -> days.visibility = if (on) View.VISIBLE else View.GONE }
        cap("NOTE (OPTIONAL)")
        val note = input("Shown to the user when connecting"); col.addView(note)
        col.addView(label("Stops normal users from seeing or copying your server. A skilled reverse engineer can still break it.", 11f, C.muted).also { it.setPadding(dp(2), dp(12), 0, 0) })
        val sv = android.widget.ScrollView(this); sv.addView(col)
        AlertDialog.Builder(this).setTitle("Export locked config").setView(sv)
            .setPositiveButton("Create") { _, _ ->
                val n = Node.parse(n0.toLink()) ?: return@setPositiveButton
                n.name = nm.text.toString().trim().ifEmpty { n0.name }
                val o = org.json.JSONObject().put("l", n.toLink()).put("v", 1)
                if (root.isChecked) o.put("root", true)
                if (snf.isChecked) o.put("snf", true)
                if (vm.isChecked) o.put("vm", true)
                if (lg.isChecked) o.put("log", true)
                if (wf.isChecked) o.put("wifi", true)
                if (hwB.isChecked && hw.text.isNotBlank()) o.put("hw", hw.text.toString().uppercase().replace(" ", ""))
                if (exB.isChecked) (days.text.toString().toIntOrNull() ?: 0).takeIf { it > 0 }?.let { o.put("exp", System.currentTimeMillis() + it * 86_400_000L) }
                if (note.text.isNotBlank()) o.put("note", note.text.toString().trim())
                val blob = Lock.seal(o)
                sheet("🔒 " + n.name, listOf(
                    Item("copy", "Copy locked link") { copyText(blob) },
                    Item("qr", "Show QR") { showQr(blob) },
                    Item("share", "Share") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, blob), null)) },
                    Item("log", "Save to file") { saveText(n.name + " locked", blob) },
                ))
            }.setNegativeButton("Cancel", null).show()
    }

    private fun showQr(t: String) {
        val bm = try { com.journeyapps.barcodescanner.BarcodeEncoder().encodeBitmap(t, com.google.zxing.BarcodeFormat.QR_CODE, 700, 700) } catch (e: Exception) { null } ?: return
        val iv = ImageView(this)
        iv.setImageBitmap(bm)
        iv.setBackgroundColor(-0x1)
        iv.setPadding(dp(12), dp(12), dp(12), dp(12))
        AlertDialog.Builder(this).setView(iv).setPositiveButton("OK", null).show()
    }

    private fun myIp() {
        toast("Checking…")
        pool.execute {
            val t = try {
                val c = java.net.URL("https://ipwho.is/").openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                val j = org.json.JSONObject(c.inputStream.use { String(it.readBytes()) })
                j.optString("ip") + "\n" + listOf(j.optString("city"), j.optString("country")).filter { it.isNotEmpty() }.joinToString(", ") +
                    "\n" + (j.optJSONObject("connection")?.optString("isp") ?: "")
            } catch (e: Exception) { "Could not check: " + (e.message ?: "") }
            runOnUiThread { if (!isFinishing) AlertDialog.Builder(this).setTitle("Your IP").setMessage(t).setPositiveButton("OK", null).show() }
        }
    }

    private fun rowIco(kind: String, color: Int, go: () -> Unit): View {
        val v = Ico(this, kind)
        v.color = color
        v.background = press(0x00000000, dp(18).toFloat())
        v.setOnClickListener { go() }
        v.layoutParams = lp(dp(38), dp(40))
        return v
    }

    /** Subscription usage (from the panel's Subscription-Userinfo): used / limit, bar, days left. */
    private fun drawSubCard(g: Group?) {
        subCard.removeAllViews()
        if (g == null || g.id == "default") { subCard.visibility = View.GONE; return }
        val cfgUsed = Store.profiles(this).filter { it.group == g.id }.sumOf { it.used }
        val panelUsed = g.up + g.down
        if (panelUsed == 0L && g.total == 0L && g.expire == 0L && cfgUsed == 0L) { subCard.visibility = View.GONE; return }
        subCard.visibility = View.VISIBLE
        subCard.background = box(C.card, dp(12).toFloat(), C.line, 1)
        subCard.setPadding(dp(14), dp(10), dp(14), dp(10))
        val top = LinearLayout(this)
        top.gravity = Gravity.CENTER_VERTICAL
        val used = if (panelUsed > 0 || g.total > 0) panelUsed else cfgUsed
        top.addView(label(Store.size(used) + (if (g.total > 0) "  /  " + Store.size(g.total) else "  used"), 14f, C.text, true), lp(0, WRAP, 1f))
        if (g.expire > 0) {
            val days = (g.expire * 1000 - System.currentTimeMillis()) / 86_400_000L
            top.addView(pill(if (days < 0) "expired" else if (days == 0L) "ends today" else "$days days left", if (days < 3) C.red else if (days < 7) C.amber else C.green))
        } else if (g.total == 0L && panelUsed > 0) top.addView(pill("unlimited", C.green))
        subCard.addView(top)
        if (g.total > 0) {
            val f = (used.toDouble() / g.total).coerceIn(0.0, 1.0)
            val track = FrameLayout(this)
            track.background = box(C.line, dp(3).toFloat())
            val fill = View(this)
            fill.background = box(if (f > 0.9) C.red else if (f > 0.7) C.amber else C.accent, dp(3).toFloat())
            track.addView(fill, FrameLayout.LayoutParams(0, MATCH))
            track.post { fill.layoutParams = FrameLayout.LayoutParams((track.width * f).toInt().coerceAtLeast(dp(4)), MATCH) }
            subCard.addView(track, lp(MATCH, dp(6)).also { it.topMargin = dp(8) })
        }
        val det = mutableListOf<String>()
        if (panelUsed > 0) det.add("↓ " + Store.size(g.down) + "  ↑ " + Store.size(g.up))
        if (g.total > 0) det.add(Store.size((g.total - used).coerceAtLeast(0)) + " left")
        if (cfgUsed > 0) det.add("this phone " + Store.size(cfgUsed))
        if (det.isNotEmpty()) subCard.addView(label(det.joinToString("   ·   "), 11f, C.muted).also { it.setPadding(0, dp(6), 0, 0) })
    }

    // ---- rows ----
    inner class CfgAd : BaseAdapter() {
        override fun getCount() = list.size
        override fun getItem(position: Int): Any = list[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val c = this@MainActivity
            val p = list[position]
            val n = p.node
            val sel = Store.selected(c)?.id == p.id
            val card = LinearLayout(c)
            card.gravity = Gravity.CENTER_VERTICAL
            val bar = View(c)
            bar.background = box(if (sel) (if (Core.state == Core.ON) C.green else C.accent) else C.deep, dp(2).toFloat())
            card.addView(bar, lp(dp(4), dp(52)))
            val col = LinearLayout(c)
            col.orientation = LinearLayout.VERTICAL
            col.setPadding(dp(12), dp(10), dp(6), dp(10))
            val nm = label(n?.name?.ifEmpty { "No name" } ?: "Unknown link", 15f, C.gold)
            nm.maxLines = 1; nm.ellipsize = TextUtils.TruncateAt.END
            col.addView(nm)
            val h = label(if (n == null) "" else if (n.locked) "🔒 Locked config" else n.addr + ":" + n.port, 14f, C.text)
            h.maxLines = 1; h.ellipsize = TextUtils.TruncateAt.END
            col.addView(h)
            val r3 = LinearLayout(c)
            r3.gravity = Gravity.CENTER_VERTICAL
            r3.addView(label(n?.label ?: "", 11f, C.gold))
            val why = errs[p.id]
            if (p.ping == -2) r3.addView(pill("…", C.muted), lp(WRAP, WRAP).also { it.marginStart = dp(8) })
            else if (p.ping > 0) r3.addView(pill("${p.ping} ms", C.green), lp(WRAP, WRAP).also { it.marginStart = dp(8) })
            else if (why != null) r3.addView(pill(why, C.red), lp(WRAP, WRAP).also { it.marginStart = dp(8) })
            else if (p.ping == 0) r3.addView(pill("timeout", C.amber), lp(WRAP, WRAP).also { it.marginStart = dp(8) })
            val used = p.used + (if (sel && Core.state == Core.ON) Core.sessRx + Core.sessTx else 0)
            if (used > 0) r3.addView(pill("⇅ " + Store.size(used), C.muted), lp(WRAP, WRAP).also { it.marginStart = dp(6) })
            col.addView(r3)
            card.addView(col, lp(0, WRAP, 1f))
            if (n?.locked == true) {
                card.addView(rowIco("lock", C.amber) { lockInfo(n) })   // locked configs can't be shared, only viewed and deleted
            } else {
                card.addView(rowIco("share", C.accent) { share(p) })
                if (n?.type != "ovpn") card.addView(rowIco("edit", C.accent) { startActivity(Intent(c, EditActivity::class.java).putExtra("id", p.id)) })
            }
            card.addView(rowIco("trash", C.red) {
                AlertDialog.Builder(c).setMessage("Delete " + (n?.name ?: "this config") + "?").setPositiveButton("Delete") { _, _ ->
                    Store.saveProfiles(c, Store.profiles(c).filter { it.id != p.id }); reload()
                }.setNegativeButton("Cancel", null).show()
            })
            card.background = press(if (sel) C.sel else C.card, dp(12).toFloat(), if (sel) C.deep else C.card, 1)
            card.setOnClickListener {
                Store.select(c, p.id)
                if (Core.state != Core.OFF) { toast("Switching to " + (n?.name ?: "")); TunService.stop(c); ui.postDelayed({ TunService.start(c) }, 700) }
                drawState()
            }
            val wrap = FrameLayout(c)
            wrap.setPadding(0, dp(5), 0, dp(5))
            wrap.addView(card)
            return wrap
        }
    }

    inner class LogAd : BaseAdapter() {
        private fun snap() = synchronized(Core.logs) { Core.logs.toList() }
        override fun getCount() = snap().size
        override fun getItem(position: Int): Any = snap()[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val s = snap().getOrNull(position) ?: ""
            val col = when { s.contains("Error") || s.contains("failed") -> C.red; s.contains("Connected") -> C.green; s.contains("Disconnected") -> C.coral; else -> C.logc }
            val t = label(s, 12f, col)
            t.typeface = android.graphics.Typeface.MONOSPACE
            t.setPadding(0, dp(5), 0, dp(5))
            if (s.contains("Proxy tethering ·")) {
                t.setTextColor(C.accent)
                t.setOnClickListener { copyText(s.substringAfter("Proxy tethering · ").replace(" · ", "\n")); toast("Proxy copied") }
            } else t.setTextIsSelectable(true)
            return t
        }
    }
}
