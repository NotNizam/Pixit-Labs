package com.pixitse.launcher

import android.content.Context
import android.graphics.*
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.Toast
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** Photo widgets. The chosen picture is copied into the app, so no gallery permission is needed. */
class PhotoFrames(private val view: View) {
    companion object { const val PKG = "pixit.photo" }

    private val context: Context = view.context
    private val d = view.resources.displayMetrics.density
    private val sd = view.resources.displayMetrics.scaledDensity
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val folder = File(context.filesDir, "photos")
    private val cache = HashMap<String, Bitmap?>()

    private fun bitmap(name: String): Bitmap? {
        if (name.isEmpty()) return null
        if (!cache.containsKey(name)) cache[name] = BitmapFactory.decodeFile(File(folder, name).path)
        return cache[name]
    }

    fun draw(c: Canvas, name: String, card: RectF, radius: Float, alpha: Int) {
        val rad = min(radius, min(card.width(), card.height()) / 2f)
        val picture = bitmap(name)
        p.shader = null
        p.style = Paint.Style.FILL
        if (picture != null) {
            val save = c.save()
            c.clipPath(Path().apply { addRoundRect(card, rad, rad, Path.Direction.CW) })
            // Centre crop: fill the frame without stretching.
            val scale = max(card.width() / picture.width, card.height() / picture.height)
            val w = picture.width * scale
            val h = picture.height * scale
            p.color = Color.WHITE
            p.alpha = alpha
            c.drawBitmap(picture, null, RectF(card.centerX() - w / 2f, card.centerY() - h / 2f,
                card.centerX() + w / 2f, card.centerY() + h / 2f), p)
            c.restoreToCount(save)
        } else {
            p.color = Color.argb(70 * alpha / 255, 255, 255, 255)
            c.drawRoundRect(card, rad, rad, p)
            p.color = Color.argb(alpha, 255, 255, 255)
            p.strokeWidth = 2.5f * d
            p.strokeCap = Paint.Cap.ROUND
            val cx = card.centerX()
            val cy = card.centerY() - 8f * d
            c.drawLine(cx - 10f * d, cy, cx + 10f * d, cy, p)
            c.drawLine(cx, cy - 10f * d, cx, cy + 10f * d, p)
            p.strokeCap = Paint.Cap.BUTT
            p.textAlign = Paint.Align.CENTER
            p.textSize = 11f * sd
            if (card.height() > 70f * d) c.drawText("Add photo", cx, cy + 28f * d, p)
        }
        p.style = Paint.Style.STROKE
        p.strokeWidth = d
        p.color = Color.argb(90 * alpha / 255, 255, 255, 255)
        c.drawRoundRect(card, rad, rad, p)
        p.style = Paint.Style.FILL
    }

    private fun decode(uri: Uri): Bitmap {
        val limit = 1080
        if (Build.VERSION.SDK_INT >= 28) {
            // ImageDecoder also applies the camera's rotation.
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = max(info.size.width, info.size.height)
                if (longest > limit) decoder.setTargetSize(
                    max(1, info.size.width * limit / longest), max(1, info.size.height * limit / longest))
            }
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        var sample = 1
        while (max(options.outWidth, options.outHeight) / sample > limit) sample *= 2
        options.inJustDecodeBounds = false
        options.inSampleSize = sample
        return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: error("Unreadable picture")
    }

    /** Copies the picture in the background, then reports the new file name. */
    fun copyIn(uri: Uri, done: (String) -> Unit) {
        Thread {
            val name = "photo_${System.currentTimeMillis()}.jpg"
            val ok = runCatching {
                folder.mkdirs()
                val picture = decode(uri)
                File(folder, name).outputStream().use { check(picture.compress(Bitmap.CompressFormat.JPEG, 92, it)) }
            }.isSuccess
            view.post {
                if (ok) done(name)
                else Toast.makeText(context, "Couldn't open that picture", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    fun delete(name: String) {
        if (name.isEmpty()) return
        cache.remove(name)
        File(folder, name).delete()
    }
}
