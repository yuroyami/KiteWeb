package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.CssTokenType
import io.github.yuroyami.kiteweb.base.CssTokenizer
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.dom.SelectorParser

/** What a media query asks about. */
@InternalKiteWebApi
public class MediaEnvironment(
    /** The size of the window in CSS pixels. */
    public val width: Double = 1280.0,
    public val height: Double = 720.0,
    /** How many pixels of the screen one CSS pixel is. */
    public val density: Double = 1.0,
    public val screenWidth: Double = width,
    public val screenHeight: Double = height,
    public val isDark: Boolean = false,
    public val isPrint: Boolean = false,
    /** Whether the main pointer is a finger. */
    public val isTouch: Boolean = false,
    public val reducesMotion: Boolean = false,
    public val prefersContrast: String = "no-preference",
    public val runsScripts: Boolean = true,
    /** The space that bars or a notch take, as `env(safe-area-inset-top)` and its family say it. */
    public val safeArea: List<Double> = listOf(0.0, 0.0, 0.0, 0.0),
    /** The height of the keyboard on the screen where it covers the page, for `env(keyboard-inset-height)`. */
    public val keyboard: Double = 0.0,
)

/** A condition with `and`, `or` and `not`. */
internal sealed class Condition {
    class Feature(val name: String, val low: Bound?, val high: Bound?, val equal: CssToken?, val equalSecond: CssToken?, val text: String) : Condition()
    class Bound(val value: CssToken, val includes: Boolean)
    class Not(val of: Condition) : Condition()
    class All(val parts: List<Condition>) : Condition()
    class Any(val parts: List<Condition>) : Condition()
    class Known(val result: Boolean, val text: String) : Condition()

    /** Something in the right form whose meaning nobody knows. */
    class Unknown(val text: String) : Condition()
    class Style(val name: String, val value: List<CssToken>?, val text: String) : Condition()
    /** `style(10px < --x <= 20px)`. */
    class Range(val values: List<List<CssToken>>, val signs: List<String>, val text: String) : Condition()

    fun write(out: StringBuilder, inner: Boolean = false) {
        when (this) {
            is Feature -> out.append(text)
            is Known -> out.append(text)
            is Unknown -> out.append(text)
            is Style -> out.append(text)
            is Range -> out.append(text)
            is Not -> { if (inner) out.append('('); out.append("not "); of.write(out, true); if (inner) out.append(')') }
            is All, is Any -> {
                if (inner) out.append('(')
                val parts = if (this is All) parts else (this as Any).parts
                parts.forEachIndexed { i, p -> if (i > 0) out.append(if (this is All) " and " else " or "); p.write(out, true) }
                if (inner) out.append(')')
            }
        }
    }

    /** True, false, or null for unknown. */
    fun test(leaf: (Condition) -> Boolean?): Boolean? = when (this) {
        is Not -> of.test(leaf)?.not()
        is All -> { var r: Boolean? = true; for (p in parts) { val x = p.test(leaf); if (x == false) { r = false; break }; if (x == null) r = null }; r }
        is Any -> { var r: Boolean? = false; for (p in parts) { val x = p.test(leaf); if (x == true) { r = true; break }; if (x == null) r = null }; r }
        is Known -> result
        is Unknown -> null
        else -> leaf(this)
    }

    companion object {
        fun parts(tokens: List<CssToken>) = tokens.filter { it.type != CssTokenType.SPACE }

        /** Reads the inside of `style(...)`. */
        fun style(x: CssToken): Condition? {
            fun range(u: List<CssToken>): Condition? {
                val values = ArrayList<List<CssToken>>(); val signs = ArrayList<String>()
                var now = ArrayList<CssToken>()
                var i = 0
                while (i < u.size) {
                    val t = u[i]
                    if (t.isDelim('<') || t.isDelim('>') || t.isDelim('=')) {
                        val two = !t.isDelim('=') && u.getOrNull(i + 1)?.isDelim('=') == true
                        signs.add(t.text + if (two) "=" else ""); values.add(DeclarationBlock.trim(now)); now = ArrayList()
                        i += if (two) 2 else 1
                    } else { now.add(t); i++ }
                }
                values.add(DeclarationBlock.trim(now))
                if (signs.size !in 1..2 || values.any { it.isEmpty() } || signs.size == 2 && (signs[0][0] != signs[1][0] || signs[0] == "=")) return null
                return Range(values, signs, x.toString())
            }
            fun one(t: List<CssToken>): Condition? {
                val u = DeclarationBlock.trim(t)
                val c = u.indexOfFirst { it.type == CssTokenType.COLON }
                val name = u.firstOrNull()?.takeIf { it.type == CssTokenType.IDENT }
                if (name == null || c < 0 && u.size > 1) return range(u)
                if (c < 0) return Style(name.text, null, x.toString())
                if (u.subList(1, c).any { it.type != CssTokenType.SPACE }) return null
                return Style(name.text, DeclarationBlock.trim(u.subList(c + 1, u.size)), x.toString())
            }
            val inner = DeclarationBlock.trim(x.children)
            return one(inner) ?: parse(parts(inner)) { b -> if (b.type == CssTokenType.ROUND) one(b.children) else null }
        }

        /** Reads `not X`, `X and Y`, `X or Y`. [leaf] reads one bracket or function. */
        fun parse(t: List<CssToken>, allowOr: Boolean = true, depth: Int = 0, leaf: (CssToken) -> Condition?): Condition? {
            if (t.isEmpty() || depth > 60) return null
            fun one(x: CssToken): Condition? {
                if (x.type == CssTokenType.ROUND) {
                    // Brackets inside of brackets group a condition.
                    val inner = parts(x.children)
                    val first = inner.firstOrNull()
                    if (first != null && (first.type == CssTokenType.ROUND || first.isIdent("not") && inner.size == 2 || first.type == CssTokenType.FUNCTION && inner.none { it.type == CssTokenType.COLON }) || inner.size > 1 && (inner[1].isIdent("and") || inner[1].isIdent("or"))) parse(inner, true, depth + 1, leaf)?.let { return it }
                }
                if (x.type != CssTokenType.ROUND && x.type != CssTokenType.FUNCTION) return null
                return leaf(x) ?: Unknown(x.toString())
            }
            if (t[0].isIdent("not")) return if (t.size == 2) Not(one(t[1]) ?: return null) else null
            val first = one(t[0]) ?: return null
            if (t.size == 1) return first
            val word = if (t[1].isIdent("and")) "and" else if (t[1].isIdent("or") && allowOr) "or" else return null
            if (t.size % 2 == 0) return null
            val all = arrayListOf(first)
            for (i in 1 until t.size step 2) { if (!t[i].isIdent(word)) return null; all.add(one(t[i + 1]) ?: return null) }
            return if (word == "and") All(all) else Any(all)
        }

        /** Reads `(width >= 600px)`, `(400px < width < 700px)`, `(min-width: 1px)` and `(hover)`. */
        fun feature(x: CssToken, known: Set<String>, ranged: Set<String>): Condition? {
            if (x.type != CssTokenType.ROUND) return null
            val t = parts(x.children)
            val name = t.getOrNull(0)?.takeIf { it.type == CssTokenType.IDENT }?.let { Matcher.lower(it.text) }
            fun isValue(c: CssToken) = c.type == CssTokenType.NUMBER || c.type == CssTokenType.DIMENSION || c.type == CssTokenType.IDENT || Calc.isMath(c) || c.isFunction("env")
            fun value(from: Int, to: Int): Pair<CssToken, CssToken?>? = when (to - from) {
                1 -> if (isValue(t[from])) t[from] to null else null
                3 -> if (t[from].type == CssTokenType.NUMBER && t[from + 1].isDelim('/') && t[from + 2].type == CssTokenType.NUMBER) t[from] to t[from + 2] else null
                else -> null
            }
            fun ratio(v: Pair<CssToken, CssToken?>) = if (v.second == null) v.first else CssToken(CssTokenType.NUMBER, "", v.first.number / v.second!!.number)
            fun word(c: CssToken) = if (c.type == CssTokenType.IDENT) Matcher.lower(c.text) else if (Calc.isMath(c)) (Calc.parse(c, CalcType.LENGTH)?.let { CalcValue(it.first, it.second).toString() } ?: c.toString()) else c.toString()
            fun text(v: Pair<CssToken, CssToken?>) = if (v.second == null) word(v.first) else "${v.first} / ${v.second}"
            if (name != null && t.size == 1) return if (name in known) Feature(name, null, null, null, null, "($name)") else null
            if (name != null && t[1].type == CssTokenType.COLON) {
                val v = value(2, t.size) ?: return null
                val (base, isMin) = strip(name)
                if (base !in known) return null
                val text = "($name: ${text(v)})"
                if (isMin != null) { if (base !in ranged) return null; val b = Bound(ratio(v), true); return Feature(base, if (isMin) b else null, if (isMin) null else b, null, null, text) }
                return Feature(base, null, null, v.first, v.second, text)
            }
            // The form with signs.
            val signs = ArrayList<Triple<Int, Int, String>>()
            var i = 0
            while (i < t.size) {
                val c = t[i]
                if (c.isDelim('<') || c.isDelim('>') || c.isDelim('=')) { val two = !c.isDelim('=') && t.getOrNull(i + 1)?.isDelim('=') == true && t[i + 1].start == c.end; signs.add(Triple(i, if (two) 2 else 1, c.text + if (two) "=" else "")); i += if (two) 2 else 1 } else i++
            }
            if (signs.isEmpty() || signs.size > 2) return null
            fun nameAt(from: Int, to: Int): String? = if (to - from == 1 && t[from].type == CssTokenType.IDENT) Matcher.lower(t[from].text).takeIf { it in ranged } else null
            val a = signs[0]
            if (signs.size == 1) {
                val n1 = nameAt(0, a.first)
                val n = n1 ?: nameAt(a.first + a.second, t.size) ?: return null
                val v = (if (n1 != null) value(a.first + a.second, t.size) else value(0, a.first)) ?: return null
                val text = if (n1 != null) "($n ${a.third} ${text(v)})" else "(${text(v)} ${a.third} $n)"
                if (a.third == "=") return Feature(n, null, null, v.first, v.second, text)
                val b = Bound(ratio(v), a.third.length == 2)
                return if ((a.third[0] == '>') == (n1 != null)) Feature(n, b, null, null, null, text) else Feature(n, null, b, null, null, text)
            }
            val b = signs[1]
            if (a.third[0] != b.third[0] || a.third == "=") return null
            val n = nameAt(a.first + a.second, b.first) ?: return null
            val v = value(0, a.first) ?: return null
            val w = value(b.first + b.second, t.size) ?: return null
            val x1 = Bound(ratio(v), a.third.length == 2); val x2 = Bound(ratio(w), b.third.length == 2)
            val text = "(${text(v)} ${a.third} $n ${b.third} ${text(w)})"
            return if (a.third[0] == '<') Feature(n, x1, x2, null, null, text) else Feature(n, x2, x1, null, null, text)
        }

        private fun strip(name: String): Pair<String, Boolean?> = when {
            name.startsWith("min-") -> name.substring(4) to true
            name.startsWith("max-") -> name.substring(4) to false
            name.startsWith("-webkit-min-") -> "-webkit-" + name.substring(12) to true
            name.startsWith("-webkit-max-") -> "-webkit-" + name.substring(12) to false
            else -> name to null
        }

        /** A number for [t] in px, dppx or plain, with `em` as [em]. */
        fun number(t: CssToken, em: Double, env: MediaEnvironment): Double? = when (t.type) {
            CssTokenType.NUMBER -> t.number
            CssTokenType.DIMENSION -> unit(t.number, Matcher.lower(t.text), em, env)
            CssTokenType.FUNCTION -> Calc.parse(t, null)?.let { (n, _) -> (Calc.simplify(n) { v, u -> unit(v, u, em, env) } as? CalcNode.Leaf)?.value }
            else -> null
        }
        private fun unit(v: Double, u: String, em: Double, env: MediaEnvironment): Double? {
            val f = Units.factor(u)
            if (!f.isNaN()) return v * f
            return when (u) {
                "em", "rem" -> v * em; "ex", "rex", "ch", "rch" -> v * em / 2; "ic", "ric", "lh", "rlh", "cap", "rcap" -> v * em
                else -> when (u.takeLast(if (u.endsWith("min") || u.endsWith("max")) 4 else 2)) { "vw", "vi" -> v * env.width / 100; "vh", "vb" -> v * env.height / 100; "vmin" -> v * minOf(env.width, env.height) / 100; "vmax" -> v * maxOf(env.width, env.height) / 100; else -> null }
            }
        }

        fun compare(f: Feature, actual: Double, number: (CssToken) -> Double?): Boolean? {
            fun cmp(a: Double, b: Double) = if (kotlin.math.abs(a - b) < 1e-6) 0 else a.compareTo(b)
            f.equal?.let { e -> val x = (number(e) ?: return null) / (f.equalSecond?.number ?: 1.0); return cmp(actual, x) == 0 }
            if (f.low == null && f.high == null) return actual != 0.0
            f.low?.let { val x = number(it.value) ?: return null; val c = cmp(actual, x); if (c < 0 || c == 0 && !it.includes) return false }
            f.high?.let { val x = number(it.value) ?: return null; val c = cmp(actual, x); if (c > 0 || c == 0 && !it.includes) return false }
            return true
        }
    }
}

/** A list of media queries, as in `@media` and in the `media` attribute. */
@InternalKiteWebApi
public class MediaList internal constructor(internal var queries: List<Query>) {
    internal class Query(val not: Boolean, val only: Boolean, val type: String?, val condition: Condition?, val isValid: Boolean = true) {
        override fun toString(): String {
            if (!isValid) return "not all"
            val out = StringBuilder()
            if (not) out.append("not ") else if (only) out.append("only ")
            if (type != null) { CssToken.writeIdent(out, type); if (condition != null) out.append(" and ") }
            condition?.write(out, type != null && condition is Condition.Any)
            return out.toString()
        }
    }

    public val size: Int get() = queries.size
    public operator fun get(i: Int): String = queries[i].toString()
    public fun append(text: String) { val q = parse(text).queries; if (q.size == 1 && queries.none { it.toString() == q[0].toString() }) queries = queries + q }
    public fun delete(text: String): Boolean { val q = parse(text).queries.singleOrNull()?.toString() ?: return false; val rest = queries.filter { it.toString() != q }; val any = rest.size != queries.size; queries = rest; return any }
    public fun replace(text: String) { queries = parse(text).queries }
    override fun toString(): String = queries.joinToString(", ")

    public fun matches(env: MediaEnvironment): Boolean {
        if (queries.isEmpty()) return true
        return queries.any { q ->
            if (!q.isValid) return@any false
            val typeFits = q.type == null || q.type == "all" || q.type == (if (env.isPrint) "print" else "screen")
            val r = if (!typeFits) false else if (q.condition == null) true else q.condition.test { test(it as Condition.Feature, env) }
            if (q.not) r == false else r == true
        }
    }

    public companion object {
        private val RANGED = setOf("width", "height", "aspect-ratio", "device-width", "device-height", "device-aspect-ratio", "resolution", "color", "color-index", "monochrome", "horizontal-viewport-segments", "vertical-viewport-segments", "-webkit-device-pixel-ratio")
        private val KNOWN = RANGED + setOf("orientation", "scan", "grid", "update", "overflow-block", "overflow-inline", "color-gamut", "dynamic-range", "video-dynamic-range", "inverted-colors", "pointer", "hover", "any-pointer", "any-hover", "prefers-color-scheme",
            "prefers-reduced-motion", "prefers-reduced-transparency", "prefers-contrast", "prefers-reduced-data", "forced-colors", "display-mode", "scripting", "-webkit-transform-3d")
        private val WORDS = mapOf(
            "orientation" to "portrait landscape", "scan" to "interlace progressive", "update" to "none slow fast", "overflow-block" to "none scroll paged", "overflow-inline" to "none scroll", "color-gamut" to "srgb p3 rec2020",
            "dynamic-range" to "standard high", "video-dynamic-range" to "standard high", "inverted-colors" to "none inverted", "pointer" to "none coarse fine", "any-pointer" to "none coarse fine", "hover" to "none hover", "any-hover" to "none hover",
            "prefers-color-scheme" to "light dark", "prefers-reduced-motion" to "no-preference reduce", "prefers-reduced-transparency" to "no-preference reduce", "prefers-contrast" to "no-preference more less custom",
            "prefers-reduced-data" to "no-preference reduce", "forced-colors" to "none active", "display-mode" to "fullscreen standalone minimal-ui browser picture-in-picture", "scripting" to "none initial-only enabled",
        ).mapValues { it.value.split(' ').toSet() }

        public fun parse(text: String): MediaList = parse(CssTokenizer.tokenize(text))
        internal fun parse(tokens: List<CssToken>): MediaList {
            if (tokens.all { it.type == CssTokenType.SPACE }) return MediaList(emptyList())
            val out = ArrayList<Query>()
            var from = 0
            for (i in 0..tokens.size) if (i == tokens.size || tokens[i].type == CssTokenType.COMMA) { out.add(query(Condition.parts(tokens.subList(from, i))) ?: Query(true, false, "all", null, false)); from = i + 1 }
            return MediaList(out)
        }

        private fun query(t: List<CssToken>): Query? {
            var i = 0
            val not = t.getOrNull(0)?.isIdent("not") == true && t.getOrNull(1)?.type == CssTokenType.IDENT
            val only = t.getOrNull(0)?.isIdent("only") == true
            if (not || only) i++
            val name = t.getOrNull(i)?.takeIf { it.type == CssTokenType.IDENT && !it.isIdent("not") } ?: return if (i > 0) null else Condition.parse(t) { leaf(it) }?.let { Query(false, false, null, it) }
            val type = Matcher.lower(name.text)
            if (type in setOf("and", "or", "not", "only", "layer")) return null
            i++
            if (i == t.size) return Query(not, only, type, null)
            if (!t[i].isIdent("and")) return null
            return Query(not, only, type, Condition.parse(t.subList(i + 1, t.size), allowOr = false) { leaf(it) } ?: return null)
        }

        private fun leaf(x: CssToken): Condition? {
            val f = Condition.feature(x, KNOWN, RANGED) as? Condition.Feature ?: return null
            val words = WORDS[f.name]
            val e = f.equal
            if (e != null) {
                if (words != null) { if (e.type != CssTokenType.IDENT || Matcher.lower(e.text) !in words) return null }
                else if (e.type == CssTokenType.IDENT && !(f.name == "resolution" && e.isIdent("infinite"))) return null
            }
            for (v in listOfNotNull(e.takeIf { words == null }, f.low?.value, f.high?.value)) if (!fits(f.name, v)) return null
            return f
        }
        private fun fits(name: String, v: CssToken): Boolean {
            val type = when (v.type) { CssTokenType.NUMBER -> null; CssTokenType.DIMENSION -> CalcType.ofUnit(Matcher.lower(v.text)) ?: return false; CssTokenType.FUNCTION -> Calc.parse(v, null)?.second ?: return false; else -> return true }
            val isNumber = type == null || type.isNumber
            return when (name) {
                "width", "height", "device-width", "device-height" -> type == CalcType.LENGTH || v.type == CssTokenType.NUMBER && v.number == 0.0
                "resolution" -> type == CalcType.RESOLUTION
                "color", "color-index", "monochrome", "grid", "horizontal-viewport-segments", "vertical-viewport-segments" -> isNumber && (v.type == CssTokenType.FUNCTION || v.flag)
                else -> isNumber
            }
        }

        private fun test(f: Condition.Feature, env: MediaEnvironment): Boolean? {
            val number: Double? = when (f.name) {
                "width" -> env.width; "height" -> env.height; "aspect-ratio" -> env.width / env.height
                "device-width" -> env.screenWidth; "device-height" -> env.screenHeight; "device-aspect-ratio" -> env.screenWidth / env.screenHeight
                "resolution", "-webkit-device-pixel-ratio" -> env.density
                "color" -> 8.0; "color-index", "monochrome", "grid" -> 0.0; "-webkit-transform-3d", "horizontal-viewport-segments", "vertical-viewport-segments" -> 1.0
                else -> null
            }
            if (number != null) { if (f.equal?.isIdent("infinite") == true) return false; return Condition.compare(f, number) { Condition.number(it, 16.0, env) } }
            val word = when (f.name) {
                "orientation" -> if (env.height >= env.width) "portrait" else "landscape"
                "scan" -> "progressive"; "update" -> if (env.isPrint) "none" else "fast"; "overflow-block" -> if (env.isPrint) "paged" else "scroll"; "overflow-inline" -> if (env.isPrint) "none" else "scroll"
                "color-gamut" -> "srgb"; "dynamic-range", "video-dynamic-range" -> "standard"; "inverted-colors", "forced-colors" -> "none"
                "pointer", "any-pointer" -> if (env.isTouch) "coarse" else "fine"
                "hover", "any-hover" -> if (env.isTouch) "none" else "hover"
                "prefers-color-scheme" -> if (env.isDark) "dark" else "light"
                "prefers-reduced-motion" -> if (env.reducesMotion) "reduce" else "no-preference"
                "prefers-contrast" -> env.prefersContrast
                "prefers-reduced-transparency", "prefers-reduced-data" -> "no-preference"
                "display-mode" -> "browser"; "scripting" -> if (env.runsScripts) "enabled" else "none"
                else -> return null
            }
            return if (f.equal == null) word != "none" && word != "no-preference" else f.equal.isIdent(word)
        }
    }
}

/** `@supports` and `CSS.supports()`. The parser itself answers, so nothing is claimed that is not there. */
@InternalKiteWebApi
public object Supports {
    public fun test(name: String, value: String): Boolean {
        if (name.startsWith("--")) return name.length > 2
        if (name != name.trim()) return false
        val tokens = CssTokenizer.tokenize(value)
        if (tokens.any { it.isDelim('!') }) return false
        return DeclarationBlock.one(name, DeclarationBlock.trim(tokens), false, ValueContext()) {}
    }
    public fun test(condition: String): Boolean {
        val t = CssTokenizer.tokenize(condition)
        return (parse(t) ?: parse(listOf(CssToken(CssTokenType.ROUND, children = t))))?.test { null } == true
    }

    internal fun parse(tokens: List<CssToken>): Condition? = Condition.parse(Condition.parts(tokens)) { leaf(it) }

    private val FONT_FORMATS = setOf("opentype", "truetype", "woff", "woff2", "collection")
    private fun leaf(x: CssToken): Condition? {
        val text = StringBuilder().also { x.write(it) }.toString()
        val inner = DeclarationBlock.trim(x.children)
        if (x.type == CssTokenType.FUNCTION) return when (Matcher.lower(x.text)) {
            // Here an unknown -webkit- name is unknown, unlike in a rule.
            "selector" -> Condition.Known(SelectorParser(inner).parseList().let { l -> l != null && l.selectors.size == 1 && !CssToken.text(inner).let { "::-webkit-" in it && l.selectors[0].pseudoElement?.startsWith("-webkit-") == true } }, text)
            "font-format" -> Condition.Known(inner.singleOrNull()?.let { Matcher.lower(it.text) in FONT_FORMATS } == true, text)
            "font-tech" -> Condition.Known(inner.singleOrNull()?.let { Matcher.lower(it.text) in setOf("features-opentype", "variations", "color-colrv0", "color-cbdt") } == true, text)
            else -> null
        }
        val name = inner.firstOrNull()?.takeIf { it.type == CssTokenType.IDENT } ?: return null
        var c = 1
        while (inner.getOrNull(c)?.type == CssTokenType.SPACE) c++
        if (inner.getOrNull(c)?.type != CssTokenType.COLON) return null
        val (value, _) = DeclarationBlock.important(inner.subList(c + 1, inner.size))
        return Condition.Known(DeclarationBlock.one(name.text, value, false, ValueContext()) {}, text)
    }
}
