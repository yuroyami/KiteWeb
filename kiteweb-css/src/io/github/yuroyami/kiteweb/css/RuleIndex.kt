package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.dom.Combinator
import io.github.yuroyami.kiteweb.dom.ComplexSelector
import io.github.yuroyami.kiteweb.dom.CompoundSelector
import io.github.yuroyami.kiteweb.dom.KiteElement
import io.github.yuroyami.kiteweb.dom.SelectorList
import io.github.yuroyami.kiteweb.dom.SimpleSelector
import io.github.yuroyami.kiteweb.dom.lowercaseAscii

/** Where a rule comes from. */
@InternalKiteWebApi
public enum class CssOrigin { BROWSER, USER, HINT, AUTHOR }

/** A cascade layer. */
internal class Layer(val name: String, val parent: Layer?) {
    val children = LinkedHashMap<String, Layer>()
    /** Later layers win. What stands in no layer comes after all layers around it. */
    var order = 0
    fun child(path: String): Layer { var l = this; for (p in path.split('.')) { val q = l; l = q.children.getOrPut(p) { Layer(p, q) } }; return l }
    fun number(from: Int): Int { var n = from; for (c in children.values) n = c.number(n); order = n; return n + 1 }
    val fullName: String get() = if (parent?.parent == null) name else parent.fullName + "." + name
}

/** One selector of one rule, ready to be matched. */
internal class IndexedRule(
    val selector: ComplexSelector,
    val style: DeclarationBlock,
    val origin: CssOrigin,
    val layer: Layer,
    val order: Int,
    /** The `@container` and `@scope` rules around it, or null. */
    val containers: List<ContainerRule>?,
    val scopes: List<ScopeRule>?,
    val isStarting: Boolean,
    /** Hashes that some ancestor must have, or no element matches. */
    val ancestors: IntArray,
)

/** Counts which names the ancestors of the present element have. It may say yes wrongly, but never no. */
internal class AncestorFilter {
    private val counts = ShortArray(4096)
    private val stack = ArrayList<IntArray>()
    fun push(e: KiteElement) {
        val h = hashes(e)
        for (x in h) { counts[x and 4095]++; counts[(x ushr 12) and 4095]++ }
        stack.add(h)
    }
    fun pop() { for (x in stack.removeAt(stack.size - 1)) { counts[x and 4095]--; counts[(x ushr 12) and 4095]-- } }
    fun clear() { counts.fill(0); stack.clear() }
    fun mayHave(h: Int) = counts[h and 4095] > 0 && counts[(h ushr 12) and 4095] > 0

    companion object {
        fun hash(kind: Int, name: String): Int { var h = (name.lowercaseAscii().hashCode() + kind) * -1640531527; h = h xor (h ushr 15); return h and 0xFFFFFF }
        private fun hashes(e: KiteElement): IntArray {
            val classes = e.classes
            val id = e.id
            val out = IntArray(classes.size + 1 + if (id != null) 1 else 0)
            out[0] = hash(1, e.localName)
            for (i in classes.indices) out[i + 1] = hash(2, classes[i])
            if (id != null) out[out.size - 1] = hash(3, id)
            return out
        }
    }
}

/** What a change of a class, an id, an attribute or a state can touch. */
internal class ChangeSet {
    var self = false
    var all = false
    /** Elements below it with one of these names. */
    val below = HashSet<String>()
    /** Elements after it, and what is below them. */
    var siblings = false
    var siblingsAll = false
    val siblingsBelow = HashSet<String>()

    fun addBelow(names: List<String>) { if (names.isEmpty()) all = true else below.addAll(names) }
}

/** All rules of one tree, sorted into buckets by what their last part needs. */
internal class RuleIndex(environment: MediaEnvironment, sheets: List<Pair<StyleSheet, CssOrigin>>) {
    private val byId = HashMap<String, ArrayList<IndexedRule>>()
    private val byClass = HashMap<String, ArrayList<IndexedRule>>()
    private val byAttribute = HashMap<String, ArrayList<IndexedRule>>()
    private val byTag = HashMap<String, ArrayList<IndexedRule>>()
    private val rest = ArrayList<IndexedRule>()
    val byPseudo = HashMap<String, ArrayList<IndexedRule>>()
    val host = ArrayList<IndexedRule>()
    val slotted = ArrayList<IndexedRule>()
    val parts = ArrayList<IndexedRule>()

    /** Change sets by `.class`, `#id`, `[attribute]` and `:state`. */
    val changes = HashMap<String, ChangeSet>()
    /** What a new or a lost child can touch among its siblings and its parent. */
    val structure = ChangeSet()
    var hasStructure = false
    /** For each name inside of a `:has()`, the elements that the `:has()` stands at. */
    val has = HashMap<String, ArrayList<HasAnchor>>()
    val hasAny = ArrayList<HasAnchor>()
    class HasAnchor(/** One of these names is at the element with the `:has()`. Nothing means any element. */ val names: Set<String>, val set: ChangeSet, val looksAtSiblings: Boolean)

    val fontFaces = ArrayList<DescriptorRule>()
    val keyframes = HashMap<String, Pair<KeyframesRule, Layer>>()
    val properties = LinkedHashMap<String, DescriptorRule>()
    val counterStyles = HashMap<String, DescriptorRule>()
    val pages = ArrayList<DescriptorRule>()
    val layers = HashMap<CssOrigin, Layer>()
    var usesContainers = false
    /** Whether a value reads an attribute with `attr()`. */
    var usesAttr = false
    /** What stands after a sibling combinator, for children that come and go. */
    val adjacent = ChangeSet()
    var usesSiblings = false
    var usesStarting = false
    /** Whether a pseudo-element has a transition or an animation. */
    var movesPseudos = false
    private var order = 0

    init {
        for ((s, origin) in sheets) if (!s.isDisabled && s.media.matches(environment)) sheet(s, origin, layers.getOrPut(origin) { Layer("", null) }, environment, 0)
        for (l in layers.values) l.number(0)
    }

    private fun sheet(s: StyleSheet, origin: CssOrigin, layer: Layer, env: MediaEnvironment, depth: Int) {
        if (depth > 50) return
        rules(s.rules, origin, layer, env, null, null, false, depth, null)
    }

    private fun rules(list: List<CssRule>, origin: CssOrigin, layer: Layer, env: MediaEnvironment, containers: List<ContainerRule>?, scopes: List<ScopeRule>?, starting: Boolean, depth: Int, style: StyleRule?) {
        for (r in list) when (r) {
            is StyleRule -> {
                if (r.style.size > 0) for (s in r.selectors.selectors) add(s, r.style, origin, layer, containers, scopes, starting)
                if (r.rules.isNotEmpty()) rules(r.rules, origin, layer, env, containers, scopes, starting, depth, r)
            }
            is NestedDeclarations -> {
                val selectors = if (style != null && scopes?.lastOrNull().let { it == null || generateSequence(r.parent) { p -> p.parent }.indexOf(it) > generateSequence(r.parent) { p -> p.parent }.indexOf(style) }) style.selectors else SCOPE
                for (s in selectors.selectors) add(s, r.style, origin, layer, containers, scopes, starting)
            }
            is MediaRule -> if (r.media.matches(env)) rules(r.rules, origin, layer, env, containers, scopes, starting, depth, style)
            is SupportsRule -> if (r.holds) rules(r.rules, origin, layer, env, containers, scopes, starting, depth, style)
            is LayerRule -> rules(r.rules, origin, layer.child(r.name ?: "\u0000${order++}"), env, containers, scopes, starting, depth, style)
            is LayerStatement -> for (n in r.names) layer.child(n)
            is ContainerRule -> { usesContainers = true; rules(r.rules, origin, layer, env, (containers ?: emptyList()) + r, scopes, starting, depth, style) }
            is ScopeRule -> {
                r.start?.let { register(it) }; r.end?.let { register(it) }
                rules(r.rules, origin, layer, env, containers, (scopes ?: emptyList()) + r, starting, depth, style)
            }
            is StartingStyleRule -> { usesStarting = true; rules(r.rules, origin, layer, env, containers, scopes, true, depth, style) }
            is ImportRule -> if (r.isSupported && r.media.matches(env)) {
                val l = if (r.layer == null) layer else layer.child(r.layer.ifEmpty { "\u0000${order++}" })
                r.imported?.let { if (!it.isDisabled) sheet(it, origin, l, env, depth + 1) }
            }
            is KeyframesRule -> { val old = keyframes[r.name]; if (old == null || wins(layer, old.second)) keyframes[r.name] = r to layer }
            is DescriptorRule -> when (r.kind) {
                "font-face" -> fontFaces.add(r)
                "counter-style" -> counterStyles[r.name] = r
                "property" -> { properties.remove(r.name); properties[r.name] = r }
                else -> pages.add(r)
            }
            is NamespaceRule, is KeyframeRule -> Unit
        }
    }
    private fun wins(a: Layer, b: Layer): Boolean { var root = a; while (root.parent != null) root = root.parent!!; root.number(0); return a.order >= b.order }

    private fun add(s: ComplexSelector, style: DeclarationBlock, origin: CssOrigin, layer: Layer, containers: List<ContainerRule>?, scopes: List<ScopeRule>?, starting: Boolean) {
        val r = IndexedRule(s, style, origin, layer, order++, containers, scopes, starting, ancestors(s))
        register(s)
        if (!usesAttr && style.declarations.any { it.value is TokenValue && "attr(" in (it.value as TokenValue).text }) usesAttr = true
        val pseudo = s.pseudoElement
        if (pseudo != null && !movesPseudos && style.declarations.any { it.id == P.TRANSITION_DURATION || it.id == P.TRANSITION_DELAY || it.id == P.ANIMATION_NAME }) movesPseudos = true
        if (pseudo != null) {
            when { pseudo.startsWith("slotted") -> slotted.add(r); pseudo.startsWith("part") -> parts.add(r); else -> byPseudo.getOrPut(if (pseudo == "highlight" || pseudo == "picker") "$pseudo(${s.pseudoArgumentText})" else pseudo) { ArrayList() }.add(r) }
            return
        }
        val last = s.compounds[0].parts
        if (last.any { isHost(it) }) { host.add(r); return }
        for (p in last) if (p is SimpleSelector.Id) { byId.getOrPut(p.id.lowercaseAscii()) { ArrayList() }.add(r); return }
        for (p in last) if (p is SimpleSelector.Class) { byClass.getOrPut(p.name.lowercaseAscii()) { ArrayList() }.add(r); return }
        for (p in last) if (p is SimpleSelector.Type) { byTag.getOrPut(p.lower) { ArrayList() }.add(r); return }
        for (p in last) if (p is SimpleSelector.Attribute) { byAttribute.getOrPut(p.lower) { ArrayList() }.add(r); return }
        rest.add(r)
    }
    private fun isHost(p: SimpleSelector): Boolean = p is SimpleSelector.Host || p is SimpleSelector.AnyOf && p.list.selectors.any { s -> s.compounds[0].parts.any { isHost(it) } }

    /** Names that must stand on an ancestor. */
    private fun ancestors(s: ComplexSelector): IntArray {
        val out = ArrayList<Int>(4)
        var above = false
        for (i in 1 until s.compounds.size) {
            val c = s.combinators[i - 1]
            if (c == Combinator.DESCENDANT || c == Combinator.CHILD) above = true
            // A sibling of an ancestor is no ancestor.
            else { above = false; continue }
            if (above) for (p in s.compounds[i].parts) if (out.size < 4) when (p) {
                is SimpleSelector.Id -> out.add(AncestorFilter.hash(3, p.id))
                is SimpleSelector.Class -> out.add(AncestorFilter.hash(2, p.name))
                is SimpleSelector.Type -> out.add(AncestorFilter.hash(1, p.name))
                else -> Unit
            }
        }
        return out.toIntArray()
    }

    /** Calls [f] for each rule that could match [e]. */
    inline fun candidates(e: KiteElement, filter: AncestorFilter?, f: (IndexedRule) -> Unit) {
        val lists = ArrayList<List<IndexedRule>>(4)
        if (byId.isNotEmpty()) e.id?.let { id -> byId[id.lowercaseAscii()]?.let { lists.add(it) } }
        if (byClass.isNotEmpty()) for (c in e.classes) byClass[c.lowercaseAscii()]?.let { lists.add(it) }
        byTag[e.localName.lowercaseAscii()]?.let { lists.add(it) }
        if (byAttribute.isNotEmpty()) { val a = e.attributes; for (i in a.indices) byAttribute[a[i].localName]?.let { lists.add(it) } }
        lists.add(rest)
        for (l in lists) for (r in l) if (filter == null || r.ancestors.all { filter.mayHave(it) }) f(r)
    }

    // ---- What a change touches ----

    private fun register(list: SelectorList) { for (s in list.selectors) register(s) }
    private fun register(s: ComplexSelector) = register(s, namesOf(s.compounds[0]))

    /** [target] are the names of the elements that a selector around this one is about in the end. */
    private fun register(s: ComplexSelector, target: List<String>) {
        var isSelf = true
        var beside = false
        for (i in s.compounds.indices) {
            if (i > 0) when (s.combinators[i - 1]) {
                Combinator.DESCENDANT, Combinator.CHILD -> { isSelf = false; beside = false }
                else -> { beside = true; usesSiblings = true; if (isSelf) adjacent.self = true else adjacent.addBelow(target) }
            }
            val self = isSelf; val near = beside
            compound(s.compounds[i]) { set ->
                when {
                    self && !near -> set.self = true
                    self -> { set.siblings = true }
                    !near -> set.addBelow(target)
                    else -> if (target.isEmpty()) set.siblingsAll = true else set.siblingsBelow.addAll(target)
                }
            }
        }
        s.pseudoArgument?.let { c -> compound(c) { it.self = true } }
        for (p in s.pseudoStates) part(p, null) { it.self = true }
        if (s.pseudoElement?.startsWith("slotted") == true || s.pseudoElement?.startsWith("part") == true) for (c in s.compounds) compound(c) { it.all = true }
    }

    private fun compound(c: CompoundSelector, mark: (ChangeSet) -> Unit) { for (p in c.parts) part(p, c, mark) }
    private fun set(key: String) = changes.getOrPut(key) { ChangeSet() }

    private fun part(p: SimpleSelector, around: CompoundSelector?, mark: (ChangeSet) -> Unit) {
        when (p) {
            is SimpleSelector.Id -> mark(set("#" + p.id.lowercaseAscii()))
            is SimpleSelector.Class -> mark(set("." + p.name.lowercaseAscii()))
            is SimpleSelector.Attribute -> mark(set("[" + p.lower))
            is SimpleSelector.Pseudo -> when (p.name) {
                "empty", "only-child", "only-of-type" -> { hasStructure = true; mark(structure) }
                "root", "scope" -> Unit
                else -> mark(set(":" + p.name))
            }
            is SimpleSelector.Nth -> { hasStructure = true; mark(structure); p.of?.let { list -> inner(list) { it.siblingsAll = true; it.siblings = true; it.self = true; it.all = true } } }
            is SimpleSelector.AnyOf -> inner(p.list, mark)
            is SimpleSelector.Not -> inner(p.list, mark)
            is SimpleSelector.Host -> p.list?.let { inner(it, mark) }
            is SimpleSelector.Lang -> { set("[lang").all = true; set("[lang").self = true }
            is SimpleSelector.Dir -> { set("[dir").all = true; set("[dir").self = true; set(":dir").all = true }
            is SimpleSelector.Has -> {
                val effect = ChangeSet().also(mark)
                for (s in p.list.selectors) {
                    val sideways = s.leading == Combinator.NEXT_SIBLING || s.leading == Combinator.LATER_SIBLING || s.combinators.any { it == Combinator.NEXT_SIBLING || it == Combinator.LATER_SIBLING }
                    val anchor = HasAnchor(around?.let { namesOf(it).toSet() } ?: emptySet(), effect, sideways)
                    hasAny.add(anchor)
                    for (c in s.compounds) for (n in deepNames(c)) has.getOrPut(n) { ArrayList() }.add(anchor)
                }
            }
            is SimpleSelector.Type, is SimpleSelector.Universal -> Unit
        }
    }
    /** Selectors inside of `:is()` and `:not()`: their parts can stand on other elements than the one outside. */
    private fun inner(list: SelectorList, mark: (ChangeSet) -> Unit) {
        for (s in list.selectors) {
            compound(s.compounds[0], mark)
            for (i in 1 until s.compounds.size) compound(s.compounds[i]) { it.all = true; it.siblingsAll = true; it.siblings = true }
        }
    }
    private fun deepNames(c: CompoundSelector): List<String> {
        val out = ArrayList<String>()
        fun list(l: SelectorList) { for (s in l.selectors) for (x in s.compounds) out.addAll(deepNames(x)) }
        for (p in c.parts) when (p) {
            is SimpleSelector.Id -> out.add("#" + p.id.lowercaseAscii()); is SimpleSelector.Class -> out.add("." + p.name.lowercaseAscii()); is SimpleSelector.Attribute -> out.add("[" + p.lower); is SimpleSelector.Pseudo -> out.add(":" + p.name)
            is SimpleSelector.AnyOf -> list(p.list); is SimpleSelector.Not -> list(p.list); is SimpleSelector.Nth -> p.of?.let { list(it) }; is SimpleSelector.Dir -> out.add("[dir"); is SimpleSelector.Lang -> out.add("[lang")
            else -> Unit
        }
        return out
    }

    companion object {
        val SCOPE: SelectorList by lazy { SelectorList.parse(":where(:scope)") }

        /** The names one of which the element of [c] must have, or nothing when it can be any element. */
        fun namesOf(c: CompoundSelector): List<String> {
            for (p in c.parts) when (p) { is SimpleSelector.Id -> return listOf("#" + p.id.lowercaseAscii()); is SimpleSelector.Class -> return listOf("." + p.name.lowercaseAscii()); else -> Unit }
            for (p in c.parts) when (p) { is SimpleSelector.Type -> return listOf(p.lower); is SimpleSelector.Attribute -> return listOf("[" + p.lower); else -> Unit }
            for (p in c.parts) if (p is SimpleSelector.AnyOf) { val all = p.list.selectors.map { namesOf(it.compounds[0]) }; if (all.isNotEmpty() && all.none { it.isEmpty() }) return all.flatten() }
            return emptyList()
        }

        fun hasName(e: KiteElement, names: Set<String>): Boolean {
            if (e.localName.lowercaseAscii() in names) return true
            e.id?.let { if ("#" + it.lowercaseAscii() in names) return true }
            for (c in e.classes) if ("." + c.lowercaseAscii() in names) return true
            for (a in e.attributes) if ("[" + a.localName in names) return true
            return false
        }
    }
}
