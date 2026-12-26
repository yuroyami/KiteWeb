package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.css.*
import kotlin.math.floor

/** The size of a track as a style gives it: the least, the most, and the share of what is left. */
internal class TrackSize(val min: Length, val max: Length, val fr: Double, val limit: Length? = null) {
    val isFlexible get() = fr >= 0
    fun hasPercent() = min.hasPercent || max.hasPercent || limit?.hasPercent == true
    /** The size as it is without a base for percentages, where they mean `auto`. */
    fun withoutPercent() = if (!hasPercent()) this else TrackSize(if (min.hasPercent) Length.Auto else min, if (max.hasPercent) Length.Auto else max, fr, if (limit?.hasPercent == true) null else limit)
    companion object {
        val AUTO = TrackSize(Length.Auto, Length.Auto, -1.0)
        fun of(v: CssValue): TrackSize {
            if (v is Dimension && v.unit == "fr") return TrackSize(Length.Auto, Length.Auto, v.value)
            if (v is FunctionValue && v.name == "minmax") {
                val a = v.argument!!.commaItems
                val m = a[1]
                return TrackSize(if (a[0] is Dimension && (a[0] as Dimension).unit == "fr") Length.Auto else Length.of(a[0]), if (m is Dimension && m.unit == "fr") Length.Auto else Length.of(m), if (m is Dimension && m.unit == "fr") m.value else -1.0)
            }
            if (v is FunctionValue && v.name == "fit-content") return TrackSize(Length.Auto, Length.MaxContent, -1.0, Length.of(v.argument!!))
            val l = Length.of(v)
            return if (l.isAuto) AUTO else TrackSize(l, l, -1.0)
        }
    }
}

/** A track while the grid finds its size. */
internal class Track(var size: TrackSize) {
    var base = 0; var limit = 0; var isInfinite = false
    var canGrowInfinitely = false
    var planned = 0; var isCollapsed = false
    var place = 0
    val end get() = place + base
    // The growth in one round, before it is made.
    var share = 0; var isFull = false
}

/** What `grid-template-columns` or `-rows` says. */
internal class Template(val isSubgrid: Boolean, val before: List<TrackSize>, /** The tracks of an automatic `repeat()`. */ val repeated: List<TrackSize>, val after: List<TrackSize>, val isFit: Boolean,
                        val names: List<List<String>>, val repeatedNames: List<List<String>>, val namesAfter: List<List<String>>, /** Names of a subgrid, which can repeat too. */ val subRepeat: Int = -1) {
    companion object {
        val NONE = Template(false, emptyList(), emptyList(), emptyList(), false, listOf(emptyList()), emptyList(), emptyList())
        fun of(v: CssValue): Template {
            if (v == Keyword.NONE) return NONE
            val items = v.spaceItems
            if (items[0].isKeyword("subgrid")) {
                val names = ArrayList<List<String>>(); var repeat: List<List<String>> = emptyList(); val after = ArrayList<List<String>>(); var filled = false
                for (x in items.drop(1)) if (x is LineNames) (if (filled) after else names).add(x.names) else if (x is FunctionValue && x.name == "repeat") {
                    val a = x.argument!!.commaItems; val n = a[1].spaceItems.filterIsInstance<LineNames>().map { it.names }
                    val count = (a[0] as? NumberValue)?.value?.toInt()
                    if (count == null) { repeat = n; filled = true } else repeat(count.coerceIn(0, 10000)) { (if (filled) after else names).addAll(n) }
                }
                return Template(true, emptyList(), emptyList(), emptyList(), false, names, repeat, after)
            }
            val before = ArrayList<TrackSize>(); var repeated: List<TrackSize> = emptyList(); val after = ArrayList<TrackSize>(); var isFit = false
            // names[i] stands before track i, and the last ones after the last track.
            val names = arrayListOf<ArrayList<String>>(ArrayList()); val repeatedNames = ArrayList<ArrayList<String>>(); val namesAfter = ArrayList<ArrayList<String>>()
            var inAfter = false
            fun tracks() = if (inAfter) after else before
            fun lines() = if (inAfter) namesAfter else names
            for (x in items) when {
                x is LineNames -> lines().last().addAll(x.names)
                x is FunctionValue && x.name == "repeat" -> {
                    val a = x.argument!!.commaItems
                    val count = (a[0] as? NumberValue)?.value?.toInt()
                    if (count != null) repeat(count.coerceIn(0, 10000)) { for (y in a[1].spaceItems) if (y is LineNames) lines().last().addAll(y.names) else { tracks().add(TrackSize.of(y)); lines().add(ArrayList()) } }
                    else {
                        isFit = a[0].isKeyword("auto-fit")
                        val r = ArrayList<TrackSize>(); repeatedNames.add(ArrayList())
                        for (y in a[1].spaceItems) if (y is LineNames) repeatedNames.last().addAll(y.names) else { r.add(TrackSize.of(y)); repeatedNames.add(ArrayList()) }
                        repeated = r; inAfter = true; namesAfter.add(ArrayList())
                    }
                }
                else -> { tracks().add(TrackSize.of(x)); lines().add(ArrayList()) }
            }
            return Template(false, before, repeated, after, isFit, names, repeatedNames, namesAfter)
        }
    }
}

/** One axis of a grid: its tracks and the names of its lines. */
internal class GridAxis(val isInline: Boolean) {
    val tracks = ArrayList<Track>()
    /** Names of the explicit lines. */
    var lines: List<List<String>> = listOf(emptyList())
    var explicit = 0
    /** How many tracks stand before the first explicit line. */
    var leading = 0
    var isSubgrid = false
    var gap = 0
    var collapsed: Set<Int> = emptySet()
    /** All places are known: this axis takes the tracks of the grid around it. */
    var isFixed = false

    fun span(from: Int, to: Int): Int { if (to <= from) return 0; return tracks[to - 1].end - tracks[from].place }

    /** Puts the tracks after each other from [start], [between] more apart. Collapsed tracks have no gap. */
    fun place(start: Int, between: Int = 0) {
        var x = start
        var last = -1
        for (i in tracks.indices) {
            val t = tracks[i]
            if (t.isCollapsed) { t.place = x; continue }
            if (last >= 0) x += gap + between
            t.place = x; x += t.base; last = i
        }
        // A collapsed track stands where the one before it ends.
        var end = start
        for (t in tracks) if (t.isCollapsed) t.place = end else end = t.end
    }
    val visible get() = tracks.count { !it.isCollapsed }
    fun total() = tracks.sumOf { it.base } + gap * (visible - 1).atLeastZero()
}

/** What an item asks of the tracks that it covers. */
internal class Contribution(val from: Int, val to: Int, /** By min-content, max-content and the automatic minimum. */ val min: Int, val max: Int, val least: Int) { val span get() = to - from }

/** The sizes of tracks (CSS Grid 2, 12). */
internal object TrackSizing {
    private fun floorSplit(total: Int, weights: List<Double>, sum: Double): IntArray {
        var left = 0.0
        return IntArray(weights.size) { val v = total * weights[it] / sum + left; val f = floor(v + 1e-6).toInt(); left = v - f; f }
    }

    /** @param space the size of the axis, or [INDEFINITE]. [isMin] is set when the grid looks for its smallest size, [isMax] for the best one. */
    fun run(axis: GridAxis, items: List<Contribution>, space: Int, isMin: Boolean, isMax: Boolean, stretches: Boolean, least: Int = 0, most: Int = MAX_UNITS) {
        val tracks = axis.tracks
        for (t in tracks) {
            if (t.isCollapsed) { t.base = 0; t.limit = 0; t.isInfinite = false; continue }
            val z = if (space == INDEFINITE) t.size.withoutPercent() else t.size
            t.size = z
            t.base = z.min.of(space)?.atLeastZero() ?: 0
            val m = if (z.isFlexible) null else z.max.of(space)?.atLeastZero()
            t.isInfinite = m == null
            t.limit = if (m == null) MAX_UNITS else maxOf(m, t.base)
            t.canGrowInfinitely = false
        }
        // Items by how many tracks they cover, those over flexible tracks last.
        val spans = items.filter { i -> i.to > i.from }.sortedBy { it.span }
        val plain = spans.filter { i -> (i.from until i.to).none { tracks[it].size.isFlexible } }
        var k = 0
        while (k < plain.size) { var u = k; while (u < plain.size && plain[u].span == plain[k].span) u++; step(axis, plain.subList(k, u), space, false, isMin, isMax); k = u }
        val flexible = spans.filter { i -> (i.from until i.to).any { tracks[it].size.isFlexible } }
        if (flexible.isNotEmpty()) step(axis, flexible, space, true, isMin, isMax)
        for (t in tracks) if (t.isInfinite) { t.limit = t.base; t.isInfinite = false } else if (t.limit < t.base) t.limit = t.base

        // Maximize.
        val used = axis.total()
        val free = if (isMin) 0 else if (space == INDEFINITE) MAX_UNITS else space - used
        if (isMax || free == MAX_UNITS) { for (t in tracks) t.base = t.limit } else if (free > 0) even(tracks, free) { it.limit - it.base }
        if (!isMax && !isMin && space == INDEFINITE && most != MAX_UNITS && axis.total() > most) {
            // The size stops at the `max-width` or `max-height` of the grid.
            for (t in tracks) t.base = 0
            return run(axis, items, most, false, false, stretches)
        }

        flex(axis, items, space, isMin, isMax, least, most)

        if (stretches && !isMin && !isMax) {
            val room = if (space != INDEFINITE) space - axis.total() else if (least > 0) least - axis.total() else 0
            val auto = tracks.filter { !it.isCollapsed && it.size.max.isAuto && !it.size.isFlexible }
            if (room > 0 && auto.isNotEmpty()) { val v = floorSplit(room, auto.map { 1.0 }, auto.size.toDouble()); for (i in auto.indices) auto[i].base += v[i] }
        }
    }

    /** Gives [free] to all in equal parts, as far as each may grow. */
    private fun even(all: List<Track>, free: Int, room: (Track) -> Int) {
        var left = free
        var open = all.filter { room(it) > 0 }
        while (left > 0 && open.isNotEmpty()) {
            val each = left / open.size
            if (each == 0) { for (t in open) { if (left == 0) break; t.base++; left-- }; break }
            for (t in open) { val v = minOf(each, room(t)); t.base += v; left -= v }
            open = open.filter { room(it) > 0 }
        }
    }

    private fun flex(axis: GridAxis, items: List<Contribution>, space: Int, isMin: Boolean, isMax: Boolean, least: Int, most: Int) {
        val tracks = axis.tracks
        val open = tracks.filter { it.size.isFlexible && !it.isCollapsed }
        if (open.isEmpty() || isMin) return
        fun fraction(from: Int, to: Int, room: Int): Double {
            val inside = (from until to).map { tracks[it] }.filter { !it.isCollapsed }
            val fixed = HashSet<Track>()
            while (true) {
                val flexing = inside.filter { it.size.isFlexible && it !in fixed }
                val left = room - inside.filter { it !in flexing }.sumOf { it.base } - axis.gap * (inside.size - 1)
                val sum = maxOf(1.0, flexing.sumOf { it.size.fr })
                val f = left / sum
                val small = flexing.filter { f * it.size.fr < it.base }
                if (small.isEmpty()) return maxOf(f, 0.0)
                fixed.addAll(small)
            }
        }
        val f: Double
        if (space != INDEFINITE) { if (space <= axis.total() && false) return; f = fraction(0, tracks.size, space) }
        else {
            var v = 0.0
            for (t in open) v = maxOf(v, t.base / maxOf(1.0, t.size.fr))
            for (i in items) if ((i.from until i.to).any { tracks[it].size.isFlexible && !tracks[it].isCollapsed }) v = maxOf(v, fraction(i.from, i.to, i.max))
            // The grid may not end up smaller or larger than its limits.
            fun total(x: Double) = tracks.sumOf { t -> if (t.size.isFlexible && !t.isCollapsed) maxOf(t.base, (x * t.size.fr).toInt()) else t.base } + axis.gap * (axis.visible - 1).atLeastZero()
            if (!isMax) { val n = total(v); if (n < least) v = fraction(0, tracks.size, least) else if (n > most) v = fraction(0, tracks.size, most) }
            f = v
        }
        var left = 0.0
        for (t in open) { val v = f * t.size.fr + left; val w = floor(v + 1e-6).toInt(); if (w > t.base) { left = v - w; t.base = w; t.limit = maxOf(t.limit, w) } }
    }

    private enum class Phase { LEAST, MIN, MAX_BASE, LIMIT_MIN, LIMIT_MAX }

    private fun step(axis: GridAxis, items: List<Contribution>, space: Int, overFlexible: Boolean, isMin: Boolean, isMax: Boolean) {
        val tracks = axis.tracks
        fun isIntrinsicMin(t: Track) = t.size.min.let { it.isAuto || it.isIntrinsic } || t.size.isFlexible && t.size.min.isAuto
        for (phase in Phase.entries) {
            if (overFlexible && phase >= Phase.LIMIT_MIN) break
            for (t in tracks) t.planned = 0
            var any = false
            for (i in items) {
                val covered = ArrayList<Track>(i.span)
                for (k in i.from until i.to) if (!tracks[k].isCollapsed) covered.add(tracks[k])
                if (covered.isEmpty()) continue
                val affected = covered.filter { t ->
                    (!overFlexible || t.size.isFlexible) && when (phase) {
                        Phase.LEAST -> isIntrinsicMin(t)
                        Phase.MIN -> t.size.min === Length.MinContent || t.size.min === Length.MaxContent || isMin && t.size.min.isAuto
                        Phase.MAX_BASE -> t.size.min === Length.MaxContent || isMax && t.size.min.isAuto
                        Phase.LIMIT_MIN -> t.size.max.let { it.isAuto || it.isIntrinsic } && !t.size.isFlexible
                        Phase.LIMIT_MAX -> (t.size.max.isAuto || t.size.max === Length.MaxContent) && !t.size.isFlexible
                    }
                }
                if (affected.isEmpty()) continue
                val isLimit = phase >= Phase.LIMIT_MIN
                val want = when (phase) {
                    Phase.LEAST -> i.least
                    Phase.MIN -> i.min
                    Phase.MAX_BASE -> i.max
                    Phase.LIMIT_MIN -> i.min
                    Phase.LIMIT_MAX -> i.max
                }
                var extra = want - axis.gap * (covered.size - 1) - covered.sumOf { t -> if (!isLimit) t.base else if (t.isInfinite) t.base else t.limit }
                if (extra <= 0 && !(isLimit && affected.any { it.isInfinite })) continue
                extra = extra.atLeastZero()
                any = true
                for (t in affected) { t.share = 0; t.isFull = false }
                // Up to the limits first.
                fun room(t: Track): Int = if (!isLimit) { val l = fitLimit(t, space); if (t.isInfinite && l == MAX_UNITS) MAX_UNITS else (minOf(if (t.isInfinite) MAX_UNITS else t.limit, l) - t.base).atLeastZero() }
                    else if (t.isInfinite || t.canGrowInfinitely) fitLimit(t, space).let { if (it == MAX_UNITS) MAX_UNITS else (it - (if (t.isInfinite) t.base else t.limit)).atLeastZero() } else 0
                extra = spread(affected, extra, overFlexible, ::room)
                if (extra > 0) {
                    val beyond = if (!isLimit) affected.filter { t -> when (phase) { Phase.LEAST, Phase.MIN -> t.size.max.let { it.isAuto || it.isIntrinsic } || t.size.isFlexible; else -> t.size.max === Length.MaxContent || t.size.max.isAuto || t.size.limit != null } }.ifEmpty { affected } else affected.filter { it.size.max.let { m -> m.isAuto || m.isIntrinsic } }.ifEmpty { affected }
                    spread(beyond, extra, overFlexible) { t -> val l = if (isLimit) fitLimit(t, space) else MAX_UNITS; if (l == MAX_UNITS) l else maxOf(t.share, l - (if (t.isInfinite) t.base else t.limit)) }
                }
                for (t in affected) t.planned = maxOf(t.planned, t.share)
                if (isLimit) for (t in affected) if (t.isInfinite) t.isFull = true
            }
            if (!any && phase != Phase.LIMIT_MIN) { if (phase == Phase.LIMIT_MAX) for (t in tracks) t.canGrowInfinitely = false; continue }
            if (phase < Phase.LIMIT_MIN) { for (t in tracks) { t.base += t.planned; if (!t.isInfinite && t.limit < t.base) t.limit = t.base } }
            else {
                for (t in tracks) {
                    val isTouched = items.any { i -> true && t in tracks.subList(i.from, i.to) }
                    if (!isTouched || t.isCollapsed) continue
                    val applies = if (phase == Phase.LIMIT_MIN) t.size.max.let { it.isAuto || it.isIntrinsic } && !t.size.isFlexible else (t.size.max.isAuto || t.size.max === Length.MaxContent) && !t.size.isFlexible
                    if (!applies) continue
                    if (t.isInfinite) { t.limit = t.base + t.planned; t.isInfinite = false; if (phase == Phase.LIMIT_MIN) t.canGrowInfinitely = true } else t.limit += t.planned
                    if (t.limit < t.base) t.limit = t.base
                }
                if (phase == Phase.LIMIT_MAX) for (t in tracks) t.canGrowInfinitely = false
            }
        }
    }
    private fun fitLimit(t: Track, space: Int): Int = t.size.limit?.of(space)?.let { maxOf(it, t.base) } ?: MAX_UNITS

    /** Gives [extra] to [who] in equal parts, or by the share of flexible tracks, up to [room] each. What is left comes back. */
    private fun spread(who: List<Track>, extra: Int, byShare: Boolean, room: (Track) -> Int): Int {
        var left = extra
        if (byShare) {
            val sum = who.sumOf { it.size.fr }
            if (sum > 0) { val v = floorSplit(left, who.map { it.size.fr }, sum); var given = 0; for (i in who.indices) { val r = minOf(v[i], room(who[i])); who[i].share += r; given += r }; return left - given }
        }
        // The tracks with the least room first, so that each round gives as much as it can.
        val order = who.sortedBy { room(it).toLong() - it.share }
        for (k in order.indices) {
            val t = order[k]
            val each = left / (order.size - k)
            val r = room(t)
            val v = if (r == MAX_UNITS) each else minOf(each, (r - t.share).atLeastZero())
            t.share += v; left -= v
        }
        if (left in 1 until order.size) for (t in who) { if (left == 0) break; if (room(t) == MAX_UNITS) { t.share++; left-- } }
        return left
    }
}
