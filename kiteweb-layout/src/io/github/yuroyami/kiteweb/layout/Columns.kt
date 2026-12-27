package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.css.*

/** What the painter has to know about columns: where the lines between them go. */
/** Where the lines between columns go. */
@InternalKiteWebApi
public class ColumnRules internal constructor(public val width: Int, public val gap: Int, public val rows: List<Row>) { public class Row internal constructor(public val top: Int, public val height: Int, public val count: Int) }

/** A box with columns (CSS Multi-column Layout 1): rows of columns, with elements that go across between the rows. */
internal class Columns(e: Engine, box: LayoutBox, s: Space) : Frame(e, box, s) {
    private var count = 1
    private var width = 0
    private var gap = 0
    /** Stands for each column: a box with the children of this one and without edges. */
    private val inner = LayoutBox(box.clock, null, box.css.anonymous("flow-root"), BoxKind.BOX, "column").also { it.parent = box; it.children = box.children; it.hasInlineChildren = box.hasInlineChildren; it.inline = box.inline; it.firstLine = box.firstLine }
    private var known = INDEFINITE

    private fun column(size: Int, measure: Pages.Measure?, token: BreakToken?) =
        Space(d, width, known, width, known, fixedInline = width, fills = true, pages = Pages(size, 0, measure, true), token = token)

    suspend fun run(): Result {
        inlineSize = e.inlineSize(box, s, bp)
        gap = gap(box, contentInline)
        val (n, w) = divide(box, contentInline, gap)
        count = n; width = w
        val size = if (s.fixedBlock != INDEFINITE || !st.blockSize(d).isAuto || s.fillsBlock || e.ratio(box) > 0) e.blockSize(box, s, bp, inlineSize, INDEFINITE) else INDEFINITE
        val height = if (size == INDEFINITE) INDEFINITE else (size - bp.block).atLeastZero()
        known = if (s.fixedBlock != INDEFINITE && !s.isFixedBlockDefinite) INDEFINITE else height
        val most = e.blockOf(box, st.maxBlock(d), s, bp)?.let { (it - bp.block).atLeastZero() } ?: MAX_UNITS
        val limit = if (height != INDEFINITE) minOf(height, most) else most
        val balances = box.css.word(P.COLUMN_FILL) != "auto" || limit == MAX_UNITS

        val rules = ArrayList<ColumnRules.Row>()
        var token: BreakToken? = null
        var y = 0
        var strut = Strut.ZERO
        while (true) {
            y += strut.sum; strut = Strut.ZERO
            val room = if (limit == MAX_UNITS) MAX_UNITS else (limit - y).atLeastZero()
            // Columns before an element that goes across are always balanced.
            val end = lookAhead(token)
            val tall = if (balances || end.crossing != null) minOf(balance(token, end), room) else room
            var k = 0
            var row = 0
            var crossing: LayoutBox?
            while (true) {
                val r = e.layout(inner, column(maxOf(tall, 1), null, token))
                val f = r.fragment
                placed.add(Placed(f, bp.inlineStart + ((k.toLong() * (contentInline + gap) * 2 + count) / (2 * count)).toInt(), bp.blockStart + y))
                if (k == 0) takeBaselines(f, bp.blockStart + y) else if (firstBaseline == INDEFINITE) takeBaselines(f, bp.blockStart + y)
                row = maxOf(row, d.block(f.width, f.height))
                token = r.token
                crossing = token?.crossing()
                k++
                if (token == null || crossing != null || k > 10000) break
            }
            row = minOf(maxOf(row, if (balances) 0 else tall), if (balances || crossing != null) maxOf(tall, 0) else tall)
            if (row > 0) rules.add(ColumnRules.Row(bp.blockStart + y, row, k))
            y += row
            if (crossing == null) break
            var c: LayoutBox = crossing
            while (true) {
                val m = c.style.margins(d, contentInline)
                strut = strut.add(m.blockStart); y += strut.sum
                val r = e.layout(c, Space(d, contentInline, known, contentInline, known, fills = !c.isReplaced && c.style.inner != Inner.TABLE))
                val f = r.fragment
                val iw = d.inline(f.width, f.height); val free = contentInline - iw - m.inline
                val a = c.style.margin(d.inlineStart).isAuto; val b = c.style.margin(d.inlineEnd).isAuto
                placed.add(Placed(f, bp.inlineStart + m.inlineStart + if (free <= 0) 0 else if (a && b) free / 2 else if (a) free else 0, bp.blockStart + y, moves = c))
                takeBaselines(f, bp.blockStart + y)
                y += d.block(f.width, f.height)
                strut = Strut.ZERO.add(m.blockEnd)
                // The next one can follow at once.
                val next = lookAhead(token)
                if (!next.isEmpty || next.crossing == null) { if (next.isEmpty && next.crossing == null) token = END; break }
                token = next.token; c = next.crossing
            }
            if (token === END) break
        }
        box.inline = inner.inline
        y += strut.sum
        val total = e.blockSize(box, s, bp, inlineSize, y + bp.block)
        extra = ColumnRules(width, gap, rules)
        val f = commit(total)
        return Result(f, if (s.floats != null) s.flowBlock + s.margin.sum else 0, contentBlock = y + bp.block)
    }

    /** What comes until the next element that goes across, or until the end: the heights of the runs between forced breaks. */
    private class Ahead(val runs: List<Int>, val tallest: Int, val crossing: LayoutBox?, val token: BreakToken?) { val isEmpty get() = runs.all { it == 0 } }
    private suspend fun lookAhead(from: BreakToken?): Ahead {
        val runs = ArrayList<Int>()
        val measure = Pages.Measure()
        var t = from
        while (true) {
            val r = e.layout(inner, column(MAX_UNITS / 2, measure, t))
            runs.add(d.block(r.fragment.width, r.fragment.height))
            t = r.token
            if (t == null || t.crossing() != null || runs.size > 10000) return Ahead(runs, measure.tallest, t?.crossing(), t)
        }
    }

    /** The smallest height with which the content fits into the columns. */
    private suspend fun balance(from: BreakToken?, ahead: Ahead): Int {
        val cuts = IntArray(ahead.runs.size)
        repeat((count - cuts.size).atLeastZero()) { var best = 0; for (i in cuts.indices) if (ahead.runs[i] / (cuts[i] + 1) > ahead.runs[best] / (cuts[best] + 1)) best = i; cuts[best]++ }
        var size = maxOf(ahead.tallest, cuts.indices.maxOf { (ahead.runs[it] + cuts[it]) / (cuts[it] + 1) })
        if (count == 1 || size == 0) return size
        val longest = ahead.runs.max()
        var tries = 0
        while (size < longest) {
            val m = Pages.Measure()
            var t = from
            var k = 0
            do { t = e.layout(inner, column(size, m, t)).token; k++ } while (t != null && t.crossing() == null && k < count)
            if ((t == null || t.crossing() != null) && !m.isOver || m.shortage == MAX_UNITS) break
            size += maxOf(m.shortage, 1, if (tries > 100) size / 16 else 0)
            if (++tries > 400) break
        }
        return size
    }

    companion object {
        private val END = BreakToken(LayoutBox(Clock(), null, ComputedStyle.initial, BoxKind.BOX), 0, emptyList(), 0)
        private fun gap(b: LayoutBox, base: Int) = if (b.css[P.COLUMN_GAP] == Keyword.NORMAL) b.css.fontSize.units() else b.style.gap(P.COLUMN_GAP, base)
        private fun numberOf(b: LayoutBox) = (b.css[P.COLUMN_COUNT] as? NumberValue)?.value?.toInt()?.coerceIn(1, 1000)
        private fun widthOf(b: LayoutBox) = Length.of(b.css[P.COLUMN_WIDTH]).let { if (it.isAuto) null else maxOf(it.orZero(0), 1) }
        /** How many columns there are and how wide one is. */
        fun divide(b: LayoutBox, room: Int, gap: Int): Pair<Int, Int> {
            val n = numberOf(b); val w = widthOf(b)
            val count = if (w == null) n ?: 1 else minOf(maxOf(1, (room + gap) / (w + gap)), n ?: Int.MAX_VALUE)
            return count to ((room + gap) / count - gap).atLeastZero()
        }
        fun sizes(@Suppress("UNUSED_PARAMETER") e: Engine, b: LayoutBox, m: MinMax): MinMax {
            val w = widthOf(b); val n = numberOf(b) ?: 1
            val min = if (w != null) minOf(m.min, w) else m.min
            val max = if (w != null) maxOf(w, m.min) else m.max
            val gaps = gap(b, 0) * (n - 1)
            return MinMax(if (w != null) min else min * n + gaps, maxOf(min, max) * n + gaps)
        }
    }
}
