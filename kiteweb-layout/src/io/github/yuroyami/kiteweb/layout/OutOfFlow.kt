package io.github.yuroyami.kiteweb.layout

/** Finds the size and the place of a box with `position: absolute` or `fixed` (CSS Positioned Layout 3, 4). */
internal class OutOfFlow(val e: Engine, val seeker: Seeker, /** The area of the box that holds it. */ val area: Rect, val container: Direction, val isWindow: Boolean) {
    private val box = seeker.box
    private val st = box.style
    private val d = st.direction

    /** One axis: the start inset, the size and the end inset, some of them open. */
    private class Axis(val offset: Int, val size: Int, val marginStart: Int)

    suspend fun run(): Fragment.Child {
        // All sides are physical here, and the box thinks in its own direction.
        val aw = area.width; val ah = area.height
        val inlineArea = d.inline(aw, ah); val blockArea = d.block(aw, ah)
        val bp = e.edges(box, container.inline(aw, ah))
        val percent = container.inline(aw, ah)
        val s = Space(d, inlineArea, blockArea, inlineArea, blockArea)

        // The static place, measured from the start sides of the area.
        val sx = seeker.x - area.x; val sy = seeker.y - area.y

        val iStart = st.inset(d.inlineStart).of(inlineArea); val iEnd = st.inset(d.inlineEnd).of(inlineArea)
        val bStart = st.inset(d.blockStart).of(blockArea); val bEnd = st.inset(d.blockEnd).of(blockArea)
        val mis = st.margin(d.inlineStart).of(percent); val mie = st.margin(d.inlineEnd).of(percent)
        val mbs = st.margin(d.blockStart).of(percent); val mbe = st.margin(d.blockEnd).of(percent)

        // The space for the inline size: between the insets, or from the static place to the far side.
        val staticInline = staticStart(isInline = true, sx, sy, aw, ah)
        val inlineRoom = room(iStart, iEnd, inlineArea, staticInline, edgeOn(true))
        val justify = st.justifySelf.word.let { if (it == "auto" || it == "normal") "" else it }
        val align = st.alignSelf.word.let { if (it == "auto" || it == "normal") "" else it }
        val margins = (mis ?: 0) + (mie ?: 0)
        val hasRatio = e.ratio(box) > 0 || box.isReplaced
        val fillsInline = iStart != null && iEnd != null && !box.isReplaced && st.inner != Inner.TABLE && box.control == null && (justify.isEmpty() || justify == "stretch") &&
            !(hasRatio && (e.blockOf(box, st.blockSize(d), s, bp) != null || bStart != null && bEnd != null && st.blockSize(d).isAuto && align == "stretch"))
        val room = Space(d, inlineRoom, blockArea, inlineArea, blockArea, fills = fillsInline)
        val fillsBlockAuto = bStart != null && bEnd != null && st.blockSize(d).isAuto && !box.isReplaced && st.inner != Inner.TABLE && box.control == null && (align.isEmpty() || align == "stretch") && !(hasRatio && !(align == "stretch"))
        val blockRoom = (blockArea - (bStart ?: 0) - (bEnd ?: 0) - (mbs ?: 0) - (mbe ?: 0)).atLeastZero()
        var inline: Int
        if (box.isReplaced) inline = e.layout(box, Space(d, inlineRoom, blockArea, inlineArea, blockArea)).fragment.let { d.inline(it.width, it.height) }
        else inline = e.inlineSize(box, if (fillsBlockAuto && hasRatio) Space(d, inlineRoom, blockArea, inlineArea, blockArea, fixedBlock = maxOf(blockRoom, bp.block), fills = fillsInline) else room, bp)

        // The block size may need the content.
        val fixed = e.blockSize(box, Space(d, inlineArea, blockArea, inlineArea, blockArea), bp, inline, INDEFINITE)
        val block = if (fillsBlockAuto) e.clampBlock(box, s, bp, maxOf(blockRoom, bp.block)) else fixed
        val r = e.layout(box, Space(d, (inlineRoom - margins).atLeastZero(), blockArea, inlineArea, blockArea, fixedInline = inline, fixedBlock = if (block != INDEFINITE && (fillsBlockAuto || st.blockSize(d).let { it is Length.Fixed || it.hasPercent })) block else INDEFINITE))
        inline = d.inline(r.fragment.width, r.fragment.height)
        val blockSize = d.block(r.fragment.width, r.fragment.height)

        val i = place(iStart, iEnd, inlineArea, inline, mis, mie, staticInline, edgeOn(true), justify, isInline = true)
        val b = place(bStart, bEnd, blockArea, blockSize, mbs, mbe, staticStart(isInline = false, sx, sy, aw, ah), edgeOn(false), align, isInline = false)
        return Fragment.Child(r.fragment, area.x + d.x(i, b, r.fragment.width, aw), area.y + d.y(i, b, r.fragment.height, ah))
    }

    /** The static place on one axis of the box, counted from the start side of the area. */
    private fun staticStart(isInline: Boolean, sx: Int, sy: Int, aw: Int, ah: Int): Int = when (if (isInline) d.inlineStart else d.blockStart) { LEFT -> sx; RIGHT -> aw - sx; TOP -> sy; else -> ah - sy }
    /** Which side of the box stands at the static place, on an axis of the box. */
    private fun edgeOn(isInline: Boolean): Seeker.Edge {
        val p = seeker.direction
        val side = if (isInline) d.inlineStart else d.blockStart
        val isParentInline = side == p.inlineStart || side == p.inlineEnd
        val edge = if (isParentInline) seeker.inlineEdge else seeker.blockEdge
        val isSame = side == if (isParentInline) p.inlineStart else p.blockStart
        return if (isSame || edge == Seeker.Edge.CENTER) edge else if (edge == Seeker.Edge.START) Seeker.Edge.END else Seeker.Edge.START
    }
    private fun room(start: Int?, end: Int?, size: Int, static: Int, edge: Seeker.Edge): Int = when {
        start == null && end == null -> when (edge) { Seeker.Edge.START -> size - static; Seeker.Edge.END -> static; Seeker.Edge.CENTER -> 2 * minOf(static, size - static) }
        else -> size - (start ?: 0) - (end ?: 0)
    }.atLeastZero()

    private fun place(start: Int?, end: Int?, size: Int, own: Int, ms: Int?, me: Int?, static: Int, edge: Seeker.Edge, align: String, isInline: Boolean): Int {
        val a = ms ?: 0; val b = me ?: 0
        if (start == null && end == null) return when (edge) { Seeker.Edge.START -> static + a; Seeker.Edge.END -> static - own - b; Seeker.Edge.CENTER -> static - (own + a + b) / 2 + a }
        if (start == null) return size - end!! - b - own
        if (end == null) return start + a
        val free = size - start - end - own
        if (align.isEmpty() || align == "stretch") {
            if (ms == null && me == null) return if (free < 0 && isInline) start else start + free / 2
            if (ms == null) return start + free - b
            // Too many numbers: the side that ends the text of the container gives way.
            val sameStart = if (isInline) isSameStart(d.inlineStart) else isSameStart(d.blockStart)
            return if (sameStart || me == null) start + a else size - end - b - own
        }
        val left = free - a - b
        return start + a + when (align) {
            "center" -> if (left < 0 && st.alignSelf.isSafe) 0 else left / 2
            "end", "flex-end", "self-end", "right" -> if (align == "right" && isInline && d.inlineStart == RIGHT) 0 else left
            "left" -> if (isInline && d.inlineStart == RIGHT) left else 0
            else -> 0
        }
    }
    private fun isSameStart(side: Int) = side == container.inlineStart || side == container.blockStart
}
