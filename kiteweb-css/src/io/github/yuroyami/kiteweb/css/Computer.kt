package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.CssTokenType
import io.github.yuroyami.kiteweb.base.CssTokenizer
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.base.KiteUrl
import kotlin.math.floor
import kotlin.math.pow

/** Measures of a font for the units `ex`, `ch`, `cap` and `ic`, in pixels. */
@InternalKiteWebApi
public interface FontMeasures {
    /** The measure [unit] of the first font of [style], or null for the usual share of the font size. */
    public fun measure(style: ComputedStyle, unit: String): Double?
    /** The height of a line with `line-height: normal`. */
    public fun normalLineHeight(style: ComputedStyle): Double?
}

/** What the values of one element are computed from. */
internal class Computer(
    val parent: ComputedStyle,
    val root: ComputedStyle?,
    val environment: MediaEnvironment,
    val fonts: FontMeasures?,
    val pageUrl: String?,
    /** The size of the nearest container on both axes, or null when there is none. */
    val container: ((vertical: Boolean) -> Double?)?,
    /** The place among the siblings and their number. */
    val place: (() -> Pair<Int, Int>)?,
) {
    var fontSize = 16.0
    var zoom = 1.0
    var isDark = false
    var isVertical = false
    var dependence = 0
    var mathDepth = 0.0
    /** The style as far as it is ready, for the measures of the font and the height of a line. */
    var own: ComputedStyle? = null
    /** Set while `font-size` and `line-height` are computed, whose own units look at the parent. */
    var looksUp = false

    private val resolver = CalcResolver { v, unit -> if (unit == "sibling-index()" || unit == "sibling-count()") { dependence = dependence or ComputedStyle.USES_PLACE; place?.invoke()?.let { (if (unit == "sibling-index()") it.first else it.second).toDouble() } } else px(v, unit) }

    fun px(v: Double, unit: String): Double? {
        if (unit == "%") return null
        val f = Units.factor(unit)
        if (!f.isNaN()) return if (unit in Units.LENGTHS) v * f * zoom else v * f
        val style = if (looksUp) parent else own
        fun font(s: ComputedStyle?, unit: String, share: Double): Double { dependence = dependence or ComputedStyle.USES_FONT; val size = s?.fontSize ?: fontSize; return (if (s != null) fonts?.measure(s, unit) else null) ?: (size * share) }
        fun line(s: ComputedStyle?): Double = if (s == null) fontSize * 1.2 else lineHeight(s, fonts)
        if (unit[0] == 'r' && unit != "rad") dependence = dependence or ComputedStyle.USES_ROOT
        return v * when (unit) {
            "em" -> if (looksUp) parent.fontSize else fontSize
            "rem" -> root?.fontSize ?: fontSize
            "ex" -> font(style, "ex", 0.5); "ch" -> font(style, "ch", 0.5); "cap" -> font(style, "cap", 0.7); "ic" -> font(style, "ic", 1.0)
            "rex" -> font(root ?: style, "ex", 0.5); "rch" -> font(root ?: style, "ch", 0.5); "rcap" -> font(root ?: style, "cap", 0.7); "ric" -> font(root ?: style, "ic", 1.0)
            "lh" -> line(style); "rlh" -> line(root ?: style)
            else -> {
                val isContainer = unit.startsWith("cq")
                val end = if (isContainer) unit.substring(2) else if (unit.length > 2 && unit[1] == 'v' && unit[0] in "sld") unit.substring(2) else unit.substring(1)
                dependence = dependence or if (isContainer) ComputedStyle.USES_CONTAINER else ComputedStyle.USES_WINDOW
                fun side(vertical: Boolean) = (if (isContainer) container?.invoke(vertical) else null) ?: ((if (vertical) environment.height else environment.width) * zoom)
                when (end) { "w" -> side(false); "h" -> side(true); "i" -> side(isVertical); "b" -> side(!isVertical); "min" -> minOf(side(false), side(true)); "max" -> maxOf(side(false), side(true)); else -> return null } / 100
            }
        }
    }

    /** Lengths become pixels, calculations are folded, addresses are completed, colors lose their spelling. */
    fun walk(v: CssValue): CssValue = when (v) {
        is Dimension -> {
            if (v.unit == "px" && zoom == 1.0 || v.unit == "deg" || v.unit == "s" || v.unit == "fr" || v.unit == "dppx") v
            else px(v.value, v.unit)?.let { Dimension(it, Units.main(CalcType.ofUnit(v.unit))) } ?: v
        }
        is CalcValue -> { val n = Calc.simplify(v.node, resolver); Calc.toValue(v, n) ?: CalcValue(n, v.type, v.min, v.max, v.isInteger) }
        is ListValue -> each(v.items)?.let { ListValue(it, v.separator) } ?: v
        is FunctionValue -> { val a = v.argument?.let { walk(it) }; if (a === v.argument) v else FunctionValue(v.name, a) }
        is UrlValue -> if (v.resolved != null) v else UrlValue(v.text, if (v.text.startsWith("#") || v.text.isEmpty()) v.text else (v.base ?: pageUrl)?.let { KiteUrl.parse(v.text, it)?.toString() } ?: v.text, v.base)
        is CssColor -> v.without()
        is LightDark -> walk(if (isDark) v.dark else v.light)
        is ColorMix -> {
            val parts = v.parts.map { walk(it.first) to it.second?.let { p -> walk(p) } }
            if (parts.any { !isKnown(it.first) }) ColorMix(v.space, v.hue, parts, v.space != ColorSpace.OKLAB) else ColorMix(v.space, v.hue, parts, true).resolve({ it as? CssColor }) { (it as? Percentage)?.value ?: 0.0 } ?: CssColor.TRANSPARENT
        }
        is AlphaColor -> { val o = walk(v.origin); val a = v.alpha?.let { if (it is CalcValue) it else walk(it) }; if (o is CssColor) AlphaColor(o, a).resolve(o) ?: CssColor.TRANSPARENT else AlphaColor(o, a) }
        is RelativeColor -> { val o = walk(v.origin); val c = v.channels.map { if (it is CalcValue) it else walk(it) }; if (o is CssColor) RelativeColor(v.space, v.isRgb, v.hasAlpha, o, c, v.alpha).resolve(o) ?: CssColor.TRANSPARENT else RelativeColor(v.space, v.isRgb, v.hasAlpha, o, c, v.alpha) }
        is Keyword -> if (v.name.length > 3 && Colors.isSystem(v.name)) Colors.system(v.name, isDark)!! else v
        else -> v
    }
    private fun isKnown(v: CssValue): Boolean = v is CssColor
    private fun each(items: List<CssValue>): List<CssValue>? {
        var out: ArrayList<CssValue>? = null
        for (i in items.indices) { val x = walk(items[i]); if (x !== items[i] && out == null) { out = ArrayList(items.size); for (k in 0 until i) out.add(items[k]) }; out?.add(x) }
        return out
    }

    fun compute(id: Int, v: CssValue): CssValue = SPECIAL[id]?.invoke(this, v) ?: walk(v)

    private fun borderWidth(v: CssValue): CssValue {
        val w = when (v) { is Keyword -> when (v.name) { "thin" -> 1.0; "thick" -> 5.0; else -> 3.0 } * zoom; else -> (walk(v) as? Dimension)?.value ?: 0.0 }
        // A line is a whole number of pixels of the screen, and at least one.
        val d = w * environment.density
        return Dimension.px(if (d <= 0) 0.0 else if (d < 1) 1 / environment.density else floor(d) / environment.density)
    }

    companion object {
        fun lineHeight(s: ComputedStyle, fonts: FontMeasures?): Double = when (val v = s[P.LINE_HEIGHT]) {
            is NumberValue -> v.value * s.fontSize
            is Dimension -> v.value
            else -> fonts?.normalLineHeight(s) ?: (s.fontSize * 1.2)
        }

        fun initial(id: Int): CssValue {
            val c = Computer(EMPTY, null, MediaEnvironment(), null, null, null, null)
            val v = Properties[id].initial
            return when (id) { P.FONT_SIZE -> Dimension.px(16.0); P.LINE_HEIGHT -> Keyword.NORMAL; P.COLOR -> CssColor.BLACK; else -> c.compute(id, v) }
        }
        private val EMPTY by lazy { ComputedStyle(emptyArray(), emptyMap(), 0, 1.0, false) }

        val SIZES = mapOf("xx-small" to 0.5625, "x-small" to 0.625, "small" to 0.8125, "medium" to 1.0, "large" to 1.125, "x-large" to 1.5, "xx-large" to 2.0, "xxx-large" to 3.0, "-webkit-xxx-large" to 3.0)
        /** Whether the font family of [s] is only `monospace`, whose usual size is smaller. */
        private fun isMono(s: CssValue) = s.isKeyword("monospace")

        private val SPECIAL: Array<((Computer, CssValue) -> CssValue)?> = arrayOfNulls(Properties.computedCount)
        private fun on(vararg names: String, f: (Computer, CssValue) -> CssValue) { for (n in names) SPECIAL[Properties.id(n)] = f }

        fun fontSize(c: Computer, v: CssValue, family: CssValue): Double {
            val medium = if (isMono(family)) 13.0 else 16.0
            if (v is Keyword) return when (v.name) { "math" -> { val d = c.mathDepth - c.parent.number(P.MATH_DEPTH); c.parent.fontSize / c.parent.zoom * c.zoom * 0.71.pow(d) }; "larger" -> c.parent.fontSize / c.parent.zoom * c.zoom * 1.2; "smaller" -> c.parent.fontSize / c.parent.zoom * c.zoom / 1.2; else -> medium * (SIZES[v.name] ?: 1.0) * c.zoom }
            c.looksUp = true
            // The size of the parent is already in the zoom of the parent.
            val up = c.parent.fontSize / c.parent.zoom * c.zoom
            val r = when (val x = c.walk(v)) { is Percentage -> x.value * up / 100; is Dimension -> x.value; is CalcValue -> Calc.evaluate(x.node, up); else -> up }
            c.looksUp = false
            return r.coerceIn(0.0, 1e6)
        }

        init {
            on("color") { c, v -> if (v == Keyword.CURRENT_COLOR) c.parent[P.COLOR] else c.parent.takeIf { it.groups.isNotEmpty() }?.let { p -> c.walk(v).let { x -> if (x is CssColor) x else p.color(x) } } ?: c.walk(v) }
            on("font-weight") { c, v ->
                if (v !is Keyword) c.walk(v) else {
                    val up = if (c.parent.groups.isEmpty()) 400.0 else c.parent.number(P.FONT_WEIGHT, 400.0)
                    NumberValue(when (v.name) { "bold" -> 700.0; "bolder" -> if (up < 350) 400.0 else if (up < 550) 700.0 else maxOf(900.0, up); "lighter" -> if (up < 100) up else if (up < 550) 100.0 else if (up < 750) 400.0 else 700.0; else -> 400.0 }, true)
                }
            }
            on("font-stretch") { c, v -> if (v is Keyword) Percentage(Shorthands.STRETCHES.entries.first { it.value == v.name }.key) else c.walk(v) }
            on("line-height") { c, v -> when (val x = c.walk(v)) { is Percentage -> Dimension.px(x.value * c.fontSize / 100); is CalcValue -> if (x.type.isNumber) x else Dimension.px(maxOf(0.0, Calc.evaluate(x.node, c.fontSize))); else -> x } }
            on("border-top-width", "border-right-width", "border-bottom-width", "border-left-width", "outline-width", "column-rule-width", "-webkit-text-stroke-width") { c, v -> c.borderWidth(v) }
            on("outline-offset") { c, v -> c.walk(v) }
            on("word-spacing") { c, v -> if (v.isKeyword("normal")) Dimension.ZERO else c.walk(v) }
            on("opacity", "fill-opacity", "stroke-opacity", "stop-opacity", "flood-opacity", "shape-image-threshold") { c, v -> val x = c.walk(v); if (x is NumberValue) NumberValue(x.value.coerceIn(0.0, 1.0)) else if (x is Percentage) NumberValue((x.value / 100).coerceIn(0.0, 1.0)) else x }
            on("border-spacing") { c, v -> val x = c.walk(v); if (x is ListValue) x else ListValue(listOf(x, x), ' ') }
            on("text-align") { c, v ->
                if (v.isKeyword("-internal-center")) { val p = if (c.parent.groups.isEmpty()) Keyword.of("start") else c.parent[P.TEXT_ALIGN]; return@on if (p.isKeyword("start")) Keyword.of("center") else p }
                if (v.isKeyword("match-parent") && c.parent.groups.isNotEmpty()) { val p = c.parent[P.TEXT_ALIGN]; if (p.isKeyword("start")) Keyword.of(if (c.parent.isRtl) "right" else "left") else if (p.isKeyword("end")) Keyword.of(if (c.parent.isRtl) "left" else "right") else p } else v
            }
            on("object-position", "perspective-origin", "transform-origin", "mask-position", "offset-anchor", "offset-position") { c, v -> val x = c.walk(v); if (x is ListValue && x.separator == ',') ListValue(x.items.map { point(it) }, ',') else point(x) }
            on("background-position-x", "background-position-y") { c, v -> val x = c.walk(v); if (x is ListValue && x.separator == ',') ListValue(x.items.map { axis(it) }, ',') else axis(x) }
            on("font-synthesis-weight") { _, v -> v }
            on("justify-items") { c, v0 -> val v = flow(v0); if (v.isKeyword("legacy")) (if (c.parent.groups.isNotEmpty() && c.parent[P.JUSTIFY_ITEMS].let { it is ListValue && it.items[0].isKeyword("legacy") }) c.parent[P.JUSTIFY_ITEMS] else Keyword.NORMAL) else v }
            on("align-items", "align-self", "align-content", "justify-self", "justify-content") { _, v -> flow(v) }
            on("tab-size") { c, v -> c.walk(v) }
            on("scale") { c, v -> c.walk(v).let { x -> if (x is Percentage) NumberValue(x.value / 100) else if (x is ListValue) ListValue(x.items.map { if (it is Percentage) NumberValue(it.value / 100) else it }, ' ') else x } }
            on("quotes", "content", "font-family", "animation-name", "counter-reset", "counter-set", "counter-increment", "grid-template-areas", "container-name") { c, v -> if (v is Keyword) v else c.walk(v) }
            on("math-depth") { c, v ->
                val up = if (c.parent.groups.isEmpty()) 0.0 else c.parent.number(P.MATH_DEPTH)
                if (v.isKeyword("auto-add")) NumberValue(if (c.parent.groups.isNotEmpty() && c.parent[P.MATH_STYLE].isKeyword("compact")) up + 1 else up, true) else if (v is FunctionValue) NumberValue(up + ((c.walk(v.argument!!) as? NumberValue)?.value ?: 0.0), true) else c.walk(v)
            }
            on("aspect-ratio") { c, v -> c.walk(v) }
            on("text-emphasis-style") { _, v -> if (v is Keyword && (v.name == "filled" || v.name == "open")) ListValue(listOf(v, Keyword.of("circle")), ' ').let { if (v.name == "filled") it.items[1] else it } else v }
        }

        /** `flex-start` is the old name of `flow-start`. */
        private fun flow(v: CssValue): CssValue = if (v is Keyword) (if (v.name == "flex-start") Keyword.of("flow-start") else if (v.name == "flex-end") Keyword.of("flow-end") else v) else if (v is ListValue) ListValue(v.items.map { flow(it) }, v.separator) else v

        /** Words of a place as percentages: `right 10px` is `calc(100% - 10px)`. */
        fun axis(v: CssValue): CssValue {
            if (v is Keyword) return when (v.name) { "left", "top", "x-start", "y-start" -> Percentage(0.0); "right", "bottom", "x-end", "y-end" -> Percentage(100.0); "center" -> Percentage(50.0); else -> v }
            if (v !is ListValue || v.items.size != 2) return v
            val side = v.items[0] as? Keyword ?: return v
            val x = v.items[1]
            if (side.name == "left" || side.name == "top" || side.name.endsWith("start")) return x
            if (side.name == "center") return Percentage(50.0)
            if (x is Percentage) return Percentage(100 - x.value)
            val node = when (x) { is Dimension -> CalcNode.Leaf(-x.value, "px"); is CalcValue -> CalcNode.Negate(x.node); else -> return v }
            return CalcValue(Calc.simplify(CalcNode.Sum(listOf(CalcNode.Leaf(100.0, "%"), node))), CalcType.LENGTH)
        }
        private fun point(v: CssValue): CssValue {
            val all = v.spaceItems
            if (all.size == 4) return ListValue(listOf(axis(ListValue(all.subList(0, 2), ' ')), axis(ListValue(all.subList(2, 4), ' '))), ' ')
            return if (all.size == 1) axis(v) else ListValue(all.map { axis(it) }, ' ')
        }

        /** The word for the display of a box that cannot stand in a line. */
        fun blockify(v: CssValue): CssValue {
            if (v is ListValue) return if (v.items[0].isKeyword("inline")) ListValue.spaces(v.items.drop(1)) else v
            return when ((v as Keyword).name) {
                "inline", "inline-block", "table-row-group", "table-column", "table-column-group", "table-header-group", "table-footer-group", "table-row", "table-cell", "table-caption", "ruby-text", "ruby-base" -> Keyword.of("block")
                "inline-table" -> Keyword.of("table"); "inline-flex" -> Keyword.of("flex"); "inline-grid" -> Keyword.of("grid"); "-webkit-inline-box" -> Keyword.of("-webkit-box"); "ruby" -> ListValue(listOf(Keyword.of("block"), v), ' ')
                else -> v
            }
        }

        fun tokens(v: CssValue): List<CssToken> = CssTokenizer.tokenize(v.toString())
        fun isSpace(t: CssToken) = t.type == CssTokenType.SPACE
    }
}
