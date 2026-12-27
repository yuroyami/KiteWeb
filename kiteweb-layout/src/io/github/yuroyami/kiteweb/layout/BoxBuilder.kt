package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.base.TreeLoop
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*

/** Makes the boxes of the elements and keeps them up to date. */
internal class BoxBuilder(private val styles: StyleTree, private val source: ContentSource, private val clock: Clock) {
    /** What is remembered for an element, in [StyleData.layout]. */
    class Memory { var box: LayoutBox? = null; var childrenChanged = true; var isStale = true; var texts: HashMap<KiteNode, LayoutBox>? = null; /** The boxes of `::marker`, `::before` and `::after`. */ var marker: LayoutBox? = null; var before: LayoutBox? = null; var after: LayoutBox? = null
        /** The styles of the pseudo-elements that the box was made with. */
        var pseudos: List<ComputedStyle?> = emptyList() }

    fun memory(e: KiteElement): Memory { val d = styles.data(e); return d.layout as? Memory ?: Memory().also { d.layout = it } }
    fun boxOf(e: KiteElement): LayoutBox? = ((e.renderData as? StyleData)?.layout as? Memory)?.box
    fun boxOf(t: KiteText): LayoutBox? = styles.flatParent(t)?.let { p -> ((p.renderData as? StyleData)?.layout as? Memory)?.texts?.get(t) }

    /** Elements whose list of children has to be made again. */
    private val pending = LinkedHashSet<KiteElement>()
    var root: LayoutBox? = null
    /** Whether a counter, a quote or a list is on the page, so that the numbers have to be counted. */
    var countsAgain = true
    val counters = Counters(styles, this)

    // ---- What changed ----

    fun childrenChanged(parent: KiteElement) { memory(parent).childrenChanged = true; pending.add(parent) }
    /** [e] gets another kind of box, or none, or its first one. */
    fun kindChanged(e: KiteElement) {
        memory(e).isStale = true
        val p = styles.flatParent(e)
        if (p != null) childrenChanged(p) else pending.add(e)
    }
    fun styleChanged(e: KiteElement, given: ComputedStyle) {
        val m = memory(e)
        val b = m.box
        if (b == null) { if (!m.isStale || given.word(P.DISPLAY) == "contents") kindChanged(e); return }
        val new = shown(e, given)
        val old = b.css
        if (old !== new && isOtherKind(old, new)) { kindChanged(e); return }
        if (pseudos(e) != m.pseudos) childrenChanged(e)
        if (old === new) return
        if (new.counts() || old.counts()) countsAgain = true
        if (old.difference(new) < Effect.LAYOUT) { b.changeStyle(new); restyle(b, m, new); isRepainted = true; return }
        b.changeStyle(new)
        b.markDirty()
        restyle(b, m, new)
    }
    /** Whether a style changed that only the painter looks at. */
    var isRepainted = false
    /** Boxes without an element, and text, take their style from the box around them. */
    private fun restyle(b: LayoutBox, m: Memory, new: ComputedStyle) {
        for (c in b.children) restyleAnonymous(c, b)
        val text = textStyle(new)
        m.texts?.values?.forEach { it.changeStyle(text) }
    }
    private fun pseudos(e: KiteElement): List<ComputedStyle?> = PSEUDOS.map { styles.shownPseudo(e, it) }
    /** Whether another box has to be made, and not only a layout. */
    private fun isOtherKind(a: ComputedStyle, b: ComputedStyle): Boolean {
        for (id in KIND) if (a[id] != b[id]) return true
        val x = LayoutStyle.of(a); val y = LayoutStyle.of(b)
        return x.isFloat != y.isFloat || x.isOutOfFlow != y.isOutOfFlow || x.isMultiColumn != y.isMultiColumn
    }
    /** The style of the box of [e]. The window scrolls in place of the first element or of `body`, and their boxes stay open. */
    private fun shown(e: KiteElement, css: ComputedStyle): ComputedStyle {
        val isTop = e.parent is KiteDocument
        if (!isTop && !(e.isHtml("body") && e.parent === styles.document.documentElement)) return css
        if (css.word(P.OVERFLOW_X) == "visible" && css.word(P.OVERFLOW_Y) == "visible") { if (isTop) windowStyle = null; return css }
        if (isTop) windowStyle = css
        else { val top = styles.shown(e.parent as KiteElement) ?: return css; if (!e.parent!!.let { (it as KiteElement).isHtml("html") } || top.word(P.OVERFLOW_X) != "visible" || top[P.CONTAIN] != Keyword.NONE || css[P.CONTAIN] != Keyword.NONE) return css; bodyStyle = css }
        return css.with(mapOf(P.OVERFLOW_X to VISIBLE, P.OVERFLOW_Y to VISIBLE))
    }
    /** The style whose `overflow` the window takes, or null. */
    private var windowStyle: ComputedStyle? = null
    private var bodyStyle: ComputedStyle? = null
    val scrollStyle: ComputedStyle? get() = windowStyle ?: bodyStyle
    private fun ComputedStyle.counts() = this[P.COUNTER_RESET] != Keyword.NONE || this[P.COUNTER_INCREMENT] != Keyword.NONE || this[P.COUNTER_SET] != Keyword.NONE
    private fun restyleAnonymous(b: LayoutBox, parent: LayoutBox) {
        var x: LayoutBox? = b
        var from = parent
        // Wrappers of tables stand inside of each other, at most four deep.
        while (x != null && x.isAnonymous && x.pseudo == null) { x.changeStyle(from.css.anonymous(x.style.display)); from = x; if (x.children.size != 1) { for (c in x.children) if (c.isAnonymous && c.pseudo == null) c.changeStyle(x.css.anonymous(c.style.display)); break }; x = x.children[0] }
    }
    fun textChanged(t: KiteText) {
        val p = styles.flatParent(t) ?: return
        val b = memory(p).texts?.get(t)
        // Text that begins or ends to be only spaces can appear or go.
        if (b == null || b.textStart > 0 || t.data.isBlankText() != b.text.isBlankText() || t.data.isEmpty()) { childrenChanged(p); return }
        b.text = t.data
        b.markDirty()
    }
    fun removed(n: KiteNode) { if (n is KiteElement) (n.renderData as? StyleData)?.layout = null }

    private fun textStyle(parent: ComputedStyle) = parent.anonymous("inline")

    // ---- Building ----

    suspend fun TreeLoop.update() {
        val top = styles.document.documentElement
        if (top == null) { root = null; pending.clear(); return }
        val old = boxOf(top)
        if (old == null || memory(top).isStale || root == null) {
            val b = build(top)
            root = b?.let { r ->
                // The first box of the page is as big as the window, and the box of the top element stands in it.
                LayoutBox(clock, null, ComputedStyle.initial.anonymous("block").let { if (r.css[P.WRITING_MODE] != it[P.WRITING_MODE]) it.with(mapOf(P.WRITING_MODE to r.css[P.WRITING_MODE], P.DIRECTION to r.css[P.DIRECTION])) else it }, BoxKind.BOX).also { it.children = listOf(r); r.parent = it }
            }
            if (b != null) countsAgain = true
        }
        while (pending.isNotEmpty()) {
            val e = pending.first(); pending.remove(e)
            if (!e.isConnected) continue
            val m = memory(e)
            if (!m.childrenChanged) continue
            countsAgain = true
            val b = m.box
            if (b == null) {
                // `display: contents` has no box, so the children belong to the box around it.
                if (styles.shown(e)?.word(P.DISPLAY) == "contents") styles.flatParent(e)?.let { childrenChanged(it) }
                continue
            }
            m.childrenChanged = false
            fill(b, e)
            b.markDirty()
        }
        raise(top)
        if (countsAgain) { countsAgain = false; counters.count(top) }
    }

    /** The boxes above the page stand beside the box of the top element, each after its `::backdrop`. */
    private val backdrops = HashMap<KiteElement, LayoutBox>()
    private suspend fun TreeLoop.raise(top: KiteElement) {
        val r = root ?: return
        val first = boxOf(top) ?: return
        val all = source.raised
        if (all.isEmpty() && r.children.size == 1) return
        val out = arrayListOf(first)
        for (e in all) {
            if (e === top || !e.isConnected || !isRendered(e)) { memory(e).let { if (it.box != null) { it.box = null; it.isStale = true } }; continue }
            val m = memory(e)
            val b = m.box?.takeIf { !m.isStale } ?: build(e).also { countsAgain = true } ?: continue
            val css = styles.shownPseudo(e, "backdrop")
            if (css != null && css.word(P.DISPLAY) != "none") {
                val old = backdrops[e]
                val shade = if (old != null && !isOtherKind(old.css, css)) old.also { if (it.css !== css) { if (it.css.difference(css) >= Effect.LAYOUT) it.markDirty(); it.changeStyle(css); isRepainted = true } } else LayoutBox(clock, e, css, BoxKind.BOX, "backdrop")
                backdrops[e] = shade; out.add(shade)
            }
            out.add(b)
        }
        backdrops.keys.retainAll(all.toSet())
        if (out == r.children) return
        r.children = out
        for (b in out) b.parent = r
        r.markDirty()
    }
    /** Whether everything around [e] is shown. */
    private fun isRendered(e: KiteElement): Boolean {
        if (styles.shown(e)?.word(P.DISPLAY).let { it == null || it == "none" }) return false
        var x = styles.flatParent(e); var below = e
        while (x != null) {
            if (styles.shown(x)?.word(P.DISPLAY).let { it == null || it == "none" }) return false
            if (x.isHtml("details") && x.attribute("open") == null && x.children.firstOrNull { it is KiteElement && it.isHtml("summary") } !== below) return false
            if (source.isReplaced(x)) return false
            below = x; x = styles.flatParent(x)
        }
        return true
    }
    private fun isRaised(e: KiteElement): Boolean = styles.shown(e)?.get(P.OVERLAY)?.isKeyword("auto") == true && e in source.raised

    private suspend fun TreeLoop.build(e: KiteElement): LayoutBox? {
        val m = memory(e)
        var css = shown(e, styles.shown(e) ?: return null)
        val style = LayoutStyle.of(css)
        m.isStale = false
        if (style.isNone || style.isContents) { m.box = null; return null }
        val control = controlOf(e, css)
        if (control?.type == "select" && css.word(P.APPEARANCE) != "none") {
            // Air around the text, and room for the arrow at its end.
            val isRtl = css.word(P.DIRECTION) == "rtl"; val z = css.zoom
            fun more(id: Int, by: Double) = id to (css[id] as? Dimension).let { Dimension.px((it?.value ?: 0.0) + by * z) }
            css = css.with(mapOf(more(P.PADDING_TOP, 1.0), more(P.PADDING_BOTTOM, 1.0), more(P.PADDING_LEFT, if (isRtl) 16.0 else 4.0), more(P.PADDING_RIGHT, if (isRtl) 4.0 else 16.0)))
        }
        val kind = when {
            control != null -> BoxKind.BOX
            e.isSvg && e.localName == "svg" -> BoxKind.SVG
            e.isHtml("br") -> BoxKind.BREAK
            e.isHtml("wbr") -> BoxKind.WORD_BREAK
            source.isReplaced(e) -> BoxKind.REPLACED
            style.isInlineLevel && (style.inner == Inner.FLOW || style.inner == Inner.RUBY) && style.role != Role.RUBY_TEXT -> BoxKind.INLINE
            else -> BoxKind.BOX
        }
        val content = css[P.CONTENT].spaceItems
        val picture = content.singleOrNull()?.let { source.isImage(it) } == true
        val b = LayoutBox(clock, e, css, if (picture) BoxKind.REPLACED else kind)
        b.control = control
        if (style.role == Role.TABLE_CELL && e.isHtml) {
            b.columnSpan = (e.attribute("colspan")?.trim()?.toIntOrNull() ?: 1).coerceIn(1, 1000)
            b.rowSpan = (e.attribute("rowspan")?.trim()?.toIntOrNull() ?: 1).coerceIn(0, 65534)
        }
        if (e.isHtml && (e.localName == "col" || e.localName == "colgroup")) b.columnSpan = (e.attribute("span")?.trim()?.toIntOrNull() ?: 1).coerceIn(1, 1000)
        m.box?.let { b.scrollX = it.scrollX; b.scrollY = it.scrollY }
        m.box = b
        m.childrenChanged = false
        if (b.kind == BoxKind.BOX || b.kind == BoxKind.INLINE) fill(b, e)
        return b
    }

    /** Makes the list of children of [b], the box of [e]. Boxes that fit are used again. */
    private suspend fun TreeLoop.fill(b: LayoutBox, e: KiteElement) {
        val out = ArrayList<LayoutBox>()
        val control = b.control
        if (control != null && control.type != "button" && control.type != "list" || control != null && e.isHtml("input")) {
            if (control.type == "file") styles.shownPseudo(e, "file-selector-button")?.let { own ->
                val s = own.with(mapOf((if (b.css.word(P.DIRECTION) == "rtl") P.MARGIN_LEFT else P.MARGIN_RIGHT) to Dimension.px(4 * b.css.zoom)))
                val button = LayoutBox(clock, e, s, BoxKind.BOX, "file-selector-button"); button.control = Control("button", 0, 0)
                adopt(button, arrayListOf(LayoutBox(clock, null, textStyle(s), BoxKind.TEXT, "text").also { it.text = if (e.attribute("multiple") != null) "Choose Files" else "Choose File"; it.isGenerated = true }))
                out.add(button)
            }
            source.controlText(e)?.let { t -> out.add(LayoutBox(clock, null, textStyle((if (source.isHint(e)) styles.shownPseudo(e, "placeholder") else null) ?: b.css), BoxKind.TEXT, "control").also { it.text = t; it.isGenerated = true }) }
        } else {
            b.marker = null
            val memory = memory(e)
            memory.pseudos = pseudos(e); memory.marker = null; memory.before = null; memory.after = null
            if (b.style.isListItem) marker(e, b)?.let { m -> memory.marker = m; if (b.css.word(P.LIST_STYLE_POSITION) == "inside" || b.kind == BoxKind.INLINE) out.add(m) else { m.parent = b; b.marker = m } }
            pseudo(e, "before", out)
            gather(e, out)
            pseudo(e, "after", out)
        }
        b.legend = null
        if (b.kind == BoxKind.BOX && e.isHtml("fieldset")) out.firstOrNull { it.element?.isHtml("legend") == true && !it.style.isOutOfFlow && !it.style.isFloat }?.let { out.remove(it); it.parent = b; b.legend = it }
        b.firstLine = if (b.kind == BoxKind.BOX) styles.shownPseudo(e, "first-line") else null
        adopt(b, out)
        if (b.kind == BoxKind.BOX && !b.style.inner.let { it == Inner.FLEX || it == Inner.GRID || it == Inner.TABLE || it == Inner.OLD_BOX }) styles.shownPseudo(e, "first-letter")?.let { firstLetter(b, it) }
    }

    /** The boxes of the children in the flat tree, through `display: contents`. */
    private suspend fun TreeLoop.gather(e: KiteElement, out: ArrayList<LayoutBox>) {
        val m = memory(e)
        val css = styles.shown(e) ?: return
        val texts = HashMap<KiteNode, LayoutBox>()
        val children = if (e.isHtml("details") && e.attribute("open") == null) styles.flatChildren(e).filter { it is KiteElement && it.isHtml("summary") }.take(1) else styles.flatChildren(e)
        for (n in children) {
            if (n is KiteText) {
                if (n.data.isEmpty()) continue
                val t = m.texts?.get(n) ?: LayoutBox(clock, n, textStyle(css), BoxKind.TEXT)
                if (t.text != n.data || t.textStart != 0) { t.text = n.data; t.textStart = 0; t.markDirty() }
                texts[n] = t
                out.add(t)
            } else if (n is KiteElement) {
                if (isRaised(n)) continue
                val cm = memory(n)
                val known = cm.box
                if (known != null && !cm.isStale) { out.add(known); continue }
                val s = styles.shown(n) ?: continue
                if (s.word(P.DISPLAY) == "contents") {
                    cm.isStale = false; cm.childrenChanged = false; cm.box = null
                    pseudo(n, "before", out)
                    nest { gather(n, out) }
                    pseudo(n, "after", out)
                } else nest { build(n) }?.let { out.add(it) }
            }
        }
        m.texts = texts.ifEmpty { null }
    }

    private fun pseudo(e: KiteElement, name: String, out: ArrayList<LayoutBox>) {
        val css = styles.shownPseudo(e, name) ?: return
        val content = css[P.CONTENT]
        if (content == Keyword.NORMAL || content == Keyword.NONE) return
        val style = LayoutStyle.of(css)
        if (style.isNone) return
        val b = LayoutBox(clock, e, css, if (style.isInlineLevel && style.inner == Inner.FLOW) BoxKind.INLINE else BoxKind.BOX, name)
        val inside = generated(content, css, e)
        if (style.isListItem) marker(e, b)?.let { if (css.word(P.LIST_STYLE_POSITION) == "inside") inside.add(0, it) else { it.parent = b; b.marker = it } }
        if (style.isContents) { b.children = inside; out.addAll(inside); remember(e, name, b); return }
        remember(e, name, b)
        adopt(b, inside)
        out.add(b)
    }

    private fun remember(e: KiteElement, name: String, b: LayoutBox) { if (name == "before") memory(e).before = b else memory(e).after = b }

    /** The boxes for `content`. Counters and quotes get their text later, when all are counted. */
    private fun generated(content: CssValue, css: ComputedStyle, e: KiteElement): ArrayList<LayoutBox> {
        val out = ArrayList<LayoutBox>()
        for (part in content.spaceItems) {
            if (part === Slash) break
            if (source.isImage(part)) { out.add(LayoutBox(clock, null, textStyle(css).with(mapOf(P.CONTENT to part)), BoxKind.REPLACED, "image")); continue }
            val t = LayoutBox(clock, null, textStyle(css), BoxKind.TEXT, "text")
            t.isGenerated = true
            when (part) {
                is StringValue -> t.text = part.text
                is FunctionValue -> if (part.name == "attr") t.text = part.argument?.let { a -> e.getAttribute(a.toString()) } ?: "" else t.waits = part
                is Keyword -> t.waits = part
                else -> continue
            }
            out.add(t)
        }
        return out
    }

    private fun marker(e: KiteElement, item: LayoutBox): LayoutBox? {
        val css = styles.shownPseudo(e, "marker") ?: item.css.anonymous("inline")
        val content = css[P.CONTENT]
        if (content == Keyword.NONE) return null
        val isInside = item.css.word(P.LIST_STYLE_POSITION) == "inside" || item.kind == BoxKind.INLINE
        val b = LayoutBox(clock, null, css.with(mapOf(P.DISPLAY to Keyword.of(if (isInside) "inline" else "inline-block"), P.WHITE_SPACE_COLLAPSE to Keyword.of("preserve"), P.TEXT_WRAP_MODE to Keyword.of("nowrap"), P.TEXT_TRANSFORM to Keyword.NONE, P.TEXT_INDENT to Dimension.ZERO)), if (isInside) BoxKind.INLINE else BoxKind.BOX, "marker")
        val inside: ArrayList<LayoutBox>
        if (content != Keyword.NORMAL) inside = generated(content, css, e)
        else {
            val image = item.css[P.LIST_STYLE_IMAGE]
            val type = item.css[P.LIST_STYLE_TYPE]
            if (source.isImage(image) && source.natural(image) != null) inside = arrayListOf(LayoutBox(clock, null, textStyle(b.css).with(mapOf(P.CONTENT to image, P.MARGIN_RIGHT to Dimension.px(7.0))), BoxKind.REPLACED, "image"))
            else if (type == Keyword.NONE) return null
            else if ((type as? Keyword ?: type as? Ident)?.toString().let { it in SYMBOLS }) {
                var s = textStyle(b.css)
                if (isInside) {
                    val z = css.zoom; val isOpen = type.toString().startsWith("disclosure"); val isRtl = css.word(P.DIRECTION) == "rtl"
                    val before = Dimension.px(if (isOpen) 0.0 else -z); val after = Dimension.px(if (isOpen) css.fontSize * 0.4 else css.fontSize)
                    s = s.with(mapOf(P.MARGIN_LEFT to if (isRtl) after else before, P.MARGIN_RIGHT to if (isRtl) before else after))
                }
                inside = arrayListOf(LayoutBox(clock, null, s, BoxKind.REPLACED, "symbol").also { it.text = type.toString() })
            } else {
                val t = LayoutBox(clock, null, textStyle(b.css), BoxKind.TEXT, "text"); t.isGenerated = true
                if (type is StringValue) t.text = type.text else t.waits = type
                inside = arrayListOf(t)
            }
        }
        adopt(b, inside)
        return b
    }

    // ---- Boxes that no element stands for ----

    /** Gives [b] its children, with the boxes around them that CSS asks for. */
    private fun adopt(b: LayoutBox, raw: List<LayoutBox>) {
        val old = b.children
        val s = b.style
        var list: List<LayoutBox> = raw
        list = when {
            s.inner == Inner.TABLE -> TableRepair.table(b, list)
            s.role == Role.TABLE_ROW_GROUP || s.role == Role.TABLE_HEADER_GROUP || s.role == Role.TABLE_FOOTER_GROUP -> TableRepair.group(b, list)
            s.role == Role.TABLE_ROW -> TableRepair.row(b, list)
            s.role == Role.TABLE_COLUMN_GROUP -> list.filter { it.style.role == Role.TABLE_COLUMN }
            s.role == Role.TABLE_COLUMN -> emptyList()
            else -> TableRepair.outside(b, list)
        }
        b.hasInlineChildren = false
        if (b.kind == BoxKind.BOX && s.inner != Inner.TABLE && s.role.let { it == Role.NONE || it == Role.TABLE_CELL || it == Role.TABLE_CAPTION || it == Role.RUBY_TEXT }) {
            val isItems = s.inner == Inner.FLEX || s.inner == Inner.GRID || s.inner == Inner.OLD_BOX && b.css.word(P.WEBKIT_LINE_CLAMP) == "none"
            if (isItems) list = wrapRuns(b, list, always = true)
            else if (list.any { !it.isInlineLevel && !it.style.isOutOfFlow && !it.style.isFloat }) list = wrapRuns(b, list, always = false)
            else {
                // Only lines, or only boxes that are out of the flow.
                b.hasInlineChildren = list.any { it.isInlineLevel && !(it.isText && it.text.isBlankText() && !it.style.keepsSpaces && !it.style.keepsLines) }
                if (!b.hasInlineChildren) list = list.filter { !it.isInlineLevel }
            }
        }
        // A box of the same kind around the same children is still the old one, with all that it knows.
        for (c in list) c.parent = b
        b.children = if (list.size == old.size && list.indices.all { list[it] === old[it] }) old else list
        b.inline = null
    }

    /** Puts each run of text and inline boxes into a block. Runs of nothing but spaces go away. */
    private fun wrapRuns(b: LayoutBox, list: List<LayoutBox>, always: Boolean): List<LayoutBox> {
        val out = ArrayList<LayoutBox>()
        val run = ArrayList<LayoutBox>()
        fun flush() {
            if (run.isEmpty()) return
            val isEmpty = run.none { it.isInlineLevel && !(it.isText && it.text.isBlankText() && (always || !it.style.keepsSpaces && !it.style.keepsLines)) }
            if (isEmpty) out.addAll(run.filter { !it.isInlineLevel }) else out.add(wrap(b, "block", run.toList()).also { it.hasInlineChildren = true })
            run.clear()
        }
        for (c in list) {
            val joins = if (always) c.isText || c.kind == BoxKind.INLINE || c.kind == BoxKind.BREAK || c.kind == BoxKind.WORD_BREAK else c.isInlineLevel || (c.style.isFloat || c.style.isOutOfFlow) && run.isNotEmpty()
            if (joins) run.add(c) else { flush(); out.add(c) }
        }
        flush()
        return out
    }

    private fun wrap(parent: LayoutBox, display: String, children: List<LayoutBox>): LayoutBox {
        val same = parent.children.firstOrNull { it.isAnonymous && it.pseudo == null && it.style.display == display && it.children.size == children.size && it.children.indices.all { i -> it.children[i] === children[i] } }
        if (same != null) { for (c in children) c.parent = same; return same }
        val b = LayoutBox(clock, null, parent.css.anonymous(display), BoxKind.BOX)
        b.children = children
        for (c in children) c.parent = b
        return b
    }

    // ---- The first letter ----

    private fun firstLetter(b: LayoutBox, css: ComputedStyle) {
        var at: LayoutBox = b
        // The first text in the first line, not inside of another block with a layout of its own.
        while (true) {
            val c = at.children.firstOrNull { c -> !(c.isText && c.text.isBlankText()) && !c.style.isOutOfFlow && !c.style.isFloat && c.pseudo != "marker" } ?: return
            if (c.isText) { at = c; break }
            if (c.isAtomic || c.style.inner != Inner.FLOW && !(c === b)) return
            at = c
        }
        if (at.pseudo == "letter") return
        val t = at.text
        var i = 0
        while (i < t.length && (t[i].isWhitespace())) i++
        val start = i
        fun isMark(c: Char) = when (c.category) {
            CharCategory.START_PUNCTUATION, CharCategory.END_PUNCTUATION, CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION, CharCategory.OTHER_PUNCTUATION -> true
            else -> false
        }
        while (i < t.length && isMark(t[i])) i++
        if (i >= t.length || t[i].isWhitespace()) return
        i += if (t[i].isHighSurrogate() && i + 1 < t.length) 2 else 1
        while (i < t.length && t[i].category.let { it == CharCategory.NON_SPACING_MARK || it == CharCategory.COMBINING_SPACING_MARK || it == CharCategory.ENCLOSING_MARK }) i++
        while (i < t.length && isMark(t[i])) i++
        val parent = at.parent!!
        val floats = css.word(P.FLOAT) != "none"
        val box = LayoutBox(clock, null, if (floats) css.with(mapOf(P.DISPLAY to Keyword.of("block"))) else css.with(mapOf(P.DISPLAY to Keyword.of("inline"))), if (floats) BoxKind.BOX else BoxKind.INLINE, "first-letter")
        val letter = LayoutBox(clock, at.node, textStyle(box.css), BoxKind.TEXT, "letter")
        letter.text = t.substring(start, i); letter.textStart = start; letter.isGenerated = at.isGenerated
        box.children = listOf(letter); letter.parent = box; box.parent = parent; box.hasInlineChildren = floats
        at.text = t.substring(i); at.textStart += i
        val list = ArrayList(parent.children)
        list.add(list.indexOf(at), box)
        parent.children = list
        parent.inline = null
    }

    // ---- Controls ----

    private fun controlOf(e: KiteElement, css: ComputedStyle): Control? {
        if (!e.isHtml) return null
        return when (e.localName) {
            "input" -> {
                val type = e.attribute("type")?.lowercase() ?: "text"
                when (type) {
                    "hidden", "image" -> null
                    "checkbox", "radio" -> Control(type, 0, 0)
                    "button", "submit", "reset" -> Control("button", 0, 0)
                    "color", "range", "file" -> Control(type, 0, 0)
                    else -> Control("text", e.attribute("size")?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 20, 1)
                }
            }
            "textarea" -> Control("textarea", e.attribute("cols")?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 20, e.attribute("rows")?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 2)
            "select" -> { val rows = e.attribute("size")?.trim()?.toIntOrNull() ?: 0; if (rows > 1 || e.attribute("multiple") != null) Control("list", 0, if (rows > 0) rows else 4) else Control("select", 0, 0) }
            "button" -> Control("button", 0, 0)
            "progress", "meter" -> if (css.word(P.APPEARANCE) == "none") null else Control(e.localName, 0, 0)
            else -> null
        }
    }
}

private val PSEUDOS = listOf("before", "after", "marker", "first-letter", "first-line")
private val SYMBOLS = setOf("disc", "circle", "square", "disclosure-open", "disclosure-closed")
private val VISIBLE = Keyword.of("visible")
/** Properties that decide which boxes there are. */
private val KIND = intArrayOf(P.DISPLAY, P.CONTENT, P.LIST_STYLE_POSITION, P.LIST_STYLE_TYPE, P.LIST_STYLE_IMAGE, P.APPEARANCE, P.WRITING_MODE, P.WEBKIT_LINE_CLAMP, P.OVERLAY)

internal fun String.isBlankText(): Boolean { for (c in this) if (c != ' ' && c != '\n' && c != '\t' && c != '\r' && c != '\u000C') return false; return true }

/** The boxes that a table needs around parts that stand alone (CSS 2.1, 17.2.1). */
internal object TableRepair {
    private fun isBlank(b: LayoutBox) = b.isText && b.text.isBlankText()
    private fun isGroup(r: Role) = r == Role.TABLE_ROW_GROUP || r == Role.TABLE_HEADER_GROUP || r == Role.TABLE_FOOTER_GROUP

    /** Runs of children for which [fits] says no go into a box with [display]. Spaces at their ends go away. */
    private fun wrapOthers(parent: LayoutBox, list: List<LayoutBox>, display: String, fits: (LayoutBox) -> Boolean, inner: (LayoutBox, List<LayoutBox>) -> List<LayoutBox>): List<LayoutBox> {
        if (list.all(fits)) return list
        val out = ArrayList<LayoutBox>()
        var run = ArrayList<LayoutBox>()
        fun flush() {
            while (run.isNotEmpty() && isBlank(run.last())) run.removeAt(run.size - 1)
            while (run.isNotEmpty() && isBlank(run.first())) run.removeAt(0)
            if (run.isNotEmpty()) {
                // The content is repaired first, so that an old box with the same content is found.
                val probe = LayoutBox(parent.clock, null, parent.css.anonymous(display), BoxKind.BOX)
                val old = parent.children.firstOrNull { it.isAnonymous && it.style.display == display && contains(it, run) }
                if (old != null) out.add(old)
                else { probe.children = inner(probe, run); for (c in probe.children) c.parent = probe; out.add(probe) }
            }
            run = ArrayList()
        }
        for (c in list) if (fits(c)) { flush(); out.add(c) } else run.add(c)
        flush()
        for (c in out) c.parent = parent
        return out
    }
    private fun contains(b: LayoutBox, run: List<LayoutBox>): Boolean {
        val all = ArrayList<LayoutBox>()
        fun leaves(x: LayoutBox) { for (c in x.children) if (c.isAnonymous && c.pseudo == null) leaves(c) else all.add(c) }
        leaves(b)
        return all.size == run.size && all.indices.all { all[it] === run[it] }
    }

    fun table(t: LayoutBox, list: List<LayoutBox>): List<LayoutBox> =
        wrapOthers(t, list, "table-row-group", { val r = it.style.role; isGroup(r) || r == Role.TABLE_CAPTION || r == Role.TABLE_COLUMN || r == Role.TABLE_COLUMN_GROUP || it.style.isOutOfFlow && !it.isText }) { g, run -> group(g, run) }
    fun group(g: LayoutBox, list: List<LayoutBox>): List<LayoutBox> =
        wrapOthers(g, list, "table-row", { it.style.role == Role.TABLE_ROW || it.style.isOutOfFlow && !it.isText }) { r, run -> row(r, run) }
    fun row(r: LayoutBox, list: List<LayoutBox>): List<LayoutBox> =
        wrapOthers(r, list, "table-cell", { it.style.role == Role.TABLE_CELL || it.style.isOutOfFlow && !it.isText }) { c, run -> cell(c, run) }
    private fun cell(c: LayoutBox, run: List<LayoutBox>): List<LayoutBox> {
        if (run.none { !it.isInlineLevel && !it.style.isOutOfFlow && !it.style.isFloat }) { c.hasInlineChildren = run.any { it.isInlineLevel }; return run }
        val out = ArrayList<LayoutBox>(); var line = ArrayList<LayoutBox>()
        fun flush() { if (line.any { !isBlank(it) }) out.add(LayoutBox(c.clock, null, c.css.anonymous("block"), BoxKind.BOX).also { b -> b.children = line; b.hasInlineChildren = true; for (x in line) x.parent = b }); line = ArrayList() }
        for (x in run) if (x.isInlineLevel) line.add(x) else { flush(); out.add(x) }
        flush()
        return out
    }

    /** Parts of a table outside of a table get one around them. */
    fun outside(b: LayoutBox, list: List<LayoutBox>): List<LayoutBox> {
        fun isPart(x: LayoutBox) = x.style.role.let { it != Role.NONE && it != Role.RUBY_BASE && it != Role.RUBY_TEXT } && !x.style.isOutOfFlow && !x.style.isFloat && !x.isReplaced
        if (list.none(::isPart)) return list
        val out = ArrayList<LayoutBox>()
        val inline = b.kind == BoxKind.INLINE || list.any { it.isInlineLevel && !isBlank(it) }
        var i = 0
        while (i < list.size) {
            if (!isPart(list[i])) { out.add(list[i++]); continue }
            var end = i + 1
            var k = end
            // Spaces between two parts belong to neither.
            while (k < list.size && (isPart(list[k]) || isBlank(list[k]))) { if (isPart(list[k])) end = k + 1; k++ }
            val run = list.subList(i, end)
            val display = if (inline && b.kind == BoxKind.INLINE) "inline-table" else "table"
            val old = b.children.firstOrNull { it.isAnonymous && it.style.display == display && contains(it, run.filter { x -> !isBlank(x) }) }
            out.add(old ?: LayoutBox(b.clock, null, b.css.anonymous(display), BoxKind.BOX).also { t -> t.children = table(t, run.filter { x -> !isBlank(x) }); for (c in t.children) c.parent = t })
            i = end
        }
        return out
    }
}
