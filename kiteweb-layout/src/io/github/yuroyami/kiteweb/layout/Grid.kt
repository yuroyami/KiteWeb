package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.css.*

/** The tracks that a grid gives to a grid inside of it. The places count from the border edge of the inner grid. */
internal class SharedTracks(val columns: List<Pair<Int, Int>>?, val rows: List<Pair<Int, Int>>?, val columnNames: List<List<String>>, val rowNames: List<List<String>>) {
    override fun equals(other: Any?) = other is SharedTracks && other.columns == columns && other.rows == rows && other.columnNames == columnNames && other.rowNames == rowNames
    override fun hashCode() = columns.hashCode() * 31 + rows.hashCode()
}

/** A grid (CSS Grid Layout 2). */
internal class Grid(e: Engine, box: LayoutBox, s: Space) : Frame(e, box, s) {
    private inner class Item(val box: LayoutBox) {
        val st = box.style
        var column = 0; var columnEnd = 0; var row = 0; var rowEnd = 0
        val margins = st.margins(d, 0).let { if (true) it else it }
        val justify = own(st.justifySelf, this@Grid.st.justifyItems)
        val align = own(st.alignSelf, this@Grid.st.alignItems)
        private fun own(self: Alignment, items: Alignment): Alignment = if (self.word == "auto") items else self
        /** Whether pictures and boxes with a ratio keep their size, which `normal` lets them. */
        val keepsSize = box.isReplaced || st.aspectRatio > 0
        val inlineLength get() = st.inlineSize(d); val blockLength get() = st.blockSize(d)
        fun fillsInline() = (justify.word == "stretch" || justify.word == "normal" && !keepsSize) && inlineLength.isAuto && !st.margin(d.inlineStart).isAuto && !st.margin(d.inlineEnd).isAuto && box.control?.type.let { it == null || it != "" }
        fun fillsBlock() = (align.word == "stretch" || align.word == "normal" && !keepsSize) && blockLength.isAuto && !st.margin(d.blockStart).isAuto && !st.margin(d.blockEnd).isAuto
        /** The grid inside, when it takes tracks from this one. */
        var sub: Grid? = null
        /** What pushes the item away from the start and the end of its area so that baselines meet, on each axis. */
        val shim = Array(2) { IntArray(2) }
    }
    override val padsAround get() = true
    private val columns = GridAxis(true)
    private val rows = GridAxis(false)
    private val shared = s.table as? SharedTracks
    private val columnTemplate = Template.of(box.css[P.GRID_TEMPLATE_COLUMNS]).let { if (it.isSubgrid && !isNested(true)) Template.NONE else it }
    private val rowTemplate = Template.of(box.css[P.GRID_TEMPLATE_ROWS]).let { if (it.isSubgrid && !isNested(false)) Template.NONE else it }
    private var items: List<Item> = emptyList()
    private val areas = HashMap<String, IntArray>()
    private var areaColumns = 0; private var areaRows = 0
    private var childBlock = INDEFINITE
    /** Set when another grid makes this one to ask for its items. */
    private var spanColumns = 0; private var spanRows = 0

    private fun isNested(inline: Boolean): Boolean { val p = box.parent ?: return false; return p.style.inner == Inner.GRID && !box.style.isOutOfFlow && !p.direction.isAcross(d) && p.direction.isRtl == d.isRtl && !box.style.containsLayout && (shared != null || nested) }
    /** Whether a grid around this one works on it. */
    private val nested: Boolean get() = s === e.nestedSpace

    init { readAreas() }

    private fun readAreas() {
        val v = box.css[P.GRID_TEMPLATE_AREAS]
        if (v == Keyword.NONE) return
        val lines = v.spaceItems.filterIsInstance<StringValue>().map { it.text.split(' ', '\t', '\n').filter { x -> x.isNotEmpty() } }
        areaRows = lines.size; areaColumns = lines.maxOfOrNull { it.size } ?: 0
        for ((r, l) in lines.withIndex()) for ((c, n) in l.withIndex()) if (!n.all { it == '.' }) { val a = areas.getOrPut(n) { intArrayOf(r, c, r + 1, c + 1) }; a[0] = minOf(a[0], r); a[1] = minOf(a[1], c); a[2] = maxOf(a[2], r + 1); a[3] = maxOf(a[3], c + 1) }
    }

    // ---- The explicit grid ----

    private fun explicit(axis: GridAxis, t: Template, space: Int, least: Int, inherited: List<List<String>>?, span: Int) {
        axis.tracks.clear(); axis.leading = 0
        val fromAreas = if (axis.isInline) areaColumns else areaRows
        if (t.isSubgrid) {
            axis.isSubgrid = true
            axis.explicit = span
            val own = ArrayList(t.names)
            if (t.repeatedNames.isNotEmpty()) { val room = span + 1 - own.size - t.namesAfter.size; val n = room / t.repeatedNames.size; repeat(n.atLeastZero()) { own.addAll(t.repeatedNames) } }
            own.addAll(t.namesAfter)
            axis.lines = List(span + 1) { (own.getOrNull(it) ?: emptyList()) + (inherited?.getOrNull(it) ?: emptyList()) }
            repeat(span) { axis.tracks.add(Track(TrackSize.AUTO)) }
            return
        }
        val sizes = ArrayList(t.before)
        val names = ArrayList<List<String>>()
        if (t.repeated.isEmpty()) names.addAll(t.names)
        else {
            // As many repetitions as fit, and at least one.
            fun fixed(x: TrackSize): Int { val a = x.max.of(space); val b = x.min.of(space); return maxOf(if (a != null && !x.isFlexible) (if (b != null) maxOf(a, b) else a) else b ?: 0, 1.let { 0 }) }
            val others = (t.before + t.after).sumOf { fixed(it) }; val one = t.repeated.sumOf { maxOf(fixed(it), 64) }
            val limit = if (space != INDEFINITE) space else least
            var n = 1
            if (limit != INDEFINITE && limit > 0) {
                val room = limit + axis.gap - others - axis.gap * (t.before.size + t.after.size)
                val each = one + axis.gap * t.repeated.size
                n = if (each <= 0) 1 else if (space != INDEFINITE) maxOf(1, room / each) else maxOf(1, (room + each - 1) / each)
            }
            n = minOf(n, 10000 / t.repeated.size)
            val from = sizes.size
            names.addAll(t.names.dropLast(1))
            var open = t.names.last()
            repeat(n) { for (k in t.repeated.indices) { sizes.add(t.repeated[k]); names.add(open + t.repeatedNames[k]); open = emptyList() }; open = t.repeatedNames.last() }
            names.add(open + t.namesAfter.first()); names.addAll(t.namesAfter.drop(1))
            sizes.addAll(t.after)
            if (t.isFit) axis.collapsed = (from until from + n * t.repeated.size).toSet()
        }
        axis.explicit = maxOf(sizes.size, fromAreas)
        while (sizes.size < axis.explicit) sizes.add(auto(axis, sizes.size - (t.before.size + t.after.size).let { sizes.size.coerceAtLeast(it) } + (sizes.size - sizes.size)))
        for (z in sizes) axis.tracks.add(Track(z))
        axis.lines = List(axis.explicit + 1) { names.getOrNull(it) ?: emptyList() }
    }
    private val autoColumns by lazy(LazyThreadSafetyMode.NONE) { box.css[P.GRID_AUTO_COLUMNS].spaceItems.map { TrackSize.of(it) } }
    private val autoRows by lazy(LazyThreadSafetyMode.NONE) { box.css[P.GRID_AUTO_ROWS].spaceItems.map { TrackSize.of(it) } }
    /** The size of an implicit track, [i] after the last explicit one, or before the first one for a negative number. */
    private fun auto(axis: GridAxis, i: Int): TrackSize { val l = if (axis.isInline) autoColumns else autoRows; return l[((i % l.size) + l.size) % l.size] }

    // ---- Places of the items ----

    private class LineAt(val line: Int?, val span: Int, val spanName: String?)
    private fun lineAt(v: CssValue): Triple<Boolean, Int?, String?> {
        // Whether it is a span, the number, the name.
        if (v == Keyword.AUTO) return Triple(false, null, null)
        var span = false; var n: Int? = null; var name: String? = null
        for (x in v.spaceItems) when {
            x is Keyword && x.name == "span" || x is Ident && x.name == "span" -> span = true
            x is NumberValue -> n = x.value.toInt().coerceIn(-10000, 10000)
            x is CalcValue -> n = Calc.evaluate(x.node, 0.0).let { floorHalf(it) }.coerceIn(-10000, 10000)
            x is Ident -> name = x.name
            x is Keyword -> name = x.name
        }
        return Triple(span, n, name)
    }
    private fun floorHalf(v: Double) = kotlin.math.floor(v + 0.5).toInt()

    /** All lines with [name], by explicit number from 0. */
    private fun named(axis: GridAxis, name: String): List<Int> {
        val out = ArrayList<Int>()
        for (i in axis.lines.indices) if (name in axis.lines[i]) out.add(i)
        for ((n, a) in areas) { val from = a[if (axis.isInline) 1 else 0]; val to = a[if (axis.isInline) 3 else 2]; if (name == "$n-start") out.add(from); if (name == "$n-end") out.add(to) }
        return out.distinct().sorted()
    }
    private fun line(axis: GridAxis, n: Int?, name: String?, isStart: Boolean): Int {
        if (name == null) return if (n!! > 0) n - 1 else axis.explicit + 1 + n
        var lines = if (n == null) named(axis, name + if (isStart) "-start" else "-end") else emptyList()
        if (lines.isNotEmpty()) return lines[0]
        lines = named(axis, name)
        val k = n ?: 1
        return if (k > 0) { if (k <= lines.size) lines[k - 1] else axis.explicit + (k - lines.size) } else { if (-k <= lines.size) lines[lines.size + k] else k + lines.size }
    }
    /** The first and the last line of an item: `null to span` when it can stand anywhere. */
    private fun resolve(axis: GridAxis, a: CssValue, b: CssValue): Pair<Int?, Int> {
        var (sa, na, xa) = lineAt(a); var (sb, nb, xb) = lineAt(b)
        val isAutoA = a == Keyword.AUTO; val isAutoB = b == Keyword.AUTO
        if (sa && sb) { sb = false; nb = null; xb = null }
        val openA = isAutoA || sa; val openB = b == Keyword.AUTO || sb || lineAt(b).first
        fun spanTo(from: Int, n: Int?, name: String?, forward: Boolean): Int {
            val k = n ?: 1
            if (name == null) return if (forward) from + k else from - k
            val lines = named(axis, name)
            if (forward) { val after = lines.filter { it > from }; return if (after.size >= k) after[k - 1] else maxOf(axis.explicit, from) + (k - after.size) }
            val before = lines.filter { it < from }; return if (before.size >= k) before[before.size - k] else minOf(0, from) - (k - before.size)
        }
        if (openA && openB) { val span = if (sa) (if (xa != null) 1 else na ?: 1) else if (lineAt(b).first && !isAutoB && sb) (if (xb != null) 1 else nb ?: 1) else 1; return null to span }
        if (!openA && !openB) {
            var x = line(axis, na, xa, true); var y = line(axis, nb, xb, false)
            if (x > y) { val t = x; x = y; y = t }
            if (x == y) y = x + 1
            return x to y - x
        }
        if (!openA) { val x = line(axis, na, xa, true); val y = if (sb) spanTo(x, nb, xb, true) else x + 1; return x to y - x }
        val y = line(axis, nb, xb, false); val x = if (sa) spanTo(y, na, xa, false) else y - 1
        return x to y - x
    }

    private fun placeItems() {
        val list = box.children.filter { !it.style.isOutOfFlow }.let { l -> if (l.any { it.style.order != 0 }) l.sortedBy { it.style.order } else l }.map { Item(it) }
        items = list
        val flow = box.css[P.GRID_AUTO_FLOW].spaceItems.mapNotNull { (it as? Keyword)?.name }
        val byColumn = "column" in flow; val dense = "dense" in flow
        val major = if (byColumn) columns else rows; val minor = if (byColumn) rows else columns
        class Spot(val item: Item, var major: Int?, val majorSpan: Int, var minor: Int?, val minorSpan: Int)
        val spots = list.map { i ->
            var (c, cs) = resolve(columns, i.box.css[P.GRID_COLUMN_START], i.box.css[P.GRID_COLUMN_END]); var (r, rs) = resolve(rows, i.box.css[P.GRID_ROW_START], i.box.css[P.GRID_ROW_END])
            // A subgrid has no tracks but those that it got.
            if (columns.isSubgrid) { val n = columns.explicit; if (c != null) { val a = c.coerceIn(0, n - 1); val b = (c + cs).coerceIn(a + 1, n); c = a; cs = b - a } else cs = minOf(cs, n) }
            if (rows.isSubgrid) { val n = rows.explicit; if (r != null) { val a = r.coerceIn(0, n - 1); val b = (r + rs).coerceIn(a + 1, n); r = a; rs = b - a } else rs = minOf(rs, n) }
            // A subgrid without a place spans as many tracks as it has names for.
            if (c == null && cs == 1 && i.box.style.inner == Inner.GRID) Template.of(i.box.css[P.GRID_TEMPLATE_COLUMNS]).let { t -> if (t.isSubgrid && i.box.css[P.GRID_COLUMN_END] == Keyword.AUTO && i.box.css[P.GRID_COLUMN_START] == Keyword.AUTO) cs = maxOf(1, t.names.size + t.namesAfter.size - 1) }
            if (r == null && rs == 1 && i.box.style.inner == Inner.GRID) Template.of(i.box.css[P.GRID_TEMPLATE_ROWS]).let { t -> if (t.isSubgrid && i.box.css[P.GRID_ROW_END] == Keyword.AUTO && i.box.css[P.GRID_ROW_START] == Keyword.AUTO) rs = maxOf(1, t.names.size + t.namesAfter.size - 1) }
            if (byColumn) Spot(i, c, cs, r, rs) else Spot(i, r, rs, c, cs)
        }
        var firstMajor = 0; var firstMinor = 0; var lastMinor = minor.explicit
        for (x in spots) { x.major?.let { firstMajor = minOf(firstMajor, it) }; x.minor?.let { firstMinor = minOf(firstMinor, it); lastMinor = maxOf(lastMinor, it + x.minorSpan) } }
        for (x in spots) if (x.minor == null) lastMinor = maxOf(lastMinor, firstMinor + x.minorSpan)
        for (x in spots) { x.major = x.major?.minus(firstMajor); x.minor = x.minor?.minus(firstMinor) }
        val width = lastMinor - firstMinor
        // Which cells are taken, one line of bits for each major track.
        val taken = ArrayList<BooleanArray>()
        fun line(i: Int): BooleanArray { while (taken.size <= i) taken.add(BooleanArray(width)); return taken[i] }
        fun isFree(ma: Int, mi: Int, x: Spot): Boolean { if (mi + x.minorSpan > width) return false; for (a in ma until ma + x.majorSpan) { if (a >= taken.size) return true; val l = taken[a]; for (b in mi until mi + x.minorSpan) if (l[b]) return false }; return true }
        fun take(x: Spot) { for (a in x.major!! until x.major!! + x.majorSpan) { val l = line(a); for (b in x.minor!! until minOf(x.minor!! + x.minorSpan, width)) l[b] = true } }
        for (x in spots) if (x.major != null && x.minor != null) take(x)
        // Items that name only their line on the major axis.
        val cursors = HashMap<Int, Int>()
        for (x in spots) if (x.major != null && x.minor == null) {
            var mi = if (dense) 0 else cursors[x.major!!] ?: 0
            while (!isFree(x.major!!, mi, x) && mi + x.minorSpan <= width) mi++
            if (mi + x.minorSpan > width) { // The grid grows on the minor axis.
                val more = mi + x.minorSpan
                for (i in taken.indices) taken[i] = taken[i].copyOf(more)
                return growAndRetry(spots.map { it.item }, more)
            }
            x.minor = mi; take(x); cursors[x.major!!] = mi + x.minorSpan
        }
        var ma = 0; var mi = 0
        for (x in spots) if (x.major == null) {
            if (dense) { ma = 0; mi = 0 }
            if (x.minor != null) {
                if (!dense && x.minor!! < mi) ma++
                mi = x.minor!!
                while (!isFree(ma, mi, x)) ma++
            } else while (!isFree(ma, mi, x)) { mi++; if (mi + x.minorSpan > width) { mi = 0; ma++ } }
            x.major = ma; x.minor = mi; take(x)
        }
        var majorEnd = major.explicit - firstMajor
        for (x in spots) majorEnd = maxOf(majorEnd, x.major!! + x.majorSpan)
        for (x in spots) { val i = x.item; if (byColumn) { i.column = x.major!!; i.columnEnd = i.column + x.majorSpan; i.row = x.minor!!; i.rowEnd = i.row + x.minorSpan } else { i.row = x.major!!; i.rowEnd = i.row + x.majorSpan; i.column = x.minor!!; i.columnEnd = i.column + x.minorSpan } }
        implicit(major, -firstMajor, majorEnd); implicit(minor, -firstMinor, maxOf(width, forcedMinor))
        for (a in listOf(columns, rows)) if (a.collapsed.isNotEmpty()) for (k in a.collapsed) if (items.none { if (a.isInline) k + a.leading in it.column until it.columnEnd else k + a.leading in it.row until it.rowEnd }) a.tracks[k + a.leading].isCollapsed = true
        for (i in items) if (i.box.style.inner == Inner.GRID && !i.st.direction.isAcross(d) && !i.st.containsLayout) {
            val a = Template.of(i.box.css[P.GRID_TEMPLATE_COLUMNS]).isSubgrid; val b = Template.of(i.box.css[P.GRID_TEMPLATE_ROWS]).isSubgrid
            if (a || b) i.sub = Grid(e, i.box, e.nestedSpace).also { it.start(i.columnEnd - i.column, i.rowEnd - i.row, namesFor(columns, i.column, i.columnEnd), namesFor(rows, i.row, i.rowEnd)) }
        }
    }
    private var forcedMinor = 0
    private fun growAndRetry(@Suppress("UNUSED_PARAMETER") list: List<Item>, width: Int) {
        // The implicit grid is wider than thought: a line that is taken elsewhere makes room by one more explicit track without a size of its own.
        val minor = if ("column" in box.css[P.GRID_AUTO_FLOW].spaceItems.mapNotNull { (it as? Keyword)?.name }) rows else columns
        if (forcedMinor == width || minor.isSubgrid) return
        forcedMinor = width
        val own = minor.explicit; val lines = minor.lines
        minor.explicit = width - minor.leading; while (minor.tracks.size < minor.explicit) minor.tracks.add(Track(auto(minor, minor.tracks.size - own)))
        minor.lines = lines + List(minor.explicit + 1 - lines.size) { emptyList() }
        placeItems()
    }
    private fun implicit(axis: GridAxis, leading: Int, count: Int) {
        if (axis.isSubgrid) return
        axis.leading = leading
        val own = axis.explicit
        for (i in 1..leading) axis.tracks.add(0, Track(auto(axis, -i)))
        while (axis.tracks.size < count) axis.tracks.add(Track(auto(axis, axis.tracks.size - leading - own)))
    }
    /** The names that a subgrid sees on the lines from [from] to [to], and those of the areas. */
    private fun namesFor(axis: GridAxis, from: Int, to: Int): List<List<String>> = List(to - from + 1) { k ->
        val i = from + k - axis.leading
        val own = ArrayList(axis.lines.getOrNull(i) ?: emptyList())
        for ((n, a) in areas) { val x = a[if (axis.isInline) 1 else 0]; val y = a[if (axis.isInline) 3 else 2]; if (x == i || x < i && y > i && k == 0) own.add("$n-start"); if (y == i || x < i && y > i && k == to - from) own.add("$n-end") }
        own
    }
    /** Prepares a grid that shares tracks with the one around it. */
    private fun start(columnSpan: Int, rowSpan: Int, columnNames: List<List<String>>, rowNames: List<List<String>>) {
        spanColumns = columnSpan; spanRows = rowSpan
        columns.gap = gapOf(true); rows.gap = gapOf(false)
        explicit(columns, columnTemplate, INDEFINITE, INDEFINITE, columnNames, columnSpan)
        explicit(rows, rowTemplate, INDEFINITE, INDEFINITE, rowNames, rowSpan)
        placeItems()
    }
    private var parentColumnGap = 0; private var parentRowGap = 0
    private fun gapOf(inline: Boolean, base: Int = 0): Int = st.gap(if (inline) P.COLUMN_GAP else P.ROW_GAP, base)

    // ---- What the items ask for ----

    /** An item of this grid or of a grid inside that shares the axis, with the space around it that the inner grids add. */
    private class Leaf(val item: Item, val grid: Grid, val from: Int, val to: Int, val before: Int, val after: Int)
    private fun leaves(inline: Boolean): List<Leaf> {
        val out = ArrayList<Leaf>()
        fun go(g: Grid, offset: Int, before: Int, after: Int, last: Int, gapDifference: Int) {
            for (i in g.items) {
                val a = (if (inline) i.column else i.row) + offset; val b = (if (inline) i.columnEnd else i.rowEnd) + offset
                val x = if (a == offset) before else gapDifference / 2; val y = if (b == last) after else gapDifference / 2
                val sub = i.sub?.takeIf { if (inline) it.columns.isSubgrid else it.rows.isSubgrid }
                if (sub != null) {
                    val m = i.st.margins(d, 0); val bp = i.st.border + i.st.padding(0)
                    val own = if (inline) sub.columns else sub.rows; val outer = if (inline) g.columns else g.rows
                    val gd = if (i.box.css[if (inline) P.COLUMN_GAP else P.ROW_GAP] == Keyword.NORMAL) { own.gap = outer.gap; 0 } else own.gap - outer.gap
                    val p = x + if (inline) m.inlineStart + bp.inlineStart else m.blockStart + bp.blockStart; val q = y + if (inline) m.inlineEnd + bp.inlineEnd else m.blockEnd + bp.blockEnd
                    out.add(Leaf(i, g, a, b, p, q).also { it.isEmpty = true })
                    go(sub, a, p, q, b, gd)
                } else out.add(Leaf(i, g, a, b, x, y))
            }
        }
        go(this, 0, 0, 0, if (inline) columns.tracks.size else rows.tracks.size, 0)
        return out
    }
    private var Leaf.isEmpty: Boolean get() = empties.contains(this); set(v) { if (v) empties.add(this) else empties.remove(this) }
    private val empties = HashSet<Leaf>()

    private suspend fun inlineContributions(): List<Contribution> {
        val all = leaves(true)
        if (all.any { it.item.justify.word == "baseline" }) baselines(all, all.map { l -> if (l.isEmpty || l.item.justify.word != "baseline") null else e.layout(l.item.box, l.grid.itemSpace(l.item, INDEFINITE, INDEFINITE)).fragment }, true)
        return all.map { inlineContribution(it) }
    }
    private suspend fun inlineContribution(l: Leaf): Contribution {
        val extra = l.before + l.after
        if (l.isEmpty) return Contribution(l.from, l.to, extra, extra, extra)
        val i = l.item
        val m = e.outerSizes(i.box, d) + i.shim[0].sum()
        return Contribution(l.from, l.to, m.min + extra, m.max + extra, leastOf(i, columns, l, m.min, i.inlineLength, i.st.minInline(d), true) + extra)
    }
    /** The minimum contribution of an item: its smallest size, unless it scrolls or a limited track cuts it. */
    private fun leastOf(i: Item, axis: GridAxis, l: Leaf, min: Int, length: Length, least: Length, inline: Boolean): Int {
        if (!length.isAuto && !length.hasPercent) return min
        val margins = i.st.margins(d, 0).let { if (inline) it.inline else it.block }
        val edges = (i.st.border + i.st.padding(0)).seenFrom(i.st.direction, d).let { if (inline) it.inline else it.block }
        if (!least.isAuto) { val v = least.of(INDEFINITE)?.let { if (i.st.isBorderBox) maxOf(it, edges) else it + edges } ?: if (least.isIntrinsic) return min else edges; return if (length.isAuto) v + margins else minOf(min, maxOf(v, edges) + margins) }
        val covered = axis.tracks.subList(l.from, l.to)
        if (i.st.scrolls || covered.none { it.size.min.isAuto } || covered.size > 1 && covered.any { it.size.isFlexible }) return edges + margins
        // Tracks with a fixed limit cut the content.
        if (covered.all { !it.size.isFlexible && it.size.max.of(if (inline) columnSpace else rowSpace) != null }) { val cap = covered.sumOf { it.size.max.of(if (inline) columnSpace else rowSpace)!! } + axis.gap * (covered.size - 1) - l.before - l.after; return minOf(min, maxOf(cap, edges + margins)) }
        return min
    }
    private var columnSpace = INDEFINITE; private var rowSpace = INDEFINITE

    /** The width of the area of an item, of this grid or an inner one. */
    private fun areaInline(i: Item) = columns.span(i.column, i.columnEnd)
    private suspend fun measureBlock(g: Grid, i: Item): Result {
        val area = g.areaInline(i)
        return e.layout(i.box, g.itemSpace(i, area, INDEFINITE))
    }
    private suspend fun itemSpace(i: Item, area: Int, height: Int, sharedRows: Boolean = false): Space {
        val m = i.st.margins(d, area)
        val base = Space(d, area, height, area, height)
        val sub = i.sub?.let { sharedFor(i, it, height != INDEFINITE) }
        val across = i.st.direction.isAcross(d)
        val inline = if (i.fillsInline() || sub?.columns != null) (if (across) (area - m.inline).atLeastZero() else e.clampInline(i.box, base, e.edges(i.box, area), (area - m.inline).atLeastZero())) else INDEFINITE
        val block = if (height != INDEFINITE && (i.fillsBlock() || sub?.rows != null)) (if (across) (height - m.block).atLeastZero() else e.clampBlock(i.box, base, e.edges(i.box, area), (height - m.block).atLeastZero())) else INDEFINITE
        return Space(d, area, height, area, height, fixedInline = inline, fixedBlock = block, table = sub)
    }
    /** The tracks for the grid inside of [i], from its border edge. */
    private fun sharedFor(i: Item, sub: Grid, hasRows: Boolean): SharedTracks {
        val m = i.st.margins(d, columns.span(i.column, i.columnEnd))
        fun cut(axis: GridAxis, from: Int, to: Int, startEdge: Int, endEdge: Int, gap: Int): List<Pair<Int, Int>> {
            val zero = axis.tracks[from].place
            val difference = gap - axis.gap
            return (from until to).map { k ->
                val t = axis.tracks[k]
                var a = t.place - zero; var b = t.end - zero
                if (k > from) a += difference / 2; if (k < to - 1) b -= difference - difference / 2
                if (k == from) a += startEdge; if (k == to - 1) b -= endEdge
                a to maxOf(a, b)
            }
        }
        val bp = e.edges(i.box, columns.span(i.column, i.columnEnd))
        fun gap(inline: Boolean, own: Int) = if (i.box.css[if (inline) P.COLUMN_GAP else P.ROW_GAP] == Keyword.NORMAL) (if (inline) columns.gap else rows.gap) else own
        fun shift(l: List<Pair<Int, Int>>, by: Int) = if (by == 0) l else l.map { it.first - by to it.second - by }
        return SharedTracks(if (sub.columns.isSubgrid) shift(cut(columns, i.column, i.columnEnd, m.inlineStart + bp.inlineStart, m.inlineEnd + bp.inlineEnd, gap(true, sub.columns.gap)), m.inlineStart) else null,
            if (sub.rows.isSubgrid) (if (hasRows) shift(cut(rows, i.row, i.rowEnd, m.blockStart + bp.blockStart, m.blockEnd + bp.blockEnd, gap(false, sub.rows.gap)), m.blockStart) else List(i.rowEnd - i.row) { 0 to 0 }) else null,
            namesFor(columns, i.column, i.columnEnd), namesFor(rows, i.row, i.rowEnd))
    }

    private suspend fun blockContributions(): List<Contribution> {
        val all = leaves(false)
        // Inner grids that share rows have their own columns or shared ones: these are known now.
        for (l in all) if (l.isEmpty) prepareColumns(l)
        val sizes = all.map { l -> if (l.isEmpty) null else measureBlock(l.grid, l.item).fragment }
        baselines(all, sizes, false)
        return all.mapIndexed { k, l ->
            val f = sizes[k]
            val extra = l.before + l.after
            if (f == null) return@mapIndexed Contribution(l.from, l.to, extra, extra, extra)
            val i = l.item
            val v = d.block(f.width, f.height) + i.st.margins(d, l.grid.areaInline(i)).block + i.shim[1].sum()
            Contribution(l.from, l.to, v + extra, v + extra, leastOf(i, rows, l, v, i.blockLength, i.st.minBlock(d), false) + extra)
        }
    }
    private suspend fun prepareColumns(l: Leaf) {
        val sub = l.item.sub!!
        val sp = l.grid.itemSpace(l.item, l.grid.areaInline(l.item), INDEFINITE)
        sub.inlineSize = if (sp.fixedInline != INDEFINITE) sp.fixedInline else e.inlineSize(sub.box, sp, sub.bp)
        sub.percentages()
        val shared = (sp.table as? SharedTracks)?.columns
        if (sub.columns.isSubgrid && shared != null) sub.take(sub.columns, shared, true) else sub.sizeColumns()
    }
    /** Items on one baseline push each other away from the edge where they start, or from the one where they end. */
    private fun baselines(all: List<Leaf>, sizes: List<BoxFragment?>, inline: Boolean) {
        val axis = if (inline) 0 else 1
        val start = if (inline) d.inlineStart else d.blockStart; val end = if (inline) d.inlineEnd else d.blockEnd
        val most = HashMap<Int, Int>()
        val spots = arrayOfNulls<Spot>(all.size)
        for ((k, l) in all.withIndex()) {
            val f = sizes[k] ?: continue; val i = l.item
            val a = if (inline) i.justify else i.align
            i.shim[axis].fill(0)
            if (a.word != "baseline" || i.st.margin(start).isAuto || i.st.margin(end).isAuto) continue
            val s = spot(f, i.st.margins(d, if (inline) 0 else l.grid.areaInline(i)), !inline, a.isLast)
            spots[k] = s
            val key = if (s.side == start) l.from else -1 - l.to
            most[key] = maxOf(most[key] ?: 0, s.at + if (s.side == start) l.before else l.after)
        }
        for ((k, l) in all.withIndex()) { val s = spots[k] ?: continue; val isStart = s.side == start; l.item.shim[axis][if (isStart) 0 else 1] = most.getValue(if (isStart) l.from else -1 - l.to) - s.at - if (isStart) l.before else l.after }
    }
    /** Takes tracks as they are, from the grid around this one. */
    private fun take(axis: GridAxis, from: List<Pair<Int, Int>>, @Suppress("UNUSED_PARAMETER") inline: Boolean) {
        axis.isFixed = true
        for (k in axis.tracks.indices) { val t = axis.tracks[k]; val p = from.getOrNull(k) ?: (0 to 0); t.place = p.first; t.base = (p.second - p.first).atLeastZero() }
        if (axis.isInline) columnsAreKnown = true
    }
    private fun percentages() { bp = border + st.padding(s.percentInline.let { if (it == INDEFINITE) 0 else it }) }
    private var columnsAreKnown = false

    private suspend fun sizeColumns() {
        val space = contentInline
        columnSpace = space
        for (t in columns.tracks) t.isCollapsed = t.isCollapsed
        columns.gap = gapOf(true, space)
        TrackSizing.run(columns, inlineContributions(), space, false, false, st.justifyContent.word.let { it == "normal" || it == "stretch" })
        distribute(columns, space, st.justifyContent, bp.inlineStart, true)
        columnsAreKnown = true
    }
    /** `justify-content` and `align-content`. */
    private fun distribute(axis: GridAxis, space: Int, a: Alignment, start: Int, inline: Boolean) {
        val free = space - axis.total()
        val n = axis.visible
        var before = 0; var between = 0
        when (a.word) {
            "center" -> before = free / 2
            "end", "flex-end" -> before = free
            "right" -> if (inline && !d.isRtl) before = free
            "left" -> if (inline && d.isRtl) before = free
            "space-between" -> if (free > 0 && n > 1) between = free / (n - 1)
            "space-around" -> if (free > 0 && n > 0) { between = free / n; before = between / 2 }
            "space-evenly" -> if (free > 0) { between = free / (n + 1); before = between }
        }
        if (before < 0 && a.isSafe) before = 0
        axis.place(start + before, between)
    }

    // ---- The layout ----

    suspend fun run(): Result {
        inlineSize = e.inlineSize(box, s, bp)
        val known = if (s.fixedBlock == INDEFINITE && st.blockSize(d).isAuto && !s.fillsBlock && e.ratio(box) == 0.0) INDEFINITE else e.blockSize(box, s, bp, inlineSize, INDEFINITE)
        val inner = if (known == INDEFINITE) INDEFINITE else (known - bp.block).atLeastZero()
        childBlock = if (s.fixedBlock != INDEFINITE && !s.isFixedBlockDefinite) INDEFINITE else inner
        val least = e.blockOf(box, st.minBlock(d), s, bp)?.let { (it - bp.block).atLeastZero() } ?: 0
        val most = e.blockOf(box, st.maxBlock(d), s, bp)?.let { (it - bp.block).atLeastZero() } ?: MAX_UNITS
        columns.gap = gapOf(true, contentInline); rows.gap = gapOf(false, if (childBlock == INDEFINITE) 0 else childBlock)
        explicit(columns, columnTemplate, contentInline, INDEFINITE, shared?.columnNames, shared?.columns?.size ?: 0)
        explicit(rows, rowTemplate, if (inner != INDEFINITE) inner else if (most != MAX_UNITS) most else INDEFINITE, if (least > 0) least else INDEFINITE, shared?.rowNames, shared?.rows?.size ?: 0)
        placeItems()

        if (columns.isSubgrid) take(columns, shared!!.columns!!, true) else sizeColumns()
        var rowTotal: Int
        if (rows.isSubgrid) { take(rows, shared!!.rows!!, false); rowTotal = (rows.tracks.lastOrNull()?.end ?: 0) - bp.blockStart }
        else {
            val stretches = st.alignContent.word.let { it == "normal" || it == "stretch" }
            rowSpace = inner
            val sizes = rows.tracks.map { it.size }
            val asked = blockContributions()
            TrackSizing.run(rows, asked, inner, false, false, stretches, maxOf(least, 0), most)
            rowTotal = rows.total()
            if (inner == INDEFINITE && (sizes.any { it.hasPercent() } || box.css[P.ROW_GAP].let { it is Percentage || it is CalcValue })) {
                // Percentages count from the height that came out.
                val h = (e.blockSize(box, s, bp, inlineSize, rowTotal + bp.block) - bp.block).atLeastZero()
                for (i in sizes.indices) rows.tracks[i].size = sizes[i]
                rows.gap = gapOf(false, h); rowSpace = h
                TrackSizing.run(rows, asked, h, false, false, stretches)
            }
        }
        val size = if (inner != INDEFINITE) inner + bp.block else e.blockSize(box, s, bp, inlineSize, rowTotal + bp.block)
        if (!rows.isSubgrid) distribute(rows, (size - bp.block).atLeastZero(), st.alignContent, bp.blockStart, false)

        // Baselines of the rows, for items that stand on them.
        for (i in items) {
            val aw = areaInline(i); val ah = rows.span(i.row, i.rowEnd)
            val r = e.layout(i.box, itemSpace(i, aw, ah, true))
            val f = r.fragment
            val w = d.inline(f.width, f.height); val h = d.block(f.width, f.height)
            val m = i.st.margins(d, aw)
            val auto = IntArray(4)
            val x = side(i.st, aw - w - m.inline, d.inlineStart, d.inlineEnd, i.justify, true, auto) + shimOf(i, 0, aw - w - m.inline)
            val y = side(i.st, ah - h - m.block, d.blockStart, d.blockEnd, i.align, false, auto) + shimOf(i, 1, ah - h - m.block)
            if (auto.any { it != 0 }) f.autoMargins = auto
            placed.add(Placed(f, columns.tracks[i.column].place + m.inlineStart + x, rows.tracks[i.row].place + m.blockStart + y, moves = i.box))
        }
        // The baseline of the grid: from the first row that has something in it.
        fun base(last: Boolean): Int {
            val order = items.withIndex().sortedWith(compareBy({ if (last) -it.value.rowEnd else it.value.row }, { if (last) -it.value.columnEnd else it.value.column }))
            val first = order.firstOrNull() ?: return INDEFINITE
            val sameRow = order.filter { if (last) it.value.rowEnd == first.value.rowEnd else it.value.row == first.value.row }
            val pick = sameRow.firstOrNull { it.value.align.word == "baseline" } ?: first
            val p = placed[pick.index]; val f = p.fragment as BoxFragment
            val b = if (pick.value.st.direction.isAcross(d)) INDEFINITE else if (last) f.lastBaseline else f.firstBaseline
            return p.block + if (b == INDEFINITE) d.block(f.width, f.height) else b
        }
        firstBaseline = base(false); lastBaseline = base(true)
        for (c in box.children) if (c.style.isOutOfFlow) static(c, size)
        extra = Tracks(tell(columns, columnTemplate), tell(rows, rowTemplate))
        val f = commit(size)
        return Result(f, if (s.floats != null) s.flowBlock + s.margin.sum else 0, contentBlock = rowTotal + bp.block)
    }

    private fun shimOf(i: Item, axis: Int, free: Int): Int {
        val a = if (axis == 0) i.justify else i.align
        val start = if (axis == 0) d.inlineStart else d.blockStart; val end = if (axis == 0) d.inlineEnd else d.blockEnd
        if (a.word != "baseline" || i.st.margin(start).isAuto || i.st.margin(end).isAuto) return 0
        val v = i.shim[axis]
        // An item that no other one pushes still stands at the side that its text gives.
        val o = i.st.direction
        val m = if (axis == 1) (if (o.isAcross(d)) d else o) else if (o.isAcross(d)) o else null
        val side = if (m == null) LEFT.let { if (d.isVertical) TOP else it }.let { if (a.isLast) (it + 2) % 4 else it } else if (a.isLast) m.blockEnd else m.blockStart
        return if (side == start) v[0] else free - v[1]
    }

    /** How far an item moves in its area on one axis. */
    private fun side(i: LayoutStyle, free: Int, start: Int, end: Int, a: Alignment, inline: Boolean, auto: IntArray): Int {
        val x = i.margin(start).isAuto; val y = i.margin(end).isAuto
        if (x || y) { if (free <= 0) return 0; if (x) auto[start] = if (y) free / 2 else free; if (y) auto[end] = if (x) free - free / 2 else free; return if (x && y) free / 2 else if (x) free else 0 }
        val v = when (a.word) {
            "center" -> free / 2
            "end", "flex-end" -> free
            "right" -> if (inline && start == LEFT || !inline && false) free else 0
            "left" -> if (inline && start == RIGHT) free else 0
            "self-end" -> if ((if (inline != i.direction.isAcross(d)) i.direction.inlineStart else i.direction.blockStart) == start) free else 0
            "self-start" -> if ((if (inline != i.direction.isAcross(d)) i.direction.inlineStart else i.direction.blockStart) == start) 0 else free
            else -> 0
        }
        return if (v < 0 && a.isSafe) 0 else v
    }

    private fun tell(axis: GridAxis, t: Template): CssValue? {
        if (axis.isSubgrid) return null
        if (t === Template.NONE && axis.tracks.isEmpty()) return null
        val out = ArrayList<CssValue>()
        for (i in 0..axis.tracks.size) {
            val n = axis.lines.getOrNull(i - axis.leading)
            if (!n.isNullOrEmpty()) out.add(LineNames(n))
            if (i < axis.tracks.size) out.add(Dimension.px(axis.tracks[i].base.px))
        }
        return if (out.size == 1) out[0] else ListValue(out, ' ')
    }

    // ---- Boxes out of the flow ----

    private fun static(c: LayoutBox, size: Int) {
        fun edge(a: Alignment, inline: Boolean) = when (a.word) { "center" -> Seeker.Edge.CENTER; "end", "flex-end", "self-end" -> Seeker.Edge.END; "baseline" -> if (a.isLast) Seeker.Edge.END else Seeker.Edge.START; "right" -> if (inline && !d.isRtl) Seeker.Edge.END else Seeker.Edge.START; "left" -> if (inline && d.isRtl) Seeker.Edge.END else Seeker.Edge.START; else -> Seeker.Edge.START }
        val j = edge(c.style.justifySelf.let { if (it.word == "auto") st.justifyItems else it }, true); val a = edge(c.style.alignSelf.let { if (it.word == "auto") st.alignItems else it }, false)
        fun at(e: Seeker.Edge, n: Int) = when (e) { Seeker.Edge.START -> 0; Seeker.Edge.CENTER -> n / 2; Seeker.Edge.END -> n }
        found.add(Found(c, bp.inlineStart + at(j, contentInline), bp.blockStart + at(a, (size - bp.block).atLeastZero()), j, a))
    }
    /** An absolute child can name the lines of its area. */
    override suspend fun areaOf(child: LayoutBox, padding: Rect): Rect {
        if (child.parent !== box) return padding
        val css = child.css
        fun ends(axis: GridAxis, a: CssValue, b: CssValue, from: Int, to: Int): Pair<Int, Int> {
            val (sa, na, xa) = lineAt(a); val (sb, nb, xb) = lineAt(b)
            var x = if (a == Keyword.AUTO || sa) null else line(axis, na, xa, true); var y = if (b == Keyword.AUTO || sb) null else line(axis, nb, xb, false)
            if (x != null && y != null && x > y) { val t = x; x = y; y = t }
            if (x != null && y == null && sb) y = x + (nb ?: 1); if (y != null && x == null && sa) x = y - (na ?: 1)
            val n = axis.tracks.size
            fun at(l: Int?, isStart: Boolean): Int? { val i = (l ?: return null) + axis.leading; if (i < 0 || i > n || n == 0) return null; return if (isStart) (if (i < n) axis.tracks[i].place else axis.tracks[n - 1].end) else if (i > 0) axis.tracks[i - 1].end else axis.tracks[0].place }
            val p = at(x, true) ?: from; val q = at(y, false) ?: to
            return p to maxOf(p, q)
        }
        val w = padding.width + border.let { Sides.of(it, d) }.let { it.left + it.right }; val h = padding.height + border.let { Sides.of(it, d) }.let { it.top + it.bottom }
        val iw = d.inline(w, h); val bh = d.block(w, h)
        val (a, b) = ends(columns, css[P.GRID_COLUMN_START], css[P.GRID_COLUMN_END], border.inlineStart, iw - border.inlineEnd)
        val (p, q) = ends(rows, css[P.GRID_ROW_START], css[P.GRID_ROW_END], border.blockStart, bh - border.blockEnd)
        val rw = d.width(b - a, q - p); val rh = d.height(b - a, q - p)
        return Rect(d.x(a, p, rw, w), d.y(a, p, rh, h), rw, rh)
    }

    suspend fun contentSizes(): MinMax {
        columns.gap = gapOf(true); rows.gap = gapOf(false)
        explicit(columns, columnTemplate, INDEFINITE, INDEFINITE, null, 0)
        explicit(rows, rowTemplate, INDEFINITE, INDEFINITE, null, 0)
        placeItems()
        val asked = inlineContributions()
        val sizes = columns.tracks.map { it.size }
        TrackSizing.run(columns, asked, INDEFINITE, true, false, false)
        val min = columns.total()
        for (i in sizes.indices) columns.tracks[i].size = sizes[i]
        TrackSizing.run(columns, asked, INDEFINITE, false, true, false)
        return MinMax(min, maxOf(min, columns.total()))
    }
}
