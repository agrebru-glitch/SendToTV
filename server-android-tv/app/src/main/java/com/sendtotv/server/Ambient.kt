package com.sendtotv.server

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin

/**
 * Фон меню с медленно «плывущими» мягкими градиентами в цветах темы.
 * Защита от выгорания пикселей (OLED, плазма, часть LCD): статичных ярких областей нет,
 * подсветка постоянно и незаметно смещается (полный цикл 8 минут).
 * При выключенных анимациях градиент стоит на месте, но сдвиг интерфейса ([PixelShift]) работает.
 */
class AmbientDrawable(context: Context) : Drawable(), Animatable {

    private val base = Themes.color(context, R.attr.stvBg)
    private val c1 = Themes.color(context, R.attr.stvAccent)
    private val c2 = Themes.color(context, R.attr.stvAccent2)
    private val p1 = Paint(Paint.ANTI_ALIAS_FLAG)
    private val p2 = Paint(Paint.ANTI_ALIAS_FLAG)
    private var t = 0f
    private var lastFrame = 0L
    private val layer = android.graphics.Bitmap.createBitmap(320, 180, android.graphics.Bitmap.Config.ARGB_8888)
    private val buffer = Canvas(layer)
    private val filter = Paint(Paint.FILTER_BITMAP_FLAG)
    private var rendered = Float.NaN
    private val anim = ValueAnimator.ofFloat(0f, (4 * Math.PI).toFloat()).apply {
        duration = 480_000  // Все три траектории замыкаются только через 4π.
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastFrame >= 100) { lastFrame = now; t = it.animatedValue as Float; invalidateSelf() }
        }
    }

    private fun alpha(color: Int, a: Int) = (color and 0x00FFFFFF) or (a shl 24)

    override fun draw(canvas: Canvas) {
        // The soft background does not need three full-resolution gradients on every focus frame.
        if (rendered != t) {
            paintBackground(buffer)
            rendered = t
        }
        canvas.drawBitmap(layer, null, bounds, filter)
    }

    private fun paintBackground(canvas: Canvas) {
        val w = layer.width.toFloat(); val h = layer.height.toFloat()
        canvas.drawColor(base)
        // Три мягких пятна плывут по всему экрану по фигурам Лиссажу с разными периодами —
        // траектории не повторяются в одном месте, движение похоже на медленный дрейф.
        blob(canvas, p1, c1, 0x22, w * (0.5f + 0.42f * sin(t)), h * (0.5f + 0.45f * sin(t * 2f + 0.6f)), w * 0.50f)
        blob(canvas, p2, c2, 0x1A, w * (0.5f + 0.40f * cos(t * 1.5f + 1.3f)), h * (0.5f + 0.42f * sin(t + 2.1f)), w * 0.42f)
        blob(canvas, p3, c1, 0x12, w * (0.5f + 0.45f * sin(t * 0.5f + 3.0f)), h * (0.5f + 0.40f * cos(t * 1.5f)), w * 0.36f)
    }

    private val p3 = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun blob(canvas: Canvas, p: Paint, c: Int, a: Int, x: Float, y: Float, r: Float) {
        if (p.shader == null) p.shader = RadialGradient(0f, 0f, r, alpha(c, a), alpha(c, 0), Shader.TileMode.CLAMP)
        canvas.save()
        canvas.translate(x, y)
        canvas.drawCircle(0f, 0f, r, p)
        canvas.restore()
    }

    override fun start() { if (Anim.on && !anim.isStarted) anim.start() }
    override fun stop() { anim.cancel() }
    override fun isRunning() = anim.isRunning
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
}

/**
 * Микросдвиг статичных элементов (меню, заголовки) на ±3 px раз в 2 минуты —
 * классический приём против выжигания: ни один пиксель не светит одним цветом часами.
 */
class PixelShift(private val views: List<View>) {
    private val handler = Handler(Looper.getMainLooper())
    private var step = 0
    private val offsets = listOf(0 to 0, 3 to 1, 1 to 3, -2 to 2, -3 to -1, -1 to -3, 2 to -2)

    private val tick = object : Runnable {
        override fun run() {
            step = (step + 1) % offsets.size
            val (dx, dy) = offsets[step]
            views.forEach { v ->
                if (Anim.on) v.animate().translationX(dx.toFloat()).translationY(dy.toFloat())
                    .setDuration(3000).setInterpolator(AccelerateDecelerateInterpolator()).start()
                else { v.translationX = dx.toFloat(); v.translationY = dy.toFloat() }
            }
            handler.postDelayed(this, 120_000)
        }
    }

    fun start() { handler.removeCallbacks(tick); handler.postDelayed(tick, 120_000) }
    fun stop() { handler.removeCallbacks(tick) }
}
