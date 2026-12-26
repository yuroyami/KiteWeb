package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.CssTokenType
import kotlin.math.floor

/** The types that the grammars build on, each one token wide. */
internal object Types {
    val PRIMITIVE = setOf("length", "length-percentage", "percentage", "number", "integer", "number-percentage", "angle", "angle-percentage", "time", "resolution", "flex", "color", "string", "url", "custom-ident", "dashed-ident", "ident", "hash", "zero", "unicode-range", "any-value", "math-size")

    fun read(g: Grammar.Type, t: CssToken, m: Matcher): CssValue? = when (g.name) {
        "length" -> numeric(g, t, m, CalcType.LENGTH, null, "length")
        "length-percentage" -> numeric(g, t, m, CalcType.LENGTH, CalcType.LENGTH, "length")
        "percentage" -> numeric(g, t, m, CalcType.PERCENT, CalcType.PERCENT, "")
        "number" -> numeric(g, t, m, CalcType.NUMBER, null, "")
        "number-percentage" -> numeric(g, t, m, CalcType.NUMBER, null, "") ?: numeric(g, t, m, CalcType.PERCENT, CalcType.PERCENT, "")
        "integer" -> integer(g, t)
        "angle" -> numeric(g, t, m, CalcType.ANGLE, null, "angle")
        "angle-percentage" -> numeric(g, t, m, CalcType.ANGLE, CalcType.ANGLE, "angle")
        "time" -> numeric(g, t, m, CalcType.TIME, null, "")
        "resolution" -> numeric(g, t, m, CalcType.RESOLUTION, null, "")
        "flex" -> numeric(g, t, m, CalcType.FLEX, null, "")
        "zero" -> if (t.type == CssTokenType.NUMBER && t.number == 0.0) NumberValue.ZERO else null
        "color" -> color(t, m)
        "string" -> if (t.type == CssTokenType.STRING) StringValue(t.text) else null
        "url" -> url(t, m)
        "ident" -> if (t.type == CssTokenType.IDENT) Ident(t.text) else null
        "custom-ident" -> if (t.type == CssTokenType.IDENT && Matcher.isCustomIdent(t.text) && !t.isIdent("none")) Ident(t.text) else null
        "dashed-ident" -> if (t.type == CssTokenType.IDENT && t.text.startsWith("--")) Ident(t.text) else null
        else -> null
    }

    fun url(t: CssToken, m: Matcher): CssValue? {
        val text = if (t.type == CssTokenType.URL) t.text else if (t.isFunction("url") || t.isFunction("src")) t.children.filter { it.type != CssTokenType.SPACE }.singleOrNull()?.takeIf { it.type == CssTokenType.STRING }?.text else null
        return text?.let { UrlValue(it, null, m.context.base) }
    }

    private fun integer(g: Grammar.Type, t: CssToken): CssValue? {
        if (t.type == CssTokenType.NUMBER) return if (t.flag && t.number in g.min..g.max) NumberValue(t.number.coerceIn(-2147483648.0, 2147483647.0), true) else null
        val (node, type) = (if (Calc.isMath(t)) Calc.parse(t, null) else null) ?: return null
        return if (type.isNumber) CalcValue(node, type, g.min.coerceAtLeast(-2147483648.0), g.max.coerceAtMost(2147483647.0), true) else null
    }

    private fun numeric(g: Grammar.Type, t: CssToken, m: Matcher, type: CalcType, percent: CalcType?, zero: String): CssValue? {
        when (t.type) {
            CssTokenType.NUMBER -> {
                if (type == CalcType.NUMBER) return if (t.number in g.min..g.max) NumberValue(t.number, t.flag) else null
                if (zero == "length" && (t.number == 0.0 || (m.quirkLengths || m.context.inSvg) && t.number in g.min..g.max)) return Dimension.px(t.number)
                if (zero == "angle" && t.number == 0.0 && g.max == ZERO_ANGLE) return Dimension(0.0, "deg")
                return null
            }
            CssTokenType.PERCENTAGE -> return if (percent != null && t.number in g.min..g.max) Percentage(t.number) else null
            CssTokenType.DIMENSION -> {
                val unit = Matcher.lower(t.text)
                return if (CalcType.ofUnit(unit) == type && t.number in g.min..g.max) Dimension(t.number, unit) else null
            }
            CssTokenType.FUNCTION -> {
                if (!Calc.isMath(t)) return null
                val (node, found) = Calc.parse(t, percent) ?: return null
                return if (found == type) CalcValue(node, type, g.min, if (g.max == ZERO_ANGLE) Double.POSITIVE_INFINITY else g.max) else null
            }
            else -> return null
        }
    }
    /** The upper bound that marks places where a bare 0 is an angle: `<angle [-∞,1e30]>`. */
    private const val ZERO_ANGLE = 1e30

    // ---- Colors ----

    fun color(t: CssToken, m: Matcher): CssValue? {
        when (t.type) {
            CssTokenType.IDENT -> {
                val name = Matcher.lower(t.text)
                if (name == "currentcolor") return Keyword.CURRENT_COLOR
                return Colors.named(name) ?: if (Colors.isSystem(name)) Keyword.of(name) else null
            }
            CssTokenType.HASH -> return Colors.hex(t.text)
            CssTokenType.FUNCTION -> return colorFunction(t, m)
            // The quirk of colors without #.
            CssTokenType.NUMBER -> if (m.quirkColors && t.flag && t.number >= 0) { val s = t.number.toLong().toString().padStart(6, '0'); return if (s.length == 6) Colors.hex(s) else null }
            CssTokenType.DIMENSION -> if (m.quirkColors && t.flag && t.number >= 0) { val s = (t.number.toLong().toString() + t.text).let { if (it.length == 3) it else it.padStart(6, '0') }; return if (s.length == 3 || s.length == 6) Colors.hex(s) else null }
            else -> Unit
        }
        return null
    }

    fun quirkColor(t: CssToken): CssValue? = if (t.type == CssTokenType.IDENT && (t.text.length == 3 || t.text.length == 6)) Colors.hex(t.text) else null

    private fun colorFunction(t: CssToken, m: Matcher): CssValue? {
        val inner = m.nested(t) ?: return null
        val all = inner.tokens
        var name = Matcher.lower(t.text)
        when (name) {
            "color-mix" -> return mix(inner)
            "alpha" -> {
                if (all.getOrNull(0)?.isIdent("from") != true) return null
                val origin = color(all.getOrNull(1) ?: return null, inner) ?: return null
                if (all.size == 2) return AlphaColor(origin, null)
                if (all.size != 4 || !all[2].isDelim('/')) return null
                return AlphaColor(origin, channel(all[3], false, listOf("alpha")) ?: return null)
            }
            "light-dark" -> {
                val at = all.indexOfFirst { it.type == CssTokenType.COMMA }
                if (at != 1 || all.size != 3) return null
                return LightDark(color(all[0], inner) ?: return null, color(all[2], inner) ?: return null)
            }
        }
        if (name == "rgba") name = "rgb"
        if (name == "hsla") name = "hsl"
        val isRgb = name == "rgb"
        var i = 0
        var origin: CssValue? = null
        if (all.getOrNull(0)?.isIdent("from") == true) { origin = color(all.getOrNull(1) ?: return null, inner) ?: return null; i = 2 }
        val space = when (name) {
            "rgb" -> ColorSpace.SRGB
            "hsl", "hwb", "lab", "lch", "oklab", "oklch" -> ColorSpace.of(name)!!
            "color" -> { val s = ColorSpace.of(Matcher.lower(all.getOrNull(i)?.takeIf { it.type == CssTokenType.IDENT }?.text ?: return null)); i++; s?.takeIf { it.isInColorFunction } ?: return null }
            else -> return null
        }
        val rest = all.subList(i, all.size)
        val names = if (origin != null) Colors.channels(space, isRgb) + "alpha" else emptyList()
        if (origin == null && (name == "rgb" || name == "hsl") && rest.any { it.type == CssTokenType.COMMA }) return legacy(space, isRgb, rest)
        val slash = rest.indexOfFirst { it.isDelim('/') }
        val main = if (slash < 0) rest else rest.subList(0, slash)
        if (main.size != 3 || slash >= 0 && rest.size != slash + 2) return null
        val values = main.mapIndexed { k, x -> channel(x, k == space.hueAt, names) ?: return null }
        val alpha = if (slash < 0) null else channel(rest[slash + 1], false, names) ?: return null
        if (origin != null) {
            // rgb(from ...) of a color that is known can be computed at once, but scripts see it as it was written.
            return RelativeColor(space, isRgb, name != "color", origin, values, alpha)
        }
        val v = DoubleArray(4)
        (values + (alpha ?: NumberValue.ONE)).forEachIndexed { k, x -> v[k] = number(x, space, isRgb, k) ?: return null }
        if (isRgb) for (k in 0..2) v[k] = if (v[k].isNaN()) v[k] else v[k] / 255
        val al = if (v[3].isNaN()) v[3] else v[3].coerceIn(0.0, 1.0)
        val old = name == "rgb" || name == "hsl" || name == "hwb"
        if (!old) return Colors.make(space, v[0], v[1], v[2], al)
        // The old forms hold bytes, so what is outside of them is cut.
        fun z(x: Double) = if (x.isNaN()) 0.0 else x
        if (space != ColorSpace.SRGB && v.any { it.isNaN() }) {
            fun cut(x: Double) = if (x.isNaN()) x else x.coerceIn(0.0, 100.0)
            return Colors.make(space, v[0], cut(v[1]), cut(v[2]), al)
        }
        val c = if (space == ColorSpace.SRGB) CssColor(space, z(v[0]).coerceIn(0.0, 1.0), z(v[1]).coerceIn(0.0, 1.0), z(v[2]).coerceIn(0.0, 1.0), z(al), true)
            else CssColor(space, if (v[0].isInfinite()) 0.0 else z(v[0]), z(v[1]).coerceIn(0.0, 100.0), z(v[2]).coerceIn(0.0, 100.0), z(al), true).to(ColorSpace.SRGB)
        return CssColor(ColorSpace.SRGB, c.a, c.b, c.c, z(al), true)
    }

    private fun number(x: CssValue, space: ColorSpace, isRgb: Boolean, i: Int): Double? = when (x) {
        is NumberValue -> x.value
        is Percentage -> Colors.percent(space, isRgb, i, x.value)
        is Dimension -> x.value * Units.factor(x.unit)
        is Keyword -> Double.NaN
        is CalcValue -> Calc.toValue(x, x.node)?.let { number(it, space, isRgb, i) }
        else -> null
    }

    private fun channel(t: CssToken, isHue: Boolean, names: List<String>): CssValue? = when (t.type) {
        CssTokenType.NUMBER -> NumberValue(t.number)
        CssTokenType.PERCENTAGE -> if (isHue) null else Percentage(t.number)
        CssTokenType.DIMENSION -> if (isHue && CalcType.ofUnit(Matcher.lower(t.text)) == CalcType.ANGLE) Dimension(t.number, Matcher.lower(t.text)) else null
        CssTokenType.IDENT -> { val n = Matcher.lower(t.text); if (n == "none") Keyword.NONE else if (n in names) Ident(n) else null }
        CssTokenType.FUNCTION -> if (!Calc.isMath(t)) null else {
            val r = Calc.parse(t, CalcType.PERCENT, names.toSet())
            if (r == null || !(r.second.isNumber || r.second == CalcType.PERCENT && !isHue || r.second == CalcType.ANGLE && isHue)) null
            else CalcValue(r.first, r.second).let { if (names.isEmpty()) Calc.toValue(it, it.node) ?: it else it }
        }
        else -> null
    }

    /** `rgb(1, 2, 3)`: with commas, all numbers or all percentages, and no `none`. */
    private fun legacy(space: ColorSpace, isRgb: Boolean, tokens: List<CssToken>): CssValue? {
        val parts = tokens.filterIndexed { i, t -> if (i % 2 == 1 && t.type != CssTokenType.COMMA) return null else i % 2 == 0 }
        if (tokens.size % 2 == 0 || parts.size !in 3..4) return null
        val v = parts.mapIndexed { i, t -> channel(t, i == space.hueAt, emptyList())?.takeIf { it !is Keyword } ?: return null }
        fun percent(x: CssValue) = x is Percentage || x is CalcValue && x.type == CalcType.PERCENT
        if (isRgb) { if (percent(v[0]) != percent(v[1]) || percent(v[1]) != percent(v[2])) return null } else if (!percent(v[1]) || !percent(v[2])) return null
        val n = v.mapIndexed { i, x -> number(x, space, isRgb, i) ?: return null }
        val al = n.getOrElse(3) { 1.0 }.coerceIn(0.0, 1.0)
        val c = if (isRgb) CssColor(space, (n[0] / 255).coerceIn(0.0, 1.0), (n[1] / 255).coerceIn(0.0, 1.0), (n[2] / 255).coerceIn(0.0, 1.0), al, true)
            else CssColor(space, if (n[0].isInfinite()) 0.0 else n[0], n[1].coerceIn(0.0, 100.0), n[2].coerceIn(0.0, 100.0), al, true).to(ColorSpace.SRGB)
        return CssColor(ColorSpace.SRGB, c.a, c.b, c.c, al, true)
    }

    /** `in oklch longer hue`. Gives the space, the hue word and where it ends. */
    fun interpolation(tokens: List<CssToken>, from: Int): Triple<ColorSpace, String?, Int>? {
        if (tokens.getOrNull(from)?.isIdent("in") != true) return null
        val space = ColorSpace.of(Matcher.lower(tokens.getOrNull(from + 1)?.takeIf { it.type == CssTokenType.IDENT }?.text ?: return null)) ?: return null
        val word = tokens.getOrNull(from + 2)?.takeIf { it.type == CssTokenType.IDENT }?.let { Matcher.lower(it.text) }
        if (word !in HUES) return Triple(space, null, from + 2)
        return if (space.hueAt >= 0 && tokens.getOrNull(from + 3)?.isIdent("hue") == true) Triple(space, word, from + 4) else null
    }
    private val HUES = setOf("shorter", "longer", "increasing", "decreasing")

    private fun mix(m: Matcher): CssValue? {
        val t = m.tokens
        var i = 0
        var space = ColorSpace.OKLAB
        var hue: String? = null
        val shows = t.getOrNull(0)?.isIdent("in") == true
        if (shows) { val r = interpolation(t, 0) ?: return null; space = r.first; hue = r.second; i = r.third; if (t.getOrNull(i++)?.type != CssTokenType.COMMA) return null }
        val parts = ArrayList<Pair<CssValue, CssValue?>>()
        while (true) {
            var c: CssValue? = null
            var p: CssValue? = null
            while (i < t.size && t[i].type != CssTokenType.COMMA) {
                val x = numeric(SHARE, t[i], m, CalcType.PERCENT, CalcType.PERCENT, "")
                if (x != null) { if (p != null) return null; p = if (x is CalcValue) Calc.toValue(x, x.node) ?: x else x } else { if (c != null) return null; c = color(t[i], m) ?: return null }
                i++
            }
            parts.add((c ?: return null) to p)
            if (i >= t.size) break
            i++
        }
        if (parts.size < 2 || parts.all { (it.second as? Percentage)?.value == 0.0 }) return null
        return ColorMix(space, hue, parts, shows && !(space == ColorSpace.OKLAB))
    }
    private val SHARE = Grammar.Type("percentage", 0.0, 100.0)
    fun round(v: Double): Double = floor(v + 0.5)
}
