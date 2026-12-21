package com.sendtotv.server

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

/** Owned by a menu activity. Screen readers, media activities and system dialogs keep their own focus. */
class IdleScreen(private val host: ThemedActivity, private val ambient: (Boolean) -> Unit) {
    private val decor get() = host.window.decorView as ViewGroup
    private var overlay: SaverView? = null
    private var swallowedKey = -1
    private var swallowingTouch = false
    private var resumed = false
    private val idle = Runnable { show() }

    fun resume() {
        resumed = true
        reset()
    }

    fun pause() {
        resumed = false
        swallowedKey = -1
        swallowingTouch = false
        reset()
    }

    fun reset() {
        decor.removeCallbacks(idle)
        overlay?.let {
            decor.removeView(it)
            overlay = null
            active = false
            if (resumed) ambient(true)
        }
        if (!resumed) return
        val enabled = Prefs.saver != "off"
        if (enabled && host.hasWindowFocus()) decor.postDelayed(idle, Prefs.idleMinutes * 60_000L)
    }

    fun show() {
        if (!resumed || !host.hasWindowFocus() || overlay != null || Prefs.saver == "off") return
        decor.removeCallbacks(idle)
        ambient(false)
        val view = SaverView(host)
        view.elevation = 160f
        view.alpha = if (Anim.on) 0f else 1f
        overlay = view
        decor.addView(view, ViewGroup.LayoutParams(-1, -1))
        active = true
        if (Anim.on) view.animate().alpha(1f).setDuration(450).start()
    }

    fun key(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            swallowedKey = if (overlay != null) event.keyCode else -1
        }
        val handled = event.keyCode == swallowedKey
        if (event.action == KeyEvent.ACTION_UP) swallowedKey = -1
        reset()
        return handled
    }

    fun touch(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) swallowingTouch = overlay != null
        reset()
        return swallowingTouch
    }

    companion object {
        @Volatile var active = false
            private set
    }
}

private class SaverView(context: Context) : View(context) {
    private val broadcast = if (Prefs.saver == "time") BroadcastClock() else null
    private val started = SystemClock.uptimeMillis()
    private val locale = Locale.forLanguageTag(Prefs.languageCode)
    private val now = Date()
    private val clock = SimpleDateFormat(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a", locale)
    private val date = SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale)
    private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
        color = Color.rgb(201, 212, 228)
    }
    private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = Color.rgb(133, 153, 183)
        letterSpacing = 0.045f
    }
    private val dvd = if (Prefs.saver == "dvd") DvdScene(
        BitmapFactory.decodeResource(resources, R.drawable.dvd_video,
            BitmapFactory.Options().apply { inSampleSize = 2 })
    ) else null
    private val filter = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destination = RectF()
    private var clockLayer: Bitmap? = null
    private var lastMinute = -1L
    private var lastHeight = 0f

    init { setBackgroundColor(Color.BLACK) }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val elapsed = SystemClock.uptimeMillis() - started
        when {
            broadcast != null -> broadcast.draw(canvas, w, h)
            dvd != null -> dvd.draw(canvas, w, h, elapsed)
            else -> drawClock(canvas, w, h, elapsed / 1000.0)
        }
        postInvalidateOnAnimation()
    }

    private fun drawClock(canvas: Canvas, w: Float, h: Float, seconds: Double) {
        // Draw the glyphs once per minute, then translate the whole layer at subpixel precision.
        val wallTime = System.currentTimeMillis()
        if (lastMinute != wallTime / 60_000L || lastHeight != h) {
            lastMinute = wallTime / 60_000L
            lastHeight = h
            now.time = wallTime
            val label = clock.format(now)
            val day = date.format(now).replaceFirstChar { it.titlecase(locale) }
            timePaint.textSize = h * 0.156f
            datePaint.textSize = h * 0.033f
            val width = ceil(max(timePaint.measureText(label), datePaint.measureText(day)) + 12).toInt()
            val height = ceil(h * .29f).toInt()
            val layer = clockLayer?.takeIf { it.width == width && it.height == height }
                ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { clockLayer = it }
            layer.eraseColor(Color.TRANSPARENT)
            val buffer = Canvas(layer)
            buffer.drawText(label, width/2f, h * 0.17f, timePaint)
            buffer.drawText(day, width/2f, h * 0.245f, datePaint)
        }
        val bitmap = clockLayer ?: return
        val half = bitmap.width / 2f
        val x = w/2 + max(0f, w * .42f - half) * sin(seconds / 153).toFloat() - half
        val y = h * (.33f + .27f * sin(seconds / 111).toFloat())
        destination.set(x, y, x + bitmap.width, y + bitmap.height)
        // One soft 32-second cycle, 80–94% opacity. Never changes the panel brightness.
        filter.alpha = (222 + 18 * cos(2 * PI * seconds / 32)).roundToInt()
        canvas.drawBitmap(bitmap, null, destination, filter)
    }
}
