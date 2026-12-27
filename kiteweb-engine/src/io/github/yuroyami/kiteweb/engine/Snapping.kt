@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.css.P
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.layout.Box
import io.github.yuroyami.kiteweb.protocol.Snaps
import kotlin.math.*

/** CSS Scroll Snap for one document: finds the boxes that snap and where they may rest. */
internal class Snapping(private val window: Window, private val geometry: Geometry) {
    private val containers = LinkedHashSet<KiteElement>()
    private var areas = LinkedHashSet<KiteElement>()
    /** What each box rests at, so that it stays there when the page changes: sideways, and up and down. */
    private val rests = HashMap<KiteElement?, Pair<KiteElement?, KiteElement?>>()
    var isDirty = false

    fun restyled(e: KiteElement, s: ComputedStyle) {
        if (s.word(P.SCROLL_SNAP_TYPE) != "none") { if (containers.add(e)) isDirty = true } else if (containers.isNotEmpty() && containers.remove(e)) { rests.remove(key(e)); isDirty = true }
        val aligns = s[P.SCROLL_SNAP_ALIGN].let { !it.isKeyword("none") }
        if (aligns) { areas.add(e); isDirty = true } else if (areas.isNotEmpty() && areas.remove(e)) isDirty = true
    }
    private fun key(e: KiteElement): KiteElement? = if (e === window.document.documentElement || geometry.layout.isWindow(e)) null else e

    private class Spot(val e: KiteElement, val from: Double, val to: Double, val at: Double, val stops: Boolean, val crossFrom: Double, val crossTo: Double)
    private class Spots(val isStrict: Boolean, val x: List<Spot>?, val y: List<Spot>?, val port: Box)

    val isUsed: Boolean get() = containers.isNotEmpty()

    /** The padding box of a scroller in the window, without its `scroll-padding`. */
    private fun port(p: KiteElement?): Box? {
        val l = geometry.layout
        val area = if (p == null) Box(0.0, 0.0, window.size.first, window.size.second) else { val r = l.rects(p).firstOrNull() ?: return null; val c = l.client(p); Box(r.x + c[0], r.y + c[1], c[2].toDouble(), c[3].toDouble()) }
        val s = window.styles.tree.style(p ?: window.document.documentElement ?: return area) ?: return area
        fun pad(id: Int, of: Double) = s[id].let { (it as? Dimension)?.value ?: (it as? Percentage)?.let { v -> v.value * of / 100 } ?: 0.0 }
        val t = pad(P.SCROLL_PADDING_TOP, area.height); val r = pad(P.SCROLL_PADDING_RIGHT, area.width); val b = pad(P.SCROLL_PADDING_BOTTOM, area.height); val left = pad(P.SCROLL_PADDING_LEFT, area.width)
        return Box(area.x + left, area.y + t, max(0.0, area.width - left - r), max(0.0, area.height - t - b))
    }

    /** All places of the scroller [p], or null when it does not snap. The scroll positions count as `scrollLeft` and `scrollTop` do. */
    private fun spots(p: KiteElement?): Spots? {
        if (containers.isEmpty()) return null
        val l = geometry.layout; val tree = window.styles.tree
        val holder = p ?: window.document.documentElement ?: return null
        if (holder !in containers) return null
        val s = tree.style(holder) ?: return null
        val type = s[P.SCROLL_SNAP_TYPE].spaceItems.map { it.toString() }
        val isVertical = !s.word(P.WRITING_MODE).startsWith("horizontal")
        fun has(vertical: Boolean) = "both" in type || (if (vertical) "y" else "x") in type || (if (vertical != isVertical) "block" else "inline") in type
        val port = port(p) ?: return null
        val (sx, sy) = l.scrolled(p)
        val b = if (p == null) null else l.boxOf(p) ?: return null
        val range = l.scrollRange(b)
        val loX = range.x / 64.0; val hiX = (range.x + range.width) / 64.0; val loY = range.y / 64.0; val hiY = (range.y + range.height) / 64.0
        val flipBlock = s.word(P.WRITING_MODE).let { it == "vertical-rl" || it == "sideways-rl" }; val flipInline = s.word(P.DIRECTION) == "rtl"
        val x = ArrayList<Spot>(); val y = ArrayList<Spot>()
        for (e in areas) {
            if (!e.isConnected || e === holder) continue
            if (l.scrollers(e).firstOrNull() !== p) continue
            val a = tree.style(e) ?: continue
            var box = l.rects(e).reduceOrNull(Box::covering) ?: continue
            fun m(id: Int) = a.px(id)
            box = Box(box.x - m(P.SCROLL_MARGIN_LEFT), box.y - m(P.SCROLL_MARGIN_TOP), box.width + m(P.SCROLL_MARGIN_LEFT) + m(P.SCROLL_MARGIN_RIGHT), box.height + m(P.SCROLL_MARGIN_TOP) + m(P.SCROLL_MARGIN_BOTTOM))
            val both = a[P.SCROLL_SNAP_ALIGN].spaceItems.map { it.toString() }; val block = both[0]; val inline = both.getOrElse(1) { both[0] }
            val stops = a.word(P.SCROLL_SNAP_STOP) == "always"
            fun spot(align: String, isFlipped: Boolean, a0: Double, a1: Double, p0: Double, p1: Double, scroll: Double, lo: Double, hi: Double, c0: Double, c1: Double): Spot? {
                if (align == "none") return null
                val start = a0 - p0 + scroll; val end = a1 - p1 + scroll
                val at = when (align) { "center" -> (start + end) / 2; "end" -> if (isFlipped) start else end; else -> if (isFlipped) end else start }.coerceIn(lo, max(lo, hi))
                return Spot(e, start, a1 - p0 + scroll, at, stops, c0, c1)
            }
            // Something that is not in view on the other axis does not catch a scroll on this one.
            spot(if (isVertical) block else inline, if (isVertical) flipBlock else flipInline, box.x, box.right, port.x, port.right, sx, loX, hiX, box.y - port.bottom + sy, box.bottom - port.y + sy)?.let { x.add(it) }
            spot(if (isVertical) inline else block, if (isVertical) flipInline else false, box.y, box.bottom, port.y, port.bottom, sy, loY, hiY, box.x - port.right + sx, box.right - port.x + sx)?.let { y.add(it) }
        }
        return Spots("mandatory" in type, x.takeIf { has(false) }, y.takeIf { has(true) }, port)
    }
    private fun list(s: Spots, all: List<Spot>, cross: Double?): FloatArray {
        val a = if (cross == null) all else all.filter { cross > it.crossFrom && cross < it.crossTo || it.crossFrom == it.crossTo }.ifEmpty { all }
        if (a.isEmpty()) return FloatArray(0)
        val out = FloatArray(1 + a.size * 4); out[0] = if (s.isStrict) 1f else 0f
        a.forEachIndexed { i, x -> out[1 + i * 4] = x.from.toFloat(); out[2 + i * 4] = x.to.toFloat(); out[3 + i * 4] = if (x.stops) 1f else 0f; out[4 + i * 4] = x.at.toFloat() }
        return out
    }
    /** For the view: the places of [p] sideways, and up and down. */
    fun lists(p: KiteElement?): Pair<FloatArray, FloatArray> { val s = spots(p) ?: return NOTHING; return (s.x?.let { list(s, it, null) } ?: FloatArray(0)) to (s.y?.let { list(s, it, null) } ?: FloatArray(0)) }

    /** Where a scroll of [p] to [x] and [y] ends. [dx] and [dy] say the way of a scroll that has one. */
    fun choose(p: KiteElement?, x: Double, y: Double, dx: Int = 0, dy: Int = 0): Pair<Double, Double> {
        val s = spots(p) ?: return x to y
        val (ox, oy) = geometry.layout.scrolled(p)
        var nx = x; var ny = y
        s.y?.let { a -> Snaps.choose(list(s, a, x), s.port.height.toFloat(), y.toFloat(), oy.toFloat(), dy)?.let { ny = it.toDouble() } }
        s.x?.let { a -> Snaps.choose(list(s, a, ny), s.port.width.toFloat(), x.toFloat(), ox.toFloat(), dx)?.let { nx = it.toDouble() } }
        return nx to ny
    }
    /** The first one that has no other one inside. */
    private fun inner(l: List<KiteElement>): KiteElement? = if (l.size < 2) l.firstOrNull() else l.firstOrNull { x -> l.none { it !== x && x.contains(it) } }
    /** Remembers what [p] rests at now. */
    fun rested(p: KiteElement?) {
        val s = spots(p) ?: return
        val (x, y) = geometry.layout.scrolled(p); val old = rests[p]; val focus = window.focused
        fun at(all: List<Spot>?, v: Double, port: Double): List<KiteElement> = all?.filter { abs(it.at - v) < 1 || it.to - it.from > port && v >= it.from - 0.5 && v + port <= it.to + 0.5 }?.map { it.e }.orEmpty()
        val a = at(s.x, x, s.port.width); val b = at(s.y, y, s.port.height); val target = window.target()
        // What is focused comes first, then what the address names, then what holds both ways.
        val both = listOf(focus, target).firstOrNull { it != null && (it in a || it in b) } ?: inner(b.filter { it in a })
        fun pick(l: List<KiteElement>, was: KiteElement?) = if (both != null && both in l) both else l.firstOrNull { it === was } ?: inner(l)
        rests[p] = pick(a, old?.first) to pick(b, old?.second)
    }
    /** After a layout the boxes go with what they rested at. [isBusy] tells which ones a finger moves. */
    fun follow(isBusy: (KiteElement?) -> Boolean, move: (KiteElement?, Double, Double) -> Unit) {
        isDirty = false
        for (c in containers.toList()) {
            if (!c.isConnected) { containers.remove(c); rests.remove(key(c)); continue }
            val p = key(c); if (isBusy(p)) { isDirty = true; continue }
            val s = spots(p) ?: continue
            val (x, y) = geometry.layout.scrolled(p); val r = rests[p]
            val c0 = choose(p, x, y)
            // Something larger than the box can move under it, as long as it fills it.
            fun with(all: List<Spot>?, e: KiteElement?, v: Double, port: Double): Double? { val o = all?.firstOrNull { it.e === e } ?: return null; return if (o.to - o.from > port && v >= o.from && v + port <= o.to) null else o.at }
            val nx = with(s.x, r?.first, x, s.port.width) ?: c0.first; val ny = with(s.y, r?.second, y, s.port.height) ?: c0.second
            if (abs(nx - x) >= 0.5 || abs(ny - y) >= 0.5) move(p, nx, ny)
            rested(p)
        }
        if (areas.any { !it.isConnected }) areas = areas.filterTo(LinkedHashSet()) { it.isConnected }
    }

    private companion object { val NOTHING = FloatArray(0) to FloatArray(0) }
}
