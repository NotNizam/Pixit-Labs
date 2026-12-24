package com.pixitse.launcher

import android.content.SharedPreferences
import android.graphics.*
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** Small pets that live on the dock's top edge and can be flung around the screen. */
class DockPets(private val view: View, private val prefs: SharedPreferences) {
    private val d = view.resources.displayMetrics.density
    private val sd = view.resources.displayMetrics.scaledDensity
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    private var enabled = prefs.getBoolean("pets_on", true)
    private var count = prefs.getInt("pets_count", 2).coerceIn(1, 3)
    private var size = prefs.getInt("pets_size", 1).coerceIn(0, 2)
    private var kind = prefs.getInt("pets_kind", 4).coerceIn(0, 4) // 4 = mixed

    private enum class Mood { SIT, WALK, RUN, HELD, AIR }

    private class Pet(var x: Float, var y: Float, val seed: Float) {
        var vx = 0f
        var vy = 0f
        var dir = 1f
        var mood = Mood.SIT
        var until = 0L
        var step = 0f
    }

    private val pets = mutableListOf<Pet>()
    private var floor = 0f
    private var left = 0f
    private var right = 0f
    private var ceiling = 0f
    private var screen = 0f
    private var lastFrame = 0L
    private var queued = false
    private val tick = Runnable {
        queued = false
        view.invalidate()
    }

    private fun petSize() = listOf(34f, 42f, 52f)[size] * d

    fun stop() {
        view.removeCallbacks(tick)
        queued = false
    }

    // ---------- movement ----------

    private fun choose(pet: Pet, now: Long) {
        val roll = Random.nextFloat()
        pet.mood = if (roll < 0.35f) Mood.SIT else if (roll < 0.8f) Mood.WALK else Mood.RUN
        if (Random.nextBoolean()) pet.dir = -pet.dir
        pet.until = now + if (pet.mood == Mood.RUN) Random.nextLong(700, 1800) else Random.nextLong(1500, 4200)
    }

    private fun move(pet: Pet, dt: Float, now: Long) {
        val half = petSize() / 2f
        when (pet.mood) {
            Mood.HELD -> return
            Mood.AIR -> {
                pet.vy += 1900f * d * dt
                pet.x += pet.vx * dt
                pet.y += pet.vy * dt
                if (pet.x < half || pet.x > screen - half) {
                    pet.x = pet.x.coerceIn(half, screen - half)
                    pet.vx = -pet.vx * 0.78f
                }
                if (pet.y - petSize() < ceiling && pet.vy < 0f) {
                    pet.y = ceiling + petSize()
                    pet.vy = -pet.vy * 0.78f
                }
                if (pet.y >= floor && pet.vy > 0f) {
                    pet.y = floor
                    if (pet.vy > 260f * d) {
                        pet.vy = -pet.vy * 0.48f
                        pet.vx *= 0.75f
                    } else {
                        pet.vy = 0f
                        pet.vx = 0f
                        pet.mood = Mood.SIT
                        pet.until = now + 900L
                    }
                }
                if (pet.vx != 0f) pet.dir = if (pet.vx > 0f) 1f else -1f
            }
            else -> {
                pet.y = floor
                if (now >= pet.until) choose(pet, now)
                val speed = when (pet.mood) { Mood.WALK -> 28f; Mood.RUN -> 90f; else -> 0f } * d
                pet.step += dt * speed / (7f * d)
                pet.x += speed * pet.dir * dt
                // Turn at the dock's ends; after a fling, walk back inside them.
                if (pet.x <= left) pet.dir = 1f
                if (pet.x >= right) pet.dir = -1f
                if (pet.mood == Mood.SIT && (pet.x < left || pet.x > right)) pet.mood = Mood.WALK
            }
        }
    }

    fun draw(c: Canvas, dock: RectF, screenWidth: Float, top: Float) {
        if (!enabled) return
        screen = screenWidth
        ceiling = top
        floor = dock.top + 1f * d
        left = dock.left + petSize() / 2f + 8f * d
        right = dock.right - petSize() / 2f - 8f * d
        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastFrame).coerceIn(0L, 50L)) / 1000f
        lastFrame = now
        while (pets.size > count) pets.removeAt(pets.lastIndex)
        while (pets.size < count) {
            val x = left + (right - left) * (pets.size + 1f) / (count + 1f)
            pets.add(Pet(x, floor, pets.size * 1.7f).also { choose(it, now) })
        }
        pets.forEachIndexed { index, pet ->
            move(pet, dt, now)
            drawPet(c, pet, if (kind == 4) index % 4 else kind, now)
        }
        if (!queued) {
            queued = true
            val busy = pets.any { it.mood != Mood.SIT }
            view.postDelayed(tick, if (busy) 33L else 120L)
        }
    }

    // ---------- touch ----------

    private var held: Pet? = null
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastTime = 0L
    private var flingX = 0f
    private var flingY = 0f

    fun grab(x: Float, y: Float): Boolean {
        if (!enabled) return false
        val s = petSize()
        val pet = pets.lastOrNull { abs(x - it.x) < s * 0.55f && y > it.y - s && y < it.y + 6f * d } ?: return false
        held = pet
        pet.mood = Mood.HELD
        downX = x; downY = y; lastX = x; lastY = y
        lastTime = SystemClock.uptimeMillis()
        flingX = 0f; flingY = 0f
        view.invalidate()
        return true
    }

    fun touch(ev: MotionEvent) {
        val pet = held ?: return
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dt = max(1L, ev.eventTime - lastTime) / 1000f
                // Smoothed so that one jittery sample can't decide the throw.
                flingX = flingX * 0.4f + (ev.x - lastX) / dt * 0.6f
                flingY = flingY * 0.4f + (ev.y - lastY) / dt * 0.6f
                pet.x = ev.x
                pet.y = ev.y + petSize() / 2f
                lastX = ev.x; lastY = ev.y; lastTime = ev.eventTime
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val tapped = abs(ev.x - downX) < 10f * d && abs(ev.y - downY) < 10f * d
                val still = ev.eventTime - lastTime > 120L
                val limit = 2600f * d
                pet.mood = Mood.AIR
                pet.vx = if (tapped || still) 0f else flingX.coerceIn(-limit, limit)
                pet.vy = if (tapped) -430f * d else if (still) 0f else flingY.coerceIn(-limit, limit)
                pet.y = min(pet.y, floor)
                held = null
            }
        }
        view.invalidate()
    }

    // ---------- drawing ----------

    private fun oval(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int) {
        p.color = color
        c.drawOval(RectF(l, t, r, b), p)
    }

    private fun triangle(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float, color: Int) {
        p.color = color
        c.drawPath(Path().apply { moveTo(x1, y1); lineTo(x2, y2); lineTo(x3, y3); close() }, p)
    }

    /** Drawn on a 40-unit grid with the feet at (0, 0). */
    private fun drawPet(c: Canvas, pet: Pet, type: Int, now: Long) {
        val unit = petSize() / 40f
        val fur = listOf(Color.rgb(250, 232, 200), Color.rgb(224, 170, 112), Color.rgb(252, 250, 250), Color.WHITE)[type]
        val dark = listOf(Color.rgb(176, 136, 100), Color.rgb(132, 88, 54), Color.rgb(200, 180, 184), Color.rgb(36, 36, 42))[type]
        val pink = Color.rgb(246, 156, 166)
        val moving = pet.mood == Mood.WALK || pet.mood == Mood.RUN
        val bob = if (moving) -abs(sin(pet.step)) * 2.5f else sin(now / 420f + pet.seed) * 0.5f
        val save = c.save()
        c.translate(pet.x, pet.y)
        c.scale(unit, unit)
        if (pet.mood == Mood.AIR) c.rotate((pet.vx / (90f * d)).coerceIn(-22f, 22f), 0f, -16f)
        p.shader = null
        p.style = Paint.Style.FILL
        // Feet
        val lift = if (moving) sin(pet.step) * 2.5f else 0f
        val drop = if (pet.mood == Mood.HELD) 2.5f else 0f
        oval(c, -13f, -5f - max(0f, lift) + drop, -3f, 1f - max(0f, lift) + drop, dark)
        oval(c, 3f, -5f - max(0f, -lift) + drop, 13f, 1f - max(0f, -lift) + drop, dark)
        c.translate(0f, bob)
        // Tail, on the side away from where it is heading
        if (type < 2) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = 4f
            p.strokeCap = Paint.Cap.ROUND
            p.color = dark
            val wag = sin(now / 180f + pet.seed) * 3f
            c.drawPath(Path().apply {
                moveTo(-15f * pet.dir, -9f)
                quadTo(-24f * pet.dir, -10f, -21f * pet.dir + wag, -21f)
            }, p)
            p.style = Paint.Style.FILL
            p.strokeCap = Paint.Cap.BUTT
        }
        // Ears
        for (side in floatArrayOf(-1f, 1f)) {
            when (type) {
                0 -> {
                    triangle(c, side * 17f, -20f, side * 14f, -37f, side * 4f, -28f, fur)
                    triangle(c, side * 14f, -25f, side * 13f, -33f, side * 8f, -28f, pink)
                }
                1 -> oval(c, side * 14f - 6f, -31f, side * 14f + 6f, -10f, dark)
                2 -> {
                    oval(c, side * 8f - 5f, -48f, side * 8f + 5f, -24f, fur)
                    oval(c, side * 8f - 2.5f, -44f, side * 8f + 2.5f, -28f, pink)
                }
                else -> oval(c, side * 12f - 7f, -36f, side * 12f + 7f, -22f, dark)
            }
        }
        if (type == 1) {
            // Floppy ears sit over the head, so the head goes first.
            p.color = fur
            c.drawRoundRect(RectF(-17f, -31f, 17f, -2f), 15f, 14f, p)
            oval(c, -21f, -29f, -11f, -12f, dark)
            oval(c, 11f, -29f, 21f, -12f, dark)
        } else {
            p.color = fur
            c.drawRoundRect(RectF(-18f, -31f, 18f, -2f), 16f, 14f, p)
        }
        // Face, nudged toward the direction of travel
        val look = if (pet.mood == Mood.SIT) 0f else 2f * pet.dir
        val eyes = Color.rgb(22, 20, 26)
        if (type == 3) {
            oval(c, -12f + look, -23f, -2f + look, -11f, dark)
            oval(c, 2f + look, -23f, 12f + look, -11f, dark)
        }
        val blink = (now + (pet.seed * 1000f).toLong()) % 3600L < 140L
        for (side in floatArrayOf(-1f, 1f)) {
            val x = side * 7f + look
            if (blink && pet.mood != Mood.HELD) {
                p.color = if (type == 3) Color.WHITE else eyes
                c.drawRect(x - 3f, -17.5f, x + 3f, -16f, p)
            } else {
                oval(c, x - 2.8f, -20f, x + 2.8f, -13.5f, eyes)
                oval(c, x - 1.6f, -19f, x + 0.4f, -17f, Color.WHITE)
            }
        }
        oval(c, -15f + look, -13f, -9f + look, -9f, pink)
        oval(c, 9f + look, -13f, 15f + look, -9f, pink)
        oval(c, look - 1.8f, -13f, look + 1.8f, -10.5f, if (type == 3) eyes else dark)
        if (pet.mood == Mood.AIR || pet.mood == Mood.HELD) {
            oval(c, look - 2f, -10f, look + 2f, -5.5f, eyes)
        } else {
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.2f
            p.color = eyes
            c.drawArc(RectF(look - 3.5f, -12f, look, -8f), 20f, 140f, false, p)
            c.drawArc(RectF(look, -12f, look + 3.5f, -8f), 20f, 140f, false, p)
            p.style = Paint.Style.FILL
        }
        c.restoreToCount(save)
    }

    // ---------- settings screen ----------

    private val hits = mutableListOf<Pair<RectF, () -> Unit>>()

    private fun text(c: Canvas, value: String, x: Float, y: Float, sizeSp: Float, align: Paint.Align = Paint.Align.CENTER) {
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = Color.WHITE
        p.textSize = sizeSp * sd
        p.textAlign = align
        c.drawText(value, x, y, p)
    }

    fun drawSettings(c: Canvas, width: Int, height: Int, top: Float, side: Float) {
        hits.clear()
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = Color.argb(150, 8, 12, 25)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
        text(c, "‹", side + 6f * d, top + 39f * d, 28f)
        text(c, "Dock pets", width / 2f, top + 37f * d, 20f)
        val right = width - side
        var y = top + 76f * d

        val now = SystemClock.uptimeMillis()
        for (type in 0..3) {
            val sample = Pet(side + (right - side) * (type + 0.5f) / 4f, y + 56f * d, type * 1.7f)
            drawPet(c, sample, type, now)
        }
        y += 76f * d

        fun chips(heading: String, names: List<String>, selected: Int, pick: (Int) -> Unit) {
            text(c, heading, side, y + 16f * d, 13f, Paint.Align.LEFT)
            y += 24f * d
            val columns = min(names.size, 3)
            val each = (right - side) / columns
            names.forEachIndexed { i, name ->
                val x = side + (i % columns) * each
                val cellTop = y + (i / columns) * 42f * d
                val r = RectF(x + 2f * d, cellTop, x + each - 2f * d, cellTop + 36f * d)
                p.style = Paint.Style.FILL
                p.color = if (i == selected) Color.argb(225, 80, 160, 255) else Color.argb(55, 255, 255, 255)
                c.drawRoundRect(r, 12f * d, 12f * d, p)
                text(c, name, r.centerX(), r.centerY() + 4f * sd, 12f)
                hits.add(r to { pick(i) })
            }
            y += ((names.size + columns - 1) / columns) * 42f * d + 10f * d
        }
        chips("Pets on dock", listOf("On", "Off"), if (enabled) 0 else 1) { enabled = it == 0 }
        chips("How many", listOf("1", "2", "3"), count - 1) { count = it + 1 }
        chips("Size", listOf("Small", "Medium", "Large"), size) { size = it }
        chips("Character", listOf("Cat", "Puppy", "Bunny", "Panda", "Mixed"), kind) { kind = it }
        if (!queued) {
            queued = true
            view.postDelayed(tick, 120L)
        }
    }

    /** Returns false when the settings screen should close. */
    fun onSettingsTouch(ev: MotionEvent, top: Float): Boolean {
        if (ev.actionMasked != MotionEvent.ACTION_UP) return true
        if (ev.y < top + 60f * d) return ev.x > 80f * d
        hits.lastOrNull { it.first.contains(ev.x, ev.y) }?.second?.invoke()
        prefs.edit().putBoolean("pets_on", enabled).putInt("pets_count", count)
            .putInt("pets_size", size).putInt("pets_kind", kind).apply()
        view.invalidate()
        return true
    }
}
