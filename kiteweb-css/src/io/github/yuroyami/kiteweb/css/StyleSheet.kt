package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.CssTokenType
import io.github.yuroyami.kiteweb.base.CssTokenizer
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.dom.KiteDomException
import io.github.yuroyami.kiteweb.dom.SelectorList
import io.github.yuroyami.kiteweb.dom.SelectorParser

/** What holds rules: a sheet or a rule with braces. */
@InternalKiteWebApi
public interface RuleHolder { public val rules: ArrayList<CssRule> }

/** A style sheet. Scripts can change it, and each change grows [version]. */
@InternalKiteWebApi
public class StyleSheet(
    /** The address that relative addresses in it start from. */
    public val base: String? = null,
    public val quirks: Boolean = false,
    media: String = "",
) : RuleHolder {
    override val rules: ArrayList<CssRule> = ArrayList()
    public val media: MediaList = MediaList.parse(media)
    public var isDisabled: Boolean = false
        set(v) { if (field != v) { field = v; changed() } }
    public var version: Int = 0; private set
    public var onChange: (() -> Unit)? = null
    /** The `@import` that brought this sheet, or null. */
    public var importedBy: ImportRule? = null
    /** What a script needs to know of the owner: the element, whether scripts may read it. */
    public var owner: Any? = null
    public var href: String? = null
    public var scriptObject: Any? = null
    public var mediaObject: Any? = null
    public var isReadable: Boolean = true
    public var isConstructed: Boolean = false
    internal val context = ValueContext(quirks, base)
    internal val namespaces = HashMap<String, String?>()

    public fun changed() {
        var s: StyleSheet? = this
        while (s != null) { s.version++; s.onChange?.invoke(); s = s.importedBy?.sheet }
    }

    public fun replace(text: String) { rules.clear(); namespaces.clear(); rules.addAll(SheetParser(this).parse(CssTokenizer.tokenize(text), null)); changed() }

    /** Puts the rule [text] at [index] of [holder]. Throws a [KiteDomException] as the standard says. */
    public fun insert(holder: RuleHolder, text: String, index: Int): Int {
        if (index < 0 || index > holder.rules.size) throw KiteDomException("IndexSizeError", "The index provided ($index) is larger than the maximum index (${holder.rules.size}).")
        val parsed = SheetParser(this).parse(CssTokenizer.tokenize(text), holder as? CssRule, single = true)
        val rule = parsed.singleOrNull() ?: throw KiteDomException("SyntaxError", "Failed to parse the rule '$text'.")
        val list = holder.rules
        if (holder is StyleSheet) {
            fun early(r: CssRule) = r is ImportRule || r is LayerStatement
            if (rule is ImportRule && isConstructed) throw KiteDomException("SyntaxError", "Can't insert @import rules into a constructed stylesheet.")
            if (rule is ImportRule && list.subList(0, index).any { !early(it) }) throw KiteDomException("HierarchyRequestError", "Failed to insert the rule.")
            if (rule !is ImportRule && rule !is LayerStatement && list.subList(index, list.size).any { it is ImportRule }) throw KiteDomException("HierarchyRequestError", "Failed to insert the rule.")
            if (rule is NamespaceRule && list.any { !early(it) && it !is NamespaceRule }) throw KiteDomException("InvalidStateError", "Failed to insert the rule.")
            if (rule !is NamespaceRule && !early(rule) && list.subList(index, list.size).any { it is NamespaceRule }) throw KiteDomException("HierarchyRequestError", "Failed to insert the rule.")
        } else if (rule is ImportRule || rule is NamespaceRule) throw KiteDomException("HierarchyRequestError", "Failed to insert the rule.")
        list.add(index, rule)
        changed()
        return index
    }

    public fun delete(holder: RuleHolder, index: Int) {
        if (index < 0 || index >= holder.rules.size) throw KiteDomException("IndexSizeError", "The index provided ($index) is larger than the maximum index (${holder.rules.size - 1}).")
        if (holder.rules[index] is NamespaceRule && holder.rules.any { it !is NamespaceRule && it !is ImportRule }) throw KiteDomException("InvalidStateError", "Failed to delete the rule.")
        holder.rules.removeAt(index).also { it.sheet = null; it.parent = null }
        changed()
    }

    public companion object {
        /** The places that a keyframe selector such as `from, 50%` names, or null. */
        public fun keyOffsets(text: String): List<Double>? = SheetParser.keys(CssTokenizer.tokenize(text))
        public fun parse(text: String, base: String? = null, quirks: Boolean = false, media: String = ""): StyleSheet =
            StyleSheet(base, quirks, media).also { it.rules.addAll(SheetParser(it).parse(CssTokenizer.tokenize(text), null)) }
    }
}

/** One rule of a sheet. */
@InternalKiteWebApi
public sealed class CssRule {
    public var sheet: StyleSheet? = null; internal set
    public var parent: CssRule? = null; internal set
    /** The object of a script for this rule. */
    public var handle: Any? = null
    public abstract val text: String
    override fun toString(): String = text
    internal fun indent(t: String) = t.replace("\n", "\n  ")
    internal fun block(head: String, rules: List<CssRule>) = if (rules.isEmpty()) "$head {\n}" else head + " {\n" + rules.joinToString("") { "  " + indent(it.text) + "\n" } + "}"
}

@InternalKiteWebApi
public class StyleRule internal constructor(selectors: SelectorList, public val style: DeclarationBlock, internal var prelude: List<CssToken>) : CssRule(), RuleHolder {
    public var selectors: SelectorList = selectors; internal set
    override val rules: ArrayList<CssRule> = ArrayList()
    /** The selector as the page wrote it, with `&` still in it. */
    public val selectorText: String get() = selectors.toString()
    override val text: String get() {
        val d = style.text
        if (rules.isEmpty()) return selectorText + " { " + d + (if (d.isEmpty()) "}" else " }")
        return selectorText + " {\n" + (if (d.isEmpty()) "" else "  $d\n") + rules.joinToString("") { "  " + indent(it.text) + "\n" } + "}"
    }

    /** Changes the selector. A wrong one changes nothing. */
    public fun setSelector(text: String) {
        val s = sheet ?: return
        val tokens = CssTokenizer.tokenize(text)
        val nested = SheetParser.styleParent(parent)
        selectors = SelectorParser(tokens, nested?.selectors, s.namespaces, relative = nested != null).parseList() ?: return
        prelude = tokens
        renest(this)
        s.changed()
    }
    private fun renest(rule: RuleHolder) {
        for (r in rule.rules) {
            if (r is StyleRule) SelectorParser(r.prelude, SheetParser.styleParent(r.parent)?.selectors, r.sheet?.namespaces ?: emptyMap(), relative = true).parseList()?.let { r.selectors = it }
            if (r is RuleHolder) renest(r)
        }
    }
}

/** Declarations that stand after a nested rule. */
@InternalKiteWebApi
public class NestedDeclarations internal constructor(public val style: DeclarationBlock) : CssRule() { override val text: String get() = style.text }

@InternalKiteWebApi
public sealed class GroupRule : CssRule(), RuleHolder { override val rules: ArrayList<CssRule> = ArrayList() }

@InternalKiteWebApi
public class MediaRule internal constructor(public val media: MediaList) : GroupRule() { override val text: String get() = block("@media $media", rules) }

@InternalKiteWebApi
public class SupportsRule internal constructor(public val condition: String, public val holds: Boolean) : GroupRule() { override val text: String get() = block("@supports $condition", rules) }

@InternalKiteWebApi
public class LayerRule internal constructor(/** Null for a layer without a name. */ public val name: String?) : GroupRule() { override val text: String get() = block(if (name == null) "@layer" else "@layer $name", rules) }

@InternalKiteWebApi
public class LayerStatement internal constructor(public val names: List<String>) : CssRule() { override val text: String get() = "@layer ${names.joinToString(", ")};" }

@InternalKiteWebApi
public class ContainerRule internal constructor(public val name: String?, internal val condition: Condition?, public val conditionText: String) : GroupRule() {
    public val query: String get() = condition?.let { c -> StringBuilder().also { c.write(it) }.toString() } ?: ""
    override val text: String get() = block("@container $conditionText", rules)
}

@InternalKiteWebApi
public class ScopeRule internal constructor(public val start: SelectorList?, public val end: SelectorList?) : GroupRule() {
    override val text: String get() = block("@scope" + (start?.let { " ($it)" } ?: "") + (end?.let { " to ($it)" } ?: ""), rules)
}

@InternalKiteWebApi
public class StartingStyleRule internal constructor() : GroupRule() { override val text: String get() = block("@starting-style", rules) }

@InternalKiteWebApi
public class ImportRule internal constructor(public val url: String, public val media: MediaList, /** The layer: null for none, an empty text for one without a name. */ public val layer: String?, public val supportsText: String?, public val isSupported: Boolean) : CssRule() {
    /** The sheet, when it has arrived. */
    public var imported: StyleSheet? = null
        set(v) { field = v; v?.importedBy = this; sheet?.changed() }
    override val text: String get() = StringBuilder("@import url(").also { CssToken.writeString(it, url) }.append(')').append(if (layer == null) "" else if (layer.isEmpty()) " layer" else " layer($layer)")
        .append(if (supportsText == null) "" else " supports($supportsText)").append(if (media.size == 0) "" else " $media").append(';').toString()
}

@InternalKiteWebApi
public class NamespaceRule internal constructor(public val prefix: String, public val uri: String) : CssRule() {
    override val text: String get() = StringBuilder("@namespace ").also { if (prefix.isNotEmpty()) { CssToken.writeIdent(it, prefix); it.append(' ') }; it.append("url("); CssToken.writeString(it, uri) }.append(");").toString()
}

/** A rule with descriptors: `@font-face`, `@counter-style`, `@property` and `@page`. */
@InternalKiteWebApi
public class DescriptorRule internal constructor(public val kind: String, public val name: String, public val descriptors: LinkedHashMap<String, List<CssToken>>, internal val style: DeclarationBlock?) : CssRule() {
    /** The declarations of `@page`. */
    public val styleBlock: DeclarationBlock? get() = style
    public fun descriptor(name: String): String? = descriptors[name]?.let { CssToken.text(it) }
    override val text: String get() {
        val body = if (kind == "page") style!!.text else descriptors.entries.joinToString(" ") { "${it.key}: ${descriptorText(it.key, it.value)};" }
        val head = "@$kind" + if (name.isEmpty()) "" else if (kind == "page") " $name" else StringBuilder(" ").also { CssToken.writeIdent(it, name) }.toString()
        return "$head { $body${if (body.isEmpty()) "" else " "}}"
    }
    private fun descriptorText(key: String, v: List<CssToken>): String = CssToken.text(v).let { t -> if (key == "src") t.replace(Regex(",(?=\\S)"), ", ") else t }
}

@InternalKiteWebApi
public class KeyframesRule internal constructor(public var name: String) : CssRule(), RuleHolder {
    override val rules: ArrayList<CssRule> = ArrayList()
    override val text: String get() {
        val n = StringBuilder().also { if (WideKeyword.of(name) != null || name.lowercase() == "none" || name.isEmpty()) CssToken.writeString(it, name) else CssToken.writeIdent(it, name) }
        return if (rules.isEmpty()) "@keyframes $n { \n}" else "@keyframes $n { \n" + rules.joinToString("") { "  " + it.text + "\n" } + "}"
    }
}

@InternalKiteWebApi
public class KeyframeRule internal constructor(/** From 0 to 1. */ public var offsets: List<Double>, public val style: DeclarationBlock) : CssRule() {
    public val keyText: String get() = offsets.joinToString(", ") { CssToken.formatNumber(it * 100) + "%" }
    override val text: String get() = style.text.let { d -> keyText + " { " + d + if (d.isEmpty()) "}" else " }" }
    public fun setKey(text: String): Boolean { offsets = SheetParser.keys(CssTokenizer.tokenize(text)) ?: return false; sheet?.changed(); return true }
}

/** Turns tokens into rules. */
internal class SheetParser(private val sheet: StyleSheet) {
    fun parse(tokens: List<CssToken>, parent: CssRule?, single: Boolean = false): ArrayList<CssRule> {
        val out = ArrayList<CssRule>()
        rules(tokens, parent, out, parent == null, 0, single)
        return out
    }

    private fun add(rule: CssRule, parent: CssRule?, out: ArrayList<CssRule>) { rule.sheet = sheet; rule.parent = parent; out.add(rule) }

    private fun rules(tokens: List<CssToken>, parent: CssRule?, out: ArrayList<CssRule>, isTop: Boolean, depth: Int, single: Boolean = false) {
        if (depth > MAX_DEPTH) return
        val nesting = styleParent(parent)
        val isScoped = nesting != null || generateSequence(parent) { it.parent }.any { it is ScopeRule }
        var loose = ArrayList<CssToken>()
        fun flush() {
            if (loose.any { it.type != CssTokenType.SPACE && it.type != CssTokenType.SEMICOLON }) {
                val block = DeclarationBlock(loose, sheet.context)
                if (block.size > 0) { block.onChange = { sheet.changed() }; add(NestedDeclarations(block), parent, out) }
            }
            loose = ArrayList()
        }
        var stage = 0
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            if (t.type == CssTokenType.SPACE || t.type == CssTokenType.SEMICOLON && isScoped || isTop && (t.type == CssTokenType.CDO || t.type == CssTokenType.CDC)) { i++; continue }
            if (t.type == CssTokenType.AT_KEYWORD) {
                var end = i + 1
                while (end < tokens.size && tokens[end].type != CssTokenType.SEMICOLON && tokens[end].type != CssTokenType.CURLY) end++
                val block = tokens.getOrNull(end)?.takeIf { it.type == CssTokenType.CURLY }
                val prelude = DeclarationBlock.trim(tokens.subList(i + 1, end))
                val name = Matcher.lower(t.text)
                i = end + 1
                if (isScoped) flush()
                val rule = at(name, prelude, block, parent, isTop, if (single) 0 else stage, depth) ?: continue
                if (isTop) stage = when (rule) { is ImportRule -> maxOf(stage, if (out.any { it is LayerStatement }) 1 else 0); is LayerStatement -> if (stage == 0) 0 else stage; is NamespaceRule -> 2; else -> 3 }
                add(rule, parent, out)
                continue
            }
            // A declaration of a nested rule, or a rule with a selector.
            if (isScoped && isDeclaration(tokens, i)) {
                var end = i
                while (end < tokens.size && tokens[end].type != CssTokenType.SEMICOLON) end++
                loose.addAll(tokens.subList(i, end)); loose.add(SEMICOLON)
                i = end + 1
                continue
            }
            var end = i
            while (end < tokens.size && tokens[end].type != CssTokenType.CURLY && !(isScoped && tokens[end].type == CssTokenType.SEMICOLON)) end++
            if (end >= tokens.size || tokens[end].type == CssTokenType.SEMICOLON) { i = end + 1; continue }
            val prelude = DeclarationBlock.trim(tokens.subList(i, end))
            val block = tokens[end]
            i = end + 1
            if (isTop) stage = 3
            if (parent is KeyframesRule) { keys(prelude)?.let { k -> add(KeyframeRule(k, style(block.children)), parent, out) }; continue }
            val list = SelectorParser(prelude, nesting?.selectors, sheet.namespaces, relative = isScoped).parseList() ?: continue
            flush()
            val rule = StyleRule(list, style(ownDeclarations(block.children)), prelude)
            add(rule, parent, out)
            if (block.children.any { it.type == CssTokenType.CURLY || it.type == CssTokenType.AT_KEYWORD }) nested(block.children, rule, depth)
        }
        flush()
    }

    /** The declarations before the first nested rule belong to the rule itself. */
    private fun ownDeclarations(tokens: List<CssToken>): List<CssToken> {
        if (tokens.none { it.type == CssTokenType.CURLY || it.type == CssTokenType.AT_KEYWORD }) return tokens
        return tokens.subList(0, firstRule(tokens))
    }
    private fun firstRule(tokens: List<CssToken>): Int {
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            if (t.type == CssTokenType.SPACE || t.type == CssTokenType.SEMICOLON) { i++; continue }
            if (t.type == CssTokenType.AT_KEYWORD) return i
            if (!isDeclaration(tokens, i)) {
                var end = i
                while (end < tokens.size && tokens[end].type != CssTokenType.CURLY && tokens[end].type != CssTokenType.SEMICOLON) end++
                if (end < tokens.size && tokens[end].type == CssTokenType.CURLY) return i
                i = end + 1; continue
            }
            while (i < tokens.size && tokens[i].type != CssTokenType.SEMICOLON) i++
        }
        return tokens.size
    }
    private fun nested(tokens: List<CssToken>, rule: StyleRule, depth: Int) = rules(tokens.subList(firstRule(tokens), tokens.size), rule, rule.rules, false, depth + 1)

    /** Whether a declaration starts at [i]: a name and a colon, and it is not `a:hover {`. */
    private fun isDeclaration(tokens: List<CssToken>, i: Int): Boolean {
        if (tokens[i].type != CssTokenType.IDENT) return false
        var c = i + 1
        while (c < tokens.size && tokens[c].type == CssTokenType.SPACE) c++
        if (c >= tokens.size || tokens[c].type != CssTokenType.COLON) return false
        if (tokens[i].text.startsWith("--")) return true
        var end = c
        while (end < tokens.size && tokens[end].type != CssTokenType.SEMICOLON && tokens[end].type != CssTokenType.CURLY) end++
        return end >= tokens.size || tokens[end].type == CssTokenType.SEMICOLON
    }

    private fun style(tokens: List<CssToken>) = DeclarationBlock(tokens, sheet.context).also { it.onChange = { sheet.changed() } }

    private fun layerName(t: List<CssToken>): String? {
        val x = DeclarationBlock.trim(t)
        if (x.isEmpty() || x.size % 2 == 0) return null
        x.forEachIndexed { i, c -> if (if (i % 2 == 0) c.type != CssTokenType.IDENT || !Matcher.isCustomIdent(c.text) else !c.isDelim('.')) return null }
        return x.joinToString("") { it.text }
    }

    private fun at(name: String, prelude: List<CssToken>, block: CssToken?, parent: CssRule?, isTop: Boolean, stage: Int, depth: Int): CssRule? {
        val inStyle = styleParent(parent) != null
        fun <T> group(rule: T): T where T : CssRule, T : RuleHolder { rule.sheet = sheet; rule.parent = parent; rules(block!!.children, rule, rule.rules, false, depth + 1); return rule }
        if (block == null) return when (name) {
            "import" -> if (isTop && stage < 1 && !sheet.isConstructed) import(prelude) else null
            "namespace" -> {
                val t = Condition.parts(prelude)
                if (!isTop || stage > 2 || t.isEmpty() || t.size > 2) return null
                val uri = t.last().let { if (it.type == CssTokenType.STRING || it.type == CssTokenType.URL) it.text else if (it.isFunction("url")) it.children.firstOrNull { c -> c.type == CssTokenType.STRING }?.text else null } ?: return null
                val prefix = if (t.size == 2) t[0].takeIf { it.type == CssTokenType.IDENT }?.text ?: return null else ""
                sheet.namespaces[prefix] = uri
                NamespaceRule(prefix, uri)
            }
            "layer" -> {
                val names = ArrayList<String>()
                var from = 0
                for (i in 0..prelude.size) if (i == prelude.size || prelude[i].type == CssTokenType.COMMA) { names.add(layerName(prelude.subList(from, i)) ?: return null); from = i + 1 }
                LayerStatement(names)
            }
            else -> null
        }
        return when (name) {
            "media" -> group(MediaRule(MediaList.parse(prelude)))
            "supports" -> { val c = Supports.parse(prelude) ?: return null; group(SupportsRule(CssToken.text(prelude), c.test { null } == true)) }
            "layer" -> { val n = if (prelude.isEmpty()) null else layerName(prelude) ?: return null; group(LayerRule(n)) }
            "starting-style" -> if (prelude.isEmpty()) group(StartingStyleRule()) else null
            "container" -> container(prelude)?.let { group(it) }
            "scope" -> scope(prelude, parent)?.let { group(it) }
            "keyframes", "-webkit-keyframes" -> {
                val t = prelude.singleOrNull() ?: return null
                if (inStyle || t.type != CssTokenType.STRING && (t.type != CssTokenType.IDENT || !Matcher.isCustomIdent(t.text) || t.isIdent("none"))) return null
                group(KeyframesRule(t.text))
            }
            "font-face" -> if (prelude.isEmpty() && !inStyle) DescriptorRule("font-face", "", descriptors(block.children, FONT_FACE), null) else null
            "counter-style" -> prelude.singleOrNull()?.takeIf { !inStyle && it.type == CssTokenType.IDENT && Matcher.isCustomIdent(it.text) && Matcher.lower(it.text) !in setOf("none", "decimal", "disc", "square", "circle", "disclosure-open", "disclosure-closed") }?.let { DescriptorRule("counter-style", it.text, descriptors(block.children, COUNTER), null) }
            "property" -> prelude.singleOrNull()?.takeIf { !inStyle && it.type == CssTokenType.IDENT && it.text.startsWith("--") && it.text.length > 2 }?.let { property(it.text, descriptors(block.children, PROPERTY)) }
            "page" -> if (inStyle) null else DescriptorRule("page", CssToken.text(prelude), LinkedHashMap(), style(block.children))
            else -> null
        }
    }

    private fun property(name: String, d: LinkedHashMap<String, List<CssToken>>): DescriptorRule? {
        val syntax = CustomSyntax.parse(d["syntax"]?.singleOrNull()?.takeIf { it.type == CssTokenType.STRING }?.text ?: return null) ?: return null
        if (d["inherits"]?.singleOrNull()?.let { it.isIdent("true") || it.isIdent("false") } != true) return null
        val initial = d["initial-value"]
        if (initial == null) { if (!syntax.isUniversal) return null } else if (!syntax.isUniversal && !(syntax.parse(initial, ValueContext()) ?: return null).let { isIndependent(it) } || ValueParser.hasSubstitution(initial)) return null
        return DescriptorRule("property", name, d, null)
    }

    private fun descriptors(tokens: List<CssToken>, known: Set<String>): LinkedHashMap<String, List<CssToken>> {
        val out = LinkedHashMap<String, List<CssToken>>()
        var i = 0
        while (i < tokens.size) {
            var end = i
            while (end < tokens.size && tokens[end].type != CssTokenType.SEMICOLON) end++
            val part = DeclarationBlock.trim(tokens.subList(i, end))
            if (part.isNotEmpty() && part[0].type == CssTokenType.IDENT) {
                val c = part.indexOfFirst { it.type == CssTokenType.COLON }
                val name = Matcher.lower(part[0].text)
                val value = if (c > 0) DeclarationBlock.trim(part.subList(c + 1, part.size)) else emptyList()
                if (c > 0 && part.subList(1, c).all { it.type == CssTokenType.SPACE } && name in known && (value.isNotEmpty() || name == "initial-value") && isDescriptor(name, value)) { out.remove(name); out[name] = value }
            }
            i = end + 1
        }
        return out
    }
    private fun isDescriptor(name: String, value: List<CssToken>): Boolean = when (name) {
        "font-family" -> Matcher(value, sheet.context).whole(FAMILY)?.let { it is Ident || it is StringValue || it is Keyword } == true
        "font-display" -> value.size == 1 && Matcher.lower(value[0].text) in setOf("auto", "block", "swap", "fallback", "optional")
        "unicode-range" -> UnicodeRange.parse(CssToken.text(value)) != null
        else -> value.none { it.isDelim('!') }
    }

    private fun import(prelude: List<CssToken>): CssRule? {
        val t = prelude
        val first = t.firstOrNull() ?: return null
        val url = if (first.type == CssTokenType.STRING || first.type == CssTokenType.URL) first.text else if (first.isFunction("url")) first.children.firstOrNull { it.type == CssTokenType.STRING }?.text ?: return null else return null
        var rest = DeclarationBlock.trim(t.drop(1))
        var layer: String? = null
        if (rest.firstOrNull()?.isIdent("layer") == true) { layer = ""; rest = DeclarationBlock.trim(rest.drop(1)) }
        else if (rest.firstOrNull()?.isFunction("layer") == true) layerName(rest[0].children)?.let { layer = it; rest = DeclarationBlock.trim(rest.drop(1)) }
        var supports: String? = null
        var holds = true
        val s = rest.firstOrNull()
        if (s?.isFunction("supports") == true) {
            supports = CssToken.text(DeclarationBlock.trim(s.children))
            holds = Supports.test(supports)
            rest = DeclarationBlock.trim(rest.drop(1))
        }
        return ImportRule(url, MediaList.parse(rest), layer, supports, holds)
    }

    private fun container(prelude: List<CssToken>): ContainerRule? {
        val t = Condition.parts(prelude)
        val named = t.firstOrNull()?.type == CssTokenType.IDENT && !t[0].isIdent("not")
        if (named && (!Matcher.isCustomIdent(t[0].text) || Matcher.lower(t[0].text) in setOf("none", "and", "or"))) return null
        val rest = if (named) t.drop(1) else t
        val condition = if (rest.isEmpty()) (if (named) null else return null) else Condition.parse(rest) { containerLeaf(it) } ?: return null
        return ContainerRule(if (named) t[0].text else null, condition, CssToken.text(prelude))
    }
    private fun containerLeaf(x: CssToken): Condition? {
        if (x.isFunction("style")) {
            val inner = DeclarationBlock.trim(x.children)
            fun style(t: List<CssToken>): Condition? {
                val u = DeclarationBlock.trim(t)
                val name = u.firstOrNull()?.takeIf { it.type == CssTokenType.IDENT } ?: return null
                val c = u.indexOfFirst { it.type == CssTokenType.COLON }
                if (c < 0) return if (u.size == 1) Condition.Style(name.text, null, x.toString()) else null
                return Condition.Style(name.text, DeclarationBlock.trim(u.subList(c + 1, u.size)), x.toString())
            }
            return style(inner) ?: Condition.parse(Condition.parts(inner)) { b -> style(b.children) }
        }
        return Condition.feature(x, CONTAINER, CONTAINER - "orientation")
    }

    private fun scope(prelude: List<CssToken>, parent: CssRule?): ScopeRule? {
        val t = Condition.parts(prelude)
        var i = 0
        var start: SelectorList? = null
        var end: SelectorList? = null
        val nested = styleParent(parent)?.selectors
        if (i < t.size && t[i].type == CssTokenType.ROUND) start = SelectorParser(t[i++].children, nested, sheet.namespaces, allowPseudoElements = false).parseForgiving()
        if (i < t.size) { if (!t[i].isIdent("to") || t.getOrNull(i + 1)?.type != CssTokenType.ROUND || i + 2 != t.size) return null; end = SelectorParser(t[i + 1].children, null, sheet.namespaces, relative = true, allowPseudoElements = false).parseForgiving() }
        return ScopeRule(start, end)
    }

    companion object {
        private const val MAX_DEPTH = 100
        private val SEMICOLON = CssToken(CssTokenType.SEMICOLON)
        private val FAMILY by lazy { Properties.grammar("<family>") }
        private val CONTAINER = setOf("width", "height", "inline-size", "block-size", "aspect-ratio", "orientation")
        private val FONT_FACE = setOf("font-family", "src", "font-style", "font-weight", "font-stretch", "unicode-range", "font-display", "font-feature-settings", "font-variation-settings", "size-adjust", "ascent-override", "descent-override", "line-gap-override")
        private val COUNTER = setOf("system", "symbols", "additive-symbols", "negative", "prefix", "suffix", "range", "pad", "speak-as", "fallback")
        private val PROPERTY = setOf("syntax", "inherits", "initial-value")

        /** The nearest style rule around [rule], whose selector `&` stands for. A `@scope` in between ends the search. */
        fun styleParent(rule: CssRule?): StyleRule? { var r = rule; while (r != null) { if (r is StyleRule) return r; if (r is ScopeRule) return null; r = r.parent }; return null }

        fun keys(tokens: List<CssToken>): List<Double>? {
            val out = ArrayList<Double>()
            var from = 0
            for (i in 0..tokens.size) if (i == tokens.size || tokens[i].type == CssTokenType.COMMA) {
                val t = Condition.parts(tokens.subList(from, i)).singleOrNull() ?: return null
                out.add(if (t.isIdent("from")) 0.0 else if (t.isIdent("to")) 1.0 else if (t.type == CssTokenType.PERCENTAGE && t.number in 0.0..100.0) t.number / 100 else return null)
                from = i + 1
            }
            return out
        }

        /** Whether a value means the same for every element. */
        fun isIndependent(v: CssValue): Boolean = when (v) {
            is Dimension -> !Units.factor(v.unit).isNaN()
            is CalcValue -> Calc.toValue(v, Calc.simplify(v.node)) != null
            is ListValue -> v.items.all { isIndependent(it) }
            is FunctionValue -> v.argument?.let { isIndependent(it) } ?: true
            is Keyword -> v != Keyword.CURRENT_COLOR
            else -> true
        }
    }
}

/** `U+0-7F, U+4??`. */
@InternalKiteWebApi
public object UnicodeRange {
    /** Pairs of first and last code point, or null when [text] is wrong. */
    public fun parse(text: String): List<IntRange>? = text.split(',').map { raw ->
        val t = raw.trim().replace("/**/", "").uppercase()
        if (!t.startsWith("U+") || t.length > 15) return null
        val body = t.substring(2)
        val marks = body.count { it == '?' }
        val range = if (marks > 0) { if (!body.endsWith("?".repeat(marks)) || body.length > 6 || '-' in body) return null; (body.replace('?', '0').toIntOrNull(16) ?: return null)..(body.replace('?', 'F').toIntOrNull(16) ?: return null) }
        else { val p = body.split('-'); if (p.size > 2) return null; val a = p[0].toIntOrNull(16) ?: return null; a..(if (p.size == 2) p[1].toIntOrNull(16) ?: return null else a) }
        if (range.first > range.last || range.last > 0x10FFFF) return null
        range
    }
}
