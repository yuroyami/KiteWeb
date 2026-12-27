package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.css.P

/** Collects the pieces of one box in its own direction, and makes the fragment out of them when the size is known. */
internal open class Frame(val e: Engine, val box: LayoutBox, val s: Space) {
    val st = box.style
    val d = st.direction
    val border: Edges = (s.table as? CellEdges)?.border ?: st.border
    var padding = st.padding(s.percentInline.orZero()).let { if (box.legendRoom > 0) it + Edges(0, 0, box.legendRoom, 0) else it }
    var bp = border + padding
    var inlineSize = 0
    val contentInline get() = (inlineSize - bp.inline).atLeastZero()

    class Placed(val fragment: Fragment, var inline: Int, var block: Int, /** Whether [block] counts from the top of the flow root. */ var isAbsolute: Boolean = false, val moves: LayoutBox? = null)
    val placed = ArrayList<Placed>()
    /** A box out of the flow with the place of its corner in the logical frame of this box. */
    class Found(val box: LayoutBox, var inline: Int, var block: Int, val inlineEdge: Seeker.Edge = Seeker.Edge.START, val blockEdge: Seeker.Edge = Seeker.Edge.START, val holder: LayoutBox? = null, var isAbsolute: Boolean = false)
    val found = ArrayList<Found>()
    var firstBaseline = INDEFINITE
    var lastBaseline = INDEFINITE
    var extra: Any? = null

    /** Makes this a box without edges, [inline] wide: a row, or a group of rows or columns. */
    fun plain(inline: Int) { padding = Edges.NONE; bp = Edges.NONE; inlineSize = inline }

    /** The baselines of a child that stands at [block]. */
    fun takeBaselines(f: BoxFragment, block: Int) {
        val c = f.box
        if (c.direction.isAcross(d) || c.style.containsLayout) return
        if (f.firstBaseline != INDEFINITE && firstBaseline == INDEFINITE) firstBaseline = block + f.firstBaseline
        if (f.lastBaseline != INDEFINITE) lastBaseline = block + f.lastBaseline
    }

    /** Where an item has its baseline: how far from its margin edge on the physical side [side]. */
    class Spot(val side: Int, val at: Int)
    /**
     * The baseline of the item [f] (CSS Box Alignment 3, 9). [onBlock] says that the items move along the block axis of this box, as in a row;
     * otherwise they move along the lines, and their baselines are those of vertical text.
     */
    fun spot(f: BoxFragment, margins: Edges, onBlock: Boolean, last: Boolean): Spot {
        val o = f.box.direction
        val isParallel = !o.isAcross(d)
        val m = if (onBlock) (if (isParallel) o else d) else if (isParallel) Direction.of(if (d.isVertical) WritingMode.HORIZONTAL else WritingMode.VERTICAL_LR, false) else o
        val own = if (m.isVertical != o.isVertical || f.box.style.containsLayout) INDEFINITE else if (last) f.lastBaseline else f.firstBaseline
        val size = if (m.isVertical) f.width else f.height
        val b = if (own != INDEFINITE) (if (f.box.style.scrolls) own.coerceIn(0, size) else own) else if (d.mode == WritingMode.VERTICAL_LR || d.mode == WritingMode.VERTICAL_RL) size / 2 else if (m.mode.isFlippedLines) 0 else size
        val side = if (last) m.blockEnd else m.blockStart
        return Spot(side, margins.physical(d, side) + if (last) size - b else b)
    }

    /** Moves everything down by [by], for content that does not stand at the start. */
    fun shift(by: Int) { if (by == 0) return; for (p in placed) p.block += by; for (f in found) f.block += by; if (firstBaseline != INDEFINITE) firstBaseline += by; if (lastBaseline != INDEFINITE) lastBaseline += by }

    /** The fragment of the box, [block] tall, with the boxes that belong to it. */
    suspend fun commit(block: Int, hasStart: Boolean = true, hasEnd: Boolean = true, padInFlow: Boolean = true): BoxFragment {
        val width = d.width(inlineSize, block); val height = d.height(inlineSize, block)
        val out = ArrayList<Fragment.Child>(placed.size)
        val seekers = ArrayList<Seeker>(0)
        var cover: Rect? = null
        fun covers(r: Rect) { cover = cover?.covering(r) ?: r }
        /** The boxes in the flow, whose far padding belongs to the area that scrolls. */
        var inside: Rect? = null
        val clips = box.style.let { it.scrolls || it.overflowX == Overflow.CLIP }
        for (p in placed) {
            val f = p.fragment
            var x = d.x(p.inline, p.block, f.width, width); var y = d.y(p.inline, p.block, f.height, height)
            if (p.moves != null && p.moves.style.position == Position.RELATIVE) { val m = relative(p.moves, contentInline, if (block > 0) (block - bp.block).atLeastZero() else 0); x += m.first; y += m.second }
            out.add(Fragment.Child(f, x, y))
            for (k in f.seekers) seekers.add(k.moved(x, y))
            if (f.width > 0 || f.height > 0) covers(Rect(x, y, f.width, f.height))
            if (clips) {
                var r = Rect(x, y, f.width, f.height)
                if (padsAround && p.moves != null) { val m = p.moves.style.margins(d, contentInline); val t = m.physical(d, TOP); val l = m.physical(d, LEFT); r = Rect(r.x - l, r.y - t, r.width + l + m.physical(d, RIGHT), r.height + t + m.physical(d, BOTTOM)) }
                inside = inside?.covering(r) ?: r
            }
            val o = overflowOf(f)
            if (o != null) covers(o.moved(x, y))
        }
        for (f in found) {
            // The corner by the direction of this box.
            val x = d.x(f.inline, f.block, 0, width); val y = d.y(f.inline, f.block, 0, height)
            seekers.add(Seeker(f.box, x, y, d, f.inlineEdge, f.blockEdge, f.holder))
        }
        // The space for content that scrolls goes to the end of the padding.
        if (clips && cover != null && padInFlow) {
            val c = inside!!
            val inlineEnd = if (box.hasInlineChildren || true) padding.inlineEnd else 0
            var l = c.x; var t = c.y; var r = c.right; var b = c.bottom
            fun grow(side: Int, by: Int) { when (side) { LEFT -> l -= by; RIGHT -> r += by; TOP -> t -= by; else -> b += by } }
            grow(d.blockEnd, padding.blockEnd); grow(d.inlineEnd, if (st.scrolls) inlineEnd else 0)
            if (padsAround) { grow(d.blockStart, padding.blockStart); grow(d.inlineStart, padding.inlineStart) }
            covers(Rect(l, t, r - l, b - t))
        }
        val left = ArrayList<Seeker>(0)
        if (seekers.isNotEmpty()) {
            val b = Sides.of(border, d)
            val area = Rect(b.left, b.top, (width - b.left - b.right).atLeastZero(), (height - b.top - b.bottom).atLeastZero())
            var queue: List<Seeker> = seekers
            // A box that is found can hold more of them, which come back with it.
            while (queue.isNotEmpty()) {
                val next = ArrayList<Seeker>()
                for (k in queue) {
                    val isFixed = k.box.style.position == Position.FIXED
                    var holder: Rect? = null
                    var ownerDirection = d
                    if (k.holder != null && (if (isFixed) k.holder.style.holdsFixed else true)) { val h = holderArea(k.holder, out); if (h != null) { holder = h; ownerDirection = k.holder.direction } else if (box.parent != null) { left.add(k); continue } }
                    if (holder == null && (box.parent == null || (if (isFixed) st.holdsFixed else st.holdsAbsolute))) holder = areaOf(k.box, area)
                    if (holder == null) { left.add(k); continue }
                    val c = OutOfFlow(e, k, holder, ownerDirection, isFixed && box.parent == null).run()
                    out.add(c)
                    val f = c.fragment
                    if (!(isFixed && box.parent == null)) { covers(Rect(c.x, c.y, f.width, f.height)); overflowOf(f)?.let { covers(it.moved(c.x, c.y)) } }
                    for (m in f.seekers) next.add(m.moved(c.x, c.y))
                }
                queue = next
            }
        }
        return BoxFragment(width, height, box, out, Sides.of(border, d), Sides.of(padding, d), firstBaseline, lastBaseline, left, cover, hasStart, hasEnd, extra)
    }
    /** The area that holds an absolute child: the padding box, or the cells of a grid. */
    /** Whether the space around the content that scrolls counts on all sides, with the margins of the items: in a flex box and a grid. */
    protected open val padsAround get() = false
    open suspend fun areaOf(child: LayoutBox, padding: Rect): Rect = padding

    /** What [f] covers outside of its box, as its parent sees it. */
    private fun overflowOf(f: Fragment): Rect? { if (f is BoxFragment && f.isClipped()) return null; return f.overflow }

    /** The area of an inline box that holds absolute boxes: from the start of its first piece to the end of its last. */
    private fun holderArea(h: LayoutBox, all: List<Fragment.Child>): Rect? {
        var first: Rect? = null; var last: Rect? = null
        class Step(val f: Fragment, val x: Int, val y: Int)
        val stack = ArrayList<Step>()
        for (i in all.indices.reversed()) if (all[i].fragment is LineFragment) stack.add(Step(all[i].fragment, all[i].x, all[i].y))
        while (stack.isNotEmpty()) {
            val s = stack.removeAt(stack.size - 1)
            if (s.f is BoxFragment) {
                if (s.f.box === h) { val b = s.f.border; val r = Rect(s.x + b.left, s.y + b.top, s.f.paddingWidth, s.f.paddingHeight); if (first == null) first = r; last = r; continue }
                if (!s.f.isInlineBox) continue
            }
            for (i in s.f.children.indices.reversed()) { val c = s.f.children[i]; stack.add(Step(c.fragment, s.x + c.x, s.y + c.y)) }
        }
        val a = first ?: return null; val b = last!!
        if (a === b) return a
        val rtl = h.direction.isRtl
        return if (d.isVertical) Rect(minOf(a.x, b.x), a.y, maxOf(a.right, b.right) - minOf(a.x, b.x), (b.bottom - a.y).atLeastZero()) else if (rtl) Rect(b.x, a.y, (a.right - b.x).atLeastZero(), (b.bottom - a.y).atLeastZero()) else Rect(a.x, a.y, (b.right - a.x).atLeastZero(), (b.bottom - a.y).atLeastZero())
    }

    /** How far `position: relative` moves [c], on x and y. */
    fun relative(c: LayoutBox, inlineBase: Int, blockBase: Int): Pair<Int, Int> {
        val t = c.style
        val w = d.width(inlineBase, blockBase); val h = d.height(inlineBase, blockBase)
        val blockKnown = s.fixedBlock != INDEFINITE || e.blockOf(box, st.blockSize(d), s, bp) != null
        val hBase = if (d.isVertical || blockKnown) h else INDEFINITE; val wBase = if (!d.isVertical || blockKnown) w else INDEFINITE
        val l = t.inset(LEFT).of(wBase); val r = t.inset(RIGHT).of(wBase); val top = t.inset(TOP).of(hBase); val b = t.inset(BOTTOM).of(hBase)
        val x = if (l != null && (r == null || !(d.isRtl && !d.isVertical))) l else if (r != null) -r else 0
        return x to (if (top != null && (b == null || !(d.isVertical && d.isRtl))) top else if (b != null) -b else 0)
    }
}
internal fun BoxFragment.isClipped(): Boolean = box.style.let { it.scrolls || it.overflowX == Overflow.CLIP && it.overflowY == Overflow.CLIP || it.containsPaint } && box.kind != BoxKind.INLINE
