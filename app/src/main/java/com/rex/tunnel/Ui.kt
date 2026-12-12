package com.rex.tunnel

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/** ReX colours: dark (neutral grey) or light (white), violet accent. onAccent = text on the accent colour. */
object C {
    var bg = 0; var card = 0; var card2 = 0; var sel = 0; var line = 0; var text = 0; var muted = 0; var logc = 0
    var accent = 0; var deep = 0; var gold = 0; var green = 0; var red = 0; var amber = 0; var coral = 0; var ripple = 0
    var light = false
    const val onAccent = -0x1
    init { set(false) }
    fun set(l: Boolean) {
        light = l
        deep = 0xFF6D5DF6.toInt()
        if (l) {
            bg = 0xFFF6F4FC.toInt(); card = 0xFFFFFFFF.toInt(); card2 = 0xFFEFEAFD.toInt(); sel = 0xFFEDE7FF.toInt(); line = 0xFFE2DCF5.toInt()
            text = 0xFF1E1537.toInt(); muted = 0xFF6B6385.toInt(); logc = 0xFF4B3F72.toInt(); accent = 0xFF7C3AED.toInt()
            gold = 0xFFB45309.toInt(); green = 0xFF0F9F5F.toInt(); red = 0xFFDC2626.toInt(); amber = 0xFFC27803.toInt(); coral = 0xFFC2410C.toInt(); ripple = 0x1F000000
        } else {
            // neutral dark (grey, not purple); the accent stays violet
            bg = 0xFF101216.toInt(); card = 0xFF1B1E24.toInt(); card2 = 0xFF252931.toInt(); sel = 0xFF23263A.toInt(); line = 0xFF2E333C.toInt()
            text = 0xFFECEEF2.toInt(); muted = 0xFF9AA1AC.toInt(); logc = 0xFFC3C9D3.toInt(); accent = 0xFF8B7CF8.toInt()
            gold = 0xFFFAC775.toInt(); green = 0xFF3FD18B.toInt(); red = 0xFFF26B6B.toInt(); amber = 0xFFF0B44C.toInt(); coral = 0xFFF0997B.toInt(); ripple = 0x22FFFFFF
        }
    }
}

/** Every screen: the chosen theme. A screen opened before a theme change redraws itself when it comes back. */
open class Base : androidx.appcompat.app.AppCompatActivity() {
    private var shown = false
    /** A see-through screen over other apps (the Switch sheet). */
    open val sheet = false
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        shown = Store.flag(this, "light", false)
        C.set(shown)
        setTheme(if (sheet) (if (shown) R.style.Theme_RT_Sheet_Light else R.style.Theme_RT_Sheet) else if (shown) R.style.Theme_RT_Light else R.style.Theme_RT)
        super.onCreate(savedInstanceState)
    }
    override fun onResume() {
        super.onResume()
        if (Store.flag(this, "light", false) != shown) recreate()
    }
}

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

fun box(color: Int, radius: Float, stroke: Int = 0, strokeW: Int = 0): GradientDrawable {
    val g = GradientDrawable()
    g.setColor(color)
    g.cornerRadius = radius
    if (strokeW > 0) g.setStroke(strokeW, stroke)
    return g
}

fun Context.press(color: Int, radius: Float, stroke: Int = 0, strokeW: Int = 0): Drawable =
    android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(C.ripple), box(color, radius, stroke, strokeW), box(-0x1, radius))

fun Context.label(text: CharSequence, size: Float, color: Int, bold: Boolean = false): TextView {
    val t = TextView(this)
    t.text = text
    t.textSize = size
    t.setTextColor(color)
    if (bold) t.setTypeface(t.typeface, android.graphics.Typeface.BOLD)
    return t
}

fun Context.chip(text: String, on: Boolean): TextView {
    val t = label(text, 13f, if (on) C.onAccent else C.text, on)
    t.background = press(if (on) C.accent else C.card, dp(16).toFloat(), if (on) C.accent else C.line, 1)
    t.setPadding(dp(13), dp(7), dp(13), dp(7))
    return t
}

fun Context.input(hint: String, value: String = "", type: Int = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS): android.widget.EditText {
    val e = android.widget.EditText(this)
    e.hint = hint
    e.inputType = type
    e.setText(value)
    e.setTextColor(C.text)
    e.setHintTextColor(C.muted)
    e.textSize = 15f
    e.background = box(C.card, dp(12).toFloat(), C.line, 1)
    e.setPadding(dp(14), dp(11), dp(14), dp(11))
    return e
}

fun Context.button(text: String, primary: Boolean): TextView {
    val b = label(text, 15f, if (primary) C.onAccent else C.text, true)
    b.gravity = Gravity.CENTER
    b.background = press(if (primary) C.accent else C.card2, dp(14).toFloat())
    b.setPadding(dp(14), dp(13), dp(14), dp(13))
    return b
}

fun Context.pill(text: String, color: Int): TextView {
    val t = label(text, 10f, color, true)
    t.background = box((color and 0x00FFFFFF) or 0x2A000000, dp(8).toFloat())
    t.setPadding(dp(7), dp(2), dp(7), dp(2))
    return t
}

fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** Speed like 1.2 MB/s. */
fun speed(bps: Double): String {
    val u = arrayOf("B", "KB", "MB", "GB")
    var v = maxOf(0.0, bps)
    var i = 0
    while (v >= 1024 && i < 3) { v /= 1024; i++ }
    return String.format(Locale.US, if (i > 0 && v < 10) "%.1f %s/s" else "%.0f %s/s", v, u[i])
}

fun size(b: Double): String {
    val u = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = maxOf(0.0, b)
    var i = 0
    while (v >= 1024 && i < 4) { v /= 1024; i++ }
    return String.format(Locale.US, if (i > 0 && v < 10) "%.2f %s" else "%.1f %s", v, u[i])
}

/** A bottom sheet with big rows. */
class Item(val icon: String, val text: String, val color: Int = C.text, val go: () -> Unit)

fun android.app.Activity.sheet(title: String, items: List<Item>) {
    val d = android.app.Dialog(this)
    d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
    val root = LinearLayout(this)
    root.orientation = LinearLayout.VERTICAL
    val bg = GradientDrawable()
    bg.setColor(C.card)
    val r = dp(22).toFloat()
    bg.cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    root.background = bg
    root.setPadding(dp(16), dp(12), dp(16), dp(18))
    val h = View(this)
    h.background = box(C.line, dp(3).toFloat())
    root.addView(h, lp(dp(40), dp(5)).also { it.gravity = Gravity.CENTER_HORIZONTAL; it.bottomMargin = dp(12) })
    if (title.isNotEmpty()) root.addView(label(title, 17f, C.text, true).also { it.setPadding(dp(4), 0, 0, dp(6)) })
    for (it in items) {
        val row = LinearLayout(this)
        row.gravity = Gravity.CENTER_VERTICAL
        row.background = press(C.card2, dp(12).toFloat())
        row.setPadding(dp(12), dp(10), dp(14), dp(10))
        if (it.icon.matches(Regex("[a-z]+"))) {
            val tint = if (it.color == C.text) C.accent else it.color
            val ib = android.widget.FrameLayout(this)
            ib.background = box((tint and 0x00FFFFFF) or 0x22000000, dp(10).toFloat())
            ib.addView(Ico(this, it.icon).also { v -> v.color = tint }, android.widget.FrameLayout.LayoutParams(dp(32), dp(32)))
            row.addView(ib, lp(dp(32), dp(32)))
        } else {
            val ic = label(it.icon, 16f, it.color)
            ic.gravity = Gravity.CENTER
            row.addView(ic, lp(dp(30), WRAP))
        }
        row.addView(label(it.text, 15f, it.color), lp(0, WRAP, 1f).also { l -> l.marginStart = dp(8) })
        row.setOnClickListener { _ -> d.dismiss(); it.go() }
        root.addView(row, lp(MATCH, WRAP).also { l -> l.topMargin = dp(8) })
    }
    val sv = android.widget.ScrollView(this)
    sv.addView(root)
    d.setContentView(sv)
    d.window?.let { w ->
        w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        w.setGravity(Gravity.BOTTOM)
        w.setLayout(MATCH, WRAP)
    }
    d.show()
}

fun Context.toast(t: String) = android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_SHORT).show()

/** Keep the screen clear of the status and navigation bars (Android 15+ draws apps edge to edge). */
fun View.safeArea() {
    if (android.os.Build.VERSION.SDK_INT >= 30) {
        setOnApplyWindowInsetsListener { v, i ->
            val b = i.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            i
        }
    } else fitsSystemWindows = true
}
