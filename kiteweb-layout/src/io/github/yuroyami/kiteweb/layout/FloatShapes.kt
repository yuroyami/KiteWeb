package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.css.*
import kotlin.math.*

/** The outlines of `shape-outside` (CSS Shapes 1). */
internal object FloatShapes {
    fun of(e: Engine, c: LayoutBox, v: CssValue, f: Flow.Floating, d: Direction): FloatShape? {
        val parts = v.spaceItems
        val word = parts.firstNotNullOfOrNull { (it as? Keyword)?.name } ?: "margin-box"
        val function = parts.firstNotNullOfOrNull { it as? FunctionValue }
        // The reference box in the margin box, line-left and block.
        val lm = if (d.isRtl) f.margins.inlineEnd else f.margins.inlineStart; val rm = f.margins.inline - lm
        val tm = f.margins.blockStart; val bm = f.margins.blockEnd
        var l = 0; var t = 0; var r = f.inline; var b = f.block
        fun inset(i: Int, j: Int, k: Int, m: Int) { l += i; t += j; r -= k; b -= m }
        if (word != "margin-box") {
            inset(lm, tm, rm, bm)
            if (word != "border-box") {
                val x = c.style.border.seenFrom(c.direction, d); inset(if (d.isRtl) x.inlineEnd else x.inlineStart, x.blockStart, if (d.isRtl) x.inlineStart else x.inlineEnd, x.blockEnd)
                if (word != "padding-box") { val p = c.style.padding(0).seenFrom(c.direction, d); inset(if (d.isRtl) p.inlineEnd else p.inlineStart, p.blockStart, if (d.isRtl) p.inlineStart else p.inlineEnd, p.blockEnd) }
            }
        }
        val w = (r - l).atLeastZero().toDouble(); val h = (b - t).atLeastZero().toDouble()
        val margin = Length.of(c.css[P.SHAPE_MARGIN]).orZero(f.inline).toDouble()
        val isLeft = c.style.floatsLeft(d)
        val outline: Outline = if (function == null || d.isVertical) rounded(c, d, l.toDouble(), t.toDouble(), w, h, word, f) else basic(e, function, l.toDouble(), t.toDouble(), w, h) ?: return null
        return FloatShape { top, bottom ->
            val x = outline.edge(top.toDouble(), bottom.toDouble(), margin, isLeft)
            if (x.isNaN()) (if (isLeft) 0 else f.inline) else x.coerceIn(0.0, f.inline.toDouble()).let { if (isLeft) ceil(it - 1e-6) else floor(it + 1e-6) }.toInt()
        }
    }

    /** A closed shape as a chain of points, which is fine enough for text. */
    private class Outline(val x: DoubleArray, val y: DoubleArray) {
        fun edge(top: Double, bottom: Double, margin: Double, isLeft: Boolean): Double {
            var best = Double.NaN
            fun take(v: Double) { if (best.isNaN() || (if (isLeft) v > best else v < best)) best = v }
            val n = x.size
            for (i in 0 until n) {
                val j = (i + 1) % n
                var ax = x[i]; var ay = y[i]; var bx = x[j]; var by = y[j]
                if (margin == 0.0) {
                    if (ay > by) { val p = ax; ax = bx; bx = p; val q = ay; ay = by; by = q }
                    if (by < top || ay >= bottom || by == top && ay < top) continue
                    fun at(yy: Double) = if (by == ay) ax else ax + (bx - ax) * (yy - ay) / (by - ay)
                    if (ay == by) { take(ax); take(bx) } else { take(at(maxOf(ay, top))); take(at(minOf(by, bottom))) }
                } else {
                    // The band around the edge, by its samples.
                    for (k in 0..8) { val px = ax + (bx - ax) * k / 8; val py = ay + (by - ay) * k / 8; val dy = if (py < top) top - py else if (py > bottom) py - bottom else 0.0; if (dy < margin) { val dx = sqrt(margin * margin - dy * dy); take(if (isLeft) px + dx else px - dx) } }
                }
            }
            return best
        }
    }
    private fun ellipse(cx: Double, cy: Double, rx: Double, ry: Double): Outline { val n = 256; return Outline(DoubleArray(n) { cx + rx * cos(2 * PI * it / n) }, DoubleArray(n) { cy + ry * sin(2 * PI * it / n) }) }
    private fun roundRect(l: Double, t: Double, w: Double, h: Double, r: DoubleArray): Outline {
        val x = ArrayList<Double>(); val y = ArrayList<Double>()
        fun corner(cx: Double, cy: Double, rx: Double, ry: Double, from: Double) { val n = if (rx > 0 && ry > 0) 32 else 0; for (i in 0..n) { val a = from + if (n > 0) PI / 2 * i / n else 0.0; x.add(cx + rx * cos(a)); y.add(cy + ry * sin(a)) } }
        fun sharp(px: Double, py: Double) { x.add(px); y.add(py) }
        if (r[0] > 0 && r[1] > 0) corner(l + r[0], t + r[1], r[0], r[1], PI) else sharp(l, t)
        if (r[2] > 0 && r[3] > 0) corner(l + w - r[2], t + r[3], r[2], r[3], PI * 1.5) else sharp(l + w, t)
        if (r[4] > 0 && r[5] > 0) corner(l + w - r[4], t + h - r[5], r[4], r[5], 0.0) else sharp(l + w, t + h)
        if (r[6] > 0 && r[7] > 0) corner(l + r[6], t + h - r[7], r[6], r[7], PI / 2) else sharp(l, t + h)
        return Outline(x.toDoubleArray(), y.toDoubleArray())
    }
    private fun rounded(c: LayoutBox, d: Direction, l: Double, t: Double, w: Double, h: Double, word: String, f: Flow.Floating): Outline {
        val ids = intArrayOf(P.BORDER_TOP_LEFT_RADIUS, P.BORDER_TOP_RIGHT_RADIUS, P.BORDER_BOTTOM_RIGHT_RADIUS, P.BORDER_BOTTOM_LEFT_RADIUS)
        val bw = (f.inline - f.margins.inline).atLeastZero(); val bh = (f.block - f.margins.block).atLeastZero()
        val r = DoubleArray(8)
        for (i in 0..3) { val v = c.css[ids[i]].spaceItems; r[2 * i] = Length.of(v[0]).orZero(bw).toDouble(); r[2 * i + 1] = Length.of(v.getOrElse(1) { v[0] }).orZero(bh).toDouble() }
        val lm = if (d.isRtl) f.margins.inlineEnd else f.margins.inlineStart
        // Smaller boxes have smaller corners, and the margin box larger ones.
        val dl = l - lm; val dt = t - f.margins.blockStart; val dr = (bw + lm) - (l + w); val db = (bh + f.margins.blockStart) - (t + h)
        val off = doubleArrayOf(dl, dt, dr, dt, dr, db, dl, db)
        for (i in 0..7) if (r[i] > 0) r[i] = maxOf(0.0, r[i] - off[i])
        shrink(r, w, h)
        return roundRect(l, t, w, h, r)
    }
    private fun shrink(r: DoubleArray, w: Double, h: Double) {
        var k = 1.0
        fun side(a: Double, b: Double, len: Double) { if (a + b > len && a + b > 0) k = minOf(k, len / (a + b)) }
        side(r[0], r[2], w); side(r[4], r[6], w); side(r[1], r[7], h); side(r[3], r[5], h)
        if (k < 1) for (i in r.indices) r[i] *= k
    }

    private fun CssValue.length(base: Double) = Length.of(this).of(base.toInt())?.toDouble() ?: 0.0
    private fun basic(@Suppress("UNUSED_PARAMETER") e: Engine, f: FunctionValue, l: Double, t: Double, w: Double, h: Double): Outline? {
        val a = f.argument
        when (f.name) {
            "circle", "ellipse" -> {
                val items = a?.spaceItems ?: emptyList()
                val at = items.indexOfFirst { it.isKeyword("at") }
                val sizes = if (at < 0) items else items.subList(0, at)
                val (px, py) = position(if (at < 0) emptyList() else items.subList(at + 1, items.size), w, h)
                fun radius(v: CssValue?, isX: Boolean): Double {
                    val near = if (f.name == "circle") minOf(abs(px), abs(w - px), abs(py), abs(h - py)) else if (isX) minOf(abs(px), abs(w - px)) else minOf(abs(py), abs(h - py))
                    val far = if (f.name == "circle") maxOf(abs(px), abs(w - px), abs(py), abs(h - py)) else if (isX) maxOf(abs(px), abs(w - px)) else maxOf(abs(py), abs(h - py))
                    if (v == null || v.isKeyword("closest-side")) return near
                    if (v.isKeyword("farthest-side")) return far
                    return v.length(if (f.name == "circle") sqrt((w * w + h * h) / 2) else if (isX) w else h)
                }
                val rx = radius(sizes.getOrNull(0), true); val ry = if (f.name == "circle") rx else radius(sizes.getOrNull(1), false)
                return ellipse(l + px, t + py, rx, ry)
            }
            "inset", "rect", "xywh" -> {
                val items = a?.spaceItems ?: return null
                val cut = items.indexOfFirst { it.isKeyword("round") }
                val v = if (cut < 0) items else items.subList(0, cut)
                val o = DoubleArray(4)
                when (f.name) {
                    "inset" -> { val q = listOf(v[0], v.getOrElse(1) { v[0] }, v.getOrElse(2) { v[0] }, v.getOrElse(3) { v.getOrElse(1) { v[0] } }); o[0] = q[0].length(h); o[1] = q[1].length(w); o[2] = q[2].length(h); o[3] = q[3].length(w) }
                    "rect" -> { o[0] = v[0].length(h); o[1] = if (v[1] == Keyword.AUTO) 0.0 else w - v[1].length(w); o[2] = if (v[2] == Keyword.AUTO) 0.0 else h - v[2].length(h); o[3] = v[3].length(w) }
                    else -> { o[3] = v[0].length(w); o[0] = v[1].length(h); o[1] = w - o[3] - v[2].length(w); o[2] = h - o[0] - v[3].length(h) }
                }
                val iw = maxOf(0.0, w - o[1] - o[3]); val ih = maxOf(0.0, h - o[0] - o[2])
                val r = DoubleArray(8)
                if (cut >= 0) {
                    val q = items.subList(cut + 1, items.size); val slash = q.indexOfFirst { it === Slash }
                    val x = if (slash < 0) q else q.subList(0, slash); val y = if (slash < 0) q else q.subList(slash + 1, q.size)
                    fun four(z: List<CssValue>, i: Int) = z.getOrElse(i) { when (i) { 1 -> z[0]; 2 -> z[0]; else -> z.getOrElse(1) { z[0] } } }
                    for (i in 0..3) { r[2 * i] = four(x, i).length(w); r[2 * i + 1] = four(y, i).length(h) }
                    shrink(r, iw, ih)
                }
                return roundRect(l + o[3], t + o[0], iw, ih, r)
            }
            "polygon" -> {
                val list = a?.commaItems ?: return null
                val points = list.map { p -> p.spaceItems.filter { it !is Keyword } }.filter { it.size == 2 }
                if (points.isEmpty()) return null
                return Outline(DoubleArray(points.size) { l + points[it][0].length(w) }, DoubleArray(points.size) { t + points[it][1].length(h) })
            }
        }
        // Pictures and paths: the box itself.
        return null
    }
    /** A `<position>` as a place in a box. */
    fun position(v: List<CssValue>, w: Double, h: Double): Pair<Double, Double> {
        var x = w / 2; var y = h / 2
        fun isY(k: CssValue) = k.isKeyword("top") || k.isKeyword("bottom")
        fun one(k: CssValue, base: Double) = when { k.isKeyword("left") || k.isKeyword("top") -> 0.0; k.isKeyword("right") || k.isKeyword("bottom") -> base; k.isKeyword("center") -> base / 2; else -> k.length(base) }
        when (v.size) {
            1 -> if (isY(v[0])) y = one(v[0], h) else x = one(v[0], w)
            2 -> if (isY(v[0]) || v[1].isKeyword("left") || v[1].isKeyword("right")) { y = one(v[0], h); x = one(v[1], w) } else { x = one(v[0], w); y = one(v[1], h) }
            3, 4 -> { var i = 0; while (i < v.size) { val k = v[i]; val n = v.getOrNull(i + 1)?.takeIf { it !is Keyword }; val base = if (isY(k)) h else w; val o = n?.length(base) ?: 0.0; val p = when { k.isKeyword("right") || k.isKeyword("bottom") -> base - o; k.isKeyword("center") -> base / 2; else -> o }; if (isY(k)) y = p else if (!k.isKeyword("center")) x = p; i += if (n != null) 2 else 1 } }
        }
        return x to y
    }
}
