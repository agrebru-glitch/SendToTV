package com.sendtotv.server

import android.graphics.*
import kotlin.math.*

internal class DvdScene(private val logo: Bitmap) {
    // Transparent padding in the supplied square PNG is excluded from collision bounds.
    private val source = Rect(0, 223, 800, 577)
    private val dest = RectF()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val pixel = Paint()
    private val colors = intArrayOf(0xfffc2994.toInt(), 0xffffdf17.toInt(), 0xff2362ff.toInt(),
        0xff50eabd.toInt(), 0xffff6539.toInt(), 0xffae6bff.toInt(), 0xff2bdcff.toInt())
    private val palette = colors.map { PorterDuffColorFilter(it, PorterDuff.Mode.SRC_IN) }
    private val cycle = DvdCycle(Prefs.idleMinutes)
    private val rally = DvdRally()
    private var snake: DvdSnake? = null

    private fun stamp(c: Canvas, x: Float, y: Float, width: Float, color: Int) {
        val height = width * source.height() / source.width()
        dest.set(x - width/2, y - height/2, x + width/2, y + height/2)
        ink.colorFilter = palette[color % palette.size]
        c.drawBitmap(logo, source, dest, ink)
    }

    fun draw(c: Canvas, w: Float, h: Float, elapsed: Long) {
        val phase = cycle.localTime(elapsed)
        val scene = cycle.scene(elapsed)
        if (phase < 1400L && elapsed >= cycle.interval) {
            val t = phase / 1400f
            val mix = t * t * (3f - 2f * t)
            // Keep both timelines moving during the dissolve. No timers or screenshots.
            layer(c, w, h, (scene + 2) % 3, cycle.interval + phase, 1f - mix, 1f - .075f * mix)
            layer(c, w, h, scene, phase, mix, .94f + .06f * mix)
        } else {
            if (scene != 1) snake = null
            render(c, w, h, scene, phase)
        }
    }

    private fun layer(c: Canvas, w: Float, h: Float, scene: Int, phase: Long, alpha: Float, zoom: Float) {
        if (alpha <= 0f) return
        val save = c.saveLayerAlpha(0f, 0f, w, h, (255f * alpha).roundToInt())
        c.scale(zoom, zoom, w / 2, h / 2)
        render(c, w, h, scene, phase)
        c.restoreToCount(save)
    }

    private fun render(c: Canvas, w: Float, h: Float, scene: Int, phase: Long) {
        when (scene) {
            1 -> {
                val model = snake ?: DvdSnake(System.nanoTime().toInt()).also { snake = it }
                drawSnake(c, model, phase, w, h)
                return
            }
            2 -> {
                drawRally(c, w, h, phase)
                return
            }
        }
        val lw = min(w * 0.245f, h * 0.51f)
        val lh = lw * source.height() / source.width()
        val maxX = w - lw
        val maxY = h - lh
        // Reflections use elapsed time. Dropped frames do not change speed or cause overshoot.
        val distance = h * 0.135 * phase / 1000.0
        val dx = (maxX * 0.15 + distance) / maxX
        val dy = (maxY * 0.30 + distance) / maxY
        fun reflect(t: Double) = (1.0 - abs(t % 2 - 1.0)).toFloat()
        stamp(c, maxX * reflect(dx) + lw/2, maxY * reflect(dy) + lh/2, lw, dx.toInt() + dy.toInt())
    }

    private fun drawRally(c: Canvas, w: Float, h: Float, ms: Long) {
        rally.update(ms)
        val margin = w * .033f
        val thickness = w * .013f
        val half = h * .105f
        val lw = min(w * .106f, h * .21f)
        val lh = lw * source.height() / source.width()
        val inset = margin + thickness + lw / 2
        val x = inset + rally.x * (w - inset * 2)
        val y = lh / 2 + rally.y * (h - lh)

        // Both paddles use the same palette index as the logo on every frame.
        pixel.color = 0xff232831.toInt()
        val pitch = h / 20
        val drift = (ms % 6000L) / 6000f
        for (i in -1..19) {
            val top = pitch * (i + drift)
            c.drawRect(w * .498f, top, w * .502f, top + pitch * .48f, pixel)
        }
        for (side in 0..1) {
            val isLeft = side == 0
            val pos = if (isLeft) rally.left else rally.right
            val mid = (lh / 2 + pos * (h - lh)).coerceIn(half, h - half)
            val barX = if (isLeft) margin else w - margin - thickness
            pixel.color = colors[rally.hits % colors.size]
            c.drawRect(barX, mid-half, barX+thickness, mid+half, pixel)
        }
        stamp(c, x, y, lw, rally.hits)
    }

    private fun drawSnake(c: Canvas, model: DvdSnake, ms: Long, w: Float, h: Float) {
        // Each cell is a 16 × 16 pixel tile. Snap to whole sprite pixels for the arcade look.
        val unit = min(w / (DvdSnake.COLS + 2), h / (DvdSnake.ROWS + 2))
        val t = (model.advance(ms) * 16).toInt()
        val color = colors[model.eaten % colors.size]
        c.save()
        c.translate((w - (DvdSnake.COLS - 1) * unit) / 2, (h - (DvdSnake.ROWS - 1) * unit) / 2)
        c.scale(unit / 16f, unit / 16f)
        for (i in model.logos.indices) {
            val p = model.logos[i]
            stamp(c, DvdSnake.x(p) * 16f, DvdSnake.y(p) * 16f, 53f, model.eaten + i + 1)
        }
        val age = ms - model.biteTime
        if (age in 0L..385L) {
            val x = DvdSnake.x(model.biteCell) * 16f
            val y = DvdSnake.y(model.biteCell) * 16f
            for (i in 0..7) {
                val r = 9f + age / 22f
                val dx = (r * cos(PI * i / 4)).roundToInt()
                val dy = (r * sin(PI * i / 4)).roundToInt()
                pixel.color = if (i % 2 == 0) color else Color.WHITE
                val size = if (age < 230) 3f else 1f
                c.drawRect(x+dx, y+dy, x+dx+size, y+dy+size, pixel)
            }
        }
        for (i in model.length - 1 downTo 0) {
            val p = model.body[i]
            val n = if (i == 0) model.next else model.body[i - 1]
            val x = (16 - t) * DvdSnake.x(p) + t * DvdSnake.x(n)
            val y = (16 - t) * DvdSnake.y(p) + t * DvdSnake.y(n)
            c.save()
            c.translate(x.toFloat(), y.toFloat())
            pixel.color = color
            if (i == 0) {
                c.rotate(when (n - p) { 1 -> 0f; -1 -> 180f; DvdSnake.COLS -> 90f; else -> -90f })
                head(c, ms, age)
            } else {
                val r = if (i == model.length - 1) 5f else 7f
                c.drawRect(-r, -r+1, r, r-1, pixel)
                c.drawRect(-r+1, -r, r-1, r, pixel)
                pixel.color = 0x48000000
                c.drawRect(-r+1, r-3, r-1, r, pixel)
                pixel.color = 0x75ffffff
                c.drawRect(-r+2, -r+1, r-2, -r+3, pixel)
            }
            c.restore()
        }
        c.restore()
    }

    private fun head(c: Canvas, ms: Long, age: Long) {
        c.drawRect(-8f, -7f, 9f, 7f, pixel)
        c.drawRect(-6f, -9f, 7f, 9f, pixel)
        for (y in -5..5 step 10) {
            pixel.color = Color.WHITE
            c.drawRect(-1f, y-2f, 5f, y+2f, pixel)
            pixel.color = Color.BLACK
            c.drawRect(2f, y-2f, 5f, y+1f, pixel)
        }
        if (age < 230L) {
            pixel.color = Color.BLACK
            c.drawRect(4f, -2f, 9f, 2f, pixel)
        } else if (ms % 1200 < 420) {
            pixel.color = 0xffff4466.toInt()
            c.drawRect(9f, -1f, 14f, 1f, pixel)
            c.drawRect(14f, -3f, 16f, -1f, pixel)
            c.drawRect(14f, 1f, 16f, 3f, pixel)
        }
    }
}
