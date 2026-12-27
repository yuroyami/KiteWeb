package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.CssTokenizer
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import kotlin.math.*

/**
 * Values between two values, for animations. All functions work on computed values. The two weights [mix] takes are `1 - t` and `t` for a
 * place between, and 1 and 1 for a sum.
 */
@InternalKiteWebApi
public object Interpolation {
    /** The value at [t] between [a] and [b], or null when there is nothing between them. */
    public fun between(id: Int, a: CssValue, b: CssValue, t: Double, style: ComputedStyle): CssValue? = Mixer(id, 1 - t, t, style).property(a, b)
    /** [over] added to [under], for `composite: add` and, with [accumulates], `accumulate`. */
    public fun sum(id: Int, under: CssValue, over: CssValue, accumulates: Boolean, style: ComputedStyle): CssValue = sumOf(Properties[id].name, id, under, over, accumulates, style)
    private fun sumOf(name: String, id: Int, under: CssValue, over: CssValue, accumulates: Boolean, style: ComputedStyle): CssValue {
        val lists = name == "transform" || name == "filter" || name == "backdrop-filter" || name == "box-shadow" || name == "text-shadow" || isTransformList(under) && isTransformList(over)
        if (lists && !accumulates) {
            if (under.isKeyword("none")) return over
            if (over.isKeyword("none")) return under
            val c = if (name.endsWith("shadow")) ',' else ' '
            return ListValue(under.items(c) + over.items(c), c)
        }
        if (name == "scale" && !accumulates && !under.isKeyword("none") && !over.isKeyword("none")) {
            val x = scales(under); val y = scales(over)
            return scaleValue(DoubleArray(3) { x[it] * y[it] })
        }
        if (name in NOT_ADDED) return over
        return Mixer(id, 1.0, 1.0, style).property(under, over) ?: over
    }
    /** What stands at [t] when there is nothing between. */
    public fun step(id: Int, a: CssValue, b: CssValue, t: Double): CssValue {
        val name = if (id >= 0) Properties[id].name else ""
        if (name == "display" || name == "content-visibility") {
            val off = if (name == "display") "none" else "hidden"
            if (a.isKeyword(off) != b.isKeyword(off)) return if (t <= 0) a else if (t >= 1) b else if (a.isKeyword(off)) b else a
        }
        return if (t < 0.5) a else b
    }

    /** The same for a custom property with the syntax [p]. */
    public fun between(p: RegisteredProperty, a: CustomValue, b: CustomValue, t: Double, style: ComputedStyle): CustomValue? = custom(p, a, b) { x, y -> Mixer(-1, 1 - t, t, style).property(x, y) }
    public fun sum(p: RegisteredProperty, under: CustomValue, over: CustomValue, accumulates: Boolean, style: ComputedStyle): CustomValue = custom(p, under, over) { x, y -> sumOf("", -1, x, y, accumulates, style) } ?: over
    private fun custom(p: RegisteredProperty, a: CustomValue, b: CustomValue, f: (CssValue, CssValue) -> CssValue?): CustomValue? {
        if (p.syntax.isUniversal) return null
        val x = p.syntax.parse(a.tokens, ValueContext()) ?: return null; val y = p.syntax.parse(b.tokens, ValueContext()) ?: return null
        val text = (f(x, y) ?: return null).toString()
        return CustomValue(CssTokenizer.tokenize(text), text)
    }

    /** How far apart two values are, or null when that has no measure. */
    public fun canMix(id: Int, a: CssValue, b: CssValue, style: ComputedStyle): Boolean = between(id, a, b, 0.5, style) != null

    // ---- What a property takes ----

    private class Range(val min: Double, val max: Double, val isInteger: Boolean)
    private fun range(id: Int): Range {
        if (id < 0) return FREE
        return KNOWN.value[id]
    }
    private val FREE = Range(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, false)
    private val KNOWN = lazy {
        Array(Properties.computedCount) { id ->
            val p = Properties[id]
            fun takes(t: String) = ValueParser.parse(p, CssTokenizer.tokenize(t), ValueContext()) != null
            val isNumber = takes("1") && !takes("1px") || takes("1") && takes("3")
            val isInteger = isNumber && takes("1") && !takes("1.5") && !takes("1.5px")
            val low = if (takes("-1") || takes("-1px") || takes("-1%") || takes("-1deg")) Double.NEGATIVE_INFINITY else if (isInteger && !takes("0")) 1.0 else 0.0
            when {
                p.name.endsWith("opacity") || p.name == "shape-image-threshold" -> Range(0.0, 1.0, false)
                p.name == "font-weight" -> Range(1.0, 1000.0, false)
                p.name.endsWith("shadow") || p.name.endsWith("filter") || p.name == "transform" || p.name == "clip-path" || p.name == "shape-outside" || p.name.startsWith("offset-") || p.name == "clip" -> FREE
                else -> Range(low, Double.POSITIVE_INFINITY, isInteger)
            }
        }
    }

    /** Their numbers name something, so nothing stands between two of them. */
    private val JUMPING = setOf("grid-row-start", "grid-row-end", "grid-column-start", "grid-column-end", "grid-auto-rows", "grid-auto-columns", "initial-letter", "font-feature-settings", "math-depth")
    private val NOT_ADDED = setOf("font-weight", "font-stretch", "font-style", "font-variation-settings", "visibility")
    private val REPEATED = setOf("background-position-x", "background-position-y", "background-size", "mask-position", "mask-size", "stroke-dasharray")
    private val NOT_MIXED = setOf("url", "linear-gradient", "radial-gradient", "conic-gradient", "repeating-linear-gradient", "repeating-radial-gradient", "repeating-conic-gradient", "-webkit-gradient",
        "-webkit-linear-gradient", "-webkit-radial-gradient", "-webkit-repeating-linear-gradient", "-webkit-repeating-radial-gradient", "image-set", "-webkit-image-set", "cross-fade", "element", "counter", "counters", "attr", "symbols", "repeat")
    private val TRANSFORMS = setOf("matrix", "matrix3d", "translate", "translatex", "translatey", "translatez", "translate3d", "scale", "scalex", "scaley", "scalez", "scale3d", "rotate", "rotatex", "rotatey", "rotatez", "rotate3d", "skew", "skewx", "skewy", "perspective", MIXED)
    internal const val MIXED = "-kiteweb-between"

    private fun isTransformList(v: CssValue) = v.spaceItems.let { l -> l.isNotEmpty() && l.all { it is FunctionValue && it.name.lowercase() in TRANSFORMS } }
    private fun isColor(v: CssValue) = v is CssColor || v == Keyword.CURRENT_COLOR || v is ColorMix || v is RelativeColor || v is AlphaColor || v is LightDark || v is Keyword && Colors.isSystem(v.name)
    private fun isSize(v: CssValue) = v is Dimension && v.unit == "px" || v is Percentage || v is CalcValue
    private fun node(v: CssValue): CalcNode = when (v) { is CalcValue -> v.node; is Percentage -> CalcNode.Leaf(v.value, "%"); is Dimension -> CalcNode.Leaf(v.value, v.unit); else -> CalcNode.Leaf((v as NumberValue).value, "") }
    private fun scales(v: CssValue): DoubleArray { val i = v.spaceItems; val x = Matrix.number(i[0]); return doubleArrayOf(x, if (i.size > 1) Matrix.number(i[1]) else x, if (i.size > 2) Matrix.number(i[2]) else 1.0) }
    private fun scaleValue(d: DoubleArray): CssValue = ListValue.spaces(if (d[2] != 1.0) d.map { NumberValue(it) } else if (d[0] == d[1]) listOf(NumberValue(d[0])) else listOf(NumberValue(d[0]), NumberValue(d[1])))

    private class Mixer(val id: Int, val p: Double, val q: Double, val style: ComputedStyle) {
        val range = range(id)
        val name = if (id >= 0) Properties[id].name else ""
        val isSum = p == 1.0 && q == 1.0

        fun property(a: CssValue, b: CssValue): CssValue? {
            if (name in JUMPING) return null
            when (name) {
                "vertical-align" -> if (a != b) { val zero = Dimension.ZERO; val x = if (a.isKeyword("baseline")) zero else a; val y = if (b.isKeyword("baseline")) zero else b; return if (x is Keyword || y is Keyword) null else value(x, y) }
                "transform" -> return transforms(a, b)
                "filter", "backdrop-filter" -> return filters(a, b)
                "box-shadow", "text-shadow" -> return shadows(a, b)
                "translate" -> return translates(a, b)
                "scale" -> { if (a.isKeyword("none") && b.isKeyword("none")) return a; val one = NumberValue.ONE; val x = scales(if (a.isKeyword("none")) one else a); val y = scales(if (b.isKeyword("none")) one else b); return scaleValue(DoubleArray(3) { number(x[it], y[it], 1.0) }) }
                "rotate" -> return rotates(a, b)
                "visibility" -> { if (a == b) return a; if (!a.isKeyword("visible") && !b.isKeyword("visible")) return null; return if (p >= 1) a else if (q >= 1) b else Keyword.of("visible") }
                "aspect-ratio" -> return ratios(a, b)
                "font-style" -> return slants(a, b)
                "font-size-adjust" -> if (a is NumberValue && b is NumberValue) return NumberValue(max(0.0, number(a.value, b.value)))
                "z-index", "order" -> Unit
            }
            if (name == "" && isTransformList(a) && isTransformList(b)) return transforms(a, b)
            if (name in REPEATED) {
                if (a.isKeyword("none") || b.isKeyword("none")) return null
                val sep = if (name == "stroke-dasharray") (if (a is ListValue) a.separator else if (b is ListValue) b.separator else ',') else ','
                val x = a.items(sep); val y = b.items(sep)
                val n = x.size / gcd(x.size, y.size) * y.size
                if (n > 1000) return null
                val out = List(n) { value(x[it % x.size], y[it % y.size]) ?: return null }
                return if (out.size == 1) out[0] else ListValue(out, sep)
            }
            return value(a, b)
        }
        private fun gcd(a: Int, b: Int): Int { var x = a; var y = b; while (y != 0) { val t = x % y; x = y; y = t }; return max(1, x) }

        fun number(a: Double, b: Double, identity: Double = 0.0) = a * p + b * q + (1 - p - q) * identity
        private fun limited(v: Double): Double { val r = if (range.isInteger) floor(v + 0.5) else v; return r.coerceIn(range.min, range.max) }

        /** The usual rule: numbers by numbers, colors by colors, and lists item by item. */
        fun value(a: CssValue, b: CssValue, isFree: Boolean = false): CssValue? {
            val limit = !isFree
            if (a is NumberValue && b is NumberValue) return number(a.value, b.value).let { NumberValue(if (limit) limited(it) else it, limit && range.isInteger) }
            if (a is Dimension && b is Dimension && a.unit == b.unit) return number(a.value, b.value).let { Dimension(if (limit) max(range.min, it) else it, a.unit) }
            if (a is Percentage && b is Percentage) return number(a.value, b.value).let { Percentage(if (limit) max(range.min, it) else it) }
            if (isSize(a) && isSize(b)) return size(a, b, limit)
            if (isColor(a) && isColor(b)) return color(a, b)
            if (a is ListValue && b is ListValue && a.separator == b.separator && a.items.size == b.items.size) return ListValue(List(a.items.size) { value(a.items[it], b.items[it], isFree) ?: return null }, a.separator)
            if (a is FunctionValue && b is FunctionValue && a.name == b.name && a.name.lowercase() !in NOT_MIXED) {
                if (a.name == "path") return path(a, b)
                val x = a.argument; val y = b.argument
                if (x == null || y == null) return if (x == y) a else null
                return FunctionValue(a.name, value(x, y, true) ?: return null)
            }
            if (a == b && !(isSum && a is NumberValue)) return a
            return null
        }
        private fun size(a: CssValue, b: CssValue, limit: Boolean): CssValue {
            fun part(v: CssValue, k: Double): CalcNode = node(v).let { if (k == 1.0) it else CalcNode.Product(listOf(CalcNode.Leaf(k, ""), it)) }
            val n = Calc.simplify(CalcNode.Sum(listOf(part(a, p), part(b, q))))
            return Calc.toValue(CalcValue(n, CalcType.LENGTH, if (limit) range.min else Double.NEGATIVE_INFINITY), n) ?: CalcValue(n, CalcType.LENGTH, if (limit) range.min else Double.NEGATIVE_INFINITY)
        }
        private fun color(a: CssValue, b: CssValue): CssValue {
            if (a == b && !isSum) return a
            val x = style.color(a); val y = style.color(b)
            val legacy = x.isLegacy && y.isLegacy
            if (isSum) {
                val u = x.to(ColorSpace.SRGB); val v = y.to(ColorSpace.SRGB)
                val alpha = min(1.0, u.alpha + v.alpha)
                if (alpha <= 0) return CssColor.TRANSPARENT
                fun c(m: Double, n: Double) = ((m * u.alpha + n * v.alpha) / alpha).coerceIn(0.0, 1.0)
                return CssColor(ColorSpace.SRGB, c(u.a, v.a), c(u.b, v.b), c(u.c, v.c), alpha, true)
            }
            if (!legacy) return x.mix(y, q, ColorSpace.OKLAB)
            // Colors of the old kind are mixed with their alpha multiplied in, and stay in their range.
            val u = x.to(ColorSpace.SRGB); val v = y.to(ColorSpace.SRGB)
            val alpha = number(u.alpha, v.alpha).coerceIn(0.0, 1.0).let { if (it > 1 - 1e-9) 1.0 else it }
            if (alpha <= 0) return CssColor.TRANSPARENT
            fun c(m: Double, n: Double) = (number(m * u.alpha, n * v.alpha) / alpha).coerceIn(0.0, 1.0)
            return CssColor(ColorSpace.SRGB, c(u.a, v.a), c(u.b, v.b), c(u.c, v.c), alpha, true)
        }

        private fun ratios(a: CssValue, b: CssValue): CssValue? {
            if (a.spaceItems.any { it.isKeyword("auto") } || b.spaceItems.any { it.isKeyword("auto") }) return null
            fun r(v: CssValue): Double? { val i = v.spaceItems.filterIsInstance<NumberValue>(); val w = i.getOrNull(0)?.value ?: return null; val h = i.getOrNull(1)?.value ?: 1.0; return if (w > 0 && h > 0) w / h else null }
            return ListValue(listOf(NumberValue(exp(number(ln(r(a) ?: return null), ln(r(b) ?: return null)))), Slash, NumberValue.ONE), ' ')
        }
        private fun slants(a: CssValue, b: CssValue): CssValue? {
            if (a.isKeyword("italic") || b.isKeyword("italic")) return if (a == b) a else null
            fun deg(v: CssValue) = if (v.isKeyword("normal")) 0.0 else (v.spaceItems.getOrNull(1) as? Dimension)?.value ?: 14.0
            val d = number(deg(a), deg(b)).coerceIn(-90.0, 90.0)
            return if (d == 0.0) Keyword.NORMAL else if (d == 14.0) Keyword.of("oblique") else ListValue(listOf(Keyword.of("oblique"), Dimension(d, "deg")), ' ')
        }

        // ---- Shadows and filters ----

        private class Shadow(val color: CssValue, val lengths: List<Double>, val isInset: Boolean)
        private fun shadow(v: CssValue): Shadow { val i = v.spaceItems; return Shadow(i.firstOrNull { it !is Dimension && it !is NumberValue && it !is CalcValue && !it.isKeyword("inset") } ?: Keyword.CURRENT_COLOR, i.filter { it is Dimension || it is NumberValue || it is CalcValue }.map { Matrix.length(it, 0.0) }, i.any { it.isKeyword("inset") }) }
        private fun shadow(a: CssValue?, b: CssValue?): CssValue? {
            val x = a?.let { shadow(it) }; val y = b?.let { shadow(it) }
            if (x != null && y != null && x.isInset != y.isInset) return null
            val u = x ?: Shadow(CssColor.TRANSPARENT, emptyList(), y!!.isInset); val v = y ?: Shadow(CssColor.TRANSPARENT, emptyList(), u.isInset)
            val n = max(u.lengths.size, v.lengths.size)
            val out = ArrayList<CssValue>(); out.add(color(u.color, v.color))
            for (i in 0 until n) out.add(Dimension.px(number(u.lengths.getOrElse(i) { 0.0 }, v.lengths.getOrElse(i) { 0.0 }).let { if (i == 2) max(0.0, it) else it }))
            if (u.isInset) out.add(Keyword.of("inset"))
            return ListValue(out, ' ')
        }
        private fun shadows(a: CssValue, b: CssValue): CssValue? {
            val x = if (a.isKeyword("none")) emptyList() else a.commaItems; val y = if (b.isKeyword("none")) emptyList() else b.commaItems
            val n = max(x.size, y.size)
            if (n == 0) return a
            return ListValue.commas(List(n) { shadow(x.getOrNull(it), y.getOrNull(it)) ?: return null })
        }
        private fun filters(a: CssValue, b: CssValue): CssValue? {
            val x = if (a.isKeyword("none")) emptyList() else a.spaceItems; val y = if (b.isKeyword("none")) emptyList() else b.spaceItems
            val n = max(x.size, y.size)
            if (n == 0) return a
            return ListValue.spaces(List(n) {
                val u = x.getOrNull(it); val v = y.getOrNull(it)
                if (u != null && u !is FunctionValue || v != null && v !is FunctionValue) return if (a == b) a else null
                val name = ((u ?: v) as FunctionValue).name
                if (u != null && v != null && (v as FunctionValue).name != name) return null
                if (name == "drop-shadow") FunctionValue(name, shadow((u as FunctionValue?)?.argument, (v as FunctionValue?)?.argument) ?: return null)
                else {
                    val start = if (name == "brightness" || name == "contrast" || name == "opacity" || name == "saturate") 1.0 else 0.0
                    fun d(f: CssValue?): Double = (f as FunctionValue?)?.let { g -> if (g.argument == null) (if (name == "blur" || name == "hue-rotate") 0.0 else 1.0) else Matrix.number(g.argument) } ?: start
                    var r = number(d(u), d(v), start)
                    if (name != "hue-rotate") r = max(0.0, r)
                    if (name == "grayscale" || name == "sepia" || name == "invert" || name == "opacity") r = min(1.0, r)
                    FunctionValue(name, if (name == "blur") Dimension.px(r) else if (name == "hue-rotate") Dimension(r, "deg") else NumberValue(r))
                }
            })
        }

        // ---- Transforms ----

        private fun sized(a: CssValue?, b: CssValue?): CssValue = (a ?: Dimension.ZERO).let { x -> (b ?: Dimension.ZERO).let { y -> value(if (x is NumberValue) Dimension.px(x.value) else x, if (y is NumberValue) Dimension.px(y.value) else y, true) ?: y } }
        private fun translates(a: CssValue, b: CssValue): CssValue? {
            if (a.isKeyword("none") && b.isKeyword("none")) return a
            val x = if (a.isKeyword("none")) emptyList() else a.spaceItems; val y = if (b.isKeyword("none")) emptyList() else b.spaceItems
            val out = List(3) { sized(x.getOrNull(it), y.getOrNull(it)) }
            fun isZero(v: CssValue) = v is Dimension && v.value == 0.0
            return ListValue.spaces(if (!isZero(out[2])) out else if (!isZero(out[1])) out.take(2) else out.take(1))
        }
        private fun rotates(a: CssValue, b: CssValue): CssValue? {
            if (a.isKeyword("none") && b.isKeyword("none")) return a
            fun axis(v: CssValue): Pair<DoubleArray, Double>? {
                if (v.isKeyword("none")) return null
                val i = v.spaceItems
                val angle = i.firstOrNull { it is Dimension } ?: i.last()
                val rest = i.filter { it !== angle }
                val d = when { rest.size == 3 -> DoubleArray(3) { Matrix.number(rest[it]) }; rest.isEmpty() || rest[0].isKeyword("z") -> doubleArrayOf(0.0, 0.0, 1.0); rest[0].isKeyword("x") -> doubleArrayOf(1.0, 0.0, 0.0); else -> doubleArrayOf(0.0, 1.0, 0.0) }
                return d to Matrix.number(angle)
            }
            val (axis, angle) = turns(axis(a), axis(b))
            val deg = Dimension(angle, "deg")
            return when {
                axis[0] == 0.0 && axis[1] == 0.0 && axis[2] > 0 -> deg
                axis[1] == 0.0 && axis[2] == 0.0 && axis[0] == 1.0 -> ListValue(listOf(Keyword.of("x"), deg), ' ')
                axis[0] == 0.0 && axis[2] == 0.0 && axis[1] == 1.0 -> ListValue(listOf(Keyword.of("y"), deg), ' ')
                else -> ListValue(axis.map { NumberValue(it) } + deg, ' ')
            }
        }
        /** Turns around the same axis mix by their angle. Others go the shortest way on the sphere. */
        private fun turns(a: Pair<DoubleArray, Double>?, b: Pair<DoubleArray, Double>?): Pair<DoubleArray, Double> {
            fun unit(v: DoubleArray): DoubleArray { val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]); return if (l == 0.0) doubleArrayOf(0.0, 0.0, 1.0) else DoubleArray(3) { v[it] / l } }
            if (a == null || a.second == 0.0) return (b ?: a!!).let { it.first to number(0.0, it.second) }
            if (b == null || b.second == 0.0) return a.first to number(a.second, 0.0)
            val u = unit(a.first); val v = unit(b.first)
            if ((0..2).all { abs(u[it] - v[it]) < 1e-6 }) return a.first to number(a.second, b.second)
            fun quat(x: DoubleArray, deg: Double): DoubleArray { val h = deg * PI / 360; return doubleArrayOf(x[0] * sin(h), x[1] * sin(h), x[2] * sin(h), cos(h)) }
            val r = if (isSum) times(quat(u, a.second), quat(v, b.second)) else slerp(quat(u, a.second), quat(v, b.second), q)
            val w = r[3].coerceIn(-1.0, 1.0); val s = sqrt(1 - w * w)
            return if (s < 1e-9) doubleArrayOf(0.0, 0.0, 1.0) to 0.0 else doubleArrayOf(r[0] / s, r[1] / s, r[2] / s) to acos(w) * 360 / PI
        }

        private fun transforms(a: CssValue, b: CssValue): CssValue? {
            val x = if (a.isKeyword("none")) emptyList() else a.spaceItems.map { it as? FunctionValue ?: return null }
            val y = if (b.isKeyword("none")) emptyList() else b.spaceItems.map { it as? FunctionValue ?: return null }
            if (x.isEmpty() && y.isEmpty()) return a
            val out = ArrayList<CssValue>()
            val n = max(x.size, y.size)
            for (i in 0 until n) {
                val f = pair(x.getOrNull(i), y.getOrNull(i))
                if (f == null) {
                    // From here on only the matrices of the rest can be mixed, and these need the size of the box.
                    out.add(FunctionValue(MIXED, ListValue(listOf(ListValue.spaces(if (i < x.size) x.subList(i, x.size) else listOf(IDENTITY)), ListValue.spaces(if (i < y.size) y.subList(i, y.size) else listOf(IDENTITY)), NumberValue(p), NumberValue(q)), ',')))
                    break
                }
                out.add(f)
            }
            return ListValue.spaces(out)
        }
        private fun pair(a: FunctionValue?, b: FunctionValue?): FunctionValue? {
            val name = (a ?: b!!).name.lowercase(); val other = (b ?: a!!).name.lowercase()
            fun arg(f: FunctionValue?, i: Int): CssValue? = f?.argument?.commaItems?.getOrNull(i)
            fun n(f: FunctionValue?, i: Int, d: Double) = arg(f, i)?.let { Matrix.number(it) } ?: d
            fun fn(name: String, vararg v: CssValue) = FunctionValue(name, ListValue.commas(v.asList()))
            if (name == other) when (name) {
                "translatex", "translatey", "translatez" -> return fn(name, sized(arg(a, 0), arg(b, 0)))
                "scalex", "scaley", "scalez" -> return fn(name, NumberValue(number(n(a, 0, 1.0), n(b, 0, 1.0), 1.0)))
                "rotate", "rotatex", "rotatey", "rotatez" -> return fn(name, Dimension(number(n(a, 0, 0.0), n(b, 0, 0.0)), "deg"))
                "skewx", "skewy" -> return fn(name, Dimension(number(n(a, 0, 0.0), n(b, 0, 0.0)), "deg"))
                "skew" -> return fn(name, Dimension(number(n(a, 0, 0.0), n(b, 0, 0.0)), "deg"), Dimension(number(n(a, 1, 0.0), n(b, 1, 0.0)), "deg"))
                "perspective" -> {
                    // Half of the way between two eyes is by the inverse of the distance.
                    fun inv(f: FunctionValue?) = if (f == null || arg(f, 0).let { it == null || it is Keyword }) 0.0 else 1 / max(1.0, n(f, 0, 1.0))
                    val r = number(inv(a), inv(b))
                    return fn(name, if (r <= 0) Keyword.NONE else Dimension.px(1 / r))
                }
                "matrix", "matrix3d", MIXED -> return null
            }
            fun kind(s: String) = when { s.startsWith("translate") -> 1; s.startsWith("scale") -> 2; s.startsWith("rotate") -> 3; else -> 0 }
            val k = kind(name)
            if (k == 0 || k != kind(other)) return null
            val flat = !(name.endsWith("3d") || name.endsWith("z") || other.endsWith("3d") || other.endsWith("z"))
            when (k) {
                1 -> {
                    fun at(f: FunctionValue?, i: Int): CssValue? = when (f?.name?.lowercase()) { null -> null; "translatex" -> if (i == 0) arg(f, 0) else null; "translatey" -> if (i == 1) arg(f, 0) else null; "translatez" -> if (i == 2) arg(f, 0) else null; else -> arg(f, i) }
                    val v = Array(3) { sized(at(a, it), at(b, it)) }
                    return if (flat) fn("translate", v[0], v[1]) else fn("translate3d", *v)
                }
                2 -> {
                    fun at(f: FunctionValue?, i: Int): Double = when (f?.name?.lowercase()) { null -> 1.0; "scalex" -> if (i == 0) n(f, 0, 1.0) else 1.0; "scaley" -> if (i == 1) n(f, 0, 1.0) else 1.0; "scalez" -> if (i == 2) n(f, 0, 1.0) else 1.0; "scale" -> if (i == 0) n(f, 0, 1.0) else if (i == 1) n(f, 1, n(f, 0, 1.0)) else 1.0; else -> n(f, i, 1.0) }
                    val v = Array<CssValue>(3) { NumberValue(number(at(a, it), at(b, it), 1.0)) }
                    return if (flat) fn("scale", v[0], v[1]) else fn("scale3d", *v)
                }
                else -> {
                    fun at(f: FunctionValue?): Pair<DoubleArray, Double>? = when (f?.name?.lowercase()) { null -> null; "rotatex" -> doubleArrayOf(1.0, 0.0, 0.0) to n(f, 0, 0.0); "rotatey" -> doubleArrayOf(0.0, 1.0, 0.0) to n(f, 0, 0.0); "rotate3d" -> doubleArrayOf(n(f, 0, 0.0), n(f, 1, 0.0), n(f, 2, 0.0)) to n(f, 3, 0.0); else -> doubleArrayOf(0.0, 0.0, 1.0) to n(f, 0, 0.0) }
                    val (axis, angle) = turns(at(a), at(b))
                    return fn("rotate3d", NumberValue(axis[0]), NumberValue(axis[1]), NumberValue(axis[2]), Dimension(angle, "deg"))
                }
            }
        }

        // ---- Paths ----

        private fun path(a: FunctionValue, b: FunctionValue): CssValue? {
            fun rule(f: FunctionValue) = (f.argument!!.commaItems.firstOrNull { it is Keyword } as? Keyword)?.name ?: "nonzero"
            fun text(f: FunctionValue) = (f.argument!!.commaItems.firstOrNull { it is StringValue } as? StringValue)?.text ?: ""
            if (rule(a) != rule(b)) return null
            val t = PathText.mix(text(a), text(b), p, q) ?: return null
            return FunctionValue("path", ListValue.commas((if (rule(a) == "nonzero") emptyList() else listOf(Keyword.of(rule(a)))) + StringValue(t)))
        }
    }
    private val IDENTITY = FunctionValue("scale", NumberValue.ONE)

    // ---- Matrices ----

    internal fun mixMatrices(a: Matrix, b: Matrix, p: Double, q: Double): Matrix {
        val sum = p == 1.0 && q == 1.0
        fun n(x: Double, y: Double, one: Double = 0.0) = x * p + y * q + (1 - p - q) * one
        if (a.isFlat && b.isFlat) {
            val x = Flat.of(a); val y = Flat.of(b)
            if (x == null || y == null) return if (q < 0.5) a else b
            if (x.sx < 0 && y.sy < 0 || x.sy < 0 && y.sx < 0) { x.sx = -x.sx; x.sy = -x.sy; x.angle += if (x.angle < 0) 180 else -180 }
            if (x.angle == 0.0) x.angle = 360.0
            if (y.angle == 0.0) y.angle = 360.0
            if (abs(x.angle - y.angle) > 180 && !sum) { if (x.angle > y.angle) x.angle -= 360 else y.angle -= 360 }
            val r = n(x.angle, y.angle) * PI / 180
            val m = DoubleArray(4) { n(x.m[it], y.m[it], if (it == 0 || it == 3) 1.0 else 0.0) }
            val c = cos(r); val s = sin(r)
            // The turn comes after the rest, and the scale first.
            val sx = n(x.sx, y.sx, 1.0); val sy = n(x.sy, y.sy, 1.0)
            var o = Matrix.translate(n(x.tx, y.tx), n(x.ty, y.ty)) * Matrix.flat(m[0], m[1], m[2], m[3], 0.0, 0.0) * Matrix.flat(c, s, -s, c, 0.0, 0.0)
            o *= Matrix.scale(sx, sy)
            return o
        }
        val x = Deep.of(a); val y = Deep.of(b)
        if (x == null || y == null) return if (q < 0.5) a else b
        val persp = DoubleArray(4) { n(x.perspective[it], y.perspective[it], if (it == 3) 1.0 else 0.0) }
        val r = DoubleArray(16); for (i in 0..3) r[i * 5] = 1.0
        for (i in 0..3) r[i * 4 + 3] = persp[i]
        var m = Matrix(r) * Matrix.translate(n(x.translate[0], y.translate[0]), n(x.translate[1], y.translate[1]), n(x.translate[2], y.translate[2]))
        val z = if (sum) times(x.quaternion, y.quaternion) else slerp(x.quaternion, y.quaternion, q)
        val (i, j, k, w) = z.toList()
        m *= Matrix(doubleArrayOf(1 - 2 * (j * j + k * k), 2 * (i * j + k * w), 2 * (i * k - j * w), 0.0, 2 * (i * j - k * w), 1 - 2 * (i * i + k * k), 2 * (j * k + i * w), 0.0, 2 * (i * k + j * w), 2 * (j * k - i * w), 1 - 2 * (i * i + j * j), 0.0, 0.0, 0.0, 0.0, 1.0))
        val skew = DoubleArray(3) { n(x.skew[it], y.skew[it]) }
        fun shear(at: Int, v: Double) { if (v != 0.0) m *= Matrix(Matrix.IDENTITY.m.copyOf().also { it[at] = v }) }
        shear(9, skew[2]); shear(8, skew[1]); shear(4, skew[0])
        return m * Matrix.scale(n(x.scale[0], y.scale[0], 1.0), n(x.scale[1], y.scale[1], 1.0), n(x.scale[2], y.scale[2], 1.0))
    }

    private fun times(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1], a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
        a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3], a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2])
    private fun slerp(a: DoubleArray, b0: DoubleArray, t: Double): DoubleArray {
        var dot = (0..3).sumOf { a[it] * b0[it] }
        val b = if (dot < 0) DoubleArray(4) { -b0[it] } else b0
        dot = min(1.0, abs(dot))
        if (dot > 1 - 1e-12) return a
        val o = acos(dot); val w = sin(t * o) / sqrt(1 - dot * dot); val v = cos(t * o) - dot * w
        return DoubleArray(4) { a[it] * v + b[it] * w }
    }

    /** A flat matrix as a move, a scale, a turn and the rest. */
    private class Flat(var tx: Double, var ty: Double, var sx: Double, var sy: Double, var angle: Double, val m: DoubleArray) {
        companion object {
            fun of(x: Matrix): Flat? {
                // The rest [k] is a shear that stands before the turn, so all four parts are found by turning back.
                val a = x.m[0]; val b = x.m[1]; val c = x.m[4]; val d = x.m[5]
                if (a * d - b * c == 0.0) return null
                var sx = sqrt(a * a + b * b); var sy = sqrt(c * c + d * d)
                if (a * d - b * c < 0) { if (a < d) sx = -sx else sy = -sy }
                var r0 = a / sx; var r1 = b / sx; val r2 = c / sy; val r3 = d / sy
                val angle = atan2(r1, r0)
                r0 = cos(-angle); r1 = sin(-angle)
                val u = a / sx; val v = b / sx
                // m * turn = what is left without the scale.
                val m = doubleArrayOf(u * r0 + r2 * r1, v * r0 + r3 * r1, -u * r1 + r2 * r0, -v * r1 + r3 * r0)
                return Flat(x.m[12], x.m[13], sx, sy, angle * 180 / PI, m)
            }
        }
    }

    private class Deep(val translate: DoubleArray, val scale: DoubleArray, val skew: DoubleArray, val perspective: DoubleArray, val quaternion: DoubleArray) {
        companion object {
            fun of(x: Matrix): Deep? {
                if (x.m[15] == 0.0) return null
                val m = DoubleArray(16) { x.m[it] / x.m[15] }
                val flat = m.copyOf(); for (i in 0..2) flat[i * 4 + 3] = 0.0; flat[15] = 1.0
                val back = Matrix(flat).inverse() ?: return null
                val rhs = doubleArrayOf(m[3], m[7], m[11], m[15])
                // The perspective times the flat matrix gives the last row.
                val persp = if (rhs[0] != 0.0 || rhs[1] != 0.0 || rhs[2] != 0.0) DoubleArray(4) { c -> (0..3).sumOf { back.m[c * 4 + it] * rhs[it] } } else doubleArrayOf(0.0, 0.0, 0.0, 1.0)
                val t = doubleArrayOf(m[12], m[13], m[14])
                val row = Array(3) { i -> DoubleArray(3) { m[i * 4 + it] } }
                val s = DoubleArray(3); val k = DoubleArray(3)
                fun len(v: DoubleArray) = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
                fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
                fun norm(i: Int) { val l = len(row[i]); if (l != 0.0) for (j in 0..2) row[i][j] /= l }
                fun less(i: Int, j: Int, f: Double) { for (n in 0..2) row[i][n] -= f * row[j][n] }
                s[0] = len(row[0]); norm(0)
                k[0] = dot(row[0], row[1]); less(1, 0, k[0])
                s[1] = len(row[1]); norm(1); if (s[1] != 0.0) k[0] /= s[1]
                k[1] = dot(row[0], row[2]); less(2, 0, k[1]); k[2] = dot(row[1], row[2]); less(2, 1, k[2])
                s[2] = len(row[2]); norm(2); if (s[2] != 0.0) { k[1] /= s[2]; k[2] /= s[2] }
                val p = doubleArrayOf(row[1][1] * row[2][2] - row[1][2] * row[2][1], row[1][2] * row[2][0] - row[1][0] * row[2][2], row[1][0] * row[2][1] - row[1][1] * row[2][0])
                if (dot(row[0], p) < 0) for (i in 0..2) { s[i] = -s[i]; for (j in 0..2) row[i][j] = -row[i][j] }
                val (a, b, c) = row
                val z = doubleArrayOf(0.5 * sqrt(max(1 + a[0] - b[1] - c[2], 0.0)), 0.5 * sqrt(max(1 - a[0] + b[1] - c[2], 0.0)), 0.5 * sqrt(max(1 - a[0] - b[1] + c[2], 0.0)), 0.5 * sqrt(max(1 + a[0] + b[1] + c[2], 0.0)))
                if (c[1] > b[2]) z[0] = -z[0]
                if (a[2] > c[0]) z[1] = -z[1]
                if (b[0] > a[1]) z[2] = -z[2]
                // The rows here are the columns of the matrix, so the turn goes the other way.
                return Deep(t, s, k, persp, doubleArrayOf(-z[0], -z[1], -z[2], z[3]))
            }
        }
    }
}

/** The `d` of a path as commands with whole coordinates, so that two paths can be compared. */
internal object PathText {
    private class Command(val letter: Char, val n: DoubleArray)
    private val COUNT = mapOf('M' to 2, 'L' to 2, 'H' to 1, 'V' to 1, 'C' to 6, 'S' to 4, 'Q' to 4, 'T' to 2, 'A' to 7, 'Z' to 0)

    private fun parse(t: String): List<Command>? {
        val out = ArrayList<Command>()
        var i = 0
        fun gap() { while (i < t.length && (t[i].isWhitespace() || t[i] == ',')) i++ }
        fun number(isFlag: Boolean): Double? {
            gap()
            if (i >= t.length) return null
            if (isFlag) return when (t[i]) { '0' -> { i++; 0.0 } '1' -> { i++; 1.0 } else -> null }
            val s = i
            if (t[i] == '+' || t[i] == '-') i++
            var dot = false
            while (i < t.length && (t[i].isDigit() || t[i] == '.' && !dot)) { if (t[i] == '.') dot = true; i++ }
            if (i < t.length && (t[i] == 'e' || t[i] == 'E')) { val b = i; i++; if (i < t.length && (t[i] == '+' || t[i] == '-')) i++; if (i < t.length && t[i].isDigit()) while (i < t.length && t[i].isDigit()) i++ else i = b }
            return t.substring(s, i).toDoubleOrNull()
        }
        var x = 0.0; var y = 0.0; var sx = 0.0; var sy = 0.0
        var letter = ' '
        while (true) {
            gap()
            if (i >= t.length) return out
            if (t[i].uppercaseChar() in COUNT) letter = t[i++] else if (letter == ' ' || letter.uppercaseChar() == 'Z') return null
            val up = letter.uppercaseChar(); val isRelative = letter != up
            val n = DoubleArray(COUNT[up]!!) { number(up == 'A' && (it == 3 || it == 4)) ?: return null }
            if (isRelative) when (up) { 'H' -> n[0] += x; 'V' -> n[0] += y; 'A' -> { n[5] += x; n[6] += y } else -> for (k in n.indices) n[k] += if (k % 2 == 0) x else y }
            when (up) { 'H' -> x = n[0]; 'V' -> y = n[0]; 'Z' -> { x = sx; y = sy } else -> { x = n[n.size - 2]; y = n[n.size - 1] } }
            if (up == 'M') { sx = x; sy = y; letter = if (isRelative) 'l' else 'L' }
            out.add(Command(up, n))
        }
    }
    fun mix(a: String, b: String, p: Double, q: Double): String? {
        val x = parse(a) ?: return null; val y = parse(b) ?: return null
        if (x.size != y.size || x.indices.any { x[it].letter != y[it].letter }) return null
        return buildString {
            for (i in x.indices) {
                if (i > 0) append(' ')
                append(x[i].letter)
                for (k in x[i].n.indices) { val v = if (x[i].letter == 'A' && (k == 3 || k == 4)) (if (x[i].n[k] != 0.0 && p != 0.0 || y[i].n[k] != 0.0 && q != 0.0) 1.0 else 0.0) else x[i].n[k] * p + y[i].n[k] * q; append(' ').append(CssToken.formatNumber(v)) }
            }
        }
    }
}

/** How a time between 0 and 1 becomes a place between two keyframes. */
@InternalKiteWebApi
public abstract class Easing(private val text: String) {
    /** [isBefore] is true in the time before an animation, where a jump at the very start has not happened. */
    public abstract fun at(t: Double, isBefore: Boolean = false): Double
    override fun toString(): String = text

    private class Bezier(val x1: Double, val y1: Double, val x2: Double, val y2: Double, text: String) : Easing(text) {
        private fun curve(a: Double, b: Double, t: Double) = ((1 - 3 * b + 3 * a) * t + (3 * b - 6 * a)) * t * t + 3 * a * t
        override fun at(t: Double, isBefore: Boolean): Double {
            if (t <= 0) return if (t == 0.0) 0.0 else if (x1 > 0) t * y1 / x1 else if (y1 == 0.0 && x2 > 0) t * y2 / x2 else 0.0
            if (t >= 1) return if (t == 1.0) 1.0 else if (x2 < 1) 1 + (t - 1) * (y2 - 1) / (x2 - 1) else if (y2 == 1.0 && x1 < 1) 1 + (t - 1) * (y1 - 1) / (x1 - 1) else 1.0
            var lo = 0.0; var hi = 1.0; var s = t
            for (i in 0 until 60) { val x = curve(x1, x2, s); if (abs(x - t) < 1e-12) break; if (x < t) lo = s else hi = s; s = (lo + hi) / 2 }
            return curve(y1, y2, s)
        }
    }
    private class Steps(val count: Int, val jumps: String, text: String) : Easing(text) {
        override fun at(t: Double, isBefore: Boolean): Double {
            val n = when (jumps) { "jump-none" -> count - 1; "jump-both" -> count + 1; else -> count }
            var s = floor(t * count + 1e-12)
            if (jumps == "jump-start" || jumps == "start" || jumps == "jump-both") s++
            if (isBefore && abs(t * count - floor(t * count + 0.5)) < 1e-12) s--
            if (t >= 0 && s < 0) s = 0.0
            if (t <= 1 && s > n) s = n.toDouble()
            return s / n
        }
    }
    private class Points(val x: DoubleArray, val y: DoubleArray, text: String) : Easing(text) {
        override fun at(t: Double, isBefore: Boolean): Double {
            if (x.size == 1) return y[0]
            var i = x.indexOfLast { it <= t }
            if (i < 0) i = 0
            if (i == x.size - 1) { if (x[i] == t || x[i - 1] == x[i]) return y[i]; i-- }
            return if (x[i + 1] == x[i]) y[i + 1] else y[i] + (y[i + 1] - y[i]) * (t - x[i]) / (x[i + 1] - x[i])
        }
    }
    private object Linear : Easing("linear") { override fun at(t: Double, isBefore: Boolean) = t }

    public companion object {
        public val LINEAR: Easing = Linear
        public val EASE: Easing = Bezier(0.25, 0.1, 0.25, 1.0, "ease")

        /** Reads what a script gives, or null for no easing. */
        public fun parse(text: String): Easing? {
            val v = ValueParser.parse(Properties[P.ANIMATION_TIMING_FUNCTION], CssTokenizer.tokenize(text), ValueContext()) ?: return null
            return if (v is WideKeyword || v is TokenValue || v is ListValue && v.separator == ',') null else of(v)
        }
        public fun of(v: CssValue): Easing {
            val text = v.toString()
            if (v is FunctionValue) {
                val a = v.argument?.commaItems ?: emptyList()
                when (v.name) {
                    "cubic-bezier" -> { val n = a.map { Matrix.number(it) }; if (n.size == 4) return if (n[0] == n[1] && n[2] == n[3]) object : Easing(text) { override fun at(t: Double, isBefore: Boolean) = t } else Bezier(n[0], n[1], n[2], n[3], text) }
                    "steps" -> return Steps(max(1, Matrix.number(a.getOrNull(0)).toInt()), (a.getOrNull(1) as? Keyword)?.name ?: "end", text)
                    "linear" -> {
                        val x = ArrayList<Double>(); val y = ArrayList<Double>()
                        for (i in a) { val s = i.spaceItems; val at = s.filterIsInstance<Percentage>().map { it.value / 100 }; val o = Matrix.number(s.first { it !is Percentage }); if (at.isEmpty()) { x.add(Double.NaN); y.add(o) } else for (p in at) { x.add(p); y.add(o) } }
                        if (x.isEmpty()) return Linear
                        if (x[0].isNaN()) x[0] = 0.0
                        if (x.last().isNaN()) x[x.size - 1] = 1.0
                        var most = Double.NEGATIVE_INFINITY
                        for (i in x.indices) if (!x[i].isNaN()) { most = max(most, x[i]); x[i] = most }
                        var i = 0
                        while (i < x.size) { if (x[i].isNaN()) { var e = i; while (x[e].isNaN()) e++; val from = x[i - 1]; for (k in i until e) x[k] = from + (x[e] - from) * (k - i + 1) / (e - i + 1); i = e }; i++ }
                        return Points(x.toDoubleArray(), y.toDoubleArray(), text)
                    }
                }
            }
            return when ((v as? Keyword)?.name) {
                "linear" -> Linear; "ease-in" -> Bezier(0.42, 0.0, 1.0, 1.0, text); "ease-out" -> Bezier(0.0, 0.0, 0.58, 1.0, text); "ease-in-out" -> Bezier(0.42, 0.0, 0.58, 1.0, text)
                "step-start" -> Steps(1, "start", "steps(1, start)"); "step-end" -> Steps(1, "end", "steps(1)")
                else -> EASE
            }
        }
    }
}
