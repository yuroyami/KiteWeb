package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.P
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.script.*

/** What a person has selected in a window: one range that has a direction. */
@OptIn(InternalKiteWebApi::class)
internal class SelectionObject(val window: Window) : WebObject("Selection") {
    override val owner: KiteNode get() = window.document
    var range: RangeObject? = null
        private set
    var isBackward = false
        private set

    val anchor: TreePoint? get() = shown?.let { if (isBackward) it.end else it.start }
    val focus: TreePoint? get() = shown?.let { if (isBackward) it.start else it.end }

    /** The range, as long as it is in the document. */
    val shown: KiteRange? get() = range?.range?.takeIf { it.start.node.root === window.document }

    fun take(r: RangeObject?, backward: Boolean = false) {
        range = r
        isBackward = backward
        changed()
    }

    fun set(from: TreePoint, to: TreePoint) {
        if (from.node.root !== window.document || to.node.root !== window.document) return
        val back = to < from
        window.page.account.charge(RangeObject.SIZE)
        val r = window.rangeSet(window.document).create()
        val (a, b) = if (back) to to from else from to to
        r.setStart(a.node, a.offset)
        r.setEnd(b.node, b.offset)
        take(RangeObject(r), back)
    }

    private var isTold = false
    private fun changed() {
        window.document.changed()
        if (isTold) return
        isTold = true
        window.page.loop.post { isTold = false; window.fire(window.document, "selectionchange") }
    }
}

@OptIn(InternalKiteWebApi::class)
internal val Window.selection: SelectionObject get() = singles.getOrPut("selection") { SelectionObject(this) } as SelectionObject

@OptIn(InternalKiteWebApi::class)
internal fun Behaviours.selections() {
    fun node(w: Window, c: CallFrame, i: Int) = w.page.objectAt(c.host(i)) as KiteNode
    fun hidden(d: KiteDocument, w: Window) = d !== w.document
    on<KiteDocument>("Document.getSelection") { d, _ -> if (hidden(d, this)) null else selection }
    on<Window>("Window.getSelection") { w, _ -> w.selection }
    get<SelectionObject>("Selection.anchorNode") { it.anchor?.node }
    get<SelectionObject>("Selection.anchorOffset") { it.anchor?.offset ?: 0 }
    get<SelectionObject>("Selection.focusNode") { it.focus?.node }
    get<SelectionObject>("Selection.focusOffset") { it.focus?.offset ?: 0 }
    get<SelectionObject>("Selection.isCollapsed") { it.shown?.isCollapsed ?: true }
    get<SelectionObject>("Selection.rangeCount") { if (it.shown == null) 0 else 1 }
    get<SelectionObject>("Selection.type") { s -> val r = s.shown; if (r == null) "None" else if (r.isCollapsed) "Caret" else "Range" }
    get<SelectionObject>("Selection.direction") { s -> val r = s.shown; if (r == null || r.isCollapsed) "none" else if (s.isBackward) "backward" else "forward" }
    on<SelectionObject>("Selection.toString") { s, _ -> s.shown?.let { if (it.isCollapsed) "" else if (s.window.isShown) page.editor.plain(s.window, it) else it.text }.orEmpty() }
    on<SelectionObject>("Selection.getRangeAt") { s, c -> if (unsigned(c, 0) != 0L || s.shown == null) throw ScriptError("IndexSizeError", "${unsigned(c, 0)} is not a valid index.") else s.range }
    on<SelectionObject>("Selection.addRange") { s, c -> val r = page.objectAt(c.host(0)) as RangeObject; if (r.range.start.node.root === s.window.document && s.shown == null) s.take(r) }
    on<SelectionObject>("Selection.removeRange") { s, c -> if (page.objectAt(c.host(0)) !== s.range || s.range == null) throw ScriptError("NotFoundError", "The given range isn't in the document."); s.take(null) }
    for (n in listOf("removeAllRanges", "empty")) on<SelectionObject>("Selection.$n") { s, _ -> if (s.range != null) s.take(null) }
    for (n in listOf("collapse", "setPosition")) on<SelectionObject>("Selection.$n") { s, c ->
        if (!c.has(0) || c.isNull(0)) s.take(null) else point(node(this, c, 0), if (c.has(1)) offset(c, 1) else 0).let { p -> s.set(p, p) }
    }
    on<SelectionObject>("Selection.collapseToStart") { s, _ -> val r = s.shown ?: throw ScriptError("InvalidStateError", "there is no selection."); s.set(r.start, r.start) }
    on<SelectionObject>("Selection.collapseToEnd") { s, _ -> val r = s.shown ?: throw ScriptError("InvalidStateError", "there is no selection."); s.set(r.end, r.end) }
    on<SelectionObject>("Selection.extend") { s, c ->
        val n = node(this, c, 0)
        if (n.root === s.window.document) {
            val a = s.anchor ?: throw ScriptError("InvalidStateError", "This Selection object doesn't have any Ranges.")
            s.set(a, point(n, if (c.has(1)) offset(c, 1) else 0))
        }
    }
    on<SelectionObject>("Selection.setBaseAndExtent") { s, c -> s.set(point(node(this, c, 0), offset(c, 1)), point(node(this, c, 2), offset(c, 3))) }
    on<SelectionObject>("Selection.selectAllChildren") { s, c -> val n = node(this, c, 0); point(n, 0); s.set(TreePoint(n, 0), TreePoint(n, n.children.count())) }
    on<SelectionObject>("Selection.modify") { s, c -> if (c.has(2)) page.editor.modify(s, c.text(0).lowercaseAscii(), c.text(1).lowercaseAscii(), c.text(2).lowercaseAscii()); Undefined }
    on<SelectionObject>("Selection.deleteFromDocument") { s, _ -> s.shown?.deleteContents() }
    on<SelectionObject>("Selection.containsNode") { s, c ->
        val n = node(this, c, 0)
        val r = s.shown
        if (r == null || n.root !== s.window.document) false else {
            val p = n.parent
            if (p == null) false else {
                val a = TreePoint(p, n.index); val b = TreePoint(p, n.index + 1)
                if (c.has(1) && c.flag(1)) b > r.start && a < r.end else a >= r.start && b <= r.end
            }
        }
    }

    // The focus.
    fun active(w: Window, root: KiteNode): KiteElement? {
        var e: KiteNode = w.focused?.takeIf { it.isConnected } ?: return null
        while (true) { val r = e.root; if (r === root) return e as? KiteElement; e = (r as? KiteShadowRoot)?.host ?: return null }
    }
    get<KiteDocument>("Document.activeElement") { d -> active(this, d) ?: if (d.isHtml) d.body ?: d.documentElement else d.documentElement }
    get<KiteShadowRoot>("ShadowRoot.activeElement") { active(this, it) }
    for (i in listOf("HTMLElement", "SVGElement")) {
        on<KiteElement>("$i.focus") { e, c ->
            val w = windowFor(e)
            if (w != null) {
                val was = w.focused
                val shows = (c.any(0) as? ScriptHandle)?.let { page.engine!!.get(c.realm, it, "focusVisible") }
                if (shows is Boolean) w.styles.states.showsFocus = shows else if (Input.field(e) != null) w.styles.states.showsFocus = true
                w.focus(e)
                val now = w.focused
                if (now != null && now !== was && (now === e || e.shadowRoot != null) && (c.any(0) as? ScriptHandle)?.let { page.engine!!.get(c.realm, it, "preventScroll") == true } != true) w.geometry.reveal(now, "needed", "needed")
            }
            Undefined
        }
        on<KiteElement>("$i.blur") { e, _ -> windowFor(e)?.let { if (it.focused === e) it.focus(null) } }
    }

    // Small things of single elements.
    get<KiteElement>("HTMLIFrameElement.srcdoc") { it.attribute("srcdoc").orEmpty() }
    set<KiteElement>("HTMLIFrameElement.srcdoc") { e, c -> e.setAttribute("srcdoc", c.text(0)) }
    get<KiteElement>("HTMLTableCellElement.cellIndex") { e -> e.parentElement?.takeIf { it.isHtml("tr") }?.children?.filter { it is KiteElement && (it.isHtml("td") || it.isHtml("th")) }?.indexOf(e) ?: -1 }
    get<KiteElement>("HTMLMapElement.areas") { m -> page.elements.single(m, "areas") { ElementList(m, true) { it.isHtml("area") } } }
    for ((n, a) in listOf("fgColor" to "text", "linkColor" to "link", "vlinkColor" to "vlink", "alinkColor" to "alink", "bgColor" to "bgcolor")) {
        get<KiteDocument>("Document.$n") { it.body?.attribute(a).orEmpty() }
        set<KiteDocument>("Document.$n") { d, c -> d.body?.setAttribute(a, c.text(0)) }
    }
    for (i in listOf("Document", "DocumentFragment", "Element")) on<KiteNode>("$i.moveBefore") { p, c ->
        val n = node(this, c, 0)
        val before = if (c.isNull(1)) null else node(this, c, 1)
        if (n.root !== p.root && (n.isConnected || p.isConnected) || n.contains(p)) throw ScriptError("HierarchyRequestError", "State-preserving atomic move cannot be performed on nodes participating in an invalid hierarchy.")
        if (before != null && before.parent !== p) throw ScriptError("NotFoundError", "The node before which the new node is to be inserted is not a child of this node.")
        p.insertBefore(n, if (before === n) n.nextSibling else before)
    }
    get<KiteElement>("HTMLScriptElement.innerText") { it.textContent.orEmpty() }
    set<KiteElement>("HTMLScriptElement.innerText") { e, c -> e.textContent = c.text(0) }
}

@OptIn(InternalKiteWebApi::class)
internal fun Window.windowFor(n: KiteNode): Window? = page.windows.firstOrNull { it.document === n.ownerDocument }

/** Whether an element can have the focus. */
@OptIn(InternalKiteWebApi::class)
internal fun Window.isFocusable(e: KiteElement): Boolean = e.isConnected && !isDisabled(e) && e.shadowRoot?.delegatesFocus != true && (isFocusableByNature(e) || parseInteger(e.attribute("tabindex")) != null || e.attribute("contenteditable").let { it != null && it.lowercaseAscii() != "false" })

/** Whether [e] can get the focus as things are: it is on the screen, and nothing blocks it. */
@OptIn(InternalKiteWebApi::class)
internal fun Window.canHoldFocus(e: KiteElement, force: Boolean = false): Boolean {
    if (!(force || isFocusable(e) || e.isHtml("dialog") && e.attribute("open") != null && e === focused)) return false
    val tree = styles.ready(); tree.update()
    if (tree.style(e)?.word(P.VISIBILITY).let { it != "visible" }) return false
    var x: KiteElement? = e; var below: KiteElement? = null
    while (x != null) {
        val s = tree.style(x) ?: return false
        if (s.word(P.DISPLAY).let { it == "none" || it == "contents" && x === e }) return false
        if (below != null && (s.word(P.CONTENT_VISIBILITY) == "hidden" || x.isHtml("details") && x.attribute("open") == null && x.children.firstOrNull { it is KiteElement && it.isHtml("summary") } !== below)) return false
        // What stands in a canvas is there for the keyboard, though nobody sees it.
        below = x; x = tree.flatParent(x) ?: if (x.parent is KiteElement) return false else null
    }
    return !layers.isInert(e)
}
/** The focused element cannot hold the focus any more. Nobody is told. */
@OptIn(InternalKiteWebApi::class)
internal fun Window.loseFocus() { val old = focused ?: return; focused = null; styles.states.focusChanged(old, null); page.editor.focusMoved(this, old, null); document.changed() }

/** Moves the focus and tells both elements. */
@OptIn(InternalKiteWebApi::class)
internal fun Window.focus(wanted: KiteElement?, force: Boolean = false, isQuiet: Boolean = false) {
    var e = wanted
    if (e != null && e.shadowRoot?.delegatesFocus == true) { val f = focused; if (f != null && f.isConnected && generateSequence(f) { (it.root as? KiteShadowRoot)?.host }.any { it === e }) return; e = layers.delegate(e) ?: return }
    if (e != null && !canHoldFocus(e, force)) return
    val old = focused?.takeIf { it.isConnected }
    if (old === e) return
    val before = focused
    focused = e
    styles.states.focusChanged(before, e)
    page.editor.focusMoved(this, old, e)
    document.changed()
    if (old != null) { focusEvent(old, "blur", e); focusEvent(old, "focusout", e) }
    if (focused !== e || e == null) return
    focusEvent(e, "focus", old)
    if (focused === e) focusEvent(e, "focusin", old)
}
@OptIn(InternalKiteWebApi::class)
private fun Window.focusEvent(e: KiteElement, name: String, other: KiteElement?) { if (hears(name)) mouse(e, "FocusEvent", name, "{\"bubbles\":${name.length > 5 || name == "focusin"},\"composed\":true}", other) }
