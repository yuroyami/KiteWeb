@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.compose

import androidx.compose.ui.geometry.Offset
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.*
import kotlin.math.*

// Matrices have sixteen numbers, column by column, as those of Compose.
internal val IDENTITY: FloatArray = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
internal fun times(a: FloatArray, b: FloatArray): FloatArray {
    val o = FloatArray(16)
    for (c in 0..3) for (r in 0..3) o[c * 4 + r] = a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1] + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3]
    return o
}
internal fun moved(a: FloatArray, x: Float, y: Float): FloatArray { if (x == 0f && y == 0f) return a; val o = a.copyOf(); for (r in 0..3) o[12 + r] = a[r] * x + a[4 + r] * y + a[12 + r]; return o }
internal fun scale(x: Float, y: Float, dx: Float = 0f, dy: Float = 0f): FloatArray = floatArrayOf(x, 0f, 0f, 0f, 0f, y, 0f, 0f, 0f, 0f, 1f, 0f, dx, dy, 0f, 1f)
/** A flat matrix of six numbers as one of sixteen. */
internal fun wide(m: FloatArray): FloatArray = floatArrayOf(m[0], m[1], 0f, 0f, m[2], m[3], 0f, 0f, 0f, 0f, 1f, 0f, m[4], m[5], 0f, 1f)
internal fun isStraight(m: FloatArray): Boolean = m[1] == 0f && m[4] == 0f && m[3] == 0f && m[7] == 0f && m[15] == 1f && m[0] > 0f && m[5] > 0f
internal fun sizeOf(m: FloatArray): Float { val w = if (m[15] == 0f) 1f else m[15]; return sqrt(abs(m[0] * m[5] - m[1] * m[4])) / abs(w) }

/** Where each space of a scene is, with the scrollers where they are now. */
internal class Places(private val scene: Scene, private val base: FloatArray, private val scroll: (SceneSpace.Scroll) -> Offset?) {
    private val all = arrayOfNulls<FloatArray>(scene.spaces.size)
    private val depths = IntArray(scene.spaces.size)
    private val away = BooleanArray(scene.spaces.size)
    init {
        // A space comes after the one around it.
        for ((i, s) in scene.spaces.withIndex()) {
            val p = if (s.parent < 0) base else all[s.parent]!!
            val up = if (s.parent < 0) -1 else if (scene.spaces[s.parent] is SceneSpace.Transform) s.parent else depths[s.parent]
            depths[i] = up
            all[i] = when (s) {
                is SceneSpace.Scroll -> place(s).let { moved(p, -it.x, -it.y) }
                is SceneSpace.Sticky -> { val r = scene.rules[s.rule]; val at = (scene.spaces.getOrNull(r.scroller) as? SceneSpace.Scroll)?.let { place(it) } ?: Offset.Zero; val o = sticky(r, at); moved(p, o.x, o.y) }
                is SceneSpace.Transform -> times(if (up >= 0 && (scene.spaces[up] as SceneSpace.Transform).keepsDepth) p else flat(p), s.matrix)
            }
            away[i] = (s.parent >= 0 && away[s.parent]) || s is SceneSpace.Transform && s.hidesBack && faces(all[i]!!) < 0
        }
    }
    fun of(space: Int): FloatArray = if (space < 0) base else all[space]!!
    fun isAway(space: Int): Boolean = space >= 0 && away[space]
    private fun place(s: SceneSpace.Scroll) = scroll(s) ?: Offset(s.x, s.y)
    private fun flat(m: FloatArray): FloatArray = if (m[2] == 0f && m[6] == 0f && m[8] == 0f && m[9] == 0f && m[10] == 1f && m[11] == 0f && m[14] == 0f) m else m.copyOf().also { it[2] = 0f; it[6] = 0f; it[8] = 0f; it[9] = 0f; it[10] = 1f; it[11] = 0f; it[14] = 0f }
    private fun faces(a: FloatArray): Float {
        fun x(x: Float, y: Float) = (a[0] * x + a[4] * y + a[12]) / (a[3] * x + a[7] * y + a[15])
        fun y(x: Float, y: Float) = (a[1] * x + a[5] * y + a[13]) / (a[3] * x + a[7] * y + a[15])
        return (x(1f, 0f) - x(0f, 0f)) * (y(0f, 1f) - y(0f, 0f)) - (y(1f, 0f) - y(0f, 0f)) * (x(0f, 1f) - x(0f, 0f))
    }
    private fun sticky(r: SceneSticky, at: Offset): Offset {
        val chain = ArrayList<SceneSticky>(); var n: SceneSticky? = r
        while (n != null && chain.size < 100) { chain.add(n); n = scene.rules.getOrNull(n.outer)?.takeIf { it !== n } }
        var sum = Offset.Zero; var last = Offset.Zero
        for (k in chain.asReversed()) { last = one(k, at - sum); sum += last }
        return last
    }
    private fun one(r: SceneSticky, at: Offset): Offset {
        var dx = 0f; var dy = 0f; val b = r.box; val a = r.area
        if (!r.right.isNaN()) { val limit = at.x + r.viewWidth - r.right; if (b.right > limit) dx = max(limit - b.right, min(a.left - b.left, 0f)) }
        if (!r.left.isNaN()) { val limit = at.x + r.left; if (b.left + dx < limit) dx = min(limit - b.left, max(a.right - b.right, 0f)) }
        if (!r.bottom.isNaN()) { val limit = at.y + r.viewHeight - r.bottom; if (b.bottom > limit) dy = max(limit - b.bottom, min(a.top - b.top, 0f)) }
        if (!r.top.isNaN()) { val limit = at.y + r.top; if (b.top + dy < limit) dy = min(limit - b.top, max(a.bottom - b.bottom, 0f)) }
        return Offset(dx, dy)
    }
    /** The place of a point of the canvas in [space], or null when nothing of the space is there. */
    fun inside(space: Int, p: Offset): Offset? {
        if (isAway(space)) return null
        val a = of(space)
        val m0 = a[0].toDouble(); val m1 = a[4].toDouble(); val m2 = a[12].toDouble(); val m3 = a[1].toDouble(); val m4 = a[5].toDouble(); val m5 = a[13].toDouble(); val m6 = a[3].toDouble(); val m7 = a[7].toDouble(); val m8 = a[15].toDouble()
        val i0 = m4 * m8 - m5 * m7; val i1 = m2 * m7 - m1 * m8; val i2 = m1 * m5 - m2 * m4
        val i3 = m5 * m6 - m3 * m8; val i4 = m0 * m8 - m2 * m6; val i5 = m2 * m3 - m0 * m5
        val i6 = m3 * m7 - m4 * m6; val i7 = m1 * m6 - m0 * m7; val i8 = m0 * m4 - m1 * m3
        val d = m0 * i0 + m1 * i3 + m2 * i6
        if (d == 0.0 || d.isNaN()) return null
        val w = (i6 * p.x + i7 * p.y + i8) / d
        if (w <= 0) return null
        return Offset(((i0 * p.x + i1 * p.y + i2) / d / w).toFloat(), ((i3 * p.x + i4 * p.y + i5) / d / w).toFloat())
    }
}
