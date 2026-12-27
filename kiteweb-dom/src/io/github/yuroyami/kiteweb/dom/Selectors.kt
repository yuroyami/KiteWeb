package io.github.yuroyami.kiteweb.dom

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.CssTokenType
import io.github.yuroyami.kiteweb.base.CssTokenizer
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** Answers what only the engine knows of an element, such as whether the pointer is over it. */
@InternalKiteWebApi
public interface ElementStates {
    /** Whether [element] is in the state of the pseudo-class [name], or null when this knows no such state. */
    public fun matches(element: KiteElement, name: String): Boolean?
}

/** How two compound selectors stand to each other. */
@InternalKiteWebApi
public enum class Combinator { DESCENDANT, CHILD, NEXT_SIBLING, LATER_SIBLING }

/** What decides over one element. */
@InternalKiteWebApi
public class MatchContext(
    /** What `:scope` stands for. */
    public val scope: KiteNode?,
    public val quirks: Boolean = false,
    /** The host of the shadow tree that the style sheet belongs to, for `:host`. */
    public val host: KiteElement? = null,
    public val states: ElementStates? = null,
    /** Answers that hold until the tree or a state changes. */
    public val memory: MatchMemory = MatchMemory(),
)

/** Remembers what `:has()` found and the places among siblings, so that a rule for many elements does not count again for each. */
@InternalKiteWebApi
public class MatchMemory {
    internal val has = HashMap<ComplexSelector, HashMap<KiteElement, Boolean>>()
    internal val places = HashMap<SimpleSelector.Nth, HashMap<KiteElement, Int>>()
    public fun clear() { has.clear(); places.clear() }
}

/** One condition on an element. */
@InternalKiteWebApi
public sealed class SimpleSelector {
    public class Type(public val name: String, public val lower: String, public val namespace: String?, public val anyNamespace: Boolean) : SimpleSelector()
    public class Universal(public val namespace: String?, public val anyNamespace: Boolean) : SimpleSelector()
    public class Id(public val id: String) : SimpleSelector()
    public class Class(public val name: String) : SimpleSelector()
    public class Attribute(public val name: String, public val lower: String, public val namespace: String?, public val anyNamespace: Boolean, public val operator: Char, public val value: String, public val ignoreCase: Boolean?) : SimpleSelector()

    /** `:first-child` and its family: every [a]n+[b]th, counted among siblings that match [of]. */
    public class Nth(public val a: Int, public val b: Int, public val last: Boolean, public val ofType: Boolean, public val of: SelectorList?) : SimpleSelector()

    /** `:is()`, `:where()` and what `&` stands for. */
    public class AnyOf(public val list: SelectorList, public val isWhere: Boolean, public val text: String) : SimpleSelector()
    public class Not(public val list: SelectorList) : SimpleSelector()
    public class Has(public val list: SelectorList) : SimpleSelector()
    public class Host(public val list: SelectorList?, public val outer: Boolean) : SimpleSelector()
    public class Lang(public val ranges: List<String>) : SimpleSelector()
    public class Dir(public val rtl: Boolean?) : SimpleSelector()
    public class Pseudo(public val name: String, public val argument: String?) : SimpleSelector()

    override fun toString(): String = StringBuilder().also { SelectorWriter.write(it, this) }.toString()
}

/** Conditions that hold for one element. */
@InternalKiteWebApi
public class CompoundSelector(public val parts: List<SimpleSelector>) {
    public fun matches(element: KiteElement, context: MatchContext): Boolean {
        if (context.host === element) return SelectorMatcher.matchesHost(this, element, context) == true
        for (i in parts.indices) if (!SelectorMatcher.matches(parts[i], element, context)) return false
        return true
    }
}

/** A chain of compound selectors, the last one first. */
@InternalKiteWebApi
public class ComplexSelector(
    /** The compounds from right to left. */
    public val compounds: List<CompoundSelector>,
    /** `combinators[i]` stands between `compounds[i]` and the one left of it. */
    public val combinators: List<Combinator>,
    /** The combinator before the leftmost compound, in `:has()` and in nested rules. */
    public val leading: Combinator?,
    /** What comes after `::`, such as `before`, or null. */
    public val pseudoElement: String?,
    /** What stands in the brackets of `::slotted()`, `::part()` and `::highlight()`. */
    public val pseudoArgument: CompoundSelector?,
    public val pseudoArgumentText: String?,
    /** Pseudo-classes after the pseudo-element, as in `::before:hover`. */
    public val pseudoStates: List<SimpleSelector>,
) {
    /** The weight: ids, then classes, then types, ten bits for each. */
    public val specificity: Int = Specificity.of(this)

    public fun matches(element: KiteElement, context: MatchContext): Boolean = SelectorMatcher.matchFrom(this, 0, element, context)
    override fun toString(): String = StringBuilder().also { SelectorWriter.write(it, this) }.toString()
}

/** Selectors with commas between them. */
@InternalKiteWebApi
public class SelectorList(public val selectors: List<ComplexSelector>) {
    /** The highest weight among the selectors. */
    public val specificity: Int get() = selectors.maxOfOrNull { it.specificity } ?: 0

    public fun matches(element: KiteElement, scope: KiteNode?): Boolean =
        matches(element, MatchContext(scope, element.ownerDocument.quirksMode == QuirksMode.QUIRKS, states = element.ownerDocument.states))

    public fun matches(element: KiteElement, context: MatchContext): Boolean {
        for (i in selectors.indices) if (selectors[i].pseudoElement == null && selectors[i].matches(element, context)) return true
        return false
    }

    override fun toString(): String = selectors.joinToString(", ")

    public companion object {
        /** Reads [text] as `querySelector` does, or throws a `SyntaxError`. */
        public fun parse(text: String, document: KiteDocument? = null): SelectorList {
            val cache = document?.selectorCache
            cache?.get(text)?.let { return it }
            val parsed = SelectorParser(CssTokenizer.tokenize(text)).parseList()
                ?: throw KiteDomException("SyntaxError", "'$text' is not a valid selector.")
            if (cache != null) {
                if (cache.size > 256) cache.clear()
                cache[text] = parsed
            }
            return parsed
        }
    }
}

internal object Specificity {
    fun of(s: ComplexSelector): Int {
        var sum = if (s.pseudoElement != null) 1 else 0
        for (c in s.compounds) for (p in c.parts) sum += of(p)
        for (p in s.pseudoStates) sum += of(p)
        s.pseudoArgument?.takeIf { s.pseudoElement == "slotted" }?.parts?.forEach { sum += of(it) }
        return sum
    }

    private fun of(p: SimpleSelector): Int = when (p) {
        is SimpleSelector.Id -> 1 shl 20
        is SimpleSelector.Class, is SimpleSelector.Attribute, is SimpleSelector.Lang, is SimpleSelector.Dir, is SimpleSelector.Pseudo -> 1 shl 10
        is SimpleSelector.Nth -> (1 shl 10) + (p.of?.specificity ?: 0)
        is SimpleSelector.Host -> (1 shl 10) + (p.list?.specificity ?: 0)
        is SimpleSelector.Type -> 1
        is SimpleSelector.Universal -> 0
        is SimpleSelector.AnyOf -> if (p.isWhere) 0 else p.list.specificity
        is SimpleSelector.Not -> p.list.specificity
        is SimpleSelector.Has -> p.list.specificity
    }
}

/** Reads selectors from CSS tokens. */
@InternalKiteWebApi
public class SelectorParser(
    private val tokens: List<CssToken>,
    /** What `&` stands for in a nested rule. */
    private val parent: SelectorList? = null,
    /** The prefixes of `@namespace` rules. The empty prefix is the default namespace. */
    private val namespaces: Map<String, String?> = emptyMap(),
    /** Whether a selector may start with a combinator. */
    private val relative: Boolean = false,
    private val inHas: Boolean = false,
    private val allowPseudoElements: Boolean = true,
) {
    private var at = 0

    private class Invalid : RuntimeException()

    private fun peek(offset: Int = 0): CssToken? = tokens.getOrNull(at + offset)
    private fun fail(): Nothing = throw Invalid()
    private fun skipSpace(): Boolean {
        var any = false
        while (peek()?.type == CssTokenType.SPACE) { at++; any = true }
        return any
    }

    /** All selectors, or null when one of them is no selector. */
    public fun parseList(): SelectorList? = try {
        val out = ArrayList<ComplexSelector>()
        while (true) {
            out.add(complex())
            skipSpace()
            val t = peek() ?: break
            if (t.type != CssTokenType.COMMA) fail()
            at++
        }
        SelectorList(out)
    } catch (_: Invalid) {
        null
    }

    /** Skips each selector that is wrong, as `:is()` does. */
    public fun parseForgiving(): SelectorList {
        val out = ArrayList<ComplexSelector>()
        var from = 0
        for (i in 0..tokens.size) if (i == tokens.size || tokens[i].type == CssTokenType.COMMA) {
            SelectorParser(tokens.subList(from, i), parent, namespaces, relative, inHas, allowPseudoElements).parseList()?.let { out.addAll(it.selectors) }
            from = i + 1
        }
        return SelectorList(out)
    }

    private fun combinator(): Combinator? {
        val space = skipSpace()
        val t = peek()
        val c = when {
            t == null || t.type == CssTokenType.COMMA -> return null
            t.isDelim('>') -> Combinator.CHILD
            t.isDelim('+') -> Combinator.NEXT_SIBLING
            t.isDelim('~') -> Combinator.LATER_SIBLING
            else -> return if (space) Combinator.DESCENDANT else null
        }
        at++
        skipSpace()
        return c
    }

    private var pseudoElement: String? = null
    private var pseudoArgument: CompoundSelector? = null
    private var pseudoArgumentText: String? = null
    private var pseudoStates = ArrayList<SimpleSelector>()

    private fun complex(): ComplexSelector {
        pseudoElement = null
        pseudoArgument = null
        pseudoArgumentText = null
        pseudoStates = ArrayList()
        skipSpace()
        val t = peek() ?: fail()
        var leading: Combinator? = null
        if (t.isDelim('>') || t.isDelim('+') || t.isDelim('~')) {
            if (!relative) fail()
            leading = combinator()
        }
        val compounds = ArrayList<CompoundSelector>(2)
        val combinators = ArrayList<Combinator>(1)
        compounds.add(compound())
        while (true) {
            val c = combinator() ?: break
            if (pseudoElement != null) fail()
            combinators.add(c)
            compounds.add(compound())
        }
        if (inHas && leading == null) leading = Combinator.DESCENDANT
        // A nested rule without `&` stands below its parent rule.
        if (!inHas && parent != null && relative && (leading != null || compounds.none { hasNesting(it) })) {
            compounds.add(0, CompoundSelector(listOf(SimpleSelector.AnyOf(parent, isWhere = false, text = "&"))))
            combinators.add(0, leading ?: Combinator.DESCENDANT)
            leading = null
        }
        return ComplexSelector(compounds.asReversed().toList(), combinators.asReversed().toList(), leading, pseudoElement, pseudoArgument, pseudoArgumentText, pseudoStates)
    }

    private fun hasNesting(c: CompoundSelector): Boolean = c.parts.any { hasNesting(it) }
    private fun hasNesting(p: SimpleSelector): Boolean = when (p) {
        is SimpleSelector.AnyOf -> p.text == "&" || p.list.selectors.any { s -> s.compounds.any { hasNesting(it) } }
        is SimpleSelector.Not -> p.list.selectors.any { s -> s.compounds.any { hasNesting(it) } }
        is SimpleSelector.Has -> p.list.selectors.any { s -> s.compounds.any { hasNesting(it) } }
        else -> false
    }

    private fun compound(): CompoundSelector {
        val parts = ArrayList<SimpleSelector>(2)
        typeSelector()?.let { parts.add(it) }
        while (true) {
            val t = peek() ?: break
            when {
                t.type == CssTokenType.HASH && pseudoElement == null -> { if (!t.flag) fail(); at++; parts.add(SimpleSelector.Id(t.text)) }
                t.isDelim('.') && pseudoElement == null -> {
                    val name = peek(1)
                    if (name?.type != CssTokenType.IDENT) fail()
                    at += 2
                    parts.add(SimpleSelector.Class(name.text))
                }
                t.type == CssTokenType.SQUARE && pseudoElement == null -> { at++; parts.add(attribute(t)) }
                t.isDelim('&') && pseudoElement == null -> { at++; parts.add(nesting()) }
                t.type == CssTokenType.COLON -> { at++; pseudo(parts) }
                else -> break
            }
        }
        if (parts.isEmpty() && pseudoElement == null) fail()
        return CompoundSelector(parts)
    }

    private fun nesting(): SimpleSelector =
        if (parent != null) SimpleSelector.AnyOf(parent, isWhere = false, text = "&") else SimpleSelector.Pseudo("scope", null)

    private fun typeSelector(): SimpleSelector? {
        fun isName(t: CssToken?) = t != null && (t.type == CssTokenType.IDENT || t.isDelim('*'))
        val first = peek()
        val prefix: String?
        val name: CssToken
        when {
            first != null && first.isDelim('|') && isName(peek(1)) -> { prefix = ""; name = peek(1)!!; at += 2 }
            isName(first) && peek(1)?.isDelim('|') == true && isName(peek(2)) -> { prefix = if (first!!.type == CssTokenType.IDENT) first.text else "*"; name = peek(2)!!; at += 3 }
            isName(first) -> { prefix = null; name = first!!; at++ }
            else -> return null
        }
        val any = prefix == "*" || prefix == null && "" !in namespaces
        val namespace = when (prefix) {
            null -> namespaces[""]
            "", "*" -> null
            else -> if (prefix in namespaces) namespaces[prefix] else fail()
        }
        return if (name.type == CssTokenType.IDENT) SimpleSelector.Type(name.text, name.text.lowercaseAscii(), namespace, any) else SimpleSelector.Universal(namespace, any)
    }

    private fun attribute(block: CssToken): SimpleSelector {
        val inner = block.children.filter { it.type != CssTokenType.SPACE || true }
        var i = 0
        fun skip() { while (inner.getOrNull(i)?.type == CssTokenType.SPACE) i++ }
        skip()
        var any = false
        var namespace: String? = null
        var name = inner.getOrNull(i) ?: fail()
        if (name.isDelim('|') && inner.getOrNull(i + 1)?.type == CssTokenType.IDENT) {
            name = inner[i + 1]
            i += 2
        } else if ((name.type == CssTokenType.IDENT || name.isDelim('*')) && inner.getOrNull(i + 1)?.isDelim('|') == true && inner.getOrNull(i + 2)?.type == CssTokenType.IDENT) {
            if (name.isDelim('*')) any = true else namespace = if (name.text in namespaces) namespaces[name.text] else fail()
            name = inner[i + 2]
            i += 3
        } else i++
        if (name.type != CssTokenType.IDENT) fail()
        skip()
        val lower = name.text.lowercaseAscii()
        val op = inner.getOrNull(i) ?: return SimpleSelector.Attribute(name.text, lower, namespace, any, ' ', "", null)
        if (op.type != CssTokenType.DELIM) fail()
        val operator = op.text[0]
        i++
        if (operator != '=') {
            if (operator !in "~|^$*" || inner.getOrNull(i)?.isDelim('=') != true) fail()
            i++
        }
        skip()
        val value = inner.getOrNull(i++) ?: fail()
        if (value.type != CssTokenType.IDENT && value.type != CssTokenType.STRING) fail()
        skip()
        val flag = inner.getOrNull(i)
        var ignoreCase: Boolean? = null
        if (flag != null) {
            ignoreCase = if (flag.isIdent("i")) true else if (flag.isIdent("s")) false else fail()
            i++
            skip()
            if (i < inner.size) fail()
        }
        return SimpleSelector.Attribute(name.text, lower, namespace, any, operator, value.text, ignoreCase)
    }

    private fun nested(tokens: List<CssToken>, relative: Boolean = false, inHas: Boolean = false) =
        SelectorParser(tokens, parent, namespaces, relative, inHas, allowPseudoElements = false)

    private fun pseudo(parts: ArrayList<SimpleSelector>) {
        val t = peek() ?: fail()
        if (t.type == CssTokenType.COLON) {
            at++
            val name = peek() ?: fail()
            at++
            pseudoElement(name)
            return
        }
        at++
        val name = t.text.lowercaseAscii()
        if (t.type == CssTokenType.IDENT) {
            if (name in LEGACY_PSEUDO_ELEMENTS) { pseudoElement(t); return }
            val simple = when (name) {
                "first-child" -> SimpleSelector.Nth(0, 1, last = false, ofType = false, of = null)
                "last-child" -> SimpleSelector.Nth(0, 1, last = true, ofType = false, of = null)
                "first-of-type" -> SimpleSelector.Nth(0, 1, last = false, ofType = true, of = null)
                "last-of-type" -> SimpleSelector.Nth(0, 1, last = true, ofType = true, of = null)
                "host" -> SimpleSelector.Host(null, outer = false)
                else -> if (name in PSEUDO_CLASSES) SimpleSelector.Pseudo(PSEUDO_ALIASES[name] ?: name, null) else fail()
            }
            if (pseudoElement != null) {
                if (simple !is SimpleSelector.Pseudo) fail()
                pseudoStates.add(simple)
            } else parts.add(simple)
            return
        }
        if (t.type != CssTokenType.FUNCTION || pseudoElement != null) fail()
        val inner = t.children
        parts.add(
            when (name) {
                "is", "where", "-webkit-any" -> SimpleSelector.AnyOf(nested(inner).parseForgiving(), isWhere = name == "where", text = if (name == "where") "where" else "is")
                "not" -> SimpleSelector.Not(nested(inner).parseList() ?: fail())
                "has" -> {
                    if (inHas) fail()
                    SimpleSelector.Has(nested(inner, relative = true, inHas = true).parseList() ?: fail())
                }
                "host" -> SimpleSelector.Host(nested(inner).parseList() ?: fail(), outer = false)
                "host-context" -> SimpleSelector.Host(nested(inner).parseList() ?: fail(), outer = true)
                "nth-child", "nth-last-child", "nth-of-type", "nth-last-of-type" -> nth(name, inner)
                "lang" -> {
                    val ranges = ArrayList<String>()
                    for (part in splitCommas(inner)) {
                        val word = part.filter { it.type != CssTokenType.SPACE }
                        val text = word.joinToString("") { if (it.type == CssTokenType.IDENT || it.type == CssTokenType.STRING || it.isDelim('*')) it.text else fail() }
                        if (word.isEmpty()) fail()
                        ranges.add(text.lowercaseAscii())
                    }
                    SimpleSelector.Lang(ranges)
                }
                "dir" -> {
                    val word = inner.filter { it.type != CssTokenType.SPACE }
                    if (word.size != 1 || word[0].type != CssTokenType.IDENT) fail()
                    SimpleSelector.Dir(when (word[0].text.lowercaseAscii()) { "ltr" -> false; "rtl" -> true; else -> null })
                }
                "heading" -> {
                    val levels = splitCommas(inner).map { part -> part.filter { it.type != CssTokenType.SPACE }.singleOrNull()?.takeIf { it.type == CssTokenType.NUMBER && it.flag } ?: fail() }
                    SimpleSelector.Pseudo("heading", levels.joinToString(", ") { it.number.toLong().toString() })
                }
                "state" -> {
                    val word = inner.filter { it.type != CssTokenType.SPACE }
                    if (word.size != 1 || word[0].type != CssTokenType.IDENT) fail()
                    SimpleSelector.Pseudo("state", word[0].text)
                }
                else -> fail()
            },
        )
    }

    private fun pseudoElement(t: CssToken) {
        if (!allowPseudoElements) fail()
        val name = t.text.lowercaseAscii()
        val outer = pseudoElement
        if (outer != null && !(name == "marker" && (outer == "before" || outer == "after")) && outer != "slotted" && outer != "part") fail()
        if (t.type == CssTokenType.IDENT) {
            // An unknown `-webkit-` name must not spoil the rule. It matches nothing.
            val known = PSEUDO_ELEMENT_ALIASES[name] ?: name
            if (known !in PSEUDO_ELEMENTS && !name.startsWith("-webkit-")) fail()
            pseudoElement = if (outer == null) known else "$outer::$known"
            return
        }
        if (t.type != CssTokenType.FUNCTION) fail()
        when (name) {
            "slotted" -> {
                val list = nested(t.children).parseList() ?: fail()
                val only = list.selectors.singleOrNull() ?: fail()
                if (only.compounds.size != 1) fail()
                pseudoArgument = only.compounds[0]
            }
            "part", "highlight", "picker" -> {
                val words = t.children.filter { it.type != CssTokenType.SPACE }
                if (words.isEmpty() || words.any { it.type != CssTokenType.IDENT }) fail()
                pseudoArgumentText = words.joinToString(" ") { it.text }
            }
            else -> fail()
        }
        pseudoElement = name
    }

    private fun splitCommas(tokens: List<CssToken>): List<List<CssToken>> {
        val out = ArrayList<List<CssToken>>()
        var from = 0
        for (i in 0..tokens.size) if (i == tokens.size || tokens[i].type == CssTokenType.COMMA) { out.add(tokens.subList(from, i)); from = i + 1 }
        return out
    }

    private fun nth(name: String, inner: List<CssToken>): SimpleSelector {
        val last = "last" in name
        val ofType = "type" in name
        val of = inner.indexOfFirst { it.isIdent("of") }
        var list: SelectorList? = null
        var formula = inner
        if (of >= 0) {
            if (ofType) fail()
            list = nested(inner.subList(of + 1, inner.size)).parseList() ?: fail()
            formula = inner.subList(0, of)
        }
        val (a, b) = anPlusB(formula) ?: fail()
        return SimpleSelector.Nth(a, b, last, ofType, list)
    }

    internal companion object {
        /** Reads `2n+1`, `odd`, `-n + 3` and the like. */
        fun anPlusB(tokens: List<CssToken>): Pair<Int, Int>? {
            val parts = tokens.dropWhile { it.type == CssTokenType.SPACE }.dropLastWhile { it.type == CssTokenType.SPACE }
            val first = parts.firstOrNull() ?: return null
            if (parts.size == 1 && first.isIdent("odd")) return 2 to 1
            if (parts.size == 1 && first.isIdent("even")) return 2 to 0
            if (parts.size == 1 && first.type == CssTokenType.NUMBER) return if (first.flag) 0 to clamp(first.number) else null
            var i = 0
            var a = 1
            val word: String
            when {
                first.isDelim('+') && parts.getOrNull(1)?.type == CssTokenType.IDENT -> { word = parts[1].text.lowercaseAscii(); i = 2; if (word.startsWith("-")) return null }
                first.type == CssTokenType.IDENT -> {
                    val text = first.text.lowercaseAscii()
                    if (text.startsWith("-")) a = -1
                    word = text.removePrefix("-")
                    i = 1
                }
                first.type == CssTokenType.DIMENSION && first.flag -> { a = clamp(first.number); word = first.text.lowercaseAscii(); i = 1 }
                else -> return null
            }
            if (!word.startsWith("n")) return null
            val tail = word.substring(1)
            fun rest() = parts.subList(i, parts.size).filter { it.type != CssTokenType.SPACE }
            if (tail.startsWith("-") && tail.length > 1) {
                val b = tail.substring(1)
                if (b.any { it !in '0'..'9' } || rest().isNotEmpty()) return null
                return a to -(b.toIntOrNull() ?: Int.MAX_VALUE)
            }
            val after = rest()
            if (tail == "-") {
                val n = after.singleOrNull() ?: return null
                if (n.type != CssTokenType.NUMBER || !n.flag || n.signed) return null
                return a to -clamp(n.number)
            }
            if (tail.isNotEmpty()) return null
            if (after.isEmpty()) return a to 0
            if (after.size == 1) {
                val n = after[0]
                return if (n.type == CssTokenType.NUMBER && n.flag && n.signed) a to clamp(n.number) else null
            }
            if (after.size != 2) return null
            val n = after[1]
            if (n.type != CssTokenType.NUMBER || !n.flag || n.signed) return null
            return if (after[0].isDelim('+')) a to clamp(n.number) else if (after[0].isDelim('-')) a to -clamp(n.number) else null
        }

        private fun clamp(v: Double) = v.coerceIn(-1e9, 1e9).toInt()

        val LEGACY_PSEUDO_ELEMENTS = setOf("before", "after", "first-line", "first-letter")
        val PSEUDO_ELEMENTS = setOf(
            "before", "after", "first-line", "first-letter", "marker", "selection", "placeholder", "backdrop", "file-selector-button",
            "cue", "details-content", "target-text", "spelling-error", "grammar-error", "view-transition", "checkmark", "picker-icon", "search-text",
        )
        val PSEUDO_ELEMENT_ALIASES = mapOf("-webkit-input-placeholder" to "placeholder", "-webkit-file-upload-button" to "file-selector-button")
        val PSEUDO_ALIASES = mapOf(
            "-webkit-autofill" to "autofill", "-webkit-any-link" to "any-link", "-webkit-full-screen" to "fullscreen",
        )
        val PSEUDO_CLASSES = (
            "active any-link autofill -webkit-autofill -webkit-any-link -webkit-full-screen buffering checked closed current default defined disabled empty enabled focus heading " +
                "focus-visible focus-within fullscreen future hover in-range indeterminate invalid link modal muted only-child only-of-type open " +
                "optional out-of-range past paused picture-in-picture placeholder-shown playing popover-open read-only read-write required root " +
                "-kite-raised scope seeking stalled target user-invalid user-valid valid visited volume-locked"
            ).split(' ').toSet()
    }
}

/** Writes selectors as the CSSOM standard says. */
internal object SelectorWriter {
    fun write(out: StringBuilder, s: ComplexSelector) {
        var first = true
        if (s.leading != null && s.leading != Combinator.DESCENDANT) out.append(sign(s.leading)).append(' ')
        for (i in s.compounds.indices.reversed()) {
            val compound = s.compounds[i]
            if (!first) {
                val c = s.combinators[i]
                out.append(if (c == Combinator.DESCENDANT) " " else " ${sign(c)} ")
            }
            first = false
            for (p in compound.parts) {
                if (p is SimpleSelector.Universal && p.anyNamespace && (compound.parts.size > 1 || i == 0 && s.pseudoElement != null)) continue
                write(out, p)
            }
        }
        if (s.pseudoElement != null) {
            out.append("::").append(s.pseudoElement)
            s.pseudoArgument?.let { c -> out.append('('); c.parts.forEach { write(out, it) }; out.append(')') }
            s.pseudoArgumentText?.let { out.append('(').append(it).append(')') }
        }
        for (p in s.pseudoStates) write(out, p)
    }

    private fun sign(c: Combinator?) = when (c) { Combinator.CHILD -> ">"; Combinator.NEXT_SIBLING -> "+"; Combinator.LATER_SIBLING -> "~"; else -> "" }

    fun write(out: StringBuilder, p: SimpleSelector) {
        fun ident(s: String) = CssToken.writeIdent(out, s)
        when (p) {
            is SimpleSelector.Type -> ident(p.name)
            is SimpleSelector.Universal -> out.append('*')
            is SimpleSelector.Id -> { out.append('#'); ident(p.id) }
            is SimpleSelector.Class -> { out.append('.'); ident(p.name) }
            is SimpleSelector.Attribute -> {
                out.append('[')
                if (p.anyNamespace) out.append("*|")
                ident(p.name)
                if (p.operator != ' ') {
                    if (p.operator != '=') out.append(p.operator)
                    out.append('=')
                    CssToken.writeString(out, p.value)
                    if (p.ignoreCase != null) out.append(if (p.ignoreCase) " i" else " s")
                }
                out.append(']')
            }
            is SimpleSelector.Nth -> when {
                p.a == 0 && p.b == 1 && p.of == null -> out.append(if (p.last) ":last-" else ":first-").append(if (p.ofType) "of-type" else "child")
                else -> {
                    out.append(if (p.last) ":nth-last-" else ":nth-").append(if (p.ofType) "of-type(" else "child(")
                    if (p.a == 0) out.append(p.b) else {
                        out.append(if (p.a == 1) "n" else if (p.a == -1) "-n" else "${p.a}n")
                        if (p.b != 0) out.append(if (p.b > 0) "+${p.b}" else "${p.b}")
                    }
                    p.of?.let { out.append(" of ").append(it) }
                    out.append(')')
                }
            }
            is SimpleSelector.AnyOf -> if (p.text == "&") out.append('&') else out.append(':').append(p.text).append('(').append(p.list).append(')')
            is SimpleSelector.Not -> out.append(":not(").append(p.list).append(')')
            is SimpleSelector.Has -> out.append(":has(").append(p.list).append(')')
            is SimpleSelector.Host -> { out.append(if (p.outer) ":host-context" else ":host"); p.list?.let { out.append('(').append(it).append(')') } }
            is SimpleSelector.Lang -> out.append(":lang(").append(p.ranges.joinToString(", ")).append(')')
            is SimpleSelector.Dir -> out.append(":dir(").append(if (p.rtl == true) "rtl" else "ltr").append(')')
            is SimpleSelector.Pseudo -> { out.append(':').append(p.name); p.argument?.let { out.append('(').append(it).append(')') } }
        }
    }
}
