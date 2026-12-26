@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.script.ScriptError

/** `innerText`: the text of an element as a reader sees it, with the line breaks between its blocks. */
internal class InnerText(private val tree: StyleTree) {
    private fun styleOf(e: KiteElement) = tree.style(e) ?: ComputedStyle.initial
    private val out = StringBuilder()
    /** Line breaks that have to stand before the next text. */
    private var breaks = 0
    private var hasSpace = false
    private var atLineStart = true

    fun of(e: KiteElement): String {
        if (!e.isConnected || styleOf(e).word(P.DISPLAY) == "none") return e.textContent.orEmpty()
        children(e)
        return out.toString()
    }

    private fun demand(n: Int) { hasSpace = false; if (n > breaks) breaks = n; atLineStart = true }
    private fun settle() {
        if (breaks > 0 && out.isNotEmpty()) repeat(breaks) { out.append('\n') }
        breaks = 0
    }
    private fun line() { settle(); hasSpace = false; out.append('\n'); atLineStart = true }

    private fun text(t: String, s: ComputedStyle) {
        val how = s.word(P.WHITE_SPACE_COLLAPSE)
        val keepsSpaces = how == "preserve" || how == "break-spaces" || how == "preserve-spaces"
        val keepsLines = keepsSpaces || how == "preserve-breaks"
        val shown = TextCase.apply(t, s)
        for (c in shown) when {
            c == '\n' && keepsLines -> { settle(); hasSpace = false; out.append('\n'); atLineStart = true }
            (c == ' ' || c == '\t' || c == '\n' || c == '\r') && !keepsSpaces -> if (!atLineStart) hasSpace = true
            else -> {
                settle()
                if (hasSpace) { out.append(' '); hasSpace = false }
                out.append(c); atLineStart = false
            }
        }
    }

    /** Walks with a stack of its own, because a page can nest without a limit. */
    private fun children(top: KiteElement) {
        class Open(val children: Iterator<KiteNode>, val end: () -> Unit)
        val stack = ArrayList<Open>()
        stack.add(Open(top.children.toList().iterator()) {})
        while (stack.isNotEmpty()) {
            val open = stack.last()
            if (!open.children.hasNext()) { stack.removeAt(stack.size - 1).end(); continue }
            val n = open.children.next()
            if (n is KiteText) {
                val s = styleOf(n.parentElement ?: continue)
                if (s.word(P.VISIBILITY) == "visible") text(n.data, s)
                continue
            }
            if (n !is KiteElement) continue
            val s = styleOf(n)
            val display = s.word(P.DISPLAY)
            if (display == "none" || n.isHtml && n.localName in HIDDEN) continue
            if (n.isHtml("br")) { if (s.word(P.VISIBILITY) == "visible") line(); continue }
            val isParagraph = n.isHtml("p")
            val around = when {
                isParagraph -> 2
                display.startsWith("inline") || display == "contents" || display.startsWith("ruby") || display.startsWith("table-") && display != "table-caption" -> if (n.isHtml("option") || n.isHtml("optgroup")) 1 else 0
                else -> 1
            }
            if (around > 0) demand(around)
            stack.add(Open(n.children.toList().iterator()) {
                when {
                    display == "table-cell" && after(n, "table-cell") -> { settle(); hasSpace = false; out.append('\t'); atLineStart = true }
                    display == "table-row" && isFollowedByRow(n) -> line()
                }
                if (around > 0) demand(around)
            })
        }
    }
    private fun after(e: KiteElement, display: String): Boolean { var n = e.after(); while (n != null) { if (styleOf(n).word(P.DISPLAY) == display) return true; n = n.after() }; return false }
    private fun isFollowedByRow(row: KiteElement): Boolean {
        if (after(row, "table-row")) return true
        val group = row.parentElement ?: return false
        if (!styleOf(group).word(P.DISPLAY).let { it.startsWith("table-") && it.endsWith("group") }) return false
        var n = group.after()
        while (n != null) { if (styleOf(n).word(P.DISPLAY).let { it == "table-row" || it.startsWith("table-") && it.endsWith("group") }) return true; n = n.after() }
        return false
    }

    private fun KiteElement.after(): KiteElement? { var n = nextSibling; while (n != null && n !is KiteElement) n = n.nextSibling; return n }

    companion object {
        private val HIDDEN = setOf("script", "style", "audio", "video", "canvas", "iframe", "object", "textarea", "input", "img", "progress", "meter", "noscript", "template", "head", "title")

        /** What `innerText = text` puts in: the text, with a `br` for each line break. */
        fun fragment(document: KiteDocument, text: String): KiteFragment {
            val f = document.createFragment()
            var from = 0
            var i = 0
            while (i <= text.length) {
                if (i == text.length || text[i] == '\n' || text[i] == '\r') {
                    if (i > from) f.appendChild(document.createText(text.substring(from, i)))
                    if (i == text.length) break
                    f.appendChild(document.createElement("br"))
                    if (text[i] == '\r' && text.getOrNull(i + 1) == '\n') i++
                    from = i + 1
                }
                i++
            }
            return f
        }
    }
}

/** `text-transform`. */
internal object TextCase {
    fun apply(t: String, s: ComputedStyle): String = when (s.word(P.TEXT_TRANSFORM)) {
        "uppercase" -> t.uppercase()
        "lowercase" -> t.lowercase()
        "capitalize" -> buildString(t.length) { var starts = true; for (c in t) { append(if (starts && c.isLetter()) c.titlecase() else c.toString()); starts = !c.isLetterOrDigit() && c != '\'' && c != '\u2019' } }
        else -> t
    }
}

internal fun Behaviours.innerText() {
    for (name in listOf("innerText", "outerText")) get<KiteElement>("HTMLElement.$name") { InnerText(styles.ready()).of(it) }
    set<KiteElement>("HTMLElement.innerText") { e, c -> e.replaceAll(InnerText.fragment(e.ownerDocument, c.text(0))) }
    set<KiteElement>("HTMLElement.outerText") { e, c ->
        val parent = e.parent ?: throw ScriptError("NoModificationAllowedError", "The element has no parent.")
        val before = e.previousSibling; val after = e.nextSibling
        val f = InnerText.fragment(e.ownerDocument, c.text(0))
        if (f.firstChild == null) f.appendChild(e.ownerDocument.createText(""))
        parent.insertBefore(f, e); e.remove()
        // The new text joins the text around it.
        if (after is KiteText) (after.previousSibling as? KiteText)?.let { it.data += after.data; after.remove() }
        if (before is KiteText) (before.nextSibling as? KiteText)?.let { before.data += it.data; it.remove() }
    }
}
