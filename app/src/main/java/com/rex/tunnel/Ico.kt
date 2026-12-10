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
            "copy" -> {
                c.drawRoundRect(RectF(x(8f), y(8f), x(20f), y(20f)), s / 10f, s / 10f, p)
                val r = Path(); r.moveTo(x(16f), y(5f)); r.lineTo(x(16f), y(4.5f)); r.quadTo(x(16f), y(4f), x(15f), y(4f)); r.lineTo(x(5f), y(4f)); r.quadTo(x(4f), y(4f), x(4f), y(5f)); r.lineTo(x(4f), y(15f)); r.quadTo(x(4f), y(16f), x(5f), y(16f)); r.lineTo(x(5.5f), y(16f)); c.drawPath(r, p)
            }
            "lock" -> {
                c.drawRoundRect(RectF(x(5f), y(10.5f), x(19f), y(21f)), s / 10f, s / 10f, p)
                c.drawArc(RectF(x(8f), y(3f), x(16f), y(13f)), 180f, 180f, false, p)
                c.drawLine(x(8f), y(8f), x(8f), y(10.5f), p); c.drawLine(x(16f), y(8f), x(16f), y(10.5f), p)
                c.drawLine(x(12f), y(14.5f), x(12f), y(17f), p)
            }
            "pulse" -> {
                val r = Path(); r.moveTo(x(2.5f), y(12f)); r.lineTo(x(7f), y(12f)); r.lineTo(x(9.5f), y(5f)); r.lineTo(x(14f), y(19f)); r.lineTo(x(16.5f), y(12f)); r.lineTo(x(21.5f), y(12f)); c.drawPath(r, p)
            }
            "id" -> {
                c.drawRoundRect(RectF(x(2.5f), y(5f), x(21.5f), y(19f)), s / 10f, s / 10f, p)
                c.drawCircle(x(8.5f), y(11f), s * 0.09f, p)
                c.drawLine(x(5.5f), y(16f), x(11.5f), y(16f), p)
                c.drawLine(x(14f), y(10f), x(19f), y(10f), p); c.drawLine(x(14f), y(14f), x(18f), y(14f), p)
            }
            "share" -> {
                c.drawLine(x(12f), y(3f), x(12f), y(15f), p)
                c.drawLine(x(7.5f), y(7.5f), x(12f), y(3f), p); c.drawLine(x(16.5f), y(7.5f), x(12f), y(3f), p)
                val r = Path(); r.moveTo(x(7f), y(11f)); r.lineTo(x(5f), y(11f)); r.lineTo(x(5f), y(21f)); r.lineTo(x(19f), y(21f)); r.lineTo(x(19f), y(11f)); r.lineTo(x(17f), y(11f)); c.drawPath(r, p)
            }
            "edit" -> {
                val r = Path(); r.moveTo(x(4f), y(20f)); r.lineTo(x(4.5f), y(16f)); r.lineTo(x(15.5f), y(5f)); r.lineTo(x(19f), y(8.5f)); r.lineTo(x(8f), y(19.5f)); r.close(); c.drawPath(r, p)
                c.drawLine(x(13f), y(7.5f), x(16.5f), y(11f), p)
            }
            "trash" -> {
                c.drawLine(x(4f), y(6.5f), x(20f), y(6.5f), p)
                c.drawLine(x(9.5f), y(6.5f), x(10f), y(3.5f), p); c.drawLine(x(10f), y(3.5f), x(14f), y(3.5f), p); c.drawLine(x(14f), y(3.5f), x(14.5f), y(6.5f), p)
                val r = Path(); r.moveTo(x(6f), y(6.5f)); r.lineTo(x(7f), y(21f)); r.lineTo(x(17f), y(21f)); r.lineTo(x(18f), y(6.5f)); c.drawPath(r, p)
                c.drawLine(x(10f), y(10.5f), x(10f), y(17f), p); c.drawLine(x(14f), y(10.5f), x(14f), y(17f), p)
            }
            "gear" -> {
                c.drawCircle(x(12f), y(12f), s * 0.13f, p)
                c.drawCircle(x(12f), y(12f), s * 0.29f, p)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0); val cx = Math.cos(a).toFloat(); val sy = Math.sin(a).toFloat()
                    c.drawLine(x(12f + cx * 7f), y(12f + sy * 7f), x(12f + cx * 10f), y(12f + sy * 10f), p)
                }
            }
            "globe" -> {
                c.drawCircle(x(12f), y(12f), s * 0.38f, p)
                c.drawOval(RectF(x(8f), y(3f), x(16f), y(21f)), p)
                c.drawLine(x(3f), y(12f), x(21f), y(12f), p)
            }
            "log" -> {
                c.drawRoundRect(RectF(x(4f), y(3f), x(20f), y(21f)), s / 10f, s / 10f, p)
                for (yy in listOf(8f, 12f, 16f)) c.drawLine(x(8f), y(yy), x(16f), y(yy), p)
            }
            "info" -> {
                c.drawCircle(x(12f), y(12f), s * 0.38f, p)
                c.drawLine(x(12f), y(11f), x(12f), y(17f), p)
                p.style = Paint.Style.FILL; c.drawCircle(x(12f), y(7.5f), s / 18f, p)
            }
            "bolt" -> {
                val r = Path(); r.moveTo(x(13f), y(2.5f)); r.lineTo(x(5f), y(13.5f)); r.lineTo(x(11.5f), y(13.5f)); r.lineTo(x(10.5f), y(21.5f)); r.lineTo(x(19f), y(10f)); r.lineTo(x(12.5f), y(10f)); r.close(); c.drawPath(r, p)
            }
            "sort" -> { c.drawLine(x(4f), y(7f), x(20f), y(7f), p); c.drawLine(x(4f), y(12f), x(15f), y(12f), p); c.drawLine(x(4f), y(17f), x(10f), y(17f), p) }
            "refresh" -> {
                c.drawArc(RectF(x(4f), y(4f), x(20f), y(20f)), -60f, 300f, false, p)
                c.drawLine(x(16f), y(3f), x(17f), y(6.8f), p); c.drawLine(x(17f), y(6.8f), x(13.2f), y(7.8f), p)
            }
            "link" -> {
                c.drawRoundRect(RectF(x(2.5f), y(9f), x(13f), y(15f)), s / 8f, s / 8f, p)
                c.drawRoundRect(RectF(x(11f), y(9f), x(21.5f), y(15f)), s / 8f, s / 8f, p)
            }
            "tile" -> {
                c.drawRoundRect(RectF(x(3f), y(6f), x(21f), y(18f)), s / 4f, s / 4f, p)
                p.style = Paint.Style.FILL; c.drawCircle(x(15f), y(12f), s * 0.16f, p)
            }
            "apps" -> for ((a, b) in listOf(4f to 4f, 14f to 4f, 4f to 14f, 14f to 14f)) c.drawRoundRect(RectF(x(a), y(b), x(a + 6f), y(b + 6f)), s / 16f, s / 16f, p)
        }
    }
}
