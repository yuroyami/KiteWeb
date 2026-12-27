@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.layout.*
import io.github.yuroyami.kiteweb.protocol.*
import io.github.yuroyami.kiteweb.script.*
import kotlin.math.*

/** Writes into fields and into elements with `contenteditable`, moves the caret, and tells the keyboard what it needs. */
internal class Editor(private val page: Page) {
    private class Before(val value: String, val start: Int, val end: Int)
    private class History { val back = ArrayList<Before>(); val forth = ArrayList<Before>(); var lastKind = "" }
    private val histories = HashMap<KiteElement, History>()
    /** The end of the selection that moves with the Shift key, for fields. */
    private var isBackward = false
    /** Where the text of an input method stands that is not final yet. */
    private var composing: IntRange? = null
    private var composingNode: KiteText? = null
    private var isComposing = false
    /** Where the caret wants to be when it goes up and down. */
    private var wishX: Double? = null

    private fun isLocked(e: KiteElement) = e.attribute("readonly") != null || isDisabled(e)

    fun choose(w: Window, e: KiteElement, from: Int, to: Int, backward: Boolean = false) {
        val s = e.more; val l = valueOf(e).length
        val a = from.coerceIn(0, l); val b = to.coerceIn(a, l)
        isBackward = backward
        if (s.selectionStart == a && s.selectionEnd == b) { w.document.changed(); return }
        s.selectionStart = a; s.selectionEnd = b
        w.document.changed()
        page.loop.post { if (!w.isClosed) { if (a != b && e.isConnected) w.fire(e, "select", bubbles = true); w.fire(w.document, "selectionchange") } }
    }
    private fun range(e: KiteElement): Pair<Int, Int> { val l = valueOf(e).length; val s = e.more; val a = s.selectionStart.coerceIn(0, l); return a to s.selectionEnd.coerceIn(a, l) }

    private fun input(w: Window, e: KiteElement, name: String, kind: String, data: String?): Boolean =
        !w.hears(name) || w.mouse(e, "InputEvent", name, "{\"bubbles\":true,\"cancelable\":${name == "beforeinput" && kind != "insertCompositionText"},\"composed\":true,\"inputType\":${json(kind)},\"data\":${data?.let { json(it) } ?: "null"},\"isComposing\":$isComposing}", null)

    // ---- Fields ----

    /** Puts [text] in the place of a part of a field. */
    private fun replace(w: Window, e: KiteElement, from: Int, to: Int, text: String, kind: String): Boolean {
        if (isLocked(e)) return false
        var t = if (e.isHtml("input")) text.filter { it != '\n' && it != '\r' } else text.replace("\r\n", "\n").replace('\r', '\n')
        if (typeOfInput(e) == "number" && e.isHtml("input")) t = t.filter { it.isDigit() || it in "+-.eE" }
        val v = e.more.value ?: valueOf(e)
        parseInteger(e.attribute("maxlength"))?.takeIf { it >= 0 }?.let { m -> val room = (m - (v.length - (to - from))).coerceAtLeast(0).toInt(); if (t.length > room) t = t.take(room).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it } }
        if (t.isEmpty() && from == to && text.isNotEmpty()) return false
        if (!input(w, e, "beforeinput", kind, t.ifEmpty { null })) return false
        if (!e.isConnected) return false
        val now = e.more.value ?: valueOf(e)
        val a = from.coerceIn(0, now.length); val b = to.coerceIn(a, now.length)
        val h = histories.getOrPut(e) { History() }
        // Letters that follow each other are one step back.
        if (kind != "insertText" && kind != "insertCompositionText" || h.lastKind != kind || t.any { it.isWhitespace() }) { h.back.add(Before(now, a, b)); if (h.back.size > 200) h.back.removeAt(0) }
        h.lastKind = kind; h.forth.clear()
        put(e, now.substring(0, a) + t + now.substring(b), a + t.length, a + t.length)
        input(w, e, "input", kind, t.ifEmpty { null })
        return true
    }
    private fun put(e: KiteElement, value: String, from: Int, to: Int) {
        val s = e.more
        // A number that is not finished yet stays as it was typed.
        s.value = value; s.isEdited = true; s.selectionStart = from; s.selectionEnd = to
        isBackward = false; wishX = null
        e.ownerDocument.changed(); showAgain(e)
    }
    private fun undo(w: Window, e: KiteElement, again: Boolean) {
        val h = histories[e] ?: return
        val from = if (again) h.forth else h.back; val into = if (again) h.back else h.forth
        val b = from.removeLastOrNull() ?: return
        val kind = if (again) "historyRedo" else "historyUndo"
        if (!input(w, e, "beforeinput", kind, null)) { from.add(b); return }
        val (s, t) = range(e); into.add(Before(valueOf(e), s, t)); h.lastKind = ""
        put(e, b.value, b.start, b.end); input(w, e, "input", kind, null)
    }
    /** The field got the focus or lost it. */
    fun focusMoved(w: Window, old: KiteElement?, new: KiteElement?) {
        composing = null; isComposing = false; composingNode = null
        if (old != null && Input.field(old) != null) tellChange(w, old)
        if (new != null && Input.field(new) != null) new.more.valueBefore = valueOf(new)
    }
    fun tellChange(w: Window, e: KiteElement) { val b = e.more.valueBefore ?: return; val v = valueOf(e); e.more.valueBefore = v; if (b != v && e.more.isEdited && e.isConnected) w.fire(e, "change", bubbles = true) }
    fun submitImplicitly(w: Window, e: KiteElement) {
        if (e.isHtml("input")) tellChange(w, e)
        val f = formOf(e) ?: return
        val all = f.ownerDocument.documentElement?.let { r -> val out = ArrayList<KiteElement>(); forEachInclusive(r) { n -> if (n is KiteElement && n.isHtml && formOf(n) === f) out.add(n) }; out } ?: return
        val button = all.firstOrNull { it.isHtml("button") && (it.attribute("type")?.lowercaseAscii() ?: "submit") !in setOf("button", "reset") || it.isHtml("input") && typeOfInput(it) in setOf("submit", "image") }
        if (button != null) { if (!isDisabled(button)) page.input.click(w, button, null, 0.0, 0.0); return }
        if (all.count { it.isHtml("input") && typeOfInput(it) in BLOCKING } <= 1) w.submit(f, null)
    }

    // ---- Text of an input method ----

    fun text(m: ToPage.Text) {
        val w = page.input.keyWindow ?: return
        val e = w.focused?.takeIf { it.isConnected } ?: return
        val field = Input.field(e)
        if (field == null && Input.editable(e) == null) return
        fun event(name: String) { if (w.hears(name)) w.mouse(e, "CompositionEvent", name, "{\"bubbles\":true,\"cancelable\":true,\"composed\":true,\"data\":${json(if (name == "compositionstart") "" else m.text)}}", null) }
        if (m.isComposing && !isComposing) { isComposing = true; event("compositionstart") }
        if (isComposing) event("compositionupdate")
        val kind = if (isComposing) "insertCompositionText" else "insertText"
        if (field != null) {
            val (a, b) = range(field); val r = composing
            val from = if (r != null) r.first else a; val to = if (r != null) r.last else b
            if (m.text.isNotEmpty() || from != to) replace(w, field, from, to, m.text, if (m.text.isEmpty() && !isComposing) "deleteContentBackward" else kind)
            composing = if (m.isComposing) from..range(field).second else null
            if (m.isComposing && m.start >= 0) choose(w, field, from + m.start, from + max(m.start, m.end))
        } else {
            val r = composing; val n = composingNode
            if (r != null && n != null && n.isConnected && r.last <= n.data.length) w.selection.set(TreePoint(n, r.first), TreePoint(n, r.last))
            type(w, e, m.text, kind)
            val at = w.selection.shown?.end; val t = at?.node as? KiteText
            if (m.isComposing && t != null) { composingNode = t; composing = (at.offset - m.text.length).coerceAtLeast(0)..at.offset } else { composing = null; composingNode = null }
        }
        if (!m.isComposing && isComposing) { isComposing = false; event("compositionend") }
    }

    // ---- Commands ----

    fun edit(m: ToPage.Edit) {
        if (m.command == "repaint") { page.painter.again(); page.slots.repeat(); page.reading.again(); page.saidTag = false; return }
        val w = page.input.keyWindow ?: return
        when (m.command) {
            "pick" -> { val id = m.text.substringBefore(' ').toIntOrNull() ?: return; page.input.picked(id, m.text.substringAfter(' ', "").takeIf { ' ' in m.text }); return }
            "copy", "cut" -> copy(w, m.command == "cut")
            "paste" -> paste(w, m.text)
            "undo", "redo" -> w.focused?.let { Input.field(it) }?.let { undo(w, it, m.command == "redo") }
            "delete" -> delete(w, w.focused, "deleteContentBackward")
            "selectAll" -> selectAll(w)
            "leaveFullscreen" -> for (v in page.windows.toList()) if (!v.isClosed) if (v.layers.full != null) { v.layers.leaveFull(-1, all = true); break }
            // Numbers around the caret, from the keyboard: how much to delete before and after it.
            "around" -> { val f = w.focused?.let { Input.field(it) } ?: return; val (b, a) = m.text.split(' ').map { it.toIntOrNull() ?: 0 }; val (s, e) = range(f); val l = valueOf(f).length; if (a > 0 && e < l) replace(w, f, e, min(l, e + a), "", "deleteContentForward"); if (b > 0 && s > 0) replace(w, f, max(0, s - b), s, "", "deleteContentBackward") }
            "select" -> { val f = w.focused?.let { Input.field(it) } ?: return; val (a, b) = m.text.split(' ').map { it.toIntOrNull() ?: 0 }; choose(w, f, min(a, b), max(a, b)) }
            // The handles of a selection: which one, and where it is now.
            "handle" -> { val n = m.text.split(' ').map { it.toDoubleOrNull() ?: return }; handle(w, n[0] == 0.0, n[1], n[2]) }
        }
    }
    private fun handle(w: Window, isStart: Boolean, x: Double, y: Double) {
        val places = TextPlaces(w.geometry.ready())
        val f = w.focused?.let { Input.field(it) }
        if (f != null) { val at = places.at(f, x, y)?.offset ?: return; val (a, b) = range(f); if (a == b) choose(w, f, at, at) else if (isStart) choose(w, f, min(at, TextPlaces.previous(valueOf(f), b)), b) else choose(w, f, a, max(at, TextPlaces.next(valueOf(f), a))); return }
        val s = w.selection.shown ?: return
        val h = w.painting.element(x, y) ?: return
        var e: KiteElement? = h; var p: TextPlace? = null
        while (e != null && p == null) { p = places.at(e, x, y); e = w.styles.tree.flatParent(e) }
        val at = TreePoint(p?.text ?: return, p.offset)
        if (at.node.root !== w.document) return
        if (isStart) { if (at < s.end) w.selection.set(at, s.end) } else if (s.start < at) w.selection.set(s.start, at)
    }
    fun selectAll(w: Window) {
        val e = w.focused; val f = e?.let { Input.field(it) }
        if (f != null) { choose(w, f, 0, valueOf(f).length); return }
        val r = e?.let { Input.editable(it) } ?: w.document.body ?: w.document.documentElement ?: return
        if (w.hears("selectstart") && !w.fire(r, "selectstart", bubbles = true, cancelable = true)) return
        w.selection.set(TreePoint(r, 0), TreePoint(r, r.children.count()))
    }
    private fun chosen(w: Window): String { val f = w.focused?.let { Input.field(it) }; if (f != null) { val (a, b) = range(f); return if (typeOfInput(f) == "password" && f.isHtml("input")) "" else valueOf(f).substring(a, b) }; return w.selection.shown?.let { if (it.isCollapsed) "" else plain(w, it) } ?: "" }
    /** The text of a range with line breaks between its blocks. */
    fun plain(w: Window, r: KiteRange): String {
        val out = StringBuilder(); var last: KiteElement? = null
        forEachInclusive(r.commonAncestor) { n ->
            if (n is KiteText) {
                val s = part(n, r)
                if (s != null) {
                    val b = block(w, n)
                    if (last != null && b !== last && out.isNotEmpty() && !out.endsWith("\n")) out.append('\n')
                    val t = n.data.substring(s.first, s.last)
                    val keeps = n.parentElement?.let { w.styles.tree.shown(it) }?.word(P.WHITE_SPACE_COLLAPSE).let { it != null && it != "collapse" }
                    val hidden = n.parentElement?.let { w.styles.tree.shown(it) }?.let { it.word(P.DISPLAY) == "none" || it.word(P.VISIBILITY) != "visible" || it.word(P.USER_SELECT) == "none" } ?: true || n.parentElement?.let { w.layers.isInert(it) } == true
                    if (!hidden) { val c = if (keeps) t else t.replace(Regex("[ \\t\\n\\r]+"), " ").let { if (out.isEmpty() || out.last().isWhitespace()) it.trimStart() else it }; if (c.isNotEmpty()) { out.append(c); last = b } }
                }
            } else if (n is KiteElement && n.isHtml("br") && out.isNotEmpty()) out.append('\n')
        }
        return out.toString()
    }
    /** What of [t] is in the range, or null. */
    fun part(t: KiteText, r: KiteRange): IntRange? {
        val a = if (r.start.node === t) r.start.offset else if (TreePoint(t, 0) < r.start) return null else 0
        val b = if (r.end.node === t) r.end.offset else if (r.end < TreePoint(t, t.data.length)) return null else t.data.length
        return if (a < b) a..b else null
    }
    fun copy(w: Window, cuts: Boolean) {
        val target = w.focused?.takeIf { it.isConnected } ?: w.selection.shown?.start?.node?.let { it as? KiteElement ?: it.parentElement } ?: w.document.body ?: return
        val own = w.call("clipboard", target, if (cuts) "cut" else "copy", null) as? String
        if (own != null) { val (t, h) = jsonList(own); page.host.send(FromPage.Clipboard(t, h)); return }
        val text = chosen(w)
        if (text.isEmpty()) return
        page.host.send(FromPage.Clipboard(text, ""))
        if (cuts) delete(w, w.focused, "deleteByCut")
    }
    private fun paste(w: Window, text: String) {
        val e = w.focused?.takeIf { it.isConnected } ?: w.document.body ?: return
        if (w.call("clipboard", e, "paste", text) == false) return
        val f = Input.field(e)
        if (f != null) { val (a, b) = range(f); replace(w, f, a, b, text, "insertFromPaste") } else if (Input.editable(e) != null) type(w, e, text, "insertFromPaste")
    }

    // ---- Keys ----

    /** Keys for text. True when it did something. */
    fun key(w: Window, e: KiteElement?, m: ToPage.Key): Boolean {
        val hasCommand = m.modifiers and (2 or 8) != 0 && m.modifiers and 4 == 0
        val field = e?.let { Input.field(it) }; val area = if (field == null) e?.let { Input.editable(it) } else null
        val isShift = m.modifiers and 1 != 0
        if (hasCommand) when (m.key.lowercase()) {
            "a" -> { selectAll(w); return true }
            "c" -> { copy(w, false); return true }
            "x" -> { if (field != null || area != null) copy(w, true); return true }
            // The view answers with the text of the clipboard.
            "v" -> { if (field != null || area != null) page.host.send(FromPage.WantPaste()); return true }
            "z" -> { if (field != null) undo(w, field, isShift); return true }
            "y" -> { if (field != null) undo(w, field, true); return true }
        }
        if (e == null || field == null && area == null) return false
        val byWord = m.modifiers and (2 or 4) != 0
        when (m.key) {
            "Backspace" -> { delete(w, e, if (byWord) "deleteWordBackward" else "deleteContentBackward"); return true }
            "Delete" -> { delete(w, e, if (byWord) "deleteWordForward" else "deleteContentForward"); return true }
            "Enter" -> {
                if (field?.isHtml("textarea") == true) { val (a, b) = range(field); replace(w, field, a, b, "\n", "insertLineBreak"); return true }
                if (area != null) { breakLine(w, e, isShift); return true }
                return false
            }
            "ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown", "Home", "End" -> { if (field?.isHtml("input") == true && typeOfInput(field) == "number" && m.key in setOf("ArrowUp", "ArrowDown")) return false; return if (field != null) moveIn(w, field, m.key, isShift, byWord) else moveOver(w, area!!, m.key, isShift, byWord) }
        }
        if (m.text.isNotEmpty() && !hasCommand && m.text[0] >= ' ' && m.text[0] != '\u007F') {
            if (field != null) { val (a, b) = range(field); replace(w, field, a, b, m.text, "insertText") } else type(w, e, m.text, "insertText")
            return true
        }
        return false
    }
    private fun wordEnd(t: String, at: Int): Int { var i = at; while (i < t.length && !t[i].isLetterOrDigit()) i++; while (i < t.length && (t[i].isLetterOrDigit() || t[i] == '\'')) i++; return i }
    private fun wordStart(t: String, at: Int): Int { var i = at; while (i > 0 && !t[i - 1].isLetterOrDigit()) i--; while (i > 0 && (t[i - 1].isLetterOrDigit() || t[i - 1] == '\'')) i--; return i }

    private fun moveIn(w: Window, e: KiteElement, key: String, extends: Boolean, byWord: Boolean): Boolean {
        val v = valueOf(e); val (a, b) = range(e)
        val at = if (isBackward) a else b; val other = if (isBackward) b else a
        val rtl = w.styles.tree.shown(e)?.word(P.DIRECTION) == "rtl"
        val back = key == (if (rtl) "ArrowRight" else "ArrowLeft"); val forth = key == (if (rtl) "ArrowLeft" else "ArrowRight")
        var wish: Double? = null
        val to = when {
            back -> if (a != b && !extends) a else if (byWord) wordStart(v, at) else TextPlaces.previous(v, at)
            forth -> if (a != b && !extends) b else if (byWord) wordEnd(v, at) else TextPlaces.next(v, at)
            key == "Home" -> if (byWord) 0 else v.lastIndexOf('\n', at - 1).let { if (at == 0) 0 else it + 1 }
            key == "End" -> if (byWord) v.length else v.indexOf('\n', at).let { if (it < 0) v.length else it }
            e.isHtml("input") -> if (key == "ArrowUp") 0 else v.length
            else -> {
                val p = TextPlaces(w.geometry.ready()); val c = p.caret(e, at) ?: return true
                val x = wishX ?: c.x; wish = x
                val y = if (key == "ArrowUp") c.y - c.height / 2 else c.bottom + c.height / 2
                val area = p.rects(e, 0, v.length)
                if (key == "ArrowUp" && area.none { it.y < c.y - 1 }) 0 else if (key == "ArrowDown" && area.none { it.bottom > c.bottom + 1 } && !v.endsWith("\n")) v.length else p.at(e, x, y)?.offset ?: at
            }
        }
        if (extends) choose(w, e, min(to, other), max(to, other), to < other) else choose(w, e, to, to)
        wishX = wish
        return true
    }
    private fun delete(w: Window, e: KiteElement?, kind: String) {
        val f = e?.let { Input.field(it) }
        if (f != null) {
            val v = valueOf(f); var (a, b) = range(f)
            if (a == b) when (kind) {
                "deleteContentBackward" -> a = if (a > 0) (if (v[a - 1].isLowSurrogate() || a < 2 || !isMark(v, a)) TextPlaces.previous(v, a) else a - 1) else 0
                "deleteContentForward" -> b = TextPlaces.next(v, b)
                "deleteWordBackward" -> a = wordStart(v, a)
                "deleteWordForward" -> b = wordEnd(v, b)
            }
            if (a != b) replace(w, f, a, b, "", kind)
            return
        }
        val area = e?.let { Input.editable(it) } ?: return
        val s = w.selection.shown ?: return
        if (!input(w, e, "beforeinput", kind, null)) return
        if (s.isCollapsed) {
            val at = s.start
            val to = near(area, at, "Backward" in kind, "Word" in kind)
            if (to == null) return
            if ("Backward" in kind) w.selection.set(to, at) else w.selection.set(at, to)
        }
        erase(w, area); input(w, e, "input", kind, null)
    }
    private fun isMark(v: String, at: Int): Boolean = v[at - 1] in '\u0300'..'\u036F'

    // ---- Elements that can be edited ----

    /** The block that holds [n]. */
    fun block(w: Window, n: KiteNode): KiteElement? {
        var e = n as? KiteElement ?: n.parentElement
        while (e != null) { val d = w.styles.tree.style(e)?.word(P.DISPLAY) ?: "block"; if (!d.startsWith("inline") && d != "contents" && !d.startsWith("ruby")) return e; e = e.parentElement }
        return null
    }
    private fun texts(area: KiteElement): List<KiteText> { val out = ArrayList<KiteText>(); forEachInclusive(area) { if (it is KiteText && it.parentElement?.let { p -> p.isHtml("script") || p.isHtml("style") } != true) out.add(it) }; return out }
    /** The next place before or after [at] in [area]. */
    private fun near(area: KiteElement, at: TreePoint, back: Boolean, byWord: Boolean): TreePoint? {
        val all = texts(area).filter { it.data.isNotBlank() || it === at.node || !collapses(it) || it.data.isNotEmpty() && isInside(it) }
        val t = at.node as? KiteText
        if (t != null) {
            val o = if (back) (if (byWord) wordStart(t.data, at.offset) else TextPlaces.previous(t.data, at.offset)) else if (byWord) wordEnd(t.data, at.offset) else TextPlaces.next(t.data, at.offset)
            // Spaces that the page shows as one are one step.
            if (o != at.offset) { var p = o; if (!byWord && t.data[minOf(p, at.offset)].isWhitespace()) while (if (back) p > 0 && t.data[p - 1].isWhitespace() else p < t.data.length && t.data[p].isWhitespace()) { if (!collapses(t)) break; if (back) p-- else p++ }; return TreePoint(t, p) }
        }
        val next = if (back) all.lastOrNull { it !== t && TreePoint(it, it.data.length).let { p -> !(at < p) } } else all.firstOrNull { it !== t && !(TreePoint(it, 0) < at) }
        return next?.let { n ->
            val sameBlock = t != null && page.windows.firstOrNull { it.document === n.ownerDocument }?.let { block(it, n) === block(it, t) } == true
            val e = if (back) n.data.length else 0
            if (!sameBlock) TreePoint(n, e) else TreePoint(n, if (back) TextPlaces.previous(n.data, e) else TextPlaces.next(n.data, e))
        }
    }
    /** Takes the selection away, and joins what is left of two blocks. */
    private fun erase(w: Window, area: KiteElement) {
        val r = w.selection.shown ?: return
        if (r.isCollapsed) return
        val a = block(w, r.start.node); val b = block(w, r.end.node)
        r.deleteContents()
        if (a != null && b != null && a !== b && a.isConnected && b.isConnected && area.contains(a) && area.contains(b) && !b.contains(a) && !a.contains(b)) {
            // A lone line break only kept an empty block open.
            fun isOpen(x: KiteElement) = x.children.singleOrNull()?.let { it is KiteElement && it.isHtml("br") } == true
            if (isOpen(a)) a.children.first().remove()
            val n = a.children.count()
            for (c in b.children.toList()) if (n > 0 && isOpen(b)) c.remove() else a.appendChild(c)
            var x: KiteElement? = b
            while (x != null && x !== area && x.children.none()) { val p = x.parentElement; x.remove(); x = p }
            if (r.start.node !is KiteText) w.selection.set(TreePoint(a, n), TreePoint(a, n))
        }
        val s = w.selection.shown?.start ?: return
        w.selection.set(s, s)
        // A block without content keeps its height.
        val c = block(w, s.node)
        if (c != null && c !== area && c.textContent.isNullOrEmpty() && c.querySelectorAll("img,br").isEmpty()) c.appendChild(c.ownerDocument.createElement("br"))
    }
    private fun type(w: Window, e: KiteElement, text: String, kind: String) {
        val area = Input.editable(e) ?: return
        if (!input(w, e, "beforeinput", kind, text)) return
        if (w.selection.shown?.let { area.contains(it.start.node) } != true) w.selection.set(TreePoint(area, area.children.count()), TreePoint(area, area.children.count()))
        erase(w, area)
        for ((i, line) in text.replace("\r\n", "\n").split('\n').withIndex()) { if (i > 0) split(w, area); if (line.isNotEmpty()) insert(w, line) }
        input(w, e, "input", kind, text)
    }
    private fun insert(w: Window, text: String) {
        val at = w.selection.shown?.start ?: return
        val n = at.node
        if (n is KiteText) {
            // A space at an edge would be lost.
            var t = text; val keeps = n.parentElement?.let { w.styles.tree.style(it) }?.word(P.WHITE_SPACE_COLLAPSE) != "collapse"
            if (!keeps && t == " " && (at.offset == n.data.length || at.offset == 0 || n.data[at.offset - 1] == ' ')) t = "\u00A0"
            else if (!keeps && at.offset > 0 && n.data[at.offset - 1] == '\u00A0' && (at.offset < 2 || !n.data[at.offset - 2].isWhitespace()) && !t[0].isWhitespace()) {
                n.data = n.data.substring(0, at.offset - 1) + " " + t + n.data.substring(at.offset); w.selection.set(TreePoint(n, at.offset + t.length), TreePoint(n, at.offset + t.length)); return
            }
            n.data = n.data.substring(0, at.offset) + t + n.data.substring(at.offset)
            w.selection.set(TreePoint(n, at.offset + t.length), TreePoint(n, at.offset + t.length))
        } else {
            val t = n.ownerDocument.createText(if (text == " ") "\u00A0" else text)
            val before = n.children.elementAtOrNull(at.offset)
            n.insertBefore(t, before)
            (before as? KiteElement)?.let { if (it.isHtml("br") && it.nextSibling == null) it.remove() }
            w.selection.set(TreePoint(t, t.data.length), TreePoint(t, t.data.length))
        }
    }
    private fun breakLine(w: Window, e: KiteElement, isSoft: Boolean) {
        val area = Input.editable(e) ?: return
        val kind = if (isSoft) "insertLineBreak" else "insertParagraph"
        if (!input(w, e, "beforeinput", kind, null)) return
        if (w.selection.shown?.let { area.contains(it.start.node) } != true) return
        erase(w, area)
        if (isSoft || area.attribute("contenteditable")?.lowercaseAscii() == "plaintext-only") {
            val r = w.selection.shown ?: return
            val br = area.ownerDocument.createElement("br"); r.insertNode(br)
            val p = br.parent ?: return; if (generateSequence(br.nextSibling) { it.nextSibling }.none { it !is KiteText || it.data.isNotEmpty() }) p.appendChild(area.ownerDocument.createElement("br"))
            val i = p.children.indexOf(br) + 1; w.selection.set(TreePoint(p, i), TreePoint(p, i))
        } else split(w, area)
        input(w, e, "input", kind, null)
    }
    /** A new block after the caret, with what stood behind it. */
    private fun split(w: Window, area: KiteElement) {
        val r = w.selection.shown ?: return
        val d = area.ownerDocument
        var b = block(w, r.start.node)
        while (b != null && b !== area && b.localName in CELLS) b = b.parentElement
        if (b == null || b === area || !area.contains(b)) {
            // Text without a block around it gets one.
            var c: KiteNode = r.start.node; while (c.parent !== area && c.parent != null && c !== area) c = c.parent!!
            val div = d.createElement("div"); val at = r.start
            if (c === area) { area.appendChild(div); if (div.children.none()) div.appendChild(d.createElement("br")); w.selection.set(TreePoint(div, 0), TreePoint(div, 0)); return }
            val tail = KiteRangeTail(w, area, at)
            for (n in tail) div.appendChild(n)
            area.appendChild(div); if (div.children.none()) div.appendChild(d.createElement("br"))
            val first = div.firstText(); val p = if (first != null) TreePoint(first, 0) else TreePoint(div, 0); w.selection.set(p, p); return
        }
        val rest = w.rangeSet(d).create()
        rest.setStart(r.start.node, r.start.offset); rest.setEnd(b, b.children.count())
        val part = rest.extractContents(); rest.detach()
        val isHeading = b.localName.length == 2 && b.localName[0] == 'h' && b.localName[1].isDigit()
        val n = if (isHeading && part.textContent.isNullOrEmpty()) d.createElement("div") else b.cloneNode(false) as KiteElement
        n.removeAttribute("id")
        for (c in part.children.toList()) n.appendChild(c)
        if (n.textContent.isNullOrEmpty() && n.querySelectorAll("img,br").isEmpty()) { for (c in n.children.toList()) c.remove(); n.appendChild(d.createElement("br")) }
        if (b.textContent.isNullOrEmpty() && b.querySelectorAll("img,br").isEmpty()) b.appendChild(d.createElement("br"))
        b.parent!!.insertBefore(n, b.nextSibling)
        val p = n.firstText()?.let { TreePoint(it, 0) } ?: TreePoint(n, 0); w.selection.set(p, p)
    }
    private fun KiteElement.firstText(): KiteText? { var t: KiteText? = null; forEachInclusive(this) { if (t == null && it is KiteText) t = it }; return t }
    private fun KiteRangeTail(w: Window, area: KiteElement, at: TreePoint): List<KiteNode> {
        val r = w.rangeSet(area.ownerDocument).create()
        var c: KiteNode = at.node; while (c.parent !== area) c = c.parent!!
        // Up to the next block.
        var last = c; while (true) { val n = last.nextSibling ?: break; if (n is KiteElement && block(w, n) === n) break; last = n }
        r.setStart(at.node, at.offset); r.setEnd(area, area.children.indexOf(last) + 1)
        return r.extractContents().children.toList().also { r.detach() }
    }
    private fun moveOver(w: Window, area: KiteElement, key: String, extends: Boolean, byWord: Boolean): Boolean {
        val s = w.selection; val at = s.focus ?: return false; val anchor = s.anchor!!
        val r = s.shown!!
        var wish: Double? = null
        val to: TreePoint = when (key) {
            "ArrowLeft" -> if (!r.isCollapsed && !extends) r.start else near(area, at, true, byWord) ?: at
            "ArrowRight" -> if (!r.isCollapsed && !extends) r.end else near(area, at, false, byWord) ?: at
            else -> {
                val t = at.node as? KiteText ?: return false
                val p = TextPlaces(w.geometry.ready()); val c = p.caret(t, at.offset) ?: return false
                val all = w.geometry.ready().contentPlace(area) ?: return false
                val x = when (key) { "Home" -> all.x - 10; "End" -> all.right + 10; else -> (wishX ?: c.x).also { wish = it } }
                val y = when (key) { "ArrowUp" -> c.y - c.height / 2; "ArrowDown" -> c.bottom + c.height / 2; else -> c.y + c.height / 2 }
                p.at(area, x, y)?.let { TreePoint(it.text ?: return false, it.offset) } ?: at
            }
        }
        s.set(if (extends) anchor else to, to); wishX = wish
        w.document.changed()
        return true
    }

    private fun collapses(t: KiteText): Boolean = page.windowOf(t).styles.tree.shown(t.parentElement ?: return true)?.word(P.WHITE_SPACE_COLLAPSE).let { it == null || it == "collapse" }
    /** Whether blank text stands between other things of a line. */
    private fun isInside(t: KiteText): Boolean { val w = page.windowOf(t); val isBlock = { n: KiteNode? -> n == null || n is KiteElement && block(w, n) === n }; return !isBlock(t.previousSibling) && !isBlock(t.nextSibling) }

    /** `Selection.modify`: what the arrow keys do, for a script. */
    fun modify(s: SelectionObject, how: String, where: String, unit: String) {
        if (how != "move" && how != "extend") return
        val w = s.window; val at = s.focus ?: return; val r = s.shown ?: return
        val area = (at.node as? KiteElement ?: at.node.parentElement)?.let { Input.editable(it) } ?: w.document.body ?: w.document.documentElement ?: return
        val b = block(w, at.node) ?: area
        val rtl = w.styles.tree.shown(b)?.word(P.DIRECTION) == "rtl"
        val back = when (where) { "backward" -> true; "forward" -> false; "left" -> !rtl; "right" -> rtl; else -> return }
        val extends = how == "extend"
        fun ends(l: List<KiteText>): TreePoint? = (if (back) l.firstOrNull() else l.lastOrNull())?.let { TreePoint(it, if (back) 0 else it.data.length) }
        fun shownTexts(e: KiteElement) = texts(e).filter { it.data.isNotBlank() }
        val to: TreePoint = when (unit) {
            "character", "word" -> if (!r.isCollapsed && !extends && unit == "character") (if (back) r.start else r.end) else near(area, at, back, unit == "word") ?: at
            "line", "lineboundary" -> { moveOver(w, area, if (unit == "line") (if (back) "ArrowUp" else "ArrowDown") else if (back) "Home" else "End", extends, false); return }
            "paragraphboundary" -> ends(shownTexts(b).filter { block(w, it) === b }) ?: at
            "paragraph" -> {
                val l = shownTexts(area); val own = l.filter { block(w, it) === b }
                val i = if (own.isEmpty()) -1 else l.indexOf(if (back) own.first() else own.last())
                val n = l.getOrNull(if (back) i - 1 else i + 1)
                if (n == null) ends(own) ?: at else { val v = block(w, n); (if (back) l.first { block(w, it) === v } else n).let { TreePoint(it, 0) } }
            }
            "sentence", "sentenceboundary" -> {
                val t = at.node as? KiteText ?: return
                val marks = ".!?"
                if (back) { var i = at.offset; while (i > 0 && (t.data[i - 1].isWhitespace() || (t.data[i - 1] in marks))) i--; while (i > 0 && (t.data[i - 1] !in marks)) i--; while (i < at.offset && t.data[i].isWhitespace()) i++; TreePoint(t, i) }
                else { var i = at.offset
                    while (i < t.data.length && (t.data[i] !in marks)) i++; while (i < t.data.length && (t.data[i] in marks)) i++; while (unit == "sentence" && i < t.data.length && t.data[i].isWhitespace()) i++; TreePoint(t, i) }
            }
            "documentboundary" -> ends(shownTexts(area)) ?: at
            else -> return
        }
        s.set(if (extends) s.anchor!! else to, to); wishX = null
    }

    /** `window.find`: selects the next place that says [text]. */
    fun find(w: Window, text: String, isExact: Boolean, back: Boolean, wraps: Boolean): Boolean {
        if (text.isEmpty()) return false
        val all = StringBuilder(); val nodes = ArrayList<Pair<Int, KiteText>>(); var last: KiteElement? = null
        fun walk(root: KiteNode) = forEachFlat(w, root) { t ->
            val p = t.parentElement ?: (t.parent as? KiteShadowRoot)?.host
            val s = p?.let { w.styles.tree.shown(it) }
            if (s != null && s.word(P.DISPLAY) != "none" && s.word(P.VISIBILITY) == "visible" && s.word(P.USER_SELECT) != "none" && !w.layers.isInert(p)) {
                val b = block(w, t); if (b !== last && last != null) all.append('\n'); last = b
                nodes.add(all.length to t); all.append(t.data)
            }
        }
        walk(w.document.documentElement ?: return false)
        fun place(n: Int, isEnd: Boolean): TreePoint { val (o, t) = nodes.last { if (isEnd) it.first < n else it.first <= n }; return TreePoint(t, (n - o).coerceAtMost(t.data.length)) }
        fun number(p: TreePoint): Int = nodes.firstOrNull { it.second === p.node }?.let { it.first + p.offset } ?: 0
        val r = w.selection.shown
        var i = if (back) all.lastIndexOf(text, (if (r == null) all.length else number(r.start)) - 1, !isExact) else all.indexOf(text, if (r == null) 0 else number(r.end), !isExact)
        if (i < 0 && wraps) i = if (back) all.lastIndexOf(text, all.length, !isExact) else all.indexOf(text, 0, !isExact)
        if (i < 0) return false
        w.selection.set(place(i, false), place(i + text.length, true))
        (nodes.last { it.first <= i }.second.parentElement)?.let { w.geometry.reveal(it, "needed", "needed") }
        return true
    }
    /** All text as it is shown, with the content of shadow trees and slots at their places. */
    private fun forEachFlat(w: Window, root: KiteNode, act: (KiteText) -> Unit) {
        val stack = ArrayList<KiteNode>(); stack.add(root)
        while (stack.isNotEmpty()) {
            val n = stack.removeAt(stack.size - 1)
            if (n is KiteText) { act(n); continue }
            if (n is KiteElement) { val l = w.styles.tree.flatChildren(n); for (c in l.asReversed()) stack.add(c) }
        }
    }

    /** `document.execCommand`. False when it did nothing. */
    fun command(w: Window, name: String, value: String): Boolean {
        val e = w.focused?.takeIf { it.isConnected } ?: return if (name.lowercaseAscii() == "copy") { copy(w, false); true } else if (name.lowercaseAscii() == "selectall") { selectAll(w); true } else false
        val f = Input.field(e); val area = if (f == null) Input.editable(e) else null
        when (name.lowercaseAscii()) {
            "copy" -> { copy(w, false); return true }
            "cut" -> { copy(w, true); return true }
            "selectall" -> { selectAll(w); return true }
            "undo", "redo" -> { undo(w, f ?: return false, name.lowercaseAscii() == "redo"); return true }
            "delete" -> { delete(w, e, "deleteContentBackward"); return true }
            "forwarddelete" -> { delete(w, e, "deleteContentForward"); return true }
            "inserttext" -> { if (f != null) { val (a, b) = range(f); return replace(w, f, a, b, value, "insertText") }; if (area == null) return false; type(w, e, value, "insertText"); return true }
        }
        if (area == null) return false
        val r = w.selection.shown ?: return false
        when (name.lowercaseAscii()) {
            "insertparagraph" -> breakLine(w, e, false)
            "insertlinebreak" -> breakLine(w, e, true)
            "inserthtml" -> { erase(w, area); val x = area.ownerDocument.createElement("div"); x.innerHtml = value; for (n in x.children.toList().asReversed()) (w.selection.shown ?: return false).insertNode(n); w.selection.shown?.let { s -> w.selection.set(s.end, s.end) }; input(w, e, "input", "insertHTML", null) }
            "bold" -> mark(w, e, area, r, "b", setOf("b", "strong")); "italic" -> mark(w, e, area, r, "i", setOf("i", "em")); "underline" -> mark(w, e, area, r, "u", setOf("u")); "strikethrough" -> mark(w, e, area, r, "strike", setOf("strike", "s", "del"))
            "createlink" -> { if (value.isEmpty()) return false; mark(w, e, area, r, "a", setOf("a"), value) }
            "unlink" -> { if (isMarked(area, r, setOf("a"))) mark(w, e, area, r, "a", setOf("a")) }
            else -> return false
        }
        return true
    }
    private fun chosenTexts(area: KiteElement, r: KiteRange) = texts(area).filter { part(it, r) != null && it.data.isNotBlank() }
    private fun marker(t: KiteNode, area: KiteElement, names: Set<String>): KiteElement? { var e = t.parentElement; while (e != null && e !== area) { if (e.isHtml && e.localName in names) return e; e = e.parentElement }; return null }
    private fun isMarked(area: KiteElement, r: KiteRange, names: Set<String>): Boolean = chosenTexts(area, r).ifEmpty { return marker(r.start.node, area, names) != null || (r.start.node as? KiteElement)?.localName in names }.all { marker(it, area, names) != null }
    fun state(w: Window, name: String): Boolean {
        val area = w.focused?.let { Input.editable(it) } ?: return false; val r = w.selection.shown ?: return false
        return isMarked(area, r, when (name.lowercaseAscii()) { "bold" -> setOf("b", "strong"); "italic" -> setOf("i", "em"); "underline" -> setOf("u"); "strikethrough" -> setOf("strike", "s", "del"); else -> return false })
    }
    /** Puts an element around the selected text, or takes it away when all has it. */
    private fun mark(w: Window, e: KiteElement, area: KiteElement, r: KiteRange, name: String, names: Set<String>, address: String? = null) {
        if (r.isCollapsed) return
        val takesAway = address == null && isMarked(area, r, names)
        val parts = chosenTexts(area, r).map { t -> val p = part(t, r)!!; var n = t; if (p.last < n.data.length) n.splitText(p.last); if (p.first > 0) n = n.splitText(p.first); n }
        for (t in parts) {
            val m = marker(t, area, names)
            if (takesAway && m != null) {
                // The element stays around the text before and after.
                var c: KiteNode = t
                while (c !== m) {
                    val p = c.parentElement!!; if (p === m) break
                    c = p
                }
                val after = m.cloneNode(false) as KiteElement; var n = c.nextSibling
                while (n != null) { val x = n.nextSibling; after.appendChild(n); n = x }
                m.parent!!.insertBefore(c, m.nextSibling)
                if (after.children.any()) c.parent!!.insertBefore(after, c.nextSibling)
                if (m.children.none()) m.remove()
            } else if (!takesAway) {
                if (m != null) { if (address != null) m.setAttribute("href", address); continue }
                val x = t.ownerDocument.createElement(name); if (address != null) x.setAttribute("href", address)
                t.parent!!.insertBefore(x, t); x.appendChild(t)
            }
        }
        val a = parts.firstOrNull() ?: return; val z = parts.last()
        w.selection.set(TreePoint(a, 0), TreePoint(z, z.data.length))
        input(w, e, "input", "format" + when (name) { "b" -> "Bold"; "i" -> "Italic"; "u" -> "Underline"; "strike" -> "StrikeThrough"; else -> "SetLink" }, null)
    }

    // ---- What the view shows ----

    private var toldInput = ""; private var toldSelection = ""
    /** After a frame: where the caret and the selection are, and what the keyboard has to know. */
    fun tell() {
        val w = page.input.keyWindow
        val e = w?.focused?.takeIf { it.isConnected }
        val f = e?.let { Input.field(it) }; val area = if (f == null) e?.let { Input.editable(it) } else null
        val l = w?.geometry?.ready()
        var dx = 0.0; var dy = 0.0; var c = w
        while (c != null) { val p = c.parent; val fr = c.frame; if (p != null && fr != null) p.geometry.ready().contentPlace(fr)?.let { dx += it.x; dy += it.y }; c = p }
        val on = f ?: area
        val input = if (on == null || l == null || f != null && isLocked(f)) FromPage.Input(false, "", "", 0f, 0f, 0f, 0f, "", 0, 0) else {
            val b = l.rects(on).firstOrNull() ?: Box(0.0, 0.0, 0.0, 0.0)
            val kind = on.attribute("inputmode")?.lowercaseAscii()?.ifEmpty { null } ?: if (f == null || f.isHtml("textarea")) "lines" else typeOfInput(f)
            val (s, t) = if (f != null) range(f) else 0 to 0
            FromPage.Input(true, kind, on.attribute("enterkeyhint")?.lowercaseAscii() ?: if (f?.isHtml("input") == true && formOf(f) != null) "go" else "", (b.x + dx).toFloat(), (b.y + dy).toFloat(), b.width.toFloat(), b.height.toFloat(), if (f != null) valueOf(f) else "", s, t)
        }
        val key = "${input.isActive} ${input.kind} ${input.hint} ${input.x} ${input.y} ${input.width} ${input.height} ${input.start} ${input.end} ${input.text}"
        if (key != toldInput) { toldInput = key; page.host.send(input) }
        var text = ""; val boxes = ArrayList<Box>(); var isCaret = false
        if (w != null && l != null) {
            val places = TextPlaces(l)
            if (f != null) { val (a, b) = range(f); if (a == b) { places.caret(f, a)?.let { boxes.add(it) }; isCaret = true } else { text = chosen(w); boxes.addAll(places.rects(f, a, b)) } }
            else {
                val r = w.selection.shown
                if (r != null && r.isCollapsed) { if (area != null) { isCaret = true; caretOf(places, l, r.start)?.let { boxes.add(it) } } }
                else if (r != null) { text = chosen(w); var n = 0; val from = r.start; forEachInclusive(r.commonAncestor) { t -> if (t is KiteText && n < 2000) part(t, r)?.let { p -> n++; boxes.addAll(l.rects(t, p.first, p.last).filter { it.height > 0 && it.width > 0 }) } } }
            }
        }
        if (f != null || isCaret) on?.let { x -> val r = l!!.rects(x).firstOrNull(); if (r != null) boxes.removeAll { it.right < r.x || it.x > r.right || it.bottom < r.y || it.y > r.bottom } }
        val j = "{\"isCaret\":$isCaret,\"isEditable\":${on != null},\"color\":${on?.let { x -> w!!.styles.tree.shown(x)?.let { s -> s.color(P.CARET_COLOR).argb } } ?: 0},\"boxes\":" + boxes.joinToString(",", "[", "]") { "[${round(it.x + dx)},${round(it.y + dy)},${round(it.right + dx)},${round(it.bottom + dy)}]" } + "}"
        if (j + text != toldSelection) { val first = toldSelection.isEmpty() && boxes.isEmpty(); toldSelection = j + text; if (!first) page.host.send(FromPage.Selected(text, j)) }
    }
    private fun round(v: Double) = kotlin.math.round(v * 100) / 100
    private fun caretOf(places: TextPlaces, l: PageLayout, at: TreePoint): Box? {
        val t = at.node as? KiteText
        if (t != null) return places.caret(t, at.offset)
        val e = at.node as? KiteElement ?: return null
        val next = e.children.elementAtOrNull(at.offset); val before = if (at.offset > 0) e.children.elementAtOrNull(at.offset - 1) else null
        (next as? KiteText)?.let { places.caret(it, 0)?.let { b -> return b } }
        (before as? KiteText)?.let { places.caret(it, it.data.length)?.let { b -> return b } }
        (next as? KiteElement)?.let { x -> l.rects(x).firstOrNull()?.let { return Box(it.x, it.y, 0.0, it.height) } }
        val c = l.contentPlace(e) ?: return null
        val h = min(c.height, (l.boxOf(e)?.css?.fontSize ?: 16.0) * 1.2 * page.textScale).let { if (it <= 0) (l.boxOf(e)?.css?.fontSize ?: 16.0) * 1.2 * page.textScale else it }
        return Box(c.x, c.y, 0.0, h)
    }

    companion object {
        private val BLOCKING = setOf("text", "search", "url", "tel", "email", "password", "date", "month", "week", "time", "datetime-local", "number")
        private val CELLS = setOf("td", "th", "tr", "tbody", "table")
    }
}

internal fun Behaviours.editing() {
    on<KiteDocument>("Document.execCommand") { _, c -> page.editor.command(this, c.text(0), if (c.has(2)) c.text(2) else "") }
    on<KiteDocument>("Document.queryCommandState") { _, c -> page.editor.state(this, c.text(0)) }
    on<KiteDocument>("Document.queryCommandEnabled") { _, c -> c.text(0).lowercaseAscii() in setOf("copy", "selectall") || focused?.let { Input.field(it) != null || Input.editable(it) != null } == true }
    on<KiteDocument>("Document.queryCommandIndeterm") { _, _ -> false }
    on<KiteDocument>("Document.queryCommandValue") { _, c -> page.editor.state(this, c.text(0)).toString() }
    on<KiteDocument>("Document.queryCommandSupported") { _, c -> c.text(0).lowercaseAscii() in setOf("copy", "cut", "selectall", "undo", "redo", "delete", "forwarddelete", "inserttext", "insertparagraph", "insertlinebreak", "inserthtml", "bold", "italic", "underline", "strikethrough", "createlink", "unlink") }
}
