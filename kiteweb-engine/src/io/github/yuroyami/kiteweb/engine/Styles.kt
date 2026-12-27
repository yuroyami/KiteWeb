@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.script.*

/** The style sheets of one window: finds them, loads them, and keeps their order. */
internal class Styles(private val window: Window) : TreeListener {
    private val page get() = window.page
    val states = States(window)
    val tree = StyleTree(window.document, environment(), states)
    /** Elements that hold or load a sheet, by the top of their tree. */
    private val owners = HashMap<KiteNode, LinkedHashSet<KiteNode>>()
    private val adopted = HashMap<KiteNode, List<StyleSheet>>()
    private val stale = HashSet<KiteNode>()
    private val queries = ArrayList<MediaQuery>()
    private var preferred: String? = null

    /** Sheets on their way that a script has to wait for. */
    var blocking = 0
        private set

    init {
        tree.pageUrl = window.document.url
        tree.manualSlot = { slotOf(it) }
        tree.onDirty = { if (window.isShown) page.loop.wantFrame() }
        window.document.listeners += listOf(tree, this)
        window.document.states = states
    }

    /** The size that media queries see. */
    fun environment(): MediaEnvironment {
        val v = page.viewport
        val size = window.size
        return MediaEnvironment(size.first, size.second, v.density.toDouble(), v.screenWidth.toDouble(), v.screenHeight.toDouble(), page.isDark, isTouch = page.isTouch, reducesMotion = page.reducesMotion, runsScripts = page.scriptsAllowed && window.runsScripts, safeArea = if (window.parent == null) page.safeArea else listOf(0.0, 0.0, 0.0, 0.0), keyboard = if (window.parent == null) page.keyboard else 0.0)
    }
    fun viewportChanged() {
        val old = tree.environment
        val new = environment()
        if (old.width == new.width && old.height == new.height && old.density == new.density && old.isDark == new.isDark && old.isTouch == new.isTouch && old.reducesMotion == new.reducesMotion && old.safeArea == new.safeArea && old.keyboard == new.keyboard) return
        tree.environment = new
        // Listeners of matchMedia hear of it with the next frame.
        page.loop.wantFrame()
    }
    fun tellQueries() {
        for (q in queries.toList()) {
            val now = q.list.matches(tree.environment)
            if (now != q.last) { q.last = now; window.fire(q, "change", "MediaQueryListEvent", "{\"media\":${json(q.list.toString())},\"matches\":$now}") }
        }
    }
    fun query(text: String): MediaQuery = MediaQuery(MediaList.parse(text), this).also { it.last = it.matches; queries.add(it) }
    fun forget(q: MediaQuery) { queries.remove(q) }

    /** Brings the list of sheets up to date. Everyone who asks for a style calls it first. */
    fun ready(): StyleTree {
        if (stale.isNotEmpty()) { val all = stale.toList(); stale.clear(); for (root in all) tree.setSheets(root, sheets(root).filter { active(it) } + (adopted[root] ?: emptyList())) }
        return tree
    }
    private fun active(s: StyleSheet): Boolean {
        val e = s.owner as? KiteElement ?: return true
        // Sheets with a title are a choice, and the first title is the choice of the page.
        val title = e.attribute("title")?.takeIf { it.isNotEmpty() && e.root is KiteDocument } ?: return true
        return s.wasChosen || title == (preferred ?: title.also { preferred = it })
    }
    private val StyleSheet.wasChosen: Boolean get() = (owner as? KiteElement)?.more?.sheetChosen == true

    fun sheets(root: KiteNode): List<StyleSheet> {
        val all = owners[root] ?: return emptyList()
        if (all.size == 1) return listOfNotNull(sheetOf(all.first()))
        val out = ArrayList<StyleSheet>()
        var left = all.size
        var n: KiteNode? = root.firstChild
        while (n != null && left > 0) { if (n in all) { left--; sheetOf(n)?.let { out.add(it) } }; n = n.next(root) }
        return out
    }
    fun adoptedOf(root: KiteNode) = adopted[root] ?: emptyList()
    fun adopt(root: KiteNode, list: List<StyleSheet>) { adopted[root] = list; for (s in list) s.onChange = { for ((r, l) in adopted) if (s in l) tree.sheetsChanged(r) }; stale.add(root); tree.onDirty?.invoke() }

    private fun sheetOf(n: KiteNode): StyleSheet? = if (n is KiteElement) n.moreOrNull?.sheet else piSheets[n]
    private val piSheets = HashMap<KiteNode, StyleSheet>()
    private fun changed(root: KiteNode) { stale.add(root); tree.onDirty?.invoke() }

    // ---- Finding them ----

    private fun isStyle(e: KiteElement) = e.localName == "style" && (e.isHtml || e.isSvg)
    private fun isLink(e: KiteElement) = e.isHtml("link")

    fun added(node: KiteNode) = forEachShadowIncluding(node) { n ->
        if (n is KiteElement) { if (isStyle(n) && !n.isParserInserted || isLink(n)) take(n) }
        else if (n is KiteProcessingInstruction && n.target == "xml-stylesheet" && n.parent is KiteDocument) instruction(n)
    }

    /** Reads the element again. */
    private fun take(e: KiteElement) {
        if (!e.isConnected || e.ownerDocument !== window.document) return
        drop(e)
        if (isStyle(e)) {
            val type = e.attribute("type")
            if (!type.isNullOrEmpty() && type.lowercaseAscii() != "text/css") return
            val text = Scripts.childText(e)
            if (!window.policy.allowsInline("style-src-elem", e, text, ContentPolicy.Inline.ELEMENT)) { page.loop.post { window.fire(e, "error") }; return }
            page.account.charge(text.length * 4L)
            val s = StyleSheet.parse(text, null, tree.isQuirks, e.attribute("media") ?: "")
            put(e, s)
            imports(s, 0) { window.fire(e, "load") }
        } else {
            val rel = splitWords(e.attribute("rel")).map { it.lowercaseAscii() }
            if ("stylesheet" !in rel && ("preload" in rel || "modulepreload" in rel)) { preload(e, "modulepreload" in rel); return }
            if ("stylesheet" !in rel || e.attribute("disabled") != null || "alternate" in rel && e.attribute("title").isNullOrEmpty()) return
            val type = e.attribute("type")
            if (!type.isNullOrEmpty() && type.substringBefore(';').trim().lowercaseAscii() != "text/css") return
            val address = e.attribute("href")?.takeIf { it.isNotEmpty() }?.let { page.resolve(e.ownerDocument, it) }
            if (address == null) { if (e.attribute("href") != null) page.loop.post { window.fire(e, "error") }; return }
            val cors = e.attribute("crossorigin")
            val media = e.attribute("media") ?: ""
            val token = Any()
            e.more.resource = token
            val blocks = MediaList.parse(media).matches(tree.environment)
            load(address, cors, e.attribute("charset"), blocks, guard = Guard(e, integrity = e.attribute("integrity"))) { s ->
                if (e.moreOrNull?.resource !== token || !e.isConnected) return@load
                if (s == null) { window.fire(e, "error"); return@load }
                if (media.isNotEmpty()) s.media.replace(e.attribute("media") ?: "")
                put(e, s)
                if ("alternate" in rel) s.isDisabled = e.moreOrNull?.sheetChosen != true
                window.fire(e, "load")
            }
        }
    }
    /** Loads something that the page will want soon. The cache of the network half keeps it. */
    private fun preload(e: KiteElement, isModule: Boolean) {
        val address = e.attribute("href")?.takeIf { it.isNotEmpty() }?.let { page.resolve(e.ownerDocument, it) } ?: return
        val media = e.attribute("media").orEmpty(); if (media.isNotEmpty() && !MediaList.parse(media).matches(tree.environment)) return
        val what = e.attribute("as")?.lowercaseAscii().orEmpty()
        val guard = Guard(e, integrity = e.attribute("integrity"))
        val token = "$address $what ${e.attribute("crossorigin")}"
        // The same link came into the page again.
        if (e.more.resource == token) return
        e.more.resource = token
        fun done(ok: Boolean) { if (e.moreOrNull?.resource == token) window.fire(e, if (ok) "load" else "error") }
        if (isModule) { if (what.isEmpty() || what == "script") page.scripts.preload(window, address, guard, ::done) else page.loop.post { done(false) }; return }
        if (what !in setOf("script", "style", "image", "font", "fetch", "track", "video", "audio", "json")) return
        val kind = if (what == "fetch") "" else what
        if (what == "image" && !window.policy.allows("img-src", address, guard) || what == "font" && !window.policy.allows("font-src", address, guard)) { page.loop.post { done(false) }; return }
        val cors = e.attribute("crossorigin") ?: if (what == "font") "anonymous" else null
        page.loads.whole(window, address, kind, blocks = false, mode = if (cors == null) "no-cors" else "cors", credentials = if (cors == null || cors == "use-credentials") "include" else "same-origin", guard = guard) { a -> done(a.error == null) }
    }
    private fun put(e: KiteNode, s: StyleSheet) {
        s.owner = e
        if (e is KiteElement) e.more.sheet = s else piSheets[e] = s
        owners.getOrPut(e.root) { LinkedHashSet() }.add(e)
        changed(e.root)
    }
    private fun drop(e: KiteElement, root: KiteNode = e.root) {
        val m = e.moreOrNull ?: return
        m.resource = null
        val s = m.sheet ?: return
        s.owner = null; s.onChange = null
        m.sheet = null
        val o = owners[root]
        if (o != null && o.remove(e)) changed(root) else for ((r, l) in owners) if (l.remove(e)) changed(r)
    }

    private fun instruction(n: KiteProcessingInstruction) {
        fun read(name: String) = Regex("(?:^|\\s)$name\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')").find(n.data)?.groupValues?.let { it[1] + it[2] }
        if (read("type")?.let { it != "text/css" } == true) return
        val address = page.resolve(n.ownerDocument, read("href") ?: return) ?: return
        load(address, null, null, true) { s -> if (s != null && n.isConnected) { s.media.replace(read("media") ?: ""); put(n, s) } }
    }

    private fun load(address: String, cors: String?, charset: String?, blocks: Boolean, depth: Int = 0, guard: Guard? = null, done: (StyleSheet?) -> Unit) {
        if (blocks) blocking++
        page.loads.whole(window, address, "style", mode = if (cors != null) "cors" else "no-cors", credentials = if (cors == null || cors == "use-credentials") "include" else "same-origin", guard = guard) { a ->
            val type = a.mime?.essence
            val same = KiteUrl.parse(a.url)?.let { KiteOrigin.of(it) } == window.origin
            val fits = type == "text/css" || type == null || tree.isQuirks && same && a.header("x-content-type-options")?.lowercase() != "nosniff"
            fun finish(s: StyleSheet?) { if (blocks) blocking--; try { done(s) } finally { if (blocks && blocking == 0) page.loop.post { page.scripts.stylesArrived(window) } } }
            if (!a.ok || !fits) { if (a.ok) page.console(window, "error", "$address is no style sheet, its type is $type."); finish(null); return@whole }
            val text = decode(a, charset)
            page.account.charge(text.length * 4L)
            val s = StyleSheet.parse(text, a.url, tree.isQuirks)
            s.href = address
            s.isReadable = same || a.kind == "cors" || KiteUrl.parse(address)?.scheme == "data"
            imports(s, depth) { finish(s) }
        }
    }

    /** Loads the sheets that [s] imports, and those that they import. */
    private fun imports(s: StyleSheet, depth: Int, done: () -> Unit) {
        val all = s.rules.filterIsInstance<ImportRule>().filter { it.isSupported }
        if (all.isEmpty() || depth > 20) { page.loop.post(done); return }
        window.blockLoad++
        var open = all.size
        for (r in all) import(r, s, depth) { if (--open == 0) { window.blockLoad--; done(); window.checkLoaded() } }
    }
    fun import(r: ImportRule, s: StyleSheet, depth: Int = 0, done: () -> Unit) {
        val address = KiteUrl.parse(r.url, s.base ?: page.baseOf(window.document))?.href()
        if (address == null || generateSequence(s) { it.importedBy?.sheet }.any { it.href == address }) { done(); return }
        load(address, null, null, true, depth + 1) { t -> if (t != null) r.imported = t; done() }
    }

    private fun decode(a: Answered, charset: String?): String {
        val b = a.body
        val named = a.mime?.parameters?.get("charset")?.let { WebEncoding.forLabel(it) } ?: run {
            // `@charset "...";` counts only when it is the very first thing.
            val head = CharArray(minOf(b.size, 1024)) { (b[it].toInt() and 255).toChar() }.concatToString()
            if (head.startsWith("@charset \"")) head.substring(10).substringBefore("\";", "").takeIf { it.isNotEmpty() }?.let { WebEncoding.forLabel(it) }?.let { if (it.startsWith("UTF-16")) "UTF-8" else it } else null
        } ?: charset?.let { WebEncoding.forLabel(it) } ?: WebEncoding.forLabel(window.document.encoding) ?: "UTF-8"
        return WebEncoding.decode(b, named)
    }

    override fun childrenChanged(parent: KiteNode, added: List<KiteNode>, removed: List<KiteNode>, previous: KiteNode?, next: KiteNode?) {
        for (n in removed) {
            if (owners.isEmpty()) break
            if (n is KiteElement) forEachShadowIncluding(n) { if (it is KiteElement && it.moreOrNull?.let { m -> m.sheet != null || m.resource != null && isLink(it) } == true) drop(it, parent.root) }
            else piSheets.remove(n)?.let { for ((r, l) in owners) if (l.remove(n)) changed(r) }
        }
        if (parent.isConnected) for (n in added) if (n is KiteElement || n is KiteProcessingInstruction) added(n)
        if (parent is KiteElement && isStyle(parent) && !parent.isParserInserted) take(parent)
    }
    override fun textChanged(node: KiteCharacterData, old: String, offset: Int, removed: Int, added: Int) { val p = node.parent; if (p is KiteElement && isStyle(p) && !p.isParserInserted) take(p) }
    override fun parserFinished(element: KiteElement) { if (isStyle(element)) { element.isParserInserted = false; take(element) } }
    override fun attributeChanged(element: KiteElement, attribute: KiteAttribute, old: String?, new: String?) {
        if (attribute.namespace != null) return
        when {
            isStyle(element) -> when (attribute.localName) { "media" -> element.moreOrNull?.sheet?.let { it.media.replace(new ?: ""); changed(element.root) }; "type" -> if (old != new) take(element); "title" -> changed(element.root) }
            isLink(element) -> when (attribute.localName) {
                "media" -> element.moreOrNull?.sheet?.let { it.media.replace(new ?: ""); changed(element.root) }
                "disabled" -> { if (new == null) element.more.sheetChosen = true; take(element) }
                "href", "rel", "type", "crossorigin", "title" -> if (old != new) take(element)
            }
        }
    }
}

/** What selectors ask of the engine. */
internal class States(private val window: Window) : ElementStates {
    /** The element under the pointer and the one that is pressed. All around them are in the state too. */
    var hovered: KiteElement? = null
        private set
    var pressed: KiteElement? = null
        private set
    /** Whether the focus came from the keyboard. */
    var showsFocus = true

    private fun chain(e: KiteElement?, stops: Boolean = true): List<KiteElement> { val out = ArrayList<KiteElement>(); var x = e; while (x != null) { out.add(x); if (stops && window.layers.isRaised(x)) break; x = window.styles.tree.flatParent(x) ?: x.parentElement }; return out }
    private fun swap(old: KiteElement?, new: KiteElement?, name: String) {
        if (old === new) return
        val stops = name != "focus-within"; val a = chain(old, stops).toSet(); val b = chain(new, stops).toSet()
        for (e in a) if (e !in b) window.styles.tree.stateChanged(e, name)
        for (e in b) if (e !in a) window.styles.tree.stateChanged(e, name)
    }
    fun hover(e: KiteElement?) { val old = hovered; hovered = e; swap(old, e, "hover") }
    fun press(e: KiteElement?) { val old = pressed; pressed = e; swap(old, e, "active") }
    fun focusChanged(old: KiteElement?, new: KiteElement?) { for (e in listOfNotNull(old, new)) { window.styles.tree.stateChanged(e, "focus"); window.styles.tree.stateChanged(e, "focus-visible") }; swap(old, new, "focus-within") }

    private fun around(inner: KiteElement?, e: KiteElement, stops: Boolean = true): Boolean { var x: KiteElement? = inner; while (x != null) { if (x === e) return true; if (stops && window.layers.isRaised(x)) return false; x = window.styles.tree.flatParent(x) ?: x.parentElement }; return false }

    override fun matches(element: KiteElement, name: String): Boolean? = when (name) {
        "hover" -> hovered != null && around(hovered, element)
        "active" -> pressed != null && around(pressed, element)
        "focus" -> window.focused === element || window.focused != null && (window.focused!!.root as? KiteShadowRoot)?.host === element
        "focus-visible" -> window.focused === element && showsFocus
        "focus-within" -> window.focused != null && around(window.focused, element, false)
        "target" -> window.url.fragment.let { f -> !f.isNullOrEmpty() && element.isConnected && window.target() === element }
        "defined" -> !element.isHtml || page(element)
        "checked" -> element.moreOrNull?.checked?.let { if (element.isHtml("input")) it && element.attribute("type")?.lowercaseAscii().let { t -> t == "checkbox" || t == "radio" } else if (element.isHtml("option")) it else null }
        "indeterminate" -> if (element.moreOrNull?.indeterminate == true && element.isHtml("input")) true else null
        "popover-open" -> element.moreOrNull?.isPopoverOpen == true
        "-kite-raised" -> window.layers.isRaised(element)
        "modal" -> element.moreOrNull?.isModal == true
        "fullscreen", "-webkit-full-screen" -> window.layers.isFull(element)
        "picture-in-picture", "autofill", "-webkit-autofill" -> false
        else -> null
    }
    private fun page(e: KiteElement): Boolean { val s = e.moreOrNull; return if (isCustomElementName(e.localName) || s?.builtIn != null || e.attribute("is")?.let { isCustomElementName(it) } == true) s?.custom == 2 else true }
}

internal class MediaQuery(val list: MediaList, private val styles: Styles) : WebObject("MediaQueryList") {
    var last = false
    val matches: Boolean get() = list.matches(styles.tree.environment)
    override fun released(page: Page) { styles.forget(this) }
}

// ---- Objects of the scripts ----

internal class SheetObject(val sheet: StyleSheet) : WebObject("CSSStyleSheet") { val list = RuleList(sheet, sheet); override val owner: KiteNode? get() = sheet.owner as? KiteNode }
internal class RuleList(val holder: RuleHolder, val sheet: StyleSheet?) : WebObject("CSSRuleList")
internal class RuleObject(val rule: CssRule, iface: String) : WebObject(iface) { val list by lazy { RuleList(rule as RuleHolder, rule.sheet) }; val style by lazy { styleOf(rule)?.let { StyleObject(it, this, null) } }; val media by lazy { MediaObject((rule as? MediaRule)?.media ?: (rule as ImportRule).media) { rule.sheet?.changed() } } }
internal class MediaObject(val list: MediaList, val changed: () -> Unit) : WebObject("MediaList")
internal class SheetList(override val owner: KiteNode, val read: () -> List<StyleSheet>) : WebObject("StyleSheetList")

/** The declarations of a rule or of a `style` attribute. */
internal class StyleObject(val block: DeclarationBlock, val rule: RuleObject?, override val owner: KiteElement?) : WebObject("CSSStyleProperties")
/** The answer of `getComputedStyle()`, which is always up to date. */
internal class ComputedObject(val window: Window, val element: KiteElement, val pseudo: String?) : WebObject("CSSStyleProperties") { override val owner: KiteNode get() = element }

private fun styleOf(r: CssRule): DeclarationBlock? = when (r) { is StyleRule -> r.style; is NestedDeclarations -> r.style; is KeyframeRule -> r.style; is DescriptorRule -> r.styleBlock; else -> null }

internal val StyleSheet.obj: SheetObject get() = scriptObject as SheetObject? ?: SheetObject(this).also { scriptObject = it }
internal val CssRule.obj: RuleObject get() = handle as RuleObject? ?: RuleObject(this, when (this) {
    is StyleRule -> "CSSStyleRule"; is NestedDeclarations -> "CSSNestedDeclarations"; is MediaRule -> "CSSMediaRule"; is SupportsRule -> "CSSSupportsRule"; is LayerRule -> "CSSLayerBlockRule"; is LayerStatement -> "CSSLayerStatementRule"; is ContainerRule -> "CSSContainerRule"
    is ScopeRule -> "CSSScopeRule"; is StartingStyleRule -> "CSSStartingStyleRule"; is ImportRule -> "CSSImportRule"; is NamespaceRule -> "CSSNamespaceRule"; is KeyframesRule -> "CSSKeyframesRule"; is KeyframeRule -> "CSSKeyframeRule"
    is DescriptorRule -> when (kind) { "font-face" -> "CSSFontFaceRule"; "counter-style" -> "CSSCounterStyleRule"; "property" -> "CSSPropertyRule"; else -> "CSSPageRule" }
}).also { handle = it }

/** Whether scripts of this page may look into the sheet. */
private fun readable(s: StyleSheet): StyleSheet { if (!s.isReadable) throw ScriptError("SecurityError", "Failed to read the 'cssRules' property from 'CSSStyleSheet': Cannot access rules"); return s }

/** The name of a property as a script writes it: `backgroundColor` or `cssFloat`. */
internal fun scriptNames(name: String): List<String> {
    val camel = StringBuilder()
    val parts = name.split('-').filter { it.isNotEmpty() }
    parts.forEachIndexed { i, p -> camel.append(if (i == 0 && !name.startsWith("-")) p else p.replaceFirstChar { it.uppercaseChar() }) }
    val out = arrayListOf(camel.toString())
    if (name.startsWith("-webkit-")) out.add(camel.toString().replaceFirstChar { it.lowercaseChar() })
    if ('-' in name) out.add(name)
    return out.distinct()
}

/** The lines for the bindings: one attribute for each name of each property. */
internal val STYLE_PROPERTIES: List<Pair<String, String>> by lazy { (Properties.all.map { it.name } + Properties.aliases.keys).flatMap { n -> scriptNames(n).map { it to n } }.distinctBy { it.first } }

private fun Window.computed(o: ComputedObject): ComputedStyle? {
    val w = page.windows.firstOrNull { it.document === o.element.ownerDocument } ?: return null
    val tree = w.styles.ready()
    if (tree.hasContainers) w.geometry.ready()
    return when (o.pseudo) { null -> tree.style(o.element); "" -> null; else -> tree.pseudo(o.element, o.pseudo) ?: tree.style(o.element)?.let { s -> if (o.pseudo in REAL_PSEUDOS) s.anonymous("inline") else null } }
}
private val REAL_PSEUDOS = setOf("before", "after", "marker", "backdrop", "first-line", "first-letter", "selection", "placeholder", "file-selector-button", "details-content")

private fun Window.read(o: Any?, name: String): String = when (o) {
    is StyleObject -> o.block.getValue(name)
    is ComputedObject -> computed(o)?.let { Resolved.value(it, name, if (Resolved.needsBox(name)) page.windows.firstOrNull { w -> w.document === o.element.ownerDocument }?.resolvedBox(o.element, o.pseudo) else null) } ?: ""
    is FontFaceStyle -> o.rule.descriptor(name.lowercase()) ?: ""
    else -> ""
}
private fun write(o: Any?, name: String, value: String, important: Boolean = false) {
    if (o is ComputedObject) throw ScriptError("NoModificationAllowedError", "These styles are computed, and therefore the '$name' property is read-only.")
    if (o is StyleObject) o.block.setValue(name, value, important)
}
private fun Window.names(o: Any?): List<String> = when (o) { is StyleObject -> o.block.declarations.map { it.name }; is ComputedObject -> if (computed(o) == null) emptyList() else Resolved.names; is FontFaceStyle -> o.rule.descriptors.keys.toList(); else -> emptyList() }

/** The descriptors of `@font-face` as a style. */
internal class FontFaceStyle(val rule: DescriptorRule) : WebObject("CSSStyleProperties")

internal fun Behaviours.styles() {
    // ---- Declarations ----
    val d = "CSSStyleDeclaration"
    get<WebObject>("$d.cssText") { if (it is StyleObject) it.block.text else if (it is FontFaceStyle) it.rule.text.substringAfter("{ ").removeSuffix(" }").removeSuffix("}") else "" }
    set<WebObject>("$d.cssText") { o, c -> if (o is ComputedObject) throw ScriptError("NoModificationAllowedError", "These styles are computed, and the properties are therefore read-only."); (o as? StyleObject)?.block?.text = c.text(0) }
    get<WebObject>("$d.length") { names(it).size }
    get<WebObject>("$d.parentRule") { (it as? StyleObject)?.rule }
    on<WebObject>("$d.index-get") { o, c -> names(o).getOrNull(c.int(0)) ?: Undefined }
    on<WebObject>("$d.item") { o, c -> names(o).getOrNull(c.int(0)) ?: "" }
    on<WebObject>("$d.getPropertyValue") { o, c -> read(o, c.text(0)) }
    on<WebObject>("$d.getPropertyPriority") { o, c -> if ((o as? StyleObject)?.block?.isImportant(c.text(0)) == true) "important" else "" }
    on<WebObject>("$d.setProperty") { o, c ->
        val name = c.text(0)
        val value = c.textOrNull(1) ?: ""
        val priority = if (c.has(2)) c.textOrNull(2) ?: "" else ""
        if (priority.isEmpty() || priority.lowercaseAscii() == "important") write(o, name, value, priority.isNotEmpty())
        Undefined
    }
    on<WebObject>("$d.removeProperty") { o, c -> if (o is ComputedObject) throw ScriptError("NoModificationAllowedError", "These styles are computed, and therefore the property is read-only."); (o as? StyleObject)?.block?.remove(c.text(0)) ?: "" }
    get<WebObject>("CSSStyleProperties.cssFloat") { read(it, "float") }
    set<WebObject>("CSSStyleProperties.cssFloat") { o, c -> write(o, "float", c.textOrNull(0) ?: "") }
    for ((script, name) in STYLE_PROPERTIES) {
        get<WebObject>("CSSStyleProperties.$script") { read(it, name) }
        set<WebObject>("CSSStyleProperties.$script") { o, c -> write(o, name, c.textOrNull(0) ?: "") }
    }
    for (i in listOf("HTMLElement", "SVGElement", "MathMLElement")) {
        get<KiteElement>("$i.style") { e -> page.elements.single(e, "style") { StyleObject(page.styleTree(e).inline(e), null, e) } }
        set<KiteElement>("$i.style") { e, c -> page.styleTree(e).inline(e).text = c.any(0).let { if (it is String) it else it.toString() } }
    }
    on<Window>("Window.getComputedStyle") { _, c ->
        val e = page.objectAt(c.host(0)) as KiteElement
        val p = if (c.has(1)) c.textOrNull(1) else null
        val pseudo = when {
            p.isNullOrEmpty() || p[0] != ':' -> null
            else -> selectors(if (p.startsWith("::")) p else ":$p")?.selectors?.singleOrNull()?.takeIf { it.pseudoElement != null && it.compounds.size == 1 && it.compounds[0].parts.isEmpty() && it.pseudoStates.isEmpty() }?.let { s -> s.pseudoElement!! + (s.pseudoArgumentText?.let { "($it)" } ?: "") } ?: ""
        }
        ComputedObject(this, e, pseudo)
    }

    // ---- Sheets ----
    for (i in listOf("Document", "ShadowRoot")) get<KiteNode>("$i.styleSheets") { n -> page.elements.single(n, "styleSheets") { SheetList(n) { page.windows.firstOrNull { it.document === n.ownerDocument }?.styles?.let { it.ready(); it.sheets(n) } ?: emptyList() } } }
    get<SheetList>("StyleSheetList.length") { it.read().size }
    on<SheetList>("StyleSheetList.index-get") { l, c -> l.read().getOrNull(c.int(0))?.obj ?: Undefined }
    on<SheetList>("StyleSheetList.item") { l, c -> l.read().getOrNull(c.int(0))?.obj }
    for (i in listOf("HTMLStyleElement", "HTMLLinkElement", "SVGStyleElement", "ProcessingInstruction")) get<KiteNode>("$i.sheet") { (it as? KiteElement)?.moreOrNull?.sheet?.obj }
    for (i in listOf("HTMLStyleElement", "SVGStyleElement")) {
        get<KiteElement>("$i.disabled") { it.moreOrNull?.sheet?.isDisabled ?: false }
        set<KiteElement>("$i.disabled") { e, c -> e.moreOrNull?.sheet?.isDisabled = c.flag(0) }
    }
    get<SheetObject>("StyleSheet.type") { "text/css" }
    get<SheetObject>("StyleSheet.href") { it.sheet.href }
    get<SheetObject>("StyleSheet.ownerNode") { it.sheet.owner as? KiteNode }
    get<SheetObject>("StyleSheet.parentStyleSheet") { it.sheet.importedBy?.sheet?.obj }
    get<SheetObject>("StyleSheet.title") { (it.sheet.owner as? KiteElement)?.attribute("title")?.ifEmpty { null } }
    get<SheetObject>("StyleSheet.media") { o -> o.sheet.importedBy?.obj?.media ?: o.sheet.mediaObject as WebObject? ?: MediaObject(o.sheet.media) { o.sheet.changed() }.also { o.sheet.mediaObject = it } }
    set<SheetObject>("StyleSheet.media") { o, c -> o.sheet.media.replace(c.any(0).toString()); o.sheet.changed() }
    get<SheetObject>("StyleSheet.disabled") { it.sheet.isDisabled }
    set<SheetObject>("StyleSheet.disabled") { o, c -> (o.sheet.owner as? KiteElement)?.more?.sheetChosen = !c.flag(0); o.sheet.isDisabled = c.flag(0) }
    get<SheetObject>("CSSStyleSheet.ownerRule") { it.sheet.importedBy?.obj }
    for (n in listOf("cssRules", "rules")) get<SheetObject>("CSSStyleSheet.$n") { readable(it.sheet); it.list }
    on<SheetObject>("CSSStyleSheet.insertRule") { o, c -> insert(readable(o.sheet), o.sheet, c.text(0), if (c.has(1)) c.int(1) else 0) }
    on<SheetObject>("CSSStyleSheet.deleteRule") { o, c -> readable(o.sheet).delete(o.sheet, c.int(0)); Undefined }
    on<SheetObject>("CSSStyleSheet.addRule") { o, c -> val s = readable(o.sheet); s.insert(s, (if (c.has(0)) c.text(0) else "undefined") + "{" + (if (c.has(1)) c.text(1) else "undefined") + "}", if (c.has(2)) c.int(2) else s.rules.size); -1 }
    on<SheetObject>("CSSStyleSheet.removeRule") { o, c -> readable(o.sheet).delete(o.sheet, if (c.has(0)) c.int(0) else 0); Undefined }
    add("CSSStyleSheet.new") { _, c ->
        val h = c.handle(0)
        fun option(n: String) = h?.let { page.engine!!.get(c.realm, it, n) }
        val media = option("media")
        val base = (option("baseURL") as? String)?.let { page.resolve(document, it) ?: throw ScriptError("NotAllowedError", "The base URL is not valid.") }
        val text = when (media) { is String -> media; is HostObject -> (page.objectAt(media.id) as? MediaObject)?.list?.toString() ?: ""; else -> "" }
        SheetObject(StyleSheet(base, false, text).also { it.isConstructed = true; it.isDisabled = option("disabled") == true }).also { it.sheet.scriptObject = it; it.sheet.owner = document }
    }
    fun constructed(o: SheetObject) { if (!o.sheet.isConstructed) throw ScriptError("NotAllowedError", "Can't call replace on non-constructed CSSStyleSheets.") }
    on<SheetObject>("CSSStyleSheet.replace") { o, c -> constructed(o); o.sheet.replace(c.text(0)); o }
    on<SheetObject>("CSSStyleSheet.replaceSync") { o, c -> constructed(o); o.sheet.replace(c.text(0)); Undefined }

    // ---- Rules ----
    get<RuleList>("CSSRuleList.length") { it.holder.rules.size }
    on<RuleList>("CSSRuleList.index-get") { l, c -> l.holder.rules.getOrNull(c.int(0))?.obj ?: Undefined }
    on<RuleList>("CSSRuleList.item") { l, c -> l.holder.rules.getOrNull(c.int(0))?.obj }
    get<RuleObject>("CSSRule.cssText") { it.rule.text }
    set<RuleObject>("CSSRule.cssText") { _, _ -> }
    get<RuleObject>("CSSRule.parentRule") { it.rule.parent?.obj }
    get<RuleObject>("CSSRule.parentStyleSheet") { it.rule.sheet?.obj }
    get<RuleObject>("CSSRule.type") { o -> when (val r = o.rule) { is StyleRule -> 1; is ImportRule -> 3; is MediaRule -> 4; is KeyframesRule -> 7; is KeyframeRule -> 8; is NamespaceRule -> 10; is SupportsRule -> 12; is DescriptorRule -> when (r.kind) { "font-face" -> 5; "page" -> 6; "counter-style" -> 11; else -> 0 }; else -> 0 } }
    get<RuleObject>("CSSGroupingRule.cssRules") { it.list }
    on<RuleObject>("CSSGroupingRule.insertRule") { o, c -> insert(o.rule.sheet ?: throw ScriptError("HierarchyRequestError", "The rule is in no sheet."), o.rule as RuleHolder, c.text(0), if (c.has(1)) c.int(1) else 0) }
    on<RuleObject>("CSSGroupingRule.deleteRule") { o, c -> o.rule.sheet?.delete(o.rule as RuleHolder, c.int(0)); Undefined }
    get<RuleObject>("CSSConditionRule.conditionText") { o -> when (val r = o.rule) { is MediaRule -> r.media.toString(); is SupportsRule -> r.condition; is ContainerRule -> r.conditionText; else -> "" } }
    get<RuleObject>("CSSMediaRule.media") { it.media }
    set<RuleObject>("CSSMediaRule.media") { o, c -> (o.rule as MediaRule).media.replace(c.any(0).toString()); o.rule.sheet?.changed() }
    get<RuleObject>("CSSMediaRule.matches") { (it.rule as MediaRule).media.matches(styles.tree.environment) }
    get<RuleObject>("CSSSupportsRule.matches") { (it.rule as SupportsRule).holds }
    get<RuleObject>("CSSContainerRule.containerName") { (it.rule as ContainerRule).name ?: "" }
    get<RuleObject>("CSSContainerRule.containerQuery") { (it.rule as ContainerRule).query }
    get<RuleObject>("CSSStyleRule.selectorText") { (it.rule as StyleRule).selectorText }
    set<RuleObject>("CSSStyleRule.selectorText") { o, c -> (o.rule as StyleRule).setSelector(c.text(0)) }
    for (i in listOf("CSSStyleRule", "CSSNestedDeclarations", "CSSKeyframeRule", "CSSPageRule")) { get<RuleObject>("$i.style") { it.style }; set<RuleObject>("$i.style") { o, c -> o.style?.block?.text = c.any(0).toString() } }
    get<RuleObject>("CSSPageRule.selectorText") { (it.rule as DescriptorRule).name }
    get<RuleObject>("CSSFontFaceRule.style") { o -> FontFaceStyle(o.rule as DescriptorRule) }
    get<RuleObject>("CSSLayerBlockRule.name") { (it.rule as LayerRule).name ?: "" }
    get<RuleObject>("CSSLayerStatementRule.nameList") { (it.rule as LayerStatement).names }
    get<RuleObject>("CSSScopeRule.start") { (it.rule as ScopeRule).start?.toString() }
    get<RuleObject>("CSSScopeRule.end") { (it.rule as ScopeRule).end?.toString() }
    get<RuleObject>("CSSImportRule.href") { (it.rule as ImportRule).url }
    get<RuleObject>("CSSImportRule.media") { it.media }
    set<RuleObject>("CSSImportRule.media") { o, c -> (o.rule as ImportRule).media.replace(c.any(0).toString()); o.rule.sheet?.changed() }
    get<RuleObject>("CSSImportRule.styleSheet") { (it.rule as ImportRule).imported?.obj }
    get<RuleObject>("CSSImportRule.layerName") { (it.rule as ImportRule).layer }
    get<RuleObject>("CSSImportRule.supportsText") { (it.rule as ImportRule).supportsText }
    get<RuleObject>("CSSNamespaceRule.namespaceURI") { (it.rule as NamespaceRule).uri }
    get<RuleObject>("CSSNamespaceRule.prefix") { (it.rule as NamespaceRule).prefix }
    get<RuleObject>("CSSPropertyRule.name") { (it.rule as DescriptorRule).name }
    get<RuleObject>("CSSPropertyRule.syntax") { (it.rule as DescriptorRule).descriptors["syntax"]!![0].text }
    get<RuleObject>("CSSPropertyRule.inherits") { (it.rule as DescriptorRule).descriptor("inherits")?.lowercaseAscii() == "true" }
    get<RuleObject>("CSSPropertyRule.initialValue") { (it.rule as DescriptorRule).descriptor("initial-value") }
    get<RuleObject>("CSSCounterStyleRule.name") { (it.rule as DescriptorRule).name }
    for ((s, n) in listOf("system" to "system", "symbols" to "symbols", "additiveSymbols" to "additive-symbols", "negative" to "negative", "prefix" to "prefix", "suffix" to "suffix", "range" to "range", "pad" to "pad", "speakAs" to "speak-as", "fallback" to "fallback")) get<RuleObject>("CSSCounterStyleRule.$s") { (it.rule as DescriptorRule).descriptor(n) ?: "" }
    val k = "CSSKeyframesRule"
    get<RuleObject>("$k.name") { (it.rule as KeyframesRule).name }
    set<RuleObject>("$k.name") { o, c -> (o.rule as KeyframesRule).name = c.text(0); o.rule.sheet?.changed() }
    get<RuleObject>("$k.cssRules") { it.list }
    get<RuleObject>("$k.length") { it.list.holder.rules.size }
    on<RuleObject>("$k.index-get") { o, c -> o.list.holder.rules.getOrNull(c.int(0))?.obj ?: Undefined }
    fun frame(o: RuleObject, key: String): Int { val offsets = StyleSheet.keyOffsets(key) ?: return -1; return o.list.holder.rules.indexOfLast { (it as KeyframeRule).offsets == offsets } }
    on<RuleObject>("$k.appendRule") { o, c -> try { o.rule.sheet?.insert(o.rule as RuleHolder, c.text(0), o.list.holder.rules.size) } catch (_: KiteDomException) { }; Undefined }
    on<RuleObject>("$k.deleteRule") { o, c -> val i = frame(o, c.text(0)); if (i >= 0) o.rule.sheet?.delete(o.rule as RuleHolder, i); Undefined }
    on<RuleObject>("$k.findRule") { o, c -> val i = frame(o, c.text(0)); if (i >= 0) o.list.holder.rules[i].obj else null }
    get<RuleObject>("CSSKeyframeRule.keyText") { (it.rule as KeyframeRule).keyText }
    set<RuleObject>("CSSKeyframeRule.keyText") { o, c -> if (!(o.rule as KeyframeRule).setKey(c.text(0))) throw ScriptError("SyntaxError", "The key is not valid.") }

    // ---- Media ----
    get<MediaObject>("MediaList.mediaText") { it.list.toString() }
    set<MediaObject>("MediaList.mediaText") { o, c -> o.list.replace(c.textOrNull(0) ?: ""); o.changed() }
    get<MediaObject>("MediaList.length") { it.list.size }
    on<MediaObject>("MediaList.index-get") { o, c -> if (c.int(0) in 0 until o.list.size) o.list[c.int(0)] else Undefined }
    on<MediaObject>("MediaList.item") { o, c -> if (c.int(0) in 0 until o.list.size) o.list[c.int(0)] else null }
    on<MediaObject>("MediaList.appendMedium") { o, c -> o.list.append(c.text(0)); o.changed(); Undefined }
    on<MediaObject>("MediaList.deleteMedium") { o, c -> if (!o.list.delete(c.text(0))) throw ScriptError("NotFoundError", "Failed to delete '${c.text(0)}'."); o.changed(); Undefined }
    on<Window>("Window.matchMedia") { _, c -> styles.query(c.text(0)) }
    get<MediaQuery>("MediaQueryList.media") { it.list.toString() }
    get<MediaQuery>("MediaQueryList.matches") { it.matches }

    // ---- CSS ----
    add("KiteInternals.cssSupports") { _, c -> if (c.has(1)) Supports.test(c.text(0), c.text(1)) else Supports.test(c.text(0)) }
    add("KiteInternals.cssEscape") { _, c -> CssToken.escape(c.text(0)) }
    add("KiteInternals.cssRegister") { _, c ->
        val h = c.handle(0)!!
        fun option(n: String) = page.engine!!.get(c.realm, h, n)
        val name = option("name") as? String ?: throw ScriptError("TypeError", "Failed to execute 'registerProperty' on 'CSS': Failed to read the 'name' property from 'PropertyDefinition': Required member is undefined.")
        val inherits = option("inherits").let { if (it == Undefined) throw ScriptError("TypeError", "Failed to execute 'registerProperty' on 'CSS': Failed to read the 'inherits' property from 'PropertyDefinition': Required member is undefined."); it == true }
        val syntax = CustomSyntax.parse((option("syntax") as? String) ?: "*") ?: throw ScriptError("SyntaxError", "The syntax provided is not a valid custom property syntax.")
        if (!name.startsWith("--") || name.length < 3) throw ScriptError("SyntaxError", "Custom property names must start with '--'.")
        val initial = (option("initialValue") as? String)?.let { CssTokenizer.tokenize(it) }
        if (!RegisteredProperty.isValid(syntax, initial)) throw ScriptError("SyntaxError", "The initial value provided does not fit the syntax, or depends on something.")
        if (!styles.ready().register(name, RegisteredProperty(syntax, inherits, initial))) throw ScriptError("InvalidModificationError", "The name provided has already been registered.")
        Undefined
    }
}

internal fun selectors(text: String): SelectorList? = SelectorParser(CssTokenizer.tokenize(text)).parseList()

private fun Window.insert(sheet: StyleSheet, holder: RuleHolder, text: String, index: Int): Int {
    val n = sheet.insert(holder, text, index)
    (holder.rules[n] as? ImportRule)?.let { styles.import(it, sheet) {} }
    return n
}

/** The style tree that knows [e]. An element of a page without a window gets the one of the top window, for its `style`. */
internal fun Page.styleTree(e: KiteElement): StyleTree = (windows.firstOrNull { it.document === e.ownerDocument } ?: top!!).styles.tree
