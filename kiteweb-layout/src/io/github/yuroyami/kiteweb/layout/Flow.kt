package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.css.*

/** Blocks from top to bottom and lines (CSS 2.1, 9.4). All places are in the direction of the box. */
internal class Flow(e: Engine, box: LayoutBox, s: Space) : Frame(e, box, s) {
    private val isRoot = box.isFlowRoot || s.floats == null
    val floats: Floats = if (isRoot) Floats() else s.floats!!
    private val mark = floats.count
    /** The line-left side of the border box in the flow root. */
    val left = if (isRoot) 0 else s.flowInline

    // Where the top of the box is in the flow root. It is open while only margins came by.
    var isPlaced = false; private set
    var top = 0; private set
    /** The place of the next thing in the box, without the margins that wait in [strut]. */
    var at = 0
    var strut = Strut.ZERO
    private var forced = s.forcedBlock
    /** The top that floats were placed by while the real one was open. */
    private var guess = INDEFINITE
    private var retry = INDEFINITE
    private var meetsFloats = false

    /** The size for percentages of the children. */
    private var childBlock = INDEFINITE
    private var percentBlock = INDEFINITE
    var pages: Pages? = null
    var token: BreakToken? = null
    var clamp: Clamp? = null
    private val consumed get() = s.token?.consumed ?: 0

    val contentLeft get() = left + if (d.isRtl) bp.inlineEnd else bp.inlineStart
    val contentRight get() = contentLeft + contentInline
    /** A place on the line-left axis of the flow root as an inline offset of this box, for something [width] wide. */
    fun inlineAt(x: Int, width: Int) = if (d.isRtl) left + inlineSize - x - width else x - left

    /** The place in the flow root where the next margin starts. */
    private fun base() = if (isPlaced) top + at else s.flowBlock
    fun next() = base() + strut.sum
    private fun floatTop(): Int = if (isPlaced) next() else (if (forced != INDEFINITE) forced else next()).also { guess = it }

    fun place(y: Int): Boolean {
        if (isPlaced) return true
        isPlaced = true; top = y; strut = Strut.ZERO
        if (guess != INDEFINITE && guess != y) { retry = y; return false }
        return true
    }

    suspend fun run(): Result {
        var tries = 0
        while (true) {
            val r = attempt()
            if (r != null) return r
            forced = retry; retry = INDEFINITE; guess = INDEFINITE
            floats.reset(mark); placed.clear(); found.clear(); isPlaced = false; at = 0; strut = Strut.ZERO; firstBaseline = INDEFINITE; lastBaseline = INDEFINITE; meetsFloats = false; token = null
            // A second surprise means that the place hangs on itself. The last guess stays.
            if (++tries > 2) { isPlaced = true; top = forced }
        }
    }

    private suspend fun attempt(): Result? {
        inlineSize = if (s.fixedInline != INDEFINITE) maxOf(s.fixedInline, bp.inline) else e.inlineSize(box, s, bp)
        val known = if (s.fixedBlock != INDEFINITE || !st.blockSize(d).isAuto || s.fillsBlock || e.ratio(box) > 0) e.blockSize(box, s, bp, inlineSize, INDEFINITE) else INDEFINITE
        childBlock = if (known == INDEFINITE || s.fixedBlock != INDEFINITE && !s.isFixedBlockDefinite) INDEFINITE else known - bp.block
        percentBlock = if (childBlock != INDEFINITE) childBlock else if (box.isAnonymous && box.pseudo == null && box.style.role == Role.NONE && box.parent != null && !s.direction.isAcross(d)) s.percentBlock
            else if (e.isQuirks && box.style.role == Role.NONE && !st.isOutOfFlow && !box.isAtomic) s.percentBlock else INDEFINITE
        val p = s.pages
        pages = if (p == null || box.direction.isAcross(s.direction)) null else p
        clamp = if (box.css.word(P.WEBKIT_LINE_CLAMP).isEmpty() && st.inner == Inner.OLD_BOX) Clamp((box.css[P.WEBKIT_LINE_CLAMP] as? NumberValue)?.value?.toInt() ?: Int.MAX_VALUE) else s.clamp
        val start = if (s.token == null) bp.blockStart else 0
        if (isRoot) { isPlaced = true; top = 0; at = start }
        else {
            strut = s.margin
            if (start > 0 || s.token != null) { if (!isPlaced && !place(next())) return null; strut = Strut.ZERO; at = start }
        }
        val height = e.controlHeight(box)
        if (box.control?.type.let { it == "checkbox" || it == "radio" || it == "range" || it == "color" || it == "progress" || it == "meter" }) at += height ?: 0
        else if (box.hasInlineChildren) { if (!Lines(this).run()) return null }
        else blocks(s.token)?.let { return null }
        if (retry != INDEFINITE) return null
        return finish(known, start, height)
    }

    // ---- Children ----

    /** Lays out the block children. Gives a value when the layout has to start again. */
    private suspend fun blocks(from: BreakToken?): Unit? {
        val children = box.children
        var i = 0
        if (from != null) {
            // Children that did not end on the page before.
            for (t in from.children) { if (!block(t.box, t)) return Unit; token?.let { token = BreakToken(box, 0, listOf(it), from.next, isForced = it.isForced); return null } }
            i = from.next
            cutsMargin = !from.isForced && from.across == null && from.children.isEmpty()
        }
        while (i < children.size) {
            val c = children[i]
            if (c.style.isOutOfFlow) { outOfFlow(c); i++; continue }
            if (c.style.isFloat) {
                val p = pages
                if (p != null && isPlaced) {
                    val f = measureFloat(c); val y = floatTop() - top
                    if (p.used + y > 0 && y + f.block > p.size - p.used) { p.measure?.let { it.shortage = minOf(it.shortage, y + f.block - (p.size - p.used)); it.breaks++ }; token = BreakToken(box, 0, emptyList(), i); return null }
                }
                float(c); i++; continue
            }
            if (clamp?.isDone == true) { i++; continue }
            if (pages?.spans == true && c.css.word(P.COLUMN_SPAN) == "all") { token = BreakToken(box, 0, emptyList(), i + 1, across = c); return null }
            if (i > 0 && breaksBefore(children, i) && canBreakHere()) { token = BreakToken(box, 0, emptyList(), i, isForced = true); return null }
            if (!block(c, null)) return Unit
            if (retry != INDEFINITE) return Unit
            val t = token
            if (t != null) { token = if (t.isBefore) BreakToken(box, 0, emptyList(), i, isForced = t.isForced) else BreakToken(box, 0, listOf(t), i + 1, isForced = t.isForced); return null }
            i++
        }
        return null
    }
    /** Set after a break that nobody asked for: the margin of the next child goes away. */
    private var cutsMargin = false
    private fun canBreakHere() = pages != null && (pages!!.used + at > 0)
    private fun breaksBefore(c: List<LayoutBox>, i: Int) = pages != null && (c[i].css.word(P.BREAK_BEFORE) in FORCED || c[i - 1].css.word(P.BREAK_AFTER) in FORCED)

    fun outOfFlow(c: LayoutBox, inline: Int = bp.inlineStart, holder: LayoutBox? = null, edge: Seeker.Edge = Seeker.Edge.START) {
        found.add(Found(c, inline, if (isPlaced) at + strut.sum else next(), edge, holder = holder, isAbsolute = !isPlaced))
    }

    /** Puts a float as high and as far to its side as it goes, and not above [y]. */
    suspend fun float(c: LayoutBox, y: Int = floatTop()): Floats.Item {
        meetsFloats = true
        val f = measureFloat(c)
        return putFloat(c, f, y)
    }
    class Floating(val result: Result, val margins: Edges, val inline: Int, val block: Int)
    suspend fun measureFloat(c: LayoutBox): Floating {
        val m = c.style.margins(d, contentInline)
        val r = e.layout(c, Space(d, contentInline, childBlock, contentInline, percentBlock))
        return Floating(r, m, d.inline(r.fragment.width, r.fragment.height) + m.inline, d.block(r.fragment.width, r.fragment.height) + m.block)
    }
    fun putFloat(c: LayoutBox, f: Floating, from: Int): Floats.Item {
        val isLeft = c.style.floatsLeft(d)
        var y = maxOf(from, floats.last)
        if (c.style.clears) y = maxOf(y, floats.clear(c.style.clearsLeft(d), c.style.clearsRight(d)))
        val gap = floats.find(contentLeft, contentRight, y, f.inline.atLeastZero(), 1)
        val x = if (isLeft) gap.left else gap.right - f.inline
        // A float with negative margins still ends where it starts.
        val item = Floats.Item(x, gap.top, maxOf(x + f.inline, x), maxOf(gap.top + f.block, gap.top), isLeft, shapeOf(c, f))
        floats.add(item)
        val lineLeftMargin = if (d.isRtl) f.margins.inlineEnd else f.margins.inlineStart
        val w = f.inline - f.margins.inline
        placed.add(Placed(f.result.fragment, inlineAt(x + lineLeftMargin, w), gap.top + f.margins.blockStart, true, c))
        return item
    }
    private fun shapeOf(c: LayoutBox, f: Floating): FloatShape? { val v = c.css[P.SHAPE_OUTSIDE]; return if (v == Keyword.NONE) null else FloatShapes.of(e, c, v, f, d) }

    /** Lays out a block in the flow. False when all of this has to start again. */
    suspend fun block(c: LayoutBox, from: BreakToken?): Boolean {
        val m = c.style.margins(d, contentInline)
        val before = strut
        if (from == null) strut = strut.add(if (cutsMargin) 0 else m.blockStart)
        cutsMargin = false
        val y = next()
        val clear = if (c.style.clears && from == null) floats.clear(c.style.clearsLeft(d), c.style.clearsRight(d)) else -MAX_UNITS
        if (c.style.clears && floats.count > 0) meetsFloats = true
        val isNewRoot = c.isFlowRoot || c.direction.isAcross(d)
        val childPages = pages
        val fillsInline = c.style.role == Role.NONE && c.style.inner != Inner.TABLE && !c.isReplaced && c.control == null || c.style.role == Role.TABLE_CAPTION
        if (isNewRoot) {
            var top = maxOf(y, clear)
            if (clear > y) { strut = before; if (!place(next())) return false } else if (!place(y)) return false
            var result: Result
            var inline: Int; var x: Int
            val lm = if (d.isRtl) m.inlineEnd else m.inlineStart; val rm = m.inline - lm
            val hasFloats = floats.reachesBelow(top)
            if (hasFloats) meetsFloats = true
            var need = 0; var tall = 1
            var guard = 0
            while (true) {
                val gap = if (hasFloats) floats.find(contentLeft, contentRight, top, 0, tall) else Floats.Gap(contentLeft, contentRight, top, MAX_UNITS)
                // Margins lie on the floats or on the edge of the container, whichever is nearer.
                val from0 = maxOf(gap.left, contentLeft + lm); val to = minOf(gap.right, contentRight - rm)
                val isFree = gap.left <= contentLeft && gap.right >= contentRight
                val room = if (isFree) contentInline else (to - from0).atLeastZero() + m.inline
                val space = Space(d, room, childBlock, contentInline, percentBlock, fills = fillsInline, pages = childPages?.let { it.at(it.used + gap.top - this.top, false) }, token = from, clamp = clamp)
                result = e.layout(c, space)
                inline = d.inline(result.fragment.width, result.fragment.height)
                tall = maxOf(d.block(result.fragment.width, result.fragment.height), 1)
                need = inline
                top = gap.top
                if (isFree || need <= to - from0 && top + tall <= gap.bottom || ++guard > 200) { x = alignInline(c, inline, m, if (isFree) contentLeft else from0 - lm, if (isFree) contentRight else to + rm); break }
                if (need <= to - from0) {
                    // Too tall for this place: a float further down is in the way.
                    val g2 = floats.find(contentLeft, contentRight, top, 0, tall)
                    val f2 = maxOf(g2.left, contentLeft + lm); val t2 = minOf(g2.right, contentRight - rm)
                    if (t2 - f2 >= need) { x = alignInline(c, inline, m, f2 - lm, t2 + rm); break }
                }
                val g = floats.find(contentLeft, contentRight, top, minOf(need + (lm).atLeastZero() * 0, contentInline), 1)
                top = if (g.top > top) g.top else nextFloatEnd(top)
                tall = 1
            }
            val rel = top - this.top
            if (moved(c, result, rel, from)) return true
            putChild(c, result, inlineAt(x, inline), rel)
            at = rel + d.block(result.fragment.width, result.fragment.height)
            strut = Strut.ZERO.add(m.blockEnd)
            token = result.token
            return true
        }
        val isCleared = clear > y
        if (isCleared) { strut = before; if (!place(next())) return false }
        val childInline = e.inlineSize(c, Space(d, contentInline, childBlock, contentInline, percentBlock, fills = fillsInline), e.edges(c, contentInline))
        val x = alignInline(c, childInline, m, contentLeft, contentRight)
        fun space(forcedAt: Int) = Space(d, contentInline, childBlock, contentInline, percentBlock, fixedInline = childInline, fills = true, margin = if (isCleared || from != null) Strut.ZERO else strut, flowInline = x, flowBlock = if (isCleared) clear else base(), floats = floats, forcedBlock = forcedAt,
            pages = childPages?.let { it.at(it.used + if (isPlaced) (if (isCleared) clear - top else at + strut.sum) else 0) }, token = from, clamp = clamp)
        val count = floats.count
        var r = e.layout(c, space(if (!isPlaced && forced != INDEFINITE) forced else INDEFINITE))
        if (r.meetsFloats) meetsFloats = true
        if (r.flowBlock != INDEFINITE) {
            if (!place(r.flowBlock)) return false
            val rel = r.flowBlock - top
            if (moved(c, r, rel, from)) { floats.reset(count); return true }
            putChild(c, r, inlineAt(x, childInline), rel)
            at = rel + d.block(r.fragment.width, r.fragment.height)
            strut = r.end.add(m.blockEnd)
            token = r.token
        } else {
            val own = (if (isCleared) clear else base()) + r.end.sum
            if (r.retry != INDEFINITE && r.retry != own && isPlaced) { floats.reset(count); r = e.layout(c, space(own)) }
            else if (r.retry != INDEFINITE && !isPlaced) guess = r.retry
            if (isPlaced) putChild(c, r, inlineAt(x, childInline), own - top) else { putChild(c, r, inlineAt(x, childInline), own); placed.last().isAbsolute = true }
            if (isCleared) at = clear - top
            strut = r.end.add(m.blockEnd)
        }
        return true
    }
    private fun nextFloatEnd(y: Int): Int { val g = floats.find(contentLeft, contentRight, y, contentInline, 1); return if (g.top > y) g.top else MAX_UNITS }

    /** Whether the child goes to the next page as a whole. */
    private fun moved(c: LayoutBox, r: Result, rel: Int, from: BreakToken?): Boolean {
        val p = pages ?: return false
        val h = d.block(r.fragment.width, r.fragment.height)
        val room = p.size - (p.used + rel)
        val avoids = c.css.word(P.BREAK_INSIDE).startsWith("avoid")
        val whole = c.isReplaced || c.style.scrolls || c.style.containsSize || avoids || c.style.inner.let { it != Inner.FLOW && it != Inner.FLOW_ROOT }
        if (whole && from == null) p.measure?.let { it.tallest = maxOf(it.tallest, h) }
        if (from != null || p.used + rel <= 0) return false
        if (r.isBad || r.token != null && avoids || r.token == null && h > room && (whole || room <= 0)) {
            p.measure?.let { if (!r.isBad) it.shortage = minOf(it.shortage, maxOf(h - room, 1)); it.breaks++ }
            token = BreakToken(c, 0, emptyList(), 0, isBefore = true)
            return true
        }
        return false
    }

    /** The line-left side of a block child by its margins and by the alignment of the container. */
    private fun alignInline(c: LayoutBox, inline: Int, m: Edges, from: Int, to: Int): Int {
        val startAuto = c.style.margin(d.inlineStart).isAuto; val endAuto = c.style.margin(d.inlineEnd).isAuto
        val free = to - from - inline - m.inline
        var start = m.inlineStart
        if (free > 0) {
            if (startAuto && endAuto) start = free / 2 else if (startAuto) start = free + m.inlineStart
            else if (!endAuto) {
                val js = c.style.justifySelf.word
                when (if (js != "auto" && js != "normal" && js != "stretch") js else st.textAlign) {
                    "-webkit-center" -> start = free / 2 + m.inlineStart
                    "-webkit-right" -> if (!d.isRtl) start = free + m.inlineStart
                    "-webkit-left" -> if (d.isRtl) start = free + m.inlineStart
                    "center" -> if (js == "center") start = free / 2 + m.inlineStart
                    "end", "flex-end", "self-end" -> if (js != "auto" && js != "normal") start = free + m.inlineStart
                    "right" -> if (js == "right" && !d.isRtl) start = free + m.inlineStart
                    "left" -> if (js == "left" && d.isRtl) start = free + m.inlineStart
                }
            }
        }
        return if (d.isRtl) to - start - inline else from + start
    }

    private fun putChild(c: LayoutBox, r: Result, inline: Int, block: Int) {
        placed.add(Placed(r.fragment, inline, block, moves = c))
        takeBaselines(r.fragment, block)
    }

    // ---- The marker of a list item ----

    /** Puts the marker outside of the first line, whose baseline is at [baseline] from the top of the box. */
    suspend fun marker(baseline: Int): Int {
        val m = box.marker ?: return 0
        val r = e.layout(m, Space(d, INDEFINITE, INDEFINITE, INDEFINITE, INDEFINITE))
        val w = d.inline(r.fragment.width, r.fragment.height)
        val own = if (r.fragment.firstBaseline == INDEFINITE) d.block(r.fragment.width, r.fragment.height) else r.fragment.firstBaseline
        val gap = markerGap(m)
        val text = m.children.firstOrNull()
        val isPicture = text?.pseudo == "image"
        placed.add(Placed(r.fragment, bp.inlineStart - w - if (isPicture) 0 else gap, baseline - own))
        return maxOf(0, own - baseline)
    }
    private fun markerGap(m: LayoutBox): Int {
        // Discs and the like stand a bit away from the text. Numbers end with a space of their own.
        val t = m.children.firstOrNull()?.takeIf { it.pseudo == "symbol" } ?: return 0
        if (t.text.startsWith("disclosure")) return (8 * m.css.zoom).units()
        val off = e.book.font(m.css).ascent * 2 / 3
        return (off + 8 - ((off + 1) / 2 + 2)) * 64
    }

    // ---- The end ----

    private suspend fun finish(known: Int, start: Int, control: Int?): Result? {
        val isBroken = token != null
        val endEdge = if (isBroken) 0 else bp.blockEnd
        // A list item without a line of its own still shows its marker.
        if (box.marker != null && s.token == null && !markerDone) {
            val f = e.book.font(box.marker!!.css)
            if (!isPlaced) { if (!place(next())) return null; at += strut.sum; strut = Strut.ZERO }
            if (firstBaseline != INDEFINITE) marker(firstBaseline)
            else { val h = e.lineHeight(box.marker!!.css, f); marker(at + (h - (f.ascent + f.descent) * 64) / 2 + f.ascent * 64); at += h }
        }
        // The margins of the last child leave through the end of a box with an open height.
        var joins = !isRoot && endEdge == 0 && (known == INDEFINITE || !isPlaced && known <= bp.block)
        if (!isPlaced) {
            val empty = e.blockSize(box, s, bp, inlineSize, bp.block)
            if (empty > 0 || endEdge > 0 || isBroken) { if (!place(next())) return null; joins = false; strut = Strut.ZERO; if (known == INDEFINITE) joins = false }
        }
        var content: Int
        if (!isPlaced) {
            content = 0
            val f = done(0, INDEFINITE)
            return Result(f, INDEFINITE, strut, null, guess, meetsFloats || guess != INDEFINITE)
        }
        content = at + if (joins) 0 else strut.sum
        content = maxOf(content, start)
        if (isRoot && floats.count > 0 && !isBroken) content = maxOf(content, floats.bottom)
        if (control != null && box.control!!.type.let { it == "text" || it == "textarea" || it == "list" }) content = start + if (box.css.word(P.FIELD_SIZING) == "content") maxOf(control, content - start) else control
        // An empty control still has a line that others can stand on.
        fun line() { val f = e.book.font(box.css); val h = e.lineHeight(box.css, f); if (content == start) content += h; firstBaseline = start + (h - (f.ascent + f.descent) * 64) / 2 + f.ascent * 64; lastBaseline = firstBaseline }
        if (firstBaseline == INDEFINITE) when (box.control?.type) {
            "text", "select" -> line()
            "button" -> if (box.element?.isHtml("input") == true) line() else { firstBaseline = content; lastBaseline = content }
            "color" -> { firstBaseline = content + endEdge - (6 * box.css.zoom).units(); lastBaseline = firstBaseline }
            else -> {}
        }
        content += endEdge
        val inner = content
        var size = if (st.containsSize && box.control?.type != "select") e.blockSize(box, s, bp, inlineSize, bp.block) else e.blockSize(box, s, bp, inlineSize, content + consumed)
        if (joins && size > content + consumed) strut = Strut.ZERO
        // Content that does not stand at the start of a box with more room.
        val p = pages
        var hasEnd = !isBroken
        if (p != null || consumed > 0) {
            val room = if (p == null) MAX_UNITS else (p.size - p.used).atLeastZero()
            size -= consumed
            if (isBroken) { if (size < content || st.blockSize(d).isAuto) size = maxOf(content, minOf(room, MAX_UNITS)).let { if (p!!.measure != null) content else it } ; size = minOf(size, maxOf(room, content)); token = token!!.let { BreakToken(box, consumed + size, it.children, it.next, false, it.item, it.offset, it.isForced, it.across) } }
            else if (size > room && size > content && room > 0 && !st.scrolls && box.control == null && s.fixedBlock == INDEFINITE) { token = BreakToken(box, consumed + room, emptyList(), box.children.size, item = Int.MAX_VALUE); size = room; hasEnd = false; strut = Strut.ZERO }
            else if (content > room && endEdge > 0) p?.measure?.let { it.shortage = minOf(it.shortage, content - room); it.isOver = true }
            size = maxOf(size, 0)
        }
        var move = 0
        if (!isBroken && size != content) {
            val word = if (box.control != null) "center" else if (s.cellBaseline == INDEFINITE) st.alignContent.word else "normal"
            val free = size - content
            move = when (word) { "center", "space-around", "space-evenly" -> free / 2; "end", "flex-end" -> free; else -> 0 }
            if (move < 0 && (st.alignContent.isSafe || box.control == null && word.startsWith("space") || st.scrolls)) move = 0
        }
        if (s.cellBaseline != INDEFINITE && !isBroken) move = s.cellBaseline
        val f = done(size, top, move, s.token == null, hasEnd)
        return Result(f, if (isRoot) 0 else top, if (joins) strut else Strut.ZERO, token, INDEFINITE, meetsFloats && !isRoot, orphan, inner)
    }
    var markerDone = false
    /** Set when the first lines should not stand alone at the end of a page. */
    var orphan = false
    private suspend fun done(size: Int, y: Int, move: Int = 0, hasStart: Boolean = true, hasEnd: Boolean = true): BoxFragment {
        val zero = if (y == INDEFINITE) next() else y
        for (p in placed) if (p.isAbsolute) { p.block -= zero; p.isAbsolute = false }
        for (f in found) if (f.isAbsolute) { f.block -= zero; f.isAbsolute = false }
        shift(move)
        return commit(size, hasStart, hasEnd)
    }

    val percent get() = percentBlock
    val known get() = childBlock
    fun touch() { meetsFloats = true }

    companion object { val FORCED = setOf("always", "all", "page", "left", "right", "recto", "verso", "column") }
}
