package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.css.*

/** A flex box (CSS Flexible Box Layout 1), and with other names for the same things the old `-webkit-box`. */
internal class Flex(e: Engine, box: LayoutBox, s: Space) : Frame(e, box, s) {
    private val isOld = st.inner == Inner.OLD_BOX
    private val directionWord = box.css.word(P.FLEX_DIRECTION)
    private val isRow = if (isOld) box.css.word(P.WEBKIT_BOX_ORIENT).let { it != "vertical" && it != "block-axis" } else directionWord.startsWith("row")
    private val isReversed = if (isOld) box.css.word(P.WEBKIT_BOX_DIRECTION) == "reverse" else directionWord.endsWith("reverse")
    private val wrapWord = if (isOld) "nowrap" else box.css.word(P.FLEX_WRAP)
    private val wraps = wrapWord != "nowrap"
    private val isCrossReversed = wrapWord == "wrap-reverse"

    private val mainStart = if (isRow) (if (isReversed) d.inlineEnd else d.inlineStart) else if (isReversed) d.blockEnd else d.blockStart
    private val mainEnd = (mainStart + 2) % 4
    private val crossStart = if (isRow) (if (isCrossReversed) d.blockEnd else d.blockStart) else if (isCrossReversed) d.inlineEnd else d.inlineStart
    private val crossEnd = (crossStart + 2) % 4

    override val padsAround get() = true
    private var childBlock = INDEFINITE
    /** The space inside of the box on each axis, where it is known. */
    private var mainSpace = INDEFINITE
    private var crossSpace = INDEFINITE

    inner class Item(val box: LayoutBox) {
        val st = box.style
        val margins = st.margins(d, contentInline)
        val edges = (st.border + st.padding(contentInline)).seenFrom(st.direction, d)
        val marginMain = if (isRow) margins.inline else margins.block
        val marginCross = if (isRow) margins.block else margins.inline
        val edgeMain = if (isRow) edges.inline else edges.block
        val edgeCross = if (isRow) edges.block else edges.inline
        /** Whether the main axis is the one on which the text of the item runs. */
        val isMainInline = isRow != st.direction.isAcross(d)
        val isMainWidth = isRow != d.isVertical
        val mainLength get() = if (isMainWidth) st.width else st.height
        val crossLength get() = if (isMainWidth) st.height else st.width
        val minMain get() = if (isMainWidth) st.minWidth else st.minHeight
        val maxMain get() = if (isMainWidth) st.maxWidth else st.maxHeight
        val minCross get() = if (isMainWidth) st.minHeight else st.minWidth
        val maxCross get() = if (isMainWidth) st.maxHeight else st.maxWidth
        val align = alignment(this@Flex.st, st)
        val hasAutoCross = st.margin(crossStart).isAuto || st.margin(crossEnd).isAuto
        val stretches get() = align.word == "stretch" && !hasAutoCross && crossLength.let { it.isAuto || !isRow && it.hasPercent && it.of(contentInline) == null || isRow && it.of(childBlock) == null && it.hasPercent }
        val grow = if (isOld) box.css.number(P.WEBKIT_BOX_FLEX) else st.flexGrow
        val shrink = if (isOld) (if (grow > 0) grow else 0.0) else st.flexShrink
        var base = 0; var hypothetical = 0; var least = 0; var most = MAX_UNITS
        var main = 0; var cross = 0
        var isFrozen = false; var violation = 0
        var result: Result? = null
        var spot: Spot? = null
        var mainPlace = 0; var crossPlace = 0
        var autoMain = 0
        /** The width divided by the height, turned to main divided by cross, or 0. */
        val ratio: Double = (if (box.isReplaced && (st.aspectRatio == 0.0 || st.hasAutoRatio)) e.natural(box).ratio ?: st.aspectRatio else if (box.control != null && st.hasAutoRatio) 0.0 else st.aspectRatio).let { if (it == 0.0) 0.0 else if (isMainWidth) it else 1 / it }

        fun bound(l: Length, base: Int, edge: Int): Int? = l.of(base)?.let { if (st.isBorderBox) maxOf(it, edge) else it.atLeastZero() plusSafe edge }
        fun crossLimits(v: Int): Int = maxOf(minOf(v, bound(maxCross, crossBase, edgeCross) ?: MAX_UNITS), bound(minCross, crossBase, edgeCross) ?: 0, edgeCross)
        private val crossBase get() = if (isRow) childBlock else contentInline
        /** The size on the cross axis if it is known before the main axis is solved. */
        fun definiteCross(): Int? = bound(crossLength, crossBase, edgeCross)?.let { crossLimits(it) }
            ?: if (stretches && !wraps && crossSpace != INDEFINITE) crossLimits((crossSpace - marginCross).atLeastZero()) else null
        private val whole = st.isBorderBox && !st.hasAutoRatio && st.aspectRatio > 0
        fun mainFromCross(c: Int): Int = if (whole) maxOf((c * ratio).toInt(), edgeMain) else ((c - edgeCross).atLeastZero() * ratio).toInt() + edgeMain
        fun crossFromMain(m: Int): Int = if (whole) maxOf((m / ratio).toInt(), edgeCross) else ((m - edgeMain).atLeastZero() / ratio).toInt() + edgeCross

        /** The size of the content on the main axis, with the edges. */
        suspend fun content(smallest: Boolean): Int {
            if (isMainInline) return e.content(box).let { if (smallest) it.min else it.max } + edgeMain
            val r = e.layout(box, measure())
            return if (box.isReplaced || st.direction.isAcross(d) && !isMainInline && isRow) d.inline(r.fragment.width, r.fragment.height).let { if (isRow) it else d.block(r.fragment.width, r.fragment.height) } else r.contentBlock
        }
        private fun measure(): Space {
            val fixed = definiteCross()
            return if (isRow) Space(d, INDEFINITE, crossSpace, contentInline, childBlock, fixedBlock = fixed ?: INDEFINITE)
            else Space(d, contentInline, INDEFINITE, contentInline, childBlock, fixedInline = fixed ?: INDEFINITE)
        }
        /** What a word such as `min-content` or a length means on the main axis, or null when it means nothing yet. */
        suspend fun mainOf(l: Length): Int? = bound(l, mainSpace, edgeMain) ?: when (l) {
            Length.MinContent -> content(true)
            Length.MaxContent, Length.Content -> content(false)
            is Length.FitContent -> { val room = if (l.limit != null) l.limit.of(mainSpace) ?: INDEFINITE else if (mainSpace == INDEFINITE) INDEFINITE else (mainSpace - marginMain).atLeastZero(); if (isMainInline) MinMax(content(true), content(false)).fit(room) else content(false) }
            Length.Stretch -> if (mainSpace == INDEFINITE) null else maxOf(mainSpace - marginMain, edgeMain)
            is Length.CalcSize -> (if (l.basis.isAuto) content(false) else mainOf(l.basis))?.let { v -> e.calcSize(l, if (st.isBorderBox) v else v - edgeMain, mainSpace).let { x -> if (st.isBorderBox) x else x + edgeMain } }
            else -> null
        }

        suspend fun prepare() {
            most = if (maxMain === Length.MaxNone) MAX_UNITS else mainOf(maxMain) ?: MAX_UNITS
            val basis = if (isOld) Length.Auto else st.flexBasis
            val fromStyle = if (basis.isAuto) mainOf(mainLength) else null
            var b = if (basis.isAuto) fromStyle else if (basis === Length.Content) null else mainOf(basis)
            val cross = if (ratio > 0) definiteCross() else null
            if (b == null && cross != null) b = mainFromCross(cross)
            if (b == null && ratio > 0 && !isMainInline && !box.isReplaced) { val c = bound(crossLength, crossBase, edgeCross) ?: if (!isRow) crossNow() else null; if (c != null) b = maxOf(mainFromCross(c), 0) }
            base = b ?: if (box.isReplaced) replacedMain() else content(false)
            least = if (minMain.isAuto) {
                if (isOld || st.scrolls || st.overflowX == Overflow.CLIP && false) 0 else {
                    val own = if (minMainIsKnown) mainOf(mainLength) else null
                    var c = if (box.isReplaced) replacedMain() else if (box.control != null && isMainInline && mainLength.hasPercent) edgeMain else content(true)
                    if (cross != null && (box.isReplaced || true)) { if (box.isReplaced) c = minOf(c, mainFromCross(cross)); if (!box.isReplaced && ratio > 0) c = maxOf(c, 0) }
                    if (ratio > 0) {
                        bound(minCross, crossBase, edgeCross)?.takeIf { it > edgeCross }?.let { c = maxOf(c, mainFromCross(it)) }
                        bound(maxCross, crossBase, edgeCross)?.let { c = minOf(c, mainFromCross(it)) }
                    }
                    minOf(own ?: MAX_UNITS, c, most)
                }
            } else mainOf(minMain) ?: 0
            least = maxOf(least, edgeMain)
            base = maxOf(base, edgeMain)
            hypothetical = clamp(base)
        }
        private val minMainIsKnown get() = !mainLength.isAuto
        private suspend fun replacedMain(): Int {
            val f = e.layout(box, if (isRow) Space(d, INDEFINITE, crossSpace, contentInline, childBlock, fixedBlock = definiteCross() ?: INDEFINITE) else Space(d, contentInline, INDEFINITE, contentInline, childBlock, fixedInline = definiteCross() ?: INDEFINITE)).fragment
            return if (isRow) d.inline(f.width, f.height) else d.block(f.width, f.height)
        }
        /** The width of an item in a column when nothing stretches it. */
        suspend fun crossNow(): Int {
            if (isMainInline) return 0
            definiteCross()?.let { return it }
            val room = (contentInline - marginCross).atLeastZero()
            if (st.direction.isAcross(d)) return INDEFINITE
            return e.inlineSize(box, Space(d, contentInline, INDEFINITE, contentInline, childBlock, fixedBlock = if (main > 0 && ratio > 0) main else INDEFINITE), e.edges(box, contentInline)).let { minOf(it, maxOf(room, it)) }
        }
        fun clamp(v: Int) = maxOf(minOf(v, most), least, edgeMain)
    }

    private fun alignment(c: LayoutStyle, i: LayoutStyle): Alignment {
        if (isOld) return Alignment(when (val w = box.css.word(P.WEBKIT_BOX_ALIGN)) { "", "stretch" -> "stretch"; "start" -> "flex-start"; "end" -> "flex-end"; else -> w }, false)
        val own = i.alignSelf.let { if (it.word == "auto") c.alignItems else it }
        return if (own.word == "normal") Alignment("stretch", own.isSafe) else own
    }

    private class Line(val items: List<Item>) { var cross = 0; var place = 0; /** The longest way from the start and from the end of the line to a baseline. */ var fromStart = 0; var fromEnd = 0; /** The rest behind the baselines. */ var restStart = 0; var restEnd = 0 }

    private fun items(): List<LayoutBox> = box.children.filter { !it.style.isOutOfFlow }.let { l -> if (l.any { it.style.order != 0 } && !isOld) l.sortedBy { it.style.order } else if (isOld && l.any { it.css.number(P.WEBKIT_BOX_ORDINAL_GROUP, 1.0) != 1.0 }) l.sortedBy { it.css.number(P.WEBKIT_BOX_ORDINAL_GROUP, 1.0) } else l }

    suspend fun run(): Result {
        inlineSize = e.inlineSize(box, s, bp)
        val known = e.blockSize(box, s, bp, inlineSize, INDEFINITE).let { if (s.fixedBlock == INDEFINITE && st.blockSize(d).isAuto && !s.fillsBlock && e.ratio(box) == 0.0) INDEFINITE else it }
        val inner = if (known == INDEFINITE) INDEFINITE else (known - bp.block).atLeastZero()
        childBlock = if (s.fixedBlock != INDEFINITE && !s.isFixedBlockDefinite) INDEFINITE else inner
        mainSpace = if (isRow) contentInline else childBlock
        crossSpace = if (isRow) inner else contentInline
        val gapMain = if (isOld) 0 else st.gap(if (isRow) P.COLUMN_GAP else P.ROW_GAP, if (isRow) contentInline else childBlock)
        val gapCross = if (isOld) 0 else st.gap(if (isRow) P.ROW_GAP else P.COLUMN_GAP, if (isRow) childBlock else contentInline)

        val all = items().map { Item(it) }
        for (i in all) i.prepare()

        // The limit where lines wrap.
        val limit = if (mainSpace != INDEFINITE) mainSpace else if (!isRow && inner != INDEFINITE) inner else e.blockOf(box, st.maxBlock(d), s, bp)?.let { (it - bp.block).atLeastZero() } ?: INDEFINITE
        val lines = ArrayList<Line>()
        if (!wraps || limit == INDEFINITE) { if (all.isNotEmpty()) lines.add(Line(all)) }
        else {
            var line = ArrayList<Item>(); var used = 0
            for (i in all) {
                val size = i.hypothetical + i.marginMain
                if (line.isNotEmpty() && used + gapMain + size > limit) { lines.add(Line(line)); line = ArrayList(); used = 0 }
                used += size + if (line.isEmpty()) 0 else gapMain
                line.add(i)
            }
            if (line.isNotEmpty()) lines.add(Line(line))
        }

        // The main size of the box itself.
        val mainInner: Int = if (isRow) contentInline else if (inner != INDEFINITE) inner else {
            val content = lines.maxOfOrNull { l -> l.items.sumOf { it.hypothetical + it.marginMain } + gapMain * (l.items.size - 1) } ?: 0
            (e.blockSize(box, s, bp, inlineSize, content.atLeastZero() + bp.block) - bp.block).atLeastZero()
        }
        for (l in lines) solve(l, mainInner, gapMain)

        // Cross sizes.
        for (l in lines) for (i in l.items) {
            i.result = e.layout(i.box, itemSpace(i, INDEFINITE, mainInner))
            i.cross = i.result!!.fragment.let { if (isRow) d.block(it.width, it.height) else d.inline(it.width, it.height) }
        }
        for (l in lines) {
            var plain = 0
            var a = 0; var b = 0; var c = 0; var g = 0
            for (i in l.items) {
                if (i.align.word == "baseline" && !i.hasAutoCross) {
                    val at = spot(i.result!!.fragment, i.margins, isRow, i.align.isLast).also { i.spot = it }
                    val rest = i.cross + i.marginCross - at.at
                    if (at.side == crossStart) { a = maxOf(a, at.at); b = maxOf(b, rest) } else { c = maxOf(c, at.at); g = maxOf(g, rest) }
                } else plain = maxOf(plain, i.cross + i.marginCross)
            }
            l.fromStart = a; l.fromEnd = c; l.restStart = b; l.restEnd = g
            l.cross = maxOf(plain, a + b, c + g)
        }
        if (!wraps && crossSpace != INDEFINITE && lines.isNotEmpty()) lines[0].cross = crossSpace
        else if (!wraps && isRow && lines.isNotEmpty()) lines[0].cross = (e.clampBlock(box, s, bp, lines[0].cross + bp.block, lines[0].cross + bp.block) - bp.block).atLeastZero()
        val linesSize = lines.sumOf { it.cross } + gapCross * (lines.size - 1).atLeastZero()
        val crossInner = if (!isRow) contentInline else if (inner != INDEFINITE) inner else (e.blockSize(box, s, bp, inlineSize, linesSize + bp.block) - bp.block).atLeastZero()
        placeLines(lines, crossInner, linesSize, gapCross)

        for (l in lines) {
            placeMain(l, mainInner, gapMain)
            for (i in l.items) {
                if (i.stretches) {
                    val c = i.crossLimits((l.cross - i.marginCross).atLeastZero())
                    if (c != i.cross || !isRow) { i.result = e.layout(i.box, itemSpace(i, c, mainInner)); i.cross = c }
                    else if (isRow && i.box.style.inner != Inner.TABLE) { i.result = e.layout(i.box, itemSpace(i, c, mainInner)) }
                }
                placeCross(l, i)
            }
        }

        // From the start and the end of the axes to places in the box.
        val blockInner = if (isRow) crossInner else mainInner
        val ordered = all
        for (i in ordered) {
            val mainAt = if (isReversed) mainInner - i.mainPlace - i.main else i.mainPlace
            val crossAt = if (isCrossReversed) crossInner - i.crossPlace - i.cross else i.crossPlace
            val inline = bp.inlineStart + if (isRow) mainAt else crossAt
            val block = bp.blockStart + if (isRow) crossAt else mainAt
            placed.add(Placed(i.result!!.fragment, inline, block, moves = i.box))
        }
        baselines(lines, blockInner)
        for (c in box.children) if (c.style.isOutOfFlow) static(c, mainInner, crossInner)
        val size = blockInner + bp.block
        val f = commit(size)
        val content = (if (isRow) linesSize else lines.maxOfOrNull { l -> l.items.sumOf { it.main + it.marginMain } + gapMain * (l.items.size - 1) } ?: 0) + bp.block
        return Result(f, if (s.floats != null) s.flowBlock + s.margin.sum else 0, contentBlock = content)
    }

    private fun itemSpace(i: Item, cross: Int, mainInner: Int): Space {
        // Percentages inside count from a size on the main axis only when the box knows its own.
        val isDefinite = isRow || childBlock != INDEFINITE || i.mainLength is Length.Fixed && i.grow == 0.0 && i.shrink == 0.0
        return if (isRow) Space(d, contentInline, crossSpace, contentInline, childBlock, fixedInline = i.main, fixedBlock = cross)
        else Space(d, contentInline, if (childBlock != INDEFINITE) childBlock else INDEFINITE, contentInline, childBlock, fixedInline = if (cross != INDEFINITE) cross else if (i.stretches && !wraps) i.crossLimits((contentInline - i.marginCross).atLeastZero()) else INDEFINITE,
            fixedBlock = i.main, isFixedBlockDefinite = isDefinite)
    }

    /** Gives the free space to the items of a line, or takes it from them (9.7). */
    private fun solve(l: Line, space: Int, gap: Int) {
        val gaps = gap * (l.items.size - 1)
        val grows = l.items.sumOf { it.hypothetical + it.marginMain } + gaps < space
        for (i in l.items) {
            i.isFrozen = (if (grows) i.grow else i.shrink) == 0.0 || (if (grows) i.base > i.hypothetical else i.base < i.hypothetical)
            i.main = if (i.isFrozen) i.hypothetical else i.base
        }
        fun free() = space - gaps - l.items.sumOf { (if (it.isFrozen) it.main else it.base) + it.marginMain }
        val initial = free()
        while (l.items.any { !it.isFrozen }) {
            var rest = free()
            val open = l.items.filter { !it.isFrozen }
            val factors = open.sumOf { if (grows) it.grow else it.shrink }
            if (factors < 1) { val v = initial * factors; if (kotlin.math.abs(v) < kotlin.math.abs(rest.toDouble())) rest = v.toInt() }
            if (rest != 0) {
                if (grows) { var sum = 0.0; var given = 0; for (i in open) { sum += i.grow; val until = (rest * (sum / factors.let { if (it == 0.0) 1.0 else it })).toInt(); i.main = i.base + (rest * (i.grow / factors)).toInt(); given = until } }
                else {
                    val scaled = open.sumOf { it.shrink * (it.base - it.edgeMain) }
                    for (i in open) i.main = if (scaled > 0) i.base + (rest * (i.shrink * (i.base - i.edgeMain) / scaled)).toInt() else i.base
                }
            } else for (i in open) i.main = i.base
            var total = 0
            for (i in open) { val v = i.clamp(i.main); i.violation = v - i.main; total += i.violation; i.main = v }
            for (i in open) if (total == 0 || total > 0 && i.violation > 0 || total < 0 && i.violation < 0) i.isFrozen = true
        }
        // What rounding left over goes to the first ones, one part of a pixel each.
        if (grows) { var rest = space - gaps - l.items.sumOf { it.main + it.marginMain }; val open = l.items.filter { it.grow > 0 && it.main < it.most }; if (rest > 0 && rest < open.size + 1 && open.sumOf { it.grow } >= 1) for (i in open) { if (rest <= 0) break; i.main++; rest-- } }
    }

    private fun placeMain(l: Line, space: Int, gap: Int) {
        var free = space - l.items.sumOf { it.main + it.marginMain } - gap * (l.items.size - 1)
        val autos = l.items.sumOf { i -> (if (i.st.margin(mainStart).isAuto) 1 else 0) + (if (i.st.margin(mainEnd).isAuto) 1 else 0) }
        var before = 0; var between = 0
        val each = if (autos > 0 && free > 0) (free / autos).also { free = 0 } else 0
        val n = l.items.size
        if (autos == 0 || each == 0) {
            val j = if (isOld) when (box.css.word(P.WEBKIT_BOX_PACK)) { "center" -> "center"; "end" -> "flex-end"; "justify" -> "space-between"; else -> "flex-start" } else justifyWord(st.justifyContent)
            val isSafe = st.justifyContent.isSafe && !isOld
            when (j) {
                "center" -> before = if (free < 0 && isSafe) 0 else free / 2
                "flex-end" -> before = if (free < 0 && isSafe) 0 else free
                "space-between" -> if (free > 0 && n > 1) between = free / (n - 1)
                "space-around" -> if (free > 0) { between = free / n; before = between / 2 }
                "space-evenly" -> if (free > 0) { between = free / (n + 1); before = between }
            }
        }
        var x = before
        for (i in l.items) {
            val m = IntArray(4)
            if (i.st.margin(mainStart).isAuto) { x += each; m[mainStart] = each }
            x += marginOf(i, mainStart)
            i.mainPlace = x
            x += i.main + marginOf(i, mainEnd)
            if (i.st.margin(mainEnd).isAuto) { x += each; m[mainEnd] = each }
            x += gap + between
            if (each > 0) i.autoMain = each
        }
    }
    private fun marginOf(i: Item, side: Int) = i.margins.physical(d, side)
    /** The words for the start and the end of the box, in terms of the flex direction. */
    private fun justifyWord(a: Alignment): String = when (a.word) {
        "normal", "stretch", "flex-start" -> "flex-start"
        "start" -> if (isReversed) "flex-end" else "flex-start"
        "end" -> if (isReversed) "flex-start" else "flex-end"
        "left", "right" -> if (!isRow) (if (isReversed) "flex-end" else "flex-start") else { val side = if (a.word == "left") LEFT else RIGHT; if (mainStart == side) "flex-start" else if (mainEnd == side) "flex-end" else if (isReversed) "flex-end" else "flex-start" }
        else -> a.word
    }

    private fun placeLines(lines: List<Line>, space: Int, used: Int, gap: Int) {
        if (lines.isEmpty()) return
        val free = space - used
        val n = lines.size
        var before = 0; var between = 0
        if (wraps) {
            val a = st.alignContent
            when (a.word) {
                "normal", "stretch" -> if (free > 0) { val each = free / n; for (l in lines) l.cross += each; lines.last().cross += free - each * n }
                "center" -> before = if (free < 0 && a.isSafe) 0 else free / 2
                "flex-end" -> before = if (free < 0 && a.isSafe) 0 else free
                "end" -> before = if (isCrossReversed || free < 0 && a.isSafe) 0 else free
                "start" -> before = if (isCrossReversed) free else 0
                "space-between" -> if (free > 0 && n > 1) between = free / (n - 1)
                "space-around" -> if (free > 0) { between = free / n; before = between / 2 }
                "space-evenly" -> if (free > 0) { between = free / (n + 1); before = between }
            }
        }
        var y = before
        for (l in lines) { l.place = y; y += l.cross + gap + between }
    }

    private fun placeCross(l: Line, i: Item) {
        val ms = marginOf(i, crossStart); val me = marginOf(i, crossEnd)
        val free = l.cross - i.cross - i.marginCross
        val autoStart = i.st.margin(crossStart).isAuto; val autoEnd = i.st.margin(crossEnd).isAuto
        var at = ms
        if (autoStart || autoEnd) { if (free > 0) at += if (autoStart && autoEnd) free / 2 else if (autoStart) free else 0 }
        else {
            var word = i.align.word
            if (word == "self-start" || word == "self-end") { val o = i.st.direction; val start = if (crossStart == LEFT || crossStart == RIGHT) (if (o.isVertical) o.blockStart else o.inlineStart) else if (o.isVertical) o.inlineStart else o.blockStart; word = if ((start == crossStart) == (word == "self-start")) "flex-start" else "flex-end" }
            if (word == "start") word = if (isCrossReversed) "flex-end" else "flex-start" else if (word == "end") word = if (isCrossReversed) "flex-start" else "flex-end"
            at += when (word) {
                "center" -> if (free < 0 && i.align.isSafe) 0 else free / 2
                "flex-end" -> if (free < 0 && i.align.isSafe) 0 else free
                "baseline" -> i.spot!!.let { val rest = i.cross + i.marginCross - it.at
                    // With `wrap-reverse` the group stands at the other side of the line.
                    if (it.side == crossStart) (if (isCrossReversed) free - (l.restStart - rest) else l.fromStart - it.at) else if (isCrossReversed) l.restEnd - rest else free - (l.fromEnd - it.at) }
                else -> 0
            }
        }
        i.crossPlace = l.place + at
        if (i.autoMain > 0 || (autoStart || autoEnd) && free > 0) {
            val m = IntArray(4)
            if (i.st.margin(mainStart).isAuto) m[mainStart] = i.autoMain
            if (i.st.margin(mainEnd).isAuto) m[mainEnd] = i.autoMain
            if (free > 0) { if (autoStart) m[crossStart] = if (autoEnd) free / 2 else free; if (autoEnd) m[crossEnd] = if (autoStart) free / 2 else free }
            i.result!!.fragment.autoMargins = m
        }
    }

    private fun baselines(lines: List<Line>, blockInner: Int) {
        if (lines.isEmpty()) return
        fun of(l: Line, last: Boolean): Int {
            val i = l.items.firstOrNull { isRow && it.align.word == "baseline" && it.align.isLast == last } ?: if (last) l.items.last().let { x -> if (isRow) l.items.first() else x } else l.items.first()
            val f = i.result!!.fragment
            val p = placed.first { it.fragment === f }
            val own = if (i.st.direction.isAcross(d)) INDEFINITE else if (last) f.lastBaseline else f.firstBaseline
            return p.block + if (own == INDEFINITE) d.block(f.width, f.height) else own
        }
        firstBaseline = of(if (isCrossReversed) lines.last() else lines.first(), false)
        lastBaseline = of(if (isCrossReversed) lines.first() else lines.last(), true)
    }

    /** The place of a box out of the flow: as if it were the only item. */
    private fun static(c: LayoutBox, main: Int, cross: Int) {
        val j = if (isOld) "flex-start" else justifyWord(st.justifyContent)
        val mainEdge = when (j) { "center", "space-around", "space-evenly" -> Seeker.Edge.CENTER; "flex-end" -> Seeker.Edge.END; else -> Seeker.Edge.START }
        val how = alignment(st, c.style)
        // Without other items there is no common baseline, and each stands at the side where its own line starts or ends.
        var a = if (how.word == "baseline") (if (how.isLast) "end" else "start") else how.word
        if (a == "self-start" || a == "self-end") {
            val o = c.style.direction; val along = crossStart == LEFT || crossStart == RIGHT
            val own = if (along == o.isVertical) o.blockStart else o.inlineStart
            a = if ((own == crossStart) == (a == "self-start")) "flex-start" else "flex-end"
        }
        val crossEdge = when (a) { "center" -> Seeker.Edge.CENTER; "flex-end" -> Seeker.Edge.END; "end", "self-end" -> if (isCrossReversed) Seeker.Edge.START else Seeker.Edge.END; "start", "self-start" -> if (isCrossReversed) Seeker.Edge.END else Seeker.Edge.START; else -> Seeker.Edge.START }
        fun flip(e: Seeker.Edge, turned: Boolean) = if (!turned || e == Seeker.Edge.CENTER) e else if (e == Seeker.Edge.START) Seeker.Edge.END else Seeker.Edge.START
        fun at(e: Seeker.Edge, size: Int) = when (e) { Seeker.Edge.START -> 0; Seeker.Edge.CENTER -> size / 2; Seeker.Edge.END -> size }
        val m = flip(mainEdge, isReversed); val x = flip(crossEdge, isCrossReversed)
        found.add(if (isRow) Found(c, bp.inlineStart + at(m, main), bp.blockStart + at(x, cross), m, x) else Found(c, bp.inlineStart + at(x, cross), bp.blockStart + at(m, main), x, m))
    }

    suspend fun contentSizes(): MinMax {
        var min = 0; var max = 0
        var n = 0
        val gap = if (isOld) 0 else st.gap(P.COLUMN_GAP, 0)
        for (c in box.children) {
            if (c.style.isOutOfFlow) continue
            val m = e.outerSizes(c, d)
            n++
            if (isRow) { max = max plusSafe m.max; min = if (wraps) maxOf(min, m.min) else min plusSafe m.min } else { min = maxOf(min, m.min); max = maxOf(max, m.max) }
        }
        if (isRow && n > 1) { max += gap * (n - 1); if (!wraps) min += gap * (n - 1) }
        return MinMax(min, maxOf(min, max))
    }
}
