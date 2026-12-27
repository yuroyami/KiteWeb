package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.CssTokenType
import io.github.yuroyami.kiteweb.base.CssTokenizer
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.dom.KiteElement
import io.github.yuroyami.kiteweb.dom.KiteNode
import io.github.yuroyami.kiteweb.dom.KiteShadowRoot
import io.github.yuroyami.kiteweb.dom.MatchContext
import io.github.yuroyami.kiteweb.dom.MatchMemory
import io.github.yuroyami.kiteweb.dom.SelectorList

/** A rule that fits the element, with what decides its weight. */
private class Matched(val style: DeclarationBlock, val origin: CssOrigin, /** How many shadow trees are around the rule. */ val depth: Int, val isAttribute: Boolean, val layer: Layer?, val specificity: Int, val proximity: Int, val order: Int) {
    val layerOrder: Int get() = layer?.order ?: Int.MAX_VALUE
}

/** Turns the rules that fit an element into its computed style. */
internal class StyleResolver(private val tree: StyleTree) {
    private val matched = ArrayList<Matched>()
    private val cache = HashMap<Key, ComputedStyle>()
    private val substituted = HashMap<String, List<CssValue>?>()

    private class Key(val blocks: Array<DeclarationBlock>, val parent: ComputedStyle, val isHtmlRoot: Boolean, val extra: String) {
        private val versions = IntArray(blocks.size) { blocks[it].version }
        private val hash = blocks.fold(parent.seed) { h, b -> h * 31 + b.seed + b.version } + extra.hashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?): Boolean = other is Key && other.hash == hash && other.parent === parent && other.isHtmlRoot == isHtmlRoot && other.extra == extra && other.blocks.size == blocks.size && versions.contentEquals(other.versions) && blocks.indices.all { blocks[it] === other.blocks[it] }
    }
    /** What selectors remember until the tree changes. */
    private val memory = MatchMemory()
    private var memoryOf = -1L
    fun forgetAnswers() { memoryOf = -1 }
    fun clear() { cache.clear(); substituted.clear() }

    /** The style of [e], or of its [pseudo] element. Null when no rule makes the pseudo-element. */
    fun resolve(e: KiteElement, pseudo: String?, parent: ComputedStyle, root: ComputedStyle?, filter: AncestorFilter?, starting: Boolean = false, overlay: StyleOverlay? = null, keyframe: DeclarationBlock? = null): ComputedStyle? {
        val version = tree.document.version.toLong()
        if (version != memoryOf) { memory.clear(); memoryOf = version }
        matched.clear()
        collect(e, pseudo, filter, starting)
        if (pseudo != null && matched.none { it.origin != CssOrigin.HINT } && pseudo != "marker") return null
        matched.sortWith(NORMAL)
        val usesAttributes = matched.any { m -> m.style.declarations.any { it.value is TokenValue && usesAttr((it.value as TokenValue).tokens) } }
        this.overlay = overlay; this.keyframe = keyframe
        val key = if (usesAttributes || cache.size > 5000 || overlay != null || keyframe != null) null else Key(Array(matched.size) { matched[it].style }, parent, root == null, pseudo ?: parentDisplayKind(e))
        if (key != null) cache[key]?.let { return it }
        val style = cascade(e, pseudo, parent, root)
        // What depends on the place or on the container is not the same for the next element with the same rules.
        if (key != null && style.dependence and (ComputedStyle.USES_CONTAINER or ComputedStyle.USES_PLACE) == 0) cache[key] = style
        return style
    }
    private fun parentDisplayKind(e: KiteElement) = if (e.parent is io.github.yuroyami.kiteweb.dom.KiteDocument) "root" else ""
    private fun usesAttr(t: List<CssToken>): Boolean = t.any { it.type == CssTokenType.FUNCTION && Matcher.lower(it.text) == "attr" || it.children.isNotEmpty() && usesAttr(it.children) }

    // ---- Finding the rules ----

    private fun collect(e: KiteElement, pseudo: String?, filter: AncestorFilter?, starting: Boolean) {
        val root = tree.rootOf(e)
        val scopeHost = (root as? KiteShadowRoot)?.host
        var depth = 0
        run { var h = scopeHost; while (h != null) { depth++; h = (h.root as? KiteShadowRoot)?.host } }
        val context = MatchContext(root, tree.isQuirks, scopeHost, tree.states, memory)
        val browser = tree.browserRules
        browse(browser, e, pseudo, context, 0, filter, starting)
        if (pseudo == null) tree.hints(e)?.let { matched.add(Matched(it, CssOrigin.HINT, depth, false, null, 0, 0, 0)) }
        val index = tree.index(root)
        if (index != null) browse(index, e, pseudo, context, depth, filter, starting)
        // Rules of the shadow tree of this element, for `:host`.
        e.shadowRoot?.let { s ->
            val inner = tree.index(s)
            if (inner != null) {
                val c = MatchContext(s, tree.isQuirks, e, tree.states, memory)
                val rules = if (pseudo == null) inner.host else inner.byPseudo[pseudo] ?: emptyList()
                for (r in rules) if (pseudo == null || r.selector.compounds[0].parts.any { it is io.github.yuroyami.kiteweb.dom.SimpleSelector.Host }) take(r, e, c, depth + 1, starting)
            }
        }
        // Rules of the trees whose slots show this element.
        var slot = tree.slotOf(e)
        var d = depth + 1
        while (slot != null) {
            val r = slot.root
            tree.index(r)?.let { i ->
                val c = MatchContext(r, tree.isQuirks, (r as? KiteShadowRoot)?.host, tree.states, memory)
                for (x in i.slotted) if (x.selector.pseudoElement == (if (pseudo == null) "slotted" else "slotted::$pseudo") && x.selector.pseudoArgument!!.matches(e, MatchContext(tree.rootOf(e), tree.isQuirks, null, tree.states, memory)) && slotMatches(x, slot!!, c)) add(x, d, slot!!, starting)
            }
            slot = tree.slotOf(slot)
            d++
        }
        // Rules from outside for the parts that a shadow tree shows.
        if (scopeHost != null) parts(e, pseudo, scopeHost, depth, starting)
        if (pseudo == null) tree.inlineStyle(e)?.let { matched.add(Matched(it, CssOrigin.AUTHOR, depth, true, null, 0, 0, 0)) }
    }

    /** The compound before `::slotted()` must fit the slot. */
    private fun slotMatches(r: IndexedRule, slot: KiteElement, c: MatchContext) = r.selector.compounds[0].parts.isEmpty() && r.selector.compounds.size == 1 || r.selector.matches(slot, c)

    private fun parts(e: KiteElement, pseudo: String?, host: KiteElement, depth: Int, starting: Boolean) {
        var names = e.attribute("part")?.split(' ', '\n', '\t')?.filter { it.isNotEmpty() } ?: return
        var h: KiteElement? = host
        var d = depth - 1
        while (h != null && names.isNotEmpty()) {
            val root = h.root
            tree.index(root)?.let { i ->
                val c = MatchContext(root, tree.isQuirks, (root as? KiteShadowRoot)?.host, tree.states, memory)
                for (x in i.parts) if (x.selector.pseudoElement == (if (pseudo == null) "part" else "part::$pseudo") && x.selector.pseudoArgumentText!!.split(' ').all { it in names } && (x.selector.compounds[0].parts.isEmpty() && x.selector.compounds.size == 1 || x.selector.matches(h!!, c)) && x.selector.pseudoStates.all { p -> io.github.yuroyami.kiteweb.dom.CompoundSelector(listOf(p)).matches(e, c) }) add(x, d, h!!, starting)
            }
            val exported = h.attribute("exportparts")?.split(',')?.map { it.split(':').map { n -> n.trim() } } ?: return
            names = exported.filter { it[0] in names }.map { it.last() }
            h = (root as? KiteShadowRoot)?.host
            d--
        }
    }

    private fun browse(index: RuleIndex, e: KiteElement, pseudo: String?, c: MatchContext, depth: Int, filter: AncestorFilter?, starting: Boolean) {
        if (pseudo == null) index.candidates(e, filter) { take(it, e, c, depth, starting) }
        else index.byPseudo[pseudo]?.let { for (r in it) take(r, e, c, depth, starting) }
    }

    private fun take(r: IndexedRule, e: KiteElement, c: MatchContext, depth: Int, starting: Boolean) {
        if (r.scopes != null) { scoped(r, e, c, depth, starting); return }
        if (r.selector.compounds[0].parts.isEmpty() && r.selector.compounds.size == 1 || r.selector.matches(e, c)) {
            if (r.selector.pseudoStates.isNotEmpty() && !r.selector.pseudoStates.all { p -> io.github.yuroyami.kiteweb.dom.CompoundSelector(listOf(p)).matches(e, c) }) return
            add(r, depth, e, starting)
        }
    }

    private fun add(r: IndexedRule, depth: Int, e: KiteElement, starting: Boolean, proximity: Int = Int.MAX_VALUE) {
        if (r.isStarting && !starting) return
        if (r.containers != null && !r.containers.all { tree.containerHolds(it, e) }) return
        matched.add(Matched(r.style, r.origin, depth, false, r.layer, r.selector.specificity, proximity, r.order))
    }

    /** `@scope`: some element around [e] must be the start, with no end between. */
    private fun scoped(r: IndexedRule, e: KiteElement, c: MatchContext, depth: Int, starting: Boolean) {
        fun roots(level: Int, outer: KiteNode?, within: KiteNode): Int? {
            val s = r.scopes!![level]
            var up: KiteNode? = e
            var steps = 0
            while (up != null) {
                val isRoot = if (s.start == null) (level > 0 && up === outer || level == 0 && isImplicit(up, e)) else up is KiteElement && s.start.matches(up, MatchContext(outer, tree.isQuirks, c.host, tree.states, memory))
                if (isRoot && (outer == null || outer.contains(up)) && !ends(s.end, e, up)) {
                    if (level == r.scopes.size - 1) { if (r.selector.matches(e, MatchContext(up, tree.isQuirks, c.host, tree.states, memory))) return steps }
                    else roots(level + 1, up, within)?.let { return it }
                }
                if (up === outer) break
                up = up.parent
                steps++
            }
            return null
        }
        roots(0, null, tree.rootOf(e))?.let { add(r, depth, e, starting, it) }
    }
    private fun isImplicit(n: KiteNode, e: KiteElement) = n === tree.rootOf(e) || n === e.ownerDocument.documentElement && tree.rootOf(e) === e.ownerDocument
    private fun ends(end: SelectorList?, e: KiteElement, root: KiteNode): Boolean {
        if (end == null) return false
        var up: KiteNode? = e
        val c = MatchContext(root, tree.isQuirks, null, tree.states, memory)
        while (up != null) { if (up is KiteElement && end.matches(up, c) && (up !== root)) return true; if (up === root) break; up = up.parent }
        return false
    }

    // ---- The cascade ----

    /** What animations put over the rules, and the block of a keyframe whose values are asked for. */
    private var overlay: StyleOverlay? = null
    private var keyframe: DeclarationBlock? = null
    private fun push(values: Map<Int, CssValue>, custom: Map<String, CustomValue>) {
        for ((id, v) in values) push(Declaration(id, null, v, false), ANIMATED)
        for ((n, v) in custom) push(Declaration(-1, n, TokenValue(v.tokens, v.text), false), ANIMATED)
    }

    private val winner = arrayOfNulls<CssValue>(Properties.longhandCount)
    private val rank = IntArray(Properties.longhandCount)
    private var declared = arrayOfNulls<Declaration>(256)
    private var level = arrayOfNulls<Matched>(256)
    private var important = BooleanArray(256)
    private var count = 0

    private fun push(d: Declaration, m: Matched) {
        if (count == declared.size) { declared = declared.copyOf(count * 2); level = level.copyOf(count * 2); important = important.copyOf(count * 2) }
        declared[count] = d; level[count] = m; important[count++] = d.isImportant
    }

    private fun cascade(e: KiteElement, pseudo: String?, parent: ComputedStyle, root: ComputedStyle?): ComputedStyle {
        // The strongest declaration comes first.
        count = 0
        overlay?.let { push(it.transitions, it.customTransitions) }
        keyframe?.let { k -> val l = k.declarations; for (i in l.indices.reversed()) if (!l[i].isImportant) push(l[i], KEYFRAME) }
        val strong = matched.filter { m -> m.style.declarations.any { it.isImportant } }
        if (strong.isNotEmpty()) for (m in strong.sortedWith(IMPORTANT).asReversed()) { val l = m.style.declarations; for (i in l.indices.reversed()) if (l[i].isImportant) push(l[i], m) }
        overlay?.let { push(it.values, it.custom) }
        for (k in matched.indices.reversed()) { val m = matched[k]; val l = m.style.declarations; for (i in l.indices.reversed()) if (!l[i].isImportant) push(l[i], m) }

        winner.fill(null)
        var customs: LinkedHashMap<String, Int>? = null
        for (i in 0 until count) {
            val d = declared[i]!!
            if (d.custom != null) { val c = customs ?: LinkedHashMap<String, Int>().also { customs = it }; if (d.custom !in c) c[d.custom] = i }
            else if (winner[d.id] == null) { winner[d.id] = d.value; rank[d.id] = i }
        }
        val computer = Computer(parent, root, tree.environment, tree.fonts, tree.pageUrl, { v -> tree.containerSize(e, v) }, { tree.placeOf(e) })
        computer.zoom = parent.zoom
        computer.fontSize = parent.fontSize
        val custom = if (customs == null && tree.registered.isEmpty()) parent.custom else Customs(e, parent, customs ?: emptyMap(), computer).all()
        val source = object : Substitution.Source {
            override fun variable(name: String) = custom[name]?.tokens
            override fun environment(name: String) = tree.environmentValue(name)
            override fun attribute(name: String) = e.getAttribute(name)
            override fun parentVariable(name: String) = parent.custom[name]?.tokens
            override fun holds(condition: List<CssToken>) = tree.branchHolds(condition) { StyleTree.StyleQuery(e, parent, { custom[it] }, { parent.custom[it] }, computer) }
        }

        fun specified(id: Int): CssValue? {
            var v = winner[id] ?: return null
            var at = rank[id]
            var guard = 0
            while (guard++ < 1000) {
                if (v is TokenValue) v = substitute(id, v, source) ?: return WideKeyword.UNSET
                if (v !is WideKeyword) return v
                if (v !== WideKeyword.REVERT && v !== WideKeyword.REVERT_LAYER && v !== WideKeyword.REVERT_RULE) return v
                val from = level[at]!!
                var next = at + 1
                while (next < count) {
                    val d = declared[next]!!; val m = level[next]!!
                    if (d.id == id && when (v) {
                            WideKeyword.REVERT -> origin(m) < origin(from)
                            WideKeyword.REVERT_LAYER -> m !== from && (origin(m) < origin(from) || m.isAttribute != from.isAttribute || m.layer !== from.layer || m.depth != from.depth || m.origin != from.origin)
                            else -> m !== from
                        }) break
                    next++
                }
                if (next >= count) return WideKeyword.UNSET
                v = declared[next]!!.value; at = next
            }
            return null
        }

        val groups = arrayOfNulls<Array<CssValue>>(Properties.groupSizes.size)
        val initial = ComputedStyle.initial.groups
        fun base(g: Int) = if (Properties.groupInherits[g]) parent.groups[g] else initial[g]
        fun set(id: Int, v: CssValue) { val g = ComputedStyle.GROUP[id]; val a = groups[g] ?: base(g).copyOf().also { groups[g] = it }; a[ComputedStyle.SLOT[id]] = v }
        fun get(id: Int): CssValue { val g = ComputedStyle.GROUP[id]; return (groups[g] ?: base(g))[ComputedStyle.SLOT[id]] }
        // In a group with both kinds, the rest does not come from the parent.
        for (id in MIXED) if (parent.groups[ComputedStyle.GROUP[id]] !== initial[ComputedStyle.GROUP[id]]) set(id, initial[ComputedStyle.GROUP[id]][ComputedStyle.SLOT[id]])
        /** Handles `inherit`, `initial` and `unset`. Null means that a value is left to compute. */
        fun apply(id: Int, v: CssValue, compute: (CssValue) -> CssValue) {
            if (level[rank[id]] === ANIMATED && winner[id] === v) set(id, v)
            else if (v is WideKeyword) {
                val inherits = v === WideKeyword.INHERIT || v !== WideKeyword.INITIAL && Properties[id].isInherited
                if (inherits) set(id, parent[id]) else set(id, compute(Properties[id].initial))
            } else set(id, compute(v))
        }

        // What other values are computed from goes first.
        val early = HashSet<Int>()
        fun first(id: Int, compute: (CssValue) -> CssValue) { early.add(id); specified(id)?.let { apply(id, it, compute) } }
        first(P.ZOOM) { computer.zoom = 1.0; computer.walk(it) }
        val ownZoom = when (val z = get(P.ZOOM)) { is NumberValue -> z.value; is Percentage -> z.value / 100; else -> 1.0 }.let { if (it <= 0) 1.0 else it }
        computer.zoom = parent.zoom * ownZoom
        first(P.COLOR_SCHEME) { it }
        val scheme = get(P.COLOR_SCHEME)
        val words = scheme.spaceItems
        computer.isDark = if (words.any { it.isKeyword("dark") }) tree.environment.isDark || words.none { it.isKeyword("light") } else false
        first(P.WRITING_MODE) { it }
        first(P.DIRECTION) { it }
        val vertical = !get(P.WRITING_MODE).isKeyword("horizontal-tb")
        computer.isVertical = vertical
        first(P.FONT_FAMILY) { computer.compute(P.FONT_FAMILY, it) }
        first(P.MATH_STYLE) { it }
        first(P.MATH_DEPTH) { computer.compute(P.MATH_DEPTH, it) }
        computer.mathDepth = (get(P.MATH_DEPTH) as? NumberValue)?.value ?: 0.0
        early.add(P.FONT_SIZE)
        val size = specified(P.FONT_SIZE)
        // The usual size of `monospace` is smaller, so a size that comes from a word changes with the family.
        val mono = get(P.FONT_FAMILY).isKeyword("monospace"); val was = parent.groups.isNotEmpty() && parent[P.FONT_FAMILY].isKeyword("monospace")
        val familyFactor = if (mono == was || parent.dependence and ComputedStyle.FIXED_SIZE != 0) 1.0 else if (mono) 13.0 / 16 else 16.0 / 13
        var isFixed = parent.dependence and ComputedStyle.FIXED_SIZE != 0
        if (size != null && level[rank[P.FONT_SIZE]] === ANIMATED) { set(P.FONT_SIZE, size); isFixed = true }
        else if (size != null && !(size is WideKeyword && size !== WideKeyword.INITIAL)) {
            val v = if (size is WideKeyword) Keyword.of("medium") else size
            var px = Computer.fontSize(computer, v, get(P.FONT_FAMILY))
            if (v is Keyword && v.name !in RELATIVE_SIZES) isFixed = false
            else if (v is Keyword || v is Percentage || v is Dimension && v.unit in FONT_UNITS) px *= familyFactor
            else isFixed = true
            set(P.FONT_SIZE, Dimension.px(px))
        }
        else if (parent.groups.isNotEmpty()) {
            val f = computer.zoom / parent.zoom * familyFactor
            if (f != 1.0) set(P.FONT_SIZE, Dimension.px(parent.fontSize * f))
        }
        if (strong.isNotEmpty()) computer.dependence = computer.dependence or ComputedStyle.HAS_IMPORTANT
        if (isFixed) computer.dependence = computer.dependence or ComputedStyle.FIXED_SIZE
        computer.fontSize = (get(P.FONT_SIZE) as Dimension).value
        fun snapshot() = ComputedStyle(Array(groups.size) { groups[it]?.copyOf() ?: base(it) }, custom, 0, computer.zoom, computer.isDark)
        for (id in FONT_FIRST) first(id) { computer.compute(id, it) }
        val needsFont = lazy { snapshot() }
        // Units of the font look at this style, so it is made only when a value has such a unit.
        computer.own = null
        for (id in 0 until count) if (declared[id]!!.id >= 0 && usesFontUnit(declared[id]!!.value)) { computer.looksUp = false; computer.own = needsFont.value; break }
        if (winner[P.LINE_HEIGHT]?.let { usesFontUnit(it) } == true) { computer.looksUp = true; first(P.LINE_HEIGHT) { computer.looksUp = "lh" in it.toString() && "rlh" !in it.toString(); computer.compute(P.LINE_HEIGHT, it).also { computer.looksUp = false } }; computer.looksUp = false } else first(P.LINE_HEIGHT) { computer.compute(P.LINE_HEIGHT, it) }
        first(P.COLOR) { computer.compute(P.COLOR, it) }

        // Logical names stand for a side, and the stronger one of the two names wins.
        val rtl = get(P.DIRECTION).isKeyword("rtl")
        for (id in Properties.computedCount until Properties.longhandCount) if (winner[id] != null) {
            val target = Logical.physical(id, (get(P.WRITING_MODE) as Keyword).name, rtl)
            if (winner[target] == null || rank[target] > rank[id]) {
                // `revert` looks for more declarations under the logical name, which is right for the usual cases.
                val v = specified(id)
                if (v != null) { winner[target] = if (v === WideKeyword.INHERIT) parent[Logical.physical(id, parent.word(P.WRITING_MODE), parent.isRtl)].also { set(target, it) }.let { DONE } else v; rank[target] = rank[id] }
            }
        }
        for (id in 0 until Properties.computedCount) if (winner[id] != null && id !in early) {
            if (winner[id] === DONE) continue
            specified(id)?.let { apply(id, it) { v -> computer.compute(id, v) } }
        }

        // Values that hang on each other.
        for (i in 0..3) if (get(P.BORDER_TOP_STYLE + i).let { it.isKeyword("none") || it.isKeyword("hidden") }) { if (px(get(P.BORDER_TOP_WIDTH + i)) != 0.0) set(P.BORDER_TOP_WIDTH + i, Dimension.ZERO) } else if (winner[P.BORDER_TOP_WIDTH + i] == null) set(P.BORDER_TOP_WIDTH + i, computer.compute(P.BORDER_TOP_WIDTH, Keyword.of("medium")))
        val ox = get(P.OVERFLOW_X); val oy = get(P.OVERFLOW_Y)
        fun scrolls(v: CssValue) = !v.isKeyword("visible") && !v.isKeyword("clip")
        if (scrolls(ox) != scrolls(oy)) { if (!scrolls(ox)) set(P.OVERFLOW_X, Keyword.of(if (ox.isKeyword("visible")) "auto" else "hidden")) else set(P.OVERFLOW_Y, Keyword.of(if (oy.isKeyword("visible")) "auto" else "hidden")) }
        // What stands above the page is always out of the flow, and always has a box.
        if (pseudo == null && get(P.OVERLAY).isKeyword("auto")) {
            if (!get(P.POSITION).let { it.isKeyword("absolute") || it.isKeyword("fixed") }) set(P.POSITION, Keyword.of("absolute"))
            if (get(P.DISPLAY).isKeyword("contents")) set(P.DISPLAY, Keyword.of("block"))
        }
        val position = get(P.POSITION)
        val isOut = position.isKeyword("absolute") || position.isKeyword("fixed")
        val display = get(P.DISPLAY)
        if (!display.isKeyword("none") && !display.isKeyword("contents")) {
            if (isOut && !get(P.FLOAT).isKeyword("none")) set(P.FLOAT, Keyword.NONE)
            val inFlex = parent.takeIf { it.groups.isNotEmpty() }?.word(P.DISPLAY)?.let { it.endsWith("flex") || it.endsWith("grid") || it.endsWith("box") } == true
            if (isOut || !get(P.FLOAT).isKeyword("none") || root == null && pseudo == null || inFlex && pseudo != "marker") {
                if (display.isKeyword("inline") || display.toString().startsWith("inline") || display.isKeyword("ruby")) computer.dependence = computer.dependence or ComputedStyle.WAS_INLINE
                set(P.DISPLAY, Computer.blockify(display))
            }
        } else if (display.isKeyword("contents") && root == null && pseudo == null) set(P.DISPLAY, Keyword.of("block"))
        if (pseudo == "before" || pseudo == "after") { if (get(P.CONTENT).isKeyword("normal")) set(P.CONTENT, Keyword.NONE) }
        for (g in groups.indices) { val a = groups[g] ?: continue; val b = base(g); if (a.contentEquals(b)) groups[g] = b }
        return ComputedStyle(Array(groups.size) { groups[it] ?: base(it) }, custom, computer.dependence, computer.zoom, computer.isDark)
    }
    private fun px(v: CssValue) = (v as? Dimension)?.value ?: 0.0
    private fun origin(m: Matched) = if (m.origin == CssOrigin.HINT) CssOrigin.AUTHOR.ordinal else m.origin.ordinal
    private val DONE = Ident("\u0000done")

    private fun usesFontUnit(v: CssValue): Boolean = when (v) {
        is Dimension -> v.unit in FONT_UNITS
        is TokenValue -> true
        is CalcValue -> usesFontUnit(v.node)
        is ListValue -> v.items.any { usesFontUnit(it) }
        is FunctionValue -> v.argument?.let { usesFontUnit(it) } ?: false
        else -> false
    }
    private fun usesFontUnit(n: CalcNode): Boolean = when (n) {
        is CalcNode.Leaf -> n.unit in FONT_UNITS; is CalcNode.Name -> false; is CalcNode.Sum -> n.parts.any { usesFontUnit(it) }; is CalcNode.Product -> n.parts.any { usesFontUnit(it) }
        is CalcNode.Negate -> usesFontUnit(n.of); is CalcNode.Invert -> usesFontUnit(n.of); is CalcNode.Call -> n.args.any { usesFontUnit(it) }
    }

    /** Puts the values of `var()` in and reads the result. Null when it is no value, which makes the property unset. */
    private fun substitute(id: Int, v: TokenValue, source: Substitution.Source): CssValue? {
        val tokens = Substitution.apply(v.tokens, source) ?: return null
        val p = Properties[if (v.shorthand >= 0) v.shorthand else id]
        val key = p.name + ":" + CssToken.text(tokens) + "\u0000" + v.base
        val values = substituted.getOrPut(key) {
            if (substituted.size > 5000) substituted.clear()
            val out = ArrayList<CssValue>()
            if (ValueParser.hasSubstitution(tokens)) null
            else if (ValueParser.parseDeclaration(p, tokens, ValueContext(false, v.base)) { _, x -> out.add(x) }) out else null
        } ?: return null
        return values[p.longhands.indexOf(id)]
    }

    /** The custom properties of one element. They can use each other, but not in a circle. */
    private inner class Customs(val e: KiteElement, val parent: ComputedStyle, val declaredAt: Map<String, Int>, val computer: Computer) : Substitution.Source {
        private val done = HashMap<String, CustomValue?>()
        private val open = ArrayList<String>()
        private val circles = HashSet<String>()

        fun all(): Map<String, CustomValue> {
            for (name in declaredAt.keys) value(name)
            val out = HashMap(parent.custom)
            for ((name, p) in tree.registered) if (name !in declaredAt) {
                // A registered property has its first value everywhere, and may not be inherited.
                if (!p.inherits || name !in out) { val v = p.initial; if (v != null) out[name] = v else out.remove(name) }
            }
            for ((name, v) in done) if (v == null) out.remove(name) else out[name] = v
            return if (out == parent.custom) parent.custom else out
        }

        private fun inherited(name: String): CustomValue? { val p = tree.registered[name]; return if (p == null || p.inherits) parent.custom[name] ?: p?.initial else p.initial }

        fun value(name: String): CustomValue? {
            if (name in done) return done[name]
            var at = declaredAt[name] ?: return inherited(name)
            if (name in open) { for (i in open.indexOf(name) until open.size) circles.add(open[i]); return null }
            if (open.size > 300) return null
            open.add(name)
            var result: CustomValue? = null
            var v = declared[at]!!.value
            var guard = 0
            loop@ while (guard++ < 1000) {
                if (v is WideKeyword) {
                    when (v) {
                        WideKeyword.INITIAL -> result = tree.registered[name]?.initial
                        WideKeyword.INHERIT -> result = parent.custom[name] ?: tree.registered[name]?.initial
                        WideKeyword.UNSET -> result = inherited(name)
                        else -> {
                            val from = level[at]!!
                            var next = at + 1
                            while (next < count) { val d = declared[next]!!; val m = level[next]!!; if (d.custom == name && (if (v === WideKeyword.REVERT) origin(m) < origin(from) else m !== from && (v === WideKeyword.REVERT_RULE || m.layer !== from.layer || m.isAttribute != from.isAttribute || m.depth != from.depth))) break; next++ }
                            if (next < count) { at = next; v = declared[next]!!.value; continue@loop }
                            result = inherited(name)
                        }
                    }
                    break
                }
                val t = v as TokenValue
                val tokens = if (ValueParser.hasSubstitution(t.tokens)) Substitution.apply(t.tokens, this) else t.tokens
                if (tokens == null || name in circles) { result = if (name in circles) null else inherited(name); break }
                if (tokens !== t.tokens) { val wide = tokens.singleOrNull()?.takeIf { it.type == CssTokenType.IDENT }?.let { WideKeyword.of(it.text) }; if (wide != null) { v = wide; continue } }
                result = tree.registered[name]?.let { p ->
                    if (p.syntax.isUniversal) null else {
                        val x = p.syntax.parse(tokens, ValueContext(false, t.base))
                        if (x == null) { result = inherited(name); break@loop }
                        val text = computer.walk(x).toString()
                        CustomValue(CssTokenizer.tokenize(text), text)
                    }
                } ?: CustomValue(tokens, if (tokens === t.tokens) t.text else CssToken.text(tokens).trim())
                break
            }
            open.removeAt(open.size - 1)
            if (name in circles) result = null
            done[name] = result
            return result
        }
        override fun variable(name: String): List<CssToken>? = value(name)?.tokens
        override fun environment(name: String) = tree.environmentValue(name)
        override fun attribute(name: String) = e.getAttribute(name)
        override fun parentVariable(name: String) = (parent.custom[name] ?: tree.registered[name]?.initial)?.tokens
        override fun holds(condition: List<CssToken>) = tree.branchHolds(condition) { StyleTree.StyleQuery(e, parent, { value(it) }, { parent.custom[it] ?: tree.registered[it]?.initial }, computer) }
    }

    private companion object {
        val ANIMATED = Matched(DeclarationBlock(emptyList(), ValueContext()), CssOrigin.AUTHOR, 0, true, null, 0, 0, 0)
        val KEYFRAME = Matched(DeclarationBlock(emptyList(), ValueContext()), CssOrigin.AUTHOR, 0, true, null, 0, 0, 0)
        val FONT_UNITS = setOf("ex", "ch", "cap", "ic", "lh")
        val FONT_FIRST by lazy { listOf(P.FONT_WEIGHT, P.FONT_STYLE, P.FONT_STRETCH, P.FONT_SIZE_ADJUST, P.FONT_VARIATION_SETTINGS, P.FONT_FEATURE_SETTINGS) }
        /** Properties that are not inherited but share a group with some that are. */
        val MIXED by lazy { (0 until Properties.computedCount).filter { !Properties[it].isInherited && Properties.groupInherits[Properties[it].group] } }

        val NORMAL = Comparator<Matched> { a, b ->
            var c = a.origin.compareTo(b.origin)
            if (c == 0 && a.origin == CssOrigin.AUTHOR) c = b.depth.compareTo(a.depth)
            if (c == 0) c = a.isAttribute.compareTo(b.isAttribute)
            if (c == 0) c = a.layerOrder.compareTo(b.layerOrder)
            if (c == 0) c = inner(a, b)
            c
        }
        val IMPORTANT = Comparator<Matched> { a, b ->
            var c = b.origin.compareTo(a.origin)
            if (c == 0 && a.origin == CssOrigin.AUTHOR) c = a.depth.compareTo(b.depth)
            if (c == 0) c = a.isAttribute.compareTo(b.isAttribute)
            if (c == 0) c = b.layerOrder.compareTo(a.layerOrder)
            if (c == 0) c = inner(a, b)
            c
        }
        private fun inner(a: Matched, b: Matched): Int {
            var c = a.specificity.compareTo(b.specificity)
            if (c == 0) c = b.proximity.compareTo(a.proximity)
            return if (c == 0) a.order.compareTo(b.order) else c
        }
    }
}

/** Names that follow the direction of the text. */
@InternalKiteWebApi
public object Logical {
    private val SIDES = listOf("top", "right", "bottom", "left")
    /** The side (0 top, 1 right, 2 bottom, 3 left) where the block or the line starts or ends. */
    public fun side(isBlock: Boolean, isEnd: Boolean, mode: String, rtl: Boolean): Int = when (mode) {
        "horizontal-tb" -> if (isBlock) (if (isEnd) 2 else 0) else if (isEnd != rtl) 1 else 3
        "vertical-rl", "sideways-rl" -> if (isBlock) (if (isEnd) 3 else 1) else if (isEnd != rtl) 2 else 0
        "vertical-lr" -> if (isBlock) (if (isEnd) 1 else 3) else if (isEnd != rtl) 2 else 0
        else -> if (isBlock) (if (isEnd) 1 else 3) else if (isEnd != rtl) 0 else 2
    }

    private val modes = listOf("horizontal-tb", "vertical-rl", "vertical-lr", "sideways-rl", "sideways-lr")
    private val map: Array<IntArray> by lazy { Array(10) { k -> IntArray(Properties.longhandCount) { id -> if (id < Properties.computedCount) id else find(Properties[id].name, modes[k / 2], k % 2 == 1) } } }

    /** The property that [id] means in a text of this direction. */
    public fun physical(id: Int, mode: String, rtl: Boolean): Int = map[modes.indexOf(mode).coerceAtLeast(0) * 2 + if (rtl) 1 else 0][id]

    private fun find(name: String, mode: String, rtl: Boolean): Int {
        val vertical = mode != "horizontal-tb"
        fun id(n: String) = Properties.id(n)
        if (name.endsWith("block-size")) return id(name.replace("block-size", if (vertical) "width" else "height"))
        if (name.endsWith("inline-size")) return id(name.replace("inline-size", if (vertical) "height" else "width"))
        if (name.startsWith("overflow-") || name.startsWith("overscroll-behavior-")) return id(name.substringBeforeLast('-') + "-" + if (name.endsWith("block") != vertical) "y" else "x")
        if (name.endsWith("-radius")) {
            val (b, i) = name.removePrefix("border-").removeSuffix("-radius").split('-')
            val x = SIDES[side(true, b == "end", mode, rtl)]; val y = SIDES[side(false, i == "end", mode, rtl)]
            return id("border-" + (if (x == "top" || x == "bottom") "$x-$y" else "$y-$x") + "-radius")
        }
        val block = "-block-" in name
        val side = SIDES[side(block, "-end" in name, mode, rtl)]
        val axis = if (block) "-block" else "-inline"
        return if (name.startsWith("inset")) id(side) else id(name.replace("$axis-start", "-$side").replace("$axis-end", "-$side"))
    }
}

private val RELATIVE_SIZES = setOf("larger", "smaller", "math")
private val FONT_UNITS = setOf("em", "rem", "ex", "ch", "ic", "cap", "lh", "rlh", "rex", "rch", "ric", "rcap")
