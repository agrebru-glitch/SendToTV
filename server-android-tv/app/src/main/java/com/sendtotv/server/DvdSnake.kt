package com.sendtotv.server

import kotlin.math.abs
import kotlin.random.Random

/** Fixed-step simulation. Coordinates refer to cell centres, so the sprites never leave the screen. */
internal class DvdSnake(seed: Int) {
    companion object {
        const val COLS = 41
        const val ROWS = 23
        const val STEP_MS = 180L
        private const val CAPACITY = 24
        private const val SIZE = COLS * ROWS
        fun x(cell: Int) = cell % COLS
        fun y(cell: Int) = cell / COLS
    }

    private val random = Random(seed)
    val body = IntArray(CAPACITY + 1) { 11 * COLS + 9 - it }
    val logos = IntArray(5) { -1 }
    var length = 8
        private set
    var eaten = 0
        private set
    var biteCell = -1
        private set
    var biteTime = -1000L
        private set
    private var stepTime = 0L
    private val queue = IntArray(SIZE)
    private val first = IntArray(SIZE)
    private val directions = intArrayOf(1, -1, COLS, -COLS)
    var next = body[0] + 1
        private set

    init {
        for (i in logos.indices) spawn(i)
    }

    private fun near(a: Int, b: Int, dx: Int, dy: Int): Boolean =
        abs(x(a) - x(b)) <= dx && abs(y(a) - y(b)) <= dy

    private fun spawn(index: Int) {
        val start = random.nextInt(SIZE)
        for (i in 0 until SIZE) {
            val p = (start + i) % SIZE
            if (x(p) !in 2 until COLS - 2 || y(p) !in 1 until ROWS - 1) continue
            if (logos.any { it >= 0 && near(p, it, 6, 3) }) continue
            if ((0 until length).any { near(p, body[it], 4, 2) }) continue
            logos[index] = p
            return
        }
    }

    // Route to the closest logo around the tail. Prefer a straight path when lengths tie.
    private fun route(): Int {
        first.fill(-1)
        for (i in 0 until length - 1) first[body[i]] = -2
        val current = body[0]
        queue[0] = current
        var end = 1
        var start = 0
        val forward = current - body[1]
        val priority = directions.indexOf(forward).coerceAtLeast(0)
        while (start < end) {
            val p = queue[start++]
            if (p != current && logos.any { near(p, it, 1, 0) }) return first[p]
            for (i in directions.indices) {
                val n = p + directions[(i + priority) % directions.size]
                if (n !in 0 until SIZE || first[n] != -1 || abs(x(n) - x(p)) > 1) continue
                first[n] = if (p == current) n else first[p]
                queue[end++] = n
            }
        }
        // Uncoil if the growing body has temporarily fenced off all targets.
        if (end > 1) return queue[1]
        length = 2
        return route()
    }

    fun advance(ms: Long): Float {
        while (stepTime + STEP_MS <= ms) {
            stepTime += STEP_MS
            val hit = logos.indexOfFirst { near(next, it, 1, 0) }
            body.copyInto(body, 1, 0, length)
            body[0] = next
            if (hit >= 0) {
                biteCell = logos[hit]
                biteTime = stepTime
                eaten++
                if (length < CAPACITY) length++
                spawn(hit)
            }
            next = route()
        }
        return (ms - stepTime).toFloat() / STEP_MS
    }
}
