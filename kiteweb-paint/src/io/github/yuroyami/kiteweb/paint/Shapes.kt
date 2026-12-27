package io.github.yuroyami.kiteweb.paint

import io.github.yuroyami.kitecanvas.vector.*
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.css.*
import kotlin.math.*

/** Outlines from path data and from the shapes of CSS. */
@InternalKiteWebApi
public object Shapes {
    /** The path that [d] describes, up to the first mistake in it, as browsers do it (SVG 2, 9). */
    public fun path(d: String): KitePath { val b = KitePath.Builder(); addPath(b, d); return b.build() }

    private class Reader(val s: String) {
        var i = 0
        fun space() { while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r' || s[i] == '\u000C')) i++ }
        fun comma() { space(); if (i < s.length && s[i] == ',') { i++; space() } }
        fun number(): Double {
            space()
            val from = i
            if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
            var digits = 0
            while (i < s.length && s[i] in '0'..'9') { i++; digits++ }
            if (i < s.length && s[i] == '.') { val dot = i; i++; var n = 0; while (i < s.length && s[i] in '0'..'9') { i++; n++ }; if (n == 0 && digits == 0) { i = dot }; digits += n }
            if (digits == 0) { i = from; return Double.NaN }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) { var k = i + 1; if (k < s.length && (s[k] == '+' || s[k] == '-')) k++; if (k < s.length && s[k] in '0'..'9') { while (k < s.length && s[k] in '0'..'9') k++; i = k } }
            val v = s.substring(from, i).toDoubleOrNull() ?: Double.NaN
            comma(); return if (v.isInfinite()) Double.NaN else v
        }
        fun flag(): Double { space(); if (i >= s.length || s[i] != '0' && s[i] != '1') return Double.NaN; val v = s[i++] - '0'; comma(); return v.toDouble() }
    }

    internal fun addPath(b: KitePath.Builder, d: String) {
        val r = Reader(d)
        var x = 0.0; var y = 0.0; var sx = 0.0; var sy = 0.0
        var cx = 0.0; var cy = 0.0; var last = ' '
        var command = ' '
        var isClosed = false
        fun open() { if (isClosed) { b.moveTo(sx, sy); isClosed = false } }
        while (true) {
            r.space()
            if (r.i >= d.length) return
            val c = d[r.i]
            if (c.isLetter()) { if (c !in "MmZzLlHhVvCcSsQqTtAa") return; command = c; r.i++ }
            else if (command == ' ' || command == 'Z' || command == 'z') return
            if (last == ' ' && command != 'M' && command != 'm') return
            val rel = command.isLowerCase(); val ox = if (rel) x else 0.0; val oy = if (rel) y else 0.0
            when (command.uppercaseChar()) {
                'M' -> { val nx = r.number(); val ny = r.number(); if (nx.isNaN() || ny.isNaN()) return; x = ox + nx; y = oy + ny; sx = x; sy = y; b.moveTo(x, y); isClosed = false; last = 'M'; command = if (rel) 'l' else 'L'; continue }
                'Z' -> { if (!isClosed) b.close(); x = sx; y = sy; isClosed = true }
                'L' -> { val nx = r.number(); val ny = r.number(); if (nx.isNaN() || ny.isNaN()) return; open(); x = ox + nx; y = oy + ny; b.lineTo(x, y) }
                'H' -> { val n = r.number(); if (n.isNaN()) return; open(); x = ox + n; b.lineTo(x, y) }
                'V' -> { val n = r.number(); if (n.isNaN()) return; open(); y = oy + n; b.lineTo(x, y) }
                'C' -> { val v = DoubleArray(6) { r.number() }; if (v.any { it.isNaN() }) return; open(); b.curveTo(ox + v[0], oy + v[1], ox + v[2], oy + v[3], ox + v[4], oy + v[5]); cx = ox + v[2]; cy = oy + v[3]; x = ox + v[4]; y = oy + v[5] }
                'S' -> { val v = DoubleArray(4) { r.number() }; if (v.any { it.isNaN() }) return; open(); val ax = if (last == 'C' || last == 'S') 2 * x - cx else x; val ay = if (last == 'C' || last == 'S') 2 * y - cy else y; b.curveTo(ax, ay, ox + v[0], oy + v[1], ox + v[2], oy + v[3]); cx = ox + v[0]; cy = oy + v[1]; x = ox + v[2]; y = oy + v[3] }
                'Q' -> { val v = DoubleArray(4) { r.number() }; if (v.any { it.isNaN() }) return; open(); cx = ox + v[0]; cy = oy + v[1]; x = ox + v[2]; y = oy + v[3]; b.quadTo(cx, cy, x, y) }
                'T' -> { val nx = r.number(); val ny = r.number(); if (nx.isNaN() || ny.isNaN()) return; open(); if (last == 'Q' || last == 'T') { cx = 2 * x - cx; cy = 2 * y - cy } else { cx = x; cy = y }; x = ox + nx; y = oy + ny; b.quadTo(cx, cy, x, y) }
                'A' -> { val rx = r.number(); val ry = r.number(); val turn = r.number(); val large = r.flag(); val sweep = r.flag(); val nx = r.number(); val ny = r.number(); if (rx.isNaN() || ry.isNaN() || turn.isNaN() || large.isNaN() || sweep.isNaN() || nx.isNaN() || ny.isNaN()) return
                    open(); arc(b, x, y, abs(rx), abs(ry), turn, large == 1.0, sweep == 1.0, ox + nx, oy + ny); x = ox + nx; y = oy + ny }
            }
            last = command.uppercaseChar()
        }
    }

    /** An arc between two points (SVG 2, B.2.4), as curves of a quarter turn at most. */
    internal fun arc(b: KitePath.Builder, x0: Double, y0: Double, rx0: Double, ry0: Double, turn: Double, isLarge: Boolean, sweeps: Boolean, x: Double, y: Double) {
        if (x0 == x && y0 == y) return
        if (rx0 == 0.0 || ry0 == 0.0) { b.lineTo(x, y); return }
        val phi = turn * PI / 180; val c = cos(phi); val s = sin(phi)
        val dx = (x0 - x) / 2; val dy = (y0 - y) / 2
        val px = c * dx + s * dy; val py = -s * dx + c * dy
        var rx = rx0; var ry = ry0
        val l = px * px / (rx * rx) + py * py / (ry * ry)
        if (l > 1) { rx *= sqrt(l); ry *= sqrt(l) }
        val n = rx * rx * ry * ry - rx * rx * py * py - ry * ry * px * px; val m = rx * rx * py * py + ry * ry * px * px
        val k = (if (isLarge == sweeps) -1 else 1) * sqrt(maxOf(0.0, n / m))
        val qx = k * rx * py / ry; val qy = -k * ry * px / rx
        val cx = c * qx - s * qy + (x0 + x) / 2; val cy = s * qx + c * qy + (y0 + y) / 2
        val a = atan2((py - qy) / ry, (px - qx) / rx); var d = atan2((-py - qy) / ry, (-px - qx) / rx) - a
        if (sweeps && d < 0) d += 2 * PI else if (!sweeps && d > 0) d -= 2 * PI
        val parts = ceil(abs(d) / (PI / 2) - 1e-9).toInt().coerceAtLeast(1)
        val step = d / parts; val h = 4.0 / 3 * tan(step / 4)
        var t = a
        for (i in 1..parts) {
            val e = t + step
            val c0 = cos(t); val s0 = sin(t); val c1 = cos(e); val s1 = sin(e)
            fun ax(u: Double, v: Double) = cx + c * rx * u - s * ry * v
            fun ay(u: Double, v: Double) = cy + s * rx * u + c * ry * v
            val u1 = c0 - h * s0; val v1 = s0 + h * c0; val u2 = c1 + h * s1; val v2 = s1 - h * c1
            if (i == parts) b.curveTo(ax(u1, v1), ay(u1, v1), ax(u2, v2), ay(u2, v2), x, y) else b.curveTo(ax(u1, v1), ay(u1, v1), ax(u2, v2), ay(u2, v2), ax(c1, s1), ay(c1, s1))
            t = e
        }
    }

    internal fun ellipse(cx: Double, cy: Double, rx: Double, ry: Double): RoundRect = RoundRect(cx - rx, cy - ry, cx + rx, cy + ry, doubleArrayOf(rx, ry, rx, ry, rx, ry, rx, ry))

    /** A basic shape of CSS in the box ([l], [t], [w], [h]), or null when [f] is none. */
    internal fun basic(f: FunctionValue, l: Double, t: Double, w: Double, h: Double): Figure? {
        val a = f.argument
        when (f.name) {
            "path" -> {
                val parts = a?.commaItems ?: return null
                val d = (parts.last() as? StringValue)?.text ?: return null
                val p = path(d)
                return PathFigure(if (l == 0.0 && t == 0.0) p else p.transformed(KiteMatrix.translation(l, t)), if (parts[0].isKeyword("evenodd")) FillRule.EvenOdd else FillRule.NonZero)
            }
            "circle", "ellipse" -> {
                val items = a?.spaceItems ?: emptyList()
                val at = items.indexOfFirst { it.isKeyword("at") }
                val sizes = if (at < 0) items else items.subList(0, at)
                val (px, py) = point(if (at < 0) emptyList() else items.subList(at + 1, items.size), w, h)
                val isCircle = f.name == "circle"
                fun radius(v: CssValue?, isX: Boolean): Double {
                    val x0 = abs(px); val x1 = abs(w - px); val y0 = abs(py); val y1 = abs(h - py)
                    return when {
                        v == null || v.isKeyword("closest-side") -> if (isCircle) minOf(x0, x1, y0, y1) else if (isX) minOf(x0, x1) else minOf(y0, y1)
                        v.isKeyword("farthest-side") -> if (isCircle) maxOf(maxOf(x0, x1), y0, y1) else if (isX) maxOf(x0, x1) else maxOf(y0, y1)
                        v.isKeyword("closest-corner") -> { val dx = minOf(x0, x1); val dy = minOf(y0, y1); if (isCircle) hypot(dx, dy) else (if (isX) dx else dy) * sqrt(2.0) }
                        v.isKeyword("farthest-corner") -> { val dx = maxOf(x0, x1); val dy = maxOf(y0, y1); if (isCircle) hypot(dx, dy) else (if (isX) dx else dy) * sqrt(2.0) }
                        else -> v.length(if (isCircle) sqrt((w * w + h * h) / 2) else if (isX) w else h)
                    }
                }
                val rx = radius(sizes.getOrNull(0), true); val ry = if (isCircle) rx else radius(sizes.getOrNull(1), false)
                return ellipse(l + px, t + py, rx, ry)
            }
            "inset", "rect", "xywh" -> {
                val items = a?.spaceItems ?: return null
                val cut = items.indexOfFirst { it.isKeyword("round") }
                val v = if (cut < 0) items else items.subList(0, cut)
                val o = DoubleArray(4)
                fun four(z: List<CssValue>, i: Int) = z.getOrElse(i) { when (i) { 1, 2 -> z[0]; else -> z.getOrElse(1) { z[0] } } }
                when (f.name) {
                    "inset" -> { o[0] = four(v, 0).length(h); o[1] = four(v, 1).length(w); o[2] = four(v, 2).length(h); o[3] = four(v, 3).length(w) }
                    "rect" -> { o[0] = v[0].length(h); o[1] = if (v[1] == Keyword.AUTO) 0.0 else w - v[1].length(w); o[2] = if (v[2] == Keyword.AUTO) 0.0 else h - v[2].length(h); o[3] = v[3].length(w) }
                    else -> { o[3] = v[0].length(w); o[0] = v[1].length(h); o[1] = w - o[3] - v[2].length(w); o[2] = h - o[0] - v[3].length(h) }
                }
                // Insets that meet leave an empty shape where they meet.
                if (o[1] + o[3] > w && o[1] + o[3] > 0) { val k = w / (o[1] + o[3]); o[1] *= k; o[3] *= k }
                if (o[0] + o[2] > h && o[0] + o[2] > 0) { val k = h / (o[0] + o[2]); o[0] *= k; o[2] *= k }
                var r: DoubleArray? = null
                if (cut >= 0) {
                    val q = items.subList(cut + 1, items.size); val slash = q.indexOfFirst { it === Slash }
                    val x = if (slash < 0) q else q.subList(0, slash); val y = if (slash < 0) q else q.subList(slash + 1, q.size)
                    r = DoubleArray(8) { if (it % 2 == 0) four(x, it / 2).length(w) else four(y, it / 2).length(h) }
                }
                return RoundRect(l + o[3], t + o[0], maxOf(l + o[3], l + w - o[1]), maxOf(t + o[0], t + h - o[2]), r?.let { RoundRect.clean(it) }).fitted()
            }
            "polygon" -> {
                val list = a?.commaItems ?: return null
                val rule = if (list[0].spaceItems.any { it.isKeyword("evenodd") }) FillRule.EvenOdd else FillRule.NonZero
                val points = list.map { p -> p.spaceItems.filter { it !is Keyword } }.filter { it.size == 2 }
                if (points.isEmpty()) return null
                val b = KitePath.Builder()
                for ((i, p) in points.withIndex()) { val x = l + p[0].length(w); val y = t + p[1].length(h); if (i == 0) b.moveTo(x, y) else b.lineTo(x, y) }
                b.close(); return PathFigure(b.build(), rule)
            }
        }
        return null
    }

    /** Numbers with spaces or commas between them, up to the first mistake. */
    internal fun numbers(s: String): List<Double> { val r = Reader(s); val out = ArrayList<Double>(); while (true) { val n = r.number(); if (n.isNaN()) return out; out.add(n) } }

    /** The points and directions where markers stand: x, y, and the angle in degrees. */
    internal class Vertex(val x: Double, val y: Double, var angle: Double, val isStart: Boolean, var isEnd: Boolean)
    internal fun vertices(p: KitePath): List<Vertex> {
        class V(val x: Double, val y: Double) { var inX = 0.0; var inY = 0.0; var outX = 0.0; var outY = 0.0; var next: V? = null }
        val all = ArrayList<V>()
        var now: V? = null; var start: V? = null
        fun go(nx: Double, ny: Double, ax: Double, ay: Double, bx: Double, by: Double) {
            val from = now ?: return
            var ox = ax - from.x; var oy = ay - from.y; if (ox == 0.0 && oy == 0.0) { ox = bx - from.x; oy = by - from.y }; if (ox == 0.0 && oy == 0.0) { ox = nx - from.x; oy = ny - from.y }
            from.outX = ox; from.outY = oy
            val v = V(nx, ny); v.inX = nx - bx; v.inY = ny - by; if (v.inX == 0.0 && v.inY == 0.0) { v.inX = nx - ax; v.inY = ny - ay }; if (v.inX == 0.0 && v.inY == 0.0) { v.inX = nx - from.x; v.inY = ny - from.y }
            all.add(v); now = v
        }
        for (s in p.segments) when (s) {
            is KitePath.Segment.MoveTo -> { val v = V(s.x, s.y); all.add(v); now = v; start = v }
            is KitePath.Segment.LineTo -> go(s.x, s.y, now?.x ?: 0.0, now?.y ?: 0.0, now?.x ?: 0.0, now?.y ?: 0.0)
            is KitePath.Segment.QuadTo -> go(s.x2, s.y2, s.x1, s.y1, s.x1, s.y1)
            is KitePath.Segment.CurveTo -> go(s.x3, s.y3, s.x1, s.y1, s.x2, s.y2)
            KitePath.Segment.Close -> { val b = start; if (b != null) { go(b.x, b.y, now!!.x, now!!.y, now!!.x, now!!.y); val e = now!!; e.outX = b.outX; e.outY = b.outY; b.inX = e.inX; b.inY = e.inY } }
        }
        return all.mapIndexed { i, v ->
            val hasIn = v.inX != 0.0 || v.inY != 0.0; val hasOut = v.outX != 0.0 || v.outY != 0.0
            val a = if (hasIn && hasOut) { val l = hypot(v.inX, v.inY); val m = hypot(v.outX, v.outY); val sx = v.inX / l + v.outX / m; val sy = v.inY / l + v.outY / m; if (abs(sx) < 1e-9 && abs(sy) < 1e-9) atan2(v.inX, -v.inY) else atan2(sy, sx) } else if (hasIn) atan2(v.inY, v.inX) else atan2(v.outY, v.outX)
            Vertex(v.x, v.y, a * 180 / PI, i == 0, i == all.size - 1)
        }
    }

    /** Points along a path, for text and for measures. */
    internal class Track(p: KitePath) {
        private val xs = ArrayList<Double>(); private val ys = ArrayList<Double>(); private val at = ArrayList<Double>()
        val length: Double
        init {
            var x = 0.0; var y = 0.0; var sx = 0.0; var sy = 0.0; var n = 0.0
            fun line(nx: Double, ny: Double) { n += hypot(nx - x, ny - y); x = nx; y = ny; xs.add(x); ys.add(y); at.add(n) }
            for (s in p.segments) when (s) {
                is KitePath.Segment.MoveTo -> { x = s.x; y = s.y; sx = x; sy = y; xs.add(x); ys.add(y); at.add(n) }
                is KitePath.Segment.LineTo -> line(s.x, s.y)
                is KitePath.Segment.QuadTo -> { val x0 = x; val y0 = y; for (i in 1..24) { val t = i / 24.0; val u = 1 - t; line(u * u * x0 + 2 * u * t * s.x1 + t * t * s.x2, u * u * y0 + 2 * u * t * s.y1 + t * t * s.y2) } }
                is KitePath.Segment.CurveTo -> { val x0 = x; val y0 = y; for (i in 1..32) { val t = i / 32.0; val u = 1 - t; line(u * u * u * x0 + 3 * u * u * t * s.x1 + 3 * u * t * t * s.x2 + t * t * t * s.x3, u * u * u * y0 + 3 * u * u * t * s.y1 + 3 * u * t * t * s.y2 + t * t * t * s.y3) } }
                KitePath.Segment.Close -> line(sx, sy)
            }
            length = n
        }
        /** x, y and the angle in degrees at the distance [d], or null outside of the path. */
        fun point(d: Double): Triple<Double, Double, Double>? {
            if (d < 0 || d > length || xs.size < 2) return null
            var lo = 0; var hi = at.size - 1
            while (lo < hi) { val m = (lo + hi) / 2; if (at[m] < d) lo = m + 1 else hi = m }
            var i = maxOf(1, lo); while (i < at.size - 1 && at[i] == at[i - 1]) i++
            val l = at[i] - at[i - 1]; val f = if (l > 0) (d - at[i - 1]) / l else 0.0
            return Triple(xs[i - 1] + (xs[i] - xs[i - 1]) * f, ys[i - 1] + (ys[i] - ys[i - 1]) * f, atan2(ys[i] - ys[i - 1], xs[i] - xs[i - 1]) * 180 / PI)
        }
    }
}
