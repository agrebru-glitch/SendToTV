package com.sendtotv.server.browser

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/**
 * Рисует указатель мыши поверх браузера. Положение задаёт [BrowserActivity];
 * сам View не перехватывает ни касания, ни фокус.
 */
class CursorView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var cx = 0f; private set
    var cy = 0f; private set
    var clicking = false
        set(v) { field = v; invalidate() }

    private val d = resources.displayMetrics.density
    private val arrow = Path().apply {
        // классическая стрелка, острие в (0,0)
        moveTo(0f, 0f); lineTo(0f, 17f * d); lineTo(4.2f * d, 13f * d); lineTo(7.2f * d, 19.5f * d)
        lineTo(10f * d, 18.3f * d); lineTo(7.1f * d, 12f * d); lineTo(12.6f * d, 12f * d); close()
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 1.4f * d; strokeJoin = Paint.Join.ROUND
    }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000; style = Paint.Style.FILL }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (com.sendtotv.server.Themes.color(context, com.sendtotv.server.R.attr.stvAccent) and 0x00FFFFFF) or 0x88000000.toInt()
        style = Paint.Style.FILL
    }

    init {
        isFocusable = false
        isClickable = false
    }

    fun moveTo(x: Float, y: Float) {
        cx = x.coerceIn(0f, (width - 1).toFloat().coerceAtLeast(0f))
        cy = y.coerceIn(0f, (height - 1).toFloat().coerceAtLeast(0f))
        invalidate()
    }

    fun center() { moveTo(width / 2f, height / 2f) }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw == 0) center() else moveTo(cx, cy)
    }

    override fun onDraw(canvas: Canvas) {
        if (visibility != VISIBLE) return
        if (clicking) canvas.drawCircle(cx, cy, 14f * d, ring)
        canvas.save()
        canvas.translate(cx + 1.5f * d, cy + 2f * d)
        canvas.drawPath(arrow, shadow)
        canvas.restore()
        canvas.save()
        canvas.translate(cx, cy)
        canvas.drawPath(arrow, fill)
        canvas.drawPath(arrow, stroke)
        canvas.restore()
    }
}
