package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.CssTokenType

/** A grammar in the notation of the CSS standards, such as `none | [ <length> || <color> ]#`. */
internal sealed class Grammar {
    class Word(val name: String) : Grammar() { val value = Keyword.of(name) }
    class Literal(val char: Char) : Grammar()
    class Type(val name: String, val min: Double, val max: Double) : Grammar() { var rule: Grammar? = null }
    class Function(val name: String, val inner: Grammar) : Grammar()
    class Brackets(val inner: Grammar) : Grammar()
    class Sequence(val parts: List<Grammar>) : Grammar()
    class OneOf(val parts: List<Grammar>) : Grammar() {
        /** The words among the parts, found without trying each. */
        val words: Map<String, CssValue> = parts.filterIsInstance<Word>().associate { it.name to it.value }
        val others = parts.filter { it !is Word }
    }

    /** `&&` when [all], or `||`. */
    class AnyOrder(val parts: List<Grammar>, val all: Boolean) : Grammar()
    class Repeat(val inner: Grammar, val min: Int, val max: Int, val commas: Boolean) : Grammar()
    class NotEmpty(val inner: Grammar) : Grammar()

    companion object {
        fun parse(text: String): Grammar = GrammarReader(text).read()
    }
}

private class GrammarReader(private val s: String) {
    private var i = 0
    fun read(): Grammar { val g = oneOf(); space(); check(i == s.length) { "'$s' stops at $i" }; return g }
    private fun space() { while (i < s.length && s[i] == ' ') i++ }
    private fun eat(t: String): Boolean { space(); if (!s.startsWith(t, i)) return false; i += t.length; return true }

    private fun oneOf(): Grammar { val all = arrayListOf(any()); while (true) { space(); if (s.startsWith("||", i) || !eat("|")) break; all.add(any()) }; return if (all.size == 1) all[0] else Grammar.OneOf(all) }
    private fun any(): Grammar { val all = arrayListOf(both()); while (eat("||")) all.add(both()); return if (all.size == 1) all[0] else Grammar.AnyOrder(all, false) }
    private fun both(): Grammar { val all = arrayListOf(sequence()); while (eat("&&")) all.add(sequence()); return if (all.size == 1) all[0] else Grammar.AnyOrder(all, true) }
    private fun sequence(): Grammar {
        val all = ArrayList<Grammar>()
        while (true) { space(); if (i >= s.length || s[i] == '|' || s[i] == '&' || s[i] == ']' || s[i] == ')' || s.startsWith("']'", i)) break; all.add(repeated()) }
        check(all.isNotEmpty()) { "'$s' has nothing at $i" }
        return if (all.size == 1) all[0] else Grammar.Sequence(all)
    }
    private fun repeated(): Grammar {
        var g = single()
        while (i < s.length) g = when (s[i]) {
            '*' -> { i++; Grammar.Repeat(g, 0, Int.MAX_VALUE, false) }
            '+' -> { i++; Grammar.Repeat(g, 1, Int.MAX_VALUE, false) }
            '?' -> { i++; Grammar.Repeat(g, 0, 1, false) }
            '!' -> { i++; Grammar.NotEmpty(g) }
            '#' -> { i++; val (a, b) = if (i < s.length && s[i] == '{') range() else 1 to Int.MAX_VALUE; Grammar.Repeat(g, a, b, true) }
            '{' -> { val (a, b) = range(); Grammar.Repeat(g, a, b, false) }
            else -> return g
        }
        return g
    }
    private fun range(): Pair<Int, Int> {
        val end = s.indexOf('}', i)
        val parts = s.substring(i + 1, end).split(',')
        i = end + 1
        return parts[0].toInt() to (if (parts.size == 1) parts[0].toInt() else if (parts[1].isEmpty()) Int.MAX_VALUE else parts[1].toInt())
    }
    private fun single(): Grammar = when (val c = s[i]) {
        '[' -> { i++; val g = oneOf(); check(eat("]")) { "'$s' misses ] at $i" }; g }
        '<' -> {
            val end = s.indexOf('>', i)
            val text = s.substring(i + 1, end)
            i = end + 1
            val name = text.substringBefore(' ')
            val range = if (' ' in text) text.substringAfter('[').substringBefore(']').split(',') else null
            fun bound(t: String) = when (t) { "∞" -> Double.POSITIVE_INFINITY; "-∞" -> Double.NEGATIVE_INFINITY; else -> t.trimEnd('d', 'e', 'g').toDouble() }
            Grammar.Type(name, range?.let { bound(it[0]) } ?: Double.NEGATIVE_INFINITY, range?.let { bound(it[1]) } ?: Double.POSITIVE_INFINITY)
        }
        ',', '/' -> { i++; Grammar.Literal(c) }
        '\'' -> { i += 3; if (s[i - 2] == '[') { val g = oneOf(); check(eat("']'")); Grammar.Brackets(g) } else Grammar.Literal(s[i - 2]) }
        else -> {
            val from = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '-' || s[i] == '_')) i++
            check(i > from) { "'$s' has a strange sign at $i" }
            val name = s.substring(from, i)
            if (i < s.length && s[i] == '(') { i++; val g = oneOf(); check(eat(")")); Grammar.Function(name, g) } else Grammar.Word(name.lowercase())
        }
    }
}

/** What a match gave, in the order of the grammar and not of the text. */
internal sealed class Found {
    object Nothing : Found()
    class One(val value: CssValue) : Found()
    class Two(val a: Found, val b: Found) : Found()

    fun collect(out: ArrayList<CssValue>) {
        var at = this
        while (at is Two) { at.a.collect(out); at = at.b }
        if (at is One) out.add(at.value)
    }
    operator fun plus(other: Found): Found = if (this === Nothing) other else if (other === Nothing) this else Two(this, other)
    fun value(): CssValue? { val all = ArrayList<CssValue>(); collect(all); return if (all.isEmpty()) null else ListValue.spaces(all) }
}

/** How a value is read. */
internal class ValueContext(
    val quirks: Boolean = false,
    /** The address that relative addresses of this sheet start from, when it is not the page. */
    val base: String? = null,
    val inSvg: Boolean = false,
)

/** Fits tokens to a [Grammar]. It goes back when a choice was wrong, and gives up after a number of steps. */
internal class Matcher(tokens: List<CssToken>, val context: ValueContext, private val depth: Int = 0) {
    val tokens: List<CssToken> = if (tokens.any { it.type == CssTokenType.SPACE }) tokens.filter { it.type != CssTokenType.SPACE } else tokens
    private var steps = 0
    var quirkLengths = false
    var quirkColors = false

    /** The value when all tokens fit [grammar]. */
    fun whole(grammar: Grammar): CssValue? {
        var result: Found? = null
        match(grammar, 0) { end, found -> if (end == tokens.size) { result = found; true } else false }
        return result?.value()
    }

    /** The longest start from [from] that fits, with its value. */
    fun prefix(grammar: Grammar, from: Int): Pair<Int, CssValue>? {
        var best: Pair<Int, Found>? = null
        match(grammar, from) { end, found -> if (end > (best?.first ?: from)) best = end to found; end == tokens.size }
        return best?.let { b -> b.second.value()?.let { b.first to it } }
    }

    fun match(g: Grammar, at: Int, next: (Int, Found) -> Boolean): Boolean {
        if (++steps > MAX_STEPS) return false
        return when (g) {
            is Grammar.Word -> { val t = tokens.getOrNull(at); t != null && t.type == CssTokenType.IDENT && CssToken.equalsAscii(t.text, g.name) && next(at + 1, Found.One(g.value)) }
            is Grammar.Literal -> {
                val t = tokens.getOrNull(at) ?: return false
                val fits = if (g.char == ',') t.type == CssTokenType.COMMA else t.isDelim(g.char)
                fits && next(at + 1, if (g.char == ',') COMMA else Found.One(Slash))
            }
            is Grammar.Type -> type(g, at, next)
            is Grammar.Function -> {
                val t = tokens.getOrNull(at) ?: return false
                if (!t.isFunction(g.name) || depth > MAX_DEPTH) return false
                val value = function(t, g.inner) ?: return false
                next(at + 1, Found.One(FunctionValue(g.name, value.takeIf { it !== EMPTY })))
            }
            is Grammar.Brackets -> {
                val t = tokens.getOrNull(at) ?: return false
                if (t.type != CssTokenType.SQUARE) return false
                val names = t.children.filter { it.type != CssTokenType.SPACE }
                if (names.any { it.type != CssTokenType.IDENT || !isCustomIdent(it.text) || it.isIdent("span") || it.isIdent("auto") }) return false
                next(at + 1, Found.One(LineNames(names.map { it.text })))
            }
            is Grammar.Sequence -> sequence(g.parts, 0, at, Found.Nothing, next)
            is Grammar.OneOf -> {
                val t = tokens.getOrNull(at)
                if (t != null && t.type == CssTokenType.IDENT && g.words.isNotEmpty()) g.words[lower(t.text)]?.let { if (next(at + 1, Found.One(it))) return true }
                for (p in g.others) if (match(p, at, next)) return true
                false
            }
            is Grammar.AnyOrder -> anyOrder(g, at, arrayOfNulls(g.parts.size), 0, next)
            is Grammar.Repeat -> repeat(g, at, next)
            is Grammar.NotEmpty -> match(g.inner, at) { end, found -> end > at && next(end, found) }
        }
    }

    private fun function(t: CssToken, inner: Grammar): CssValue? {
        val m = Matcher(t.children, context, depth + 1)
        m.quirkColors = false
        var result: Found? = null
        m.match(inner, 0) { end, found -> if (end == m.tokens.size) { result = found; true } else false }
        val found = result ?: return null
        val all = ArrayList<CssValue>()
        found.collect(all)
        if (all.isEmpty()) return EMPTY
        if (all.none { it === CommaMark }) return ListValue.spaces(all)
        val parts = ArrayList<CssValue>()
        var part = ArrayList<CssValue>()
        for (v in all) if (v === CommaMark) { if (part.isNotEmpty()) parts.add(ListValue.spaces(part)); part = ArrayList() }
            else if (v is ListValue && v.separator == ',' && part.isEmpty()) parts.addAll(v.items) else part.add(v)
        if (part.isNotEmpty()) parts.add(ListValue.spaces(part))
        return ListValue(parts, ',')
    }

    private fun sequence(parts: List<Grammar>, i: Int, at: Int, found: Found, next: (Int, Found) -> Boolean): Boolean =
        if (i == parts.size) next(at, found) else match(parts[i], at) { end, f -> sequence(parts, i + 1, end, found + f, next) }

    private fun anyOrder(g: Grammar.AnyOrder, at: Int, done: Array<Found?>, count: Int, next: (Int, Found) -> Boolean): Boolean {
        for (i in g.parts.indices) if (done[i] == null) {
            val ok = match(g.parts[i], at) { end, f ->
                // A part that matched nothing is worth a try only at the end.
                if (end == at) false else { done[i] = f; val r = anyOrder(g, end, done, count + 1, next); if (!r) done[i] = null; r }
            }
            if (ok) return true
        }
        if (count == 0 && !g.all) return false
        if (g.all && count < g.parts.size) for (i in g.parts.indices) if (done[i] == null) {
            if (!match(g.parts[i], at) { end, f -> if (end == at) { done[i] = f; true } else false }) { for (k in g.parts.indices) if (done[k] === Found.Nothing) done[k] = null; return false }
        }
        var all: Found = Found.Nothing
        for (f in done) if (f != null) all += f
        val r = next(at, all)
        if (!r) for (k in g.parts.indices) if (done[k] === Found.Nothing) done[k] = null
        return r
    }

    /** A loop and not recursion, because a list can have many thousand items. */
    private fun repeat(g: Grammar.Repeat, from: Int, next: (Int, Found) -> Boolean): Boolean {
        if (g.max == 1) return match(g.inner, from, next) || g.min == 0 && next(from, Found.Nothing)
        val ends = arrayListOf(from)
        val found = ArrayList<Found>()
        var at = from
        while (found.size < g.max) {
            var start = at
            if (g.commas && found.isNotEmpty()) { if (tokens.getOrNull(at)?.type != CssTokenType.COMMA) break; start = at + 1 }
            var end = -1
            var f: Found = Found.Nothing
            // An item of a list ends where the next comma is, so the longest match wins.
            if (g.commas) match(g.inner, start) { e, x -> if (e > end) { end = e; f = x }; val t = tokens.getOrNull(e); t == null || t.type == CssTokenType.COMMA }
            else match(g.inner, start) { e, x -> end = e; f = x; true }
            if (end <= start) break
            if (found.size % 64 == 63) steps = 0
            found.add(f); ends.add(end); at = end
        }
        while (found.size >= g.min) {
            val value: Found = if (g.commas) {
                if (found.isEmpty()) Found.Nothing else Found.One(if (found.size == 1) found[0].value()!! else ListValue(found.map { it.value()!! }, ','))
            } else if (found.isEmpty()) Found.Nothing else { val all = ArrayList<CssValue>(); found.forEach { it.collect(all) }; if (all.size == 1) Found.One(all[0]) else Items(all).toFound() }
            if (next(ends[found.size], value)) return true
            if (found.isEmpty()) break
            found.removeAt(found.size - 1)
        }
        return false
    }
    private class Items(val all: List<CssValue>) {
        fun toFound(from: Int = 0, to: Int = all.size): Found = if (to - from == 1) Found.One(all[from]) else { val mid = (from + to) / 2; Found.Two(toFound(from, mid), toFound(mid, to)) }
    }

    private fun type(g: Grammar.Type, at: Int, next: (Int, Found) -> Boolean): Boolean {
        val rule = g.rule
        if (rule != null) return match(rule, at, next)
        val t = tokens.getOrNull(at) ?: return false
        if (g.name == "family-name") {
            // A name without quotes may have several words.
            var end = at
            while (tokens.getOrNull(end)?.type == CssTokenType.IDENT) end++
            if (end == at || end == at + 1 && !isCustomIdent(t.text)) return false
            return next(end, Found.One(if (end == at + 1) Ident(t.text) else StringValue(tokens.subList(at, end).joinToString(" ") { it.text })))
        }
        val v = Types.read(g, t, this) ?: return false
        return next(at + 1, Found.One(v))
    }

    fun nested(t: CssToken): Matcher? = if (depth > MAX_DEPTH) null else Matcher(t.children, context, depth + 1)

    companion object {
        private const val MAX_STEPS = 60_000
        private const val MAX_DEPTH = 40
        private object CommaMark : CssValue() { override fun write(out: StringBuilder) { out.append(',') } }
        private val COMMA = Found.One(CommaMark)
        private val EMPTY = Keyword.of("")
        fun lower(s: String): String { for (c in s) if (c in 'A'..'Z') return s.lowercase(); return s }
        fun isCustomIdent(name: String): Boolean = WideKeyword.of(name) == null && !CssToken.equalsAscii(name, "default")
    }
}
