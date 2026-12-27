package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.protocol.FromPage
import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.P
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.script.*

/**
 * What stands above the page: dialogs, popovers and the watchers that the key Escape closes. It also knows what is inert, because an open modal
 * dialog makes the rest of the document so, and it groups `details` elements.
 */
@OptIn(InternalKiteWebApi::class)
internal class Layers(private val window: Window) {
    private val page get() = window.page
    private val document get() = window.document

    /** The elements above the page, from the lowest to the highest. Some of them only stay until their transition ends. */
    var top: List<KiteElement> = emptyList(); private set
    private val leaving = HashSet<KiteElement>()
    private fun raise(e: KiteElement) { leaving.remove(e); top = top.filter { it !== e } + e; changed(e) }
    private fun lower(e: KiteElement, now: Boolean = false) {
        if (e !in top) return
        if (now) { leaving.remove(e); top = top.filter { it !== e } } else leaving.add(e)
        changed(e)
    }
    private fun changed(e: KiteElement) { window.styles.tree.stateChanged(e, "-kite-raised"); window.geometry.layout.layersChanged(); document.changed(); page.loop.wantFrame() }
    fun isRaised(e: KiteElement): Boolean = e in top && e !in leaving
    /** Before a frame: what has left, now that its transition is over. */
    fun settle() {
        if (leaving.isNotEmpty()) {
            val tree = window.styles.ready(); tree.update()
            for (e in leaving.toList()) if (!e.isConnected || tree.style(e)?.word(P.OVERLAY) != "auto") lower(e, now = true)
        }
        val f = window.focused
        if (f != null && f.isConnected && !window.canHoldFocus(f)) window.loseFocus()
    }

    // ---- What a person cannot reach ----

    private val modals = ArrayList<KiteElement>()
    /** The dialog that blocks the document, or null. */
    val modal: KiteElement? get() = modals.lastOrNull { it.isConnected }

    fun isInert(e: KiteElement): Boolean {
        val m = modal; val tree = window.styles.tree
        var x: KiteElement? = e; var isFree = m == null
        while (x != null) {
            if (x.isHtml && x.attribute("inert") != null) return true
            if (x === m) { isFree = true; break }
            x = tree.flatParent(x) ?: (x.parent as? KiteShadowRoot)?.host
        }
        if (!isFree) return true
        if (tree.shown(e)?.get(P.INTERACTIVITY)?.isKeyword("inert") == true) return true
        return false
    }

    // ---- Popovers ----

    private class Popover(val kind: String, val invoker: KiteElement?) { var before: KiteElement? = null }
    private val open = HashMap<KiteElement, Popover>()
    private val autos = ArrayList<KiteElement>(); private val hints = ArrayList<KiteElement>()
    private val busy = HashSet<KiteElement>()
    /** The popover that [button] has opened. */
    fun openedBy(button: KiteElement): KiteElement? = open.entries.firstOrNull { it.value.invoker === button }?.key
    fun invokerOf(e: KiteElement): KiteElement? = open[e]?.invoker?.takeIf { it.isConnected }

    /** Whether a popover may change to be open or closed. */
    private fun fits(e: KiteElement, isOpen: Boolean, throws: Boolean, of: KiteDocument = document): Boolean {
        fun no(name: String, text: String): Boolean { if (throws) throw ScriptError(name, text); return false }
        if (kindOf(e) == null) return no("NotSupportedError", "Not supported on elements that do not have a valid value for the 'popover' attribute.")
        if ((e in open) != isOpen) return false
        if (!e.isConnected) return no("InvalidStateError", "Invalid on disconnected popover elements.")
        if (e.ownerDocument !== of) return no("InvalidStateError", "Invalid when the document has changed.")
        if (e.moreOrNull?.isModal == true) return no("InvalidStateError", "The dialog is already open as modal, and therefore cannot be opened as a popover.")
        return true
    }

    fun show(e: KiteElement, by: KiteElement?, throws: Boolean) {
        if (!fits(e, false, throws)) return
        if (!busy.add(e)) { if (throws) throw ScriptError("InvalidStateError", "The popover is already being shown or hidden."); return }
        try {
            if (!toggles("beforetoggle", e, "closed", "open", true, by) || !fits(e, false, throws)) return
            val kind = kindOf(e)!!
            var restores = false
            var place = kind
            if (kind != "manual") {
                val under = ancestorOf(e, by, "hint")
                // Something automatic that opens from a hint is a hint too.
                if (kind == "hint" || under in hints) { place = "hint"; closeAll(hints, under, false, true) }
                else { closeAll(hints, null, false, true); closeAll(autos, under, false, true) }
                if (kindOf(e) != kind) { if (throws) throw ScriptError("InvalidStateError", "The value of the popover attribute was changed while hiding the popover."); return }
                if (!fits(e, false, throws)) return
                restores = autos.isEmpty() && hints.isEmpty()
                if (place == "auto") autos.add(e) else hints.add(e)
            }
            val before = window.focused
            val p = Popover(kind, by); open[e] = p
            e.more.isPopoverOpen = true
            raise(e); window.styles.tree.stateChanged(e, "popover-open")
            if (kind != "manual") listen(e) { hide(e, true, true, false) }
            focusInside(e)
            if (restores && kindOf(e) != null) p.before = before
            tellToggle(e, "closed", "open", by)
        } finally { busy.remove(e) }
    }

    fun hide(e: KiteElement, focusBefore: Boolean, fires: Boolean, throws: Boolean, by: KiteElement? = null) {
        if (!fits(e, true, throws)) return
        val nested = !busy.add(e); val tells = fires && !nested
        try {
            val kind = open.getValue(e).kind
            if (kind != "manual") {
                closeAll(if (e in autos) autos else hints, e, focusBefore, tells)
                if (e in autos) for (h in hints.toList()) if (ancestorOf(h, open[h]?.invoker, "hint") === e) hide(h, focusBefore, tells, false)
                if (!fits(e, true, throws)) return
            }
            if (tells) { toggles("beforetoggle", e, "open", "closed", false, by); closeAll(if (e in autos) autos else hints, e, focusBefore, tells); if (!fits(e, true, throws)) return }
            forget(e, now = !tells, by, tellsLater = fires, focusBefore)
        } finally { if (!nested) busy.remove(e) }
    }
    private fun forget(e: KiteElement, now: Boolean, by: KiteElement?, tellsLater: Boolean, focusBefore: Boolean) {
        val p = open.remove(e) ?: return
        autos.remove(e); hints.remove(e); closers.removeAll { it.owner === e }
        e.more.isPopoverOpen = false
        window.styles.tree.stateChanged(e, "popover-open")
        lower(e, now)
        if (tellsLater) tellToggle(e, "open", "closed", by)
        val f = p.before
        if (f != null && focusBefore && f.isConnected && window.focused.let { it == null || !it.isConnected || holds(e, it) }) window.focus(f)
    }
    /** Closes the popovers of [list] above [end], or all of them without one. */
    private fun closeAll(list: ArrayList<KiteElement>, end: KiteElement?, focusBefore: Boolean, fires: Boolean) {
        var turns = 0
        while (turns++ < 1000) {
            val last = list.lastOrNull() ?: return
            if (last === end) return
            hide(last, focusBefore, fires, false)
            // A listener that opens another one while this one closes: the rest closes without events.
            if (list.lastOrNull() === last) forget(last, true, null, fires, focusBefore)
        }
    }
    fun closeAll() { closeAll(hints, null, false, true); closeAll(autos, null, false, true) }

    /** The highest open popover in which [e] stands, or into which the button that opens it belongs. */
    private fun ancestorOf(e: KiteElement, by: KiteElement?, kind: String): KiteElement? {
        val all = if (kind == "hint") autos + hints else autos
        var best = -1
        fun look(n: KiteElement?) {
            var x = n
            while (x != null) { val i = all.indexOf(x); if (i >= 0 && x !== e) { best = maxOf(best, i); return }; x = window.styles.tree.flatParent(x) }
        }
        look(window.styles.tree.flatParent(e)); look(by)
        return all.getOrNull(best)
    }
    private fun holds(outer: KiteElement, inner: KiteElement): Boolean { var x: KiteElement? = inner; while (x != null) { if (x === outer) return true; x = window.styles.tree.flatParent(x) ?: (x.parent as? KiteShadowRoot)?.host }; return false }

    /** The `popover` attribute changed. */
    private fun kindChanged(e: KiteElement) { val p = open[e] ?: return; if (kindOf(e) != p.kind) { if (kindOf(e) == null) { busy.add(e); try { toggles("beforetoggle", e, "open", "closed", false, null) } finally { busy.remove(e) }; forget(e, false, null, true, true) } else hide(e, true, true, false) } }

    // ---- Dialogs ----

    private val before = HashMap<KiteElement, KiteElement?>()
    var returnValues = HashMap<KiteElement, String>()

    fun showDialog(d: KiteElement, isModal: Boolean, by: KiteElement? = null) {
        val isOpen = d.attribute("open") != null
        if (isOpen && (d.moreOrNull?.isModal == true) == isModal) return
        if (isOpen) throw ScriptError("InvalidStateError", if (isModal) "Failed to execute 'showModal' on 'HTMLDialogElement': The dialog is already open as non-modal, and therefore cannot be opened as modal." else "Failed to execute 'show' on 'HTMLDialogElement': The dialog is already open as modal, and therefore cannot be opened as non-modal.")
        fun check() {
            if (d.ownerDocument !== document) throw ScriptError("InvalidStateError", "Failed to execute 'showModal' on 'HTMLDialogElement': The element is not in a document of a window.")
            if (!d.isConnected) throw ScriptError("InvalidStateError", "Failed to execute 'showModal' on 'HTMLDialogElement': The element is not in a Document.")
            if (d in open) throw ScriptError("InvalidStateError", "Failed to execute 'showModal' on 'HTMLDialogElement': The dialog is already open as a Popover, and therefore cannot be opened as a modal dialog.")
        }
        if (isModal) check()
        if (!toggles("beforetoggle", d, "closed", "open", true, by)) return
        if (d.attribute("open") != null) return
        if (d in open || isModal && !d.isConnected) return
        tellToggle(d, "closed", "open", by)
        if (isModal) { d.more.isModal = true; modals.remove(d); modals.add(d) }
        d.setAttribute("open", "")
        if (isModal) { raise(d); window.styles.tree.stateChanged(d, "modal") }
        watch(d)
        before[d] = window.focused
        val under = if (d.isConnected) ancestorOf(d, by, "hint") else null
        closeAll(hints, under, false, true); if (under !in hints) closeAll(autos, under, false, true)
        window.styles.tree.stateChanged(d, "open")
        focusDialog(d)
    }
    fun close(d: KiteElement, result: String?, by: KiteElement? = null) {
        if (d.attribute("open") == null) return
        toggles("beforetoggle", d, "open", "closed", false, by)
        if (d.attribute("open") == null) return
        tellToggle(d, "open", "closed", by)
        val wasModal = d.moreOrNull?.isModal == true
        isClosing = d
        try { d.removeAttribute("open") } finally { isClosing = null }
        d.more.isModal = false; modals.remove(d); closers.removeAll { it.owner === d }
        if (wasModal) { lower(d); window.styles.tree.stateChanged(d, "modal") }
        if (result != null) returnValues[d] = result
        val f = before.remove(d)
        if (f != null && f.isConnected && (wasModal || window.focused.let { it != null && holds(d, it) })) window.focus(f, isQuiet = true)
        page.loop.post { if (!window.isClosed) window.fire(d, "close") }
    }
    private var isClosing: KiteElement? = null
    fun requestClose(d: KiteElement, result: String?, by: KiteElement? = null) {
        if (d.attribute("open") == null || !d.isConnected || !asking.add(d)) return
        try { if (window.fire(d, "cancel", cancelable = true)) close(d, result, by) } finally { asking.remove(d) }
    }
    private val asking = HashSet<KiteElement>()
    fun closedBy(d: KiteElement): String = when (d.attribute("closedby")?.lowercaseAscii()) { "any" -> "any"; "closerequest" -> "closerequest"; "none" -> "none"; else -> if (d.moreOrNull?.isModal == true) "closerequest" else "none" }
    private fun watch(d: KiteElement) { closers.removeAll { it.owner === d }; if (d.isConnected) listen(d) { if (closedBy(d) != "none") { val may = mayAsk(); if (window.fire(d, "cancel", cancelable = may)) close(d, null) else page.input.keeps() } } }

    // ---- Closing with Escape or the way back ----

    /** What a request to close reaches. Those that opened without a person in between close together, so that no page can keep one with many. */
    internal class Closer(val owner: Any, val group: Int, val close: (Boolean) -> Unit)
    val closers = ArrayList<Closer>()
    private var allowed = 1
    private var mayGrow = true
    private var lastGroup = 0
    private fun groups() = closers.map { it.group }.distinct().size
    private fun listen(owner: Any, close: (Boolean) -> Unit) {
        val g = if (closers.isEmpty() || groups() < allowed) ++lastGroup else closers.last().group
        closers.add(Closer(owner, g, close)); mayGrow = true
    }
    /** A person did something. */
    fun touched() { if (mayGrow) { allowed++; mayGrow = false } }
    /** Whether a listener may keep it open. */
    private fun mayAsk(): Boolean = groups() < allowed && page.input.mayKeep
    fun watches(id: Int) = listen(id) { ask -> window.call("closeWatched", id, ask && mayAsk()) }
    fun forgets(id: Int) { closers.removeAll { it.owner == id } }
    /** A person asks to close what is on top. False when nothing was open. */
    fun closeTop(): Boolean {
        if (full != null) { leaveFull(-1, all = true); return true }
        // A dialog that stays keeps also what is under it.
        val g = closers.lastOrNull()?.group ?: return false
        for (c in closers.filter { it.group == g }.asReversed()) if (c in closers) c.close(true)
        if (allowed > 1) allowed--
        return true
    }
    private var pressedPopover: KiteElement? = null; private var pressedDialog: KiteElement? = null
    fun pressed(e: KiteElement?, x: Double, y: Double) { isGone = e != null && !e.isConnected; pressedPopover = popoverAt(e); pressedDialog = dialogAt(e, x, y) }
    private var isGone = false
    fun released(e: KiteElement?, x: Double, y: Double) {
        if (isGone) { isGone = false; return }
        val p = popoverAt(e); val same = p === pressedPopover; pressedPopover = null
        if (same && (autos.isNotEmpty() || hints.isNotEmpty())) { if (p == null || p in autos) closeAll(hints, null, false, true); if (p == null || p in autos) closeAll(autos, p, false, true) else closeAll(hints, p, false, true) }
        val d = dialogAt(e, x, y); val sameDialog = d === pressedDialog; pressedDialog = null
        if (sameDialog) {
            val last = closers.mapNotNull { (it.owner as? KiteElement)?.takeIf { o -> o.isHtml("dialog") && o !in open } }.lastOrNull()
            if (last != null && last !== d && closedBy(last) == "any") requestClose(last, null)
        }
    }
    private fun popoverAt(e: KiteElement?): KiteElement? {
        var a: KiteElement? = null; var b: KiteElement? = null; var x = e
        while (x != null) {
            if (a == null && x in open && kindIsLight(x)) a = x
            if (b == null) targetOf(x)?.let { t -> if (t in open && kindIsLight(t)) b = t }
            x = window.styles.tree.flatParent(x)
        }
        val order = autos + hints
        return if (order.indexOf(a ?: return b) > order.indexOf(b ?: return a)) a else b
    }
    private fun kindIsLight(e: KiteElement) = open[e]?.kind.let { it != null && it != "manual" }
    private fun dialogAt(e: KiteElement?, x: Double, y: Double): KiteElement? {
        var n = e
        while (n != null) {
            if (n.isHtml("dialog") && n.attribute("open") != null && (n !== e || n.moreOrNull?.isModal != true || window.geometry.ready().rects(n).any { it.contains(x, y) })) return n
            n = window.styles.tree.flatParent(n)
        }
        return null
    }

    // ---- Buttons that command ----

    private fun isInvoker(b: KiteElement) = b.isHtml("button") || b.isHtml("input") && typeOfInput(b) in setOf("button", "submit", "reset", "image")
    /** A button that sends a form or empties it does nothing else. */
    private fun typeKeepsForm(b: KiteElement) = (if (b.isHtml("button")) b.attribute("type")?.lowercaseAscii() != "button" else typeOfInput(b) != "button") && formOf(b) != null
    private fun targetOf(b: KiteElement): KiteElement? = if (!isInvoker(b) || isDisabled(b) || typeKeepsForm(b)) null else if (b.isHtml("button") && b.attribute("commandfor") != null) window.reference(b, "commandfor")?.takeIf { b.attribute("command")?.lowercaseAscii().let { c -> c != null && c.endsWith("-popover") } } else window.reference(b, "popovertarget")?.takeIf { kindOf(it) != null }

    /** A press on a button that names something. False when it names nothing. */
    fun command(b: KiteElement, from: KiteNode? = null): Boolean {
        if (!isInvoker(b)) return false
        // A press on a popover that stands inside of its own button is not for the button.
        fun isOwn(t: KiteElement): Boolean { if (from !is KiteElement || from === b || !holds(b, t)) return false; return holds(t, from) }
        if (b.isHtml("button")) window.reference(b, "commandfor")?.let { t ->
            if (isOwn(t)) return true
            val raw = b.attribute("command").orEmpty(); val c = if (raw.startsWith("--")) raw else raw.lowercaseAscii()
            val known = c in COMMANDS
            if (!known && !raw.startsWith("--")) return true
            if (!raw.startsWith("--") && !t.isHtml) return true
            if (window.realm >= 0 && window.hears("command") && window.call("commands", t, c, b) == false) return true
            if (!known || !t.isConnected || c.endsWith("-popover") && kindOf(t) == null || !c.endsWith("-popover") && !t.isHtml("dialog")) return true
            val value = b.attribute("value")
            when (c) {
                "show-popover" -> show(t, b, false)
                "hide-popover" -> hide(t, true, true, false, b)
                "toggle-popover" -> if (t in open) hide(t, true, true, false, b) else show(t, b, false)
                "show-modal" -> if (t.attribute("open") == null && t !in open) showDialog(t, true, b)
                "close" -> close(t, value, b)
                "request-close" -> requestClose(t, value, b)
            }
            return true
        }
        val t = window.reference(b, "popovertarget") ?: return false
        if (kindOf(t) == null || isOwn(t)) return false
        val action = b.attribute("popovertargetaction")?.lowercaseAscii()
        if (t in open) { if (action != "show") hide(t, true, true, false, b) } else if (action != "hide") show(t, b, false)
        return true
    }

    // ---- The focus ----

    /** Where a person pressed last. The key Tab goes on from there. */
    var start: KiteElement? = null

    /** What gets the focus inside of [e], or null. */
    fun delegate(e: KiteElement): KiteElement? {
        val root: KiteNode = e.shadowRoot?.takeIf { it.delegatesFocus } ?: if (e.shadowRoot != null) return null else e
        var first: KiteElement? = null
        var n = root.next(root)
        while (n != null) {
            if (n is KiteElement) {
                val at = if (window.canHoldFocus(n)) n else if (n.shadowRoot?.delegatesFocus == true) delegate(n) else null
                if (at != null) { if (n.attribute("autofocus") != null) return at; if (first == null) first = at }
            }
            n = n.next(root)
        }
        return first
    }
    private fun autofocusIn(e: KiteElement): KiteElement? {
        var n = e.next(e)
        while (n != null) { if (n is KiteElement && n.attribute("autofocus") != null) (if (window.canHoldFocus(n)) n else if (n.shadowRoot?.delegatesFocus == true) delegate(n) else null)?.let { return it }; n = n.next(e) }
        return null
    }
    private fun focusInside(p: KiteElement) {
        if (p.isHtml("dialog")) { focusDialog(p); return }
        val c = if (p.attribute("autofocus") != null) p else autofocusIn(p) ?: return
        window.focus(c); window.hasAutofocused = true
    }
    private fun focusDialog(d: KiteElement) {
        if (!d.isConnected) return
        val c = if (d.attribute("autofocus") != null) d else autofocusIn(d) ?: firstByKeyboard(d) ?: d
        window.focus(c, force = c === d); window.hasAutofocused = true
    }
    private fun firstByKeyboard(e: KiteElement): KiteElement? {
        var n = e.next(e)
        while (n != null) {
            if (n is KiteElement) { if (window.canHoldFocus(n) && (parseInteger(n.attribute("tabindex")) ?: 0) >= 0) return n; if (n.shadowRoot?.delegatesFocus == true) delegate(n)?.let { return it } }
            n = n.next(e)
        }
        return null
    }
    /** Elements that asked for the focus, in the order in which they came. Only the outermost window has them. */
    private val wanting = ArrayList<KiteElement>()
    private fun wantsFocus(e: KiteElement) {
        var w = window
        while (true) { val up = w.parent ?: break; if (up.origin.toString() != window.origin.toString()) return; w = up }
        if (w.hasAutofocused) return
        w.layers.wanting.remove(e); w.layers.wanting.add(e)
    }
    /** Gives the focus to the first of them that can have it. */
    fun autofocus() {
        if (wanting.isEmpty()) return
        if (window.focused?.isConnected == true || window.hasTarget) { wanting.clear(); window.hasAutofocused = true; return }
        while (wanting.isNotEmpty()) {
            val e = wanting.first()
            val w = window.windowFor(e)
            if (w == null || w.isClosed || !e.isConnected) { wanting.removeAt(0); continue }
            if (w.waitsForStyles) return
            wanting.removeAt(0)
            if (generateSequence(w) { it.parent }.any { it.hasTarget }) continue
            val f = if (w.canHoldFocus(e)) e else if (e.shadowRoot?.delegatesFocus == true) w.layers.delegate(e) else null
            if (f == null) continue
            wanting.clear(); window.hasAutofocused = true
            w.focus(f); w.geometry.reveal(f, "needed", "needed")
        }
    }

    // ---- Events ----

    private fun toggles(name: String, e: KiteElement, old: String, new: String, canStop: Boolean, by: KiteElement?): Boolean =
        window.realm < 0 || !window.hears(name) || window.call("toggled", e, name, old, new, canStop, by) != false
    private val told = HashMap<KiteElement, String>()
    /** Tells after a while that something opened or closed. Several changes make one event. */
    private fun tellToggle(e: KiteElement, old: String, new: String, by: KiteElement?) {
        val first = told[e]
        if (first == null) told[e] = old
        val id = ++turn; last[e] = id
        page.loop.post { if (last[e] == id && !window.isClosed) { last.remove(e); val from = told.remove(e) ?: old; toggles("toggle", e, from, new, false, by) } }
    }
    private var turn = 0; private val last = HashMap<KiteElement, Int>()

    // ---- What the tree tells ----

    fun attributeChanged(e: KiteElement, name: String, old: String?, new: String?) {
        if (!e.isHtml) return
        when (name) {
            "popover" -> kindChanged(e)
            "open" -> if ((old == null) != (new == null)) {
                if (e.localName == "details") { if (new != null) closeOthers(e); tellToggle(e, if (new != null) "closed" else "open", if (new != null) "open" else "closed", null) }
                else if (e.localName == "dialog" && isClosing !== e) { if (new == null) { closers.removeAll { it.owner === e } } else if (closers.none { it.owner === e }) watch(e) }
            }
            "name" -> if (e.localName == "details" && e.attribute("open") != null) closeSelf(e)
        }
    }
    fun removed(node: KiteNode) {
        if (top.isEmpty() && open.isEmpty() && closers.isEmpty() && before.isEmpty()) return
        for (e in (top + open.keys + closers.mapNotNull { it.owner as? KiteElement }).distinct()) if (!e.isConnected && (e === node || node.contains(e) || e.root is KiteShadowRoot)) {
            if (e in open) {
                closeAll(if (e in hints) hints else autos, e, false, false)
                for (h in hints.toList()) if (h !== e && generateSequence(open[h]?.invoker) { it.parentElement }.any { it === e }) hide(h, false, false, false)
                forget(e, true, null, false, false)
            }
            if (e in fulls) { if (e === full) page.fulls.plan(window, -1) { if (fulls.isEmpty()) leave(false) else page.fulls.tell(window, null); null }; fulls.remove(e); window.styles.tree.stateChanged(e, "fullscreen") }
            if (e.moreOrNull?.isModal == true) { e.more.isModal = false; modals.remove(e); window.styles.tree.stateChanged(e, "modal") }
            closers.removeAll { it.owner === e }; before.remove(e); lower(e, now = true)
        }
    }
    fun inserted(node: KiteNode) {
        if (node !is KiteElement && node !is KiteFragment) return
        val later = ArrayList<KiteElement>()
        forEachInclusive(node) { if (it is KiteElement) { if (it.isHtml("details") && it.attribute("open") != null) later.add(it); if (it.attribute("autofocus") != null && it.isConnected) wantsFocus(it) } }
        while (later.isNotEmpty()) {
            val d = later.removeAt(0)
            if (window.parser != null) tellToggle(d, "closed", "open", null)
            if (group(d).any { it.attribute("open") != null && it !in later }) d.removeAttribute("open")
        }
        if (node.isConnected) forEachInclusive(node) { if (it is KiteElement && it.isHtml && it.attribute("open") != null) { if (it.localName == "dialog" && it.isConnected && closers.none { c -> c.owner === it }) watch(it) } }
    }
    private fun group(e: KiteElement): List<KiteElement> {
        val n = e.attribute("name")?.ifEmpty { null } ?: return emptyList(); val root = e.root; val out = ArrayList<KiteElement>()
        forEachInclusive(root) { if (it is KiteElement && it !== e && it.isHtml("details") && it.attribute("name") == n) out.add(it) }
        return out
    }
    private fun closeOthers(e: KiteElement) { for (d in group(e)) if (d.attribute("open") != null) d.removeAttribute("open") }
    private fun closeSelf(e: KiteElement) { if (group(e).any { it.attribute("open") != null }) e.removeAttribute("open") }

    // ---- Fullscreen ----

    private val fulls = ArrayList<KiteElement>()
    /** What fills the screen in this document, or null. */
    val full: KiteElement? get() = fulls.lastOrNull()
    fun isFull(e: KiteElement): Boolean = e in fulls
    /** The same for a script that looks from [root], a document or a shadow tree. */
    fun fullIn(root: KiteNode): KiteElement? { var e: KiteElement = full ?: return null; while (e.root !== root) e = (e.root as? KiteShadowRoot)?.host ?: return null; return e }
    /** Whether the frames around allow it. */
    fun mayBeFull(): Boolean {
        var w = window
        while (true) { val f = w.frame ?: return true; val up = w.parent ?: return true; val allows = f.attribute("allowfullscreen") != null || f.attribute("allow").orEmpty().split(';').any { it.trim().startsWith("fullscreen") }; if (!allows && up.origin.toString() != w.origin.toString()) return false; w = up }
    }
    private fun whyNot(e: KiteElement): String? = when {
        !e.isConnected || e.ownerDocument !== document || window.isClosed -> "Element is not connected"
        !mayBeFull() -> "Disallowed by permissions policy"
        e.isHtml("dialog") || e in open || !e.isHtml && !(e.isSvg && e.localName == "svg") && !(e.namespace == "http://www.w3.org/1998/Math/MathML" && e.localName == "math") -> "The element cannot fill the screen"
        else -> null
    }
    /** Fills the screen with [e] at the next frame. The script hears of it by [id]. Returns why it cannot be. */
    fun enterFull(e: KiteElement, id: Int): String? {
        whyNot(e)?.let { return it }
        if (!page.input.isActive) return "Permissions check failed"
        page.input.use()
        page.host.send(FromPage.Fullscreen(true))
        page.fulls.plan(window, id) {
            val no = whyNot(e)
            if (no != null) { if (page.windows.none { it.layers.full != null }) page.host.send(FromPage.Fullscreen(false)); no }
            else {
                val chain = ArrayList<Pair<Window, KiteElement>>(); chain.add(window to e)
                var w = window
                while (true) { val f = w.frame ?: break; w = w.parent ?: break; chain.add(0, w to f) }
                for ((v, x) in chain) if (v.layers.full !== x) v.layers.put(x)
                null
            }
        }
        return null
    }
    private fun put(e: KiteElement) {
        closeAll(hints, null, false, true); closeAll(autos, null, false, true)
        fulls.remove(e); fulls.add(e); raise(e); window.styles.tree.stateChanged(e, "fullscreen"); page.fulls.tell(window, e)
    }
    private fun drop(e: KiteElement) { if (!fulls.remove(e)) return; if (e.moreOrNull?.isModal != true && e !in open) lower(e, now = true); window.styles.tree.stateChanged(e, "fullscreen") }
    /** Back to the page: one step for a script, or all of it for a person. */
    fun leaveFull(id: Int, all: Boolean = false) {
        if (!all && fulls.size < 2) { val root = generateSequence(window) { it.parent }.last(); if (root.layers.fulls.size <= 1) page.host.send(FromPage.Fullscreen(false)) }
        page.fulls.plan(window, id) { leave(all); null }
    }
    private fun leave(all: Boolean) {
        // The documents that show nothing full any more, from here outwards.
        val left = ArrayList<Window>(); var w: Window? = window
        while (w != null) { left.add(w); if (!all && w.layers.fulls.size > 1) break; w = w.parent }
        val whole = left.last().let { it.parent == null && (all || it.layers.fulls.size <= 1) }
        val inner = page.windows.filter { v -> v !in left && !v.isClosed && v.layers.full != null && generateSequence(v.parent) { it.parent }.any { it === window } }
        for (v in inner.asReversed()) { page.fulls.tell(v, v.layers.full); for (x in v.layers.fulls.toList()) v.layers.drop(x) }
        for (v in left) { val f = v.layers.full; if (f == null && v !== window) continue; page.fulls.tell(v, f); if (whole) for (x in v.layers.fulls.toList()) v.layers.drop(x) else if (f != null) v.layers.drop(f) }
        if (whole) page.host.send(FromPage.Fullscreen(false))
    }

    fun isOpenPopover(e: KiteElement) = e in open

    companion object {
        private val COMMANDS = setOf("toggle-popover", "show-popover", "hide-popover", "show-modal", "close", "request-close")
        fun kindOf(e: KiteElement): String? = if (!e.isHtml) null else e.attribute("popover")?.lowercaseAscii()?.let { if (it.isEmpty() || it == "auto") "auto" else if (it == "hint") "hint" else "manual" }
        fun commandOf(e: KiteElement): String = e.attribute("command").orEmpty().let { if (it.startsWith("--")) it else it.lowercaseAscii().takeIf { c -> c in COMMANDS } ?: "" }
    }
}

/** The element that an attribute such as `popovertarget` names, or that a script gave in its place. */
@OptIn(InternalKiteWebApi::class)
internal fun Window.reference(e: KiteElement, name: String): KiteElement? {
    val given = e.moreOrNull?.references?.get(name)
    if (given != null) return given.firstOrNull()?.takeIf { reaches(e, it) }
    return e.attribute(name)?.ifEmpty { null }?.let { inTree(e, it) }
}
@OptIn(InternalKiteWebApi::class)
internal fun Window.references(e: KiteElement, name: String): List<KiteElement>? {
    val given = e.moreOrNull?.references?.get(name)
    if (given != null) return given.filter { reaches(e, it) }
    return e.attribute(name)?.split(' ', '\t', '\n', '\r', '\u000C')?.filter { it.isNotEmpty() }?.mapNotNull { inTree(e, it) }
}
@OptIn(InternalKiteWebApi::class)
private fun inTree(e: KiteElement, id: String): KiteElement? { val r = e.root; if (r is KiteDocument) return r.getElementById(id); var n: KiteNode? = r; while (n != null) { if (n is KiteElement && n.id == id) return n; n = n.next(r) }; return null }
/** An element can name what stands in its own tree or in one around it. */
@OptIn(InternalKiteWebApi::class)
private fun reaches(from: KiteElement, to: KiteElement): Boolean { val r = to.root; var n: KiteNode? = from.root; while (n != null) { if (n === r) return true; n = (n as? KiteShadowRoot)?.host?.root }; return false }

@OptIn(InternalKiteWebApi::class)
internal fun Behaviours.layers() {
    fun of(e: KiteElement, page: Page) = page.windows.firstOrNull { it.document === e.ownerDocument && !it.isClosed }
    fun Window.source(c: CallFrame, at: Int): KiteElement? {
        val o = c.any(at) as? ScriptHandle ?: return null
        val v = page.engine!!.get(c.realm, o, "source"); if (v == Undefined) return null
        return (v as? HostObject)?.let { page.objectAt(it.id) as? KiteElement } ?: throw ScriptError("TypeError", "Failed to read the 'source' property from 'ShowPopoverOptions': Failed to convert value to 'HTMLElement'.")
    }
    val gone = "Failed to execute 'showPopover' on 'HTMLElement': Invalid on disconnected popover elements."
    on<KiteElement>("HTMLElement.showPopover") { e, c -> val w = of(e, page); if (w == null) { if (Layers.kindOf(e) == null) throw ScriptError("NotSupportedError", gone); throw ScriptError("InvalidStateError", gone) }; w.layers.show(e, source(c, 0), true); Undefined }
    on<KiteElement>("HTMLElement.hidePopover") { e, _ -> val w = of(e, page); if (w == null) { if (Layers.kindOf(e) == null) throw ScriptError("NotSupportedError", gone); return@on Undefined }; w.layers.hide(e, true, true, true); Undefined }
    on<KiteElement>("HTMLElement.togglePopover") { e, c ->
        val v = c.any(0); val force = v as? Boolean ?: (v as? ScriptHandle)?.let { page.engine!!.get(c.realm, it, "force") as? Boolean }
        val w = of(e, page) ?: throw ScriptError(if (Layers.kindOf(e) == null) "NotSupportedError" else "InvalidStateError", gone)
        val l = w.layers
        if (l.isOpenPopover(e) && force != true) l.hide(e, true, true, true)
        else if (!l.isOpenPopover(e) && force != false) l.show(e, source(c, 0), true)
        else { if (Layers.kindOf(e) == null) throw ScriptError("NotSupportedError", "Not supported on elements that do not have a valid value for the 'popover' attribute."); if (!e.isConnected) throw ScriptError("InvalidStateError", gone) }
        l.isOpenPopover(e)
    }
    val d = "HTMLDialogElement"
    on<KiteElement>("$d.show") { e, _ -> val w = of(e, page); if (w == null) e.setAttribute("open", "") else w.layers.showDialog(e, false); Undefined }
    on<KiteElement>("$d.showModal") { e, _ -> (of(e, page) ?: throw ScriptError("InvalidStateError", "Failed to execute 'showModal' on '$d': The element is not in a Document.")).layers.showDialog(e, true); Undefined }
    on<KiteElement>("$d.close") { e, c -> val v = if (c.has(0) && !c.isNull(0)) c.text(0) else null; of(e, page).let { if (it == null) e.removeAttribute("open") else it.layers.close(e, v) }; Undefined }
    on<KiteElement>("$d.requestClose") { e, c -> of(e, page)?.layers?.requestClose(e, if (c.has(0) && !c.isNull(0)) c.text(0) else null); Undefined }
    get<KiteElement>("$d.returnValue") { e -> of(e, page)?.layers?.returnValues?.get(e) ?: "" }
    set<KiteElement>("$d.returnValue") { e, c -> of(e, page)?.layers?.returnValues?.put(e, c.text(0)) }
    get<KiteElement>("$d.closedBy") { e -> of(e, page)?.layers?.closedBy(e) ?: "none" }
    get<KiteElement>("HTMLButtonElement.command") { Layers.commandOf(it) }
    for (i in listOf("Button", "Input")) words("HTML${i}Element.popoverTargetAction", "popovertargetaction", "toggle show hide", "toggle", "toggle")
}

/** What waits for the next frame to fill the screen or to leave it, for all windows of the page together. */
internal class Fulls(private val page: Page) {
    private class Plan(val window: Window, val id: Int, val run: () -> String?)
    private var plans = ArrayList<Plan>()
    private var events = ArrayList<Pair<Window, KiteElement?>>()
    fun plan(window: Window, id: Int, run: () -> String?) { plans.add(Plan(window, id, run)); page.loop.wantFrame() }
    fun tell(window: Window, e: KiteElement?) { events.add(window to e) }
    /** Before the callbacks of a frame. */
    fun run() {
        if (plans.isEmpty()) return
        val l = plans; plans = ArrayList()
        val answers = l.map { p -> p to if (p.window.isClosed) null else p.run() }
        val told = events; events = ArrayList()
        for ((w, e) in told) if (!w.isClosed) w.fire(if (e != null && e.isConnected && e.ownerDocument === w.document) e else w.document, "fullscreenchange", "Event", "{\"bubbles\":true,\"composed\":true}")
        for ((p, no) in answers) if (p.id >= 0 && !p.window.isClosed) p.window.call("fullDone", p.id, no)
    }
}
