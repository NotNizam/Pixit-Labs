package com.pixitse.launcher

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.*
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

data class WidgetConfig(
    var clock: Boolean, var date: Boolean, var media: Boolean,
    var network: Boolean, var battery: Boolean,
    var style: Int, var hour24: Boolean, var clockSize: Float,
    var font: Int, var textColor: Int, var accent: Int,
    var tint: Int, var opacity: Int, var radius: Int, var border: Int,
    var size: Int, var align: Int, var order: List<String>,
    var wave: Boolean, var waveStyle: Int,
    var charge: Boolean
)

class PixitWidgetEngine(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val redraw: () -> Unit
) {
    private val d = context.resources.displayMetrics.density
    private val sd = context.resources.displayMetrics.scaledDensity
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    var enabled = prefs.getBoolean("widget_saved", false)
        private set
    private var saved = load()
    private var draft = saved.copy()

    private val fontNames = listOf("Sans", "Light", "Serif", "Mono", "Narrow", "Thin", "Medium", "Black", "Casual", "Script", "Typewriter", "Small caps", "Dot matrix", "LED")
    private val fontFamilies = listOf("sans-serif", "sans-serif-light", "serif", "monospace", "sans-serif-condensed",
        "sans-serif-thin", "sans-serif-medium", "sans-serif-black", "casual", "cursive",
        "serif-monospace", "sans-serif-smallcaps", "sans-serif", "sans-serif")
    private val blockNames = mapOf("clock" to "Clock", "date" to "Date", "media" to "Now Playing", "status" to "Status")

    // ---------- storage ----------

    private fun load(): WidgetConfig {
        val light = !prefs.getBoolean("widget_dark_glass", true)
        val all = listOf("clock", "date", "media", "status")
        val stored = prefs.getString("widget_order", null)?.split(",")?.filter { it in all }.orEmpty()
        return WidgetConfig(
            prefs.getBoolean("widget_clock", true),
            prefs.getBoolean("widget_date", true),
            prefs.getBoolean("widget_media", true),
            prefs.getBoolean("widget_connectivity", true),
            prefs.getBoolean("widget_battery", true),
            prefs.getInt("widget_style", 0).coerceIn(0, 2),
            prefs.getBoolean("widget_24h", true),
            prefs.getFloat("widget_clock_size", 34f).coerceIn(22f, 54f),
            prefs.getInt("widget_font", 1).coerceIn(0, 13),
            prefs.getInt("widget_text_color", 0).coerceIn(0, 3),
            prefs.getInt("widget_accent", 0).coerceIn(0, 5),
            prefs.getInt("widget_tint", if (light) 5 else 0).coerceIn(0, 5),
            prefs.getInt("widget_opacity", if (light) 90 else 30).coerceIn(0, 100),
            prefs.getInt("widget_radius", 24).coerceIn(0, 40),
            prefs.getInt("widget_border", 1).coerceIn(0, 4),
            prefs.getInt("widget_size", 1).coerceIn(0, 3),
            prefs.getInt("widget_align", 0).coerceIn(0, 2),
            (stored + all).distinct(),
            prefs.getBoolean("widget_wave", true),
            prefs.getInt("widget_wave_style", 0).coerceIn(0, 5),
            prefs.getBoolean("widget_charge", true)
        )
    }

    private fun save() {
        val w = draft
        prefs.edit()
            .putBoolean("widget_clock", w.clock).putBoolean("widget_date", w.date)
            .putBoolean("widget_media", w.media).putBoolean("widget_connectivity", w.network)
            .putBoolean("widget_battery", w.battery).putInt("widget_style", w.style)
            .putBoolean("widget_24h", w.hour24).putFloat("widget_clock_size", w.clockSize)
            .putInt("widget_font", w.font).putInt("widget_text_color", w.textColor)
            .putInt("widget_accent", w.accent).putInt("widget_tint", w.tint)
            .putInt("widget_opacity", w.opacity).putInt("widget_radius", w.radius)
            .putInt("widget_border", w.border).putInt("widget_size", w.size)
            .putInt("widget_align", w.align).putString("widget_order", w.order.joinToString(","))
            .putBoolean("widget_wave", w.wave).putInt("widget_wave_style", w.waveStyle)
            .putBoolean("widget_charge", w.charge)
            .apply()
        saved = w.copy()
    }

    private fun setOn(value: Boolean) {
        enabled = value
        prefs.edit().putBoolean("widget_saved", value).apply()
    }

    // ---------- media session ----------

    private val main = Handler(Looper.getMainLooper())
    private val sessions = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val listenerName = ComponentName(context, PixitMediaListenerService::class.java)
    private var controller: MediaController? = null
    private var listening = false
    private var title = ""
    private var artist = ""
    private var art: Bitmap? = null
    private var playing = false

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) { readMedia(); redraw() }
        override fun onMetadataChanged(metadata: MediaMetadata?) { readMedia(); redraw() }
        override fun onSessionDestroyed() { pick(emptyList()); redraw() }
    }
    private val sessionListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        pick(list.orEmpty()); redraw()
    }

    private fun hasMediaAccess() = Settings.Secure.getString(
        context.contentResolver, "enabled_notification_listeners"
    ).orEmpty().contains(context.packageName)

    private fun pick(list: List<MediaController>) {
        controller?.unregisterCallback(callback)
        controller = list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: list.firstOrNull()
        controller?.registerCallback(callback, main)
        readMedia()
    }

    private fun readMedia() {
        val m = controller?.metadata
        title = m?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        artist = m?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        art = m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: m?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        playing = controller?.playbackState?.state == PlaybackState.STATE_PLAYING
    }

    fun start() {
        watchPower()
        wallColor = null
        statusTime = 0L
        if (!hasMediaAccess()) return
        runCatching {
            if (!listening) {
                sessions.addOnActiveSessionsChangedListener(sessionListener, listenerName, main)
                listening = true
            }
            pick(sessions.getActiveSessions(listenerName))
        }
        redraw()
    }

    fun stop() {
        if (watching) runCatching { context.unregisterReceiver(powerReceiver) }
        watching = false
        main.removeCallbacks(waveTick)
        waveQueued = false
        if (listening) sessions.removeOnActiveSessionsChangedListener(sessionListener)
        listening = false
        controller?.unregisterCallback(callback)
        controller = null
    }

    fun onWallpaperChanged() { wallColor = null; redraw() }

    // ---------- colours and status ----------

    private var wallColor: Int? = null
    private fun wallpaperColor(): Int {
        wallColor?.let { return it }
        var color = Color.rgb(140, 180, 255)
        if (android.os.Build.VERSION.SDK_INT >= 27) runCatching {
            WallpaperManager.getInstance(context)
                .getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                ?.primaryColor?.toArgb()?.let { color = it }
        }
        wallColor = color
        return color
    }

    private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt()
    )

    private fun textColor(w: WidgetConfig) = when (w.textColor) {
        1 -> Color.WHITE
        2 -> Color.rgb(28, 34, 48)
        3 -> mix(wallpaperColor(), Color.WHITE, 0.65f)
        else -> if (w.tint == 5 && w.opacity >= 50) Color.rgb(28, 34, 48) else Color.WHITE
    }

    private fun accentColor(w: WidgetConfig) = when (w.accent) {
        1 -> Color.rgb(96, 220, 180)
        2 -> Color.rgb(255, 128, 112)
        3 -> Color.rgb(250, 200, 80)
        4 -> Color.rgb(178, 140, 255)
        5 -> mix(wallpaperColor(), Color.WHITE, 0.3f)
        else -> Color.rgb(90, 175, 255)
    }

    private var states = listOf(false, false, false, false)
    private var battery = -1
    private var statusTime = 0L
    private val links = listOf("data", "wifi", "bluetooth", "hotspot")

    fun refreshStatus() {
        statusTime = 0L
        redraw()
    }

    private fun setting(key: String) =
        runCatching { Settings.Global.getInt(context.contentResolver, key, 0) }.getOrDefault(0) != 0

    private fun hotspotOn(): Boolean {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE)
        // Android has no public call for this, so try the hidden one, then the last broadcast.
        runCatching {
            return wifi.javaClass.getMethod("isWifiApEnabled").invoke(wifi) as Boolean
        }
        return runCatching {
            context.registerReceiver(null, IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED"))
                ?.getIntExtra("wifi_state", 11) == 13
        }.getOrDefault(false)
    }

    private fun readStatus() {
        val now = System.currentTimeMillis()
        if (now - statusTime < 2000L) return
        statusTime = now
        val data = runCatching {
            (context.getSystemService(Context.TELEPHONY_SERVICE) as android.telephony.TelephonyManager).isDataEnabled
        }.getOrElse { setting("mobile_data") }
        val wifi = runCatching {
            (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).isWifiEnabled
        }.getOrElse { setting("wifi_on") }
        states = listOf(data, wifi, setting("bluetooth_on"), hotspotOn())
        battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    }

    private fun drawStatus(
        c: Canvas, r: RectF, w: WidgetConfig, color: Int,
        buttons: MutableList<Pair<RectF, String>>
    ) {
        readStatus()
        val level = if (w.battery && battery >= 0) "$battery%" else ""
        p.textSize = 11f * sd
        p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val boltSpace = if (charging && level.isNotEmpty()) 11f * d else 0f
        val pill = if (level.isEmpty()) 0f else p.measureText(level) + 16f * d + boltSpace
        val count = if (w.network) 4 else 0
        val gap = 8f * d
        val gaps = gap * (count + (if (pill > 0f) 1 else 0) - 1).coerceAtLeast(0)
        val chip = if (count == 0) 0f else min(24f * d, (r.width() - pill - gaps) / count)
        val height = if (count == 0) r.height() else chip
        var x = r.left + (r.width() - count * chip - pill - gaps) * w.align / 2f
        val cy = r.centerY()
        val offFill = Color.argb(48, Color.red(color), Color.green(color), Color.blue(color))
        for (i in 0 until count) {
            val on = states[i]
            val cx = x + chip / 2f
            p.shader = null
            p.style = Paint.Style.FILL
            p.color = if (on) accentColor(w) else offFill
            c.drawCircle(cx, cy, chip / 2f, p)
            val ink = if (on) Color.WHITE else Color.argb(150, Color.red(color), Color.green(color), Color.blue(color))
            drawLink(c, i, cx, cy, chip / 24f, ink)
            buttons.add(RectF(x - gap / 2f, r.top, x + chip + gap / 2f, r.bottom) to links[i])
            x += chip + gap
        }
        if (pill > 0f) {
            val green = Color.rgb(46, 190, 110)
            box(c, RectF(x, cy - height / 2f, x + pill, cy + height / 2f), height / 2f, if (charging) green else offFill)
            if (charging) drawBolt(c, x + 12f * d, cy, 13f * d, Color.WHITE)
            p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            p.textSize = 11f * sd
            p.textAlign = Paint.Align.CENTER
            p.color = if (charging) Color.WHITE else color
            c.drawText(level, x + (pill + boltSpace) / 2f, cy + 4f * sd, p)
        }
    }

    /** Icons are designed on a 24-unit chip; unit is the size of one of those in pixels. */
    private fun drawLink(c: Canvas, kind: Int, x: Float, y: Float, unit: Float, color: Int) {
        p.shader = null
        p.color = color
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2f * unit
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        fun stroke(vararg points: Float) {
            val path = Path()
            path.moveTo(x + points[0] * unit, y + points[1] * unit)
            for (n in 2 until points.size step 2) path.lineTo(x + points[n] * unit, y + points[n + 1] * unit)
            c.drawPath(path, p)
        }
        fun arc(cy: Float, radius: Float, start: Float, sweep: Float) = c.drawArc(
            RectF(x - radius * unit, y + (cy - radius) * unit, x + radius * unit, y + (cy + radius) * unit),
            start, sweep, false, p
        )
        fun dot(cy: Float, radius: Float) {
            p.style = Paint.Style.FILL
            c.drawCircle(x, y + cy * unit, radius * unit, p)
        }
        when (kind) {
            0 -> {
                stroke(-2.8f, 4.5f, -2.8f, -4.5f); stroke(-5f, -2.3f, -2.8f, -4.5f, -0.6f, -2.3f)
                stroke(2.8f, -4.5f, 2.8f, 4.5f); stroke(0.6f, 2.3f, 2.8f, 4.5f, 5f, 2.3f)
            }
            1 -> {
                arc(3.6f, 8.4f, 228f, 84f)
                arc(3.6f, 4.6f, 228f, 84f)
                dot(3.4f, 1.6f)
            }
            2 -> stroke(-3.4f, -3f, 3.4f, 3f, 0f, 6f, 0f, -6f, 3.4f, -3f, -3.4f, 3f)
            else -> {
                arc(0f, 5.8f, -40f, 80f); arc(0f, 5.8f, 140f, 80f)
                dot(0f, 2.1f)
            }
        }
        p.style = Paint.Style.FILL
        p.strokeCap = Paint.Cap.BUTT
        p.strokeJoin = Paint.Join.MITER
    }

    private fun openLink(kind: String) {
        val action = when (kind) {
            "data" -> Settings.ACTION_DATA_ROAMING_SETTINGS
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            else -> "android.settings.TETHER_SETTINGS"
        }
        runCatching {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    // ---------- charging ----------

    private val showTime = 15000L
    private var charging = false
    private var waiting = false // plugged in, not yet seen on the home screen
    private var chargeStart = 0L
    private var previewStart = 0L
    private var watching = false

    private val powerReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent != null) readPower(intent, true)
        }
    }

    private fun readPower(intent: Intent, announce: Boolean) {
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val changed = plugged != charging || level != battery
        if (plugged && !charging && announce) waiting = true
        if (!plugged) {
            waiting = false
            chargeStart = 0L
        }
        charging = plugged
        battery = level
        if (changed) redraw()
    }

    private fun watchPower() {
        if (watching) return
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val now = if (android.os.Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(powerReceiver, filter)
        }
        watching = true
        // Already plugged in when the launcher starts: show the state, skip the show.
        if (now != null) readPower(now, false)
    }

    private fun drawBolt(c: Canvas, x: Float, y: Float, height: Float, color: Int) {
        val u = height / 20f
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = color
        c.drawPath(Path().apply {
            moveTo(x + 2f * u, y - 10f * u); lineTo(x - 6f * u, y + 2f * u); lineTo(x - 0.5f * u, y + 2f * u)
            lineTo(x - 2f * u, y + 10f * u); lineTo(x + 6f * u, y - 2f * u); lineTo(x + 0.5f * u, y - 2f * u)
            close()
        }, p)
    }

    /** Manga-style power-up drawn over the whole card. [age] is milliseconds since it began. */
    private fun drawCharging(c: Canvas, r: RectF, w: WidgetConfig, age: Long) {
        val fade = min(1f, min(age / 250f, (showTime - age) / 800f)).coerceAtLeast(0f)
        val t = age / 1000f
        val level = battery.coerceIn(0, 100)
        val glow = if (level < 20) Color.rgb(255, 150, 70) else Color.rgb(90, 235, 255)
        fun tint(alpha: Int) = Color.argb(alpha.coerceIn(0, 255), Color.red(glow), Color.green(glow), Color.blue(glow))
        val layer = c.saveLayerAlpha(r.left, r.top, r.right, r.bottom, (fade * 255).toInt())
        c.clipPath(Path().apply { addRoundRect(r, w.radius * d, w.radius * d, Path.Direction.CW) })
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = Color.argb(238, 14, 16, 40)
        c.drawRect(r, p)

        val cx = r.centerX()
        val roomy = r.height() > 120f * d
        val cy = if (roomy) r.centerY() - 10f * d else r.centerY()
        val ring = min(r.height() * (if (roomy) 0.28f else 0.36f), r.width() * 0.22f)
        val reach = r.width() + r.height()

        // Focus lines, redrawn a few times a second like hand-drawn frames.
        val frame = age / 90L
        val random = java.util.Random(frame)
        for (i in 0 until 34) {
            val angle = i * 6.2832f / 34f + random.nextFloat() * 0.15f
            val inner = ring * (1.6f + random.nextFloat() * 1.3f)
            val spread = 0.012f + random.nextFloat() * 0.02f
            p.color = Color.argb(35 + random.nextInt(70), 255, 255, 255)
            c.drawPath(Path().apply {
                moveTo(cx + cos(angle) * inner, cy + sin(angle) * inner)
                lineTo(cx + cos(angle - spread) * reach, cy + sin(angle - spread) * reach)
                lineTo(cx + cos(angle + spread) * reach, cy + sin(angle + spread) * reach)
                close()
            }, p)
        }

        // The cable slides in and plugs into the ring during the first second.
        val slide = min(1f, t / 0.8f)
        val tip = r.left + (cx - ring - r.left) * slide * slide
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = 4f * d
        p.color = Color.WHITE
        c.drawPath(Path().apply {
            moveTo(r.left - 10f * d, r.bottom - 14f * d)
            quadTo(r.left + (tip - r.left) * 0.4f, cy + 30f * d, tip - 14f * d, cy)
        }, p)
        p.style = Paint.Style.FILL
        c.drawRoundRect(RectF(tip - 18f * d, cy - 7f * d, tip - 5f * d, cy + 7f * d), 4f * d, 4f * d, p)
        c.drawRect(tip - 5f * d, cy - 4f * d, tip + d, cy - 1.5f * d, p)
        c.drawRect(tip - 5f * d, cy + 1.5f * d, tip + d, cy + 4f * d, p)

        // Energy ring fills up to the battery level.
        val pulse = 1f + sin(t * 6f) * 0.03f
        p.color = tint(45)
        c.drawCircle(cx, cy, ring * 1.22f * pulse, p)
        p.color = Color.rgb(20, 24, 56)
        c.drawCircle(cx, cy, ring, p)
        val filled = min(1f, (t - 0.8f).coerceAtLeast(0f) / 1.8f)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 5f * d
        p.color = Color.argb(60, 255, 255, 255)
        c.drawCircle(cx, cy, ring, p)
        p.color = glow
        val oval = RectF(cx - ring, cy - ring, cx + ring, cy + ring)
        c.drawArc(oval, -90f, 3.6f * level * filled, false, p)

        // Crackling arcs
        if (t > 0.8f) {
            p.strokeWidth = 2f * d
            p.strokeJoin = Paint.Join.MITER
            for (i in 0 until 5) {
                var angle = random.nextFloat() * 6.2832f
                val path = Path().apply { moveTo(cx + cos(angle) * ring, cy + sin(angle) * ring) }
                for (n in 1..3) {
                    angle += (random.nextFloat() - 0.5f) * 0.5f
                    val far = ring * (1f + n * 0.17f + random.nextFloat() * 0.12f)
                    path.lineTo(cx + cos(angle) * far, cy + sin(angle) * far)
                }
                p.color = if (i % 2 == 0) Color.WHITE else glow
                c.drawPath(path, p)
            }
        }
        p.style = Paint.Style.FILL
        p.strokeCap = Paint.Cap.BUTT

        // Rising sparkles
        for (i in 0 until 14) {
            val rise = (t * (0.25f + i % 4 * 0.08f) + i / 14f) % 1f
            val x = r.left + r.width() * ((i * 0.618f) % 1f)
            val y = r.bottom - r.height() * rise
            val size = (2f + i % 3) * d * (1f - rise)
            p.color = tint((255 * (1f - rise)).toInt())
            c.drawPath(Path().apply {
                moveTo(x, y - size * 2f); quadTo(x, y, x + size * 2f, y); quadTo(x, y, x, y + size * 2f)
                quadTo(x, y, x - size * 2f, y); quadTo(x, y, x, y - size * 2f); close()
            }, p)
        }

        // Flash at the moment of contact
        if (t in 0.8f..1.15f) {
            p.color = Color.argb(((1.15f - t) / 0.35f * 220).toInt().coerceIn(0, 220), 255, 255, 255)
            c.drawRect(r, p)
        }

        val number = (level * filled).toInt()
        val numberSize = (ring / sd * 0.62f).coerceIn(11f, 30f)
        drawBolt(c, cx, cy - ring * 0.48f, ring * 0.42f, Color.rgb(255, 222, 70))
        text(c, "$number%", cx, cy + ring * 0.42f, numberSize, Color.WHITE, Paint.Align.CENTER, 7)

        if (roomy && t > 1f) {
            val pop = min(1f, (t - 1f) / 0.3f)
            val scale = pop * (1f + sin(pop * 3.1416f) * 0.35f)
            val y = r.bottom - 16f * d
            val words = if (level >= 100) "FULL POWER!" else "CHARGING!"
            val save = c.save()
            c.scale(scale, scale, cx, y)
            p.textSize = 17f * sd
            p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.create("sans-serif-black", Typeface.BOLD_ITALIC)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 4f * d
            p.strokeJoin = Paint.Join.ROUND
            p.color = Color.rgb(40, 30, 90)
            c.drawText(words, cx, y, p)
            p.style = Paint.Style.FILL
            p.color = Color.rgb(255, 232, 90)
            c.drawText(words, cx, y, p)
            p.strokeJoin = Paint.Join.MITER
            c.restoreToCount(save)
        }
        c.restoreToCount(layer)
    }

    // ---------- music wave ----------

    private var waveQueued = false
    private val waveTick = Runnable {
        waveQueued = false
        redraw()
    }

    /** About 20 frames a second. It stops by itself once the widget is no longer drawn. */
    private fun nextFrame() {
        if (waveQueued) return
        waveQueued = true
        main.postDelayed(waveTick, 50L)
    }

    private fun drawWave(c: Canvas, r: RectF, w: WidgetConfig) {
        val t = (android.os.SystemClock.uptimeMillis() % 600000L) / 1000f
        val accent = accentColor(w)
        fun tone(alpha: Int) = Color.argb(alpha, Color.red(accent), Color.green(accent), Color.blue(accent))
        // Decorative motion, not a reading of the audio.
        fun level(i: Int) = 0.2f + 0.8f * abs(sin(t * 3.1f + i * 0.7f) * sin(t * 1.7f + i * 1.3f))
        val tall = min(46f * d, r.height() * 0.34f)
        val save = c.save()
        c.clipPath(Path().apply { addRoundRect(r, w.radius * d, w.radius * d, Path.Direction.CW) })
        p.shader = null
        p.style = Paint.Style.FILL
        fun curve(speed: Float, waves: Float, height: Float, shift: Float, closed: Boolean): Path {
            val path = Path()
            for (i in 0..48) {
                val x = r.left + r.width() * i / 48f
                val y = r.bottom - height + sin(i / 48f * waves * 6.283f + t * speed + shift) * height * 0.45f
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            if (closed) {
                path.lineTo(r.right, r.bottom)
                path.lineTo(r.left, r.bottom)
                path.close()
            }
            return path
        }
        val count = (r.width() / (9f * d)).toInt().coerceAtLeast(1)
        val step = r.width() / count
        when (w.waveStyle) {
            0 -> {
                p.color = tone(105)
                for (i in 0 until count) {
                    val x = r.left + i * step + step * 0.2f
                    c.drawRoundRect(RectF(x, r.bottom - tall * level(i), x + step * 0.6f, r.bottom + 4f * d), 3f * d, 3f * d, p)
                }
            }
            1 -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = 2.5f * d
                p.color = tone(190)
                c.drawPath(curve(4f, 2.2f, tall * 0.55f, 0f, false), p)
                p.color = tone(90)
                c.drawPath(curve(-3f, 1.6f, tall * 0.55f, 2f, false), p)
                p.style = Paint.Style.FILL
            }
            2 -> {
                p.color = tone(55)
                c.drawPath(curve(1.8f, 1.2f, tall * 0.75f, 0f, true), p)
                c.drawPath(curve(-2.4f, 1.6f, tall * 0.6f, 2f, true), p)
                c.drawPath(curve(3f, 2.1f, tall * 0.45f, 4f, true), p)
            }
            3 -> {
                p.color = tone(75)
                for (i in 0 until count) {
                    val x = r.left + i * step + step * 0.25f
                    val half = tall * 0.6f * level(i)
                    c.drawRoundRect(RectF(x, r.centerY() - half, x + step * 0.5f, r.centerY() + half), 3f * d, 3f * d, p)
                }
            }
            4 -> {
                p.color = tone(150)
                for (i in 0 until count) {
                    val x = r.left + (i + 0.5f) * step
                    val dots = 1 + (level(i) * 4f).toInt()
                    for (n in 0 until dots) c.drawCircle(x, r.bottom - 8f * d - n * 8f * d, 2.3f * d, p)
                }
            }
            else -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = 2f * d
                val reach = r.width() * 0.6f
                for (n in 0 until 4) {
                    val phase = (t * 0.45f + n / 4f) % 1f
                    p.color = tone((140 * (1f - phase)).toInt())
                    c.drawCircle(r.centerX(), r.centerY(), reach * phase, p)
                }
                p.style = Paint.Style.FILL
            }
        }
        c.restoreToCount(save)
    }

    // ---------- widget drawing ----------

    private fun heightFor(size: Int) = when (size) { 0 -> 96f; 2 -> 232f; else -> 164f } * d

    private fun rectFor(w: WidgetConfig, width: Float, side: Float, top: Float): RectF {
        val full = width - side * 2f
        if (w.size != 3) return RectF(side, top, width - side, top + heightFor(w.size))
        val half = (full - 12f * d) / 2f
        val left = side + (full - half) * w.align / 2f
        return RectF(left, top, left + half, top + heightFor(w.size))
    }

    fun homeRect(width: Int, side: Float, top: Float) = rectFor(saved, width.toFloat(), side, top)

    private val homeButtons = mutableListOf<Pair<RectF, String>>()

    fun drawHome(c: Canvas, rect: RectF) {
        homeButtons.clear()
        drawWidget(c, rect, saved, homeButtons)
        if (saved.wave && playing) nextFrame()
        if (!saved.charge || !saved.battery || !charging) return
        val now = android.os.SystemClock.uptimeMillis()
        // The 15 seconds start when it is first seen, not when the cable goes in.
        if (waiting) {
            waiting = false
            chargeStart = now
        }
        val age = now - chargeStart
        if (chargeStart > 0L && age < showTime) {
            drawCharging(c, rect, saved, age)
            homeButtons.add(RectF(rect) to "skip")
            nextFrame()
        }
    }

    fun handleHomeTap(x: Float, y: Float): Boolean {
        val action = homeButtons.lastOrNull { it.first.contains(x, y) }?.second ?: return false
        val controls = controller?.transportControls
        when (action) {
            "prev" -> controls?.skipToPrevious()
            "next" -> controls?.skipToNext()
            "toggle" -> if (playing) controls?.pause() else controls?.play()
            "access" -> openAccessSettings()
            "skip" -> {
                chargeStart = 0L
                redraw()
            }
            in links -> openLink(action)
        }
        return true
    }

    private fun openAccessSettings() {
        android.app.AlertDialog.Builder(context)
            .setTitle("Allow media access?")
            .setMessage("Pixit uses notification access only to show and control the song that is playing. It stays on your phone.")
            .setNegativeButton("Not now", null)
            .setPositiveButton("Continue") { _, _ -> showAccessScreen() }
            .show()
    }

    private fun showAccessScreen() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    private fun text(
        c: Canvas, value: String, x: Float, y: Float, size: Float, color: Int,
        align: Paint.Align = Paint.Align.LEFT, font: Int = 0, maxWidth: Float = Float.MAX_VALUE
    ) {
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = color
        p.textSize = size * sd
        p.textAlign = align
        p.typeface = Typeface.create(fontFamilies[font], Typeface.NORMAL)
        var shown = value
        if (p.measureText(shown) > maxWidth) {
            val count = p.breakText(value, true, (maxWidth - p.measureText("…")).coerceAtLeast(0f), null)
            shown = value.take(count) + "…"
        }
        c.drawText(shown, x, y, p)
    }

    private fun box(c: Canvas, r: RectF, radius: Float, color: Int) {
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = color
        c.drawRoundRect(r, radius, radius, p)
    }

    private fun background(c: Canvas, r: RectF, w: WidgetConfig) {
        val base = listOf(
            Color.WHITE, Color.rgb(70, 130, 230), Color.rgb(135, 95, 220),
            Color.rgb(220, 90, 130), Color.BLACK, Color.rgb(245, 247, 252)
        )[w.tint]
        val radius = w.radius * d
        box(c, r, radius, Color.argb(w.opacity * 255 / 100, Color.red(base), Color.green(base), Color.blue(base)))
        if (w.tint < 4 && w.opacity > 0) {
            p.color = Color.WHITE
            p.shader = LinearGradient(
                r.left, r.top, r.left, r.bottom,
                Color.argb(55, 255, 255, 255), Color.argb(10, 20, 26, 40), Shader.TileMode.CLAMP
            )
            c.drawRoundRect(r, radius, radius, p)
            p.shader = null
        }
        if (w.border > 0) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = w.border * d
            p.color = Color.argb(140, 255, 255, 255)
            c.drawRoundRect(r, radius, radius, p)
            p.style = Paint.Style.FILL
        }
    }

    private fun blockHeight(block: String, w: WidgetConfig, width: Float): Float = when (block) {
        "clock" -> when (w.style) {
            1 -> w.clockSize * 1.75f * sd
            2 -> w.clockSize * 2f * sd
            else -> w.clockSize * sd
        }
        "date" -> 18f * sd
        "media" -> if (width >= 260f * d) 46f * d else 82f * d
        else -> if (w.network) 26f * d else 20f * d
    }

    private fun visible(block: String, w: WidgetConfig) = when (block) {
        "clock" -> w.clock
        "date" -> w.date
        "media" -> w.media
        else -> w.network || w.battery
    }

    private fun drawWidget(c: Canvas, rect: RectF, w: WidgetConfig, buttons: MutableList<Pair<RectF, String>>?) {
        background(c, rect, w)
        // The editor preview always moves; on the home screen only while music plays.
        if (w.wave && (playing || buttons == null)) drawWave(c, rect, w)
        val inner = RectF(rect.left + 16f * d, rect.top + 12f * d, rect.right - 16f * d, rect.bottom - 12f * d)
        val blocks = w.order.filter { visible(it, w) }
        if (w.size == 0) {
            // 4x1: clock and date on the left, the rest on the right.
            val (first, second) = blocks.partition { it == "clock" || it == "date" }
            if (first.isEmpty() || second.isEmpty()) column(c, inner, blocks, w, buttons)
            else {
                column(c, RectF(inner.left, inner.top, inner.centerX() - 6f * d, inner.bottom), first, w, buttons)
                column(c, RectF(inner.centerX() + 6f * d, inner.top, inner.right, inner.bottom), second, w, buttons)
            }
        } else column(c, inner, blocks, w, buttons)
    }

    private fun column(
        c: Canvas, area: RectF, blocks: List<String>, w: WidgetConfig,
        buttons: MutableList<Pair<RectF, String>>?
    ) {
        if (blocks.isEmpty()) return
        val gap = 4f * d
        val total = blocks.map { blockHeight(it, w, area.width()) }.sum() + gap * (blocks.size - 1)
        // Shrink to fit so elements never overlap.
        val scale = min(1f, area.height() / total)
        val anchorX = area.left + area.width() * w.align / 2f
        var y = area.centerY() - total * scale / 2f
        val matrix = Matrix().apply { setScale(scale, scale, anchorX, y) }
        val found = mutableListOf<Pair<RectF, String>>()
        c.save()
        c.concat(matrix)
        for (block in blocks) {
            val height = blockHeight(block, w, area.width())
            drawBlock(c, block, RectF(area.left, y, area.right, y + height), w, found)
            y += height + gap
        }
        c.restore()
        found.forEach { matrix.mapRect(it.first) }
        buttons?.addAll(found)
    }

    private fun drawBlock(
        c: Canvas, block: String, r: RectF, w: WidgetConfig,
        buttons: MutableList<Pair<RectF, String>>
    ) {
        val color = textColor(w)
        val soft = Color.argb(200, Color.red(color), Color.green(color), Color.blue(color))
        val align = listOf(Paint.Align.LEFT, Paint.Align.CENTER, Paint.Align.RIGHT)[w.align]
        val x = r.left + r.width() * w.align / 2f
        val now = Date()
        val hourPattern = if (w.hour24) "HH" else "h"
        fun format(pattern: String) = SimpleDateFormat(pattern, Locale.getDefault()).format(now)
        when (block) {
            "clock" -> when (w.style) {
                1 -> {
                    val size = w.clockSize
                    digits(c, format(if (w.hour24) "HH" else "hh"), x, r.top + size * 0.8f * sd, size, color, align, w.font)
                    digits(c, format("mm"), x, r.top + size * 1.65f * sd, size, accentColor(w), align, w.font)
                }
                2 -> drawAnalog(c, r, w, color)
                else -> digits(c, format("$hourPattern:mm"), x, r.top + w.clockSize * 0.82f * sd, w.clockSize, color, align, w.font)
            }
            "date" -> text(c, format("EEEE, d MMMM"), x, r.top + 13f * sd, 12f, soft, align, w.font, r.width())
            "media" -> drawMedia(c, r, w, color, soft, buttons)
            else -> drawStatus(c, r, w, soft, buttons)
        }
    }

    private val dots = listOf(
        "01110100011001110101110011000101110", "00100011000010000100001000010001110",
        "01110100010000100010001000100011111", "11110000010000101110000010000111110",
        "00010001100101010010111110001000010", "11111100001111000001000011000101110",
        "00110010001000011110100011000101110", "11111000010001000100010000100001000",
        "01110100011000101110100011000101110", "01110100011000101111000010001001100"
    )
    private val segments = listOf("abcdef", "bc", "abged", "abgcd", "fgbc", "afgcd", "afgedc", "abc", "abcdefg", "abcdfg")

    private fun digits(
        c: Canvas, value: String, x: Float, baseline: Float, size: Float, color: Int,
        align: Paint.Align, font: Int
    ) {
        if (font < 12) {
            text(c, value, x, baseline, size, color, align, font)
            return
        }
        val h = size * sd * 0.74f
        val wide = h * (if (font == 12) 0.66f else 0.52f)
        val gap = h * 0.16f
        val total = value.map { if (it == ':') h * 0.14f else wide }.sum() + gap * (value.length - 1)
        var left = when (align) {
            Paint.Align.CENTER -> x - total / 2f
            Paint.Align.RIGHT -> x - total
            else -> x
        }
        val top = baseline - h
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = color
        for (ch in value) {
            if (ch == ':') {
                c.drawCircle(left + h * 0.07f, top + h * 0.33f, h * 0.065f, p)
                c.drawCircle(left + h * 0.07f, top + h * 0.72f, h * 0.065f, p)
                left += h * 0.14f + gap
                continue
            }
            val n = ch - '0'
            if (n !in 0..9) continue
            if (font == 12) {
                for (i in 0 until 35) if (dots[n][i] == '1') {
                    c.drawCircle(left + (i % 5 + 0.5f) * wide / 5f, top + (i / 5 + 0.5f) * h / 7f, h / 16f, p)
                }
            } else {
                val t = h * 0.11f
                val half = h / 2f
                for (part in segments[n]) {
                    val bar = when (part) {
                        'a' -> RectF(t, 0f, wide - t, t)
                        'b' -> RectF(wide - t, t, wide, half - t / 2f)
                        'c' -> RectF(wide - t, half + t / 2f, wide, h - t)
                        'd' -> RectF(t, h - t, wide - t, h)
                        'e' -> RectF(0f, half + t / 2f, t, h - t)
                        'f' -> RectF(0f, t, t, half - t / 2f)
                        else -> RectF(t, half - t / 2f, wide - t, half + t / 2f)
                    }
                    bar.offset(left, top)
                    c.drawRoundRect(bar, t / 2f, t / 2f, p)
                }
            }
            left += wide + gap
        }
    }

    private fun drawAnalog(c: Canvas, r: RectF, w: WidgetConfig, color: Int) {
        val radius = r.height() / 2f - 2f * d
        val cx = r.left + radius + (r.width() - radius * 2f) * w.align / 2f
        val cy = r.centerY()
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeWidth = 2f * d
        p.color = color
        c.drawCircle(cx, cy, radius, p)
        val time = Calendar.getInstance()
        val minute = time.get(Calendar.MINUTE)
        fun hand(turn: Float, length: Float, width: Float, tint: Int) {
            val angle = turn * 2.0 * Math.PI - Math.PI / 2.0
            p.color = tint
            p.strokeWidth = width * d
            c.drawLine(cx, cy, cx + (cos(angle) * length).toFloat(), cy + (sin(angle) * length).toFloat(), p)
        }
        hand((time.get(Calendar.HOUR) + minute / 60f) / 12f, radius * 0.52f, 3.5f, color)
        hand(minute / 60f, radius * 0.78f, 2.5f, accentColor(w))
        p.style = Paint.Style.FILL
        p.strokeCap = Paint.Cap.BUTT
    }

    private fun drawMedia(
        c: Canvas, r: RectF, w: WidgetConfig, color: Int, soft: Int,
        buttons: MutableList<Pair<RectF, String>>
    ) {
        val access = hasMediaAccess()
        val wide = r.width() >= 260f * d
        val cover = RectF(r.left, r.top + 2f * d, r.left + 42f * d, r.top + 44f * d)
        box(c, cover, 9f * d, accentColor(w))
        val bitmap = art
        if (bitmap != null && !bitmap.isRecycled) {
            c.save()
            c.clipPath(Path().apply { addRoundRect(cover, 9f * d, 9f * d, Path.Direction.CW) })
            p.color = Color.WHITE
            c.drawBitmap(bitmap, null, cover, p)
            c.restore()
        } else text(c, "♪", cover.centerX(), cover.centerY() + 7f * sd, 20f, Color.WHITE, Paint.Align.CENTER)

        val textLeft = cover.right + 9f * d
        val textWidth = (if (wide) r.right - 108f * d else r.right) - textLeft
        val heading = if (!access) "Allow media access" else title.ifBlank { "Nothing playing" }
        text(c, heading, textLeft, r.top + 19f * d, 12f, color, maxWidth = textWidth)
        text(c, if (!access) "Tap here" else artist, textLeft, r.top + 37f * d, 10.5f, soft, maxWidth = textWidth)
        if (!access) {
            buttons.add(RectF(r.left, r.top, r.right, r.top + 46f * d) to "access")
            return
        }
        val cy = if (wide) cover.centerY() else r.top + 64f * d
        val cx = if (wide) r.right - 51f * d else r.centerX()
        listOf("prev", "toggle", "next").forEachIndexed { i, action ->
            val bx = cx + (i - 1) * 36f * d
            buttons.add(RectF(bx - 18f * d, cy - 18f * d, bx + 18f * d, cy + 18f * d) to action)
            drawIcon(c, action, bx, cy, color)
        }
    }

    private fun drawIcon(c: Canvas, action: String, x: Float, y: Float, color: Int) {
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = color
        fun triangle(tip: Float, base: Float) {
            c.drawPath(Path().apply {
                moveTo(base, y - 7f * d); lineTo(tip, y); lineTo(base, y + 7f * d); close()
            }, p)
        }
        when {
            action == "prev" -> {
                triangle(x - 5f * d, x + 6f * d)
                c.drawRect(x - 8f * d, y - 7f * d, x - 5f * d, y + 7f * d, p)
            }
            action == "next" -> {
                triangle(x + 5f * d, x - 6f * d)
                c.drawRect(x + 5f * d, y - 7f * d, x + 8f * d, y + 7f * d, p)
            }
            playing -> {
                c.drawRect(x - 6f * d, y - 7f * d, x - 2f * d, y + 7f * d, p)
                c.drawRect(x + 2f * d, y - 7f * d, x + 6f * d, y + 7f * d, p)
            }
            else -> triangle(x + 8f * d, x - 5f * d)
        }
    }

    // ---------- editor ----------

    private var tab = 0
    private var scroll = 0f
    private var maxScroll = 0f
    private val hits = mutableListOf<Pair<RectF, () -> Unit>>()
    private val scrollHits = mutableListOf<Pair<RectF, () -> Unit>>()
    private val viewport = RectF()
    private var startX = 0f
    private var startY = 0f
    private var lastY = 0f
    private var dragged = false
    private var closing = false

    fun openEditor() {
        draft = saved.copy()
        tab = 0
        scroll = 0f
        closing = false
        start()
    }

    private fun preset(index: Int) {
        val w = draft
        when (index) {
            0 -> { w.style = 1; w.font = 0; w.textColor = 0; w.accent = 5; w.tint = 1; w.opacity = 30; w.radius = 32; w.border = 0 }
            1 -> { w.style = 0; w.font = 1; w.textColor = 0; w.accent = 0; w.tint = 0; w.opacity = 30; w.radius = 24; w.border = 1 }
            2 -> { w.style = 0; w.font = 1; w.textColor = 1; w.accent = 0; w.tint = 0; w.opacity = 0; w.radius = 0; w.border = 0 }
            else -> { w.style = 0; w.font = 3; w.textColor = 1; w.accent = 1; w.tint = 4; w.opacity = 100; w.radius = 24; w.border = 0 }
        }
    }

    private fun button(c: Canvas, r: RectF, label: String, active: Boolean, list: MutableList<Pair<RectF, () -> Unit>>, action: () -> Unit) {
        box(c, r, 12f * d, if (active) Color.argb(225, 80, 160, 255) else Color.argb(55, 255, 255, 255))
        text(c, label, r.centerX(), r.centerY() + 4.5f * sd, 12.5f, Color.WHITE, Paint.Align.CENTER, maxWidth = r.width() - 6f * d)
        list.add(RectF(r) to action)
    }

    fun drawEditor(c: Canvas, width: Int, height: Int, top: Float, bottom: Float, side: Float) {
        hits.clear()
        scrollHits.clear()
        val w = draft
        val right = width - side
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = Color.argb(150, 8, 12, 25)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)

        text(c, "‹", side + 6f * d, top + 39f * d, 28f, Color.WHITE)
        text(c, "Pixit WidgetEngine", width / 2f, top + 37f * d, 20f, Color.WHITE, Paint.Align.CENTER)
        hits.add(RectF(0f, top, side + 52f * d, top + 56f * d) to { closing = true })

        val preview = rectFor(w, width.toFloat(), side, top + 60f * d)
        drawWidget(c, preview, w, null)
        if (w.wave && tab == 2) nextFrame()
        val previewAge = android.os.SystemClock.uptimeMillis() - previewStart
        if (previewStart > 0L && previewAge < showTime) {
            drawCharging(c, preview, w, previewAge)
            nextFrame()
        }
        var y = preview.bottom + 10f * d

        button(c, RectF(side, y, right, y + 40f * d), if (enabled) "Widget: ON · tap to disable" else "Widget: OFF · tap to enable", enabled, hits) {
            setOn(!enabled)
        }
        y += 48f * d
        val tabWidth = (right - side) / 3f
        listOf("Style", "Layout", "Content").forEachIndexed { i, label ->
            button(c, RectF(side + i * tabWidth + 3f * d, y, side + (i + 1) * tabWidth - 3f * d, y + 36f * d), label, tab == i, hits) {
                tab = i
                scroll = 0f
            }
        }
        y += 44f * d

        val saveTop = height - bottom - 62f * d
        viewport.set(0f, y, width.toFloat(), saveTop - 8f * d)
        c.save()
        c.clipRect(viewport)
        var row = y - scroll

        fun label(value: String) {
            text(c, value, side + 4f * d, row + 18f * d, 13f, Color.argb(210, 230, 236, 250))
            row += 26f * d
        }
        fun chips(options: List<String>, selected: Int, columns: Int, pickOne: (Int) -> Unit) {
            val cell = (right - side) / columns
            options.forEachIndexed { i, name ->
                val left = side + (i % columns) * cell
                val cellTop = row + (i / columns) * 42f * d
                button(c, RectF(left + 3f * d, cellTop, left + cell - 3f * d, cellTop + 36f * d), name, i == selected, scrollHits) { pickOne(i) }
            }
            row += ((options.size + columns - 1) / columns) * 42f * d + 6f * d
        }
        fun stepper(name: String, value: String, minus: () -> Unit, plus: () -> Unit) {
            text(c, name, side + 4f * d, row + 24f * d, 14f, Color.WHITE)
            button(c, RectF(right - 138f * d, row, right - 98f * d, row + 36f * d), "−", false, scrollHits, minus)
            text(c, value, right - 70f * d, row + 23f * d, 12f, Color.WHITE, Paint.Align.CENTER)
            button(c, RectF(right - 42f * d, row, right - 2f * d, row + 36f * d), "+", false, scrollHits, plus)
            row += 44f * d
        }
        fun toggle(name: String, value: Boolean, flip: () -> Unit) {
            text(c, name, side + 4f * d, row + 24f * d, 14f, Color.WHITE)
            button(c, RectF(right - 70f * d, row, right - 2f * d, row + 36f * d), if (value) "On" else "Off", value, scrollHits, flip)
            row += 44f * d
        }

        when (tab) {
            0 -> {
                label("Presets")
                chips(listOf("Pixel", "iOS Glass", "Minimal", "AMOLED"), -1, 2) { preset(it) }
                label("Clock style")
                chips(listOf("Digital", "Stacked", "Analog"), w.style, 3) { w.style = it }
                toggle("24-hour time", w.hour24) { w.hour24 = !w.hour24 }
                stepper("Clock size", "${w.clockSize.toInt()} sp",
                    { w.clockSize = (w.clockSize - 2f).coerceAtLeast(22f) },
                    { w.clockSize = (w.clockSize + 2f).coerceAtMost(54f) })
                label("Font")
                chips(fontNames, w.font, 3) { w.font = it }
                label("Text colour")
                chips(listOf("Auto", "White", "Dark", "Wallpaper"), w.textColor, 2) { w.textColor = it }
                label("Accent colour")
                chips(listOf("Blue", "Mint", "Coral", "Gold", "Violet", "Wallpaper"), w.accent, 3) { w.accent = it }
                label("Glass tint")
                chips(listOf("Frost", "Blue", "Violet", "Rose", "Black", "Light"), w.tint, 3) { w.tint = it }
                stepper("Opacity", "${w.opacity}%",
                    { w.opacity = (w.opacity - 10).coerceAtLeast(0) },
                    { w.opacity = (w.opacity + 10).coerceAtMost(100) })
                stepper("Corners", "${w.radius} dp",
                    { w.radius = (w.radius - 4).coerceAtLeast(0) },
                    { w.radius = (w.radius + 4).coerceAtMost(40) })
                stepper("Border", "${w.border} dp",
                    { w.border = (w.border - 1).coerceAtLeast(0) },
                    { w.border = (w.border + 1).coerceAtMost(4) })
            }
            1 -> {
                label("Size")
                chips(listOf("4 × 1", "4 × 2", "4 × 3", "2 × 2"), w.size, 4) { w.size = it }
                label(if (w.size == 3) "Alignment and position" else "Alignment")
                chips(listOf("Left", "Centre", "Right"), w.align, 3) { w.align = it }
                label("Order")
                w.order.forEachIndexed { i, block ->
                    text(c, blockNames[block].orEmpty(), side + 4f * d, row + 24f * d, 14f, Color.WHITE)
                    fun move(to: Int) {
                        if (to !in w.order.indices) return
                        val next = w.order.toMutableList()
                        next.add(to, next.removeAt(i))
                        w.order = next
                    }
                    button(c, RectF(right - 90f * d, row, right - 50f * d, row + 36f * d), "▲", false, scrollHits) { move(i - 1) }
                    button(c, RectF(right - 42f * d, row, right - 2f * d, row + 36f * d), "▼", false, scrollHits) { move(i + 1) }
                    row += 44f * d
                }
            }
            else -> {
                toggle("Clock", w.clock) { w.clock = !w.clock }
                toggle("Date", w.date) { w.date = !w.date }
                toggle("Now Playing", w.media) {
                    w.media = !w.media
                    if (w.media && !hasMediaAccess()) openAccessSettings()
                }
                toggle("Connectivity", w.network) { w.network = !w.network }
                toggle("Battery", w.battery) { w.battery = !w.battery }
                toggle("Charging animation", w.charge) {
                    w.charge = !w.charge
                    previewStart = 0L
                }
                chips(listOf("Preview charging"), -1, 1) {
                    previewStart = android.os.SystemClock.uptimeMillis()
                }
                toggle("Music wave", w.wave) { w.wave = !w.wave }
                label("Wave style")
                chips(listOf("Bars", "Line", "Ocean", "Mirror", "Dots", "Ripple"), w.waveStyle, 3) {
                    w.waveStyle = it
                    w.wave = true
                }
            }
        }
        c.restore()
        maxScroll = (row + scroll - viewport.bottom).coerceAtLeast(0f)

        button(c, RectF(side, saveTop, right, saveTop + 50f * d), "Save widget", true, hits) {
            save()
            setOn(true)
            closing = true
        }
    }

    /** Returns false when the editor should close. Unsaved changes are dropped. */
    fun onEditorTouch(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = ev.x
                startY = ev.y
                lastY = ev.y
                dragged = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(ev.y - startY) > 8f * d || abs(ev.x - startX) > 16f * d) dragged = true
                if (dragged && viewport.contains(startX, startY)) {
                    scroll = (scroll - (ev.y - lastY)).coerceIn(0f, maxScroll)
                    redraw()
                }
                lastY = ev.y
            }
            MotionEvent.ACTION_UP -> if (!dragged) {
                val target = hits.lastOrNull { it.first.contains(ev.x, ev.y) }
                    ?: if (viewport.contains(ev.x, ev.y)) scrollHits.lastOrNull { it.first.contains(ev.x, ev.y) } else null
                target?.second?.invoke()
                redraw()
            }
        }
        return !closing
    }
}
