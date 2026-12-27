package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.base.TreeLoop
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.KiteElement
import kotlin.math.ceil
import kotlin.math.floor

/**
 * One run over the boxes of a page. Each box gets a [Space] and gives a [Result]; nothing else goes from a parent to a child or back,
 * so a box that did not change gives the fragment that it remembers when it gets the same space again.
 */
internal class Engine(val loop: TreeLoop, val book: FontBook, val source: ContentSource, val isQuirks: Boolean, val windowWidth: Int, val windowHeight: Int, val hyphenator: Hyphenator?) {
    /** Marks a grid that another grid only asks for its items. */
    val nestedSpace = Space(Direction.DEFAULT, INDEFINITE, INDEFINITE, INDEFINITE, INDEFINITE)
    /** How many boxes were laid out and not found in a memory. */
    var count = 0
    /** Bodies of tables, grids and flex boxes ask a child for its size and then lay it out: both answers stay. */
    private val memorySize = 4

    suspend fun layout(box: LayoutBox, space: Space): Result {
        val own = box.direction
        val s = if (own.isAcross(space.direction)) turned(space, box) else space
        for (i in box.memory.indices) {
            val r = box.memory[i]
            if (!r.space.isSame(s)) continue
            // Without floats, a box is the same at every height of the page.
            if (r.result.meetsFloats || s.floats != null && s.floats.reachesBelow(s.flowBlock plusSafe minOf(s.margin.negative, 0))) { if (box.isFlowRoot && !r.result.meetsFloats) return r.result; continue }
            if (i > 0) { box.memory.removeAt(i); box.memory.add(0, r) }
            val old = r.result
            if (old.flowBlock == INDEFINITE || r.space.flowBlock == s.flowBlock) return old
            return Result(old.fragment, old.flowBlock + (s.flowBlock - r.space.flowBlock), old.end, old.token, INDEFINITE, false, old.isBad, old.contentBlock)
        }
        loop.checkpoint()
        count++
        val result = loop.nest { run(box, s) }
        if (result.retry == INDEFINITE && s.clamp == null) {
            while (box.memory.size >= memorySize) box.memory.removeAt(box.memory.size - 1)
            box.memory.add(0, Remembered(s, result))
        }
        return result
    }

    /** The space as a box sees it whose lines stand across the lines of the parent. */
    private fun turned(s: Space, box: LayoutBox): Space {
        val room = if (s.block != INDEFINITE) s.block else if (s.direction.isVertical) windowWidth else windowHeight
        return Space(box.direction, room, s.inline, if (s.percentBlock == INDEFINITE) room else s.percentBlock, s.percentInline, s.fixedBlock, s.fixedInline, true, s.fillsBlock, s.fills && false,
            pages = null, cellBaseline = INDEFINITE, table = s.table)
    }

    private suspend fun run(box: LayoutBox, s: Space): Result = if (box.legend != null && s.token == null) fieldset(box, box.legend!!, s) else { box.legendRoom = 0; runNow(box, s) }

    /** A fieldset: the legend lies in the middle of the border at the block start, and the rest starts below it. */
    private suspend fun fieldset(box: LayoutBox, legend: LayoutBox, s: Space): Result {
        val d = box.direction; val st = box.style
        box.legendRoom = 0
        val bp = edges(box, s.percentInline)
        val room = (inlineSize(box, s, bp) - bp.inline).atLeastZero()
        val r = layout(legend, Space(d, room, INDEFINITE, room, INDEFINITE))
        val m = legend.style.margins(d, room)
        val inline = d.inline(r.fragment.width, r.fragment.height); val block = d.block(r.fragment.width, r.fragment.height)
        val line = st.border.blockStart
        box.legendRoom = (block + m.blockEnd - line).atLeastZero()
        val out = runNow(box, s)
        val f = out.fragment
        val free = (room - inline - m.inline).atLeastZero()
        val word = legend.element?.attribute("align")?.lowercase()?.takeIf { it == "center" || it == "right" || it == "left" } ?: legend.style.justifySelf.word
        val startAuto = legend.style.margin(d.inlineStart).isAuto; val endAuto = legend.style.margin(d.inlineEnd).isAuto
        val move = when { startAuto && endAuto -> free / 2; startAuto -> free; endAuto -> 0; word == "center" -> free / 2; word == "end" || word == "flex-end" -> free; word == "right" -> if (d.isRtl) 0 else free; word == "left" -> if (d.isRtl) free else 0; else -> 0 }
        val y = ((line - block) / 2).atLeastZero()
        val i = bp.inlineStart + m.inlineStart + move
        val at = Fragment.Child(r.fragment, d.x(i, y, r.fragment.width, f.width), d.y(i, y, r.fragment.height, f.height))
        val g = BoxFragment(f.width, f.height, box, f.children + at, f.border, f.padding, f.firstBaseline, f.lastBaseline, f.seekers + r.fragment.seekers.map { it.moved(at.x, at.y) }, f.overflow, f.hasStart, f.hasEnd, f.extra, f.style)
        g.autoMargins = f.autoMargins; g.legend = at; g.frameStart = ((block - line) / 2).atLeastZero()
        return Result(g, out.flowBlock, out.end, out.token, out.retry, out.meetsFloats, out.isBad, out.contentBlock)
    }
    private suspend fun runNow(box: LayoutBox, s: Space): Result = when {
        box.isReplaced -> replaced(box, s)
        box.isInlineLevel && !box.isAtomic -> Flow(this, box, s).run()
        box.style.inner == Inner.FLEX || box.style.inner == Inner.OLD_BOX && box.css.word(P.WEBKIT_LINE_CLAMP) == "none" -> Flex(this, box, s).run()
        box.style.inner == Inner.GRID -> Grid(this, box, s).run()
        box.style.inner == Inner.TABLE -> Table(this, box, s).run()
        box.style.isMultiColumn && box.control == null -> Columns(this, box, s).run()
        else -> Flow(this, box, s).run()
    }

    // ---- Inline sizes ----

    fun edges(box: LayoutBox, percent: Int): Edges = (box.style.border + box.style.padding(if (percent == INDEFINITE) 0 else percent)).let { if (box.legendRoom > 0) it + Edges(0, 0, box.legendRoom, 0) else it }

    /** The border box size that [l] asks for on the inline axis, or null for `auto`. */
    suspend fun inlineOf(box: LayoutBox, l: Length, s: Space, bp: Edges, margins: Int): Int? = when (l) {
        is Length.Fixed, is Length.Percent, is Length.Calc -> l.of(s.percentInline)?.let { if (box.style.isBorderBox) maxOf(it, bp.inline) else (it.atLeastZero()) plusSafe bp.inline }
        Length.MinContent -> content(box, s).min plusSafe bp.inline
        Length.MaxContent -> content(box, s).max plusSafe bp.inline
        is Length.FitContent -> {
            val limit = l.limit?.of(s.percentInline)
            val c = content(box, s)
            if (limit != null) maxOf(c.min, minOf(c.max, limit)) plusSafe bp.inline else (c + bp.inline).fit(if (s.inline == INDEFINITE) INDEFINITE else (s.inline - margins).atLeastZero())
        }
        Length.Stretch -> if (s.inline == INDEFINITE) null else maxOf(s.inline - margins, bp.inline)
        is Length.CalcSize -> { val basis = if (l.basis.isAuto) autoInline(box, s, bp, margins) else inlineOf(box, l.basis, s, bp, margins); basis?.let { b -> calcSize(l, if (box.style.isBorderBox) b else b - bp.inline, s.percentInline).let { if (box.style.isBorderBox) maxOf(it, bp.inline) else it.atLeastZero() + bp.inline } } }
        else -> null
    }
    fun calcSize(l: Length.CalcSize, size: Int, percent: Int): Int =
        Calc.evaluate(Calc.simplify(l.node) { v, unit -> if (unit == "%") if (percent == INDEFINITE) 0.0 else v * percent.px / 100 else if (unit == "size") size.px else null }, 0.0).units()

    private suspend fun autoInline(box: LayoutBox, s: Space, bp: Edges, margins: Int): Int {
        if (s.fills && s.inline != INDEFINITE && box.control == null) return maxOf(s.inline - margins, bp.inline)
        return (content(box, s) + bp.inline).fit(if (s.inline == INDEFINITE) INDEFINITE else (s.inline - margins).atLeastZero())
    }

    /** The inline size of the border box of [box]. */
    suspend fun inlineSize(box: LayoutBox, s: Space, bp: Edges): Int {
        if (s.fixedInline != INDEFINITE) return maxOf(s.fixedInline, bp.inline)
        val st = box.style; val d = st.direction
        val margins = st.margins(d, s.percentInline.orZero()).inline
        var size = inlineOf(box, st.inlineSize(d), s, bp, margins)
        val ratio = ratio(box)
        val isAuto = size == null
        if (size == null && ratio > 0) {
            // The size on the other axis and the ratio give this one.
            val b = if (s.fixedBlock != INDEFINITE) s.fixedBlock else blockOf(box, st.blockSize(d), s, edges(box, s.percentInline))
            if (b != null) size = transfer(box, b, bp, ratio, toInline = true)
            else if (s.fills && s.inline != INDEFINITE) size = maxOf(s.inline - margins, bp.inline)
        }
        if (size == null) size = autoInline(box, s, bp, margins)
        return clampInline(box, s, bp, size, isAuto && ratio > 0)
    }
    suspend fun clampInline(box: LayoutBox, s: Space, bp: Edges, size: Int, hasRatio: Boolean = false): Int {
        val st = box.style; val d = st.direction
        val margins = st.margins(d, s.percentInline.orZero()).inline
        var v = size
        inlineOf(box, st.maxInline(d), s, bp, margins)?.let { v = minOf(v, it) }
        val min = st.minInline(d)
        val least = if (min.isAuto) {
            // `min-width: auto` with a ratio keeps the content inside.
            if (hasRatio && !st.scrolls && s.fixedInline == INDEFINITE) minOf(content(box, s).min + bp.inline, inlineOf(box, st.maxInline(d), s, bp, margins) ?: MAX_UNITS) else 0
        } else inlineOf(box, min, s, bp, margins) ?: 0
        return maxOf(v, least, bp.inline)
    }

    /** The preferred ratio of inline size to block size, or 0. */
    fun ratio(box: LayoutBox): Double { val r = box.style.aspectRatio; return if (r == 0.0 || box.control != null && box.style.hasAutoRatio) 0.0 else if (box.direction.isVertical) 1 / r else r }
    fun transfer(box: LayoutBox, border: Int, bp: Edges, ratio: Double, toInline: Boolean): Int {
        val whole = box.style.isBorderBox && !box.style.hasAutoRatio
        return if (toInline) { if (whole) maxOf((border * ratio).toInt(), bp.inline) else ((border - bp.block).atLeastZero() * ratio).toInt() + bp.inline }
        else if (whole) maxOf((border / ratio).toInt(), bp.block) else ((border - bp.inline).atLeastZero() / ratio).toInt() + bp.block
    }

    // ---- Block sizes ----

    /** The border box size that [l] asks for on the block axis without a look at the content, or null. */
    fun blockOf(box: LayoutBox, l: Length, s: Space, bp: Edges): Int? = when (l) {
        is Length.Fixed, is Length.Percent, is Length.Calc -> l.of(percentBlock(box, s))?.let { if (box.style.isBorderBox) maxOf(it, bp.block) else it.atLeastZero() plusSafe (bp.block - box.legendRoom) }
        Length.Stretch -> if (s.block == INDEFINITE) null else maxOf(s.block - box.style.margins(box.direction, s.percentInline.orZero()).block, bp.block)
        else -> null
    }
    private fun percentBlock(box: LayoutBox, s: Space) = s.percentBlock

    /** The block size of the border box, when the content is [content] tall with the edges. [content] can be unknown yet. */
    fun blockSize(box: LayoutBox, s: Space, bp: Edges, inline: Int, content: Int): Int {
        if (s.fixedBlock != INDEFINITE) return maxOf(s.fixedBlock, bp.block)
        val st = box.style; val d = st.direction
        val l = st.blockSize(d)
        var size = blockOf(box, l, s, bp) ?: if (l is Length.CalcSize && content != INDEFINITE) calcSize(l, if (st.isBorderBox) content else content - bp.block, s.percentBlock).let { if (st.isBorderBox) it else it + bp.block } else INDEFINITE
        if (size == INDEFINITE && l.isAuto && s.fillsBlock && s.block != INDEFINITE) size = maxOf(s.block - st.margins(d, s.percentInline.orZero()).block, bp.block)
        var fromRatio = false
        if (size == INDEFINITE) { val r = ratio(box); if (r > 0 && !l.isIntrinsic) { size = transfer(box, inline, bp, r, toInline = false); fromRatio = true } }
        if (size == INDEFINITE) size = content
        // The height of a cell is only the least that it has.
        if (st.role == Role.TABLE_CELL) { if (content == INDEFINITE) return INDEFINITE; size = maxOf(size, content) }
        if (size == INDEFINITE) return INDEFINITE
        return clampBlock(box, s, bp, size, content, fromRatio)
    }
    fun clampBlock(box: LayoutBox, s: Space, bp: Edges, size: Int, content: Int = INDEFINITE, fromRatio: Boolean = false): Int {
        val st = box.style; val d = st.direction
        var v = size
        val max = st.maxBlock(d)
        val most = blockOf(box, max, s, bp) ?: if (max.isIntrinsic && content != INDEFINITE) content else MAX_UNITS
        v = minOf(v, most)
        val min = st.minBlock(d)
        val least = if (min.isAuto) { if (fromRatio && !st.scrolls && content != INDEFINITE) minOf(content, most) else 0 } else blockOf(box, min, s, bp) ?: if (min.isIntrinsic && content != INDEFINITE) content else 0
        return maxOf(v, least, bp.block)
    }

    // ---- What the content asks for ----

    /** The smallest and the best inline size of the content of [box], without its edges. */
    suspend fun content(box: LayoutBox, s: Space? = null): MinMax {
        box.minMax?.let { return it }
        val v = if (box.style.containsInlineSize) MinMax.ZERO.let { z -> if (box.style.inner == Inner.FLOW || box.style.inner == Inner.FLOW_ROOT) z else if (box.style.inner == Inner.TABLE) loop.nest { contentNow(box, s) } else z } else loop.nest { contentNow(box, s) }
        box.minMax = v
        return v
    }
    private suspend fun contentNow(box: LayoutBox, s: Space?): MinMax {
        controlWidth(box)?.let { return MinMax(it, it) }
        val legend = box.legend?.let { outerSizes(it, box.direction) }
        val own = when {
            box.isReplaced -> replacedContent(box).let { MinMax(it, it) }
            box.style.inner == Inner.FLEX || box.style.inner == Inner.OLD_BOX && box.css.word(P.WEBKIT_LINE_CLAMP) == "none" -> Flex(this, box, OPEN).contentSizes()
            box.style.inner == Inner.GRID -> Grid(this, box, OPEN).contentSizes()
            box.style.inner == Inner.TABLE -> Table(this, box, OPEN).contentSizes()
            box.style.isMultiColumn -> Columns.sizes(this, box, flowSizes(box))
            else -> flowSizes(box)
        }
        return if (legend != null) own.covering(legend) else own
    }
    private suspend fun flowSizes(box: LayoutBox): MinMax {
        if (box.hasInlineChildren) return InlineSizes(this, box).run()
        val d = box.direction
        var min = 0; var max = 0
        var left = 0; var right = 0
        for (c in box.children) {
            if (c.style.isOutOfFlow) continue
            val m = outerSizes(c, d)
            if (c.style.isFloat) {
                if (c.style.clearsLeft(d)) { max = maxOf(max, left + right); left = 0 }
                if (c.style.clearsRight(d)) { max = maxOf(max, left + right); right = 0 }
                if (c.style.floatsLeft(d)) left = left plusSafe m.max else right = right plusSafe m.max
                min = maxOf(min, m.min)
                continue
            }
            if (c.style.clearsLeft(d)) { max = maxOf(max, left + right); left = 0 }
            if (c.style.clearsRight(d)) { max = maxOf(max, left + right); right = 0 }
            min = maxOf(min, m.min)
            if (c.isFlowRoot && (left > 0 || right > 0)) { left = left plusSafe m.max }
            else { max = maxOf(max, m.max, left + right); if (!c.isAnonymous || true) { max = maxOf(max, left plusSafe right); left = 0; right = 0 } }
        }
        max = maxOf(max, left plusSafe right)
        return MinMax(maxOf(min, 0), maxOf(max, min, 0))
    }

    /** What [c] adds to a container with the direction [d], margins and all. */
    suspend fun outerSizes(c: LayoutBox, d: Direction, ignoresSize: Boolean = false): MinMax {
        val margins = c.style.margins(d, 0).inline
        return borderSizes(c, d, ignoresSize).let { MinMax((it.min plusSafe margins).atLeastZero(), (it.max plusSafe margins).atLeastZero()) }
    }
    suspend fun borderSizes(c: LayoutBox, d: Direction, ignoresSize: Boolean = false): MinMax {
        val st = c.style
        if (c.direction.isAcross(d)) { val r = layout(c, Space(d, INDEFINITE, INDEFINITE, INDEFINITE, INDEFINITE)); val v = d.inline(r.fragment.width, r.fragment.height); return MinMax(v, v) }
        val bp = edges(c, 0)
        val own = c.direction
        fun fixed(l: Length): Int? = if (l is Length.Fixed) (if (st.isBorderBox) maxOf(l.value, bp.inline) else l.value.atLeastZero() plusSafe bp.inline) else null
        val l = if (ignoresSize) Length.Auto else st.inlineSize(own)
        var v = fixed(l)?.let { MinMax(it, it) }
        if (v == null) {
            val ratio = ratio(c)
            val block = if (ratio > 0) blockOf(c, st.blockSize(own), OPEN, bp) else null
            v = if (block != null) transfer(c, block, bp, ratio, true).let { MinMax(it, it) } else {
                val content = content(c) + bp.inline
                when {
                    l === Length.MinContent -> MinMax(content.min, content.min)
                    l === Length.MaxContent -> MinMax(content.max, content.max)
                    // A percentage of an unknown size can shrink to nothing for boxes that have a size of their own.
                    l.hasPercent && (c.isReplaced || c.control != null) || c.isReplaced && st.maxInline(own).hasPercent -> MinMax(bp.inline, content.max)
                    else -> content
                }
            }
        }
        fun bound(l: Length, content: MinMax): Int? = fixed(l) ?: when (l) { Length.MinContent -> content.min; Length.MaxContent -> content.max; else -> null }
        val max = st.maxInline(own); val min = st.minInline(own)
        if (max !== Length.MaxNone) { val b = bound(max, if (max.isIntrinsic) content(c) + bp.inline else MinMax.ZERO); if (b != null) v = MinMax(minOf(v.min, b), minOf(v.max, b)) }
        if (!min.isAuto && !min.isZero) { val b = bound(min, if (min.isIntrinsic) content(c) + bp.inline else MinMax.ZERO); if (b != null) v = MinMax(maxOf(v.min, b), maxOf(v.max, b)) }
        return v
    }

    // ---- Boxes with content of their own ----

    /** The size that a picture has of itself, in the zoom of the style. Without any, a box of 300 by 150. */
    fun natural(box: LayoutBox): NaturalSize {
        val n = if (box.style.containsSize) NaturalSize(0.0, 0.0, null) else if (box.pseudo == "symbol") symbol(box) else if (box.pseudo == "image") source.natural(box.css[P.CONTENT]) else box.element?.let { e ->
            val image = box.css[P.CONTENT].takeIf { source.isImage(it) }
            if (image != null) source.natural(image) else source.natural(e)
        }
        val z = box.css.zoom
        return if (n == null) (if (box.element != null && !box.style.containsSize) NaturalSize(null, null, null) else NaturalSize(0.0, 0.0, null)) else if (z == 1.0) n else NaturalSize(n.width?.times(z), n.height?.times(z), n.ratio)
    }
    /** The size of a disc and the like in front of a list item. It stands on the baseline and is as high as the letters can be. */
    private fun symbol(box: LayoutBox): NaturalSize {
        val f = book.font(box.css); val z = box.css.zoom
        val w = if (box.text.startsWith("disclosure")) f.size * 0.66 / z else ((f.ascent * 2 / 3 + 1) / 2 + 2) / z
        val h = f.ascent / z
        return if (box.direction.isVertical) NaturalSize(h, w, null) else NaturalSize(w, h, null)
    }
    /** The ratio of width to height that a box with content of its own keeps, or 0. */
    private fun shapeOf(box: LayoutBox, n: NaturalSize): Double { val own = box.style.aspectRatio; return if (own > 0 && !(box.style.hasAutoRatio && n.ratio != null)) own else n.ratio ?: 0.0 }

    private fun replacedContent(box: LayoutBox): Int {
        val n = natural(box)
        val r = shapeOf(box, n)
        val vertical = box.direction.isVertical
        val inline = if (vertical) n.height else n.width
        if (inline != null) return inline.units()
        val block = if (vertical) n.width else n.height
        if (block != null && r > 0) return (block * if (vertical) 1 / r else r).units()
        return (if (vertical) 150.0 else 300.0).units()
    }

    /** CSS 2.1, 10.3.2 and 10.4, with `aspect-ratio`. */
    private suspend fun replaced(box: LayoutBox, s: Space): Result {
        val st = box.style; val d = box.direction
        val bp = edges(box, s.percentInline)
        val margins = st.margins(d, s.percentInline.orZero()).inline
        val n = natural(box)
        val shape = shapeOf(box, n)
        val ratio = if (shape == 0.0) 0.0 else if (d.isVertical) 1 / shape else shape
        val whole = st.isBorderBox && st.aspectRatio > 0 && !st.hasAutoRatio
        fun toBlock(i: Int) = if (whole) maxOf((i / ratio).toInt(), bp.block) else ((i - bp.inline).atLeastZero() / ratio + 0.5).toInt() + bp.block
        fun toInline(b: Int) = if (whole) maxOf((b * ratio).toInt(), bp.inline) else ((b - bp.block).atLeastZero() * ratio + 0.5).toInt() + bp.inline
        val fixedInline = if (s.fixedInline != INDEFINITE) s.fixedInline else inlineOf(box, st.inlineSize(d), s, bp, margins)
            ?: if (!st.isInlineLevel && !st.isFloat && !st.isOutOfFlow && s.inline != INDEFINITE && box.element?.let { source.fillsLine(it) } == true) maxOf(s.inline - margins, bp.inline) else null
        val fixedBlock = if (s.fixedBlock != INDEFINITE) s.fixedBlock else blockOf(box, st.blockSize(d), s, bp) ?: if (s.fillsBlock && s.block != INDEFINITE && st.blockSize(d).isAuto) maxOf(s.block - st.margins(d, s.percentInline.orZero()).block, bp.block) else null
        val maxI = if (s.fixedInline != INDEFINITE) MAX_UNITS else inlineOf(box, st.maxInline(d), s, bp, margins) ?: MAX_UNITS
        val minI = if (s.fixedInline != INDEFINITE) 0 else inlineOf(box, st.minInline(d), s, bp, margins) ?: 0
        val maxB = if (s.fixedBlock != INDEFINITE) MAX_UNITS else blockOf(box, st.maxBlock(d), s, bp) ?: MAX_UNITS
        val minB = if (s.fixedBlock != INDEFINITE) 0 else blockOf(box, st.minBlock(d), s, bp) ?: 0
        fun ci(v: Int) = maxOf(minOf(v, maxI), minI, bp.inline)
        fun cb(v: Int) = maxOf(minOf(v, maxB), minB, bp.block)
        val ni = (if (d.isVertical) n.height else n.width)?.units(); val nb = (if (d.isVertical) n.width else n.height)?.units()
        var inline: Int; var block: Int
        if (fixedInline != null && fixedBlock != null) { inline = ci(fixedInline); block = cb(fixedBlock) }
        else if (fixedInline != null) { inline = ci(fixedInline); block = cb(if (ratio > 0) toBlock(inline) else (nb ?: (if (d.isVertical) 300 else 150) * 64) + bp.block) }
        else if (fixedBlock != null) { block = cb(fixedBlock); inline = ci(if (ratio > 0) toInline(block) else (ni ?: (if (d.isVertical) 150 else 300) * 64) + bp.inline) }
        else if (ratio > 0) {
            // Both free: the natural size, kept in shape while the limits are applied (the table of 10.4).
            var w = if (ni != null && st.aspectRatio == 0.0 || ni != null && st.hasAutoRatio) ni + bp.inline else if (nb != null) toInline(nb + bp.block) else if (ni != null) ni + bp.inline else if (s.fills || s.inline != INDEFINITE) maxOf(minOf(s.inline.orZero() - margins, if (s.fills) MAX_UNITS else 300 * 64 + bp.inline), bp.inline) else 300 * 64 + bp.inline
            var h = if (nb != null && ni != null && st.aspectRatio == 0.0) nb + bp.block else toBlock(w)
            val tooWide = w > maxI; val tooNarrow = w < minI; val tooTall = h > maxB; val tooShort = h < minB
            if (tooWide && tooTall) { if (maxI.toDouble() / w <= maxB.toDouble() / h) { h = maxOf(minB, toBlock(maxI)); w = maxI } else { w = maxOf(minI, toInline(maxB)); h = maxB } }
            else if (tooNarrow && tooShort) { if (minI.toDouble() / w <= minB.toDouble() / h) { w = minOf(maxI, toInline(minB)); h = minB } else { h = minOf(maxB, toBlock(minI)); w = minI } }
            else if (tooNarrow && tooTall) { w = minI; h = maxB }
            else if (tooWide && tooShort) { w = maxI; h = minB }
            else if (tooWide) { w = maxI; h = maxOf(toBlock(maxI), minB) }
            else if (tooNarrow) { w = minI; h = minOf(toBlock(minI), maxB) }
            else if (tooTall) { h = maxB; w = maxOf(toInline(maxB), minI) }
            else if (tooShort) { h = minB; w = minOf(toInline(minB), maxI) }
            inline = ci(w); block = cb(h)
        } else { inline = ci((ni ?: (if (d.isVertical) 150 else 300) * 64) + bp.inline); block = cb((nb ?: (if (d.isVertical) 300 else 150) * 64) + bp.block) }
        val width = d.width(inline, block); val height = d.height(inline, block)
        return Result(BoxFragment(width, height, box, emptyList(), Sides.of(st.border, d), Sides.of(st.padding(s.percentInline.orZero()), d), INDEFINITE, INDEFINITE, emptyList(), null), if (s.floats != null) s.flowBlock + s.margin.sum else 0, contentBlock = block)
    }

    // ---- Controls ----

    /** The inline size of the content of a control, or null when its content decides. */
    private fun controlWidth(box: LayoutBox): Int? {
        val c = box.control ?: return null
        if (box.css.word(P.FIELD_SIZING) == "content") return null
        val f = book.font(box.css)
        val letter = f.primary?.let { it.averageWidth * f.sizeOf(it) }?.let { maxOf(it, floor(it + 0.5)) } ?: (f.size / 2)
        val zoom = box.css.zoom
        return when (c.type) {
            "text" -> kotlin.math.ceil(letter * c.columns + maxOf(0.0, (f.primary?.let { it.widest * f.sizeOf(it) } ?: 0.0).let { floor(it + 0.5) } - letter)).units()
            "textarea" -> kotlin.math.ceil(letter * c.columns).units() + (15 * zoom).units()
            "checkbox", "radio" -> (13 * zoom).units()
            "range" -> (129 * zoom).units()
            "color" -> (44 * zoom).units()
            "file" -> kotlin.math.ceil(34 * (f.primary?.let { it.zeroWidth * f.sizeOf(it) } ?: letter)).units()
            "progress" -> (box.css.fontSize * 10).units()
            "meter" -> (box.css.fontSize * 5).units()
            else -> null
        }
    }
    /** The block size of the content of a control, or null when its content decides. */
    fun controlHeight(box: LayoutBox): Int? {
        val c = box.control ?: return null
        val f = book.font(box.css)
        val zoom = box.css.zoom
        return when (c.type) {
            "textarea" -> if (box.css.word(P.FIELD_SIZING) == "content") null else lineHeight(box.css, f) * c.rows
            "text" -> lineHeight(box.css, f)
            "list" -> c.rows * (if (box.children.isEmpty()) (f.ascent + f.descent + 1) * 64 else (if (box.children[0].style.isBorderBox) maxOf(lineHeight(box.css, f) + 64, ceil(box.css.fontSize * 1.2 - 0.01).units()) else maxOf(lineHeight(box.css, f), ceil(box.css.fontSize * 1.2 - 0.01).units()) + 64))
            "checkbox", "radio" -> (13 * zoom).units()
            "range" -> (16 * zoom).units()
            "color" -> (23 * zoom).units()
            "progress", "meter" -> box.css.fontSize.units()
            else -> null
        }
    }
    fun lineHeight(css: ComputedStyle, font: TextFont): Int = when (val v = css[P.LINE_HEIGHT]) {
        is NumberValue -> (v.value * css.fontSize * book.textScale).units()
        is Dimension -> (v.value * book.textScale).units()
        is Percentage -> (v.value * css.fontSize * book.textScale / 100).units()
        is CalcValue -> (Length.of(v).orZero(css.fontSize.units()) * book.textScale).toInt()
        else -> font.lineHeight * 64
    }

    fun language(box: LayoutBox): String? { var b: LayoutBox? = box; while (b != null) { b.element?.let { return language(it) }; b = b.parent }; return null }
    private val languages = HashMap<KiteElement, String?>()
    fun language(e: KiteElement): String? {
        var x: KiteElement? = e
        val path = ArrayList<KiteElement>()
        var found: String? = null
        while (x != null) { if (x in languages) { found = languages[x]; break }; path.add(x); val l = x.attribute("lang") ?: x.getAttribute("xml:lang"); if (l != null) { found = l.ifEmpty { null }; break }; x = x.parent as? KiteElement }
        for (p in path) languages[p] = found
        return found
    }

    companion object { val OPEN = Space(Direction.DEFAULT, INDEFINITE, INDEFINITE, INDEFINITE, INDEFINITE) }
}

/** Finds the places where a word may be cut. */
@io.github.yuroyami.kiteweb.base.InternalKiteWebApi
public interface Hyphenator {
    /** The offsets in [word] before which a hyphen may stand, for a language tag such as `de-AT`. */
    public fun points(word: String, language: String): IntArray
}
