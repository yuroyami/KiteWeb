package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.CssTokenType
import io.github.yuroyami.kiteweb.base.CssTokenizer
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** What a change of a property makes necessary. */
@InternalKiteWebApi
public enum class Effect { NOTHING, LAYER, PAINT, LAYOUT, SHAPING }

/** One property, or a shorthand of several. */
@InternalKiteWebApi
public class Property internal constructor(
    public val id: Int,
    public val name: String,
    public val isInherited: Boolean,
    public val effect: Effect,
    /** Its group in the computed style, or -1. */
    public val group: Int,
    internal val initialText: String,
    private val grammarText: String?,
    internal val quirkLengths: Boolean,
    internal val quirkColors: Boolean,
    /** Whether the direction of the text decides which side it means. */
    public val isLogical: Boolean,
    /** How a shorthand is read, or null for a longhand. */
    public val kind: String?,
    private val longhandNames: List<String>,
) {
    /** Its place in the group. */
    public var slot: Int = -1; internal set
    public val isShorthand: Boolean get() = kind != null
    /** The longhands of a shorthand, or the property itself. */
    public val longhands: IntArray by lazy { if (kind == null) intArrayOf(id) else if (kind == "all") Properties.allOfAll() else IntArray(longhandNames.size) { Properties[longhandNames[it]]!!.id } }
    internal val grammar: Grammar by lazy { Properties.grammar(grammarText!!) }

    /** The grammar of one item, when the property takes a list with commas. */
    internal val item: Grammar by lazy { (grammar as? Grammar.Repeat)?.takeIf { it.commas }?.inner ?: grammar }
    /** The initial value, as a page would write it. */
    public val initial: CssValue by lazy { ValueParser.parse(this, CssTokenizer.tokenize(initialText), ValueContext()) ?: error("$name has a wrong initial value") }
    override fun toString(): String = name
}

/** Every property that KiteWeb implements. The table is in `embed/properties.txt`. */
@InternalKiteWebApi
public object Properties {
    /** All properties by id: longhands first, then shorthands. */
    public val all: List<Property>
    /** How many longhands there are. Their ids are below this. */
    public val longhandCount: Int
    /** How many of the longhands stand in the computed style. The others are logical names. */
    public val computedCount: Int
    /** How many properties each group of the computed style holds. */
    public val groupSizes: IntArray
    /** Whether the properties of a group are inherited. */
    public val groupInherits: BooleanArray
    public val groupNames: List<String>
    private val byName = HashMap<String, Property>()
    /** The second names, such as `-webkit-transform`, with the first ones. */
    public val aliases: Map<String, String>

    init {
        val list = ArrayList<Property>()
        val names = ArrayList<String>()
        val sizes = ArrayList<Int>()
        val inherits = ArrayList<Boolean>()
        val second = LinkedHashMap<String, String>()
        var section = ""
        var computed = 0
        var longhands = 0
        for (line in Embedded.propertiesTxt().lineSequence()) {
            if (line.isEmpty() || line[0] == '#') continue
            if (line[0] == '[') {
                section = line.trim('[', ']')
                if (section == "logical") computed = list.size
                else if (section == "shorthands") longhands = list.size
                else if (section != "aliases") { names.add(section); sizes.add(0); inherits.add(false) }
                continue
            }
            if (section == "aliases") { val (a, b) = line.split(" = "); second[a] = b; continue }
            if (section == "shorthands") {
                val (head, longs) = line.split(" | ")
                val (name, kind) = head.split(" > ")
                list.add(Property(list.size, name, false, Effect.NOTHING, -1, "", null, false, false, false, kind, longs.trim().split(' ')))
                continue
            }
            val (name, marks, initial, grammar) = line.split(" | ", limit = 4)
            val logical = section == "logical"
            val effect = when { 'T' in marks -> Effect.SHAPING; 'L' in marks -> Effect.LAYOUT; 'P' in marks -> Effect.PAINT; 'C' in marks -> Effect.LAYER; else -> Effect.NOTHING }
            val p = Property(list.size, name, 'i' in marks, effect, if (logical) -1 else names.size - 1, initial, grammar, 'q' in marks, 'k' in marks, logical, null, emptyList())
            if (!logical) { p.slot = sizes[p.group]; sizes[p.group]++; if (p.isInherited) inherits[p.group] = true }
            list.add(p)
        }
        list.add(Property(list.size, "all", false, Effect.NOTHING, -1, "", null, false, false, false, "all", emptyList()))
        for (p in list) byName[p.name] = p
        for ((a, b) in second) byName[a] = byName[b] ?: error("$a stands for nothing")
        all = list; longhandCount = longhands; computedCount = computed; groupSizes = sizes.toIntArray(); groupInherits = inherits.toBooleanArray(); groupNames = names; aliases = second
    }

    /** The property named [name], in lower case, or null. Second names give the first one. */
    public operator fun get(name: String): Property? = byName[name]
    public operator fun get(id: Int): Property = all[id]
    public fun id(name: String): Int = (byName[name] ?: error("no property $name")).id

    internal fun allOfAll(): IntArray = all.filter { !it.isShorthand && it.name != "direction" && it.name != "unicode-bidi" }.map { it.id }.toIntArray()

    // The rules of types.txt, each read when it is needed first. A property links to them inside of its own lazy value.
    private val ruleTexts: Map<String, String> by lazy { Embedded.typesTxt().lineSequence().filter { it.isNotEmpty() && it[0] != '#' }.associate { it.substringBefore(" = ") to it.substringAfter(" = ") } }
    private val rules: Map<String, Lazy<Grammar>> by lazy { ruleTexts.mapValues { (_, text) -> lazy { grammar(text) } } }

    internal fun grammar(text: String): Grammar = Grammar.parse(text).also { link(it) }
    internal fun rule(name: String): Grammar = rules.getValue(name).value

    private fun link(g: Grammar) {
        when (g) {
            is Grammar.Type -> if (g.name !in Types.PRIMITIVE && g.name != "family-name") g.rule = (rules[g.name] ?: error("no type <${g.name}>")).value
            is Grammar.Function -> link(g.inner)
            is Grammar.Brackets -> link(g.inner)
            is Grammar.Sequence -> g.parts.forEach { link(it) }
            is Grammar.OneOf -> g.parts.forEach { link(it) }
            is Grammar.AnyOrder -> g.parts.forEach { link(it) }
            is Grammar.Repeat -> link(g.inner)
            is Grammar.NotEmpty -> link(g.inner)
            else -> Unit
        }
    }
}

/** Reads the values of properties. */
@InternalKiteWebApi
public object ValueParser {
    private val SUBSTITUTIONS = setOf("var", "env", "attr", "if", "inherit")

    /** Whether [tokens] hold `var()` or a function like it, so that their meaning is known only for one element. */
    public fun hasSubstitution(tokens: List<CssToken>): Boolean {
        val stack = ArrayList<List<CssToken>>()
        stack.add(tokens)
        while (stack.isNotEmpty()) for (t in stack.removeAt(stack.size - 1)) {
            if (t.type == CssTokenType.FUNCTION && Matcher.lower(t.text) in SUBSTITUTIONS) return true
            if (t.children.isNotEmpty()) stack.add(t.children)
        }
        return false
    }

    /** Reads the value of one longhand, without `inherit` and its family. */
    internal fun parse(p: Property, tokens: List<CssToken>, context: ValueContext): CssValue? {
        val m = Matcher(tokens, context)
        if (m.tokens.isEmpty()) return null
        return whole(p, m)
    }

    private fun whole(p: Property, m: Matcher): CssValue? {
        m.quirkLengths = p.quirkLengths && m.context.quirks
        m.quirkColors = p.quirkColors && m.context.quirks
        val v = m.whole(p.grammar) ?: (if (m.quirkColors && m.tokens.size == 1) Types.quirkColor(m.tokens[0]) else null) ?: return null
        return Normal.of(p.name, v)
    }

    /**
     * Reads the value of [p] and gives each longhand its part, or null when the value is wrong. [tokens] come without
     * `!important`.
     */
    internal fun parseDeclaration(p: Property, tokens: List<CssToken>, context: ValueContext, sink: (Int, CssValue) -> Unit): Boolean {
        val m = Matcher(tokens, context)
        if (m.tokens.isEmpty()) return false
        if (m.tokens.size == 1 && m.tokens[0].type == CssTokenType.IDENT) {
            val wide = WideKeyword.of(m.tokens[0].text)
            if (wide != null) { for (l in p.longhands) sink(l, wide); return true }
        }
        if (hasSubstitution(m.tokens)) {
            if (!Substitution.isWellFormed(tokens)) return false
            val v = TokenValue(tokens, CssToken.text(tokens).trim(), if (p.isShorthand) p.id else -1, context.base)
            for (l in p.longhands) sink(l, v)
            return true
        }
        if (!p.isShorthand) { sink(p.id, whole(p, m) ?: return false); return true }
        val values = Shorthands.parse(p, m) ?: return false
        for (i in values.indices) sink(p.longhands[i], values[i])
        return true
    }
}

/** Brings values to the one form that scripts read, where the grammar allows several. */
internal object Normal {
    private val PAIRS = setOf("border-spacing", "border-top-left-radius", "border-top-right-radius", "border-bottom-left-radius", "border-bottom-right-radius", "border-start-start-radius", "border-start-end-radius",
        "border-end-start-radius", "border-end-end-radius", "border-image-repeat", "scroll-snap-align", "text-overflow", "border-image-slice", "border-image-width", "border-image-outset", "hyphenate-limit-chars")

    fun of(name: String, v: CssValue): CssValue = when (name) {
        "background-size", "mask-size" -> each(v) { x -> if (x is ListValue && x.items.size == 2 && x.items[1].isKeyword("auto")) x.items[0] else x }
        "background-repeat", "mask-repeat" -> each(v) { x -> if (x !is ListValue) x else { val (a, b) = x.items; if (a == b) a else if (a.isKeyword("repeat") && b.isKeyword("no-repeat")) Keyword.of("repeat-x") else if (a.isKeyword("no-repeat") && b.isKeyword("repeat")) Keyword.of("repeat-y") else x } }
        "object-position", "perspective-origin", "mask-position", "offset-anchor", "offset-position" -> each(v) { position(it) }
        "transform-origin" -> origin(v)
        "display" -> display(v)
        "overflow-x", "overflow-y" -> if (v.isKeyword("overlay")) Keyword.AUTO else v
        "position" -> if (v.isKeyword("-webkit-sticky")) Keyword.of("sticky") else v
        "unicode-bidi" -> if (v.isKeyword("-webkit-isolate")) Keyword.of("isolate") else if (v.isKeyword("-webkit-plaintext")) Keyword.of("plaintext") else v
        "cursor" -> if (v is Keyword && v.name.startsWith("-webkit-")) Keyword.of(v.name.removePrefix("-webkit-")) else v
        "zoom" -> if (v.isKeyword("normal")) NumberValue.ONE else v
        "text-emphasis-position" -> if (v is ListValue && v.items[1].isKeyword("right")) v.items[0] else v
        "text-emphasis-style" -> if (v is ListValue && v.items[0].isKeyword("filled")) v.items[1] else v
        "align-items", "align-self", "align-content", "justify-items", "justify-self", "justify-content" -> if (v is ListValue && v.items[0].isKeyword("first")) v.items[1] else v
        "grid-auto-flow" -> if (v is ListValue && v.items[0].isKeyword("row")) v.items[1] else v
        "grid-row-start", "grid-row-end", "grid-column-start", "grid-column-end" -> if (v is ListValue && v.items.size == 3 && v.items[0].isKeyword("span") && v.items[1].let { it is NumberValue && it.value == 1.0 }) ListValue(listOf(v.items[0], v.items[2]), ' ') else v
        "scroll-snap-type" -> if (v is ListValue && v.items[1].isKeyword("proximity")) v.items[0] else v
        "font-style" -> if (v is ListValue && v.items[1].let { it is Dimension && it.value == 14.0 && it.unit == "deg" }) v.items[0] else if (v is ListValue && v.items[1].let { it is Dimension && it.value == 0.0 }) Keyword.NORMAL else v
        "font-feature-settings" -> each(v) { x -> if (x is ListValue && x.items[1].let { it.isKeyword("on") || it is NumberValue && it.value == 1.0 }) x.items[0] else if (x is ListValue && x.items[1].isKeyword("off")) ListValue(listOf(x.items[0], NumberValue.ZERO), ' ') else x }
        "aspect-ratio" -> ratio(v)
        "opacity", "fill-opacity", "stroke-opacity", "stop-opacity", "flood-opacity", "shape-image-threshold" -> if (v is Percentage) NumberValue(v.value / 100) else v
        "transition-timing-function", "animation-timing-function" -> each(v) { easing(it) }
        "overflow-clip-margin" -> if (v is ListValue && v.items[0].isKeyword("padding-box")) v.items[1] else if (v is ListValue && v.items[1].let { it is Dimension && it.value == 0.0 }) v.items[0] else v
        "rotate" -> if (v is ListValue && v.items.size == 2 && v.items[0].isKeyword("z")) v.items[1] else v
        "scale" -> scale(v)
        "translate" -> if (v is ListValue && v.items.size == 3 && isZero(v.items[2])) translate(v.items[0], v.items[1]) else if (v is ListValue && v.items.size == 2) translate(v.items[0], v.items[1]) else v
        "clip" -> if (v is FunctionValue && v.arguments.size == 1) FunctionValue("rect", ListValue(v.arguments[0].spaceItems, ',')) else v
        "clip-path", "shape-outside" -> if (v is ListValue && v.items.size == 2 && v.items[1].isKeyword(if (name == "clip-path") "border-box" else "margin-box")) v.items[0] else v
        in PAIRS -> collapse(v)
        else -> v
    }

    private inline fun each(v: CssValue, f: (CssValue) -> CssValue): CssValue = if (v is ListValue && v.separator == ',') ListValue(v.items.map(f), ',') else f(v)
    private fun isZero(v: CssValue) = v is Dimension && v.value == 0.0
    private fun translate(a: CssValue, b: CssValue) = if (isZero(b)) a else ListValue(listOf(a, b), ' ')
    private fun scale(v: CssValue): CssValue {
        fun n(x: CssValue) = if (x is Percentage) NumberValue(x.value / 100) else x
        if (v !is ListValue) return n(v)
        val a = n(v.items[0]); val b = n(v.items[1]); val c = v.items.getOrNull(2)?.let { n(it) }
        if (c != null && c != NumberValue.ONE) return ListValue(listOf(a, b, c), ' ')
        return if (a == b) a else ListValue(listOf(a, b), ' ')
    }

    /** `1px 1px 1px 1px` is `1px`: what repeats an earlier side is left out. */
    fun collapse(v: CssValue): CssValue {
        if (v !is ListValue || v.separator != ' ') return v
        val fill = v.items.last().isKeyword("fill")
        val all = ArrayList(if (fill) v.items.dropLast(1) else v.items)
        if (all.size > 4 || Slash in all) return v
        if (all.size == 4 && all[3] == all[1]) all.removeAt(3)
        if (all.size == 3 && all[2] == all[0]) all.removeAt(2)
        if (all.size == 2 && all[1] == all[0]) all.removeAt(1)
        if (fill) all.add(v.items.last())
        return ListValue.spaces(all)
    }

    private val CENTER = Keyword.of("center")
    fun position(v: CssValue): CssValue = when {
        v is ListValue -> v
        v.isKeyword("top") || v.isKeyword("bottom") -> ListValue(listOf(CENTER, v), ' ')
        v is Keyword && v.name in setOf("left", "right", "center") || v is Percentage || v is Dimension || v is CalcValue -> ListValue(listOf(v, CENTER), ' ')
        else -> v
    }
    private fun origin(v: CssValue): CssValue {
        val all = v.spaceItems
        val two = if (all.size == 1) position(v) else ListValue(all.take(2), ' ')
        return if (all.size == 3 && !isZero(all[2])) ListValue((two as ListValue).items + all[2], ' ') else two
    }
    private fun ratio(v: CssValue): CssValue {
        val all = v.spaceItems
        val at = all.indexOfFirst { it is NumberValue || it is CalcValue }
        return if (at < 0 || Slash in all) v else ListValue(all + listOf(Slash, NumberValue.ONE), ' ')
    }
    private fun easing(v: CssValue): CssValue {
        if (v is Keyword && v.name == "step-start") return FunctionValue("steps", ListValue(listOf(NumberValue.ONE, Keyword.of("start")), ','))
        if (v is Keyword && v.name == "step-end") return FunctionValue("steps", NumberValue.ONE)
        if (v is FunctionValue && v.name == "steps" && v.arguments.size == 2) return v.arguments[1].let { p ->
            if (p.isKeyword("end") || p.isKeyword("jump-end")) FunctionValue("steps", v.arguments[0]) else if (p.isKeyword("jump-start")) FunctionValue("steps", ListValue(listOf(v.arguments[0], Keyword.of("start")), ',')) else v }
        return v
    }

    private fun display(v: CssValue): CssValue {
        if (v is Keyword) return when (v.name) {
            "flow" -> Keyword.of("block"); "-webkit-flex" -> Keyword.of("flex"); "-webkit-inline-flex" -> Keyword.of("inline-flex"); else -> v
        }
        val names = (v as ListValue).items.map { (it as Keyword).name }
        if ("list-item" in names) {
            val rest = names.filter { it != "list-item" && it != "flow" && it != "block" }
            return ListValue.spaces((rest + "list-item").map { Keyword.of(it) })
        }
        val (outside, inside) = names
        return when {
            inside == "flow" -> Keyword.of(outside)
            outside == "block" && inside != "ruby" && inside != "math" -> Keyword.of(inside)
            outside == "inline" && inside == "flow-root" -> Keyword.of("inline-block")
            outside == "inline" && inside in setOf("table", "flex", "grid") -> Keyword.of("inline-$inside")
            outside == "inline" -> Keyword.of(inside)
            else -> v
        }
    }
}
