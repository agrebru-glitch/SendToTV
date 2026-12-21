package com.sendtotv.server

import android.graphics.*
import android.os.SystemClock
import java.util.Calendar
import kotlin.math.*
import kotlin.random.Random

/** Studio clock in a 1600 × 900 coordinate system. The hands always follow the TV clock. */
internal class BroadcastClock {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
    private val type = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
        textScaleX = 1.53f
        isFakeBoldText = true
    }
    private val now = Calendar.getInstance()
    private val labels = Array(60) { it.toString().padStart(2, '0') }
    private var face: Bitmap? = null
    private val filter = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val silver = intArrayOf(0xff65789f.toInt(),0xfff9fcff.toInt(),0xffb4c5ec.toInt(),
        0xff91a2c2.toInt(),0xffe6ecff.toInt(),0xff89a4d5.toInt())
    private val line = LinearGradient(-495f,0f,495f,0f,
        intArrayOf(0x00315791,0x8292add9.toInt(),0xcbd1ddf8.toInt(),0x8292add9.toInt(),0x00315791),
        null,Shader.TileMode.CLAMP)
    private val light = RadialGradient(0f,0f,515f,intArrayOf(0x724384ff,0x301861ed,0x00022485),null,Shader.TileMode.CLAMP)
    private val shine = LinearGradient(-130f,0f,130f,0f,intArrayOf(0x00ffffff,0x93f6ffff.toInt(),0x00ffffff),null,Shader.TileMode.CLAMP)
    private val handMetal = LinearGradient(-12f,0f,12f,0f,silver,null,Shader.TileMode.CLAMP)
    private val flare = RadialGradient(0f,0f,28f,0xdeffffff.toInt(),0x006eabff,Shader.TileMode.CLAMP)
    private val dial = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hand = Path()
    private val glyphs = mutableListOf<Path>()

    private fun number(c: Canvas, value: Int, x: Float, y: Float) {
        val label = value.toString()
        val p = Path()
        type.textSize = 116f
        type.getTextPath(label, 0, label.length, 0f, 0f, p)
        val box = RectF()
        p.computeBounds(box,true)
        val w = if (value >= 10) 168f else if (value == 1) 76f else 122f
        val dst = RectF(x-w/2,y-39f,x+w/2,y+39f)
        p.transform(Matrix().apply { setRectToRect(box,dst,Matrix.ScaleToFit.FILL) })
        dial.shader = null
        dial.color = 0x74000b29
        c.save(); c.translate(5f,9f); c.drawPath(p,dial); c.restore()
        dial.style = Paint.Style.STROKE
        dial.strokeWidth = 3.2f
        dial.color = 0xff475e89.toInt()
        c.drawPath(p,dial)
        dial.style = Paint.Style.FILL
        dial.color = Color.WHITE
        dial.shader = LinearGradient(x-w/2,y-30f,x+w/2,y+60f,silver,null,Shader.TileMode.CLAMP)
        c.drawPath(p,dial)
        dial.style = Paint.Style.STROKE
        dial.strokeWidth = 1.3f
        dial.shader = LinearGradient(0f,y-39f,0f,y+39f,0xfffcffff.toInt(),0x66587095,Shader.TileMode.CLAMP)
        c.drawPath(p,dial)
        glyphs += p
    }

    private fun plate(): Bitmap {
        val bitmap = Bitmap.createBitmap(1600,900,Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        c.translate(800f,450f)
        // Fine radial lines, interrupted at the two scales.
        c.save()
        for (i in 0 until 60) {
            val major = i % 5 == 0
            stroke.strokeWidth = if (major) 2.8f else 1.35f
            stroke.shader = LinearGradient(0f,-138f,0f,-324f,
                intArrayOf(0x006faeff,if (major) 0x9edceaff.toInt() else 0x5189bdff,0x006faeff),null,Shader.TileMode.CLAMP)
            c.drawLine(0f,-138f,0f,-324f,stroke)
            c.rotate(6f)
        }
        c.restore()
        stroke.shader = null
        val random = Random(31)
        stroke.style = Paint.Style.STROKE
        for (i in 0..55) {
            val r = 116f + i*4.3f
            stroke.strokeWidth = if (i%7 == 0) 3f else 1f
            stroke.color = 0x185c9ff4
            c.drawArc(-r,-r,r,r,random.nextFloat()*360f,random.nextFloat()*145f,false,stroke)
        }
        stroke.style = Paint.Style.FILL
        for (row in listOf(-1,1)) {
            val y = 247f*row
            val xs = listOf(-427f,-213f,0f,211f,425f)
            val nums = if (row < 0) listOf(10,11,12,1,2) else listOf(8,7,6,5,4)
            nums.forEachIndexed { i,n -> number(c,n,xs[i],y) }
        }
        number(c,9,-426f,0f)
        number(c,3,426f,0f)
        return bitmap
    }

    private fun scale(c: Canvas, seconds: Double, upper: Boolean) {
        val sign = if (upper) -1f else 1f
        c.save()
        c.translate(0f,sign*323f)
        stroke.shader = line
        stroke.alpha = 255
        c.drawRect(-495f,-10f,495f,10f,stroke)
        stroke.shader = null
        val whole = floor(seconds).toInt()
        val part = seconds - whole
        type.textSize = 19f
        for (i in -55..55) {
            val x = ((i - part*10)*8.45).toFloat()
            val strength = (1f - (abs(x) / 477f).pow(2)).coerceAtLeast(0f)
            stroke.color = 0xff101e3b.toInt()
            stroke.alpha = (135*strength).toInt()
            stroke.strokeWidth = 1.4f
            c.drawLine(x,-8f,x,8f,stroke)
            if (i%10 != 0) continue
            val tick = (whole + i/10 + 60)%60
            val major = tick%5 == 0
            stroke.strokeWidth = if (major) 4f else 2f
            stroke.color = 0xffd0e0fc.toInt()
            stroke.alpha = (215*strength).toInt()
            c.drawLine(x,11*sign,x,sign*(if (major) 41f else 30f),stroke)
            if (major && abs(x)>54) {
                type.color = stroke.color
                c.drawText(labels[tick],x,sign*54f+7f,type)
            }
        }
        c.translate(0f,sign*50f)
        stroke.color = 0xff0a1942.toInt()
        c.drawRoundRect(-49f,-24f,49f,24f,4f,4f,stroke)
        stroke.color = 0x6683a3dd
        c.drawRect(-47f,-22f,47f,-1f,stroke)
        type.color = 0xffedf2ff.toInt()
        type.textSize = 39f
        c.drawText(labels[if (upper) whole % 60 else ceil(seconds).toInt() % 60],0f,14f,type)
        c.restore()
    }

    private fun pointer(c: Canvas, angle: Float, length: Float, width: Float) {
        c.save()
        c.rotate(angle)
        hand.rewind()
        hand.moveTo(-width,32f); hand.lineTo(-width*.55f,-length)
        hand.lineTo(width*.55f,-length); hand.lineTo(width,32f); hand.close()
        stroke.shader = null
        stroke.color = 0x84000626.toInt()
        c.save(); c.translate(4f,5f); c.drawPath(hand,stroke); c.restore()
        stroke.color = Color.WHITE
        stroke.shader = handMetal
        c.drawPath(hand,stroke)
        stroke.shader = null
        c.restore()
    }

    fun draw(c: Canvas, width: Float, height: Float) {
        val t = (SystemClock.uptimeMillis()%120000L)/120000f * 2f * PI.toFloat()
        now.timeInMillis = System.currentTimeMillis()
        val sec = now.get(Calendar.SECOND) + now.get(Calendar.MILLISECOND)/1000.0
        val minute = now.get(Calendar.MINUTE) + sec.toFloat()/60f
        val hour = now.get(Calendar.HOUR) + minute/60f
        val panel = face ?: plate().also { face = it }
        c.drawColor(0xff01051b.toInt())
        c.save()
        c.translate(width/2f, height/2f)
        val factor = min(width/1180f, height/900f)
        c.scale(factor,factor)
        val drift = 5f*sin(t)
        c.translate(drift, 4f*cos(2*t))
        stroke.shader = light
        stroke.alpha = 255
        for (i in 0..2) {
            val phase = 2*t + i*2.0944f
            c.save()
            c.translate(510f*cos(phase),350f*sin(phase))
            c.scale(1.25f,1f)
            c.drawCircle(0f,0f,515f,stroke)
            c.restore()
        }
        c.drawBitmap(panel,-800f,-450f,filter)
        val glint = 760f*sin(3*t)
        for (glyph in glyphs) {
            c.save()
            c.clipPath(glyph)
            c.translate(glint,0f)
            stroke.shader = shine
            c.drawRect(-130f,-320f,130f,320f,stroke)
            c.restore()
        }
        scale(c,sec,true)
        scale(c,(60-sec)%60,false)
        pointer(c,hour*30f,165f,10.5f)
        pointer(c,minute*6f,220f,6f)
        c.save()
        c.rotate((sec*6).toFloat())
        stroke.color = 0xffc7e0ff.toInt()
        stroke.strokeWidth = 2.5f
        c.drawLine(0f,44f,0f,-286f,stroke)
        c.translate(0f,-286f)
        stroke.shader = flare
        c.drawCircle(0f,0f,28f,stroke)
        c.restore()
        stroke.shader = handMetal
        c.drawCircle(0f,0f,12f,stroke)
        stroke.shader = null
        stroke.color = 0xff293a57.toInt()
        c.drawCircle(0f,0f,4.5f,stroke)
        c.restore()
    }
}
