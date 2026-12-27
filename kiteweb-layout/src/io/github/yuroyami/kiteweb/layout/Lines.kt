package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kitefont.Bidi
import io.github.yuroyami.kiteweb.css.*
import kotlin.math.ceil

/** Breaks the inline content of a block into lines and puts its pieces in their places. */
internal class Lines(private val flow: Flow) {
    private val e = flow.e
    private val box = flow.box
    /** The parent of the pieces: the box itself, or the one around it for a column. */
    private val holder = if (box.pseudo == "column") box.parent!! else box
    private val d = flow.d
    private lateinit var c: InlineContent
    private val quirky = e.isQuirks

    private class Piece(val item: InlineItem, val start: Int, val end: Int, var width: Int, val result: Result? = null, val edges: Edges = Edges.NONE) { var state: State? = null; var x = 0; var isHidden = false; var hyphen: TextFragment? = null; var spread = 0.0 }
    /** A place in the content: before the item [item], or inside of it at the character [offset]. */
    private class Pos(val item: Int, val offset: Int)

    // The place of the next line.
    private var item = 0
    private var offset = 0
    private var isFirst = true
    private var isAfterForced = true
    private var lineCount = 0
    /** The boxes that are open where the line starts, outermost first. */
    private val waiting = ArrayList<Pair<LayoutBox, Flow.Floating>>()

    suspend fun run(): Boolean {
        val known = box.inline
        c = if (known != null && known.fontVersion == e.book.version) known else InlineBuilder(e, box).build().also { box.inline = it }
        flow.s.token?.let { item = it.item; offset = it.offset; if (item == Int.MAX_VALUE) return true; isFirst = item == 0 && offset == 0
            for (t in it.children) { if (!flow.block(t.box, t)) return false; if (flow.token != null) { flow.token = BreakToken(box, 0, listOf(flow.token!!), 0, item = item, offset = offset); return true } } }
        while (item < c.items.size) {
            if (flow.clamp?.isDone == true) break
            val i = c.items[item]
            if (i.kind == InlineItem.Kind.BLOCK) {
                val breaks = flow.pages != null && i.box.css.word(P.BREAK_BEFORE) in Flow.FORCED
                if (breaks && flow.pages!!.used + flow.at > 0) { flow.token = BreakToken(box, 0, emptyList(), 0, item = item, isForced = true); return true }
                if (!flow.block(i.box, null)) return false
                item++; offset = i.end
                val t = flow.token
                if (t != null) { flow.token = if (t.isBefore) BreakToken(box, 0, emptyList(), 0, item = item - 1, offset = i.start) else BreakToken(box, 0, listOf(t), 0, item = item, offset = offset); return true }
                isAfterForced = true
                continue
            }
            if (!hasLine()) {
                // Only things out of the flow until the next block.
                when (i.kind) {
                    InlineItem.Kind.FLOAT -> flow.float(i.box)
                    InlineItem.Kind.ABSOLUTE -> absolute(i, flow.bp.inlineStart + if (i.box.css.wasInline) alignStart() else 0)
                    else -> Unit
                }
                item++; offset = i.end
                continue
            }
            if (!flow.isPlaced && !flow.place(flow.next())) return false
            flow.at += flow.strut.sum; flow.strut = Strut.ZERO
            if (!line()) return true
        }
        return true
    }
    private fun absolute(i: InlineItem, inline: Int) { flow.outOfFlow(i.box, inline, holder(i.parent, i.box), edgeNow()) }
    private fun alignStart(): Int = when (align(false)) { 0 -> 0; 1 -> flow.contentInline / 2; else -> flow.contentInline }
    private fun edgeNow() = Seeker.Edge.START
    /** The inline box around [p] that holds absolute boxes, if one does. */
    private fun holder(p: LayoutBox, child: LayoutBox): LayoutBox? {
        var x: LayoutBox? = p
        val isFixed = child.style.position == Position.FIXED
        while (x != null && x !== holder) { if (if (isFixed) x.style.holdsFixed else x.style.holdsAbsolute) return x; x = x.parent }
        return null
    }
    private var hasLineUntil = -1; private var hasLineAnswer = false
    /** Whether something before the next block makes a line. */
    private fun hasLine(): Boolean {
        if (item < hasLineUntil) return hasLineAnswer
        var k = item; var found = false
        while (k < c.items.size && c.items[k].kind != InlineItem.Kind.BLOCK) { val i = c.items[k]; when (i.kind) {
            InlineItem.Kind.TEXT, InlineItem.Kind.TAB, InlineItem.Kind.BREAK, InlineItem.Kind.ATOMIC -> found = true
            InlineItem.Kind.OPEN, InlineItem.Kind.CLOSE -> if (InlineContent.hasEdge(i)) found = true
            else -> Unit
        }; k++ }
        hasLineUntil = k; hasLineAnswer = found
        return found
    }

    // ---- One line ----

    private var pieces = ArrayList<Piece>()
    private var nextPos = Pos(0, 0)
    private var isForced = false
    private var isLast = false
    private var gap = Floats.Gap(0, 0, 0, 0)
    /** The floats that have their place already while the line around them goes down. */
    private val stay = HashSet<InlineItem>()

    /** Makes one line. False when it goes to the next page. */
    private suspend fun line(): Boolean {
        val y = flow.top + flow.at
        val firstCount = flow.floats.count
        val firstPlaced = flow.placed.size
        var count = firstCount
        var placedCount = firstPlaced
        stay.clear()
        var top = y
        var tall = 1
        var tries = 0
        while (true) {
            // Lines keep away from floats, and go down when the first word does not fit beside them.
            gap = if (flow.floats.reachesBelow(top)) { flow.touch(); flow.floats.find(flow.contentLeft, flow.contentRight, top, 0, tall, true) } else Floats.Gap(flow.contentLeft, flow.contentRight, top, MAX_UNITS)
            waiting.clear()
            breakLine(top, tall)
            val isNarrow = gap.left > flow.contentLeft || gap.right < flow.contentRight
            if (isNarrow && ++tries < 200) {
                val overflows = width() > gap.width + 0
                if (overflows) {
                    // The floats of this line stay where they are, and only the line itself goes down.
                    for (x in pieces) if (x.item.kind == InlineItem.Kind.FLOAT && waiting.none { it.first === x.item.box }) stay.add(x.item)
                    count = flow.floats.count; placedCount = flow.placed.size
                    var down = flow.floats.find(flow.contentLeft, flow.contentRight, top, minOf(width(), flow.contentInline), maxOf(tall, 1), true).top
                    if (down <= top) down = nextEdge(top)
                    if (down < MAX_UNITS) { top = down; tall = 1; continue }
                }
            }
            val height = compose()
            if (tries < 200 && flow.floats.reachesBelow(top) && height > 0) {
                // A float beside the lower part of the line can make it narrower.
                val g = flow.floats.find(flow.contentLeft, flow.contentRight, top, 0, height, true)
                if (g.left > gap.left || g.right < gap.right) { if (height > tall) { flow.floats.reset(count); while (flow.placed.size > placedCount) flow.placed.removeAt(flow.placed.size - 1); tall = height; tries++; continue } }
            }
            break
        }
        // The next page.
        val p = flow.pages
        if (p != null) {
            val rel = top - flow.top
            val room = p.size - (p.used + rel)
            if (lineAscent + lineDescent > room && p.used + rel > 0) {
                p.measure?.let { it.shortage = minOf(it.shortage, lineAscent + lineDescent - room); it.breaks++ }
                flow.floats.reset(firstCount); while (flow.placed.size > firstPlaced) flow.placed.removeAt(flow.placed.size - 1)
                val orphans = box.css.number(P.ORPHANS).toInt()
                if (lineCount in 0 until orphans && flow.s.token == null && p.used > 0) flow.orphan = true
                flow.token = BreakToken(box, 0, emptyList(), 0, item = item, offset = offset)
                return false
            }
            p.measure?.let { it.tallest = maxOf(it.tallest, lineAscent + lineDescent) }
        }
        emit(top)
        for ((b, f) in waiting) flow.putFloat(b, f, flow.top + flow.at)
        item = nextPos.item; offset = nextPos.offset
        isAfterForced = isForced
        isFirst = false
        lineCount++
        flow.clamp?.let { if (--it.lines <= 0) it.isDone = true }
        return true
    }
    private fun nextEdge(y: Int): Int { val g = flow.floats.find(flow.contentLeft, flow.contentRight, y, gap.width + 1, 1, true); return if (g.top > y) g.top else MAX_UNITS }

    private var used = 0
    private var trailing = 0
    private fun width() = used - trailing
    private fun indent(): Int {
        val v = box.css[P.TEXT_INDENT].spaceItems
        var eachLine = false; var hanging = false; var l: CssValue = v[0]
        for (x in v) if (x.isKeyword("each-line")) eachLine = true else if (x.isKeyword("hanging")) hanging = true else l = x
        val applies = (isFirst || eachLine && isAfterForced) != hanging
        return if (applies && !(l is Dimension && l.value == 0.0)) Length.of(l).orZero(flow.contentInline) else 0
    }

    private suspend fun breakLine(top: Int, tall: Int) {
        pieces = ArrayList()
        isForced = false; isLast = false
        val indent = indent()
        used = indent; trailing = 0
        var k = item
        var off = offset
        val breaks = c.breaks
        // The last place where the line may end and still fits.
        var bestPieces = -1; var bestPos: Pos? = null; var bestUsed = 0; var bestTrailing = 0; var bestFloats = 0; var bestPlaced = 0; var bestWaiting = 0; var bestCut: Piece? = null
        var isEmpty = true
        fun fits(w: Int) = w <= gap.width
        fun keep(pos: Pos, cut: Piece? = null) { bestPieces = pieces.size; bestCut = cut; bestPos = pos; bestUsed = used; bestTrailing = trailing; bestFloats = flow.floats.count; bestPlaced = flow.placed.size; bestWaiting = waiting.size }
        fun back() {
            while (pieces.size > bestPieces) pieces.removeAt(pieces.size - 1)
            bestCut?.let { pieces.add(it) }
            used = bestUsed; trailing = bestTrailing; nextPos = bestPos!!
            flow.floats.reset(bestFloats); while (flow.placed.size > bestPlaced) flow.placed.removeAt(flow.placed.size - 1); while (waiting.size > bestWaiting) waiting.removeAt(waiting.size - 1)
        }
        while (true) {
            if (k >= c.items.size) {
                if (!fits(width()) && bestPos != null) { back(); break }
                nextPos = Pos(k, c.text.length); isLast = true; break
            }
            val i = c.items[k]
            // A break before this item, when it is not the end of a box that is still open.
            if (i.kind != InlineItem.Kind.CLOSE && !isEmpty && off == i.start && breaks[off] && off > offset && pieces.lastOrNull()?.item?.kind != InlineItem.Kind.OPEN && (i.kind != InlineItem.Kind.FLOAT && i.kind != InlineItem.Kind.ABSOLUTE)) {
                if (fits(width())) keep(Pos(k, off)) else { if (bestPos != null) back() else nextPos = Pos(k, off); break }
            }
            when (i.kind) {
                InlineItem.Kind.OPEN -> {
                    val m = i.box.style.margins(i.box.direction, flow.contentInline); val pad = i.box.style.border + i.box.style.padding(flow.contentInline)
                    val w = m.inlineStart + pad.inlineStart
                    pieces.add(Piece(i, i.start, i.end, w, edges = Edges(m.inlineStart, 0, 0, 0))); used += w; if (w != 0) isEmpty = false
                }
                InlineItem.Kind.CLOSE -> {
                    val m = i.box.style.margins(i.box.direction, flow.contentInline); val pad = i.box.style.border + i.box.style.padding(flow.contentInline)
                    val w = m.inlineEnd + pad.inlineEnd
                    pieces.add(Piece(i, i.start, i.end, w, edges = Edges(0, m.inlineEnd, 0, 0))); used += w; if (w != 0) isEmpty = false
                }
                InlineItem.Kind.CONTROL, InlineItem.Kind.OPPORTUNITY -> pieces.add(Piece(i, i.start, i.end, 0)).also { if (i.kind == InlineItem.Kind.OPPORTUNITY && !isEmpty) { off = i.end; k++; if (fits(width())) keep(Pos(k, off)) else if (bestPos != null) { back(); return } else { nextPos = Pos(k, off); return }; k-- } }
                InlineItem.Kind.BREAK -> { pieces.add(Piece(i, i.start, i.end, 0)); if (!fits(width()) && bestPos != null) { back(); break }; isForced = true; k++; while (k < c.items.size && c.items[k].kind == InlineItem.Kind.CLOSE) { val x = c.items[k]; val m = x.box.style.margins(x.box.direction, flow.contentInline); val w = m.inlineEnd + (x.box.style.border + x.box.style.padding(flow.contentInline)).inlineEnd; pieces.add(Piece(x, x.start, x.end, w, edges = Edges(0, m.inlineEnd, 0, 0))); used += w; k++ }
                    nextPos = Pos(k, i.end); isLast = k >= c.items.size; break }
                InlineItem.Kind.BLOCK -> { if (!fits(width()) && bestPos != null) { back(); break }; nextPos = Pos(k, i.start); isForced = true; break }
                InlineItem.Kind.ABSOLUTE -> pieces.add(Piece(i, i.start, i.end, 0))
                InlineItem.Kind.FLOAT -> if (i in stay) pieces.add(Piece(i, i.start, i.end, 0)) else {
                    val f = flow.measureFloat(i.box)
                    // The float stands beside this line when it fits, and else below it.
                    val g = flow.floats.find(flow.contentLeft, flow.contentRight, maxOf(top, flow.floats.last), 0, 1)
                    val clearsNow = i.box.style.clears && flow.floats.clear(i.box.style.clearsLeft(d), i.box.style.clearsRight(d)) > top
                    if (waiting.isEmpty() && !clearsNow && (isEmpty && width() <= 0 || width() + f.inline <= gap.width && flow.floats.last <= top && g.width >= f.inline)) {
                        flow.putFloat(i.box, f, top); flow.touch()
                        gap = flow.floats.find(flow.contentLeft, flow.contentRight, top, 0, tall, true).let { if (it.top > top) gap else it }
                    } else waiting.add(i.box to f)
                    pieces.add(Piece(i, i.start, i.end, 0))
                }
                InlineItem.Kind.ATOMIC -> {
                    val m = i.box.style.margins(d, flow.contentInline)
                    val r = e.layout(i.box, Space(d, flow.contentInline, flow.known, flow.contentInline, flow.percent))
                    val w = d.inline(r.fragment.width, r.fragment.height) + m.inline
                    pieces.add(Piece(i, i.start, i.end, w, r, m)); used += w; trailing = 0
                    isEmpty = false
                    if (!fits(width()) && bestPos != null) { back(); break }
                }
                InlineItem.Kind.TAB -> {
                    val w = tab(i, used)
                    pieces.add(Piece(i, i.start, i.end, w)); used += w; trailing = if (i.box.style.let { it.collapse == "break-spaces" || !it.wraps && it.keepsSpaces }) 0 else trailing + w; isEmpty = false
                }
                InlineItem.Kind.TEXT -> {
                    val from = off
                    val end = i.end
                    val hangs = i.box.style.let { it.collapse != "break-spaces" && (it.wraps || !it.keepsSpaces) }
                    // Spaces at the start of a line go away where they collapse.
                    var s0 = from
                    if (isEmpty && !i.box.style.keepsSpaces) while (s0 < end && c.text[s0] == ' ') s0++
                    if (s0 > from) pieces.add(Piece(i, from, s0, 0).also { it.isHidden = true })
                    if (s0 == end) { k++; off = end; continue }
                    val whole = width(i, s0, end)
                    val tail = if (hangs) spaces(i, s0, end) else 0
                    if (tail == whole && hangs) { pieces.add(Piece(i, s0, end, whole)); used += whole; trailing += whole; isEmpty = false; k++; off = end; continue }
                    if (fits(used + whole - tail)) {
                        // The last place to break inside of the run, for when the next thing does not fit.
                        var x = end - 1
                        while (x > s0 && !(breaks[x] && fitsHyphen(i, s0, x))) x--
                        if (x > s0) { val w = width(i, s0, x); val u = used; val h = trailing; used += w; trailing = if (hangs) spaces(i, s0, x) else 0; keep(Pos(k, x), Piece(i, s0, x, w)); used = u; trailing = h }
                        pieces.add(Piece(i, s0, end, whole)); used += whole; trailing = tail; isEmpty = false
                        k++; off = end
                        continue
                    }
                    // Too wide: find the last break that fits.
                    val room = gap.width - used
                    var m = lastFit(i, s0, end, room)
                    if (hangs) while (m < end && c.text[m] == ' ') m++
                    var x = m
                    while (x > s0 && !(breaks[x] && x < end && fitsHyphen(i, s0, x))) x--
                    if (x > s0) { cut(i, s0, x, hangs); nextPos = Pos(k, x); break }
                    if (bestPos != null) { back(); break }
                    val css = i.box.css
                    val wrapsAnywhere = i.box.style.wraps && (css.word(P.OVERFLOW_WRAP).let { it == "anywhere" || it == "break-word" } || css.word(P.WORD_BREAK) == "break-word" || css.word(P.LINE_BREAK) == "anywhere")
                    if (wrapsAnywhere) {
                        m = lastFit(i, s0, end, room)
                        if (m <= s0) { if (!isEmpty && pieces.any { it.end > it.start && !it.isHidden && it.item.box.style.wraps }) { nextPos = Pos(k, s0); break }
                            if (gap.width < flow.contentInline && (gap.left > flow.contentLeft || gap.right < flow.contentRight)) { used += whole; pieces.add(Piece(i, s0, end, whole)); nextPos = Pos(k + 1, end); break }
                            m = Characters.clusterEnd(c.text, s0, end) }
                        if (m < end) { cut(i, s0, m, hangs); nextPos = Pos(k, m); break }
                        pieces.add(Piece(i, s0, end, whole)); used += whole; trailing = tail; isEmpty = false; k++; off = end; continue
                    }
                    // Nothing helps: the line is too long and ends at the first chance.
                    x = maxOf(m, s0 + 1)
                    while (x < end && !breaks[x]) x++
                    if (x < end) { cut(i, s0, x, hangs); nextPos = Pos(k, x); break }
                    pieces.add(Piece(i, s0, end, whole)); used += whole; trailing = tail; isEmpty = false
                }
            }
            k++; off = maxOf(i.end, off)
        }
    }

    private fun cut(i: InlineItem, from: Int, to: Int, hangs: Boolean) { val w = width(i, from, to); pieces.add(Piece(i, from, to, w)); used += w; trailing = if (hangs) spaces(i, from, to) else 0 }

    /** The width of the characters from [a] to [b] of the text, as they look when a line starts or ends there. */
    private fun width(i: InlineItem, a: Int, b: Int): Int = ceilUnits(if (a == i.start && b == i.end) i.advance(0, b - a) else slice(i, a, b).let { it.advance(0, b - a) })
    private fun ceilUnits(w: Double): Int = ceil(w * 64 - 0.0001).toInt()
    private fun slice(i: InlineItem, a: Int, b: Int): InlineItem {
        if (a == i.start && b == i.end) return i
        val r = InlineItem(i.kind, i.box, a, b)
        r.parent = i.parent; r.pick = i.pick; r.level = i.level; r.orientation = i.orientation; r.letterSpace = i.letterSpace; r.wordSpace = i.wordSpace
        val p = i.pick
        if (p != null) r.shape = e.book.shape(p.face, c.text.substring(a, b), i.isRtl, i.letterSpace == 0.0, e.language(i.box))
        return r
    }
    private fun spaces(i: InlineItem, a: Int, b: Int): Int { var x = b; while (x > a && c.text[x - 1] == ' ') x--; return if (x == b) 0 else ceilUnits(i.advance(x - i.start, b - i.start)) }
    /** The largest offset up to which the run fits into [room]. */
    private fun lastFit(i: InlineItem, a: Int, b: Int, room: Int): Int {
        if (room <= 0) return a
        var lo = a; var hi = b
        while (lo < hi) { val m = (lo + hi + 1) ushr 1; if (ceilUnits(i.advance(a - i.start, m - i.start)) <= room) lo = m else hi = m - 1 }
        while (lo > a && lo < b && i.shape?.isStart?.get(lo - i.start) == false) lo--
        return lo
    }
    private fun isHyphen(x: Int) = x > 0 && (c.text[x - 1] == '\u00AD' || x in c.hyphens)
    private fun hyphenText(b: LayoutBox) = (b.css[P.HYPHENATE_CHARACTER] as? StringValue)?.text ?: if (e.book.font(b.css).primary?.has(0x2010) == true) "\u2010" else "-"
    private fun fitsHyphen(i: InlineItem, a: Int, x: Int): Boolean { if (!isHyphen(x)) return true; val p = i.pick ?: return true; return used + width(i, a, x) + ceilUnits(e.book.shape(p.face, hyphenText(i.box), i.isRtl, true, null).width * p.size) <= gap.width }

    private fun tab(i: InlineItem, x: Int): Int {
        val css = i.box.css
        val f = e.book.font(css)
        val v = css[P.TAB_SIZE]
        val letter = css[P.LETTER_SPACING].let { if (it == Keyword.NORMAL) 0.0 else Length.of(it).orZero(css.fontSize.units()).px }
        val word = css[P.WORD_SPACING].let { if (it == Keyword.NORMAL) 0.0 else Length.of(it).orZero(0).px }
        val step = if (v is NumberValue) v.value * (f.spaceWidth + letter + word) else Length.of(v).orZero(0).px
        if (step <= 0) return 0
        val at = x.px
        var next = (kotlin.math.floor(at / step) + 1) * step - at
        // A tab is never narrower than half of a zero.
        if (next < f.spaceWidth / 2) next += step
        return next.units()
    }

    // ---- Heights ----

    /** An inline box on this line, or the block itself. */
    private class State(val box: LayoutBox, val parent: State?, val depth: Int) {
        var ascent = 0; var descent = 0
        /** The parts of the font, for the area that the box paints. */
        var fontAscent = 0; var fontDescent = 0
        /** How far the baseline is below the baseline of the line, or of the group. */
        var shift = 0
        /** The box with `vertical-align: top` or `bottom` that this one hangs on, or the root. */
        var group: State = this
        var align = ""
        var high = -MAX_UNITS; var low = -MAX_UNITS
        var hasStart = false; var hasEnd = false
        var counts = false
        lateinit var css: ComputedStyle
        lateinit var font: TextFont
        // While the pieces are put together.
        var x = 0; var children = ArrayList<Fragment.Child>(); var seekers = ArrayList<Seeker>()
        var isUsed = false
    }
    private val states = HashMap<LayoutBox, State>()
    private lateinit var root: State
    private var lineAscent = 0
    private var lineDescent = 0
    private val order = ArrayList<State>()

    private fun metrics(s: State, css: ComputedStyle) {
        s.css = css
        val f = e.book.font(css, e.language(s.box))
        s.font = f
        s.fontAscent = f.ascent * 64; s.fontDescent = f.descent * 64
        val h = e.lineHeight(css, f)
        val isCentral = box.direction.isVertical && css.word(P.TEXT_ORIENTATION) != "sideways" && !box.direction.mode.let { it == WritingMode.SIDEWAYS_LR || it == WritingMode.SIDEWAYS_RL }
        if (isCentral) { val t = s.fontAscent + s.fontDescent; s.fontAscent = t - t / 2; s.fontDescent = t / 2 }
        if (css[P.LINE_HEIGHT] == Keyword.NORMAL && !isCentral) { s.ascent = s.fontAscent; s.descent = s.fontDescent; val g = h - s.ascent - s.descent; if (g != 0) { val half = (g / 2) shr 6 shl 6; s.ascent += half; s.descent = h - s.ascent } }
        else { val half = ((h - (s.fontAscent + s.fontDescent)) shr 1) shr 6 shl 6; s.ascent = s.fontAscent + half; s.descent = h - s.ascent }
    }
    private fun state(b: LayoutBox): State {
        states[b]?.let { return it }
        // The boxes around it come first. The walk goes up and comes back down, because a page can nest them deep.
        val chain = ArrayList<LayoutBox>()
        var x = b
        while (x !== holder && x !in states) { chain.add(x); x = x.parent!! }
        if (x === holder && holder !in states) {
            val first = if (isFirst && flow.s.token == null) box.firstLine else null
            root = State(holder, null, 0); metrics(root, first ?: box.css); root.counts = !quirky; root.group = root; states[holder] = root; order.add(root)
        }
        for (k in chain.indices.reversed()) {
            val c = chain[k]; val p = states.getValue(c.parent!!)
            val s = State(c, p, p.depth + 1)
            metrics(s, if (p.css !== p.box.css && c.css[P.FONT_SIZE] == p.box.css[P.FONT_SIZE] && c.css[P.FONT_FAMILY] == p.box.css[P.FONT_FAMILY]) c.css else c.css)
            s.group = p.group
            val v = shift(c, p, s.ascent, s.descent, e.lineHeight(s.css, s.font))
            if (v == INDEFINITE) { s.group = s; s.align = c.css.word(P.VERTICAL_ALIGN); s.shift = 0 } else s.shift = p.shift + v
            s.counts = !quirky || InlineContent.hasEdge(InlineItem(InlineItem.Kind.OPEN, c, 0, 0)) || InlineContent.hasEdge(InlineItem(InlineItem.Kind.CLOSE, c, 0, 0))
            states[c] = s; order.add(s)
        }
        return states.getValue(b)
    }
    /** How far `vertical-align` moves the baseline of [b] down, or [INDEFINITE] for `top` and `bottom`. */
    private fun shift(b: LayoutBox, p: State, ascent: Int, descent: Int, height: Int): Int {
        val v = b.css[P.VERTICAL_ALIGN]
        if (v is Keyword) return when (v.name) {
            "sub" -> (p.css.fontSize / 5 + 1).units()
            "super" -> -(p.css.fontSize / 3 + 1).units()
            "text-top" -> ascent - p.fontAscent
            "text-bottom" -> p.fontDescent - descent
            "middle", "-webkit-baseline-middle" -> (ascent - descent) / 2 - (if (v.name == "middle") (p.font.xHeight / 2).units() else 0)
            "top", "bottom" -> INDEFINITE
            else -> 0
        }
        return -Length.of(v).orZero(height)
    }

    /** Finds the height of the line from its pieces. */
    private fun compose(): Int {
        states.clear(); order.clear()
        state(holder)
        fun covers(s: State, above: Int, below: Int) { val g = s.group; g.high = maxOf(g.high, above); g.low = maxOf(g.low, below) }
        for (p in pieces) {
            val i = p.item
            when (i.kind) {
                InlineItem.Kind.OPEN -> { val s = state(i.box); s.hasStart = true; p.state = s }
                InlineItem.Kind.CLOSE -> { val s = state(i.box); s.hasEnd = true; p.state = s }
                InlineItem.Kind.TEXT, InlineItem.Kind.TAB, InlineItem.Kind.BREAK -> {
                    val s = state(i.parent); p.state = s
                    if (!p.isHidden) s.counts = true
                    val f = i.pick
                    // Text in another font than the first of the list makes the line taller, when the line goes by the fonts.
                    if (f != null && s.css[P.LINE_HEIGHT] == Keyword.NORMAL && !d.isVertical && f.face !== s.font.primary && !p.isHidden) {
                        val a = kotlin.math.floor(f.face.ascent * f.size + 0.5).toInt() * 64; val b = kotlin.math.floor(f.face.descent * f.size + 0.5).toInt() * 64; val g = kotlin.math.floor(f.face.lineGap * f.size + 0.5).toInt() * 64
                        covers(s, a + g / 2 - s.shift, b + g - g / 2 + s.shift)
                    }
                }
                InlineItem.Kind.ATOMIC -> {
                    val s = state(i.parent); p.state = s
                    val f = p.result!!.fragment
                    val h = d.block(f.width, f.height) + p.edges.block
                    val a = atomAscent(i.box, f, p.edges, h)
                    val v = shift(i.box, s, a, h - a, e.lineHeight(i.box.css, e.book.font(i.box.css)))
                    if (v == INDEFINITE) {
                        val g = State(i.box, s, s.depth + 1); g.css = i.box.css; g.font = s.font; g.align = i.box.css.word(P.VERTICAL_ALIGN); g.high = a; g.low = h - a; g.counts = false
                        order.add(g); p.state = g
                        atoms[p] = 0
                    } else { val at = s.shift + v; covers(s, a - at, h - a + at); atoms[p] = at }
                }
                else -> { p.state = state(i.parent) }
            }
        }
        for (s in order) if (s.counts && s.box.kind != BoxKind.REPLACED) covers(s, s.ascent - s.shift, s.descent + s.shift)
        var a = root.high; var b = root.low
        if (a == -MAX_UNITS) { a = 0; b = 0 }
        // Boxes at the top and the bottom of the line come last, the tallest first, and make it taller only when they have to.
        var tallestTop = 0; var tallestBottom = 0
        for (s in order) if (s.group === s && s !== root && s.high > -MAX_UNITS) if (s.align == "top") tallestTop = maxOf(tallestTop, s.high + s.low) else tallestBottom = maxOf(tallestBottom, s.high + s.low)
        if (tallestTop >= tallestBottom) b = maxOf(b, tallestTop - a)
        a = maxOf(a, tallestBottom - b)
        b = maxOf(b, tallestTop - a)
        lineAscent = a; lineDescent = b
        for (s in order) if (s !== root && s.group === s && s.high > -MAX_UNITS) s.shift = if (s.align == "top") s.high - a else b - s.low
        for (s in order) if (s.group !== s && s.group !== root) s.shift += s.group.shift
        return (a + b).atLeastZero()
    }
    private val atoms = HashMap<Piece, Int>()
    private fun atomAscent(b: LayoutBox, f: BoxFragment, m: Edges, height: Int): Int {
        val central = d.isVertical && box.css.word(P.TEXT_ORIENTATION) != "sideways"
        val own = if (b.direction.isAcross(d) || b.style.containsLayout) INDEFINITE else if (b.style.inner == Inner.FLOW_ROOT || b.style.inner == Inner.FLOW) (if (b.style.scrolls && b.control == null || b.control?.type == "textarea") INDEFINITE else if (f.lastBaseline != INDEFINITE) f.lastBaseline else INDEFINITE) else f.firstBaseline
        if (own == INDEFINITE) return if (central) height - height / 2 else if (b.control != null && b.control!!.type.let { it == "checkbox" || it == "radio" || it == "range" }) height - m.blockEnd else height
        return m.blockStart + own
    }

    // ---- Places ----

    /** 0 start, 1 center, 2 end, 3 justify. */
    private fun align(last: Boolean): Int {
        val a = box.css.word(P.TEXT_ALIGN_LAST)
        var v = if (last && a != "auto") a else box.style.textAlign
        if (last && a == "auto" && v == "justify") v = "start"
        return when (v) { "center", "-webkit-center", "-internal-center" -> 1; "justify" -> 3; "end" -> 2; "left", "-webkit-left" -> if (d.isRtl) 2 else 0; "right", "-webkit-right" -> if (d.isRtl) 0 else 2; else -> 0 }
    }

    private suspend fun emit(top: Int) {
        val ends = isLast || isForced
        // Spaces at the end of the line do not count, and those that collapse go away.
        var hang = 0
        for (k in pieces.indices.reversed()) {
            val p = pieces[k]
            if (p.isHidden) continue
            when (p.item.kind) {
                InlineItem.Kind.TEXT -> {
                    if (p.item.box.style.collapse == "break-spaces") break
                    var x = p.end
                    while (x > p.start && c.text[x - 1] == ' ') x--
                    if (x == p.end) break
                    if (!p.item.box.style.keepsSpaces) {
                        val w = if (x == p.start) 0 else width(p.item, p.start, x)
                        used -= p.width - w
                        pieces[k] = Piece(p.item, p.start, x, w).also { it.state = p.state; if (x == p.start) it.isHidden = true }
                    } else hang += spaces(p.item, p.start, p.end)
                    if (x > p.start) break
                }
                InlineItem.Kind.TAB -> if (p.item.box.style.collapse == "break-spaces") break else hang += p.width
                InlineItem.Kind.ATOMIC -> break
                else -> Unit
            }
        }
        // The hyphen of a cut word.
        val lastText = pieces.lastOrNull { it.item.kind == InlineItem.Kind.TEXT && !it.isHidden }
        if (lastText != null && !isForced && !isLast && lastText.end == nextPos.offset && isHyphen(lastText.end) && lastText.item.pick != null) {
            val i = lastText.item; val p = i.pick!!
            val s = e.book.shape(p.face, hyphenText(i.box), i.isRtl, true, null)
            val w = ceilUnits(s.width * p.size)
            val st = lastText.state!!
            lastText.hyphen = TextFragment(w, st.fontAscent + st.fontDescent, i.box, c, lastText.end, lastText.end, s, p, i.box.css, st.fontAscent, 0.0, 0.0, i.isRtl, i.orientation, true)
            used += w
        }
        val room = gap.width
        var free = room - (used - hang)
        val kind = align(ends)
        if (kind == 3 && free > 0) justify(free, hang).let { if (it) free = 0 }
        // Text that is too long starts at the start.
        var start = if (free <= 0) 0 else when (kind) { 1 -> free / 2; 2 -> free; else -> 0 }
        start += indent()
        if (free > 0 && kind == 1 || kind == 2 && free > 0) Unit
        val lineLeft = gap.left
        val logicalStart = if (d.isRtl) flow.contentRight - gap.right else gap.left - flow.contentLeft
        // From here on places go from the line-left side.
        val total = used
        var x = if (d.isRtl) room - start - total + indent() + 0 else start
        val height = (lineAscent + lineDescent).atLeastZero()
        val children = visual(x, height)
        // A text that does not fit ends with dots.
        val lineTop = top - flow.top
        val list = ArrayList<Fragment.Child>(children.size + 1)
        var cover: Rect? = null
        fun covers(r: Rect) { cover = cover?.covering(r) ?: r }
        val w = d.width(room, height); val h = d.height(room, height)
        val seekers = ArrayList<Seeker>(0)
        for (k in children) { val f = k.fragment; val r = Fragment.Child(f, physX(k, w), physY(k, h)); list.add(r); if (f.width > 0 && f !is TextFragment) covers(Rect(r.x, r.y, f.width, f.height)) else if (f.width > 0) covers(Rect(r.x, if (d.isVertical) r.y else 0, f.width, if (d.isVertical) f.height else minOf(h, f.height)))
            f.overflow?.let { o -> if (!(f is BoxFragment && f.isClipped())) covers(o.moved(r.x, r.y)) }; for (q in f.seekers) seekers.add(q.moved(r.x, r.y)) }
        for (p in pieces) if (p.item.kind == InlineItem.Kind.ABSOLUTE) placeAbsolute(p, lineTop, height, start, lineLeft)
        val line = LineFragment(w, h, list, lineAscent, seekers, cover, item, nextPos.item, false)
        flow.placed.add(Frame.Placed(line, flow.bp.inlineStart + logicalStart, lineTop))
        val base = lineTop + lineAscent
        if (flow.firstBaseline == INDEFINITE) flow.firstBaseline = base
        flow.lastBaseline = base
        flow.at = lineTop + height
        if (box.marker != null && !flow.markerDone) { flow.markerDone = true; if (flow.s.token == null) flow.marker(base) }
    }
    private fun physX(k: Fragment.Child, w: Int) = if (!d.isVertical) k.x else if (d.mode.isFlippedBlocks) k.y.let { if (true) w - it - k.fragment.width else it } else k.y
    private fun physY(k: Fragment.Child, h: Int) = if (!d.isVertical) k.y else if (d.mode.isFlippedInline) h - k.x - k.fragment.height else k.x

    private fun placeAbsolute(p: Piece, lineTop: Int, height: Int, start: Int, lineLeft: Int) {
        val b = p.item.box
        val hasContent = pieces.any { it === p || !it.isHidden && it.item.kind.let { k -> k == InlineItem.Kind.TEXT || k == InlineItem.Kind.ATOMIC || k == InlineItem.Kind.TAB } && pieces.indexOf(it) < pieces.indexOf(p) }.let { _ -> pieces.subList(0, pieces.indexOf(p)).any { !it.isHidden && (it.item.kind == InlineItem.Kind.TEXT || it.item.kind == InlineItem.Kind.ATOMIC || it.item.kind == InlineItem.Kind.TAB) } }
        val at: Int; val y: Int
        if (b.css.wasInline) { at = if (d.isRtl) flow.contentRight - (lineLeft + p.x) else lineLeft + p.x - flow.contentLeft; y = lineTop }
        else { at = 0; y = if (hasContent) lineTop + height else lineTop }
        flow.found.add(Frame.Found(b, flow.bp.inlineStart + at, y, holder = holder(p.item.parent, b)))
    }

    /** Spreads [free] over the spaces of the line. */
    private fun justify(free: Int, hang: Int): Boolean {
        var count = 0
        val texts = pieces.filter { it.item.kind == InlineItem.Kind.TEXT && !it.isHidden }
        val last = texts.lastOrNull()
        val counts = IntArray(texts.size)
        for ((k, p) in texts.withIndex()) {
            var n = 0
            for (x in p.start until p.end) if (spreads(x) && !(p === last && isTail(x, p.end))) n++
            counts[k] = n; count += n
        }
        // Only what comes after the last tab moves.
        if (count == 0) return false
        val each = free.px / count
        for ((k, p) in texts.withIndex()) if (counts[k] > 0) { p.spread = each; p.width += (each * counts[k]).units() }
        used += free
        return true
    }
    private fun isTail(x: Int, end: Int): Boolean { for (k in x until end) if (c.text[k] != ' ') return k == x && x == end - 1; return true }
    private fun spreads(x: Int): Boolean { val ch = c.text[x]; return ch == ' ' || ch == '\u00A0' || ch.code >= 0x2E80 && !ch.isLowSurrogate() && Characters.has(ch.code, Characters.WIDE) && ch.code !in 0xAC00..0xD7FF }

    /** Puts the pieces into their order from the left and builds the boxes around them. Places are on the line-left axis and from the top of the line. */
    private fun visual(startX: Int, height: Int): List<Fragment.Child> {
        val leaves = ArrayList<Piece>()
        // An inline box without anything on this line still has a place.
        for ((k, p) in pieces.withIndex()) {
            val kind = p.item.kind
            if (kind == InlineItem.Kind.OPEN) { if (k + 1 < pieces.size && pieces[k + 1].item.kind == InlineItem.Kind.CLOSE && pieces[k + 1].item.box === p.item.box || k + 1 == pieces.size) leaves.add(p); continue }
            if (kind == InlineItem.Kind.CLOSE) { if (k == 0) leaves.add(p); continue }
            leaves.add(p)
        }
        val n = leaves.size
        val visual: List<Piece>
        if (!c.isRtlOrMixed) visual = leaves else {
            val base = if (d.isRtl) 1 else 0
            val levels = IntArray(n) { leaves[it].item.level }
            // White space at the end of the line follows the direction of the block.
            var k = n - 1
            while (k >= 0 && (leaves[k].isHidden || leaves[k].item.kind != InlineItem.Kind.TEXT && leaves[k].item.kind != InlineItem.Kind.ATOMIC || leaves[k].item.kind == InlineItem.Kind.TEXT && (leaves[k].start until leaves[k].end).all { c.text[it] == ' ' })) { if (leaves[k].item.kind != InlineItem.Kind.OPEN) levels[k] = base; k-- }
            val o = Bidi.reorderVisually(levels)
            visual = List(n) { leaves[o[it]] }
        }
        // The first and the last leaf of each box from the left.
        val lastOf = HashMap<State, Int>(); val firstOf = HashMap<State, Int>()
        val isPlain = !c.isRtlOrMixed
        fun isLastLeaf(s: State, k: Int): Boolean = lastOf[s] == k
        fun isFirstLeaf(s: State, k: Int): Boolean = firstOf[s] == k
        for (k in 0 until n) { var s: State? = visual[k].state?.let { if (visual[k].item.kind == InlineItem.Kind.ATOMIC && it.box === visual[k].item.box) it.parent else it }; while (s != null && s !== root) { if (s !in firstOf) firstOf[s] = k; if (lastOf[s] == k) break; lastOf[s] = k; s = s.parent } }

        val out = ArrayList<Fragment.Child>()
        val open = ArrayList<State>()
        var x = startX
        fun add(f: Fragment, ax: Int, ay: Int) { val o = open.lastOrNull(); if (o == null) out.add(Fragment.Child(f, ax, ay)) else o.children.add(Fragment.Child(f, ax, ay)) }
        fun edges(s: State): Triple<Edges, Edges, Boolean> { val m = s.box.style.margins(s.box.direction, flow.contentInline); val bp = s.box.style.border + s.box.style.padding(flow.contentInline); return Triple(m, bp, s.box.direction.isRtl != d.mode.isFlippedInline && false || s.box.direction.isRtl) }
        fun close(k: Int) {
            val s = open.removeAt(open.size - 1)
            val (m, bp, rtl) = edges(s)
            val ends = isLastLeaf(s, k) && (if (rtl) s.hasStart else s.hasEnd)
            val right = if (ends) (if (rtl) bp.inlineStart else bp.inlineEnd) else 0
            x += right
            val starts = isFirstPiece[s] == true && (if (rtl) s.hasEnd else s.hasStart)
            val w = x - s.x
            val edgesHere = Edges(if (if (rtl) ends else starts) 1 else 0, if (if (rtl) starts else ends) 1 else 0, 1, 1)
            val b = s.box.style.border; val pad = s.box.style.padding(flow.contentInline)
            fun only(e: Edges) = Edges(e.inlineStart * edgesHere.inlineStart, e.inlineEnd * edgesHere.inlineEnd, e.blockStart, e.blockEnd)
            val top = lineAscent + s.shift - s.fontAscent - bp.blockStart
            val h = s.fontAscent + s.fontDescent + bp.block
            val fw = d.width(w, h); val fh = d.height(w, h)
            val list = ArrayList<Fragment.Child>(s.children.size)
            var cover: Rect? = null
            val seekers = ArrayList<Seeker>(0)
            for (c in s.children) {
                val rel = Fragment.Child(c.fragment, c.x - s.x, c.y - top)
                val r = Fragment.Child(c.fragment, physX(rel, fw), physY(rel, fh))
                list.add(r)
                val f = c.fragment
                val q = Rect(r.x, r.y, f.width, f.height)
                if (f !is TextFragment) cover = cover?.covering(q) ?: q
                f.overflow?.let { o -> if (!(f is BoxFragment && f.isClipped())) cover = (cover ?: q).covering(o.moved(r.x, r.y)) }
                for (z in f.seekers) seekers.add(z.moved(r.x, r.y))
            }
            val f = BoxFragment(fw, fh, s.box, list, Sides.of(only(b), s.box.direction), Sides.of(only(pad), s.box.direction), INDEFINITE, INDEFINITE, seekers, cover, s.hasStart && (if (rtl) ends else starts), s.hasEnd && (if (rtl) starts else ends), style = s.css)
            var ax = s.x; var ay = top
            if (s.box.style.position == Position.RELATIVE) { val (dx, dy) = flow.relative(s.box, flow.contentInline, flow.known.orZero()); if (!d.isVertical) { ax += dx; ay += dy } else { ax += if (d.mode.isFlippedInline) -dy else dy; ay += if (d.mode.isFlippedBlocks) -dx else dx } }
            add(f, ax, ay)
            if (ends) x += if (rtl) m.inlineStart else m.inlineEnd
            s.children = ArrayList()
        }
        fun open(s: State, k: Int) {
            val (m, bp, rtl) = edges(s)
            val starts = isFirstLeaf(s, k) && (if (rtl) s.hasEnd else s.hasStart)
            isFirstPiece[s] = isFirstLeaf(s, k)
            if (starts) x += if (rtl) m.inlineEnd else m.inlineStart
            s.x = x
            if (starts) x += if (rtl) bp.inlineEnd else bp.inlineStart
            open.add(s)
        }
        for (k in 0 until n) {
            val p = visual[k]
            var s: State = p.state!!
            if (p.item.kind == InlineItem.Kind.ATOMIC && s.box === p.item.box) s = s.parent!!
            // Close and open boxes until the ones around this leaf are open.
            val path = ArrayList<State>()
            var q: State = s
            while (q !== root && !(q.depth <= open.size && open[q.depth - 1] === q)) { path.add(q); q = q.parent!! }
            val keep = q.depth
            while (open.size > keep) close(k - 1)
            for (z in path.reversed()) open(z, k)
            p.x = x
            leaf(p, x, ::add)
            x += p.width + (p.hyphen?.width ?: 0)
        }
        while (open.isNotEmpty()) close(n - 1)
        return out
    }
    private val isFirstPiece = HashMap<State, Boolean>()

    private fun leaf(p: Piece, x: Int, add: (Fragment, Int, Int) -> Unit) {
        val s = p.state!!
        val i = p.item
        when (i.kind) {
            InlineItem.Kind.TEXT, InlineItem.Kind.TAB, InlineItem.Kind.BREAK -> {
                val r = if (i.kind == InlineItem.Kind.TEXT && !p.isHidden) slice(i, p.start, p.end) else null
                val h = s.fontAscent + s.fontDescent
                val rtl = i.isRtl
                val y = lineAscent + s.shift - s.fontAscent
                val hx = p.hyphen
                if (hx != null && rtl) add(hx, x, y)
                add(TextFragment(d.width(p.width, h), d.height(p.width, h), i.box, c, p.start, p.end, r?.shape, i.pick, if (s.css !== s.box.css) firstLineStyle(i.box, s) else i.box.css, s.fontAscent, i.letterSpace, i.wordSpace, rtl, i.orientation, spread = p.spread), x + if (hx != null && rtl) hx.width else 0, y)
                if (hx != null && !rtl) add(hx, x + p.width, y)
            }
            InlineItem.Kind.ATOMIC -> {
                val f = p.result!!.fragment
                val m = p.edges
                val ih = d.block(f.width, f.height)
                val h = ih + m.block
                val a = atomAscent(i.box, f, m, h)
                val shift = if (s.box === i.box) s.shift else atoms.getValue(p)
                var ax = x + if (d.isRtl) m.inlineEnd else m.inlineStart
                var ay = lineAscent + shift - a + m.blockStart
                if (i.box.style.position == Position.RELATIVE) { val (dx, dy) = flow.relative(i.box, flow.contentInline, flow.known.orZero()); if (!d.isVertical) { ax += dx; ay += dy } else { ax += if (d.mode.isFlippedInline) -dy else dy; ay += if (d.mode.isFlippedBlocks) -dx else dx } }
                add(f, ax, ay)
            }
            else -> Unit
        }
    }
    private fun firstLineStyle(b: LayoutBox, s: State): ComputedStyle = b.css
}

/** The smallest and the best width of the lines of a block. */
internal class InlineSizes(private val e: Engine, private val box: LayoutBox) {
    suspend fun run(): MinMax {
        val known = box.inline
        val c = if (known != null && known.fontVersion == e.book.version) known else InlineBuilder(e, box).build().also { box.inline = it }
        val d = box.direction
        val indent = box.css[P.TEXT_INDENT].spaceItems[0].let { Length.of(it).orZero(0) }
        var min = 0; var max = 0
        // The current piece without a break, and the current line, each with the spaces at its end.
        var word = indent; var wordSpace = 0
        var line = indent; var lineSpace = 0
        var left = 0; var right = 0
        var isStart = true
        fun endWord() { min = maxOf(min, word - wordSpace); word = 0; wordSpace = 0 }
        fun endLine() { endWord(); max = maxOf(max, line - lineSpace + left + right); line = 0; lineSpace = 0; left = 0; right = 0; isStart = true }
        for (i in c.items) {
            when (i.kind) {
                InlineItem.Kind.OPEN, InlineItem.Kind.CLOSE -> {
                    if (i.kind == InlineItem.Kind.OPEN && i.start > 0 && c.breaks[i.start]) endWord()
                    val st = i.box.style; val own = i.box.direction
                    val m = st.margins(own, 0); val bp = st.border + st.padding(0)
                    val w = if (i.kind == InlineItem.Kind.OPEN) m.inlineStart + bp.inlineStart else m.inlineEnd + bp.inlineEnd
                    word += w; line += w
                }
                InlineItem.Kind.BREAK -> endLine()
                InlineItem.Kind.OPPORTUNITY -> endWord()
                InlineItem.Kind.CONTROL, InlineItem.Kind.ABSOLUTE -> Unit
                InlineItem.Kind.BLOCK -> { endLine(); val m = e.outerSizes(i.box, d); min = maxOf(min, m.min); max = maxOf(max, m.max) }
                InlineItem.Kind.FLOAT -> {
                    val m = e.outerSizes(i.box, d)
                    if (i.box.style.clears) { max = maxOf(max, left + right + line - lineSpace); if (i.box.style.clearsLeft(d)) left = 0; if (i.box.style.clearsRight(d)) right = 0 }
                    if (i.box.style.floatsLeft(d)) left += m.max else right += m.max
                    min = maxOf(min, m.min)
                }
                InlineItem.Kind.ATOMIC -> {
                    if (i.start > 0 && c.breaks[i.start]) endWord()
                    val m = e.outerSizes(i.box, d)
                    word += m.min; wordSpace = 0
                    line += m.max; lineSpace = 0
                    if (c.breaks[i.end]) endWord()
                    isStart = false
                }
                InlineItem.Kind.TAB -> { val w = e.book.font(i.box.css).spaceWidth.units() * 8; line += w; word += w; if (c.breaks[i.end]) endWord() }
                InlineItem.Kind.TEXT -> {
                    var from = i.start
                    if (isStart && !i.box.style.keepsSpaces) while (from < i.end && c.text[from] == ' ') from++
                    if (from == i.end) continue
                    if (from > 0 && from == i.start && c.breaks[from]) endWord()
                    isStart = false
                    fun up(a: Int, b: Int) = ceil(i.advance(a - i.start, b - i.start) * 64 - 0.0001).toInt()
                    val hangs = i.box.style.let { it.collapse != "break-spaces" && (it.wraps || !it.keepsSpaces) }
                    fun space(a: Int, b: Int): Int { if (!hangs) return 0; var x = b; while (x > a && c.text[x - 1] == ' ') x--; return if (x == b) 0 else up(x, b) }
                    val w = up(from, i.end)
                    val s = space(from, i.end)
                    line += w; lineSpace = if (s == w) lineSpace + s else s
                    val css = i.box.css
                    val anywhere = i.box.style.wraps && (css.word(P.OVERFLOW_WRAP) == "anywhere" || css.word(P.WORD_BREAK) == "break-word" || css.word(P.LINE_BREAK) == "anywhere")
                    var a = from
                    if (anywhere) { while (a < i.end) { val n = Characters.clusterEnd(c.text, a, i.end); min = maxOf(min, up(a, n)); a = n }; word = 0; wordSpace = 0; continue }
                    for (x in from + 1..i.end) if (x == i.end || c.breaks[x]) {
                        val v = up(a, x); val t = space(a, x)
                        word += v; wordSpace = if (t == v) wordSpace + t else t
                        if (x < i.end) endWord()
                        a = x
                    }
                }
            }
        }
        endLine()
        return MinMax(min.atLeastZero(), maxOf(max, min, 0))
    }
}
