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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        bar.addView(ico(if (C.light) "moon" else "sun") { Store.setFlag(this, "light", !C.light); recreate() })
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
        lb.addView(icon("⧉") { copyText(synchronized(Core.logs) { Core.logs.joinToString("\n") }) })
        lb.addView(icon("🗑") { synchronized(Core.logs) { Core.logs.clear() }; Core.changed() })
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
        fab = label("▶", 24f, C.onAccent, true)
        fab.gravity = Gravity.CENTER
        fab.background = box(C.accent, dp(30).toFloat())
        fab.elevation = dp(6).toFloat()
        fab.setOnClickListener { toggle() }
        frame.addView(fab, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.BOTTOM or Gravity.END).also { it.setMargins(0, 0, dp(18), dp(22)) })

        drawerView = buildDrawer(frame)
        frame.safeArea()
        setContentView(frame)
        drawDots(0)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
        handleIntent(intent)
    }

    private var pager: ViewPager2? = null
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

    /** NetMod-style menu from the top right: plain rows, no boxes. */
    private fun moreMenu(anchor: View) {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.background = box(C.card, dp(10).toFloat(), C.line, 1)
        col.elevation = dp(10).toFloat()
        col.setPadding(0, dp(6), 0, dp(6))
        val pw = android.widget.PopupWindow(col, dp(230), WRAP, true)
        fun add(t: String, go: () -> Unit) {
            val r = label(t, 15f, C.text)
            r.setPadding(dp(18), dp(12), dp(18), dp(12))
            r.background = press(C.card, 0f)
            r.setOnClickListener { pw.dismiss(); go() }
            col.addView(r, lp(MATCH, WRAP))
        }
        val g = Store.groups(this).firstOrNull { it.id == Store.tab && it.id != "default" }
        add("Ping all") { pingAll() }
        add("Sort by ping") { sortByPing() }
        if (g != null) add("Update subscription") { update(g) }
        add("Add subscription") { addSub() }
        add("Delete configs that failed") { deleteFailed() }
        pw.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        pw.showAsDropDown(anchor, -dp(190), 0)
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

    /** NetMod-style side menu from the left. */
    private fun buildDrawer(frame: FrameLayout): FrameLayout {
        val over = FrameLayout(this)
        over.setBackgroundColor(0x88000000.toInt())
        over.visibility = View.GONE
        over.setOnClickListener { drawer(false) }
        val panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        panel.setBackgroundColor(C.card)
        panel.isClickable = true
        panel.setPadding(0, dp(36), 0, dp(20))
        val v = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }
        panel.addView(label("ReX Tunnel", 22f, C.text, true).also { it.setPadding(dp(22), 0, 0, 0) })
        panel.addView(label("v$v · for your own servers", 12f, C.muted).also { it.setPadding(dp(22), dp(2), 0, dp(16)) })
        panel.addView(View(this).also { it.setBackgroundColor(C.line) }, lp(MATCH, 1))
        fun item(t: String, go: () -> Unit) {
            val r = label(t, 15f, C.text)
            r.setPadding(dp(22), dp(15), dp(22), dp(15))
            r.background = press(C.card, 0f)
            r.setOnClickListener { drawer(false); go() }
            panel.addView(r, lp(MATCH, WRAP))
        }
        item("Settings") { startActivity(Intent(this, SettingsActivity::class.java)) }
        item("Add subscription") { addSub() }
        item("What's my IP?") { myIp() }
        item("Logs") { pager?.setCurrentItem(1, true) }
        item("About") {
            AlertDialog.Builder(this).setTitle("ReX Tunnel $v")
                .setMessage("A simple VPN client for your own servers (ReXUI and any V2Ray panel).\nOpen source: github.com/chaliraza777/ReXTunnel")
                .setPositiveButton("OK", null).show()
        }
        over.addView(panel, FrameLayout.LayoutParams(dp(280), MATCH, Gravity.START))
        frame.addView(over, FrameLayout.LayoutParams(MATCH, MATCH))
        return over
    }

    private fun drawer(open: Boolean) {
        val o = drawerView ?: return
        val panel = o.getChildAt(0)
        if (open) {
            o.visibility = View.VISIBLE
            panel.translationX = -dp(280).toFloat()
            panel.animate().translationX(0f).setDuration(180).start()
            o.alpha = 0f; o.animate().alpha(1f).setDuration(180).start()
        } else {
            panel.animate().translationX(-dp(280).toFloat()).setDuration(160).start()
            o.animate().alpha(0f).setDuration(160).withEndAction { o.visibility = View.GONE }.start()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawerView?.visibility == View.VISIBLE) { drawer(false); return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }
    private val onCore: () -> Unit = { drawState(); logAd.notifyDataSetChanged() }

    override fun onResume() { super.onResume(); Core.listen(onCore); reload(); drawState(); ui.post(tick) }
    override fun onPause() { super.onPause(); Core.unlisten(onCore); ui.removeCallbacks(tick) }
    override fun onDestroy() { super.onDestroy(); pool.shutdownNow() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }

    /** Links shared to the app (or opened from a browser). */
    private fun handleIntent(i: Intent?) {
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

    // ---- list ----
    private fun reload() {
        val groups = Store.groups(this)
        if (groups.none { it.id == Store.tab }) Store.tab = "default"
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
        list = Store.profiles(this).filter { it.group == Store.tab }
        empty.text = if (list.isEmpty()) (if (Store.tab == "default") "No configs yet.\n\nCopy a link (vless, vmess, trojan, ss, hysteria2, wireguard, UDP Custom) or a WireGuard file and tap 📋,\nscan a QR (▦), or add a subscription with ＋." else "This subscription is empty. Long press its tab to update it.") else ""
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        ad.notifyDataSetChanged()
    }

    private fun drawState() {
        val on = Core.state == Core.ON
        fab.text = if (Core.state == Core.OFF) "▶" else "■"
        fab.background = box(if (on) C.green else if (Core.state == Core.CONNECTING) C.amber else C.accent, dp(30).toFloat())
        if (Core.state == Core.OFF) status.text = "Not connected" + (Store.selected(this)?.node?.let { " · " + it.name } ?: "")
        else if (Core.state == Core.CONNECTING) status.text = "Connecting · " + Core.name
        ad.notifyDataSetChanged()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (Core.state == Core.ON) {
                val rx = TrafficStats.getUidRxBytes(Process.myUid()); val tx = TrafficStats.getUidTxBytes(Process.myUid())
                val s = (System.currentTimeMillis() - Core.since) / 1000
                val t = String.format("%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
                val sp = if (lastRx >= 0) "   ↓ " + speed((rx - lastRx).toDouble()) + "   ↑ " + speed((tx - lastTx).toDouble()) else ""
                status.text = "● Connected · $t$sp"
                status.setTextColor(C.green)
                lastRx = rx; lastTx = tx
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
        if (s.startsWith("http://") || s.startsWith("https://")) { addSub(s); return }
        val nodes = Node.parseMany(s)
        if (nodes.isEmpty()) { toast("No config found (vless, vmess, trojan, ss, hysteria2, wireguard)"); return }
        val g = "default"
        Store.add(this, g, nodes)
        Store.tab = g
        Core.log("Imported " + nodes.size + " config(s)")
        toast("Added " + nodes.size)
        reload()
        if (nodes.size == 1) Store.profiles(this).lastOrNull()?.let { startActivity(Intent(this, EditActivity::class.java).putExtra("id", it.id)) }
    }

    private fun scanQr() {
        scan.launch(ScanOptions().setPrompt("Scan a config or subscription QR").setBeepEnabled(false).setOrientationLocked(true).setCaptureActivity(Scan::class.java))
    }

    private fun addMenu() {
        sheet("Add config", listOf(
            Item("🔗", "Add subscription") { addSub() },
            Item("📋", "Import from clipboard") { importClipboard() },
            Item("▦", "Scan QR code") { scanQr() },
            Item("＋", "VLESS (manual)", C.accent) { manual("vless") },
            Item("＋", "VMess (manual)", C.accent) { manual("vmess") },
            Item("＋", "Trojan (manual)", C.accent) { manual("trojan") },
            Item("＋", "Shadowsocks (manual)", C.accent) { manual("ss") },
            Item("＋", "Hysteria2 (manual)", C.accent) { manual("hy2") },
            Item("＋", "WireGuard (manual)", C.accent) { manual("wg") },
            Item("＋", "UDP Custom (manual)", C.accent) { manual("udp") },
            Item("＋", "SSH · SlowDNS (manual)", C.accent) { manual("dnstt") },
            Item("＋", "SSH · VayDNS (manual)", C.accent) { manual("vay") },
            Item("＋", "SSH · Slipstream (manual)", C.accent) { manual("slip") },
            Item("＋", "V2Ray + DNS (manual)", C.accent) { manual("v2dns") },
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
            val r = try { Core.fetchSub(g.url, g.pin) } catch (e: Throwable) { null to (e.message ?: "error") }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                swipe.isRefreshing = false
                val nodes = r.first
                if (nodes == null) { Core.log("Update failed: " + r.second); toast("Update failed: " + r.second); return@runOnUiThread }
                if (g.pin.isEmpty() && r.second.isNotEmpty()) {
                    val gs = Store.groups(this); gs.firstOrNull { it.id == g.id }?.pin = r.second; Store.saveGroups(this, gs)
                    Core.log("Saved the panel certificate of " + g.name)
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
            Item("↻", "Update") { update(g) },
            Item("✎", "Rename") {
                val e = input("Name", g.name)
                AlertDialog.Builder(this).setTitle("Rename").setView(e.also { it.setPadding(dp(14), dp(11), dp(14), dp(11)) })
                    .setPositiveButton("Save") { _, _ -> val gs = Store.groups(this); gs.firstOrNull { it.id == g.id }?.name = e.text.toString().trim().ifEmpty { g.name }; Store.saveGroups(this, gs); reload() }
                    .setNegativeButton("Cancel", null).show()
            },
            Item("⧉", "Copy link") { copyText(g.url) },
            Item("🗑", "Delete", C.red) {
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
                val (ms, why) = if (n == null) -1 to "bad link" else Core.pingWhy(this, n)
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
        val link = p.node?.toLink() ?: p.link
        sheet(p.node?.name ?: "", listOf(
            Item("⧉", "Copy link") { copyText(link) },
            Item("▦", "Show QR") { showQr(link) },
            Item("↗", "Share") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link), null)) },
        ))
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
            val h = label(if (n == null) "" else n.addr + ":" + n.port, 14f, C.text)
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
            col.addView(r3)
            card.addView(col, lp(0, WRAP, 1f))
            card.addView(icon("↗") { share(p) })
            card.addView(icon("✎") { startActivity(Intent(c, EditActivity::class.java).putExtra("id", p.id)) })
            card.addView(icon("🗑") {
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
            t.setTextIsSelectable(true)
            return t
        }
    }
}
