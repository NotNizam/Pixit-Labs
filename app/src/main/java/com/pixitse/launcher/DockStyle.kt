package com.pixitse.launcher

import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max

/** Dock background shape and glass, with its own settings screen. */
class DockStyle(view: View, private val prefs: SharedPreferences) {
    private val d = view.resources.displayMetrics.density
    private val sd = view.resources.displayMetrics.scaledDensity
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    private var shape = prefs.getInt("dock_shape", 0).coerceIn(0, 5)
    private var glass = prefs.getInt("dock_glass", 60).coerceIn(0, 100)
    private var tint = prefs.getInt("dock_tint", 0).coerceIn(0, 3)
    private var border = prefs.getBoolean("dock_border", true)

    fun draw(c: Canvas, dock: RectF, screenWidth: Float) {
        if (shape == 5) return
        val r = if (shape == 4) RectF(0f, dock.top, screenWidth, dock.bottom) else dock
        val radius = when (shape) {
            0 -> 28f * d
            1 -> r.height() / 2f
            2 -> 18f * d
            3 -> 6f * d
            else -> 0f
        }
        val base = listOf(Color.WHITE, Color.rgb(90, 150, 240), Color.rgb(160, 115, 235), Color.rgb(8, 10, 18))[tint]
        val strength = glass / 60f * 0.9f
        fun tone(alpha: Int, color: Int) = Color.argb(
            (alpha * strength).toInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color)
        )
        p.style = Paint.Style.FILL
        p.color = Color.WHITE
        p.shader = LinearGradient(
            r.left, r.top, r.left, r.bottom,
            intArrayOf(tone(110, base), tone(60, base), tone(74, Color.rgb(20, 26, 40))),
            floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP
        )
        c.drawRoundRect(r, radius, radius, p)
        p.shader = null
        if (border && glass > 0) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.3f * d
            p.color = tone(150, Color.WHITE)
            c.drawRoundRect(r, radius, radius, p)
            p.style = Paint.Style.FILL
        }
    }

    // ---------- settings screen ----------

    private val hits = mutableListOf<Pair<RectF, () -> Unit>>()
    private var scroll = 0f
    private var maxScroll = 0f
    private var startY = 0f
    private var lastY = 0f
    private var dragged = false

    fun openSettings() { scroll = 0f }

    private fun save() {
        prefs.edit().putInt("dock_shape", shape).putInt("dock_glass", glass)
            .putInt("dock_tint", tint).putBoolean("dock_border", border).apply()
    }

    private fun text(c: Canvas, value: String, x: Float, y: Float, size: Float, align: Paint.Align = Paint.Align.CENTER) {
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = Color.WHITE
        p.textSize = size * sd
        p.textAlign = align
        c.drawText(value, x, y, p)
    }

    fun drawSettings(c: Canvas, width: Int, height: Int, top: Float, side: Float) {
        hits.clear()
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = Color.argb(150, 8, 12, 25)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
        val right = width - side
        var y = top + 70f * d - scroll

        fun button(r: RectF, name: String, active: Boolean, action: () -> Unit) {
            p.shader = null
            p.style = Paint.Style.FILL
            p.color = if (active) Color.argb(225, 80, 160, 255) else Color.argb(55, 255, 255, 255)
            c.drawRoundRect(r, 12f * d, 12f * d, p)
            text(c, name, r.centerX(), r.centerY() + 4f * sd, 12f)
            hits.add(RectF(r) to action)
        }
        fun chips(heading: String, names: List<String>, selected: Int, pick: (Int) -> Unit) {
            text(c, heading, side, y + 16f * d, 13f, Paint.Align.LEFT)
            y += 24f * d
            val each = (right - side) / 3f
            names.forEachIndexed { i, name ->
                val left = side + (i % 3) * each
                val cellTop = y + (i / 3) * 42f * d
                button(RectF(left + 2f * d, cellTop, left + each - 2f * d, cellTop + 36f * d), name, i == selected) { pick(i) }
            }
            y += ((names.size + 2) / 3) * 42f * d + 8f * d
        }

        val sample = RectF(side, y, right, y + 86f * d)
        draw(c, sample, width.toFloat())
        for (i in 0 until 4) {
            val x = sample.left + sample.width() * (i + 0.5f) / 4f
            p.style = Paint.Style.FILL
            p.color = Color.argb(200, 255, 255, 255)
            c.drawRoundRect(RectF(x - 22f * d, sample.centerY() - 22f * d, x + 22f * d, sample.centerY() + 22f * d), 13f * d, 13f * d, p)
        }
        y += 102f * d

        chips("Shape", listOf("Rounded", "Pill", "Soft square", "Square", "Full width", "No dock"), shape) { shape = it }
        text(c, "Glass intensity", side, y + 23f * d, 14f, Paint.Align.LEFT)
        button(RectF(right - 138f * d, y, right - 98f * d, y + 36f * d), "−", false) { glass = (glass - 10).coerceAtLeast(0) }
        text(c, "$glass%", right - 70f * d, y + 23f * d, 12f)
        button(RectF(right - 40f * d, y, right, y + 36f * d), "+", false) { glass = (glass + 10).coerceAtMost(100) }
        y += 50f * d
        chips("Colour", listOf("Frost", "Blue", "Violet", "Black"), tint) { tint = it }
        chips("Border", listOf("On", "Off"), if (border) 0 else 1) { border = it == 0 }
        maxScroll = max(0f, y + scroll - (height - 40f * d))

        p.color = Color.argb(245, 16, 22, 40)
        c.drawRect(0f, 0f, width.toFloat(), top + 60f * d, p)
        text(c, "‹", side + 6f * d, top + 39f * d, 28f)
        text(c, "Dock", width / 2f, top + 37f * d, 20f)
    }

    /** Returns false when the settings screen should close. */
    fun onSettingsTouch(ev: MotionEvent, top: Float): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startY = ev.y; lastY = ev.y; dragged = false }
            MotionEvent.ACTION_MOVE -> {
                if (abs(ev.y - startY) > 8f * d) dragged = true
                if (dragged) scroll = (scroll - (ev.y - lastY)).coerceIn(0f, maxScroll)
                lastY = ev.y
            }
            MotionEvent.ACTION_UP -> if (!dragged) {
                if (ev.y < top + 60f * d) return ev.x > 80f * d
                hits.lastOrNull { it.first.contains(ev.x, ev.y) }?.second?.invoke()
                save()
            }
        }
        return true
    }
}
