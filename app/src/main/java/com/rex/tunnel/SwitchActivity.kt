package com.rex.tunnel

import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * "Switch" from the notification (or the quick tile long press): a sheet over whatever is on screen with the
 * configs of each group. Tap one: it is selected and connected (a running VPN moves to it in a second).
 */
class SwitchActivity : Base() {
    private lateinit var list: LinearLayout
    private lateinit var tabs: LinearLayout
    private var tab = ""
    override val sheet = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sel = Store.selected(this)
        tab = sel?.group ?: Store.tab
        val dim = FrameLayout(this)
        dim.setBackgroundColor(0x99000000.toInt())
        dim.setOnClickListener { finish() }
        val sheet = LinearLayout(this)
        sheet.orientation = LinearLayout.VERTICAL
        sheet.background = box(C.bg, dp(24).toFloat())
        sheet.isClickable = true
        sheet.setPadding(0, dp(6), 0, dp(14))
        val bar = LinearLayout(this)
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(8), dp(6), dp(16), dp(2))
        val x = label("✕", 20f, C.muted, true)
        x.gravity = Gravity.CENTER
        x.setOnClickListener { finish() }
        bar.addView(x, lp(dp(44), dp(44)))
        bar.addView(label("Switch", 19f, C.text, true), lp(0, WRAP, 1f))
        sheet.addView(bar)
        tabs = LinearLayout(this)
        tabs.setPadding(dp(14), dp(4), dp(14), dp(8))
        val hs = HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        hs.addView(tabs)
        sheet.addView(hs)
        list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        list.setPadding(dp(12), 0, dp(12), 0)
        val sv = ScrollView(this)
        sv.addView(list)
        sheet.addView(sv, lp(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val h = (resources.displayMetrics.heightPixels * 0.72).toInt()
        dim.addView(sheet, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, h, Gravity.BOTTOM).also { it.setMargins(dp(6), 0, dp(6), dp(6)) })
        setContentView(dim)
        draw()
    }

    private fun draw() {
        val groups = Store.groups(this)
        val all = Store.profiles(this)
        if (groups.none { it.id == tab }) tab = groups.firstOrNull()?.id ?: ""
        tabs.removeAllViews()
        for (g in groups) {
            if (all.none { it.group == g.id }) continue
            val t = chip(g.name, g.id == tab)
            t.setOnClickListener { tab = g.id; draw() }
            tabs.addView(t, lp(WRAP, WRAP).also { it.marginEnd = dp(8) })
        }
        list.removeAllViews()
        val sel = Store.selected(this)?.id
        val on = Core.state != Core.OFF
        val mine = all.filter { it.group == tab }
        if (mine.isEmpty()) list.addView(label("No configs here", 14f, C.muted).also { it.setPadding(dp(8), dp(20), 0, 0) })
        for (p in mine) {
            val n = p.node
            val cur = p.id == sel
            val card = LinearLayout(this)
            card.orientation = LinearLayout.VERTICAL
            card.background = press(if (cur) C.sel else C.card, dp(16).toFloat(), if (cur) (if (on) C.green else C.accent) else C.line, if (cur) dp(2) else 1)
            card.setPadding(dp(16), dp(12), dp(16), dp(12))
            val r1 = LinearLayout(this)
            r1.gravity = Gravity.CENTER_VERTICAL
            r1.addView(label(n?.name ?: "Config", 15.5f, C.text, true).also { it.maxLines = 1; it.ellipsize = android.text.TextUtils.TruncateAt.END }, lp(0, WRAP, 1f))
            if (cur && on) r1.addView(pill(if (Core.state == Core.ON) "Connected" else "Connecting…", if (Core.state == Core.ON) C.green else C.amber), lp(WRAP, WRAP))
            card.addView(r1)
            val r2 = LinearLayout(this)
            r2.gravity = Gravity.CENTER_VERTICAL
            r2.setPadding(0, dp(4), 0, 0)
            val addr = if (n == null) "" else if (n.locked) "locked config" else n.addr + ":" + n.port
            val c2 = LinearLayout(this)
            c2.orientation = LinearLayout.VERTICAL
            c2.addView(label(addr, 12.5f, C.muted).also { it.maxLines = 1 })
            c2.addView(label(n?.label?.trim('(', ')') ?: "", 12.5f, C.accent))
            r2.addView(c2, lp(0, WRAP, 1f))
            if (p.ping > 0) r2.addView(label("${p.ping} ms", 13.5f, if (p.ping < 300) C.green else if (p.ping < 800) C.amber else C.red, true))
            card.addView(r2)
            card.setOnClickListener { pick(p) }
            list.addView(card, lp(LinearLayout.LayoutParams.MATCH_PARENT, WRAP).also { it.bottomMargin = dp(10) })
        }
    }

    private fun pick(p: Profile) {
        Store.select(this, p.id)
        Store.tab = p.group
        val name = p.node?.name ?: ""
        if (Core.state != Core.OFF) { toast("Switching to $name"); TunService.switchTo(this) }
        else { toast("Connecting $name"); TunService.start(this) }
        RexWidget.refresh(this)
        finish()
    }
}
