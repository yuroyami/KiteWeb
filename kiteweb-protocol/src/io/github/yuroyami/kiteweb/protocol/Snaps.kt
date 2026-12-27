package io.github.yuroyami.kiteweb.protocol

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import kotlin.math.abs

/**
 * Where a scroll may come to rest on one axis (`scroll-snap-type`). A list has 1 for `mandatory` or 0 for `proximity`, and then four
 * numbers for each thing that can rest: where it begins and ends, measured from the start of the box when nothing is scrolled, whether no scroll may pass
 * it, and the place at which it is aligned. Something larger than the box can also rest anywhere inside of itself, where nothing else is in view.
 * The page and the view choose in the same way.
 */
@InternalKiteWebApi
public object Snaps {
    /**
     * The place for a scroll that would end at [target], or null when it may stay there. [port] is the size of the box. A scroll with a
     * [direction] of 1 or -1 began at [start] and does not go back when there is a place ahead.
     */
    public fun choose(list: FloatArray, port: Float, target: Float, start: Float, direction: Int): Float? {
        if (list.size < 5) return null
        val count = (list.size - 1) / 4
        fun from(i: Int) = list[1 + i * 4]
        fun to(i: Int) = list[2 + i * 4]
        fun at(i: Int) = list[4 + i * 4]
        fun best(way: Int): Float {
            var best = Float.NaN
            fun near(p: Float, wins: Boolean = false) { if ((way == 0 || (p - start) * way > 0.5f) && (best.isNaN() || abs(p - target) < abs(best - target) || wins && abs(p - target) == abs(best - target))) best = p }
            for (i in 0 until count) near(at(i))
            for (i in 0 until count) if (to(i) - from(i) > port + 0.5f) {
                // What is free inside of it, after all that would be in view with it.
                val free = ArrayList<FloatArray>(); free.add(floatArrayOf(from(i), to(i) - port))
                for (j in 0 until count) if (j != i && !(from(j) <= from(i) && to(j) >= to(i))) for (f in free.toList()) {
                    val a = from(j) - port; val b = to(j)
                    if (a >= f[1] || b <= f[0]) continue
                    free.remove(f); if (a >= f[0]) free.add(floatArrayOf(f[0], a)); if (b <= f[1]) free.add(floatArrayOf(b, f[1]))
                }
                for (f in free) near(target.coerceIn(f[0], f[1]), true)
            }
            return best
        }
        if (direction != 0) {
            // The first one that has to stop the scroll wins.
            var stop = Float.NaN
            for (i in 0 until count) if (list[3 + i * 4] != 0f) { val p = at(i); if ((p - start) * direction > 0.5f && (target - p) * direction > 0 && (stop.isNaN() || (stop - p) * direction > 0)) stop = p }
            if (!stop.isNaN()) return stop
        }
        var best = best(direction); if (best.isNaN()) best = best(0)
        return if (best.isNaN() || list[0] == 0f && abs(best - target) > port / 3) null else best
    }
}
