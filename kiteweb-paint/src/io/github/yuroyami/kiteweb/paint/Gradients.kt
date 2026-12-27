package io.github.yuroyami.kiteweb.paint

import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kiteweb.css.*
import kotlin.math.*

/** Turns the gradients of CSS into inks for a box of a given size. */
internal object Gradients {
    /** A stop as the page wrote it: a color, a hint without a color, and a place that can be missing. */
    private class Stop(val color: CssColor?, var at: Double)
    private class Way(val space: ColorSpace, val hue: String)

    fun isGradient(v: CssValue) = v is FunctionValue && v.name.endsWith("gradient")

    fun ink(f: FunctionValue, w: Double, h: Double, style: ComputedStyle): Ink? {
        val name = f.name.removePrefix("-webkit-").removePrefix("repeating-")
        val repeats = "repeating-" in f.name
        val args = f.arguments
        if (args.isEmpty()) return null
        if (f.name == "-webkit-gradient") return oldest(args, w, h, style)
        val isOld = f.name.startsWith("-webkit-")
        // The first part says where to draw, unless it is a color already.
        val first = args[0].spaceItems
        val hasHead = first.none { isColor(it) } && !(first.size == 1 && isPlace(first[0]) && !isAngle(first[0]) && !(isOld && name == "radial-gradient"))
        var head: List<CssValue> = if (hasHead) first else emptyList()
        var from = if (hasHead) 1 else 0
        val way = way(head)
        head = head.takeWhile { !it.isKeyword("in") }.let { a -> if (a.size == head.size) a else a + head.drop(a.size + 2).filter { !(it is Keyword && it.name in HUES) } }
        return when (name) {
            "linear-gradient" -> linear(head, args.drop(from), w, h, style, repeats, isOld, way)
            "radial-gradient" -> {
                if (isOld) {
                    var center = w / 2 to h / 2; var size: List<CssValue> = emptyList()
                    var k = 0
                    if (hasHead) { if (first.none { it is Keyword && it.name in SHAPES }) { center = point(first, w, h); k = 1 }
                        args.getOrNull(k)?.spaceItems?.let { s -> if (s.none { isColor(it) } && (s.any { it is Keyword } || s.size == 2)) { size = s; k++ } } }
                    from = k
                    radial(size.map { if (it.isKeyword("contain")) Keyword.of("closest-side") else if (it.isKeyword("cover")) Keyword.of("farthest-corner") else it }, center, args.drop(from), style, w, h, repeats, way)
                } else {
                    val at = head.indexOfFirst { it.isKeyword("at") }
                    val center = if (at < 0) w / 2 to h / 2 else point(head.drop(at + 1), w, h)
                    radial(if (at < 0) head else head.take(at), center, args.drop(from), style, w, h, repeats, way)
                }
            }
            "conic-gradient" -> {
                val at = head.indexOfFirst { it.isKeyword("at") }
                val center = if (at < 0) w / 2 to h / 2 else point(head.drop(at + 1).let { p -> p.indexOfFirst { it.isKeyword("from") }.let { k -> if (k < 0) p else p.take(k) } }, w, h)
                val turn = head.indexOfFirst { it.isKeyword("from") }.let { if (it < 0) 0.0 else degrees(head.getOrNull(it + 1)) }
                val s = stops(args.drop(from), 360.0, style) { v -> when (v) { is Percentage -> v.value * 3.6; is CalcValue -> Calc.evaluate(v.node, 360.0); else -> degrees(v) } }
                val c = colors(s, way) ?: return null
                Ink.Conic(center.first, center.second, turn, c, if (repeats) Repeat.REPEAT else Repeat.PAD)
            }
            else -> null
        }
    }

    private fun isColor(v: CssValue) = v is CssColor || v is ColorMix || v is RelativeColor || v is AlphaColor || v is LightDark || v is Keyword && (v == Keyword.CURRENT_COLOR || Colors.system(v.name, false) != null)
    private fun isAngle(v: CssValue) = v is Dimension && v.unit in ANGLES || v is CalcValue && v.type.toString().contains("ANGLE", true)
    private fun isPlace(v: CssValue) = v is Dimension || v is Percentage || v is CalcValue || v is NumberValue
    fun degrees(v: CssValue?): Double = when (v) { is Dimension -> when (v.unit) { "rad" -> v.value * 180 / PI; "grad" -> v.value * 0.9; "turn" -> v.value * 360; else -> v.value }; is CalcValue -> Calc.evaluate(v.node, 360.0); is NumberValue -> v.value; else -> 0.0 }
    private fun way(head: List<CssValue>): Way? {
        val i = head.indexOfFirst { it.isKeyword("in") }
        if (i < 0) return null
        return Way(ColorSpace.of((head.getOrNull(i + 1) as? Keyword)?.name ?: "") ?: ColorSpace.SRGB, (head.getOrNull(i + 2) as? Keyword)?.name?.takeIf { it in HUES } ?: "shorter")
    }

    private fun linear(head: List<CssValue>, rest: List<CssValue>, w: Double, h: Double, style: ComputedStyle, repeats: Boolean, isOld: Boolean, way: Way?): Ink? {
        var dx = 0.0; var dy = 1.0
        val words = head.filterIsInstance<Keyword>().map { it.name }
        val angle = head.firstOrNull { it !is Keyword }
        if (angle != null) { val a = (if (isOld) 90 - degrees(angle) else degrees(angle)) * PI / 180; dx = sin(a); dy = -cos(a) }
        else if (words.isNotEmpty()) {
            var x = 0; var y = 0
            for (n in words) when (n) { "left" -> x = -1; "right" -> x = 1; "top" -> y = -1; "bottom" -> y = 1 }
            if (isOld) { x = -x; y = -y }
            if (x != 0 && y != 0) { dx = x * h; dy = y * w; val l = hypot(dx, dy); if (l == 0.0) return null; dx /= l; dy /= l } else { dx = x.toDouble(); dy = y.toDouble() }
        }
        val length = abs(w * dx) + abs(h * dy)
        val s = stops(rest, length, style) { it.length(length) }
        return line(w / 2 - dx * length / 2, h / 2 - dy * length / 2, w / 2 + dx * length / 2, h / 2 + dy * length / 2, colors(s, way) ?: return null, repeats)
    }
    /** Moves the ends to the first and the last stop, because an ink has its stops between 0 and 1. */
    private fun line(x0: Double, y0: Double, x1: Double, y1: Double, s: Ink.Stops, repeats: Boolean): Ink {
        val a = s.offsets.first(); val b = s.offsets.last()
        if (b - a < 1e-9) return if (repeats) Ink.Flat(average(s)) else { val e = 1e-6; Ink.Linear(x0 + (x1 - x0) * (a - e), y0 + (y1 - y0) * (a - e), x0 + (x1 - x0) * (a + e), y0 + (y1 - y0) * (a + e), Ink.Stops(doubleArrayOf(0.0, 1.0), intArrayOf(s.colors.first(), s.colors.last())), Repeat.PAD) }
        return Ink.Linear(x0 + (x1 - x0) * a, y0 + (y1 - y0) * a, x0 + (x1 - x0) * b, y0 + (y1 - y0) * b, moved(s, a, b), if (repeats) Repeat.REPEAT else Repeat.PAD)
    }
    private fun moved(s: Ink.Stops, a: Double, b: Double) = if (a == 0.0 && b == 1.0) s else Ink.Stops(DoubleArray(s.offsets.size) { ((s.offsets[it] - a) / (b - a)).coerceIn(0.0, 1.0) }, s.colors)
    private fun average(s: Ink.Stops) = s.colors.last()

    private fun radial(size: List<CssValue>, center: Pair<Double, Double>, rest: List<CssValue>, style: ComputedStyle, w: Double, h: Double, repeats: Boolean, way: Way?): Ink? {
        val (cx, cy) = center
        val words = size.filterIsInstance<Keyword>().map { it.name }
        val numbers = size.filter { it !is Keyword }
        val isCircle = "circle" in words || "ellipse" !in words && numbers.size == 1
        val left = abs(cx); val right = abs(w - cx); val top = abs(cy); val bottom = abs(h - cy)
        var rx: Double; var ry: Double
        val word = words.firstOrNull { it.startsWith("closest") || it.startsWith("farthest") } ?: "farthest-corner"
        if (numbers.isNotEmpty()) { rx = numbers[0].length(w); ry = if (numbers.size > 1) numbers[1].length(h) else rx }
        else if (isCircle) {
            rx = when (word) {
                "closest-side" -> minOf(minOf(left, right), minOf(top, bottom)); "farthest-side" -> maxOf(maxOf(left, right), maxOf(top, bottom))
                "closest-corner" -> corners(cx, cy, w, h).min(); else -> corners(cx, cy, w, h).max()
            }
            ry = rx
        } else {
            val isNear = word.startsWith("closest")
            rx = if (isNear) minOf(left, right) else maxOf(left, right); ry = if (isNear) minOf(top, bottom) else maxOf(top, bottom)
            if (word.endsWith("corner")) {
                // The ellipse has the shape of the one that touches the sides, and goes through the corner.
                val c = corners(cx, cy, w, h); val k = c.indexOf(if (isNear) c.min() else c.max())
                val px = abs((if (k and 1 == 0) 0.0 else w) - cx); val py = abs((if (k and 2 == 0) 0.0 else h) - cy)
                if (rx > 0 && ry > 0) { val f = sqrt((px / rx) * (px / rx) + (py / ry) * (py / ry)); rx *= f; ry *= f }
            }
        }
        rx = maxOf(rx, 1e-5); ry = maxOf(ry, 1e-5)
        if (rx > 1e7) rx = 1e7; if (ry > 1e7) ry = 1e7
        var s = colors(stops(rest, rx, style) { it.length(rx) }, way) ?: return null
        val a0 = s.offsets.first(); var a = a0; val b = s.offsets.last()
        if (b <= 0) return Ink.Flat(s.colors.last())
        if (b - a < 1e-9) { if (repeats) return Ink.Flat(average(s)); s = Ink.Stops(doubleArrayOf(b - 1e-6, b), intArrayOf(s.colors.first(), s.colors.last())); a = b - 1e-6 }
        if (a < 0) {
            // Radii start at zero: cut the part before it off, or go on by whole periods.
            if (repeats) { val n = b - a; val turns = ceil(-a / n); s = Ink.Stops(DoubleArray(s.offsets.size) { s.offsets[it] + turns * n }, s.colors); a = s.offsets.first() }
            else { s = cutAtZero(s); a = 0.0 }
        }
        val end = s.offsets.last()
        val m = if (rx == ry) null else KiteMatrix(1.0, 0.0, 0.0, ry / rx, 0.0, cy - cy * ry / rx)
        return Ink.Radial(cx, cy, rx * a, cx, cy, rx * end, moved(s, a, end), if (repeats) Repeat.REPEAT else Repeat.PAD, m)
    }
    private fun corners(cx: Double, cy: Double, w: Double, h: Double) = List(4) { hypot((if (it and 1 == 0) 0.0 else w) - cx, (if (it and 2 == 0) 0.0 else h) - cy) }
    private fun cutAtZero(s: Ink.Stops): Ink.Stops {
        val o = ArrayList<Double>(); val c = ArrayList<Int>()
        for (i in s.offsets.indices) if (s.offsets[i] >= 0) { if (o.isEmpty() && i > 0 && s.offsets[i] > 0) { val a = s.offsets[i - 1]; val b = s.offsets[i]; o.add(0.0); c.add(mix(s.colors[i - 1], s.colors[i], -a / (b - a))) }; o.add(s.offsets[i]); c.add(s.colors[i]) }
        return Ink.Stops(o.toDoubleArray(), c.toIntArray())
    }

    /** Between two colors with their alpha multiplied in. */
    fun mix(p: Int, q: Int, t: Double): Int {
        val a = p ushr 24; val b = q ushr 24
        val alpha = a + (b - a) * t
        if (alpha <= 0) return 0
        fun ch(s: Int): Int { val x = (p shr s and 255) * a.toDouble(); val y = (q shr s and 255) * b.toDouble(); return ((x + (y - x) * t) / alpha + 0.5).toInt().coerceIn(0, 255) }
        return ((alpha + 0.5).toInt() shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** The stops with places in pixels divided by [length], in order, with missing places filled in. */
    private fun stops(list: List<CssValue>, length: Double, style: ComputedStyle, place: (CssValue) -> Double): List<Stop> {
        val out = ArrayList<Stop>()
        fun at(v: CssValue): Double = if (length == 0.0 && v is Percentage) v.value / 100 else if (length == 0.0) 0.0 else place(v) / length
        for (x in list) {
            val i = x.spaceItems
            val c = i.firstOrNull { isColor(it) }
            val p = i.filter { it !== c }
            if (c == null) { out.add(Stop(null, p.firstOrNull()?.let { at(it) } ?: Double.NaN)); continue }
            val color = style.color(c)
            if (p.isEmpty()) out.add(Stop(color, Double.NaN)) else for (q in p) out.add(Stop(color, at(q)))
        }
        if (out.isEmpty()) return out
        if (out.first().at.isNaN()) out.first().at = 0.0
        if (out.last().at.isNaN()) out.last().at = 1.0
        var most = Double.NEGATIVE_INFINITY
        for (s in out) if (!s.at.isNaN()) { if (s.at < most) s.at = most; most = s.at }
        var i = 1
        while (i < out.size) {
            if (!out[i].at.isNaN()) { i++; continue }
            var e = i; while (out[e].at.isNaN()) e++
            val a = out[i - 1].at; val step = (out[e].at - a) / (e - i + 1)
            for (k in i until e) out[k].at = a + step * (k - i + 1)
            i = e
        }
        return out
    }

    /** The colors at their places. Hints and other color spaces become more stops. */
    private fun colors(s: List<Stop>, given: Way?): Ink.Stops? {
        val real = s.filter { it.color != null }
        if (real.isEmpty()) return null
        if (real.size == 1) return Ink.Stops(doubleArrayOf(0.0, 1.0), intArrayOf(real[0].color!!.argb, real[0].color!!.argb))
        val way = given ?: if (real.all { it.color!!.isLegacy }) null else Way(ColorSpace.OKLAB, "shorter")
        val o = ArrayList<Double>(); val c = ArrayList<Int>()
        fun add(at: Double, color: Int) { o.add(at); c.add(color) }
        var i = 0
        while (i < s.size) {
            val x = s[i]
            if (x.color == null) { i++; continue }
            add(x.at, x.color.argb)
            val hint = s.getOrNull(i + 1)?.takeIf { it.color == null }
            val y = s.getOrNull(if (hint == null) i + 1 else i + 2)?.takeIf { it.color != null } ?: break
            val size = y.at - x.at
            val bends = way != null && !(way.space == ColorSpace.SRGB) || (x.color.alpha != y.color!!.alpha) || hint != null
            if (size > 0 && bends) {
                val h = if (hint == null) 0.5 else (hint.at - x.at) / size
                val steps = 24
                if (h <= 0.0) add(x.at, y.color!!.argb)
                else if (h >= 1.0) add(y.at, x.color.argb)
                else for (k in 1 until steps) {
                    val t = k / steps.toDouble()
                    val u = if (hint == null) t else t.pow(ln(0.5) / ln(h))
                    add(x.at + size * t, if (way == null) mix(x.color.argb, y.color!!.argb, u) else x.color.mix(y.color!!, u, way.space, way.hue).argb)
                }
            }
            i += if (hint == null) 1 else 2
        }
        if (o.size == 1) add(o[0], c[0])
        return Ink.Stops(o.toDoubleArray(), c.toIntArray())
    }

    /** `-webkit-gradient(linear, left top, right bottom, from(red), to(blue))`. */
    private fun oldest(args: List<CssValue>, w: Double, h: Double, style: ComputedStyle): Ink? {
        fun point(v: CssValue): Pair<Double, Double> { val i = v.spaceItems; fun one(x: CssValue, size: Double) = if (x is NumberValue) x.value else axis(x, size)
        return one(i[0], w) to one(i.getOrNull(1) ?: Percentage(50.0), h) }
        val isRadial = args[0].isKeyword("radial")
        val found = ArrayList<Stop>()
        for (a in args) if (a is FunctionValue) {
            val i = a.arguments
            val c = i.lastOrNull() ?: continue
            found.add(Stop(style.color(c), when (a.name) { "from" -> 0.0; "to" -> 1.0; else -> i[0].part() }))
        }
        if (found.isEmpty()) return Ink.Flat(0)
        found.sortBy { it.at }
        if (found.first().at > 0) found.add(0, Stop(found.first().color, 0.0))
        if (found.last().at < 1) found.add(Stop(found.last().color, 1.0))
        val s = colors(found, null) ?: return null
        if (isRadial) {
            if (args.size < 5) return null
            val p = point(args[1]); val r = args[2].part(); val q = point(args[3]); val r2 = args[4].part()
            return Ink.Radial(p.first, p.second, r, q.first, q.second, r2, s, Repeat.PAD)
        }
        if (args.size < 3) return null
        val p = point(args[1]); val q = point(args[2])
        return if (p == q) Ink.Flat(0) else Ink.Linear(p.first, p.second, q.first, q.second, s, Repeat.PAD)
    }

    private val HUES = setOf("shorter", "longer", "increasing", "decreasing", "hue")
    private val SHAPES = setOf("circle", "ellipse", "closest-side", "closest-corner", "farthest-side", "farthest-corner", "contain", "cover")
    private val ANGLES = setOf("deg", "rad", "grad", "turn")
}
