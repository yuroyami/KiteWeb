package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.CssTokenType
import io.github.yuroyami.kiteweb.base.CssTokenizer
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.dom.*

/** What the style part keeps at an element. */
@InternalKiteWebApi
public class StyleData {
    /** The present style, with animations. */
    public var style: ComputedStyle? = null; internal set
    /** The style without animations. */
    internal var base: ComputedStyle? = null
    /** Whether the element had a box or could have one at the last look. */
    public val isShown: Boolean get() = wasShown
    /** The style of the parent when this one was computed. */
    public val above: ComputedStyle? get() = parent
    /** The style by the rules alone, without what animations put over it. */
    public val own: ComputedStyle? get() = base
    internal var parent: ComputedStyle? = null
    internal var pseudos: HashMap<String, ComputedStyle?>? = null
    /** The styles of pseudo-elements before the last change, and what the rules say about them. */
    internal var pseudosBefore: HashMap<String, ComputedStyle?>? = null
    internal var wasShown = false
    /** Only an animation went on. */
    internal var isTicking = false
    internal var isDirty = true
    /** Something below has to be looked at. */
    internal var hasDirtyBelow = true
    /** The object behind the `style` attribute. */
    internal var inline: DeclarationBlock? = null
    internal var writesAttribute = false
    /** A place for the boxes of the layout. */
    public var layout: Any? = null
}

/** What animations and transitions put over the rules of one element. All values are computed. */
@InternalKiteWebApi
public class StyleOverlay(
    public val values: Map<Int, CssValue>, public val custom: Map<String, CustomValue>,
    /** Transitions are stronger than `!important` rules. Animations are not. */
    public val transitions: Map<Int, CssValue>, public val customTransitions: Map<String, CustomValue>,
)

/** The part that knows the running animations. */
@InternalKiteWebApi
public interface StyleAnimator {
    /** [e] has the style [base] from its rules, and had [before] until now, both without animations. Null for [before] means that it was not shown. */
    public fun styled(e: KiteElement, pseudo: String?, before: ComputedStyle?, base: ComputedStyle, isNew: Boolean): StyleOverlay?
    /** [e] is not shown any more. */
    public fun gone(e: KiteElement)
    /** The pseudo-element [pseudo] of [e] has gone away. */
    public fun gone(e: KiteElement, pseudo: String)
    /** Whether something acts on [e], so that it looks at every change of its parent. */
    public fun actsOn(e: KiteElement): Boolean
}

/** A custom property that was registered with `@property` or by a script. */
@InternalKiteWebApi
public class RegisteredProperty(public val syntax: CustomSyntax, public val inherits: Boolean, initial: List<CssToken>?) {
    public val initial: CustomValue? = initial?.let { t -> val text = syntax.parse(t, ValueContext())?.toString() ?: CssToken.text(t); CustomValue(CssTokenizer.tokenize(text), text) }

    public companion object {
        /** Whether [initial] can be the first value for [syntax]. */
        public fun isValid(syntax: CustomSyntax, initial: List<CssToken>?): Boolean {
            if (initial == null) return syntax.isUniversal
            if (ValueParser.hasSubstitution(initial)) return false
            if (syntax.isUniversal) return Substitution.isWellFormed(initial)
            return SheetParser.isIndependent(syntax.parse(initial, ValueContext()) ?: return false)
        }
    }
}

/** The styles of one page: it holds the sheets, hears of each change, and computes only what a change can touch. */
@InternalKiteWebApi
public class StyleTree(public val document: KiteDocument, environment: MediaEnvironment = MediaEnvironment(), public val states: ElementStates? = null) : TreeListener {
    public var environment: MediaEnvironment = environment
        set(v) { field = v; indexes.clear(); browserIndex = null; all() }
    public var fonts: FontMeasures? = null
    public var pageUrl: String? = null
    /** Whether `style` attributes count. A page can forbid them. */
    public var allowsInlineStyles: Boolean = true
    /** Asked before a `style` attribute counts. Changes that scripts make through the object behind it always count. */
    public var inlineGuard: ((KiteElement, String) -> Boolean)? = null
    private fun guarded(e: KiteElement, text: String?): String? = if (!allowsInlineStyles) null else text?.takeIf { inlineGuard?.invoke(e, it) != false }
    public val isQuirks: Boolean get() = document.quirksMode == QuirksMode.QUIRKS
    /** The size of the content box of a container, by the last layout. */
    public var containerSizes: ((KiteElement) -> Pair<Double, Double>?)? = null
    public var animator: StyleAnimator? = null
    /** Called for each element whose style changed in [update]. */
    public var onRestyle: ((KiteElement, ComputedStyle?, ComputedStyle, Effect) -> Unit)? = null
    /** Called when something became dirty. */
    public var onDirty: (() -> Unit)? = null
    public var manualSlot: ((KiteNode) -> KiteElement?)? = null
    /** How many styles were computed, for tests. */
    public var computations: Int = 0; private set

    private val sheets = HashMap<KiteNode, List<StyleSheet>>()
    private val indexes = HashMap<KiteNode, RuleIndex>()
    private var browserIndex: RuleIndex? = null
    private var userSheets: List<StyleSheet> = emptyList()
    private val resolver = StyleResolver(this)
    private var hints: Hints? = null
    private var hintsQuirks = false
    private val structureChanged = LinkedHashSet<KiteNode>()
    private val scriptRegistered = LinkedHashMap<String, RegisteredProperty>()
    private var registeredCache: Map<String, RegisteredProperty>? = null
    private val slotCache = HashMap<KiteShadowRoot, HashMap<String, KiteElement>>()

    // ---- Sheets ----

    /** Sets the sheets of a document or a shadow root, in their order. */
    public fun setSheets(root: KiteNode, list: List<StyleSheet>) {
        sheets[root] = list
        for (s in list) s.onChange = { sheetsChanged(root) }
        sheetsChanged(root)
    }
    public fun setUserSheets(list: List<StyleSheet>) { userSheets = list; browserIndex = null; all() }
    public fun sheetsChanged(root: KiteNode) {
        indexes.remove(root)
        registeredCache = null
        resolver.clear()
        if (root is KiteShadowRoot) { dirty(root.host); below(root.host) { dirty(it) } } else all()
    }
    private fun all() { registeredCache = null; resolver.clear(); document.documentElement?.let { dirty(it); below(it) { e -> dirty(e) } }; onDirty?.invoke() }

    internal fun index(root: KiteNode): RuleIndex? {
        indexes[root]?.let { return it }
        val list = sheets[root] ?: return null
        return RuleIndex(environment, list.map { it to CssOrigin.AUTHOR }).also { indexes[root] = it }
    }
    internal val browserRules: RuleIndex get() = browserIndex ?: RuleIndex(environment, listOfNotNull(BROWSER to CssOrigin.BROWSER, if (isQuirks) QUIRKS to CssOrigin.BROWSER else null) + userSheets.map { it to CssOrigin.USER }).also { browserIndex = it }

    internal val registered: Map<String, RegisteredProperty> get() = registeredCache ?: LinkedHashMap<String, RegisteredProperty>().also { out ->
        index(document)?.properties?.forEach { (n, d) -> CustomSyntax.parse(d.descriptors["syntax"]!![0].text)?.let { out[n] = RegisteredProperty(it, d.descriptors["inherits"]!![0].isIdent("true"), d.descriptors["initial-value"]) } }
        out.putAll(scriptRegistered)
        registeredCache = out
    }
    /** `CSS.registerProperty()`. False when the name is taken. */
    public fun register(name: String, p: RegisteredProperty): Boolean { if (name in scriptRegistered) return false; scriptRegistered[name] = p; all(); return true }

    /** What `@property` or a script says about the custom property [name]. */
    public fun registration(name: String): RegisteredProperty? = registered[name]
    /** The `@keyframes` rule that [e] sees under [name]. */
    public fun keyframes(e: KiteElement, name: String): KeyframesRule? {
        var root: KiteNode? = rootOf(e)
        while (root != null) { index(root)?.keyframes?.get(name)?.let { return it.first }; root = (root as? KiteShadowRoot)?.host?.root }
        return browserRules.keyframes[name]?.first
    }
    public fun fontFaces(): List<DescriptorRule> = index(document)?.fontFaces ?: emptyList()
    public fun counterStyle(name: String): DescriptorRule? = index(document)?.counterStyles?.get(name)
    public fun pageRules(): List<DescriptorRule> = index(document)?.pages ?: emptyList()
    /** The names of the cascade layers of [root] in their order. */
    public fun layerNames(root: KiteNode): List<String> { val out = ArrayList<String>(); fun go(l: Layer) { for (c in l.children.values) { go(c); out.add(c.fullName) } }; index(root)?.layers?.get(CssOrigin.AUTHOR)?.let { go(it) }; return out }

    internal fun environmentValue(name: String): List<CssToken>? {
        val i = listOf("safe-area-inset-top", "safe-area-inset-right", "safe-area-inset-bottom", "safe-area-inset-left").indexOf(name)
        val v = if (i >= 0) environment.safeArea[i] else if (!name.startsWith("keyboard-inset-")) return null else when (name.substring(15)) {
            "height" -> environment.keyboard; "width" -> if (environment.keyboard > 0) environment.width else 0.0
            "top" -> if (environment.keyboard > 0) environment.height - environment.keyboard else 0.0
            "left", "right", "bottom" -> 0.0; else -> return null
        }
        return listOf(CssToken(CssTokenType.DIMENSION, "px", v))
    }

    /** Whether some element has a shadow tree. Without one the top of every tree here is the document, and nobody has to walk there. */
    private var hasShadows = false
    init { var n: KiteNode? = document.firstChild; while (n != null && !hasShadows) { if (n is KiteElement && n.shadowRoot != null) hasShadows = true; n = n.next(document) } }
    internal fun rootOf(n: KiteNode): KiteNode = if (!hasShadows && n.isConnected) document else n.root

    // ---- The tree as it is seen, with shadow trees and slots ----

    /** The slot that shows [n], or null. */
    public fun slotOf(n: KiteNode): KiteElement? {
        val shadow = (n.parent as? KiteElement)?.shadowRoot ?: return null
        if (shadow.isManualSlotAssignment) return manualSlot?.invoke(n)
        val slots = slotCache.getOrPut(shadow) { HashMap<String, KiteElement>().also { m -> for (d in shadow.descendants) if (d is KiteElement && d.isHtml("slot")) { val name = d.attribute("name") ?: ""; if (name !in m) m[name] = d } } }
        return slots[(n as? KiteElement)?.attribute("slot") ?: ""]
    }
    /** The element that [n] stands in on the screen, or null for the root and for what is not shown. */
    public fun flatParent(n: KiteNode): KiteElement? = when (val p = n.parent) { is KiteShadowRoot -> p.host; is KiteElement -> if (p.shadowRoot != null) slotOf(n) else if (p.isHtml("slot") && rootOf(p) is KiteShadowRoot && assigned(p).isNotEmpty()) null else p; else -> null }
    /** The nodes that stand in [e] on the screen. */
    public fun flatChildren(e: KiteElement): List<KiteNode> {
        e.shadowRoot?.let { return it.children.toList() }
        if (e.isHtml("slot") && rootOf(e) is KiteShadowRoot) assigned(e).let { if (it.isNotEmpty()) return it }
        return e.children.toList()
    }
    private fun assigned(slot: KiteElement): List<KiteNode> = (rootOf(slot) as KiteShadowRoot).host.children.filter { (it is KiteElement || it is KiteText) && slotOf(it) === slot }.toList()

    // ---- Asking for a style ----

    public fun data(e: KiteElement): StyleData = e.renderData as? StyleData ?: StyleData().also { e.renderData = it }

    /** The style of [e] as it is now, also inside of something that is not shown. Null when [e] is not in the page. */
    public fun style(e: KiteElement): ComputedStyle? {
        if (!e.isConnected || e.ownerDocument !== document) return null
        flush()
        val chain = ArrayList<KiteElement>()
        var up: KiteElement? = e
        while (up != null) { chain.add(up); val p = flatParent(up); if (p == null && up !== document.documentElement) return null; up = p }
        var parent: ComputedStyle = ComputedStyle.initial
        var root: ComputedStyle? = null
        var isShown = true
        for (i in chain.indices.reversed()) { val s = one(chain[i], parent, root, null, isShown); if (root == null) root = s; parent = s; if (s[P.DISPLAY] == Keyword.NONE) isShown = false }
        return parent
    }

    /** The style of [e] by the last whole [update], without a look at its parents. Only for elements that are shown. */
    public fun shown(e: KiteElement): ComputedStyle? = data(e).style ?: style(e)
    /** The style that [e] has when it stands under something with the style [parent], as the content of an SVG `use` does. */
    public fun styleUnder(e: KiteElement, parent: ComputedStyle): ComputedStyle = shown(e).let { own -> if (own != null && data(e).parent === parent) own else resolver.resolve(e, null, parent, document.documentElement?.let { data(it).style }, null) ?: own ?: parent }
    public fun shownPseudo(e: KiteElement, name: String): ComputedStyle? = shown(e)?.let { pseudoOf(e, name, it) }

    /** The style of a pseudo-element such as `before` or `highlight(name)`, or null when nothing makes it. */
    public fun pseudo(e: KiteElement, name: String): ComputedStyle? {
        val own = style(e) ?: return null
        return pseudoOf(e, name, own)
    }
    internal fun pseudoOf(e: KiteElement, name: String, own: ComputedStyle): ComputedStyle? {
        val d = data(e)
        val all = d.pseudos ?: HashMap<String, ComputedStyle?>().also { d.pseudos = it }
        if (name in all) return all[name]
        val root = document.documentElement?.let { data(it).style }
        var s = resolver.resolve(e, name, own, root, null)
        computations++
        val a = animator
        if (a != null) {
            val before = d.pseudosBefore?.get(name)
            val base = s ?: return null.also { all[name] = null; if (d.pseudosBefore?.remove(name) != null) a.gone(e, name) }
            if (d.wasShown) { a.styled(e, name, before, base, true)?.let { s = overlaid(e, name, own, root, base, it) }; (d.pseudosBefore ?: HashMap<String, ComputedStyle?>().also { d.pseudosBefore = it })[name] = base }
        }
        all[name] = s
        return s
    }

    private fun one(e: KiteElement, parent: ComputedStyle, root: ComputedStyle?, filter: AncestorFilter?, isShown: Boolean): ComputedStyle {
        val d = data(e)
        val old = d.style
        if (old != null && !d.isDirty && !d.isTicking && d.parent === parent && d.wasShown == isShown) return old
        if (old != null && !d.isDirty && !d.isTicking && d.wasShown == isShown && d.parent!!.inheritsLike(parent) && !(parentMatters(d.parent!!, parent)) && animator?.actsOn(e) != true) { d.parent = parent; return old }
        val ticks = d.isTicking
        val same = d.base?.takeIf { !d.isDirty && d.parent === parent }
        val base = same ?: resolver.resolve(e, null, parent, root, filter)!!.also { computations++ }
        var s = base
        val a = animator
        if (a != null) {
            if (isShown) a.styled(e, null, if (d.wasShown) d.base else null, base, same == null)?.let { s = overlaid(e, null, parent, root, base, it) }
            else if (d.wasShown) a.gone(e)
        }
        d.base = base; d.parent = parent; d.isDirty = false; d.isTicking = false; d.pseudos = null
        d.wasShown = isShown
        if (!isShown) d.pseudosBefore = null
        d.style = s
        // A pseudo-element with a transition must start it although nobody looks.
        if (a != null && isShown && !ticks && index(rootOf(e))?.movesPseudos == true) for (n in MOVING) pseudoOf(e, n, s)
        if (old !== s || ticks) { val effect = if (old == null) Effect.LAYOUT else old.difference(s); onRestyle?.invoke(e, old, s, effect) }
        return s
    }
    private fun overlaid(e: KiteElement, pseudo: String?, parent: ComputedStyle, root: ComputedStyle?, base: ComputedStyle, o: StyleOverlay): ComputedStyle {
        if (o.values.isEmpty() && o.custom.isEmpty() && o.transitions.isEmpty() && o.customTransitions.isEmpty()) return base
        val isSimple = o.custom.isEmpty() && o.customTransitions.isEmpty() && o.values.keys.none { it in ENTANGLED } && o.transitions.keys.none { it in ENTANGLED } && (o.values.isEmpty() || base.dependence and ComputedStyle.HAS_IMPORTANT == 0)
        if (isSimple) return base.with(o.values + o.transitions)
        return resolver.resolve(e, pseudo, parent, root, null, overlay = o) ?: base
    }
    /** The style of [e] when the declarations of a keyframe count over all rules. */
    public fun keyframe(e: KiteElement, pseudo: String?, block: DeclarationBlock): ComputedStyle? {
        val d = data(e)
        val parent = if (pseudo == null) d.parent ?: flatParent(e)?.let { data(it).style } ?: ComputedStyle.initial else d.style ?: return null
        return resolver.resolve(e, pseudo, parent, document.documentElement?.takeIf { it !== e || pseudo != null }?.let { data(it).style }, null, keyframe = block)
    }
    /** What stands below [e] is not shown any more. */
    private fun hide(e: KiteElement) { below(e) { val d = it.renderData as? StyleData; if (d != null && d.wasShown) { d.wasShown = false; d.pseudosBefore = null; animator?.gone(it) } } }

    /** The display and the place of the parent can change a child that inherits nothing new, and so can `inherit`. */
    private fun parentMatters(a: ComputedStyle, b: ComputedStyle): Boolean = a.groups.indices.any { !Properties.groupInherits[it] && a.groups[it] !== b.groups[it] && !a.groups[it].contentEquals(b.groups[it]) }

    /** The style at the starting point of a transition, with the rules of `@starting-style`. */
    public fun startingStyle(e: KiteElement): ComputedStyle? {
        if (index(rootOf(e))?.usesStarting != true) return null
        val parent = flatParent(e)?.let { data(it).style } ?: ComputedStyle.initial
        return resolver.resolve(e, null, parent, document.documentElement?.takeIf { it !== e }?.let { data(it).style }, null, starting = true)
    }

    /** Brings every element that is shown up to date. [mayStop] is asked now and then, and true ends the work early; the next call goes on. */
    public fun update(mayStop: () -> Boolean = { false }): Boolean {
        flush()
        val top = document.documentElement ?: return true
        val filter = AncestorFilter()
        class Open(val element: KiteElement, val style: ComputedStyle, val children: List<KiteNode>, var at: Int, val force: Boolean)
        val stack = ArrayList<Open>()
        var root: ComputedStyle? = null
        var steps = 0
        fun enter(e: KiteElement, parent: ComputedStyle, force: Boolean) {
            val d = data(e)
            val before = d.style
            val s = if (force || d.isDirty || d.isTicking || before == null || d.parent !== parent || !d.wasShown) one(e, parent, root, filter, true) else before
            if (root == null) root = s
            val deeper = s !== before
            if (!deeper && !d.hasDirtyBelow) return
            if (s[P.DISPLAY].isKeyword("none")) { if (before != null && before[P.DISPLAY] != Keyword.NONE) hide(e); return }
            d.hasDirtyBelow = false
            filter.push(e)
            stack.add(Open(e, s, flatChildren(e), 0, deeper))
        }
        enter(top, ComputedStyle.initial, false)
        while (stack.isNotEmpty()) {
            val o = stack.last()
            if (o.at >= o.children.size) { stack.removeAt(stack.size - 1); filter.pop(); continue }
            if (++steps % 256 == 0 && mayStop()) { for (x in stack) data(x.element).let { it.hasDirtyBelow = true; if (x.force) for (i in x.at until x.children.size) (x.children[i] as? KiteElement)?.let { c -> data(c).hasDirtyBelow = true } }; return false }
            val c = o.children[o.at++]
            if (c is KiteElement) enter(c, o.style, o.force)
        }
        return true
    }

    // ---- What rules ask ----

    internal fun inlineStyle(e: KiteElement): DeclarationBlock? {
        if (!allowsInlineStyles && (e.renderData as? StyleData)?.inline == null) return null
        if ((e.renderData as? StyleData)?.inline == null && e.attribute("style") == null) return null
        return inline(e).takeIf { it.size > 0 }
    }
    /** The object behind the `style` attribute of [e]. A change of it changes the attribute. */
    public fun inline(e: KiteElement): DeclarationBlock {
        val d = data(e)
        d.inline?.let { return it }
        val b = DeclarationBlock(CssTokenizer.tokenize(guarded(e, e.attribute("style")).orEmpty()), ValueContext(isQuirks && e.isHtml, null))
        b.onChange = { d.writesAttribute = true; try { e.setAttribute("style", b.text) } finally { d.writesAttribute = false } }
        d.inline = b
        return b
    }
    internal fun hints(e: KiteElement): DeclarationBlock? {
        val h = hints?.takeIf { hintsQuirks == isQuirks } ?: Hints(isQuirks, null).also { hints = it; hintsQuirks = isQuirks }
        return h.of(e)
    }
    internal fun placeOf(e: KiteElement): Pair<Int, Int> { val all = e.parent?.children?.filterIsInstance<KiteElement>()?.toList() ?: listOf(e); return all.indexOf(e) + 1 to all.size }

    private fun container(e: KiteElement, name: String?, test: (ComputedStyle) -> Boolean): KiteElement? {
        var up = flatParent(e)
        while (up != null) {
            val s = data(up).style ?: return null
            if ((name == null || s[P.CONTAINER_NAME].spaceItems.any { it is Ident && it.name == name }) && test(s)) return up
            up = flatParent(up)
        }
        return null
    }
    /** The size of the container that units such as `cqw` ask about. */
    internal fun containerSize(e: KiteElement, vertical: Boolean): Double? {
        usesContainerUnits = true
        val c = container(e, null) { s -> val t = s[P.CONTAINER_TYPE].spaceItems; t.any { it.isKeyword("size") } || vertical == s.isVertical && t.any { it.isKeyword("inline-size") } } ?: return null
        return containerSizes?.invoke(c)?.let { if (vertical) it.second else it.first }
    }
    internal fun containerHolds(r: ContainerRule, e: KiteElement): Boolean {
        val condition = r.condition
        var needsWidth = false; var needsHeight = false; var needsInline = false; var needsBlock = false
        condition?.test { c -> if (c is Condition.Feature) when (c.name) { "width" -> needsWidth = true; "height" -> needsHeight = true; "inline-size" -> needsInline = true; "block-size" -> needsBlock = true; else -> { needsWidth = true; needsHeight = true } }; null }
        val c = container(e, r.name) { s ->
            val t = s[P.CONTAINER_TYPE].spaceItems
            val both = t.any { it.isKeyword("size") }; val line = both || t.any { it.isKeyword("inline-size") }
            val w = if (s.isVertical) both else line; val h = if (s.isVertical) line else both
            (!needsWidth || w) && (!needsHeight || h) && (!needsInline || line) && (!needsBlock || both)
        } ?: return false
        if (condition == null) return true
        val style = data(c).style!!
        val size = containerSizes?.invoke(c)
        return condition.test { x ->
            when (x) {
                is Condition.Feature -> {
                    if (size == null) return@test null
                    val (w, h) = size
                    if (x.name == "orientation") return@test x.equal == null || x.equal.isIdent(if (h >= w) "portrait" else "landscape")
                    val v = when (x.name) { "width" -> w; "height" -> h; "inline-size" -> if (style.isVertical) h else w; "block-size" -> if (style.isVertical) w else h; else -> w / h }
                    val computer = Computer(style, document.documentElement?.let { data(it).style }, environment, fonts, pageUrl, { vertical -> containerSize(c, vertical) }, null).also { it.fontSize = style.fontSize; it.own = style }
                    Condition.compare(x, v) { t -> when (t.type) { CssTokenType.NUMBER -> t.number; CssTokenType.DIMENSION -> computer.px(t.number, Matcher.lower(t.text)); CssTokenType.FUNCTION -> (Calc.parse(t, null)?.let { computer.walk(CalcValue(it.first, it.second)) }).let { (it as? Dimension)?.value ?: (it as? NumberValue)?.value }; else -> null } }
                }
                is Condition.Style, is Condition.Range -> styleHolds(x, StyleQuery(c, style, { style.custom[it] }, { n -> flatParent(c)?.let { data(it).style }?.custom?.get(n) }))
                else -> null
            }
        } == true
    }
    /** What a style condition asks about: the element, what is known of its style, and the custom properties of it and of its parent. */
    internal class StyleQuery(val element: KiteElement, val style: ComputedStyle, val custom: (String) -> CustomValue?, val inherited: (String) -> CustomValue?, val computer: Computer? = null)

    internal fun styleHolds(x: Condition, q: StyleQuery): Boolean? {
        val computer = q.computer ?: Computer(ComputedStyle.initial, document.documentElement?.let { data(it).style }, environment, fonts, pageUrl, null, null).also { it.fontSize = q.style.fontSize; it.own = q.style }
        val source = object : Substitution.Source {
            override fun variable(name: String) = q.custom(name)?.tokens
            override fun parentVariable(name: String) = q.inherited(name)?.tokens
            override fun environment(name: String) = environmentValue(name)
            override fun attribute(name: String) = q.element.getAttribute(name)
        }
        if (x is Condition.Range) {
            // A name alone stands for the value of the property.
            val v = x.values.map { t ->
                val raw = t.singleOrNull()?.takeIf { it.type == CssTokenType.IDENT && it.text.startsWith("--") }?.let { q.custom(it.text)?.tokens ?: return null } ?: Substitution.apply(t, source) ?: return null
                measure(DeclarationBlock.trim(raw), computer) ?: return null
            }
            if (v.any { it.second != v[0].second && !(it.first == 0.0 && it.second == CalcType.NUMBER) && !(v[0].first == 0.0 && v[0].second == CalcType.NUMBER) }) return null
            return x.signs.indices.all { i ->
                val c = if (kotlin.math.abs(v[i].first - v[i + 1].first) < 1e-6) 0 else v[i].first.compareTo(v[i + 1].first)
                when (x.signs[i]) { "<" -> c < 0; "<=" -> c <= 0; ">" -> c > 0; ">=" -> c >= 0; else -> c == 0 }
            }
        }
        x as Condition.Style
        if (!x.name.startsWith("--")) {
            if (q.computer != null) return null
            val p = Properties[Matcher.lower(x.name)] ?: return null
            val out = ArrayList<Boolean>()
            val ok = ValueParser.parseDeclaration(p, x.value ?: return null, ValueContext()) { id, v -> out.add(computer.walk(v) == q.style[id]) }
            return ok && out.all { it }
        }
        val v = q.custom(x.name)
        val known = registered[x.name]
        if (x.value == null) return v != null && (known == null || v.text != known.initial?.text)
        val wide = x.value.singleOrNull()?.takeIf { it.type == CssTokenType.IDENT }?.let { WideKeyword.of(it.text) }
        if (wide != null) return when (wide) {
            WideKeyword.INITIAL -> v?.text == known?.initial?.text
            WideKeyword.INHERIT -> v?.text == q.inherited(x.name)?.text
            WideKeyword.UNSET -> v?.text == (if (known?.inherits == false) known.initial else q.inherited(x.name))?.text
            else -> null
        }
        val tokens = DeclarationBlock.trim(Substitution.apply(x.value, source) ?: return null)
        val text = if (known == null || known.syntax.isUniversal) CssToken.text(tokens) else computer.walk(known.syntax.parse(tokens, ValueContext()) ?: return false).toString()
        return v != null && text == v.text.trim()
    }
    private fun measure(t: List<CssToken>, computer: Computer): Pair<Double, CalcType>? {
        val one = t.singleOrNull() ?: return null
        val v = when (one.type) {
            CssTokenType.NUMBER -> return one.number to CalcType.NUMBER
            CssTokenType.PERCENTAGE -> return one.number to CalcType.PERCENT
            CssTokenType.DIMENSION -> computer.walk(Dimension(one.number, Matcher.lower(one.text)))
            CssTokenType.FUNCTION -> Calc.parse(one, null)?.let { computer.walk(CalcValue(it.first, it.second)) }
            else -> null
        }
        return when (v) {
            is NumberValue -> v.value to CalcType.NUMBER
            is Percentage -> v.value to CalcType.PERCENT
            is Dimension -> CalcType.ofUnit(v.unit)?.let { v.value * Units.factor(v.unit) to it }
            else -> null
        }
    }
    /** The condition of one branch of `if()`. */
    internal fun branchHolds(condition: List<CssToken>, query: () -> StyleQuery): Boolean {
        val c = Condition.parse(Condition.parts(condition)) { x ->
            when {
                x.isFunction("style") -> Condition.style(x)
                x.isFunction("supports") -> Condition.Known(Supports.test(CssToken.text(x.children)), x.toString())
                x.isFunction("media") -> Condition.Known(MediaList.parse(CssToken.text(x.children)).matches(environment), x.toString())
                else -> null
            }
        } ?: return false
        return c.test { styleHolds(it, query()) } == true
    }
    private fun sourceOf(s: ComputedStyle, e: KiteElement) = object : Substitution.Source {
        override fun variable(name: String) = s.custom[name]?.tokens
        override fun environment(name: String) = environmentValue(name)
        override fun attribute(name: String) = e.getAttribute(name)
    }
    /** The length [text] in CSS pixels, seen from outside of all elements as in media queries, or null when it is none. */
    public fun length(text: String): Double? {
        val t = CssTokenizer.tokenize(text).filter { it.type != CssTokenType.SPACE }.singleOrNull() ?: return null
        val s = ComputedStyle.initial
        val computer = Computer(s, null, environment, fonts, pageUrl, null, null).also { it.fontSize = s.fontSize; it.own = s }
        return when (t.type) {
            CssTokenType.NUMBER -> if (t.number == 0.0) 0.0 else null
            CssTokenType.DIMENSION -> computer.px(t.number, t.text.lowercase())
            CssTokenType.FUNCTION -> (Calc.parse(t, null)?.let { computer.walk(CalcValue(it.first, it.second)) } as? Dimension)?.value
            else -> null
        }
    }

    /** Whether some style asks for the size of a container, so that it is only right after a layout. */
    public val hasContainers: Boolean get() = usesContainerUnits || indexes.values.any { it.usesContainers } || browserIndex?.usesContainers == true
    internal var usesContainerUnits = false
    /** The layout calls this after the content box of a container got another size. */
    public fun containerChanged(e: KiteElement) { below(e) { d -> if (index(rootOf(d))?.usesContainers == true || (data(d).base?.dependence ?: 0) and ComputedStyle.USES_CONTAINER != 0) dirty(d) } }
    /** The measures of fonts changed because a font arrived. */
    public fun fontsChanged() { document.documentElement?.let { r -> dirtyFonts(r); below(r) { dirtyFonts(it) } }; resolver.clear() }
    private fun dirtyFonts(e: KiteElement) { if ((data(e).base?.dependence ?: 0) and ComputedStyle.USES_FONT != 0) dirty(e) }
    /** The animated style of [e] has to be made again. */
    public fun animationChanged(e: KiteElement) {
        if (!e.isConnected) return
        val d = data(e)
        if (d.isTicking) return
        d.isTicking = true
        // The style of a pseudo-element is made again when the layout asks for it.
        d.pseudos = null
        markUp(e)
    }

    // ---- Changes ----

    /** Marks [e]. */
    public fun dirty(e: KiteElement) {
        val d = data(e)
        if (d.isDirty && d.style == null && d.hasDirtyBelow) { markUp(e); return }
        d.isDirty = true
        d.pseudos = null
        markUp(e)
    }
    private fun markUp(e: KiteElement) {
        var up: KiteElement? = flatParent(e)
        while (up != null) { val d = data(up); if (d.hasDirtyBelow) break; d.hasDirtyBelow = true; up = flatParent(up) }
        onDirty?.invoke()
    }
    /** Every element below [e], also in shadow trees. */
    private inline fun below(e: KiteElement, f: (KiteElement) -> Unit) {
        val stack = ArrayList<KiteNode>()
        e.shadowRoot?.let { stack.add(it) }
        stack.add(e)
        while (stack.isNotEmpty()) {
            val top = stack.removeAt(stack.size - 1)
            var n = top.next(top)
            while (n != null) { if (n is KiteElement) { f(n); n.shadowRoot?.let { stack.add(it) } }; n = n.next(top) }
        }
    }

    private fun apply(set: ChangeSet, e: KiteElement) {
        if (set.self) dirty(e)
        if (set.all) below(e) { dirty(it) } else if (set.below.isNotEmpty()) below(e) { if (RuleIndex.hasName(it, set.below)) dirty(it) }
        if (set.siblings || set.siblingsAll || set.siblingsBelow.isNotEmpty()) {
            var s = e.nextSiblingElement
            while (s != null) {
                if (set.siblings) dirty(s)
                if (set.siblingsAll) below(s) { dirty(it) } else if (set.siblingsBelow.isNotEmpty()) below(s) { if (RuleIndex.hasName(it, set.siblingsBelow)) dirty(it) }
                s = s.nextSiblingElement
            }
        }
    }
    private fun indexesFor(e: KiteElement): List<RuleIndex> { val out = arrayListOf(browserRules); index(rootOf(e))?.let { out.add(it) }; e.shadowRoot?.let { s -> index(s)?.let { out.add(it) } }; var s = slotOf(e); while (s != null) { index(rootOf(s))?.let { out.add(it) }; s = slotOf(s) }; return out }

    private fun changed(e: KiteElement, name: String) {
        for (i in indexesFor(e)) {
            i.changes[name]?.let { apply(it, e) }
            i.has[name]?.let { list -> for (a in list) anchors(e, a) }
        }
    }
    private fun anchor(e: KiteElement, a: RuleIndex.HasAnchor) { if (a.names.isEmpty() || RuleIndex.hasName(e, a.names)) apply(a.set, e) }
    /** A `:has()` above or before [from] can have a new answer. */
    private fun anchors(from: KiteNode, a: RuleIndex.HasAnchor) {
        var up: KiteNode? = from
        while (up != null) {
            if (up is KiteElement) {
                if (up !== from) anchor(up, a)
                if (a.looksAtSiblings) { var s = up.previousSiblingElement; while (s != null) { anchor(s, a); s = s.previousSiblingElement } }
            }
            up = up.parent
        }
    }

    /** A state of [e] such as `hover` changed. */
    public fun stateChanged(e: KiteElement, name: String) { resolver.forgetAnswers(); if (e.isConnected) changed(e, ":$name") }

    override fun attributeChanged(element: KiteElement, attribute: KiteAttribute, old: String?, new: String?) {
        val name = attribute.localName
        if (attribute.namespace == null && name == "style") {
            val d = element.renderData as? StyleData
            if (d?.inline != null && !d.writesAttribute) styleAttributeChanged(element, guarded(element, new))
            if (element.isConnected) { dirty(element); changed(element, "[style") }
            return
        }
        if (attribute.namespace == null && (name == "slot" && element.parent is KiteElement || name == "name" && element.isHtml("slot"))) { slotCache.clear(); val host = (rootOf(element) as? KiteShadowRoot)?.host ?: element.parentElement; if (host != null && host.isConnected) { host.childElements.forEach { dirty(it) }; dirty(host); data(host).hasDirtyBelow = true } }
        if (!element.isConnected) return
        if (attribute.namespace == null) when (name) {
            "class" -> {
                val a = splitWords(old); val b = splitWords(new)
                for (c in a) if (c !in b) changed(element, "." + c.lowercaseAscii())
                for (c in b) if (c !in a) changed(element, "." + c.lowercaseAscii())
            }
            "id" -> { old?.let { changed(element, "#" + it.lowercaseAscii()) }; new?.let { changed(element, "#" + it.lowercaseAscii()) } }
            "part", "exportparts" -> { dirty(element); if (name == "exportparts") below(element) { dirty(it) } }
        }
        changed(element, "[$name")
        STATES[name]?.let { for (s in it) { changed(element, ":$s"); if (name == "disabled" || name == "dir" || name == "contenteditable") below(element) { d -> for (i in indexesFor(d)) i.changes[":$s"]?.let { x -> apply(x, d) } } } }
        if (name in Hints.NAMES || element.isSvg) dirty(element)
        if (name in Hints.DEEP) { dirty(element); below(element) { dirty(it) } }
        // attr() can be in any value.
        if (usesAttributes(element)) dirty(element)
    }
    private fun usesAttributes(e: KiteElement) = (e.renderData as? StyleData)?.style != null && (index(rootOf(e))?.usesAttr == true || e.attribute("style")?.contains("attr(") == true)

    override fun childrenChanged(parent: KiteNode, added: List<KiteNode>, removed: List<KiteNode>, previous: KiteNode?, next: KiteNode?) {
        if (rootOf(parent) is KiteShadowRoot || slotCache.isNotEmpty()) slotCache.clear()
        for (r in removed) forget(r)
        if (!parent.isConnected) return
        for (a in added) if (a is KiteElement) { markFresh(a) }
        if (parent is KiteElement) onDirty?.invoke()
        structureChanged.add(parent)
        val index = index(rootOf(parent))
        if (index != null && index.hasAny.isNotEmpty() && (added.any { it is KiteElement } || removed.any { it is KiteElement } || index.hasStructure)) {
            for (a in index.hasAny) { (parent as? KiteElement)?.let { anchor(it, a) }; anchors(parent, a); if (a.looksAtSiblings) { var s = (previous ?: parent.lastChild); while (s != null) { if (s is KiteElement) anchor(s, a); s = s.previousSibling } } }
        }
    }
    private fun markFresh(e: KiteElement) { val d = data(e); d.isDirty = true; d.hasDirtyBelow = true; markUp(e); (e.parent as? KiteElement)?.let { data(it).hasDirtyBelow = true; markUp(it) } }

    /** What left the page keeps its `style` object and nothing else. */
    private fun forget(n: KiteNode) {
        fun one(e: KiteElement) { val d = e.renderData as? StyleData ?: return; if (d.wasShown) { d.wasShown = false; d.pseudosBefore = null; animator?.gone(e) }; d.style = null; d.base = null; d.parent = null; d.pseudos = null; d.isDirty = true; d.hasDirtyBelow = true; d.layout = null; e.shadowRoot?.let { indexes.remove(it) } }
        if (n is KiteElement) { one(n); below(n) { one(it) } }
    }

    override fun textChanged(node: KiteCharacterData, old: String, offset: Int, removed: Int, added: Int) { if (node.isConnected && old.isEmpty() != node.data.isEmpty()) node.parent?.let { structureChanged.add(it); onDirty?.invoke() } }
    override fun shadowAttached(host: KiteElement) { hasShadows = true; slotCache.clear(); if (host.isConnected) { dirty(host); data(host).hasDirtyBelow = true; host.childElements.forEach { dirty(it) } } }

    /** The place among the siblings counts only once for many changes of one parent. */
    private fun flush() {
        if (structureChanged.isEmpty()) return
        val all = structureChanged.toList()
        structureChanged.clear()
        for (p in all) {
            if (!p.isConnected) continue
            val index = listOfNotNull(browserRules, index(rootOf(p)))
            for (i in index) {
                val place = i.hasStructure; val beside = i.usesSiblings
                if (place && p is KiteElement) apply(i.structure, p)
                if (place || beside) for (c in p.childElements) { if (place) apply(i.structure, c); if (beside) apply(i.adjacent, c) }
            }
            for (c in p.childElements) if (((c.renderData as? StyleData)?.base?.dependence ?: 0) and ComputedStyle.USES_PLACE != 0) dirty(c)
            if (p is KiteElement && p.shadowRoot != null) { dirty(p); data(p).hasDirtyBelow = true }
        }
    }

    public companion object {
        /** Properties that others hang on, so that a change of them needs the whole cascade. */
        private val MOVING = listOf("before", "after")
        private val ENTANGLED: Set<Int> by lazy { ((0 until Properties.computedCount).filter { ComputedStyle.GROUP[it] == ComputedStyle.GROUP[P.FONT_SIZE] && it != P.COLOR } + listOf(P.ZOOM, P.COLOR_SCHEME, P.WRITING_MODE, P.POSITION, P.FLOAT, P.DISPLAY, P.OVERFLOW_X, P.OVERFLOW_Y, P.CONTENT)).toSet() }
        /** Takes the new text of a `style` attribute, also in a page that nobody shows. */
        public fun styleAttributeChanged(e: KiteElement, text: String?) { val d = e.renderData as? StyleData ?: return; if (!d.writesAttribute) d.inline?.replace(text ?: "") }
        private val BROWSER: StyleSheet by lazy { shared(Embedded.browserCss()) }
        private val QUIRKS: StyleSheet by lazy { shared(Embedded.quirksCss()) }
        /** A sheet for the pages of all threads. Blocks are read when somebody looks, so everything is read before the sheet is shared. */
        private fun shared(text: String): StyleSheet {
            fun read(rules: List<CssRule>) { for (r in rules) when (r) { is StyleRule -> { r.style.size; read(r.rules) }; is MediaRule -> read(r.rules); is SupportsRule -> read(r.rules); is NestedDeclarations -> r.style.size; else -> Unit } }
            return StyleSheet.parse(text).also { read(it.rules) }
        }
        /** States that hang on an attribute. */
        private val STATES: Map<String, List<String>> = mapOf(
            "disabled" to listOf("disabled", "enabled", "read-only", "read-write", "valid", "invalid", "user-valid", "user-invalid"), "checked" to listOf("checked", "default", "indeterminate"), "href" to listOf("link", "any-link", "visited"), "open" to listOf("open", "modal"), "dir" to listOf("dir"), "lang" to listOf("lang"),
            "readonly" to listOf("read-only", "read-write", "valid", "invalid"), "required" to listOf("required", "optional", "valid", "invalid", "user-valid", "user-invalid"), "placeholder" to listOf("placeholder-shown"), "value" to listOf("placeholder-shown", "valid", "invalid", "in-range", "out-of-range", "indeterminate", "default"),
            "type" to listOf("checked", "indeterminate", "read-only", "read-write", "required", "optional", "valid", "invalid", "in-range", "out-of-range", "placeholder-shown", "default"), "min" to listOf("in-range", "out-of-range", "valid", "invalid"), "max" to listOf("in-range", "out-of-range", "valid", "invalid"), "pattern" to listOf("valid", "invalid"),
            "selected" to listOf("checked", "default"), "contenteditable" to listOf("read-only", "read-write"), "popover" to listOf("popover-open"), "controls" to emptyList(),
        )
    }
}

private val KiteNode.nextSiblingElement: KiteElement? get() { var n = nextSibling; while (n != null && n !is KiteElement) n = n.nextSibling; return n as KiteElement? }
private val KiteNode.previousSiblingElement: KiteElement? get() { var n = previousSibling; while (n != null && n !is KiteElement) n = n.previousSibling; return n as KiteElement? }
