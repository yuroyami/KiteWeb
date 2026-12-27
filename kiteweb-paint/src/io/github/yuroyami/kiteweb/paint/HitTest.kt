package io.github.yuroyami.kiteweb.paint

import io.github.yuroyami.kitecanvas.vector.*
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.css.Matrix
import io.github.yuroyami.kiteweb.dom.KiteElement

/** The matrices of the spaces of one frame, for the places where its content is scrolled to. */
@InternalKiteWebApi
public class Spaces(/** Where a scroller stands now, when that is not where the frame was made. */ private val scroll: (SpaceNode.Scroll) -> Pair<Double, Double>? = { null }) {
    private val all = HashMap<SpaceNode, Matrix>()
    public fun of(s: SpaceNode?): Matrix {
        if (s == null) return Matrix.IDENTITY
        all[s]?.let { return it }
        val path = ArrayList<SpaceNode>()
        var x = s
        while (x != null && x !in all) { path.add(x); x = x.parent }
        for (n in path.asReversed()) {
            val p = n.parent?.let { all[it]!! } ?: Matrix.IDENTITY
            all[n] = when (n) {
                is SpaceNode.Scroll -> place(n).let { p * Matrix.translate(-it.first, -it.second) }
                is SpaceNode.Sticky -> { val at = n.rule.scroller?.let { place(it) } ?: (0.0 to 0.0); val o = n.rule.offset(at.first, at.second); p * Matrix.translate(o.first, o.second) }
                is SpaceNode.Transform -> { val up = nearest(n.parent); (if (up != null && up.keepsDepth) p else flat(p)) * n.matrix }
            }
        }
        return all[s]!!
    }
    private fun place(n: SpaceNode.Scroll) = scroll(n) ?: (n.x to n.y)
    private fun nearest(s: SpaceNode?): SpaceNode.Transform? { var x = s; while (x != null && x !is SpaceNode.Transform) x = x.parent; return x as SpaceNode.Transform? }
    /** Without the depth, as a page is that is not inside of `preserve-3d`. */
    private fun flat(m: Matrix): Matrix { val a = m.m; if (a[2] == 0.0 && a[6] == 0.0 && a[8] == 0.0 && a[9] == 0.0 && a[10] == 1.0 && a[11] == 0.0 && a[14] == 0.0) return m; return Matrix(a.copyOf().also { it[2] = 0.0; it[6] = 0.0; it[8] = 0.0; it[9] = 0.0; it[10] = 1.0; it[11] = 0.0; it[14] = 0.0 }) }
    /** Whether the back of a plane shows that hides its back. */
    public fun isTurnedAway(s: SpaceNode?): Boolean {
        var x = s
        while (x != null) {
            if (x is SpaceNode.Transform && x.hidesBack) { val m = of(x).m; if (faces(m) < 0) return true }
            x = x.parent
        }
        return false
    }
    private fun faces(a: DoubleArray): Double {
        // The sign of the area of a small square after the projection.
        fun p(x: Double, y: Double): DoubleArray { val w = a[3] * x + a[7] * y + a[15]; return doubleArrayOf((a[0] * x + a[4] * y + a[12]) / w, (a[1] * x + a[5] * y + a[13]) / w) }
        val o = p(0.0, 0.0); val u = p(1.0, 0.0); val v = p(0.0, 1.0)
        return (u[0] - o[0]) * (v[1] - o[1]) - (u[1] - o[1]) * (v[0] - o[0])
    }
    /** The place of ([x], [y]) of the window in the space [s], or null when nothing of the space is there. */
    public fun inside(s: SpaceNode?, x: Double, y: Double): Pair<Double, Double>? {
        val a = of(s).m
        // The plane z = 0 of the space, seen from the window: a projection with nine numbers.
        val m0 = a[0]; val m1 = a[4]; val m2 = a[12]; val m3 = a[1]; val m4 = a[5]; val m5 = a[13]; val m6 = a[3]; val m7 = a[7]; val m8 = a[15]
        val i0 = m4 * m8 - m5 * m7; val i1 = m2 * m7 - m1 * m8; val i2 = m1 * m5 - m2 * m4
        val i3 = m5 * m6 - m3 * m8; val i4 = m0 * m8 - m2 * m6; val i5 = m2 * m3 - m0 * m5
        val i6 = m3 * m7 - m4 * m6; val i7 = m1 * m6 - m0 * m7; val i8 = m0 * m4 - m1 * m3
        val d = m0 * i0 + m1 * i3 + m2 * i6
        if (d == 0.0 || d.isNaN()) return null
        val w = (i6 * x + i7 * y + i8) / d
        if (w <= 0) return null
        return (i0 * x + i1 * y + i2) / d / w to (i3 * x + i4 * y + i5) / d / w
    }
}

/** Finds what stands under a place of a frame. */
@InternalKiteWebApi
public class HitTest(private val frame: PaintFrame, private val spaces: Spaces = Spaces()) {
    /** The areas at ([x], [y]) of the window, from the front to the back. [isDone] ends the search. */
    public fun at(x: Double, y: Double, isDone: (HitArea) -> Boolean) {
        val places = HashMap<SpaceNode?, Pair<Double, Double>?>()
        fun place(s: SpaceNode?) = places.getOrPut(s) { if (spaces.isTurnedAway(s)) null else spaces.inside(s, x, y) }
        val clips = HashMap<ClipNode, Boolean>()
        fun passes(c: ClipNode?): Boolean {
            val path = ArrayList<ClipNode>(); var n = c
            while (n != null && n !in clips) { path.add(n); n = n.parent }
            var ok = n?.let { clips[it] } ?: true
            for (k in path.asReversed()) { if (ok) { val p = place(k.space); ok = p != null && (covers(k.figure, p.first, p.second) || k.more.any { covers(it, p.first, p.second) }) }; clips[k] = ok }
            return ok
        }
        for (i in frame.hits.indices.reversed()) {
            val h = frame.hits[i]
            val p = place(h.space) ?: continue
            if (if (h.pen > 0) !onLine(h, p.first, p.second) else !covers(h.figure, p.first, p.second)) continue
            if (!passes(h.clip)) continue
            if (isDone(h)) return
        }
    }
    /** The element in front at a place, or null. */
    public fun element(x: Double, y: Double): KiteElement? { var e: KiteElement? = null; at(x, y) { h -> e = h.node as? KiteElement ?: h.node.parent as? KiteElement; e != null }; return e }

    private fun onLine(h: HitArea, x: Double, y: Double): Boolean {
        val f = h.figure; val r = h.pen / 2
        if (x < f.left - r || x > f.right + r || y < f.top - r || y > f.bottom + r) return false
        val path = when (f) { is PathFigure -> f.path; is RoundRect -> f.toPath() }
        return covers(PathFigure(path.strokeOutline(StrokeStyle(h.pen))), x, y)
    }

    public companion object {
        /** Whether a point lies inside of a figure. */
        public fun covers(f: Figure, x: Double, y: Double): Boolean {
            if (f is RoundRect) return f.contains(x, y)
            f as PathFigure
            if (x < f.left || x > f.right || y < f.top || y > f.bottom) return false
            var n = 0
            var px = 0.0; var py = 0.0; var sx = 0.0; var sy = 0.0
            fun line(x0: Double, y0: Double, x1: Double, y1: Double) { if ((y0 <= y) != (y1 <= y)) { val at = x0 + (y - y0) / (y1 - y0) * (x1 - x0); if (at > x) n += if (y1 > y0) 1 else -1 } }
            for (s in f.path.segments) when (s) {
                is KitePath.Segment.MoveTo -> { line(px, py, sx, sy); px = s.x; py = s.y; sx = px; sy = py }
                is KitePath.Segment.LineTo -> { line(px, py, s.x, s.y); px = s.x; py = s.y }
                is KitePath.Segment.QuadTo -> { val x0 = px; val y0 = py; for (i in 1..12) { val t = i / 12.0; val u = 1 - t; val nx = u * u * x0 + 2 * u * t * s.x1 + t * t * s.x2; val ny = u * u * y0 + 2 * u * t * s.y1 + t * t * s.y2; line(px, py, nx, ny); px = nx; py = ny } }
                is KitePath.Segment.CurveTo -> { val x0 = px; val y0 = py; for (i in 1..16) { val t = i / 16.0; val u = 1 - t; val nx = u * u * u * x0 + 3 * u * u * t * s.x1 + 3 * u * t * t * s.x2 + t * t * t * s.x3; val ny = u * u * u * y0 + 3 * u * u * t * s.y1 + 3 * u * t * t * s.y2 + t * t * t * s.y3; line(px, py, nx, ny); px = nx; py = ny } }
                KitePath.Segment.Close -> { line(px, py, sx, sy); px = sx; py = sy }
            }
            line(px, py, sx, sy)
            return if (f.rule == FillRule.EvenOdd) n % 2 != 0 else n != 0
        }
    }
}
