package com.pixitse.launcher

import android.animation.ValueAnimator
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

interface FolderHost {
    fun drawFolderIcon(c: Canvas, pkg: String, rect: RectF)
    fun appName(pkg: String): String
    fun openApp(pkg: String)
    fun renameFolderById(id: String)
    fun editFolderApps(id: String)
    fun resizeFolder(id: String, mode: Int)
    fun dragFromFolder(id: String, pkg: String, x: Float, y: Float)
    fun iconSize(): Float
    fun folderShown(shown: Boolean)
}

class FolderEngine(private val view: View, private val prefs: SharedPreferences, private val host: FolderHost) {
    private val d = view.resources.displayMetrics.density
    private val sd = view.resources.displayMetrics.scaledDensity
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    private var size = prefs.getInt("folder_size", 100).coerceIn(80, 140)
    private var opacity = prefs.getInt("folder_opacity", 30).coerceIn(0, 100)
    private var radius = prefs.getInt("folder_radius", 22).coerceIn(0, 40)
    private var tint = prefs.getInt("folder_tint", 0).coerceIn(0, 3)
    private var preview = prefs.getInt("folder_preview", 0).coerceIn(0, 2)
    private var columns = prefs.getInt("folder_columns", 3).coerceIn(3, 4)
    private var dim = prefs.getInt("folder_dim", 50).coerceIn(0, 90)
    private var quickLaunch = prefs.getBoolean("folder_quick", true)

    // ---------- shared drawing ----------

    private fun fill(c: Canvas, r: RectF, rad: Float, color: Int) {
        p.style = Paint.Style.FILL
        p.color = color
        c.drawRoundRect(r, rad, rad, p)
    }

    private fun glass(c: Canvas, r: RectF, percent: Int, rad: Float) {
        val base = listOf(Color.WHITE, Color.rgb(80, 140, 235), Color.rgb(150, 110, 230), Color.BLACK)[tint]
        fill(c, r, rad, Color.argb(percent * 255 / 100, Color.red(base), Color.green(base), Color.blue(base)))
        p.style = Paint.Style.STROKE
        p.strokeWidth = d
        p.color = Color.argb(70, 255, 255, 255)
        c.drawRoundRect(r, rad, rad, p)
        p.style = Paint.Style.FILL
    }

    private fun text(c: Canvas, value: String, x: Float, y: Float, size: Float, align: Paint.Align = Paint.Align.CENTER) {
        p.style = Paint.Style.FILL
        p.color = Color.WHITE
        p.textSize = size * sd
        p.textAlign = align
        c.drawText(value, x, y, p)
    }

    // ---------- closed folder ----------

    /**
     * Every size is built from the 1x1 box: a long side reaches the next grid position,
     * so large folders are square, pills match them, and all edges line up.
     */
    fun card(cell: RectF, mode: Int, label: Boolean): RectF {
        val spanW = if (mode == 1 || mode == 2) 2 else 1
        val spanH = if (mode == 2 || mode == 3) 2 else 1
        val cw = (cell.width() + 10f * d) / spanW
        val ch = (cell.height() + 10f * d) / spanH
        val wanted = 60f * d * host.iconSize() * size / 100f
        val box = min(wanted, min(cw - 8f * d, ch - 20f * d))
        val boxTop = if (label) max(cell.top - 2f * d, cell.top + 30f * d - box / 2f) else cell.centerY() - box / 2f
        if (spanW == 1 && spanH == 1) {
            return RectF(cell.centerX() - box / 2f, boxTop, cell.centerX() + box / 2f, boxTop + box)
        }
        // Outer edges run to the column lines, so they match the dock's edges.
        var left = cell.left - 5f * d
        var right = cell.right + 5f * d
        val atLeft = left <= 16f * d + 1f
        val atRight = right >= view.width - 16f * d - 1f
        if (!atLeft) left += 5f * d
        if (!atRight) right -= 5f * d
        val top = if (spanH == 2) cell.top - 3f * d else boxTop
        val room = cell.bottom + 5f * d - (if (label) 18f * d else 0f) - top
        if (spanH == 1) return RectF(left, top, right, top + box)
        // 2x2 is a true square; 1x2 is as tall as that square.
        val side = min(if (spanW == 2) right - left else 2f * cw - 8f * d, room)
        if (spanW == 1) return RectF(cell.centerX() - box / 2f, top, cell.centerX() + box / 2f, top + side)
        val start = if (atLeft) left else if (atRight) right - side else cell.centerX() - side / 2f
        return RectF(start, top, start + side, top + side)
    }

    private fun grid(r: RectF, cols: Int, rows: Int, pad: Float): List<RectF> {
        val w = (r.width() - pad * 2f) / cols
        val h = (r.height() - pad * 2f) / rows
        return List(cols * rows) { i ->
            val x = r.left + pad + (i % cols) * w
            val y = r.top + pad + (i / cols) * h
            RectF(x, y, x + w, y + h)
        }
    }

    private fun square(r: RectF, scale: Float): RectF {
        val half = min(r.width(), r.height()) * scale / 2f
        return RectF(r.centerX() - half, r.centerY() - half, r.centerX() + half, r.centerY() + half)
    }

    /** Fewer apps get fewer, larger places. */
    private fun bigSlots(card: RectF, mode: Int, count: Int) = when (mode) {
        2 -> if (count <= 4) grid(card, 2, 2, 10f * d) else grid(card, 3, 3, 8f * d)
        3 -> grid(card, 1, if (count <= 2) 2 else 3, 6f * d)
        else -> grid(card, if (count <= 2) 2 else 3, 1, 6f * d)
    }

    private fun appIcon(slot: RectF): RectF {
        val side = min(min(slot.width(), slot.height()) * 0.86f, 60f * d * host.iconSize())
        val x = slot.centerX()
        val y = slot.centerY()
        return RectF(x - side / 2f, y - side / 2f, x + side / 2f, y + side / 2f)
    }

    // ---------- resize mode ----------

    private val toolbar = mutableListOf<Pair<RectF, Int>>()

    /** True when the touch is on the handle at the lower right corner. */
    fun onHandle(card: RectF, x: Float, y: Float) =
        RectF(card.right - 24f * d, card.bottom - 24f * d, card.right + 22f * d, card.bottom + 22f * d).contains(x, y)

    fun cornerRadius() = radius * d

    fun toolbarMode(x: Float, y: Float): Int? = toolbar.firstOrNull { it.first.contains(x, y) }?.second

    /** Outline, corner handle and shape buttons. Drawn only while a folder is being resized. */
    fun drawEdit(c: Canvas, card: RectF, mode: Int, width: Float, minTop: Float) {
        val rad = min(radius * d, min(card.width(), card.height()) / 2f)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2f * d
        p.color = Color.WHITE
        c.drawRoundRect(card, rad, rad, p)
        p.style = Paint.Style.FILL
        c.drawCircle(card.right - 4f * d, card.bottom - 4f * d, 9f * d, p)

        val barW = 208f * d
        val barH = 52f * d
        val left = (card.centerX() - barW / 2f).coerceIn(8f * d, max(8f * d, width - barW - 8f * d))
        val above = card.top - barH - 10f * d
        val top = if (above >= minTop) above else card.bottom + 26f * d
        fill(c, RectF(left, top, left + barW, top + barH), barH / 2f, Color.argb(235, 32, 38, 56))
        toolbar.clear()
        listOf(0, 1, 3, 2).forEachIndexed { i, shape ->
            val x = left + 8f * d + i * 48f * d
            val hit = RectF(x, top + 2f * d, x + 48f * d, top + barH - 2f * d)
            toolbar.add(hit to shape)
            val w = (if (shape == 1 || shape == 2) 24f else 13f) * d
            val h = (if (shape == 2 || shape == 3) 24f else 13f) * d
            val icon = RectF(hit.centerX() - w / 2f, hit.centerY() - h / 2f, hit.centerX() + w / 2f, hit.centerY() + h / 2f)
            fill(c, icon, 5f * d, if (shape == mode) Color.rgb(90, 175, 255) else Color.argb(170, 255, 255, 255))
        }
    }

    private fun cluster(c: Canvas, r: RectF, pkgs: List<String>) {
        val cells = grid(r, 2, 2, r.width() * 0.04f)
        pkgs.take(4).forEachIndexed { i, pkg -> host.drawFolderIcon(c, pkg, square(cells[i], 0.9f)) }
    }

    fun drawClosed(c: Canvas, t: HomeTile, cell: RectF, mode: Int, alpha: Int, label: Boolean) {
        val r = card(cell, mode, label)
        val layer = c.saveLayerAlpha(r.left - 40f * d, r.top - 8f * d, r.right + 40f * d, r.bottom + 30f * d, alpha)
        glass(c, r, opacity, min(radius * d, r.height() / 2f))
        val pkgs = t.folder.map { it.first }
        if (mode == 0) {
            when (preview) {
                1 -> grid(r, 3, 3, r.width() * 0.1f).zip(pkgs).forEach { (s, pkg) -> host.drawFolderIcon(c, pkg, square(s, 0.9f)) }
                2 -> pkgs.take(3).withIndex().reversed().forEach { (i, pkg) ->
                    val side = r.width() * (0.62f - i * 0.07f)
                    val x = r.centerX() + (i - 1) * r.width() * 0.13f
                    host.drawFolderIcon(c, pkg, RectF(x - side / 2f, r.centerY() - side / 2f, x + side / 2f, r.centerY() + side / 2f))
                }
                else -> cluster(c, square(r, 0.86f), pkgs)
            }
        } else {
            val slots = bigSlots(r, mode, pkgs.size)
            val overflow = pkgs.size > slots.size
            slots.forEachIndexed { i, s ->
                if (overflow && i == slots.lastIndex) cluster(c, appIcon(s), pkgs.drop(i))
                else if (i < pkgs.size) host.drawFolderIcon(c, pkgs[i], appIcon(s))
            }
        }
        if (label) text(c, t.label.ifBlank { "Folder" }.take(14), r.centerX(), r.bottom + 14f * sd, 11f)
        c.restoreToCount(layer)
    }

    /** App to launch straight from a large folder, or null to open the folder. */
    fun quickTarget(t: HomeTile, cell: RectF, mode: Int, label: Boolean, x: Float, y: Float): String? {
        if (mode == 0 || !quickLaunch) return null
        val slots = bigSlots(card(cell, mode, label), mode, t.folder.size)
        val i = slots.indexOfFirst { it.contains(x, y) }
        if (i < 0 || i >= t.folder.size) return null
        if (i == slots.lastIndex && t.folder.size > slots.size) return null
        return t.folder[i].first
    }

    // ---------- open folder ----------

    var openId: String? = null
        private set
    val isOpen get() = openId != null
    private var progress = 0f
    /** How far the open folder covers the home screen, 0 to 1. */
    val openAmount get() = if (openId == null) 0f else progress.coerceIn(0f, 1f)
    private var animator: ValueAnimator? = null
    private val origin = RectF()
    private val panel = RectF()
    private val title = RectF()
    private val addButton = RectF()
    private val items = mutableListOf<Pair<RectF, String>>()
    private val sizes = mutableListOf<Pair<RectF, Int>>()
    private var page = 0
    private var pageShift = 0f
    private var pageCount = 1
    private var downX = 0f
    private var downY = 0f
    private var swiping = false
    private var cancelled = false
    private var longPress: Runnable? = null

    private fun animate(from: Float, to: Float, step: (Float) -> Unit, done: () -> Unit) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(from, to).apply {
            duration = 240L
            interpolator = DecelerateInterpolator(1.8f)
            addUpdateListener {
                val value = it.animatedValue as Float
                step(value)
                view.invalidate()
                if (value == to) done()
            }
            start()
        }
    }

    fun open(id: String, from: RectF) {
        openId = id
        host.folderShown(true)
        origin.set(from)
        page = 0
        pageShift = 0f
        items.clear()
        animate(0f, 1f, { progress = it }, {})
    }

    fun close(animated: Boolean = true) {
        longPress?.let { view.removeCallbacks(it) }
        if (!animated) {
            animator?.cancel()
            hidden()
            view.invalidate()
        } else animate(progress, 0f, { progress = it }, { hidden() })
    }

    private fun hidden() {
        openId = null
        progress = 0f
        host.folderShown(false)
    }

    fun drawOpen(c: Canvas, t: HomeTile?, width: Int, height: Int) {
        if (openId == null) return
        if (t == null || t.folder.size <= 1) {
            hidden()
            view.invalidate()
            return
        }
        items.clear()
        sizes.clear()
        p.style = Paint.Style.FILL
        p.color = Color.argb((dim * 255 / 100 * progress).toInt(), 6, 9, 18)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)

        val perPage = columns * 3
        pageCount = max(1, (t.folder.size + perPage - 1) / perPage)
        page = page.coerceIn(0, pageCount - 1)
        val rows = min(3, (t.folder.size + columns - 1) / columns)
        val cardW = min(width - 32f * d, 380f * d)
        val cardH = 64f * d + rows * 98f * d + 72f * d
        panel.set((width - cardW) / 2f, (height - cardH) / 2f, (width + cardW) / 2f, (height + cardH) / 2f)

        val save = c.save()
        val left = origin.left + (panel.left - origin.left) * progress
        val top = origin.top + (panel.top - origin.top) * progress
        val w = origin.width() + (panel.width() - origin.width()) * progress
        val h = origin.height() + (panel.height() - origin.height()) * progress
        c.translate(left, top)
        c.scale(w / panel.width(), h / panel.height())
        c.translate(-panel.left, -panel.top)

        glass(c, panel, max(opacity, 22), 30f * d)
        title.set(panel.left, panel.top, panel.right - 70f * d, panel.top + 64f * d)
        text(c, t.label.ifBlank { "Folder" }.take(20), panel.left + 24f * d, panel.top + 40f * d, 19f, Paint.Align.LEFT)
        addButton.set(panel.right - 62f * d, panel.top + 14f * d, panel.right - 18f * d, panel.top + 50f * d)
        fill(c, addButton, 18f * d, Color.argb(60, 255, 255, 255))
        text(c, "+", addButton.centerX(), addButton.centerY() + 7f * sd, 21f)

        val gridTop = panel.top + 64f * d
        c.save()
        c.clipRect(panel.left, gridTop, panel.right, gridTop + rows * 98f * d)
        val cellW = (panel.width() - 24f * d) / columns
        t.folder.forEachIndexed { i, (pkg, _) ->
            val itemPage = i / perPage
            val slot = i % perPage
            val x = panel.left + 12f * d + (slot % columns) * cellW + (itemPage - page) * panel.width() + pageShift
            val y = gridTop + (slot / columns) * 98f * d
            if (x + cellW < panel.left || x > panel.right) return@forEachIndexed
            val icon = RectF(x + cellW / 2f - 28f * d, y + 8f * d, x + cellW / 2f + 28f * d, y + 64f * d)
            host.drawFolderIcon(c, pkg, icon)
            text(c, host.appName(pkg).take(if (columns == 4) 9 else 12), icon.centerX(), y + 82f * d, 11.5f)
            if (itemPage == page) items.add(RectF(x, y, x + cellW, y + 98f * d) to pkg)
        }
        c.restore()

        if (pageCount > 1) for (i in 0 until pageCount) {
            p.color = Color.argb(if (i == page) 255 else 90, 255, 255, 255)
            c.drawCircle(panel.centerX() + (i - (pageCount - 1) / 2f) * 14f * d, panel.bottom - 62f * d, 3f * d, p)
        }
        if (t.page >= 0) {
            val each = (panel.width() - 32f * d) / 4f
            listOf("1×1" to 0, "2×1" to 1, "1×2" to 3, "2×2" to 2).forEachIndexed { i, (name, mode) ->
                val r = RectF(panel.left + 16f * d + i * each + 3f * d, panel.bottom - 50f * d,
                    panel.left + 16f * d + (i + 1) * each - 3f * d, panel.bottom - 14f * d)
                fill(c, r, 18f * d, if (t.folderMode == mode) Color.argb(225, 80, 160, 255) else Color.argb(50, 255, 255, 255))
                text(c, name, r.centerX(), r.centerY() + 4f * sd, 12f)
                sizes.add(r to mode)
            }
        } else text(c, "Move to the home screen to resize", panel.centerX(), panel.bottom - 28f * d, 12f)
        c.restoreToCount(save)
    }

    fun onTouch(ev: MotionEvent): Boolean {
        val id = openId ?: return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                swiping = false
                cancelled = progress < 1f
                longPress?.let { view.removeCallbacks(it) }
                val pkg = items.firstOrNull { it.first.contains(ev.x, ev.y) }?.second
                if (pkg != null && !cancelled) {
                    val task = Runnable {
                        cancelled = true
                        close(false)
                        host.dragFromFolder(id, pkg, downX, downY)
                    }
                    longPress = task
                    view.postDelayed(task, 360L)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                if (abs(dx) > 12f * d || abs(ev.y - downY) > 12f * d) longPress?.let { view.removeCallbacks(it) }
                if (!cancelled && pageCount > 1 && abs(dx) > 12f * d) swiping = true
                if (swiping) {
                    val edge = (page == 0 && dx > 0) || (page == pageCount - 1 && dx < 0)
                    pageShift = if (edge) dx * 0.3f else dx
                    view.invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                longPress?.let { view.removeCallbacks(it) }
                if (cancelled) return true
                if (swiping) {
                    val old = page
                    if (pageShift < -60f * d) page = min(page + 1, pageCount - 1)
                    if (pageShift > 60f * d) page = max(page - 1, 0)
                    pageShift += (page - old) * panel.width()
                    animate(pageShift, 0f, { pageShift = it }, {})
                    return true
                }
                if (abs(ev.x - downX) > 16f * d || abs(ev.y - downY) > 16f * d) return true
                val pkg = items.firstOrNull { it.first.contains(ev.x, ev.y) }?.second
                val picked = sizes.firstOrNull { it.first.contains(ev.x, ev.y) }?.second
                when {
                    pkg != null -> { close(false); host.openApp(pkg) }
                    addButton.contains(ev.x, ev.y) -> host.editFolderApps(id)
                    picked != null -> { close(false); host.resizeFolder(id, picked) }
                    title.contains(ev.x, ev.y) -> host.renameFolderById(id)
                    !panel.contains(ev.x, ev.y) -> close()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                longPress?.let { view.removeCallbacks(it) }
                pageShift = 0f
                view.invalidate()
            }
        }
        return true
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
        prefs.edit().putInt("folder_size", size).putInt("folder_opacity", opacity)
            .putInt("folder_radius", radius).putInt("folder_tint", tint)
            .putInt("folder_preview", preview).putInt("folder_columns", columns)
            .putInt("folder_dim", dim).putBoolean("folder_quick", quickLaunch).apply()
    }

    fun drawSettings(c: Canvas, width: Int, height: Int, top: Float, side: Float) {
        hits.clear()
        p.style = Paint.Style.FILL
        p.color = Color.argb(150, 8, 12, 25)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
        val right = width - side
        var y = top + 70f * d - scroll

        fun button(r: RectF, name: String, active: Boolean, action: () -> Unit) {
            fill(c, r, 12f * d, if (active) Color.argb(225, 80, 160, 255) else Color.argb(55, 255, 255, 255))
            text(c, name, r.centerX(), r.centerY() + 4f * sd, 12f)
            hits.add(RectF(r) to action)
        }
        fun chips(heading: String, names: List<String>, selected: Int, pick: (Int) -> Unit) {
            text(c, heading, side, y + 16f * d, 13f, Paint.Align.LEFT)
            y += 24f * d
            val each = (right - side) / names.size
            names.forEachIndexed { i, name ->
                button(RectF(side + i * each + 2f * d, y, side + (i + 1) * each - 2f * d, y + 36f * d), name, i == selected) { pick(i) }
            }
            y += 46f * d
        }
        fun stepper(name: String, value: String, change: (Int) -> Unit) {
            text(c, name, side, y + 23f * d, 14f, Paint.Align.LEFT)
            button(RectF(right - 138f * d, y, right - 98f * d, y + 36f * d), "−", false) { change(-1) }
            text(c, value, right - 70f * d, y + 23f * d, 12f)
            button(RectF(right - 40f * d, y, right, y + 36f * d), "+", false) { change(1) }
            y += 46f * d
        }

        val sample = RectF(width / 2f - 40f * d, y, width / 2f + 40f * d, y + 80f * d)
        glass(c, sample, opacity, radius * d * sample.width() / (60f * d * size / 100f) * 0.75f)
        y += 96f * d
        stepper("Folder size", "$size%") { size = (size + it * 10).coerceIn(80, 140) }
        stepper("Transparency", "${100 - opacity}%") { opacity = (opacity - it * 10).coerceIn(0, 100) }
        stepper("Corners", "$radius dp") { radius = (radius + it * 4).coerceIn(0, 40) }
        stepper("Background dim", "$dim%") { dim = (dim + it * 10).coerceIn(0, 90) }
        chips("Colour", listOf("Frost", "Blue", "Violet", "Black"), tint) { tint = it }
        chips("Small folder preview", listOf("2 × 2", "3 × 3", "Stack"), preview) { preview = it }
        chips("Columns when open", listOf("3", "4"), columns - 3) { columns = it + 3 }
        chips("Tap apps in large folders", listOf("Launch app", "Open folder"), if (quickLaunch) 0 else 1) { quickLaunch = it == 0 }
        maxScroll = max(0f, y + scroll - (height - 40f * d))

        p.color = Color.argb(245, 16, 22, 40)
        c.drawRect(0f, 0f, width.toFloat(), top + 60f * d, p)
        text(c, "‹", side + 6f * d, top + 39f * d, 28f)
        text(c, "Folders", width / 2f, top + 37f * d, 20f)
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
