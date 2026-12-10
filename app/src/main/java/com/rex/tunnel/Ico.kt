package com.rex.tunnel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/** Simple line icons drawn in code (clear on every screen, same weight everywhere). */
class Ico(ctx: Context, private val kind: String) : View(ctx) {
    var color = C.accent
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val s = minOf(width, height) * 0.5f
        val ox = (width - s) / 2f; val oy = (height - s) / 2f
        fun x(v: Float) = ox + v * s / 24f
        fun y(v: Float) = oy + v * s / 24f
        p.color = color
        p.style = Paint.Style.STROKE
        p.strokeWidth = s / 12f
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        when (kind) {
            "menu" -> for (yy in listOf(6f, 12f, 18f)) c.drawLine(x(3f), y(yy), x(21f), y(yy), p)
            "more" -> { p.style = Paint.Style.FILL; for (yy in listOf(5f, 12f, 19f)) c.drawCircle(x(12f), y(yy), s / 11f, p) }
            "paste" -> {
                c.drawRoundRect(RectF(x(5f), y(4f), x(19f), y(22f)), s / 10f, s / 10f, p)
                c.drawRoundRect(RectF(x(9f), y(2f), x(15f), y(6f)), s / 20f, s / 20f, p)
                c.drawLine(x(9f), y(12f), x(15f), y(12f), p); c.drawLine(x(9f), y(16f), x(13f), y(16f), p)
            }
            "qr" -> {
                for ((a, b) in listOf(3f to 3f, 14f to 3f, 3f to 14f)) {
                    c.drawRoundRect(RectF(x(a), y(b), x(a + 7f), y(b + 7f)), s / 24f, s / 24f, p)
                }
                p.style = Paint.Style.FILL
                for ((a, b) in listOf(14f to 14f, 18f to 18f, 14f to 19f, 19f to 14f)) c.drawRect(x(a), y(b), x(a + 2.6f), y(b + 2.6f), p)
            }
            "sun" -> {
                c.drawCircle(x(12f), y(12f), s * 0.18f, p)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val cx = Math.cos(a).toFloat(); val sy = Math.sin(a).toFloat()
                    c.drawLine(x(12f + cx * 7.5f), y(12f + sy * 7.5f), x(12f + cx * 10f), y(12f + sy * 10f), p)
                }
            }
            "moon" -> {
                val path = Path()
                path.moveTo(x(20f), y(14.5f))
                path.cubicTo(x(15f), y(16f), x(9f), y(11f), x(11f), y(4f))
                path.cubicTo(x(6f), y(5f), x(3f), y(9.5f), x(4f), y(14f))
                path.cubicTo(x(5.5f), y(20f), x(15f), y(22f), x(20f), y(14.5f))
                c.drawPath(path, p)
            }
            "plus" -> { c.drawLine(x(12f), y(4f), x(12f), y(20f), p); c.drawLine(x(4f), y(12f), x(20f), y(12f), p) }
        }
    }
}
