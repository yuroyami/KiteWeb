@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.css.P
import io.github.yuroyami.kiteweb.dom.*

/**
 * The role, the name and the description of elements for screen readers, from HTML and ARIA. It follows "Accessible Name and
 * Description Computation" and the mappings of HTML. One object serves one look at the page, because it remembers what it found.
 */
internal class Names(private val window: Window) {
    private val tree = window.styles.ready()
    private val roles = HashMap<KiteElement, String>()

    // ---- What is there at all ----

    private fun style(e: KiteElement): ComputedStyle? = tree.style(e)
    private fun isNotRendered(e: KiteElement): Boolean {
        if (e.isHtml && e.localName in NEVER) return true
        val s = style(e) ?: return true
        return s.word(P.DISPLAY) == "none"
    }
    private fun isInvisible(e: KiteElement): Boolean = style(e)?.word(P.VISIBILITY).let { it != null && it != "visible" }
    private fun saysHidden(e: KiteElement): Boolean = e.attribute("aria-hidden")?.trim()?.lowercaseAscii() == "true"
    /** Hidden by itself or by what is around it. */
    fun isHidden(e: KiteElement): Boolean {
        if (isInvisible(e)) return true
        var x: KiteElement? = e
        while (x != null) { if (isNotRendered(x) || saysHidden(x)) return true; x = tree.flatParent(x) }
        return false
    }

    // ---- Roles ----

    /** The role as ARIA names it, `generic` for a box that means nothing, and `none` for one that says so. */
    fun role(e: KiteElement): String = roles.getOrPut(e) { find(e) }

    private fun find(e: KiteElement): String {
        val own = native(e)
        // Every element of an application or a picture stays what the page says, and unknown words are skipped.
        for (word in e.attribute("role").orEmpty().lowercaseAscii().split(' ', '\t', '\n', '\u000C', '\r')) {
            if (word.isEmpty()) continue
            val r = SAME[word] ?: word
            if (r !in ROLES) continue
            // A region or a form without a name is no landmark.
            if ((r == "region" || r == "form") && !hasName(e)) continue
            if (r == "none") { if (canBeNothing(e)) return "none" else return own.takeIf { it != "none" } ?: "generic" }
            if (!fits(e, r)) continue
            return r
        }
        if (own in OWNED && around(e, own)) return if (own == "listitem") "generic" else own
        return own
    }

    /** Words that need something around them, and mean nothing without it. */
    private fun fits(e: KiteElement, r: String): Boolean {
        val need = PARENTS[r] ?: return true
        var p = parentOf(e)
        while (p != null) {
            val q = role(p)
            if (q in need) return true
            if (q != "generic" && q != "none" && !(q == "group" && r in GROUPABLE) && !(q == "rowgroup" && r == "row")) return false
            p = parentOf(p)
        }
        return false
    }
    private fun parentOf(e: KiteElement): KiteElement? {
        e.attribute("id")?.takeIf { it.isNotEmpty() }?.let { owners[it] }?.let { return it }
        return tree.flatParent(e)
    }
    /** The elements that name others as their children with `aria-owns`. */
    private val owners: Map<String, KiteElement> by lazy {
        val out = HashMap<String, KiteElement>()
        forEachInclusive(window.document) { n -> if (n is KiteElement) n.attribute("aria-owns")?.split(' ', '\n', '\t')?.forEach { if (it.isNotEmpty() && it !in out && !isHidden(n) && mayMove(n, it)) out[it] = n } }
        out
    }
    /** An element that nobody can see stays where it is. `aria-hidden` around it does not matter, because it leaves that place. */
    private fun mayMove(owner: KiteElement, id: String): Boolean {
        val root = owner.root
        val e = (if (root is KiteDocument) root.getElementById(id) else root.descendants.firstOrNull { it is KiteElement && it.attribute("id") == id } as KiteElement?) ?: return false
        if (isInvisible(e)) return false
        var x: KiteElement? = e
        while (x != null) { if (x === owner || isNotRendered(x)) return x === owner && x !== e; x = tree.flatParent(x) }
        return true
    }
    private fun around(e: KiteElement, own: String): Boolean = own == "listitem" && !fits(e, own)

    fun isFocusable(e: KiteElement): Boolean = e.attribute("tabindex")?.trim()?.toIntOrNull() != null || when {
        !e.isHtml -> false
        e.localName == "a" || e.localName == "area" -> e.attribute("href") != null
        e.localName in setOf("button", "input", "select", "textarea") -> e.attribute("disabled") == null && !(e.localName == "input" && typeOfInput(e) == "hidden")
        e.localName == "summary" -> isSummary(e)
        e.localName == "iframe" -> true
        else -> e.attribute("contenteditable").let { it != null && it.lowercaseAscii() != "false" }
    }
    /** An element that can take the focus or says something about itself keeps its role even when the page wants to take it away. */
    private fun canBeNothing(e: KiteElement): Boolean = !isFocusable(e) && e.attributes.none { it.localName in GLOBAL && it.value.isNotBlank() }
    private fun hasName(e: KiteElement): Boolean = e.attribute("aria-label")?.isNotBlank() == true || e.attribute("title")?.isNotBlank() == true || byIds(e, "aria-labelledby").any { text(it, HashSet(), true).isNotBlank() }
    private fun isSummary(e: KiteElement): Boolean = e.parentElement?.isHtml("details") == true && e.parentElement!!.children.firstOrNull { it is KiteElement && it.isHtml("summary") } === e

    /** Whether a header or a footer belongs to a part of the page and not to the whole. */
    private fun isInPart(e: KiteElement, but: Set<String> = emptySet()): Boolean {
        var p = tree.flatParent(e)
        while (p != null) {
            if (p.isHtml && p.localName in SECTIONS && p.localName !in but && p.attribute("role").let { it == null || SAME[it] ?: it !in ROLES || it != "none" && it != "presentation" }) return true
            if (p.attribute("role").let { it in PART_ROLES && it !in but }) return true
            p = tree.flatParent(p)
        }
        return false
    }
    /** What a part of a table is depends on the table. */
    private fun tableOf(e: KiteElement): KiteElement? { var p = e.parentElement; while (p != null && !p.isHtml("table")) p = p.parentElement; return p }
    private fun tableRole(e: KiteElement): String? = tableOf(e)?.let { t -> role(t) }

    private fun native(e: KiteElement): String {
        if (e.namespace == SVG) return when (e.localName) {
            "svg" -> if (hasSvgName(e) || e.children.any { it is KiteElement && it.localName != "title" && it.localName != "desc" }) "graphics-document" else "graphics-document"
            "a" -> if (e.getAttribute("href") != null || e.getAttribute("xlink:href") != null) "link" else "group"
            "image" -> "image"; "foreignObject", "g" -> if (hasSvgName(e)) "group" else "generic"; "text", "tspan", "textPath" -> "group"
            "circle", "ellipse", "line", "path", "polygon", "polyline", "rect" -> if (hasSvgName(e)) "graphics-symbol" else "generic"
            else -> "generic"
        }
        if (e.namespace == MATH) return if (e.localName == "math") "math" else "generic"
        if (!e.isHtml) return "generic"
        return when (e.localName) {
            "a" -> if (e.attribute("href") != null) "link" else "generic"
            "area" -> if (e.attribute("href") != null) "link" else "generic"
            "address", "details", "fieldset", "hgroup", "optgroup" -> "group"
            "article" -> "article"
            "aside" -> if (!isInPart(e, setOf("main")) || e.attribute("aria-label")?.isNotBlank() == true || e.attribute("title")?.isNotBlank() == true || byIds(e, "aria-labelledby").any { text(it, HashSet(), true).isNotBlank() }) "complementary" else "generic"
            "blockquote" -> "blockquote"
            "button" -> "button"
            "caption" -> "caption"
            "code" -> "code"
            "datalist" -> "listbox"
            "dd" -> "definition"
            "del", "s" -> "deletion"
            "dfn", "dt" -> "term"
            "dialog" -> "dialog"
            "em" -> "emphasis"
            "figure" -> "figure"
            "footer" -> if (isInPart(e)) "sectionfooter" else "contentinfo"
            "header" -> if (isInPart(e)) "sectionheader" else "banner"
            "form" -> if (hasName(e)) "form" else "generic"
            "h1", "h2", "h3", "h4", "h5", "h6" -> "heading"
            "hr" -> "separator"
            "html" -> "document"
            "img" -> if (e.attribute("alt")?.isBlank() == true && (e.attribute("alt")!!.isEmpty()) && e.attribute("aria-label").isNullOrBlank() && e.attribute("aria-labelledby").isNullOrBlank()) "none" else "image"
            "input" -> when (typeOfInput(e)) {
                "button", "image", "reset", "submit" -> "button"
                "checkbox" -> if (e.attribute("switch") != null) "switch" else "checkbox"
                "radio" -> "radio"; "range" -> "slider"; "number" -> "spinbutton"
                "hidden" -> "none"
                "email", "tel", "text", "url" -> if (hasList(e)) "combobox" else "textbox"
                "search" -> if (hasList(e)) "combobox" else "searchbox"
                "password" -> "textbox"
                "file", "color" -> "button"
                else -> "textbox"
            }
            "ins" -> "insertion"
            "li" -> "listitem"
            "main" -> "main"
            "mark" -> "mark"
            "menu", "ol", "ul" -> "list"
            "meter" -> "meter"
            "nav" -> "navigation"
            "option" -> "option"
            "output" -> "status"
            "p" -> "paragraph"
            "progress" -> "progressbar"
            "search" -> "search"
            "section" -> if (hasName(e)) "region" else "generic"
            "select" -> if (e.attribute("multiple") != null || (e.attribute("size")?.trim()?.toIntOrNull() ?: 0) > 1) "listbox" else "combobox"
            "strong" -> "strong"
            "sub" -> "subscript"; "sup" -> "superscript"
            "summary" -> if (isSummary(e)) "button" else "generic"
            "table" -> "table"
            "tbody", "tfoot", "thead" -> inTable(e, "rowgroup")
            "tr" -> inTable(e, "row")
            "td" -> when (tableRole(e)) { "table" -> "cell"; "grid", "treegrid" -> "gridcell"; else -> "generic" }
            "th" -> inTable(e, headerOf(e))
            "textarea" -> "textbox"
            "time" -> "time"
            "video", "audio" -> "group"
            "iframe" -> "iframe"
            else -> "generic"
        }
    }
    private fun inTable(e: KiteElement, r: String): String = if (tableRole(e) in setOf("table", "grid", "treegrid")) r else "generic"
    private fun headerOf(e: KiteElement): String {
        when (e.attribute("scope")?.lowercaseAscii()) { "row", "rowgroup" -> return "rowheader"; "col", "colgroup" -> return "columnheader" }
        val row = e.parentElement ?: return "columnheader"
        if (row.parentElement?.isHtml("thead") == true) return "columnheader"
        // A header with data beside it heads the row.
        return if (row.children.any { it is KiteElement && it.isHtml("td") }) "rowheader" else "columnheader"
    }
    private fun hasList(e: KiteElement): Boolean = e.attribute("list")?.let { id -> (e.root as? KiteDocument)?.getElementById(id)?.isHtml("datalist") } == true
    private fun hasSvgName(e: KiteElement): Boolean = e.attribute("aria-label")?.isNotBlank() == true || e.attribute("aria-labelledby") != null || e.children.any { it is KiteElement && it.namespace == SVG && it.localName == "title" && it.textContent.orEmpty().isNotBlank() }

    // ---- Names ----

    private fun byIds(e: KiteElement, attribute: String): List<KiteElement> {
        val ids = e.attribute(attribute) ?: return emptyList()
        val root = e.root
        return ids.split(' ', '\n', '\t', '\r', '\u000C').filter { it.isNotEmpty() }.mapNotNull { id -> if (root is KiteDocument) root.getElementById(id) else root.descendants.firstOrNull { it is KiteElement && it.attribute("id") == id } as KiteElement? }
    }

    /** The first word of the `role` attribute that means something, wherever the element stands. */
    private fun said(e: KiteElement): String = e.attribute("role").orEmpty().lowercaseAscii().split(' ', '\t', '\n', '\u000C', '\r').map { SAME[it] ?: it }.firstOrNull { it in ROLES } ?: "generic"

    /** The name of an element, with single spaces. */
    fun name(e: KiteElement): String {
        val r = role(e)
        if (e.attribute("role") != null && r in NAMELESS && (r != "generic" || said(e) in NAMELESS)) return ""
        return tidy(compute(e, HashSet(), Mode.OWN))
    }
    /** What `aria-description`, `aria-describedby` or a title that is not the name already say about an element. */
    fun description(e: KiteElement): String {
        val by = byIds(e, "aria-describedby")
        if (by.isNotEmpty()) return tidy(by.joinToString(" ") { compute(it, HashSet(), Mode.REFERENCED) })
        e.attribute("aria-description")?.takeIf { it.isNotBlank() }?.let { return tidy(it) }
        val title = tidy(e.attribute("title").orEmpty())
        return if (title.isNotEmpty() && title != name(e)) title else ""
    }

    private enum class Mode { OWN, REFERENCED, INSIDE }

    private fun text(e: KiteElement, seen: HashSet<KiteElement>, isReferenced: Boolean): String = compute(e, seen, if (isReferenced) Mode.REFERENCED else Mode.INSIDE)

    /** One element of the walk. [parts] collects the text of what is inside. */
    private fun compute(e: KiteElement, seen: HashSet<KiteElement>, mode: Mode, insideHidden: Boolean = false, isLabel: Boolean = false): String = Walk(seen).of(e, mode, insideHidden, isLabel, 0)

    /** The text of a style sheet before or after what is in [e]. */
    fun generated(e: KiteElement, name: String, out: StringBuilder) = Walk(HashSet()).pseudo(e, name, out)

    private inner class Walk(val seen: HashSet<KiteElement>) {
        /** The depth is limited, because a name that deep is none. */
        fun of(e: KiteElement, mode: Mode, inHidden: Boolean, isLabel: Boolean, depth: Int, passesRefs: Boolean = false): String {
            if (depth > 200) return ""
            val hidden = if (mode == Mode.INSIDE) isNotRendered(e) || isInvisible(e) || saysHidden(e) else isHidden(e)
            // What a name points at counts even when nobody sees it. What is hidden in something that shows does not.
            if (hidden && !inHidden && mode != Mode.REFERENCED && !(mode == Mode.OWN)) return ""
            val startsHidden = inHidden || mode == Mode.REFERENCED && hidden
            if (mode != Mode.REFERENCED && !passesRefs) {
                val by = byIds(e, "aria-labelledby")
                if (by.isNotEmpty()) {
                    val t = by.joinToString(" ") { x -> Walk(HashSet()).of(x, Mode.REFERENCED, false, false, depth + 1, true) }
                    if (t.isNotBlank()) return t
                }
            }
            if (!seen.add(e)) return ""
            val role = role(e)
            // A field inside of a label stands there with its value.
            if (mode != Mode.OWN && (mode == Mode.INSIDE || isLabel || passesRefs)) embedded(e, role, mode)?.let { return it }
            if (!e.isHtml("slot")) e.attribute("aria-label")?.let { if (it.isNotBlank()) return it }
            // A picture that says it means nothing has no name.
            if (e.isHtml && e.localName in setOf("img", "area") && e.attribute("alt") == "") return ""
            if (role != "none" || isFocusable(e)) native(e, mode, depth)?.let { if (it.isNotBlank()) return it else if (e.isHtml("img")) return@let }
            if (mode != Mode.OWN || role in FROM_CONTENT || e.isHtml && e.localName in NATIVE_CONTENT && e.attribute("role") == null) {
                val t = content(e, startsHidden, depth, mode)
                if (t.isNotBlank() || mode == Mode.INSIDE && t.isNotEmpty() && e.attribute("title") == null) return t
            }
            val title = e.attribute("title")
            if (!title.isNullOrBlank() && (mode == Mode.OWN || role != "none" || true)) return title
            if (mode == Mode.OWN || mode == Mode.INSIDE) placeholder(e)?.let { return it }
            return ""
        }

        private fun embedded(e: KiteElement, role: String, mode: Mode): String? = when (role) {
            "textbox", "searchbox" -> if (e.isHtml && e.localName in setOf("input", "textarea")) valueOf(e) else if (mode == Mode.INSIDE) e.textContent.orEmpty() else null
            "combobox", "listbox" -> if (e.isHtml("select")) optionsOf(e).filter { isSelected(it, e) }.joinToString(" ") { optionText(it) } else if (e.isHtml("input")) valueOf(e)
                else (e.descendants.filter { it is KiteElement && it.attribute("aria-selected") == "true" }.joinToString(" ") { it.textContent.orEmpty() }).ifBlank { if (role == "combobox") e.textContent.orEmpty() else "" }
            "slider", "spinbutton", "scrollbar", "progressbar", "meter" -> e.attribute("aria-valuetext") ?: e.attribute("aria-valuenow") ?: if (e.isHtml && e.localName in setOf("input", "progress", "meter")) valueOf(e) else null
            else -> null
        }

        /** What HTML and SVG themselves give as a name. */
        private fun native(e: KiteElement, mode: Mode, depth: Int): String? {
            if (e.namespace == SVG) {
                e.children.firstOrNull { it is KiteElement && it.namespace == SVG && it.localName == "title" }?.let { return it.textContent }
                if (e.localName == "a") return e.getAttribute("xlink:title")
                return null
            }
            if (!e.isHtml) return null
            fun child(name: String) = e.children.firstOrNull { it is KiteElement && it.isHtml(name) && !isNotRendered(it) } as KiteElement?
            return when (e.localName) {
                "img", "area" -> e.attribute("alt")
                "input" -> when (typeOfInput(e)) {
                    "button" -> labels(e, depth) ?: e.attribute("value")
                    "submit" -> labels(e, depth) ?: e.attribute("value")?.ifBlank { null } ?: "Submit"
                    "reset" -> labels(e, depth) ?: e.attribute("value")?.ifBlank { null } ?: "Reset"
                    "image" -> labels(e, depth) ?: e.attribute("alt")?.ifBlank { null } ?: e.attribute("value")?.ifBlank { null } ?: e.attribute("title")?.ifBlank { null } ?: "Submit"
                    else -> labels(e, depth)
                }
                "button", "meter", "output", "progress", "select", "textarea" -> labels(e, depth)
                "fieldset" -> child("legend")?.let { Walk(seen).of(it, Mode.INSIDE, false, false, depth + 1) }
                "figure" -> child("figcaption")?.let { Walk(seen).of(it, Mode.INSIDE, false, false, depth + 1) }
                "table" -> child("caption")?.let { Walk(seen).of(it, Mode.INSIDE, false, false, depth + 1) }
                "optgroup", "option", "track" -> e.attribute("label")
                "iframe" -> e.attribute("title")
                "details" -> null
                else -> if (isCustomElementName(e.localName)) labels(e, depth) else null
            }
        }
        private fun labels(e: KiteElement, depth: Int): String? {
            val all = labelsOf(e)
            if (all.isEmpty()) return null
            return all.joinToString(" ") { l -> if (l in seen) "" else Walk(HashSet(seen)).of(l, Mode.INSIDE, false, true, depth + 1) }.ifBlank { null }
        }

        private fun placeholder(e: KiteElement): String? {
            if (e.isHtml && (e.localName == "textarea" || e.localName == "input" && typeOfInput(e) in WITH_PLACEHOLDER)) e.attribute("placeholder")?.takeIf { it.isNotBlank() }?.let { return it }
            return e.attribute("aria-placeholder")?.takeIf { it.isNotBlank() }
        }

        private fun content(e: KiteElement, inHidden: Boolean, depth: Int, mode: Mode): String {
            val out = StringBuilder()
            pseudo(e, "before", out)
            // A closed `details` shows its summary only.
            for (n in tree.flatChildren(e)) add(n, e, inHidden, depth, out)
            for (o in byIds(e, "aria-owns")) { if (owners[o.attribute("id")] !== e) continue; val t = of(o, Mode.INSIDE, inHidden, false, depth + 1); join(out, t, true) }
            pseudo(e, "after", out)
            return out.toString()
        }
        private fun add(n: KiteNode, parent: KiteElement, inHidden: Boolean, depth: Int, out: StringBuilder) {
            if (n is KiteText) { if (inHidden || !isInvisible(parent)) out.append(style(parent)?.let { TextCase.apply(n.data, it) } ?: n.data); return }
            if (n !is KiteElement) return
            if (n.isHtml("br")) { out.append(' '); return }
            if (n.attribute("id")?.let { owners[it] }.let { it != null && it !== parent }) return
            // A hidden box can hold something that shows.
            val t = if (!inHidden && isInvisible(n) && !isNotRendered(n) && !saysHidden(n)) { val b = StringBuilder(); if (seen.add(n)) for (c in tree.flatChildren(n)) if (c is KiteElement) add(c, n, false, depth + 1, b); b.toString() } else of(n, Mode.INSIDE, inHidden, false, depth + 1)
            join(out, t, isBlock(n))
        }
        private fun join(out: StringBuilder, t: String, isBlock: Boolean) { if (isBlock) out.append(' '); out.append(t); if (isBlock) out.append(' ') }
        private fun isBlock(e: KiteElement): Boolean {
            if (e.isHtml && e.localName in setOf("input", "select", "textarea", "img")) return e.localName != "img"
            val d = style(e)?.word(P.DISPLAY) ?: return !(e.isHtml && e.localName in INLINE)
            // A hidden element has no display of its own, so its kind tells.
            if (d == "none") return !(e.isHtml && e.localName in INLINE)
            return d != "inline" && d != "contents" && !d.startsWith("ruby")
        }
        fun pseudo(e: KiteElement, name: String, out: StringBuilder) {
            val s = tree.shownPseudo(e, name) ?: return
            if (s.word(P.DISPLAY) == "none" || s.word(P.VISIBILITY) != "visible") return
            val content = s[P.CONTENT]
            if (content == Keyword.NORMAL || content == Keyword.NONE) return
            val isBlock = s.word(P.DISPLAY) != "inline"
            // After a slash stands what to read in place of the rest.
            val all = content.spaceItems; val at = all.indexOfFirst { it === Slash }
            val b = StringBuilder()
            for (part in if (at >= 0) all.drop(at + 1) else all) when (part) {
                is StringValue -> b.append(part.text)
                is FunctionValue -> if (part.name == "attr") b.append(part.argument?.let { a -> e.getAttribute(a.toString()) }.orEmpty())
                else -> {}
            }
            join(out, b.toString(), isBlock)
        }
    }

    /** The labels that point at a field or have it inside, in their order. */
    private fun labelsOf(e: KiteElement): List<KiteElement> = labelMap.getOrPut(e.root) {
        val out = HashMap<KiteElement, ArrayList<KiteElement>>()
        for (n in e.root.descendants) if (n is KiteElement && n.isHtml("label")) labeled(n)?.let { out.getOrPut(it) { ArrayList() }.add(n) }
        out
    }[e].orEmpty()
    private val labelMap = HashMap<KiteNode, Map<KiteElement, List<KiteElement>>>()

    companion object {
        private const val SVG = "http://www.w3.org/2000/svg"
        private const val MATH = "http://www.w3.org/1998/Math/MathML"
        private val SPACE = Regex("[ \\t\\n\\r\\u000C]+")
        fun tidy(s: String): String = s.replace(SPACE, " ").trim(' ')

        private val NEVER = setOf("script", "style", "template", "noscript", "head", "title", "meta", "link", "param", "source", "track")
        private val SAME = mapOf("presentation" to "none", "img" to "image", "directory" to "list")
        private val INLINE = setOf("a", "abbr", "b", "bdi", "bdo", "cite", "code", "data", "del", "dfn", "em", "i", "ins", "kbd", "label", "mark", "q", "s", "samp", "small", "span", "strong", "sub", "sup", "time", "u", "var", "img", "slot", "output")
        /** Every role of ARIA 1.3, its graphics and its publishing words that a page can use. */
        val ROLES: Set<String> = ("alert alertdialog application article banner blockquote button caption cell checkbox code columnheader combobox comment complementary contentinfo definition deletion dialog document emphasis feed figure form " +
            "generic grid gridcell group heading image insertion link list listbox listitem log main mark marquee math menu menubar menuitem menuitemcheckbox menuitemradio meter navigation none note option paragraph progressbar radio radiogroup " +
            "region row rowgroup rowheader scrollbar search searchbox sectionfooter sectionheader separator slider spinbutton status strong subscript suggestion superscript switch tab table tablist tabpanel term textbox time timer toolbar tooltip tree treegrid treeitem " +
            "graphics-document graphics-object graphics-symbol doc-abstract doc-acknowledgments doc-afterword doc-appendix doc-backlink doc-biblioentry doc-bibliography doc-biblioref doc-chapter doc-colophon doc-conclusion doc-cover doc-credit doc-credits " +
            "doc-dedication doc-endnote doc-endnotes doc-epigraph doc-epilogue doc-errata doc-example doc-footnote doc-foreword doc-glossary doc-glossref doc-index doc-introduction doc-noteref doc-notice doc-pagebreak doc-pagefooter doc-pageheader doc-pagelist doc-part " +
            "doc-preface doc-prologue doc-pullquote doc-qna doc-subtitle doc-tip doc-toc").split(' ').toSet()
        private val TABLES = setOf("table", "grid", "treegrid")
        private val PARENTS = mapOf(
            "listitem" to setOf("list"), "option" to setOf("listbox", "combobox"), "tab" to setOf("tablist"), "treeitem" to setOf("tree", "treeitem"),
            "menuitem" to setOf("menu", "menubar"), "menuitemcheckbox" to setOf("menu", "menubar"), "menuitemradio" to setOf("menu", "menubar"),
            "row" to TABLES, "rowgroup" to TABLES, "gridcell" to setOf("row"), "columnheader" to setOf("row"), "rowheader" to setOf("row"),
        )
        private val GROUPABLE = setOf("option", "menuitem", "menuitemcheckbox", "menuitemradio", "treeitem")
        private val OWNED = setOf("listitem")
        private val SECTIONS = setOf("article", "aside", "main", "nav", "section")
        private val PART_ROLES = setOf("article", "complementary", "main", "navigation", "region")
        /** What an element says about itself in any role. */
        private val GLOBAL = setOf("aria-atomic", "aria-braillelabel", "aria-brailleroledescription", "aria-busy", "aria-controls", "aria-current", "aria-describedby", "aria-description", "aria-details", "aria-dropeffect", "aria-flowto", "aria-grabbed", "aria-keyshortcuts", "aria-label", "aria-labelledby", "aria-live", "aria-owns", "aria-relevant", "aria-roledescription")
        /** What is inside of these names them. */
        val FROM_CONTENT: Set<String> = setOf("button", "cell", "checkbox", "columnheader", "gridcell", "heading", "link", "menuitem", "menuitemcheckbox", "menuitemradio", "option", "radio", "row", "rowheader", "switch", "tab", "tooltip", "treeitem", "comment", "sectionhead", "doc-backlink", "doc-biblioref", "doc-glossref", "doc-noteref", "graphics-symbol")
        private val NATIVE_CONTENT = setOf("summary", "label", "legend", "caption", "figcaption")
        /** A page cannot name these. */
        private val NAMELESS = setOf("caption", "code", "definition", "deletion", "emphasis", "generic", "insertion", "mark", "none", "paragraph", "strong", "subscript", "suggestion", "superscript", "term", "time")
        private val WITH_PLACEHOLDER = setOf("text", "search", "url", "tel", "email", "password", "number")
    }
}
