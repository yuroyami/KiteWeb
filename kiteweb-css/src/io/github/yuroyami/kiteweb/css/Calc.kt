package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.CssTokenType
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import kotlin.math.*

/** What a calculation gives: the power of each kind of unit. */
@InternalKiteWebApi
public class CalcType internal constructor(private val powers: IntArray) {
    internal fun times(other: CalcType, sign: Int) = CalcType(IntArray(SIZE) { powers[it] + sign * other.powers[it] })
    override fun equals(other: Any?): Boolean = other is CalcType && other.powers.contentEquals(powers)
    override fun hashCode(): Int = powers.contentHashCode()
    public val isNumber: Boolean get() = powers.all { it == 0 }

    public companion object {
        internal const val SIZE = 7
        private fun of(at: Int) = CalcType(IntArray(SIZE) { if (it == at) 1 else 0 })
        public val NUMBER: CalcType = CalcType(IntArray(SIZE))
        public val LENGTH: CalcType = of(0)
        public val ANGLE: CalcType = of(1)
        public val TIME: CalcType = of(2)
        public val FREQUENCY: CalcType = of(3)
        public val RESOLUTION: CalcType = of(4)
        public val FLEX: CalcType = of(5)
        public val PERCENT: CalcType = of(6)
        public fun ofUnit(unit: String): CalcType? = when (unit) {
            "deg", "grad", "rad", "turn" -> ANGLE
            "s", "ms" -> TIME
            "hz", "khz" -> FREQUENCY
            "dpi", "dpcm", "dppx", "x" -> RESOLUTION
            "fr" -> FLEX
            in Units.LENGTHS -> LENGTH
            else -> null
        }
    }
}

@InternalKiteWebApi
public object Units {
    public val LENGTHS: Set<String> = ("px cm mm q in pt pc em rem ex rex ch rch cap rcap ic ric lh rlh vw vh vi vb vmin vmax svw svh svi svb svmin svmax lvw lvh lvi lvb lvmin lvmax " +
        "dvw dvh dvi dvb dvmin dvmax cqw cqh cqi cqb cqmin cqmax").split(' ').toHashSet()

    /** How many of the main unit of its kind (px, deg, s, hz, dppx) one [unit] is, or NaN for a relative one. */
    public fun factor(unit: String): Double = when (unit) {
        "px", "deg", "s", "hz", "dppx", "x", "fr" -> 1.0
        "cm" -> 96 / 2.54; "mm" -> 96 / 25.4; "q" -> 96 / 101.6; "in" -> 96.0; "pt" -> 96 / 72.0; "pc" -> 16.0
        "grad" -> 0.9; "rad" -> 180 / PI; "turn" -> 360.0
        "ms" -> 0.001; "khz" -> 1000.0
        "dpi" -> 1 / 96.0; "dpcm" -> 2.54 / 96
        else -> Double.NaN
    }
    public fun main(type: CalcType?): String = when (type) { CalcType.ANGLE -> "deg"; CalcType.TIME -> "s"; CalcType.FREQUENCY -> "hz"; CalcType.RESOLUTION -> "dppx"; CalcType.FLEX -> "fr"; else -> "px" }
}

/** One part of a calculation. */
@InternalKiteWebApi
public sealed class CalcNode {
    public class Leaf(public val value: Double, /** The unit, `%`, or nothing for a number. */ public val unit: String) : CalcNode()

    /** A name that gets its number later: a channel of a relative color, or a function such as `sibling-index()`. */
    public class Name(public val name: String) : CalcNode()
    public class Sum(public val parts: List<CalcNode>) : CalcNode()
    public class Product(public val parts: List<CalcNode>) : CalcNode()
    public class Negate(public val of: CalcNode) : CalcNode()
    public class Invert(public val of: CalcNode) : CalcNode()
    public class Call(public val name: String, public val args: List<CalcNode>, /** The first word of `round()`, or `none` marks of `clamp()`. */ public val word: String? = null) : CalcNode()
}

/** Gives a unit or a name its value while a calculation is simplified. */
@InternalKiteWebApi
public fun interface CalcResolver { public fun resolve(value: Double, unit: String): Double? }

@InternalKiteWebApi
public object Calc {
    private val FUNCTIONS = setOf("calc", "-webkit-calc", "min", "max", "clamp", "round", "mod", "rem", "sin", "cos", "tan", "asin", "acos", "atan", "atan2", "pow", "sqrt", "hypot", "log", "exp", "abs", "sign", "progress")
    public fun isMath(t: CssToken): Boolean = t.type == CssTokenType.FUNCTION && t.text.lowercase() in FUNCTIONS

    private const val MAX_DEPTH = 100
    private class Bad : RuntimeException()
    private class Typed(val node: CalcNode, val type: CalcType)

    /** Reads a math function. [percentAs] is what a percentage stands for, [names] are the channels it may use. */
    public fun parse(token: CssToken, percentAs: CalcType?, names: Set<String> = emptySet()): Pair<CalcNode, CalcType>? = try {
        val t = Reader(percentAs, names).call(token, 0)
        simplify(t.node) to t.type
    } catch (_: Bad) { null }

    private class Reader(val percentAs: CalcType?, val names: Set<String>) {
        fun split(tokens: List<CssToken>): List<List<CssToken>> {
            val out = ArrayList<List<CssToken>>()
            var from = 0
            for (i in tokens.indices) if (tokens[i].type == CssTokenType.COMMA) { out.add(tokens.subList(from, i)); from = i + 1 }
            out.add(tokens.subList(from, tokens.size))
            return out
        }

        fun call(t: CssToken, depth: Int): Typed {
            if (depth > MAX_DEPTH) throw Bad()
            val name = t.text.lowercase().removePrefix("-webkit-")
            val parts = split(t.children)
            fun arg(i: Int) = sum(parts.getOrNull(i) ?: throw Bad(), depth + 1)
            fun count(range: IntRange) { if (parts.size !in range) throw Bad() }
            fun number(i: Int) = arg(i).also { if (!it.type.isNumber) throw Bad() }
            fun same(all: List<Typed>): CalcType { if (all.any { it.type != all[0].type }) throw Bad(); return all[0].type }
            return when (name) {
                "calc" -> { count(1..1); arg(0) }
                "min", "max", "hypot" -> { val all = parts.indices.map { arg(it) }; Typed(CalcNode.Call(name, all.map { it.node }), same(all)) }
                "clamp" -> {
                    count(3..3)
                    val isNone = parts.map { p -> p.filter { it.type != CssTokenType.SPACE }.let { it.size == 1 && it[0].isIdent("none") } }
                    if (isNone[1]) throw Bad()
                    val all = parts.indices.filter { !isNone[it] }.map { arg(it) }
                    val type = same(all)
                    if (isNone[0] && isNone[2]) all[0]
                    else if (isNone[0]) Typed(CalcNode.Call("clamp", all.map { it.node }, "none-first"), type)
                    else if (isNone[2]) Typed(CalcNode.Call("clamp", all.map { it.node }, "none-last"), type)
                    else Typed(CalcNode.Call(name, all.map { it.node }), type)
                }
                "round" -> {
                    val first = parts[0].filter { it.type != CssTokenType.SPACE }
                    val word = first.singleOrNull()?.takeIf { it.type == CssTokenType.IDENT }?.text?.lowercase()?.takeIf { it in ROUNDS }
                    val rest = if (word == null) parts else parts.drop(1)
                    if (rest.size !in 1..2) throw Bad()
                    val all = rest.map { sum(it, depth + 1) }
                    if (all.size == 1 && !all[0].type.isNumber) throw Bad()
                    Typed(CalcNode.Call(name, all.map { it.node }, word.takeIf { it != "nearest" }), same(all))
                }
                "mod", "rem" -> { count(2..2); val all = listOf(arg(0), arg(1)); Typed(CalcNode.Call(name, all.map { it.node }), same(all)) }
                "sin", "cos", "tan" -> { count(1..1); val a = arg(0); if (!a.type.isNumber && a.type != CalcType.ANGLE) throw Bad(); Typed(CalcNode.Call(name, listOf(a.node)), CalcType.NUMBER) }
                "asin", "acos", "atan" -> { count(1..1); Typed(CalcNode.Call(name, listOf(number(0).node)), CalcType.ANGLE) }
                "atan2" -> { count(2..2); val all = listOf(arg(0), arg(1)); same(all); Typed(CalcNode.Call(name, all.map { it.node }), CalcType.ANGLE) }
                "pow" -> { count(2..2); Typed(CalcNode.Call(name, listOf(number(0).node, number(1).node)), CalcType.NUMBER) }
                "sqrt", "exp" -> { count(1..1); Typed(CalcNode.Call(name, listOf(number(0).node)), CalcType.NUMBER) }
                "log" -> { count(1..2); Typed(CalcNode.Call(name, parts.indices.map { number(it).node }), CalcType.NUMBER) }
                "abs" -> { count(1..1); val a = arg(0); Typed(CalcNode.Call(name, listOf(a.node)), a.type) }
                "sign" -> { count(1..1); Typed(CalcNode.Call(name, listOf(arg(0).node)), CalcType.NUMBER) }
                "progress" -> { count(3..3); val all = parts.indices.map { arg(it) }; same(all); Typed(CalcNode.Call(name, all.map { it.node }), CalcType.NUMBER) }
                else -> throw Bad()
            }
        }

        fun sum(tokens: List<CssToken>, depth: Int): Typed {
            if (depth > MAX_DEPTH) throw Bad()
            var i = 0
            fun space(): Boolean { var any = false; while (tokens.getOrNull(i)?.type == CssTokenType.SPACE) { i++; any = true }; return any }
            fun product(): Typed {
                val parts = ArrayList<CalcNode>()
                var type = value(tokens.getOrNull(i++) ?: throw Bad(), depth).also { parts.add(it.node) }.type
                while (true) {
                    val at = i
                    space()
                    val t = tokens.getOrNull(i)
                    if (t == null || !t.isDelim('*') && !t.isDelim('/')) { i = at; break }
                    i++; space()
                    val v = value(tokens.getOrNull(i++) ?: throw Bad(), depth)
                    if (t.isDelim('*')) { type = type.times(v.type, 1); parts.add(v.node) } else { type = type.times(v.type, -1); parts.add(CalcNode.Invert(v.node)) }
                }
                return if (parts.size == 1) Typed(parts[0], type) else Typed(CalcNode.Product(parts), type)
            }
            space()
            val first = product()
            val parts = arrayListOf(first.node)
            while (true) {
                val spaced = space()
                val t = tokens.getOrNull(i) ?: break
                if (!spaced || !t.isDelim('+') && !t.isDelim('-')) throw Bad()
                i++
                if (!space()) throw Bad()
                val v = product()
                if (v.type != first.type) throw Bad()
                parts.add(if (t.isDelim('+')) v.node else CalcNode.Negate(v.node))
            }
            return if (parts.size == 1) first else Typed(CalcNode.Sum(parts), first.type)
        }

        fun value(t: CssToken, depth: Int): Typed = when (t.type) {
            CssTokenType.NUMBER -> Typed(CalcNode.Leaf(t.number, ""), CalcType.NUMBER)
            CssTokenType.PERCENTAGE -> Typed(CalcNode.Leaf(t.number, "%"), percentAs ?: throw Bad())
            CssTokenType.DIMENSION -> { val unit = t.text.lowercase(); Typed(CalcNode.Leaf(t.number, unit), CalcType.ofUnit(unit) ?: throw Bad()) }
            CssTokenType.ROUND -> sum(t.children, depth + 1)
            CssTokenType.FUNCTION -> if (isMath(t)) call(t, depth + 1) else if (t.text.lowercase() in SIBLINGS && t.children.all { it.type == CssTokenType.SPACE }) Typed(CalcNode.Name(t.text.lowercase() + "()"), CalcType.NUMBER) else throw Bad()
            CssTokenType.IDENT -> when (val n = t.text.lowercase()) {
                "pi" -> Typed(CalcNode.Leaf(PI, ""), CalcType.NUMBER)
                "e" -> Typed(CalcNode.Leaf(E, ""), CalcType.NUMBER)
                "infinity" -> Typed(CalcNode.Leaf(Double.POSITIVE_INFINITY, ""), CalcType.NUMBER)
                "-infinity" -> Typed(CalcNode.Leaf(Double.NEGATIVE_INFINITY, ""), CalcType.NUMBER)
                "nan" -> Typed(CalcNode.Leaf(Double.NaN, ""), CalcType.NUMBER)
                else -> if (n in names) Typed(CalcNode.Name(n), CalcType.NUMBER) else throw Bad()
            }
            else -> throw Bad()
        }
    }
    private val ROUNDS = setOf("nearest", "up", "down", "to-zero")
    private val SIBLINGS = setOf("sibling-index", "sibling-count")

    /** Folds everything that can be computed. [resolver] turns a unit into the main unit of its kind, and a name into a number. */
    public fun simplify(node: CalcNode, resolver: CalcResolver? = null): CalcNode = when (node) {
        is CalcNode.Leaf -> {
            val factor = if (node.unit == "" || node.unit == "%") Double.NaN else Units.factor(node.unit)
            when {
                node.unit == "" -> node
                !factor.isNaN() -> { val main = Units.main(CalcType.ofUnit(node.unit)); if (main == node.unit) node else CalcNode.Leaf(node.value * factor, main) }
                else -> resolver?.resolve(node.value, node.unit)?.let { CalcNode.Leaf(it, "px") } ?: node
            }
        }
        is CalcNode.Name -> resolver?.resolve(1.0, node.name)?.let { CalcNode.Leaf(it, "") } ?: node
        is CalcNode.Negate -> when (val x = simplify(node.of, resolver)) {
            is CalcNode.Leaf -> CalcNode.Leaf(-x.value, x.unit)
            is CalcNode.Negate -> x.of
            else -> CalcNode.Negate(x)
        }
        is CalcNode.Invert -> when (val x = simplify(node.of, resolver)) {
            is CalcNode.Leaf -> if (x.unit == "") CalcNode.Leaf(1 / x.value, "") else CalcNode.Invert(x)
            is CalcNode.Invert -> x.of
            else -> CalcNode.Invert(x)
        }
        is CalcNode.Sum -> {
            val parts = ArrayList<CalcNode>()
            for (p in node.parts) when (val x = simplify(p, resolver)) { is CalcNode.Sum -> parts.addAll(x.parts); else -> parts.add(x) }
            val out = ArrayList<CalcNode>()
            for (p in parts) {
                val at = if (p is CalcNode.Leaf) out.indexOfFirst { it is CalcNode.Leaf && it.unit == p.unit } else -1
                if (at < 0) out.add(p) else out[at] = CalcNode.Leaf((out[at] as CalcNode.Leaf).value + (p as CalcNode.Leaf).value, p.unit)
            }
            if (out.size == 1) out[0] else CalcNode.Sum(out)
        }
        is CalcNode.Product -> product(node, resolver)
        is CalcNode.Call -> call(node, resolver)
    }

    private fun product(node: CalcNode.Product, resolver: CalcResolver?): CalcNode {
        val parts = ArrayList<CalcNode>()
        for (p in node.parts) when (val x = simplify(p, resolver)) { is CalcNode.Product -> parts.addAll(x.parts); else -> parts.add(x) }
        var number = 1.0
        val rest = ArrayList<CalcNode>()
        for (p in parts) if (p is CalcNode.Leaf && p.unit == "") number *= p.value else rest.add(p)
        if (rest.isEmpty()) return CalcNode.Leaf(number, "")
        // Units that stand on both sides of a division go away.
        var value = number
        var unit = ""
        var power = 0
        var plain = true
        for (p in rest) {
            val leaf = (if (p is CalcNode.Invert) p.of else p) as? CalcNode.Leaf
            if (leaf == null || unit != "" && unit != leaf.unit) { plain = false; break }
            unit = leaf.unit
            if (p is CalcNode.Invert) { value /= leaf.value; power-- } else { value *= leaf.value; power++ }
        }
        if (plain && power == 0) return CalcNode.Leaf(value, "")
        if (plain && power == 1) return CalcNode.Leaf(value, unit)
        if (rest.size == 1 && rest[0] is CalcNode.Sum && (rest[0] as CalcNode.Sum).parts.all { it is CalcNode.Leaf })
            return CalcNode.Sum((rest[0] as CalcNode.Sum).parts.map { (it as CalcNode.Leaf).let { l -> CalcNode.Leaf(l.value * number, l.unit) } })
        if (number != 1.0) rest.add(0, CalcNode.Leaf(number, ""))
        return if (rest.size == 1) rest[0] else CalcNode.Product(rest)
    }

    private fun call(node: CalcNode.Call, resolver: CalcResolver?): CalcNode {
        val args = node.args.map { simplify(it, resolver) }
        val unit = (args[0] as? CalcNode.Leaf)?.unit
        // A percentage compares with others only when its base is known.
        val percent = args.any { it is CalcNode.Leaf && it.unit == "%" } && node.name !in setOf("min", "max", "clamp")
        if (args.all { it is CalcNode.Leaf && it.unit == unit } && unit != null && !percent && (unit == "" || unit == "%" || !Units.factor(unit).isNaN())) {
            val v = DoubleArray(args.size) { (args[it] as CalcNode.Leaf).value }
            fun angle() = if (unit == "deg") v[0] * PI / 180 else v[0]
            return when (node.name) {
                "min" -> CalcNode.Leaf(v.reduce { a, b -> min(a, b) }, unit)
                "max" -> CalcNode.Leaf(v.reduce { a, b -> max(a, b) }, unit)
                "clamp" -> CalcNode.Leaf(when (node.word) { "none-first" -> min(v[0], v[1]); "none-last" -> max(v[0], v[1]); else -> max(v[0], min(v[1], v[2])) }, unit)
                "round" -> CalcNode.Leaf(round(v[0], v.getOrElse(1) { 1.0 }, node.word), unit)
                "mod" -> CalcNode.Leaf(if (v[1].isInfinite() && v[0].isFinite()) (if (v[0] == 0.0 || (v[0] < 0) == (v[1] < 0)) v[0] else Double.NaN) else { val r = v[0] % v[1]; if (r != 0.0 && (r < 0) != (v[1] < 0)) r + v[1] else r }, unit)
                "rem" -> CalcNode.Leaf(v[0] % v[1], unit)
                "sin" -> CalcNode.Leaf(sin(angle()), "")
                "cos" -> CalcNode.Leaf(cos(angle()), "")
                "tan" -> {
                    // The exact poles give infinity, as the standard says.
                    val deg = (if (unit == "deg") v[0] else v[0] * 180 / PI) % 360
                    CalcNode.Leaf(if (abs(abs(deg) - 90) < 1e-9 || abs(abs(deg) - 270) < 1e-9) (if ((abs(abs(deg) - 90) < 1e-9) == (deg > 0)) Double.POSITIVE_INFINITY else Double.NEGATIVE_INFINITY) else tan(angle()), "")
                }
                "asin" -> CalcNode.Leaf(asin(v[0]) * 180 / PI, "deg")
                "acos" -> CalcNode.Leaf(acos(v[0]) * 180 / PI, "deg")
                "atan" -> CalcNode.Leaf(atan(v[0]) * 180 / PI, "deg")
                "atan2" -> CalcNode.Leaf(atan2(v[0], v[1]) * 180 / PI, "deg")
                "pow" -> CalcNode.Leaf(v[0].pow(v[1]), "")
                "sqrt" -> CalcNode.Leaf(sqrt(v[0]), "")
                "hypot" -> CalcNode.Leaf(if (v.size == 1) abs(v[0]) else sqrt(v.sumOf { it * it }), unit)
                "log" -> CalcNode.Leaf(if (v.size == 2) ln(v[0]) / ln(v[1]) else ln(v[0]), "")
                "exp" -> CalcNode.Leaf(exp(v[0]), "")
                "abs" -> CalcNode.Leaf(abs(v[0]), unit)
                "sign" -> CalcNode.Leaf(if (v[0].isNaN() || v[0] == 0.0) v[0] else sign(v[0]), "")
                else -> CalcNode.Leaf(if (v[1] == v[2]) 0.0 else (v[0] - v[1]) / (v[2] - v[1]), "") // progress
            }
        }
        if ((node.name == "min" || node.name == "max") && args.size == 1) return args[0]
        if (node.name == "min" || node.name == "max") {
            val out = ArrayList<CalcNode>()
            for (a in args.flatMap { if (it is CalcNode.Call && it.name == node.name) it.args else listOf(it) }) {
                val at = if (a is CalcNode.Leaf && a.unit != "%") out.indexOfFirst { it is CalcNode.Leaf && it.unit == a.unit } else -1
                if (at < 0) out.add(a) else { val x = (out[at] as CalcNode.Leaf).value; val y = (a as CalcNode.Leaf).value; out[at] = CalcNode.Leaf(if (node.name == "min") min(x, y) else max(x, y), a.unit) }
            }
            return if (out.size == 1) out[0] else CalcNode.Call(node.name, out)
        }
        return CalcNode.Call(node.name, args, node.word)
    }

    private fun round(a: Double, b: Double, how: String?): Double {
        if (b == 0.0 || a.isNaN() || b.isNaN() || a.isInfinite() && b.isInfinite()) return Double.NaN
        if (a.isInfinite()) return a
        val negativeZero = if (a < 0 || 1 / a < 0) -0.0 else 0.0
        if (b.isInfinite()) return when (how) { "up" -> if (a > 0) Double.POSITIVE_INFINITY else negativeZero; "down" -> if (a < 0) Double.NEGATIVE_INFINITY else negativeZero; else -> negativeZero }
        val step = abs(b)
        val low = floor(a / step) * step
        val high = ceil(a / step) * step
        val r = when (how) { "up" -> high; "down" -> low; "to-zero" -> if (abs(low) < abs(high)) low else high; else -> if (a - low < high - a) low else high }
        return if (r == 0.0) negativeZero else r
    }

    // ---- Writing ----

    internal fun write(out: StringBuilder, node: CalcNode) {
        if (node is CalcNode.Call) writePart(out, node)
        else { out.append("calc("); writeInner(out, node); out.append(')') }
    }

    private fun order(n: CalcNode): String = when { n !is CalcNode.Leaf -> "3"; n.unit == "" -> "0"; n.unit == "%" -> "1"; else -> "2" + n.unit }

    private fun writeInner(out: StringBuilder, node: CalcNode) {
        when (node) {
            is CalcNode.Sum -> node.parts.sortedBy { order(it) }.forEachIndexed { i, p ->
                if (i == 0) writePart(out, p)
                else if (p is CalcNode.Negate) { out.append(" - "); writePart(out, p.of) }
                else if (p is CalcNode.Leaf && p.value < 0) { out.append(" - "); writePart(out, CalcNode.Leaf(-p.value, p.unit)) }
                else { out.append(" + "); writePart(out, p) }
            }
            is CalcNode.Product -> node.parts.sortedBy { order(it) }.forEachIndexed { i, p ->
                if (i == 0) writePart(out, p)
                else if (p is CalcNode.Invert) { out.append(" / "); writePart(out, p.of) }
                else { out.append(" * "); writePart(out, p) }
            }
            is CalcNode.Negate -> { out.append("-1 * "); writePart(out, node.of) }
            is CalcNode.Invert -> { out.append("1 / "); writePart(out, node.of) }
            else -> writePart(out, node)
        }
    }

    private fun writePart(out: StringBuilder, node: CalcNode) {
        when (node) {
            is CalcNode.Leaf ->
                if (node.unit != "" && !node.value.isFinite()) { out.append(word(node.value)).append(" * 1").append(node.unit) }
                else if (!node.value.isFinite()) out.append(word(node.value))
                else out.append(CssToken.formatNumber(node.value)).append(node.unit)
            is CalcNode.Name -> out.append(node.name)
            is CalcNode.Call -> {
                out.append(node.name).append('(')
                if (node.name == "clamp" && node.word == "none-first") out.append("none, ")
                if (node.name == "round" && node.word != null) out.append(node.word).append(", ")
                node.args.forEachIndexed { i, a -> if (i > 0) out.append(", "); writeInner(out, a) }
                if (node.name == "clamp" && node.word == "none-last") out.append(", none")
                out.append(')')
            }
            else -> { out.append('('); writeInner(out, node); out.append(')') }
        }
    }
    private fun word(v: Double) = if (v.isNaN()) "NaN" else if (v > 0) "infinity" else "-infinity"

    /** The number that the finished [node] stands for, with percentages of [base]. */
    public fun evaluate(node: CalcNode, base: Double): Double = when (node) {
        is CalcNode.Leaf -> if (node.unit == "%") node.value * base / 100 else node.value
        is CalcNode.Name -> 0.0
        is CalcNode.Sum -> { var s = 0.0; for (p in node.parts) s += evaluate(p, base); s }
        is CalcNode.Product -> { var s = 1.0; for (p in node.parts) s *= evaluate(p, base); s }
        is CalcNode.Negate -> -evaluate(node.of, base)
        is CalcNode.Invert -> 1 / evaluate(node.of, base)
        is CalcNode.Call -> (call(CalcNode.Call(node.name, node.args.map { CalcNode.Leaf(evaluate(it, base), "") }, node.word), null) as CalcNode.Leaf).value
    }

    public fun hasPercent(node: CalcNode): Boolean = when (node) {
        is CalcNode.Leaf -> node.unit == "%"
        is CalcNode.Name -> false
        is CalcNode.Sum -> node.parts.any { hasPercent(it) }
        is CalcNode.Product -> node.parts.any { hasPercent(it) }
        is CalcNode.Negate -> hasPercent(node.of)
        is CalcNode.Invert -> hasPercent(node.of)
        is CalcNode.Call -> node.args.any { hasPercent(it) }
    }

    /** The plain value that a finished calculation is, or null when a part of it is still open. */
    public fun toValue(v: CalcValue, node: CalcNode): CssValue? {
        val leaf = node as? CalcNode.Leaf ?: return null
        var x = leaf.value
        if (leaf.unit != "" && leaf.unit != "%" && Units.factor(leaf.unit).isNaN()) return null
        if (x.isNaN()) x = 0.0
        if (v.isInteger) x = floor(x + 0.5)
        x = x.coerceIn(v.min, v.max).coerceIn(-3.4e38, 3.4e38)
        if (x == 0.0) x = 0.0
        return when (leaf.unit) { "" -> NumberValue(x, v.isInteger); "%" -> Percentage(x); else -> Dimension(if (leaf.unit == "px") x.coerceIn(-33554432.0, 33554432.0) else x, leaf.unit) }
    }
}
