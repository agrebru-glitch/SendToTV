package com.sendtotv.server

import kotlin.math.abs

/** Portable Kotlin/JVM regression test. Exercises 24 production-length phases without sleeping. */
fun main() {
    for (minutes in 1..30) {
        val cycle = DvdCycle(minutes)
        val span = minutes * 60_000L
        for (i in 0..5) {
            check(cycle.scene(i * span) == i % 3)
            check(cycle.scene((i + 1) * span - 1) == i % 3)
            check(cycle.localTime(i * span) == 0L)
            check(cycle.localTime((i + 1) * span - 1) == span - 1)
        }
    }
    val rally = DvdRally()
    for (hit in 1..680) {
        val time = DvdRally.CROSS_MS * hit - DvdRally.CROSS_MS/2
        rally.update(time - 1)
        val before = rally.hits
        rally.update(time)
        check(rally.x == (hit % 2).toFloat())
        check(abs((if (hit % 2 == 1) rally.right else rally.left) - rally.y) < .001f)
        check(rally.hits > before)
    }
    println("All 30 delays and 680 consecutive paddle contacts OK")
    var total = 0
    var longest = 0L
    var resets = 0
    repeat(24) { seed ->
        val model = DvdSnake(seed)
        val prev = IntArray(model.logos.size)
        val used = BooleanArray(DvdSnake.COLS * DvdSnake.ROWS)
        for (elapsed in 0L until DvdCycle(10).interval step DvdSnake.STEP_MS) {
            val before = model.eaten
            val length = model.length
            model.logos.copyInto(prev)
            val fraction = model.advance(elapsed)
            check(fraction in 0f..1f)
            if (model.length < length) resets++
            used.fill(false)
            for (i in 0 until model.length) {
                val p = model.body[i]
                check(!used[p])
                used[p] = true
                val q = if (i == 0) model.next else model.body[i - 1]
                check(abs(DvdSnake.x(p) - DvdSnake.x(q)) + abs(DvdSnake.y(p) - DvdSnake.y(q)) == 1)
            }
            check(model.logos.all { it in used.indices && !used[it] })
            val replaced = prev.indices.count { prev[it] != model.logos[it] }
            check(replaced == model.eaten - before && replaced <= 1)
            if (replaced == 1) check(model.biteCell in prev && model.biteTime == elapsed)
            longest = maxOf(longest, elapsed - model.biteTime)
        }
        check(model.eaten > 100)
        total += model.eaten
    }
    check(longest < 20_000)
    println("24 full snake phases, $total bites. Longest gap $longest ms. Shortened tails $resets.")
}
