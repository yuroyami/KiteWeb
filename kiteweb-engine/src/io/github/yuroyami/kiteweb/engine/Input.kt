@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.layout.*
import io.github.yuroyami.kiteweb.protocol.*
import io.github.yuroyami.kiteweb.script.*
import kotlin.math.*

/** Turns fingers, mice, wheels and keys into events, and does what the browser does after them. */
internal class Input(private val page: Page) {
    /** Where a point of the view is: the innermost window, the element there, and the place in that window. */
    private class Spot(val window: Window, val element: KiteElement?, val x: Double, val y: Double)
    /**
     * The element that a pointer is over, and what is around it as the page shows it. When a script takes elements away, the
     * nearest one that stays keeps what it knows: it was entered already, but the pointer was not over it.
     */
    private class Track {
        var target: KiteElement? = null
        var chain: List<KiteElement> = emptyList()
        var window: Window? = null
        /** The target, or what is left around it. */
        val alive: KiteElement? get() = target ?: chain.firstOrNull()
        /** The same, without what the page does not show any more because the slot around it is gone. */
        val shown: KiteElement? get() {
            val w = window ?: return alive
            return chain.firstOrNull { e -> var n: KiteElement? = e; while (n != null && n !== w.document.documentElement) n = w.styles.tree.flatParent(n); n != null }
        }
        fun set(w: Window?, e: KiteElement?) { target = e; window = w; chain = if (e == null || w == null) emptyList() else chainOf(w, e) }
        fun removed(node: KiteNode) {
            if (chain.none { it === node || !it.isConnected }) return
            chain = chain.filter { it.isConnected }; if (target?.isConnected == false) target = null
        }
        private fun chainOf(w: Window, e: KiteElement): List<KiteElement> { val l = ArrayList<KiteElement>(); var n: KiteElement? = e; while (n != null) { l.add(n); n = w.styles.tree.flatParent(n) ?: n.parentElement ?: (n.parent as? KiteShadowRoot)?.host }; return l }
    }
    private inner class Pointer(val id: Int, val device: String) {
        /** Where the pointer events and the mouse events were last. */
        val over = Track(); val mouseOver = Track()
        /** Where the events of now go. */
        val aim = Track()
        var window: Window? = null
        /** The element of the last press, and where that was. */
        var pressed: KiteElement? = null
        val presses = HashMap<Int, KiteElement?>()
        var downX = 0.0; var downY = 0.0
        var x = 0.0; var y = 0.0
        var buttons = 0
        /** Where the last move was. */
        var movedX = Double.NaN; var movedY = 0.0
        var hasMoved = false
        var isHeld = false
        var isPrimary = true
        /** A script said no to the first event, so no mouse events follow. */
        var isQuiet = false
        /** A script said no to the touch, so no click follows. */
        var isStopped = false
        var isTouchTaken = false
        /** Who gets all events of the pointer, and who gets them from the next event on. */
        var captor: KiteElement? = null
        var nextCaptor: KiteElement? = null
        /** Whether a script chose the captor. A finger always has one. */
        var isChosen = false
        /** Where the captor was, after a script took it out of the page. */
        var lost: Window? = null
        /** Where a selection with the mouse began. */
        var anchor: TextPlace? = null
        var grain = 1
        var slider: KiteElement? = null
    }
    private val pointers = HashMap<Int, Pointer>()
    private var lastX = 0.0; private var lastY = 0.0; private var lastModifiers = 0
    private var cursor = ""
    /** When a person last did something on purpose, in the time of the page. */
    var touchedAt = -1e9; private set(v) { field = v; keptAt = -1.0; page.wasTapped = true; for (w in page.windows.toList()) if (!w.isClosed) w.layers.touched() }
    private var keptAt = -1.0
    /** Whether something may stay open that a person wants to close: once for each time that they did something. */
    val mayKeep: Boolean get() = touchedAt >= 0 && keptAt != touchedAt
    fun keeps() { keptAt = touchedAt }
    val isActive: Boolean get() = touchedAt != usedAt && page.now() - touchedAt < 5000
    /** One tap opens one window. */
    fun use() { usedAt = touchedAt }
    private var usedAt = -1.0

    /** The window that gets the keys. */
    val keyWindow: Window? get() { var w = page.top ?: return null; while (true) { val f = w.focused?.takeIf { it.isConnected } ?: return w; w = w.children.firstOrNull { it.frame === f && !it.isClosed } ?: return w } }

    private fun spot(x: Double, y: Double): Spot? {
        var w = page.top ?: return null; var px = x; var py = y
        while (true) {
            val e = w.painting.at(px, py, w.document, false).firstOrNull()
            // Into the shadow trees, where the events start.
            val inner = w.painting.element(px, py) ?: e?.takeIf { !w.layers.isInert(it) }
            val child = e?.takeIf { it === inner || inner == null }?.let { f -> w.children.firstOrNull { it.frame === f && !it.isClosed } } ?: return Spot(w, inner ?: e, px, py)
            val c = w.geometry.ready().inside(e, px, py, content = true) ?: return Spot(w, e, px, py)
            px = c.first; py = c.second; w = child
        }
    }
    /** A place of the view in [w]. */
    private fun into(w: Window, x: Double, y: Double): Pair<Double, Double> {
        var at = x to y; val path = ArrayList<Window>(); var c: Window? = w
        while (c != null) { path.add(c); c = c.parent }
        for (v in path.asReversed()) { val f = v.frame; val p = v.parent; if (f != null && p != null && !p.isClosed) p.geometry.ready().inside(f, at.first, at.second, content = true)?.let { at = it } }
        return at
    }

    // ---- Pointers ----

    /** A script took [node] out of the page. */
    fun removed(node: KiteNode) {
        tapped.removed(node)
        for (p in pointers.values) {
            p.over.removed(node); p.mouseOver.removed(node); p.aim.removed(node)
            val c = p.captor
            if (c != null && !c.isConnected) {
                p.captor = null; p.lost = page.windows.firstOrNull { it.document === c.ownerDocument }; page.loop.wantFrame()
            }
            if (p.nextCaptor?.isConnected == false) { p.nextCaptor = null; p.isChosen = false }
        }
    }

    fun pointer(m: ToPage.Pointer) {
        val x = m.x.toDouble(); val y = m.y.toDouble()
        lastX = x; lastY = y; lastModifiers = m.modifiers
        val p = pointers.getOrPut(m.id) { Pointer(m.id, m.device) }
        p.x = x; p.y = y; p.buttons = m.buttons
        val s = spot(x, y) ?: return
        val isTouch = m.device == "touch"
        when (m.kind) {
            "down" -> {
                val isFirst = p.presses.isEmpty()
                if (isFirst) { p.isQuiet = false; p.hasMoved = false; p.isHeld = false; p.isStopped = false; p.downX = x; p.downY = y; p.isPrimary = pointers.values.none { it !== p && it.device == p.device && it.presses.isNotEmpty() } }
                p.presses[m.button] = null; p.movedX = x; p.movedY = y
                move(p, s, m)
                if (isTouch) { p.nextCaptor = s.element; p.isChosen = false }
                if (isFirst) { p.window = s.window; p.pressed = s.element; s.window.styles.states.press(s.element) }
                val go = pointerEvent(p, s.window, s.element, s.x, s.y, if (isFirst) "pointerdown" else "pointermove", m)
                for (w in page.windows.toList()) if (!w.isClosed) if (w === s.window) w.layers.pressed(s.element, s.x, s.y) else w.layers.pressed(null, 0.0, 0.0)
                val e = p.aim.shown
                if (isTouch) {
                    val first = touch("touchstart", s.window, s.element, p, m)
                    p.isQuiet = !go; p.isStopped = !first; p.isTouchTaken = !first
                    page.host.send(FromPage.Touched(m.id, !first))
                } else {
                    if (isFirst) p.isQuiet = !go
                    p.presses[m.button] = e
                    if (!p.isQuiet) press(p, Spot(s.window, e, s.x, s.y), m) else touchedAt = page.now()
                    if (m.button == 2 && e?.isConnected == true && pointerLike(s.window, e, "contextmenu", m, s.x, s.y)) menu(s)
                }
            }
            "move" -> {
                if (abs(x - p.downX) > 10 || abs(y - p.downY) > 10) p.hasMoved = true
                move(p, s, m)
                val at = caught(p, s, x, y)
                stepX = if (p.movedX.isNaN()) 0.0 else x - p.movedX; stepY = if (p.movedX.isNaN()) 0.0 else y - p.movedY; p.movedX = x; p.movedY = y
                pointerEvent(p, at.window, at.element, at.x, at.y, "pointermove", m)
                if (isTouch) { if (p.pressed != null) { val free = touch("touchmove", p.window ?: s.window, p.pressed, p, m); if (!p.isTouchTaken) { p.isTouchTaken = !free; page.host.send(FromPage.Touched(m.id, !free)) } } }
                else { if (!p.isQuiet) mouseEvent(at.window, p.aim.shown, "mousemove", m, at.x, at.y); if (m.buttons and 1 != 0) drag(p, m) }
                stepX = 0.0; stepY = 0.0
                if (isTouch) p.slider?.let { slide(it, x, y) }
                look(s)
            }
            "up" -> {
                val w = p.window ?: s.window
                val isLast = isTouch || m.buttons == 0
                if (!isTouch || p.over.target == null || p.captor !== p.nextCaptor) move(p, s, m)
                val at = caught(p, s, x, y)
                if (isLast && (!p.hasMoved || !isTouch)) for (v in page.windows.toList()) if (!v.isClosed) if (v === at.window) v.layers.released(at.element, at.x, at.y) else v.layers.released(null, 0.0, 0.0)
                val wasChosen = p.isChosen && p.captor != null
                pointerEvent(p, at.window, at.element, at.x, at.y, if (isLast) "pointerup" else "pointermove", m)
                val e = p.aim.shown
                if (isTouch) {
                    p.presses.clear()
                    release(p); leave(p, m)
                    val free = touch("touchend", w, p.pressed, p, m)
                    pointers.remove(m.id)
                    val isTap = free && !p.isStopped && !p.hasMoved && !p.isHeld && m.clicks > 0
                    if (isTap) tap(p, if (wasChosen) at else Spot(s.window, p.pressed?.takeIf { it.isConnected && it === s.element } ?: e?.takeIf { it.isConnected } ?: s.element, s.x, s.y), m, if (wasChosen) at.element else null)
                    p.slider?.let { settled(w, it) }; p.slider = null
                } else {
                    val down = p.presses.remove(m.button)
                    if (isLast) p.presses.clear()
                    if (!p.isQuiet) mouseEvent(at.window, e, "mouseup", m, at.x, at.y)
                    if (isLast) { release(p); if (wasChosen) spot(x, y)?.let { move(p, it, m) } }
                    p.slider?.let { settled(w, it) }; p.slider = null
                    p.anchor = null
                    val c = if (wasChosen) at.element?.takeIf { it.isConnected } else common(down, e)
                    if (c != null && at.window === w) {
                        if (m.button == 0) { touchedAt = page.now(); click(w, c, m, at.x, at.y); if (m.clicks % 2 == 0 && m.clicks > 0 && c.isConnected) mouseEvent(w, c, "dblclick", m, at.x, at.y) }
                        else { pointerLike(w, c, "auxclick", m, at.x, at.y); if (m.button == 1) middle(w, c) }
                    }
                }
                if (isLast) { p.pressed = null; w.styles.states.press(null) }
            }
            // A finger that stays, or the right button of a mouse.
            "hold" -> {
                p.isHeld = true
                val free = pointerLike(s.window, s.element, "contextmenu", m, s.x, s.y)
                if (free && isTouch && s.element != null && canSelect(s.window, s.element)) selectAround(s, 2)
                if (free) menu(s)
            }
            "cancel" -> {
                val w = p.window ?: s.window
                val at = caught(p, s, x, y)
                pointerEvent(p, at.window, at.element, 0.0, 0.0, "pointercancel", ToPage.Pointer("cancel", m.id, m.device, 0f, 0f, 0, 0, 0f, m.modifiers, 0))
                p.presses.clear(); release(p); leave(p, m)
                if (isTouch && p.pressed != null) touch("touchcancel", w, p.pressed, p, m)
                pointers.remove(m.id)
                w.styles.states.press(null)
            }
            "leave" -> { if (p.presses.isEmpty()) { leave(p, m); pointers.remove(m.id) }; cursor = "" }
        }
        page.top?.document?.changed()
    }
    /** The place of an event with the element that caught the pointer, if one did. */
    private fun caught(p: Pointer, s: Spot, x: Double, y: Double): Spot {
        // A mouse that was pressed in a window in the page belongs to it until the button comes up.
        val from = p.window
        if (p.captor == null && p.presses.isNotEmpty() && from != null && from !== s.window && !from.isClosed) return into(from, x, y).let { (a, b) -> Spot(from, from.painting.element(a, b) ?: from.document.documentElement, a, b) }
        val c = p.captor?.takeIf { it.isConnected } ?: return s
        val w = page.windows.firstOrNull { it.document === c.ownerDocument && !it.isClosed } ?: return s
        return if (w === s.window) Spot(w, c, s.x, s.y) else into(w, x, y).let { Spot(w, c, it.first, it.second) }
    }
    private fun release(p: Pointer) { p.nextCaptor = null; settle(p); p.isChosen = false }
    private var stepX = 0.0; private var stepY = 0.0
    /** What a script wanted about catching the pointer becomes true before the next event. [between] tells the elements that the pointer is with another one. */
    private inline fun settle(p: Pointer, between: () -> Unit = {}) {
        p.lost?.let { p.lost = null; capture(it, it.document, p, "lostpointercapture") }
        val old = p.captor; val new = p.nextCaptor
        if (old === new) { between(); return }
        p.captor = new
        if (old != null) page.windows.firstOrNull { it.document === old.ownerDocument }?.let { capture(it, if (old.isConnected) old else it.document, p, "lostpointercapture") }
        between()
        if (new != null && p.captor === new) page.windows.firstOrNull { it.document === new.ownerDocument }?.let { capture(it, new, p, "gotpointercapture") }
    }

    fun setCapture(e: KiteElement, id: Int) {
        val p = pointers[id] ?: throw ScriptError("NotFoundError", "No active pointer with the given id is found.")
        if (!e.isConnected) throw ScriptError("InvalidStateError", "The element is not in a document.")
        if (p.presses.isEmpty() || p.window?.document !== e.ownerDocument) return
        p.nextCaptor = e; p.isChosen = true
    }
    fun releaseCapture(e: KiteElement, id: Int) {
        val p = pointers[id] ?: throw ScriptError("NotFoundError", "No active pointer with the given id is found.")
        if (p.nextCaptor === e) { p.nextCaptor = null; p.isChosen = false }
    }
    fun hasCapture(e: KiteElement, id: Int): Boolean = pointers[id]?.nextCaptor === e
    private fun capture(w: Window, e: KiteNode, p: Pointer, name: String) {
        if (w.isClosed || !e.isConnected || !w.hears(name)) return
        val (x, y) = into(w, lastX, lastY)
        w.mouse(e, "PointerEvent", name, details(ToPage.Pointer("move", p.id, p.device, lastX.toFloat(), lastY.toFloat(), 0, if (p.presses.isEmpty()) 0 else 1, 0f, lastModifiers, 0), x, y, true, false, button = if (p.device == "touch") 0 else -1), null)
    }

    /** Tells the elements that the pointer left and entered. */
    private fun move(p: Pointer, s: Spot, m: ToPage.Pointer) {
        settle(p) {
            val at = caught(p, s, m.x.toDouble(), m.y.toDouble())
            if (m.device != "touch" || m.kind == "down") hover(at)
            cross(p.over, "pointer", at, m)
            if (m.device != "touch") cross(p.mouseOver, "mouse", at, m)
        }
        if (p.presses.isEmpty()) p.window = s.window
    }
    private fun leave(p: Pointer, m: ToPage.Pointer) {
        cross(p.over, "pointer", null, m)
        if (m.device != "touch") { cross(p.mouseOver, "mouse", null, m); for (v in page.windows) v.styles.states.hover(null) }
    }
    /** Brings [t] to the element of [to], with the events of its class on both sides. */
    private fun cross(t: Track, cls: String, to: Spot?, m: ToPage.Pointer) {
        val w = to?.window; val e = to?.element?.takeIf { it.isConnected }
        val old = t.target; val oldChain = t.chain; val oldWindow = t.window
        if (e === old && (e != null || oldChain.isEmpty())) return
        t.set(w, e)
        val new = t.chain
        val kind = if (cls == "pointer") "PointerEvent" else "MouseEvent"
        fun fire(v: Window, x: Double, y: Double, target: KiteElement, name: String, bubbles: Boolean, other: KiteElement?) {
            if (target.isConnected && !v.isClosed && v.hears(name)) v.mouse(target, kind, name, details(m, x, y, bubbles, bubbles, m.buttons, if (cls == "pointer" && m.device != "touch") -1 else 0), other)
        }
        if (oldWindow != null && !oldWindow.isClosed && (old != null || oldChain.isNotEmpty())) {
            val (x, y) = into(oldWindow, m.x.toDouble(), m.y.toDouble()); val other = if (oldWindow === w) e else null
            if (old != null) fire(oldWindow, x, y, old, "${cls}out", true, other)
            val stay = if (oldWindow === w) new.toHashSet() else emptySet()
            for (n in oldChain) if (n !in stay) fire(oldWindow, x, y, n, "${cls}leave", false, other)
        }
        if (w != null && e != null) {
            val other = if (oldWindow === w) old?.takeIf { it.isConnected } else null
            fire(w, to.x, to.y, e, "${cls}over", true, other)
            val were = if (oldWindow === w) oldChain.toHashSet() else emptySet()
            for (n in new.asReversed()) if (n !in were) fire(w, to.x, to.y, n, "${cls}enter", false, other)
        }
    }
    private fun hover(s: Spot) { for (w in page.windows) if (!w.isClosed) w.styles.states.hover(if (w === s.window) s.element else s.window.frameIn(w)) }
    private fun Window.frameIn(up: Window): KiteElement? { var w: Window? = this; while (w != null) { if (w.parent === up) return w.frame; w = w.parent }; return null }

    private fun details(m: ToPage.Pointer, x: Double, y: Double, bubbles: Boolean, cancelable: Boolean, buttons: Int = m.buttons, button: Int = m.button, detail: Int = 0): String =
        "{\"bubbles\":$bubbles,\"cancelable\":$cancelable,\"composed\":$bubbles,\"clientX\":$x,\"clientY\":$y,\"screenX\":${m.x},\"screenY\":${m.y},\"button\":$button,\"buttons\":$buttons,\"detail\":$detail," +
            "\"pointerId\":${m.id},\"pointerType\":${json(m.device)},\"isPrimary\":${pointers[m.id]?.isPrimary ?: true},\"pressure\":${if (buttons != 0 && m.pressure == 0f) 0.5f else m.pressure},\"width\":${if (m.device == "touch" && buttons != 0) 20 else 1},\"height\":${if (m.device == "touch" && buttons != 0) 20 else 1},\"movementX\":$stepX,\"movementY\":$stepY," + modifiers(m.modifiers) + "}"
    private fun modifiers(m: Int) = "\"shiftKey\":${m and 1 != 0},\"ctrlKey\":${m and 2 != 0},\"altKey\":${m and 4 != 0},\"metaKey\":${m and 8 != 0}"

    /** Sends a pointer event to [e], which is the target of the mouse events after it too, or what is around it when a script takes it away. */
    private fun pointerEvent(p: Pointer, w: Window, e: KiteElement?, x: Double, y: Double, name: String, m: ToPage.Pointer): Boolean {
        p.aim.set(w, e?.takeIf { it.isConnected } ?: (if (p.device == "touch") p.over else p.mouseOver).takeIf { it.window === w }?.alive)
        val t = p.aim.target ?: return true
        if (!w.hears(name)) return true
        return w.mouse(t, "PointerEvent", name, details(m, x, y, true, name != "pointercancel", button = if (m.kind == "move") -1 else m.button), null)
    }
    private fun pointerLike(w: Window, e: KiteElement?, name: String, m: ToPage.Pointer, x: Double, y: Double): Boolean = e == null || !w.hears(name) || w.mouse(e, "PointerEvent", name, details(m, x, y, true, true, detail = m.clicks), null)
    private fun mouseEvent(w: Window, e: KiteElement?, name: String, m: ToPage.Pointer, x: Double, y: Double): Boolean {
        if (e == null || !w.hears(name) || isDisabled(e)) return true
        return w.mouse(e, "MouseEvent", name, details(m, x, y, true, true, detail = if (name == "mousemove") 0 else m.clicks), null)
    }
    private fun touch(name: String, w: Window, e: KiteElement?, p: Pointer, m: ToPage.Pointer): Boolean {
        if (e == null || w.realm < 0) return true
        val (x, y) = into(w, m.x.toDouble(), m.y.toDouble())
        return w.call("touch", name, e, m.id, x, y, m.x.toDouble(), m.y.toDouble(), m.pressure.toDouble(), ScriptJson("{${modifiers(m.modifiers)}}"), name != "touchcancel" && w.hears(name)) != false
    }
    private fun common(a: KiteElement?, b: KiteElement?): KiteElement? {
        if (a == null || b == null || !a.isConnected) return null
        val around = HashSet<KiteNode>(); var n: KiteNode? = a
        while (n != null) { around.add(n); n = n.parent ?: (n as? KiteShadowRoot)?.host }
        n = b
        while (n != null) { if (n in around) return n as? KiteElement; n = n.parent ?: (n as? KiteShadowRoot)?.host }
        return null
    }

    // ---- What a press does ----

    private fun press(p: Pointer, s: Spot, m: ToPage.Pointer) {
        touchedAt = page.now()
        val free = mouseEvent(s.window, s.element, "mousedown", m, s.x, s.y)
        val e = s.element ?: return
        if (!e.isConnected) return
        if (free) {
            focusAt(s.window, e)
            if (m.button == 0) {
                val slider = around(e) { it.isHtml("input") && typeOfInput(it) == "range" && !isDisabled(it) }
                if (slider != null) { p.slider = slider; slide(slider, m.x.toDouble(), m.y.toDouble()) }
                else if (canSelect(s.window, e)) {
                    p.grain = when { m.clicks % 3 == 2 -> 2; m.clicks > 0 && m.clicks % 3 == 0 -> 3; else -> 1 }
                    p.anchor = begin(s, p.grain, m.modifiers and 1 != 0)
                } else if (!isDisabled(e)) s.window.selection.let { if (it.shown?.isCollapsed == false) it.take(null) }
            }
        }
    }
    /** Where the mouse is that a page sees when a finger taps. */
    private val tapped = Track()
    private fun tap(p: Pointer, s: Spot, m: ToPage.Pointer, captor: KiteElement? = null) {
        touchedAt = page.now()
        val e = s.element ?: return
        if (!e.isConnected) return
        val w = s.window
        val down = ToPage.Pointer("down", m.id, "mouse", m.x, m.y, 0, 1, m.pressure, m.modifiers, m.clicks); val up = ToPage.Pointer("up", m.id, "mouse", m.x, m.y, 0, 0, 0f, m.modifiers, m.clicks)
        // The mouse of the taps before is still where it was.
        val t = tapped
        fun mouse(name: String, of: ToPage.Pointer): Boolean {
            if (p.isQuiet) return true
            if (t.target?.isConnected != true) (if (captor != null) s else spot(p.x, p.y) ?: s).let { cross(t, "mouse", it, of) }
            return mouseEvent(w, t.shown, name, of, s.x, s.y)
        }
        if (p.isQuiet) t.set(w, e) else cross(t, "mouse", s, up)
        mouse("mousemove", up)
        val pressed = t.shown
        val free = mouse("mousedown", down)
        if (free && e.isConnected) {
            focusAt(w, e)
            val field = field(e)
            if (field != null || editable(e) != null) { if (m.clicks == 2) selectAround(s, 2) else if (m.clicks == 3) selectAround(s, 3) else begin(s, 1, false) }
            else if (w.selection.shown?.isCollapsed == false) w.selection.take(null)
            around(e) { it.isHtml("input") && typeOfInput(it) == "range" && !isDisabled(it) }?.let { slide(it, m.x.toDouble(), m.y.toDouble()); settled(w, it) }
        }
        mouse("mouseup", up)
        (captor?.takeIf { it.isConnected } ?: common(pressed, t.shown))?.let { click(w, it, m, s.x, s.y) }
        if (m.clicks == 2 && e.isConnected) mouseEvent(w, e, "dblclick", up, s.x, s.y)
    }
    /** A whole click of a screen reader, which has no place of its own. */
    fun press(w: Window, e: KiteElement, down: ToPage.Pointer, up: ToPage.Pointer, x: Double, y: Double) {
        touchedAt = page.now()
        val s = Spot(w, e, x, y)
        pointerLike(w, e, "pointerdown", down, x, y)
        val free = mouseEvent(w, e, "mousedown", down, x, y)
        if (free && e.isConnected) { focusAt(w, e); if (field(e) != null) begin(s, 1, false) }
        if (e.isConnected) pointerLike(w, e, "pointerup", up, x, y)
        if (e.isConnected) mouseEvent(w, e, "mouseup", up, x, y)
        if (e.isConnected) click(w, e, up, x, y)
    }
    private inline fun around(e: KiteElement, fits: (KiteElement) -> Boolean): KiteElement? { var x: KiteElement? = e; while (x != null) { if (fits(x)) return x; x = x.parentElement ?: (x.root as? KiteShadowRoot)?.host }; return null }
    private fun focusAt(w: Window, e: KiteElement) {
        w.styles.states.showsFocus = false
        val target = around(e) { w.isFocusable(it) }
        // The windows around get the focus on the frame.
        var c = w; while (true) { val up = c.parent ?: break; if (up.isClosed) break; if (up.focused !== c.frame) up.focus(c.frame); c = up }
        w.layers.start = e
        w.focus(target)
        if (target != null && (field(target) != null)) w.styles.states.showsFocus = true
    }
    /** Clicks on [e], and does what a link or a button does. */
    fun click(w: Window, e: KiteElement, m: ToPage.Pointer?, x: Double, y: Double) {
        if (isDisabled(e)) return
        val init = if (m != null) details(m, floor(x), floor(y), true, true, 0, 0, max(1, m.clicks)) else "{\"bubbles\":true,\"cancelable\":true,\"composed\":true,\"detail\":0,\"pointerId\":-1}"
        page.clickModifiers = m?.modifiers ?: 0; page.isPerson = true
        try {
            if (w.realm < 0) { val a = w.activationTarget(e, true); if (a != null) { val before = w.preActivate(a); w.activate(a, before, false) } }
            else w.mouse(e, "PointerEvent", "click", init, null)
        } finally { page.clickModifiers = 0; page.isPerson = false }
        if (e.isConnected) around(e) { it.isHtml("select") || it.isHtml("input") }?.let { if (!isDisabled(it)) open(w, it) }
    }
    private fun middle(w: Window, e: KiteElement) { val a = around(e) { it.localName == "a" && it.attribute("href") != null } ?: return; page.resolve(w.document, a.attribute("href")!!)?.let { page.host.send(FromPage.OpenWindow(it, "_blank", "noopener", 0)) } }
    /** Tells the view what stands under the finger, for a menu. */
    private fun menu(s: Spot) {
        val e = s.element ?: return
        val link = around(e) { it.localName == "a" && it.attribute("href") != null }?.let { page.resolve(s.window.document, it.attribute("href")!!) }
        val picture = e.takeIf { it.isHtml("img") }?.let { page.images.currentUrl(it) }
        page.host.send(FromPage.Menu(lastX.toFloat(), lastY.toFloat(), link.orEmpty(), picture.orEmpty(), s.window.selection.shown?.text ?: "", field(e) != null || editable(e) != null))
    }

    private fun canSelect(w: Window, e: KiteElement): Boolean {
        if (field(e) != null) return true
        var x: KiteElement? = e
        while (x != null) { val v = w.styles.tree.shown(x)?.word(P.USER_SELECT) ?: "auto"; if (v == "none") return false; if (v != "auto") return true; if (x.isHtml("button") || x.isHtml("select") || x.isHtml("img")) return false; x = w.styles.tree.flatParent(x) }
        return true
    }
    private fun placeAt(w: Window, e: KiteElement, x: Double, y: Double): TextPlace? {
        val places = TextPlaces(w.geometry.ready())
        // The nearest box around that has text. A big one would take long, so it stops at the block that holds lines.
        var n: KiteElement? = field(e) ?: e
        while (n != null) { places.at(n, x, y)?.let { return it }; n = w.styles.tree.flatParent(n) }
        return null
    }
    private fun begin(s: Spot, grain: Int, extends: Boolean): TextPlace? {
        val e = s.element ?: return null
        val at = placeAt(s.window, e, s.x, s.y) ?: return null
        if (grain > 1) { selectAround(s, grain); return at }
        val c = at.control
        if (c != null) { val st = c.more; if (extends) page.editor.choose(s.window, c, min(st.selectionStart, at.offset), max(st.selectionEnd, at.offset)) else page.editor.choose(s.window, c, at.offset, at.offset) }
        else at.text?.let { t -> val p = TreePoint(t, at.offset); val sel = s.window.selection; val a = sel.anchor; if (extends && a != null) sel.set(a, p) else sel.set(p, p) }
        return at
    }
    /** Selects a word, or for 3 a whole block. */
    private fun selectAround(s: Spot, grain: Int) {
        val at = placeAt(s.window, s.element ?: return, s.x, s.y) ?: return
        val c = at.control
        if (c != null) { val v = shownText(c); val r = if (grain == 2) TextPlaces.word(v, at.offset) else line(v, at.offset); page.editor.choose(s.window, c, r.first, r.last); return }
        val t = at.text ?: return
        if (grain == 2) { val r = TextPlaces.word(t.data, at.offset); s.window.selection.set(TreePoint(t, r.first), TreePoint(t, r.last)) }
        else { val b = page.editor.block(s.window, t) ?: return; s.window.selection.set(TreePoint(b, 0), TreePoint(b, b.children.count())) }
    }
    private fun line(v: String, at: Int): IntRange { val a = v.lastIndexOf('\n', (at - 1).coerceAtLeast(-1)).let { if (at == 0) 0 else it + 1 }; val b = v.indexOf('\n', at).let { if (it < 0) v.length else it }; return a..b }
    private fun drag(p: Pointer, m: ToPage.Pointer) {
        p.slider?.let { slide(it, m.x.toDouble(), m.y.toDouble()); return }
        val a = p.anchor ?: return
        val w = p.window ?: return
        val (x, y) = into(w, m.x.toDouble(), m.y.toDouble())
        val c = a.control
        if (c != null) { if (!c.isConnected) return; val at = TextPlaces(w.geometry.ready()).at(c, x, y) ?: return; page.editor.choose(w, c, min(a.offset, at.offset), max(a.offset, at.offset)); return }
        val t = a.text ?: return
        if (!t.isConnected) { p.anchor = null; return }
        val e = w.painting.element(x, y) ?: return
        val at = placeAt(w, e, x, y)?.text?.let { q -> TreePoint(q, placeAt(w, e, x, y)!!.offset) } ?: return
        val from = TreePoint(t, a.offset)
        if (from.node.root !== at.node.root) return
        if (p.grain == 2 && at.node is KiteText) {
            val r = TextPlaces.word(t.data, a.offset); val q = TextPlaces.word((at.node as KiteText).data, at.offset)
            if (at < from) w.selection.set(TreePoint(t, r.last), TreePoint(at.node, q.first)) else w.selection.set(TreePoint(t, r.first), TreePoint(at.node, q.last))
        } else w.selection.set(from, at)
    }

    // ---- Controls ----

    private fun slide(e: KiteElement, x: Double, y: Double) {
        val w = page.windows.firstOrNull { it.document === e.ownerDocument } ?: return
        val l = w.geometry.ready(); val (px, py) = into(w, x, y).let { l.inside(e, it.first, it.second, content = true) } ?: return
        val c = l.contentBox(e) ?: return
        val s = w.styles.tree.shown(e); val isUpright = s?.word(P.WRITING_MODE)?.startsWith("horizontal") == false
        val at = if (isUpright) py else px; val size = if (isUpright) c.height else c.width
        fun n(a: String, d: Double) = e.attribute(a)?.toDoubleOrNull() ?: d
        val lo = n("min", 0.0); val hi = max(lo, n("max", 100.0))
        val knob = min(16.0, size)
        var part = if (size > knob) ((at - knob / 2) / (size - knob)).coerceIn(0.0, 1.0) else 0.0
        if (s?.word(P.DIRECTION) == "rtl") part = 1 - part
        val old = valueOf(e)
        setValue(e, numberText(lo + (hi - lo) * part)); e.more.isEdited = true
        if (valueOf(e) != old) { e.more.valueBefore = e.more.valueBefore ?: old; w.fire(e, "input", bubbles = true) }
    }
    private fun settled(w: Window, e: KiteElement) { val b = e.more.valueBefore; e.more.valueBefore = null; if (b != null && b != valueOf(e) && e.isConnected) w.fire(e, "change", bubbles = true) }

    private val picking = HashMap<Int, KiteElement>(); private var pickings = 0
    /** Asks the person for a value that a popup gives. */
    fun open(w: Window, e: KiteElement) {
        val kind = if (e.isHtml("select")) "select" else typeOfInput(e).takeIf { it in POPUPS } ?: return
        if (e.isHtml("select") && (e.attribute("multiple") != null || (parseInteger(e.attribute("size")) ?: 1L) > 1)) {
            // The list stands in the page.
            val s = spot(lastX, lastY) ?: return
            val o = s.element?.let { x -> around(x) { it.isHtml("option") } } ?: return
            if (isDisabled(o)) return
            if (e.attribute("multiple") != null) { o.more.checked = !isSelected(o, e); e.ownerDocument.changed() } else select(e, o)
            w.fire(e, "input", bubbles = true); w.fire(e, "change", bubbles = true); return
        }
        if (e.attribute("readonly") != null) return
        val id = ++pickings; picking[id] = e
        val options = if (kind != "select") "[]" else optionsOf(e).withIndex().joinToString(",", "[", "]") { (i, o) ->
            val g = o.parentElement?.takeIf { it.isHtml("optgroup") }?.attribute("label")
            "{\"index\":$i,\"text\":${json(o.attribute("label")?.ifEmpty { null } ?: optionText(o))},\"isDisabled\":${isDisabled(o)},\"isSelected\":${isSelected(o, e)},\"group\":${if (g == null) "null" else json(g)}}"
        }
        page.host.send(FromPage.Picker(id, kind, e.attribute("accept") ?: "", if (kind == "select") "" else valueOf(e), options, e.attribute("multiple") != null))
    }
    /** What a person chose, or null for nothing. */
    fun picked(id: Int, value: String?) {
        val e = picking.remove(id) ?: return
        val w = page.windows.firstOrNull { it.document === e.ownerDocument && !it.isClosed } ?: return
        if (value == null) { if (typeOfInput(e) == "file") w.fire(e, "cancel", bubbles = true); return }
        if (e.isHtml("select")) { val o = optionsOf(e).getOrNull(value.toIntOrNull() ?: -1) ?: return; if (isSelected(o, e)) return; select(e, o); showAgain(e) }
        else { if (valueOf(e) == value) return; setValue(e, value); e.more.isEdited = true }
        w.fire(e, "input", bubbles = true); w.fire(e, "change", bubbles = true)
    }
    private val files = HashMap<Int, ArrayList<ToPage.Bytes>>()
    fun file(m: ToPage.Bytes) { files.getOrPut(m.id) { ArrayList() }.add(m) }
    fun filesEnded(id: Int) {
        val all = files.remove(id) ?: return
        val e = picking.remove(id) ?: return
        val w = page.windows.firstOrNull { it.document === e.ownerDocument && !it.isClosed } ?: return
        val args = ArrayList<Any?>(); args.add(e)
        for (f in all) { args.add(f.name); args.add(f.kind); args.add(ScriptBytes(f.bytes)) }
        w.call("choseFiles", *args.toTypedArray())
    }

    // ---- The wheel ----

    fun wheel(m: ToPage.Wheel) {
        val s = spot(m.x.toDouble(), m.y.toDouble()) ?: return
        lastX = m.x.toDouble(); lastY = m.y.toDouble()
        val e = s.element
        val free = e == null || !s.window.hears("wheel") && !s.window.hears("mousewheel") || s.window.mouse(e, "WheelEvent", "wheel", "{\"bubbles\":true,\"cancelable\":true,\"composed\":true,\"clientX\":${s.x},\"clientY\":${s.y},\"screenX\":${m.x},\"screenY\":${m.y},\"deltaX\":${m.deltaX},\"deltaY\":${m.deltaY},\"deltaMode\":0,${modifiers(m.modifiers)}}", null)
        page.host.send(FromPage.Touched(-1, !free))
    }

    /** The pointer stays where it is while the page moves under it. */
    fun lookAgain() {
        for (p in pointers.values.toList()) if (p.lost != null) settle(p)
        for (p in pointers.values.toList()) if (p.device != "touch") {
            val s = spot(p.x, p.y) ?: continue
            if (p.captor != null || p.nextCaptor != null || s.element === p.over.target && s.element === p.mouseOver.target) continue
            move(p, s, ToPage.Pointer("move", p.id, p.device, p.x.toFloat(), p.y.toFloat(), 0, p.buttons, 0f, lastModifiers, 0)); look(s)
        }
    }
    private fun look(s: Spot) {
        val e = s.element
        var c = e?.let { s.window.styles.tree.shown(it)?.get(P.CURSOR)?.toString() } ?: "auto"
        if (',' in c) c = c.substringAfterLast(',').trim()
        if (c == "auto") c = if (e == null) "default" else if (field(e) != null) "text" else if (around(e) { it.localName == "a" && it.attribute("href") != null } != null) "pointer" else if (canSelect(s.window, e) && s.window.painting.isOverText(s.x, s.y)) "text" else "default"
        if (c != cursor) { cursor = c; page.host.send(FromPage.Cursor(c)) }
    }

    // ---- Keys ----

    private var spacePressed: KiteElement? = null
    fun key(m: ToPage.Key) {
        lastModifiers = m.modifiers
        val w = keyWindow ?: return
        val target = w.focused?.takeIf { it.isConnected } ?: w.document.body ?: w.document.documentElement ?: return
        val location = when { m.code.startsWith("Numpad") -> 3; m.code.endsWith("Left") && !m.code.startsWith("Arrow") && !m.code.startsWith("Bracket") -> 1; m.code.endsWith("Right") && !m.code.startsWith("Arrow") && !m.code.startsWith("Bracket") -> 2; else -> 0 }
        fun event(name: String, code: Int): Boolean = !w.hears(name) || w.mouse(target, "KeyboardEvent", name, "{\"bubbles\":true,\"cancelable\":true,\"composed\":true,\"key\":${json(m.key)},\"code\":${json(m.code)},\"keyCode\":$code,\"which\":$code,\"charCode\":${if (name == "keypress") code else 0},\"location\":$location,\"repeat\":${m.isRepeat},${modifiers(m.modifiers)}}", null)
        if (!m.isDown) {
            val free = event("keyup", m.keyCode)
            val s = spacePressed; spacePressed = null
            if (free && s != null && s === w.focused && m.key == " ") { w.styles.states.press(null); click(w, s, null, 0.0, 0.0) }
            return
        }
        if (m.key !in setOf("Shift", "Control", "Alt", "Meta", "Escape")) touchedAt = page.now()
        if (!event("keydown", m.keyCode)) return
        val hasCommand = m.modifiers and (2 or 8) != 0
        if (m.text.isNotEmpty() && !hasCommand || m.key == "Enter") { val c = if (m.key == "Enter") 13 else m.text[0].code; if (!event("keypress", c)) return }
        w.styles.states.showsFocus = true
        if (m.modifiers and 4 != 0 && m.modifiers and (2 or 8) == 0 && m.key.length == 1 && accessKey(w, m.key)) return
        val e = w.focused?.takeIf { it.isConnected }
        if (m.key == "Tab" && !hasCommand && m.modifiers and 4 == 0) { step(w, m.modifiers and 1 == 0); return }
        if (e != null) { if (page.editor.key(w, e, m)) return; if (control(w, e, m)) return }
        else if (page.editor.key(w, null, m)) return
        if (m.key == "Escape") { closeTop(); return }
        scrollKey(w, e, m)
    }
    /** Alt with a letter goes to the element whose `accesskey` it is. */
    private fun accessKey(w: Window, key: String): Boolean {
        val all = ArrayList<KiteElement>()
        forEachShadowIncluding(w.document) { if (it is KiteElement && it.attribute("accesskey")?.split(' ', '\t', '\n')?.any { k -> k.equals(key, ignoreCase = true) } == true) all.add(it) }
        val e = all.firstOrNull { !isDisabled(it) && !w.layers.isInert(it) } ?: return false
        if (e.isHtml("option")) { val s = around(e) { it.isHtml("select") } ?: return false; w.focus(s); if (s.attribute("multiple") != null) { e.more.checked = !isSelected(e, s); e.ownerDocument.changed() } else { if (isSelected(e, s)) return true; select(s, e); showAgain(s) }; w.fire(s, "input", bubbles = true); w.fire(s, "change", bubbles = true); return true }
        w.focus(e); if (field(e) == null && !e.isHtml("select")) click(w, e, null, 0.0, 0.0) else w.geometry.reveal(e, "needed", "needed")
        return true
    }
    /** Keys on buttons, links, boxes to check and lists. True when it did something. */
    private fun control(w: Window, e: KiteElement, m: ToPage.Key): Boolean {
        val type = if (e.isHtml("input")) typeOfInput(e) else ""
        val isButton = e.isHtml("button") || e.isHtml("summary") || type in setOf("button", "submit", "reset", "image", "color", "file")
        when (m.key) {
            "Enter" -> {
                if (isButton || e.localName == "a" && e.attribute("href") != null) { click(w, e, null, 0.0, 0.0); return true }
                if (e.isHtml("select")) { open(w, e); return true }
                if (e.isHtml("input")) { page.editor.submitImplicitly(w, e); return true }
            }
            " " -> {
                if (isButton || type == "checkbox" || type == "radio") { spacePressed = e; w.styles.states.press(e); return true }
                if (e.isHtml("select")) { open(w, e); return true }
            }
            "ArrowDown", "ArrowUp", "ArrowLeft", "ArrowRight", "Home", "End" -> {
                val by = if (m.key == "ArrowDown" || m.key == "ArrowRight") 1 else -1
                if (type == "radio") {
                    val all = radioGroup(e).filter { !isDisabled(it) }.ifEmpty { return false }
                    val next = all[(all.indexOf(e) + by).mod(all.size)]
                    w.focus(next); click(w, next, null, 0.0, 0.0); return true
                }
                if (type == "range" || type == "number") {
                    if (type == "number" && (m.key == "ArrowLeft" || m.key == "ArrowRight" || m.key == "Home" || m.key == "End")) return false
                    if (e.attribute("readonly") != null) return true
                    val lo = e.attribute("min")?.toDoubleOrNull() ?: if (type == "range") 0.0 else -Double.MAX_VALUE; val hi = e.attribute("max")?.toDoubleOrNull() ?: if (type == "range") 100.0 else Double.MAX_VALUE
                    val step = e.attribute("step")?.toDoubleOrNull()?.takeIf { it > 0 } ?: if (e.attribute("step") == "any" && type == "range") (hi - lo) / 100 else 1.0
                    val up = if (m.key == "ArrowUp" || m.key == "ArrowRight") 1 else -1
                    val v = when (m.key) { "Home" -> lo; "End" -> hi; else -> ((valueOf(e).toDoubleOrNull() ?: 0.0) + up * step).coerceIn(lo, max(lo, hi)) }
                    val old = valueOf(e); setValue(e, numberText(v)); e.more.isEdited = true
                    if (valueOf(e) != old) { w.fire(e, "input", bubbles = true); w.fire(e, "change", bubbles = true) }
                    return true
                }
                if (e.isHtml("select")) {
                    val all = optionsOf(e).filter { !isDisabled(it) }.ifEmpty { return true }
                    val at = all.indexOfFirst { isSelected(it, e) }
                    val n = when (m.key) { "Home" -> 0; "End" -> all.size - 1; else -> (at + by).coerceIn(0, all.size - 1) }
                    if (n != at) { select(e, all[n]); showAgain(e); w.fire(e, "input", bubbles = true); w.fire(e, "change", bubbles = true) }
                    return true
                }
            }
        }
        return false
    }
    /** Closes the dialog or the popover on top, in the window with the keys first. False when there was none. */
    fun closeTop(): Boolean { var w: Window? = keyWindow; while (w != null) { if (w.layers.closeTop()) return true; w = w.parent }; return page.windows.toList().any { !it.isClosed && it.layers.closeTop() } }
    private fun scrollKey(w: Window, e: KiteElement?, m: ToPage.Key) {
        if (m.modifiers and (4 or 8) != 0) return
        val h = w.size.second
        var dx = 0.0; var dy = 0.0
        when (m.key) { "ArrowDown" -> dy = 40.0; "ArrowUp" -> dy = -40.0; "ArrowLeft" -> dx = -40.0; "ArrowRight" -> dx = 40.0; "PageDown" -> dy = h * 0.875; "PageUp" -> dy = -h * 0.875; " " -> dy = if (m.modifiers and 1 != 0) -h * 0.875 else h * 0.875; "Home" -> dy = -1e8; "End" -> dy = 1e8; else -> return }
        val l = w.geometry.ready()
        val chain: List<KiteElement?> = (if (e == null) emptyList() else listOf(e) + l.scrollers(e)) + null
        for (s in chain) { val (x, y) = l.scrolled(s); if (s != null && l.boxOf(s) == null) continue; w.geometry.scroll(s, x + dx, y + dy, "auto", sign(dx).toInt(), sign(dy).toInt()); if (w.geometry.isGliding(s) || l.scrolled(s) != x to y) return }
        val up = w.parent ?: return
        scrollKey(up, w.frame, m)
    }

    /** The elements that Tab reaches, in its order. Each shadow tree, slot and open popover is a list of its own at the place of its owner. */
    private fun tabOrder(w: Window): List<KiteElement> {
        val tree = w.styles.ready(); val l = w.geometry.ready()
        class Stop(val index: Int, val e: KiteElement, val isField: Boolean, val inside: List<KiteElement>?)
        fun index(e: KiteElement) = parseInteger(e.attribute("tabindex"))?.toInt()
        /** The stops among [starts] and below, as far as the list goes. */
        fun scope(starts: List<KiteElement>, owner: KiteElement?): List<Stop> {
            val out = ArrayList<Stop>(); val stack = ArrayList<KiteElement>(); stack.addAll(starts.asReversed())
            while (stack.isNotEmpty()) {
                val e = stack.removeAt(stack.size - 1)
                val s = tree.style(e) ?: continue
                if (s.word(P.DISPLAY) == "none" || e.isHtml && e.attribute("inert") != null) continue
                if (w.layers.isOpenPopover(e) && w.layers.invokerOf(e) != null && e !== owner) continue
                val i = index(e)
                val isField = w.canHoldFocus(e) && (l.hasBox(e) || e.localName == "a" || e.localName == "area") && !(e.isHtml("input") && typeOfInput(e) == "radio" && radioGroup(e).let { g -> g.any { isChecked(it) } && !isChecked(e) })
                fun elements(n: List<KiteNode>) = n.filterIsInstance<KiteElement>()
                if (e.shadowRoot != null) { out.add(Stop(i ?: 0, e, isField, elements(tree.flatChildren(e)))); continue }
                if (e.isHtml("slot") && e.root is KiteShadowRoot && e !== owner) { out.add(Stop(i ?: 0, e, false, elements(tree.flatChildren(e)))); continue }
                if (isField) out.add(Stop(i ?: 0, e, true, null))
                stack.addAll(elements(tree.flatChildren(e)).asReversed())
            }
            return out.withIndex().sortedWith(compareBy({ if (it.value.index > 0) it.value.index else Int.MAX_VALUE }, { it.index })).map { it.value }
        }
        val order = ArrayList<KiteElement>(); val rest = ArrayList<Stop>()
        rest.addAll(scope(listOfNotNull(w.document.documentElement), null).asReversed())
        val seen = HashSet<KiteElement>()
        while (rest.isNotEmpty()) {
            val s = rest.removeAt(rest.size - 1)
            if (s.index < 0) continue
            if (s.isField) order.add(s.e)
            w.layers.openedBy(s.e)?.takeIf { seen.add(it) }?.let { rest.addAll(scope(listOf(it), it).asReversed()) }
            s.inside?.let { rest.addAll(scope(it, s.e).asReversed()) }
        }
        return order
    }
    /** Goes to the next field, or out of the page after the last. */
    private fun step(w: Window, forward: Boolean) {
        val order = tabOrder(w)
        val from = w.focused?.takeIf { it.isConnected } ?: w.layers.start?.takeIf { it.isConnected }
        val at = order.indexOf(from)
        // From an element that Tab does not reach, it goes on from its place in the page.
        val n = if (at >= 0) at + (if (forward) 1 else -1) else if (from == null) (if (forward) 0 else order.size - 1) else {
            val place = TreePoint(from, 0)
            fun isAfter(e: KiteElement) = e.root === from.root && TreePoint(e, 0) > place
            if (forward) order.indexOfFirst(::isAfter).let { if (it < 0) order.size else it } else order.indexOfLast { it.root === from.root && !isAfter(it) }
        }
        val next = order.getOrNull(n)
        if (next == null) {
            val up = w.parent
            if (up != null) { w.focus(null); step(up, forward); return }
            w.focus(null); page.host.send(FromPage.LeaveFocus(forward)); return
        }
        w.focus(next)
        if (w.focused !== next) return
        w.geometry.reveal(next, "nearest", "nearest")
        field(next)?.let { f -> if (f.isHtml("input")) page.editor.choose(w, f, 0, valueOf(f).length) }
        w.children.firstOrNull { it.frame === next && !it.isClosed }?.let { inner -> inner.focus(null); step(inner, forward) }
    }

    companion object {
        private val POPUPS = setOf("date", "time", "month", "week", "datetime-local", "color", "file")
        /** The field for text at or around [e]. */
        fun field(e: KiteElement): KiteElement? = e.takeIf { it.isHtml("textarea") || it.isHtml("input") && typeOfInput(it) in FIELDS }?.takeIf { !isDisabled(it) }
        private val FIELDS = setOf("text", "search", "tel", "url", "password", "email", "number")
        /** The element that a person can edit and that holds [e]. */
        fun editable(e: KiteElement): KiteElement? {
            if (!isEditable(e)) return null
            var x = e; while (true) { val p = x.parentElement ?: return x; if (!isEditable(p)) return x; x = p }
        }
        fun shownText(c: KiteElement): String = if (c.isHtml("input") && typeOfInput(c) == "password") "\u2022".repeat(valueOf(c).length) else valueOf(c)
    }
}

/** Fires an event of a pointer or a key. False when a listener said no. */
internal fun Window.mouse(e: KiteNode, kind: String, name: String, init: String, related: KiteElement?): Boolean = realm < 0 || call("pointed", e, kind, name, ScriptJson(init), related) != false

internal fun Behaviours.input() {
    on<KiteElement>("Element.setPointerCapture") { e, c -> page.input.setCapture(e, c.int(0)); Undefined }
    on<KiteElement>("Element.releasePointerCapture") { e, c -> page.input.releaseCapture(e, c.int(0)); Undefined }
    on<KiteElement>("Element.hasPointerCapture") { e, c -> page.input.hasCapture(e, c.int(0)) }
}
