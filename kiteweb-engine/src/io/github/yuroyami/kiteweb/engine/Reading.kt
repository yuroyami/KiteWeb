@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.P
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.layout.Box
import io.github.yuroyami.kiteweb.protocol.*
import kotlin.math.*

/**
 * Tells the view what a screen reader can read near the part of the page that shows, as a flat list in the order of the page.
 * It works only while a view asks for it, when the page has nothing else to do, and rests for much longer than a look takes.
 */
internal class Reading(private val page: Page) {
    var isWanted = false
        set(v) { if (field != v) { field = v; stamp = null; told = ""; next = 0.0; if (!v) known = emptyMap() } }
    private var stamp: List<Any?>? = null
    private var told = ""
    private var next = 0.0
    private var known: Map<Int, Pair<Window, KiteElement>> = emptyMap()
    private var numbers = 0

    /** Another view has nothing yet. */
    fun again() { stamp = null; told = "" }

    private fun state(w: Window): List<Any?> = listOf(page.windows.sumOf { it.document.version }, w.geometry.layout?.scrolled(null), page.painter.shown, page.input.keyWindow?.focused, page.viewport)

    /** Looks when something may have changed. The result is when to look again, or null. */
    fun rest(): Double? {
        if (!isWanted || !page.paints) return null
        val w = page.top?.takeIf { !it.isClosed } ?: return null
        val s = state(w)
        if (s == stamp) return null
        val now = page.now()
        if (now < next) return next
        val t = list(w)
        stamp = state(w)
        next = page.now() + max(250.0, 10 * (page.now() - now))
        if (t != told) { told = t; page.host.send(FromPage.Reading(t)) }
        return null
    }

    private class Entry(val id: Int, val role: String) {
        var name = ""; var description = ""; var value: String? = null; var words = ""
        var level = 0; var box: Box? = null; var range: List<Double>? = null; var isFixed = false
        fun cover(b: Box) { box = box?.covering(b) ?: b }
        /** For a text, where one line ends and the next begins. */
        val text = StringBuilder()
    }
    private fun idOf(e: KiteElement): Int { val m = e.more; if (m.reading == 0) m.reading = ++numbers; return m.reading }

    private class Step(val node: KiteNode, val live: String, val level: Int, val isFixed: Boolean, val isLabel: Boolean = false) { var children: List<KiteNode>? = null; var at = 0; var endsBlock = false }

    private fun list(top: Window): String {
        val out = ArrayList<Entry>(); val map = HashMap<Int, Pair<Window, KiteElement>>()
        val l = top.geometry.ready()
        val (sx, sy) = l.scrolled(null); val h = max(top.size.second, 1.0)
        // The rest comes when the page scrolls there.
        val from = if (page.showsWholeHeight) Double.NEGATIVE_INFINITY else -h; val to = if (page.showsWholeHeight) Double.POSITIVE_INFINITY else 2 * h
        look(top, 0.0, 0.0, from, to, out, map, 0)
        known = map
        return buildString {
            append("{\"x\":").append(short(sx)).append(",\"y\":").append(short(sy)).append(",\"all\":[")
            var first = true
            for (e in out) {
                if (!first) append(','); first = false
                val b = e.box!!
                append("{\"id\":").append(e.id).append(",\"role\":").append(json(e.role)).append(",\"name\":").append(json(e.name))
                append(",\"box\":[").append(short(b.x)).append(',').append(short(b.y)).append(',').append(short(b.width)).append(',').append(short(b.height)).append(']')
                if (e.description.isNotEmpty()) append(",\"description\":").append(json(e.description))
                e.value?.let { append(",\"value\":").append(json(it)) }
                if (e.words.isNotEmpty()) append(",\"is\":").append(json(e.words.trim()))
                if (e.level > 0) append(",\"level\":").append(e.level)
                e.range?.let { r -> append(",\"range\":").append(r.joinToString(",", "[", "]") { short(it) }) }
                if (e.isFixed) append(",\"fixed\":true")
                append('}')
            }
            append("]}")
        }
    }
    private fun short(v: Double): String { val r = if (v.isFinite()) round(v * 100) / 100 else 0.0; return if (r == floor(r) && abs(r) < 1e15) r.toLong().toString() else r.toString() }

    private fun look(w: Window, dx: Double, dy: Double, from: Double, to: Double, out: ArrayList<Entry>, map: HashMap<Int, Pair<Window, KiteElement>>, depth: Int) {
        val l = w.geometry.ready(); val tree = w.styles.ready(); val names = Names(w)
        fun near(b: Box) = b.bottom + dy >= from && b.y + dy <= to
        fun moved(b: Box) = Box(b.x + dx, b.y + dy, b.width, b.height)
        var text: Entry? = null; val counts = HashMap<Int, Int>()
        fun end() {
            val t = text ?: return; text = null
            t.name = Names.tidy(t.text.toString())
            if (t.name.isNotEmpty() && t.box != null) out.add(t)
        }
        val start = w.document.descendants.lastOrNull { it is KiteElement && it.moreOrNull?.isModal == true && it.isHtml("dialog") } ?: w.document.documentElement ?: return
        val stack = ArrayList<Step>(); stack.add(Step(start, "", 0, false))
        while (stack.isNotEmpty() && out.size < MOST) {
            val s = stack.last()
            val all = s.children
            if (all != null) {
                if (s.at < all.size) { stack.add(Step(all[s.at++], s.live, s.level, s.isFixed, s.isLabel)); continue }
                (s.node as? KiteElement)?.let { e -> pseudo(names, e, "after", text) }
                if (s.endsBlock) end() else text?.let { if (s.node is KiteElement) it.text.append("") }
                stack.removeLast(); continue
            }
            val n = s.node
            if (n is KiteText) {
                stack.removeLast()
                val p = tree.flatParent(n) ?: continue
                val style = tree.style(p) ?: continue
                // The field already says what its label says.
                if (s.isLabel || style.word(P.VISIBILITY) != "visible") continue
                if (n.data.isBlank()) { text?.text?.append(' '); continue }
                val b = l.rects(n).reduceOrNull(Box::covering) ?: continue
                if (!near(b)) continue
                val t = text ?: block(tree, n).let { e -> val id = idOf(e); val c = counts[id] ?: 0; counts[id] = c + 1; Entry(-(id * 64 + min(c, 63)), "text") }.also { it.words = s.live; it.level = s.level; it.isFixed = s.isFixed; text = it }
                t.text.append(TextCase.apply(n.data, style)); t.cover(moved(b)); continue
            }
            val e = n as? KiteElement
            if (e == null) { stack.removeLast(); continue }
            val style = tree.style(e); val display = style?.word(P.DISPLAY) ?: "none"
            if (style == null || display == "none" || e.attribute("inert") != null || e.attribute("aria-hidden")?.lowercaseAscii() == "true") { stack.removeLast(); continue }
            if (e.isHtml("br")) { text?.text?.append(' '); stack.removeLast(); continue }
            val isFixed = s.isFixed || style.word(P.POSITION) == "fixed"
            val live = s.live.ifEmpty { live(e) }
            val role = names.role(e); val isVisible = style.word(P.VISIBILITY) == "visible"
            if (role == "iframe" || e.isHtml("iframe")) {
                stack.removeLast(); end()
                val inner = w.children.firstOrNull { it.frame === e && !it.isClosed }; val c = l.contentPlace(e)
                if (inner != null && c != null && depth < 8 && near(c)) look(inner, dx + c.x, dy + c.y, max(from, dy + c.y), min(to, dy + c.bottom), out, map, depth + 1)
                continue
            }
            // What the app or a player shows here speaks for itself.
            if (page.slots.isFilled(e)) { stack.removeLast(); end(); continue }
            val level = if (role == "heading") e.attribute("aria-level")?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: (if (e.isHtml && e.localName.length == 2) e.localName[1].digitToIntOrNull() else null) ?: 2 else s.level
            val editable = e.isHtml && e.attribute("contenteditable").let { it != null && it.lowercaseAscii() != "false" }
            val isOne = role in ONE || editable || role == "listbox" && e.isHtml("select") || role == "generic" && names.isFocusable(e) && e !== start && !e.isHtml("body")
            if (isOne) {
                val isTogether = role in FIELDS || editable || role in PICTURES || !hasInner(names, tree, e)
                if (isTogether) {
                    stack.removeLast()
                    if (!isVisible) continue
                    val b = boxOf(tree, l, e) ?: continue
                    if (!near(b)) continue
                    val name = names.name(e).ifEmpty { if (role == "generic") Names.tidy(e.textContent.orEmpty()) else "" }
                    if (role in PICTURES && name.isEmpty()) continue
                    end()
                    val x = Entry(idOf(e), if (editable) "textbox" else role); x.name = name; x.cover(moved(b)); x.level = level; x.isFixed = isFixed; x.words = live
                    x.description = names.description(e); states(w, e, x, role, editable)
                    map[x.id] = w to e; out.add(x); continue
                }
            }
            val isBlock = display != "inline" && display != "contents"
            if (isBlock) { end(); s.endsBlock = true }
            stack[stack.size - 1] = Step(e, live, level, isFixed, s.isLabel || e.isHtml("label") && isSaid(e, tree)).also { it.children = tree.flatChildren(e).toList(); it.endsBlock = isBlock }
            pseudo(names, e, "before", text)
        }
        end()
    }
    /** Marks of a style sheet join a text that has begun. Alone they say little. */
    private fun pseudo(names: Names, e: KiteElement, name: String, text: Entry?) { if (text != null) names.generated(e, name, text.text) }
    private fun block(tree: io.github.yuroyami.kiteweb.css.StyleTree, n: KiteText): KiteElement {
        var e = tree.flatParent(n)!!
        while (true) { val d = tree.style(e)?.word(P.DISPLAY); if (d != "inline" && d != "contents") return e; e = tree.flatParent(e) ?: return e }
    }
    private fun isSaid(label: KiteElement, tree: io.github.yuroyami.kiteweb.css.StyleTree): Boolean {
        val f = labeled(label) ?: return false
        return tree.style(f)?.word(P.DISPLAY).let { it != null && it != "none" } && f.attribute("aria-label").isNullOrBlank() && f.attribute("aria-labelledby").isNullOrBlank()
    }
    /** Something in [e] that a person can use for itself. */
    private fun hasInner(names: Names, tree: io.github.yuroyami.kiteweb.css.StyleTree, e: KiteElement): Boolean {
        val todo = ArrayList<KiteNode>(); todo.addAll(tree.flatChildren(e)); var n = 0
        while (todo.isNotEmpty()) {
            val x = todo.removeLast() as? KiteElement ?: continue
            if (++n > 2000) return true
            if (tree.style(x)?.word(P.DISPLAY).let { it == null || it == "none" }) continue
            val r = names.role(x)
            if (x.isHtml("iframe") || r in ONE && r !in PICTURES && r != "heading" || names.isFocusable(x)) return true
            todo.addAll(tree.flatChildren(x))
        }
        return false
    }
    private fun boxOf(tree: io.github.yuroyami.kiteweb.css.StyleTree, l: io.github.yuroyami.kiteweb.layout.PageLayout, e: KiteElement): Box? {
        val b = l.rects(e).reduceOrNull(Box::covering)
        if (b != null && b.width > 0 && b.height > 0) return b
        // A link around something that floats or stands elsewhere has no size of its own.
        val todo = ArrayList<KiteNode>(); todo.addAll(tree.flatChildren(e)); var n = 0; var all: Box? = null
        while (todo.isNotEmpty() && n++ < 100) {
            val x = todo.removeLast()
            val c = (if (x is KiteElement) l.rects(x) else if (x is KiteText) l.rects(x) else emptyList()).filter { it.width > 0 && it.height > 0 }.reduceOrNull(Box::covering)
            if (c != null) all = all?.covering(c) ?: c else if (x is KiteElement) todo.addAll(tree.flatChildren(x))
        }
        return all ?: b
    }
    private fun live(e: KiteElement): String = when (e.attribute("aria-live")?.trim()?.lowercaseAscii()) {
        "polite" -> "polite "; "assertive" -> "assertive "; "off" -> ""
        else -> when (e.attribute("role")?.trim()?.lowercaseAscii()) { "alert" -> "assertive "; "status", "log" -> "polite "; else -> if (e.isHtml("output")) "polite " else "" }
    }

    private fun states(w: Window, e: KiteElement, x: Entry, role: String, editable: Boolean) {
        val b = StringBuilder(x.words)
        fun word(name: String): String? = e.attribute(name)?.trim()?.lowercaseAscii()?.takeIf { it.isNotEmpty() && it != "undefined" }
        fun say(s: String) { b.append(s).append(' ') }
        val type = if (e.isHtml("input")) typeOfInput(e) else ""
        if (isDisabled(e) || word("aria-disabled") == "true") say("disabled")
        if (role in CHECKS) {
            val v = if (type == "checkbox" || type == "radio") (if (e.moreOrNull?.indeterminate == true) "mixed" else isChecked(e).toString()) else word("aria-checked")
            say(when (v) { "true" -> "checked"; "mixed" -> "mixed"; else -> "unchecked" })
        }
        word("aria-pressed")?.let { say(when (it) { "true" -> "checked"; "mixed" -> "mixed"; else -> "unchecked" }) }
        if (role in SELECTS) say(if (if (e.isHtml("option")) isSelected(e) else word("aria-selected") == "true") "selected" else "unselected")
        val open = if (e.isHtml("summary") && e.parentElement?.isHtml("details") == true) (e.parentElement!!.attribute("open") != null).toString() else word("aria-expanded")
        if (open == "true") say("expanded") else if (open == "false") say("collapsed")
        if (e.attribute("required") != null || word("aria-required") == "true") say("required")
        if (word("aria-invalid").let { it != null && it != "false" }) say("invalid")
        if (word("aria-current").let { it != null && it != "false" }) say("current")
        if (e.attribute("readonly") != null || word("aria-readonly") == "true") say("readonly")
        if (w.focused === e) say("focused")
        fun number(a: String, own: String, d: Double) = (if (e.isHtml && e.localName in RANGES) e.attribute(own) else e.attribute(a))?.trim()?.toDoubleOrNull() ?: d
        when {
            type == "password" -> { say("password field"); x.value = "\u2022".repeat(valueOf(e).length) }
            editable -> { say("field lines"); x.value = names(e) }
            e.isHtml("textarea") -> { say("field lines"); x.value = valueOf(e) }
            role in setOf("textbox", "searchbox", "spinbutton") || role == "combobox" && e.isHtml("input") -> { if (e.isHtml("input")) { if (Input.field(e) != null) say("field"); x.value = valueOf(e) } else x.value = word("aria-valuetext") ?: word("aria-valuenow") ?: e.textContent.orEmpty().trim() }
            e.isHtml("select") -> x.value = optionsOf(e).filter { isSelected(it, e) }.joinToString(", ") { optionText(it) }
            role == "combobox" -> x.value = Names.tidy(e.textContent.orEmpty())
        }
        if (role in LINES && !(role == "progressbar" && e.isHtml("progress") && e.attribute("value") == null) && !(role == "progressbar" && !e.isHtml("progress") && e.attribute("aria-valuenow") == null)) {
            val most = if (e.isHtml("progress") || e.isHtml("meter")) 1.0 else 100.0
            val lo = number("aria-valuemin", "min", 0.0); val hi = max(lo, number("aria-valuemax", "max", most))
            val v = if (e.isHtml("input")) valueOf(e).toDoubleOrNull() ?: lo else number("aria-valuenow", "value", lo)
            x.range = listOf(lo, hi, v.coerceIn(lo, hi)); x.value = e.attribute("aria-valuetext")?.takeIf { it.isNotBlank() } ?: x.value
            // What only shows something cannot be moved.
            if (role == "slider" && !isDisabled(e)) say("moves")
        }
        x.words = b.toString()
    }
    private fun names(e: KiteElement): String = e.textContent.orEmpty().trim()

    /** A screen reader uses an element: `click`, `focus`, `value` with a number, or `text` for a whole field. */
    fun act(m: ToPage.Act) {
        val (w, e) = known[m.id] ?: return
        if (w.isClosed || !e.isConnected) return
        // What nobody sees yet comes into the view, as after a step with the Tab key.
        when (m.kind) {
            "click" -> {
                val b = w.geometry.ready().rects(e).reduceOrNull(Box::covering)
                val x = b?.let { it.x + it.width / 2 } ?: 0.0; val y = b?.let { it.y + it.height / 2 } ?: 0.0
                fun p(kind: String, buttons: Int) = ToPage.Pointer(kind, 1, "mouse", x.toFloat(), y.toFloat(), 0, buttons, 0f, 0, 1)
                // Pages often wait for the press and not for the click.
                page.input.press(w, e, p("down", 1), p("up", 0), x, y)
            }
            "focus" -> w.focus(e.takeIf { w.isFocusable(it) } ?: return)
            "value" -> {
                val v = m.text.toDoubleOrNull() ?: return
                if (e.isHtml("input")) {
                    val old = valueOf(e); setValue(e, numberText(v)); e.more.isEdited = true
                    if (valueOf(e) != old) { w.fire(e, "input", bubbles = true); w.fire(e, "change", bubbles = true) }
                } else {
                    // Something that a script made hears the arrows.
                    w.focus(e)
                    val now = e.attribute("aria-valuenow")?.toDoubleOrNull() ?: return
                    val k = if (v > now) "ArrowRight" to 39 else "ArrowLeft" to 37
                    for (down in listOf(true, false)) page.input.key(ToPage.Key(down, k.first, k.first, k.second, 0, false, ""))
                }
            }
            "text" -> { w.focus(e); page.editor.selectAll(w); page.editor.text(ToPage.Text(m.text, false, m.text.length, m.text.length)) }
        }
    }

    private companion object {
        const val MOST = 600
        val FIELDS = setOf("textbox", "searchbox", "combobox", "spinbutton", "slider", "progressbar", "meter", "scrollbar", "listbox")
        val PICTURES = setOf("image", "math", "graphics-symbol")
        val CHECKS = setOf("checkbox", "radio", "switch", "menuitemcheckbox", "menuitemradio")
        val SELECTS = setOf("tab", "option", "treeitem", "gridcell")
        val LINES = setOf("slider", "progressbar", "meter", "scrollbar")
        val RANGES = setOf("input", "progress", "meter")
        val ONE = FIELDS - "listbox" + PICTURES + CHECKS + setOf("button", "link", "menuitem", "option", "tab", "treeitem", "heading", "doc-backlink", "doc-biblioref", "doc-glossref", "doc-noteref")
    }
}
