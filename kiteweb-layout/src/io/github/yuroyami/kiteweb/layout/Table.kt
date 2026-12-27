package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.css.*

/** The borders that a table with joined borders gives to a cell, and the mark for rows, which have none. */
internal class CellEdges(val border: Edges, val key: Int) {
    override fun equals(other: Any?) = other is CellEdges && other.border.let { it.inlineStart == border.inlineStart && it.inlineEnd == border.inlineEnd && it.blockStart == border.blockStart && it.blockEnd == border.blockEnd }
    override fun hashCode() = key
}

/** One line of a table with joined borders: the style that won and the side of it. */
@InternalKiteWebApi
public class JoinedEdge internal constructor(public val width: Int, public val style: String, public val source: ComputedStyle, public val side: Int, public val rank: Int)

/** What the painter has to know about a table: the box around the cells, without the captions, and the joined borders. */
@InternalKiteWebApi
public class TableExtra internal constructor(public val gridTop: Int, public val gridHeight: Int, public val columns: IntArray, public val rows: IntArray, /** `across[row][column]`: above a row; the last is below the table. */ public val across: Array<Array<JoinedEdge?>>?, /** `along[row][column]`: before a column. */ public val along: Array<Array<JoinedEdge?>>?)

/** A table (CSS Tables 3): the sizes of columns by what the cells ask for, then the heights of rows. */
internal class Table(e: Engine, box: LayoutBox, s: Space) : Frame(e, box, s) {
    private class Cell(val box: LayoutBox, val row: Int, val column: Int, val columns: Int, var rows: Int) {
        var border = Edges.NONE; var bp = Edges.NONE
        var min = 0; var max = 0; var percent = -1.0; var isFixed = false
        var result: Result? = null
        var block = 0; var ascent = 0; var isBaseline = false
    }
    private class Row(val box: LayoutBox, val section: Section, val index: Int) {
        val cells = ArrayList<Cell>()
        var size = 0; var ascent = 0; var isConstrained = false; var percent = -1.0; var place = 0
        /** Whether a cell starts here that is only one row tall. */
        var hasOwn = false
        var startsSpan = false
    }
    private class Section(val box: LayoutBox) { val rows = ArrayList<Row>(); var place = 0; var size = 0 }
    private class Column(val box: LayoutBox?, val group: LayoutBox?) { var min = 0; var max = 0; var percent = -1.0; var isFixed = false; var width = 0; var place = 0; var hasCells = false }

    private val isJoined = box.css.word(P.BORDER_COLLAPSE) == "collapse"
    private val gapInline: Int; private val gapBlock: Int
    private val isFixedLayout = box.css.word(P.TABLE_LAYOUT) == "fixed" && !st.inlineSize(d).isAuto && !st.inlineSize(d).let { it === Length.MaxContent || it is Length.FitContent }
    private val captions = box.children.filter { it.style.role == Role.TABLE_CAPTION }
    private val sections = ArrayList<Section>()
    private val rows = ArrayList<Row>()
    private val cells = ArrayList<Cell>()
    private val columns = ArrayList<Column>()
    private var across: Array<Array<JoinedEdge?>>? = null
    private var along: Array<Array<JoinedEdge?>>? = null

    private var joinedBorder = Edges.NONE

    init {
        val g = box.css[P.BORDER_SPACING].spaceItems.map { Length.of(it).orZero(0) }
        gapInline = if (isJoined) 0 else g[0]
        gapBlock = if (isJoined) 0 else g.getOrElse(1) { g[0] }
        gather()
        if (isJoined) join()
        padding = if (isJoined) Edges.NONE else padding
        bp = (if (isJoined) joinedBorder else border) + padding
    }

    /** Finds the place of each cell in the grid. */
    private fun gather() {
        val groups = box.children.filter { it.style.role.let { r -> r == Role.TABLE_ROW_GROUP || r == Role.TABLE_HEADER_GROUP || r == Role.TABLE_FOOTER_GROUP } && !it.style.isOutOfFlow }
        val head = groups.firstOrNull { it.style.role == Role.TABLE_HEADER_GROUP }; val foot = groups.firstOrNull { it.style.role == Role.TABLE_FOOTER_GROUP }
        for (g in listOfNotNull(head) + groups.filter { it !== head && it !== foot } + listOfNotNull(foot)) sections.add(Section(g))
        for (c in box.children) when (c.style.role) {
            Role.TABLE_COLUMN -> repeat(c.columnSpan) { columns.add(Column(c, null)) }
            Role.TABLE_COLUMN_GROUP -> if (c.children.isEmpty()) repeat(c.columnSpan) { columns.add(Column(null, c)) } else for (x in c.children) repeat(x.columnSpan) { columns.add(Column(x, c)) }
            else -> Unit
        }
        for (g in sections) {
            // How many more rows a cell from above reaches down, for each column.
            var taken = IntArray(maxOf(columns.size, 4))
            val first = rows.size
            val boxes = g.box.children.filter { it.style.role == Role.TABLE_ROW && !it.style.isOutOfFlow }
            for (b in boxes) {
                val r = Row(b, g, rows.size)
                var x = 0
                for (c in b.children) {
                    if (c.style.isOutOfFlow) continue
                    while (x < taken.size && taken[x] > 0) x++
                    val down = (if (c.rowSpan == 0) MAX_UNITS else c.rowSpan).coerceAtMost(first + boxes.size - rows.size)
                    val cell = Cell(c, rows.size, x, c.columnSpan, down)
                    if (x + c.columnSpan > taken.size) taken = taken.copyOf(maxOf(taken.size * 2, x + c.columnSpan))
                    for (k in x until x + c.columnSpan) taken[k] = maxOf(taken[k], down)
                    while (columns.size < x + c.columnSpan) columns.add(Column(null, null))
                    columns[x].hasCells = true
                    if (down == 1) r.hasOwn = true else r.startsSpan = true
                    r.cells.add(cell); cells.add(cell)
                    x += c.columnSpan
                }
                for (k in taken.indices) if (taken[k] > 0) taken[k]--
                rows.add(r); g.rows.add(r)
            }
        }
        // Columns that no cell starts in and no element names take no room.
        while (columns.isNotEmpty() && cells.none { it.column + it.columns >= columns.size } && columns.last().let { it.box == null && it.group == null }) columns.removeAt(columns.size - 1)
    }

    // ---- Joined borders (CSS 2.1, 17.6.2) ----

    private fun edge(b: LayoutBox, side: Int, rank: Int): JoinedEdge {
        val s = b.css
        val style = s.word(intArrayOf(P.BORDER_TOP_STYLE, P.BORDER_RIGHT_STYLE, P.BORDER_BOTTOM_STYLE, P.BORDER_LEFT_STYLE)[side])
        return JoinedEdge(if (style == "none" || style == "hidden") 0 else b.style.borderWidth(side), style, s, side, rank)
    }
    private fun better(a: JoinedEdge?, b: JoinedEdge?): JoinedEdge? {
        if (a == null) return b; if (b == null) return a
        if (a.style == "hidden") return a; if (b.style == "hidden") return b
        if (a.style == "none") return if (b.style == "none") a else b
        if (b.style == "none") return a
        if (a.width != b.width) return if (a.width > b.width) a else b
        val x = STYLES.indexOf(a.style); val y = STYLES.indexOf(b.style)
        if (x != y) return if (x > y) a else b
        return if (b.rank > a.rank) b else a
    }
    private fun join() {
        val n = columns.size; val m = rows.size
        val ac = Array(m + 1) { arrayOfNulls<JoinedEdge>(n) }; val al = Array(m) { arrayOfNulls<JoinedEdge>(n + 1) }
        fun put(a: Array<JoinedEdge?>, i: Int, v: JoinedEdge) { a[i] = better(a[i], v) }
        fun frame(b: LayoutBox, r0: Int, r1: Int, c0: Int, c1: Int, rank: Int) {
            if (r1 <= r0 || c1 <= c0) return
            val t = edge(b, d.blockStart, rank); val bt = edge(b, d.blockEnd, rank); val l = edge(b, d.inlineStart, rank); val r = edge(b, d.inlineEnd, rank)
            for (c in c0 until minOf(c1, n)) { put(ac[r0], c, t); put(ac[r1], c, bt) }
            for (x in r0 until r1) { put(al[x], c0, l); put(al[x], minOf(c1, n), r) }
        }
        for (c in cells) frame(c.box, c.row, c.row + c.rows, c.column, c.column + c.columns, 6)
        for (r in rows) frame(r.box, r.index, r.index + 1, 0, n, 5)
        for (g in sections) if (g.rows.isNotEmpty()) frame(g.box, g.rows.first().index, g.rows.last().index + 1, 0, n, 4)
        for (k in columns.indices) columns[k].box?.let { b -> frame(b, 0, m, k, k + 1, 3) }
        var k = 0
        while (k < n) { val g = columns[k].group; var u = k + 1; while (g != null && u < n && columns[u].group === g) u++; if (g != null) frame(g, 0, m, k, u, 2); k = u }
        frame(box, 0, m, 0, n, 1)
        // Nothing stands between the parts of one cell.
        for (c in cells) { for (r in c.row + 1 until c.row + c.rows) for (x in c.column until c.column + c.columns) ac[r][x] = null; for (r in c.row until c.row + c.rows) for (x in c.column + 1 until c.column + c.columns) al[r][x] = null }
        across = ac; along = al
        fun w(x: JoinedEdge?) = x?.width ?: 0
        for (c in cells) c.border = Edges(w(al[c.row][c.column]) / 2, w(al[c.row][c.column + c.columns]) / 2, w(ac[c.row][c.column]) / 2, w(ac[c.row + c.rows][c.column]) / 2)
        joinedBorder = if (m == 0 || n == 0) st.border.let { Edges(it.inlineStart / 2, it.inlineEnd / 2, it.blockStart / 2, it.blockEnd / 2) }
            else Edges(al.maxOf { w(it[0]) } / 2, al.maxOf { w(it[n]) } / 2, ac[0].maxOf { w(it) } / 2, ac[m].maxOf { w(it) } / 2)
    }

    // ---- Columns ----

    private val gaps get() = if (columns.isEmpty()) 0 else gapInline * (columns.size + 1)

    private suspend fun measureCells() {
        for (c in cells) {
            if (!isJoined) c.border = c.box.style.border
            c.bp = c.border + c.box.style.padding(0)
            val cs = c.box.style
            val own = cs.direction
            val l = cs.inlineSize(d)
            if (own.isAcross(d)) { val v = e.borderSizes(c.box, d); c.min = v.min; c.max = v.max }
            else {
                val m = e.content(c.box)
                c.min = m.min + c.bp.inline; c.max = m.max + c.bp.inline
            }
            fun outer(v: Length): Int? = (v as? Length.Fixed)?.let { if (cs.isBorderBox) maxOf(it.value, c.bp.inline) else it.value.atLeastZero() + c.bp.inline }
            val least = outer(cs.minInline(d)); val most = outer(cs.maxInline(d))
            if (most != null && !cs.maxInline(d).isAuto) { c.max = maxOf(c.min, minOf(c.max, most)) }
            if (least != null) { c.min = maxOf(c.min, least); c.max = maxOf(c.max, least) }
            val w = outer(l)
            if (w != null && w > 0 && (l as Length.Fixed).value > 0) { c.max = maxOf(c.min, if (most != null) minOf(w, most) else w, least ?: 0); c.isFixed = true; if (isFixedLayout) c.min = w }
            else if (l is Length.Percent && l.value > 0) c.percent = l.value
        }
    }
    private suspend fun measureColumns() {
        measureCells()
        for (x in columns) {
            val l = (x.box?.style ?: x.group?.style)?.inlineSize(d)?.let { if (it.isAuto) x.group?.style?.inlineSize(d) else it } ?: continue
            if (l is Length.Fixed && l.value > 0) { x.max = l.value; x.min = if (isFixedLayout) l.value else 0; x.isFixed = true } else if (l is Length.Percent && l.value > 0) x.percent = l.value
            (x.box?.style ?: x.group?.style)?.minInline(d)?.let { if (it is Length.Fixed) { x.min = maxOf(x.min, it.value); x.max = maxOf(x.max, x.min) } }
        }
        if (isFixedLayout) {
            // Only the first row counts.
            for (c in rows.firstOrNull()?.cells ?: emptyList<Cell>()) {
                val n = c.columns
                for (k in c.column until c.column + n) {
                    val x = columns[k]
                    if (x.isFixed || x.percent >= 0) continue
                    if (c.isFixed) { x.max = (c.max - gapInline * (n - 1)).atLeastZero() / n; x.min = x.max; x.isFixed = true } else if (c.percent >= 0) x.percent = c.percent / n
                }
            }
            return
        }
        for (c in cells) if (c.columns == 1) {
            val x = columns[c.column]
            x.min = maxOf(x.min, c.min)
            if (c.isFixed) { x.max = if (x.isFixed) maxOf(x.max, c.max) else maxOf(c.max, x.min); x.isFixed = true } else if (!x.isFixed) x.max = maxOf(x.max, c.max)
            if (c.percent >= 0) x.percent = maxOf(x.percent, c.percent)
        }
        for (x in columns) { x.max = maxOf(x.max, x.min); if (x.percent >= 0) x.isFixed = false }
        for (c in cells.filter { it.columns > 1 }.sortedBy { it.columns }) {
            val all = columns.subList(c.column, c.column + c.columns)
            val g = gapInline * (c.columns - 1)
            if (c.percent >= 0) {
                val rest = c.percent - all.sumOf { maxOf(0.0, it.percent) }
                val open = all.filter { it.percent < 0 }
                if (rest > 0 && open.isNotEmpty()) { val sum = open.sumOf { it.max.toDouble() }; for (x in open) { x.percent = if (sum > 0) rest * x.max / sum else rest / open.size; x.isFixed = false } }
            }
            val min = c.min - g; val max = c.max - g
            if (min > all.sumOf { it.min }) { val w = share(all, min, spreads = true); for (i in all.indices) all[i].min = maxOf(all[i].min, w[i]) }
            for (x in all) x.max = maxOf(x.max, x.min)
            if (max > all.sumOf { it.max }) { val w = share(all, max, spreads = true); for (i in all.indices) if (!all[i].isFixed || all.all { it.isFixed }) all[i].max = maxOf(all[i].max, w[i]) }
        }
    }

    /** Widths for [all] that fill [target]: each column gets its smallest width, then what percentages, lengths and contents ask for. */
    private fun share(all: List<Column>, target: Int, spreads: Boolean = false): IntArray {
        val n = all.size
        val total = all.sumOf { maxOf(0.0, it.percent) }
        val scale = if (total > 100) 100 / total else 1.0
        // The percentages of the columns that go beyond 100 are cut from the end.
        var left = 100.0
        val percents = DoubleArray(n) { val p = all[it].percent; if (p < 0) -1.0 else minOf(p, left).also { v -> left -= v } }
        fun ofPercent(i: Int) = maxOf(all[i].min, (target * percents[i] / 100 + if (scale < 0) 1 else 0).toInt())
        val g0 = IntArray(n) { all[it].min }
        val g1 = IntArray(n) { if (percents[it] >= 0) ofPercent(it) else all[it].min }
        val g2 = IntArray(n) { if (percents[it] >= 0) ofPercent(it) else if (all[it].isFixed) all[it].max else all[it].min }
        val g3 = IntArray(n) { if (percents[it] >= 0) ofPercent(it) else all[it].max }
        val guesses = listOf(g0, g1, g2, g3)
        if (target <= g0.sum()) return g0
        for (k in 0..2) {
            val a = guesses[k]; val b = guesses[k + 1]
            val sa = a.sum(); val sb = b.sum()
            if (target in sa..sb && sb > sa) {
                val out = IntArray(n)
                var rest = target - sa
                val open = sb - sa
                var lastOne = -1
                for (i in 0 until n) { val more = ((target - sa).toLong() * (b[i] - a[i]) / open).toInt(); out[i] = a[i] + more; rest -= more; if (b[i] > a[i]) lastOne = i }
                if (lastOne >= 0) out[lastOne] += rest
                return out
            }
        }
        // More room than anyone asked for.
        val out = g3.copyOf()
        val extra = target - out.sum()
        fun give(who: List<Int>, weight: (Int) -> Double): Boolean {
            if (who.isEmpty()) return false
            val sum = who.sumOf(weight)
            var rest = extra
            for (i in who) { val v = if (sum > 0) (extra * weight(i) / sum).toInt() else extra / who.size; out[i] += v; rest -= v }
            out[who.last()] += rest
            return true
        }
        val auto = (0 until n).filter { percents[it] < 0 && !all[it].isFixed }
        val fixed = (0 until n).filter { percents[it] < 0 && all[it].isFixed }
        if (isFixedLayout && give(auto) { 1.0 }) return out
        if (give(auto.filter { all[it].max > 0 }.ifEmpty { if (fixed.any { all[it].max > 0 } && !spreads) emptyList() else auto }) { all[it].max.toDouble() }) return out
        if (give(fixed) { all[it].max.toDouble() }) return out
        give((0 until n).toList()) { maxOf(percents[it], 0.0) }
        return out
    }

    private fun gridSizes(): MinMax {
        if (columns.isEmpty()) return MinMax(0, 0)
        val min = columns.sumOf { it.min }
        var max = columns.sumOf { it.max }.toDouble()
        var part = 0.0; var others = 0.0
        for (x in columns) if (x.percent > 0) { part += x.percent; max = maxOf(max, x.max * 100 / x.percent) } else others += x.max
        if (part < 100 && part > 0) max = maxOf(max, others * 100 / (100 - part)) else if (part >= 100 && others > 0) max = (MAX_UNITS / 2).toDouble()
        val m = minOf(max, (MAX_UNITS / 2).toDouble()).toInt()
        return MinMax(min + gaps, maxOf(m, min) + gaps)
    }

    suspend fun contentSizes(): MinMax {
        measureColumns()
        var v = gridSizes() + bp.inline
        for (c in captions) { val m = e.outerSizes(c, d); v = MinMax(maxOf(v.min, m.min), maxOf(v.max, m.min)) }
        // The caller adds the edges of the style.
        val edges = e.edges(box, 0).inline
        return MinMax(v.min - edges, v.max - edges)
    }

    // ---- Rows ----

    suspend fun run(): Result {
        measureColumns()
        val grid = gridSizes()
        var least = grid.min + bp.inline
        for (c in captions) least = maxOf(least, e.outerSizes(c, d).min)
        inlineSize = maxOf(e.inlineSize(box, s, bp), least)
        val widths = share(columns, (inlineSize - bp.inline - gaps).atLeastZero())
        var x = bp.inlineStart + gapInline
        for (i in columns.indices) { val c = columns[i]; c.width = if (isCollapsed(c.box ?: c.group)) 0 else widths[i]; c.place = x; x += c.width + gapInline }

        // Captions stand above and below, as wide as the table.
        var at = 0
        for (c in captions) if (c.css.word(P.CAPTION_SIDE) != "bottom") at = caption(c, at)
        val gridTop = at

        val specified = if (s.fixedBlock != INDEFINITE) (s.fixedBlock - captionSpace()).atLeastZero() else e.blockOf(box, st.blockSize(d), s, bp) ?: if (s.fillsBlock && s.block != INDEFINITE && st.blockSize(d).isAuto) s.block else INDEFINITE
        val minBlock = e.blockOf(box, st.minBlock(d), s, bp) ?: 0
        val wanted = if (specified == INDEFINITE && minBlock == 0) INDEFINITE else maxOf(specified, minBlock)
        for (r in rows) layoutRow(r, false)
        spans()
        val used = rows.sumOf { it.size } + if (rows.isEmpty()) 0 else gapBlock * (rows.size + 1)
        val inner = if (wanted == INDEFINITE) INDEFINITE else (wanted - bp.block).atLeastZero()
        if (inner != INDEFINITE) for (r in rows) if (r.percent > 0) { val p = ((inner - gapBlock * (rows.size + 1)) * r.percent / 100).toInt(); if (p > r.size && rows.sumOf { it.size } + (p - r.size) + gapBlock * (rows.size + 1) <= inner) r.size = p }
        val now = rows.sumOf { it.size } + if (rows.isEmpty()) 0 else gapBlock * (rows.size + 1)
        if (inner != INDEFINITE && inner > now) {
            // Bodies grow before heads and feet.
            val body = rows.filter { it.section.box.style.role == Role.TABLE_ROW_GROUP }.ifEmpty { rows }
            grow(body, inner - now, false)
        }
        var y = gridTop + bp.blockStart + if (rows.isEmpty()) 0 else gapBlock
        for (g in sections) {
            g.place = y
            for (r in g.rows) { if (isCollapsed(r.box) || isCollapsed(g.box)) r.size = 0; r.place = y; y += r.size + gapBlock }
            g.size = (if (g.rows.isEmpty()) 0 else y - gapBlock - g.place)
        }
        val content = maxOf(y - gridTop + bp.blockEnd, bp.block)
        val gridHeight = maxOf(content, if (wanted == INDEFINITE) 0 else wanted)

        columnBoxes(gridTop, y)
        for (g in sections) {
            val gf = Frame(e, g.box, Space(d, inlineSize, INDEFINITE, inlineSize, INDEFINITE, table = CellEdges(Edges.NONE, 0)))
            gf.plain((inlineSize - bp.inline - if (columns.isEmpty()) 0 else gapInline * 2).atLeastZero())
            for (r in g.rows) {
                val rf = Frame(e, r.box, Space(d, gf.inlineSize, INDEFINITE, gf.inlineSize, INDEFINITE, table = CellEdges(Edges.NONE, 0)))
                rf.plain(gf.inlineSize)
                for (c in r.cells) {
                    val height = (c.row until c.row + c.rows).sumOf { rows[it].size } + gapBlock * (c.rows - 1)
                    val f = finishCell(c, r, height, inner != INDEFINITE)
                    rf.placed.add(Placed(f.fragment, columns[c.column].place - bp.inlineStart - gapInline, 0, moves = c.box))
                }
                if (r.ascent > 0) { rf.firstBaseline = r.ascent; rf.lastBaseline = r.ascent } else if (r.cells.isNotEmpty()) { rf.firstBaseline = r.size; rf.lastBaseline = r.size }
                for (c in r.box.children) if (c.style.isOutOfFlow) rf.found.add(Found(c, 0, 0))
                val f = rf.commit(r.size)
                gf.placed.add(Placed(f, 0, r.place - g.place, moves = r.box))
                if (r.cells.isNotEmpty()) { if (gf.firstBaseline == INDEFINITE) gf.firstBaseline = r.place - g.place + rf.firstBaseline; gf.lastBaseline = r.place - g.place + rf.lastBaseline }
            }
            for (c in g.box.children) if (c.style.isOutOfFlow) gf.found.add(Found(c, 0, 0))
            val f = gf.commit(g.size)
            placed.add(Placed(f, bp.inlineStart + if (columns.isEmpty()) 0 else gapInline, g.place, moves = g.box))
            if (firstBaseline == INDEFINITE && gf.firstBaseline != INDEFINITE) firstBaseline = g.place + gf.firstBaseline
            if (gf.lastBaseline != INDEFINITE) lastBaseline = g.place + gf.lastBaseline
        }
        for (c in box.children) if (c.style.isOutOfFlow) found.add(Found(c, bp.inlineStart, gridTop + bp.blockStart))
        at = gridTop + gridHeight
        for (c in captions) if (c.css.word(P.CAPTION_SIDE) == "bottom") at = caption(c, at)
        extra = TableExtra(gridTop, gridHeight, IntArray(columns.size + 1) { if (it < columns.size) columns[it].place else (columns.lastOrNull()?.let { c -> c.place + c.width } ?: 0) }, IntArray(rows.size + 1) { if (it < rows.size) rows[it].place else (rows.lastOrNull()?.let { r -> r.place + r.size } ?: 0) }, across, along)
        val f = commit(at)
        return Result(f, if (s.floats != null) s.flowBlock + s.margin.sum else 0, contentBlock = at - gridHeight + content)
    }
    private fun isCollapsed(b: LayoutBox?) = b != null && b.css.word(P.VISIBILITY) == "collapse"

    private suspend fun captionSpace(): Int { var h = 0; for (c in captions) { val m = c.style.margins(d, inlineSize); val r = e.layout(c, Space(d, inlineSize, INDEFINITE, inlineSize, INDEFINITE, fills = true)); h += d.block(r.fragment.width, r.fragment.height) + m.block }; return h }
    private suspend fun caption(c: LayoutBox, at: Int): Int {
        val m = c.style.margins(d, inlineSize)
        val r = e.layout(c, Space(d, inlineSize, INDEFINITE, inlineSize, INDEFINITE, fills = true))
        val w = d.inline(r.fragment.width, r.fragment.height)
        val a = c.style.margin(d.inlineStart).isAuto; val b = c.style.margin(d.inlineEnd).isAuto
        val free = (inlineSize - w - m.inline).atLeastZero()
        placed.add(Placed(r.fragment, m.inlineStart + if (a && b) free / 2 else if (a) free else 0, at + m.blockStart, moves = c))
        return at + m.block + d.block(r.fragment.width, r.fragment.height)
    }

    private fun cellInline(c: Cell) = (c.column until c.column + c.columns).sumOf { columns[it].width } + gapInline * (c.columns - 1)
    private fun cellSpace(c: Cell, block: Int, shift: Int, isKnown: Boolean): Space {
        val w = cellInline(c)
        return Space(d, w, INDEFINITE, w, INDEFINITE, fixedInline = w, fixedBlock = block, isFixedBlockDefinite = isKnown, cellBaseline = shift, table = if (isJoined) CellEdges(c.border, 1) else null)
    }

    private suspend fun layoutRow(r: Row, again: Boolean) {
        var ascent = 0; var descent = 0; var tall = 0
        val own = r.box.style.blockSize(d)
        if (own is Length.Fixed) { tall = own.value; r.isConstrained = own.value > 0 } else if (own is Length.Percent) r.percent = own.value
        for (c in r.cells) {
            val res = e.layout(c.box, cellSpace(c, INDEFINITE, INDEFINITE, false))
            c.result = res
            c.block = d.block(res.fragment.width, res.fragment.height)
            val l = c.box.style.blockSize(d)
            if (c.rows == 1) { if (l is Length.Fixed && l.value > 0) r.isConstrained = true; if (l is Length.Percent && l.value > 0) r.percent = maxOf(r.percent, l.value) }
            val v = c.box.css.word(P.VERTICAL_ALIGN)
            c.isBaseline = v != "top" && v != "bottom" && v != "middle" && !c.box.direction.isAcross(d)
            if (c.isBaseline) {
                val f = res.fragment
                c.ascent = if (f.firstBaseline != INDEFINITE) f.firstBaseline else c.block - (c.border + c.box.style.padding(cellInline(c))).blockEnd
                // A cell without text does not move the others.
                if (f.firstBaseline != INDEFINITE || true) { ascent = maxOf(ascent, c.ascent); if (c.rows == 1) descent = maxOf(descent, c.block - c.ascent) }
            } else if (c.rows == 1) tall = maxOf(tall, c.block)
        }
        r.ascent = ascent
        r.size = maxOf(tall, ascent + descent)
    }

    /** Cells over several rows make these rows taller when they need it. */
    private fun spans() {
        for (c in cells.filter { it.rows > 1 }.sortedBy { it.rows }) {
            val all = rows.subList(c.row, c.row + c.rows)
            val need = c.block + if (c.isBaseline) rows[c.row].ascent - c.ascent else 0
            val have = all.sumOf { it.size } + gapBlock * (c.rows - 1)
            if (need > have) grow(all, need - have, true)
        }
    }

    /** Gives [extra] to [who]: first to rows that are open, by their size, then to all. */
    private fun grow(who: List<Row>, extra: Int, isSpan: Boolean) {
        fun give(list: List<Row>, even: Boolean = false) {
            val sum = list.sumOf { it.size.toLong() }
            var rest = extra
            for (r in list) { val v = if (even || sum == 0L) extra / list.size else (extra.toLong() * r.size / sum).toInt(); r.size += v; rest -= v }
            list.last().size += rest
        }
        val visible = who.filter { !isCollapsed(it.box) }.ifEmpty { return }
        if (isSpan) {
            // A row in which only taller cells start, and that nothing fills, takes it all.
            val empty = visible.filter { it.startsSpan && !it.hasOwn && it.size == 0 && !it.isConstrained }
            if (empty.isNotEmpty() && empty.size < visible.size) { give(listOf(empty.last())); return }
        }
        val open = visible.filter { !it.isConstrained && (it.percent <= 0 || isSpan) && it.size > 0 }
        if (open.isNotEmpty()) { give(open); return }
        if (visible.all { it.size == 0 }) { val free = visible.filter { !it.isConstrained }; if (isSpan) give(listOf(free.lastOrNull() ?: visible.last())) else give(free.ifEmpty { visible }, true); return }
        give(visible.filter { it.size > 0 })
    }

    private suspend fun finishCell(c: Cell, r: Row, height: Int, isKnown: Boolean): Result {
        val res = c.result!!
        val content = res.contentBlock
        val free = height - content
        val shift = when (c.box.css.word(P.VERTICAL_ALIGN)) {
            "top" -> 0
            "bottom" -> free
            "middle" -> free / 2
            else -> if (c.isBaseline) r.ascent - c.ascent else 0
        }.atLeastZero()
        val l = c.box.style.blockSize(d)
        val knows = isKnown || l is Length.Fixed || r.box.style.blockSize(d) is Length.Fixed
        return e.layout(c.box, cellSpace(c, height, shift, knows))
    }

    /** Columns have boxes too: they paint a background, and scripts ask for them. */
    private suspend fun columnBoxes(top: Int, bottom: Int) {
        if (columns.isEmpty()) return
        val y = top + bp.blockStart + if (rows.isEmpty()) 0 else gapBlock
        val h = if (rows.isEmpty()) 0 else (bottom - gapBlock - y).atLeastZero()
        suspend fun add(b: LayoutBox, from: Int, to: Int) {
            val f = Frame(e, b, Space(d, inlineSize, INDEFINITE, inlineSize, INDEFINITE, table = CellEdges(Edges.NONE, 0)))
            f.plain(columns[to].place + columns[to].width - columns[from].place)
            placed.add(Placed(f.commit(h), columns[from].place, y))
        }
        var k = 0
        while (k < columns.size) { val g = columns[k].group; var u = k; if (g != null) { while (u + 1 < columns.size && columns[u + 1].group === g) u++; add(g, k, u) }; k = u + 1 }
        k = 0
        while (k < columns.size) { val b = columns[k].box; var u = k; if (b != null) { while (u + 1 < columns.size && columns[u + 1].box === b) u++; add(b, k, u) }; k = u + 1 }
    }

    private companion object { val STYLES = listOf("none", "inset", "groove", "outset", "ridge", "dotted", "dashed", "solid", "double") }
}
