package com.sendtotv.server

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin

/** One interval per scene. A new preview always starts with the classic logo. */
internal class DvdCycle(minutes: Int) {
    val interval = minutes.coerceIn(1, 30) * 60_000L
    fun scene(elapsed: Long): Int = (elapsed / interval % 3).toInt()
    fun localTime(elapsed: Long): Long = elapsed % interval
}

/** Normalized travel between paddle faces. Both paddles anticipate the next contact. */
internal class DvdRally {
    companion object { const val CROSS_MS = 3200L }
    var x = 0f
        private set
    var y = 0f
        private set
    var left = 0f
        private set
    var right = 0f
        private set
    var hits = 0
        private set

    private fun reflect(t: Double): Float = (1 - abs((t % 2 + 2) % 2 - 1)).toFloat()
    private fun height(t: Double) = 0.21 + t * 0.85355339

    private fun paddle(t: Double, side: Int): Float {
        // After hitting, glide back towards centre, then intercept the next approach.
        val elapsed = (t + side) % 2
        val last = t - elapsed
        val a = reflect(height(last))
        val b = reflect(height(last + 2))
        val standby = .5f + .14f * sin(last * 1.16).toFloat()
        val returning = elapsed < 1
        val f = (if (returning) elapsed else (elapsed - 1) / .95).coerceIn(0.0, 1.0)
        val mix = (f * f * (3 - 2 * f)).toFloat()
        return if (returning) a + (standby - a) * mix else standby + (b - standby) * mix
    }

    fun update(ms: Long) {
        val t = ms.toDouble() / CROSS_MS + .5
        val leg = floor(t).toInt()
        x = reflect(t)
        y = reflect(height(t))
        left = paddle(t, 0)
        right = paddle(t, 1)
        hits = leg + floor(height(t)).toInt()
    }
}
