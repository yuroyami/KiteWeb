@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.layout.*
import io.github.yuroyami.kiteweb.script.*
import kotlin.math.floor
import kotlin.math.*

/** The boxes of one document: when to lay out, what is scrolled, and what the observers of sizes see. */
internal class Geometry(private val window: Window, private val styles: Styles) : ContentSource {
    private val page get() = window.page
    val fonts = Fonts(window, styles)
    val layout = PageLayout(styles.tree, fonts.book, this, hyphenator = window.page.options.hyphenator).also { it.showsWholeHeight = window.parent == null && window.page.showsWholeHeight }
    /** What was scrolled since the last frame: elements, or null for the window. */
    private val scrolled = LinkedHashSet<KiteElement?>()
    private var lastSize = window.size
    private var isLayingOut = false
    val snaps = Snapping(window, this)

    init {
        layout.onDirty = { snaps.isDirty = true; if (window.isShown) page.loop.wantFrame() }
        window.document.listeners += layout
        val next = styles.tree.onRestyle
        styles.tree.onRestyle = { e, old, new, effect -> snaps.restyled(e, new); next?.invoke(e, old, new, effect) }
    }

    /** The boxes as they are now. The frame around this window decides its size, so it comes first. */
    fun ready(): PageLayout {
        window.parent?.let { if (!it.isClosed) it.geometry.ready() }
        val tree = styles.ready()
        if (isLayingOut) return layout
        isLayingOut = true
        try {
            // A script asks: the layout runs to its end.
            if (window === page.top) page.slots.look()
            tree.update()
            fonts.update()
            layout.layout()
            sizeFrames()
            if (snaps.isDirty) { if (snaps.isUsed) snaps.follow({ it in quiet || it in glides }) { e, x, y -> if (layout.scrollTo(e, x, y)) moved(e) } else snaps.isDirty = false }
        } finally { isLayingOut = false }
        return layout
    }
    private fun sizeFrames() {
        for (w in window.children) {
            val box = w.frame?.let { layout.resolved(it) } ?: continue
            val inner = layout.contentBox(w.frame!!)
            val size = if (inner == null) box.width to box.height else inner.width to inner.height
            if (size != w.size) { w.size = size; w.styles.viewportChanged(); page.frames.sized(w); page.loop.wantFrame() }
        }
    }

    // ---- What the layout asks ----

    override fun fillsLine(e: KiteElement): Boolean = page.slots.has(e)
    override fun isReplaced(e: KiteElement): Boolean {
        if (page.slots.has(e)) return true
        if (!e.isHtml) return false
        return when (e.localName) {
            "img" -> page.images.of(e).let { it != null && !it.hasFailed || e.attribute("alt").isNullOrEmpty() && (it != null || e.attribute("alt") != null || styles.tree.isQuirks || !e.attribute("src").isNullOrEmpty()) }
            "input" -> e.attribute("type")?.lowercaseAscii() == "image"
            "object" -> page.images.of(e)?.isReady == true
            else -> super.isReplaced(e)
        }
    }
    override fun natural(e: KiteElement): NaturalSize? = page.slots.natural(e) ?: when (e.localName) {
        "img", "input", "object" -> page.images.of(e)?.let { page.images.natural(it, page.images.densityOf(e)) } ?: NaturalSize(0.0, 0.0, null)
        "canvas" -> e.moreOrNull?.canvas?.takeIf { it.isGiven }?.let { NaturalSize(it.columns.toDouble(), it.rows.toDouble()) } ?: NaturalSize(side(e, "width", 300), side(e, "height", 150))
        "video" -> page.medias.natural(e)?.let { (w, h) -> NaturalSize(w, h) }
        else -> null
    }
    private fun side(e: KiteElement, name: String, usual: Int): Double = (e.attribute(name)?.let { Images.nonNegative(it) } ?: usual).toDouble()
    override fun natural(image: CssValue): NaturalSize? = (image as? UrlValue)?.let { u -> page.images.load(window, u.href(window))?.let { p -> if (!p.isReady && !p.hasFailed) layout.waitForPicture(); page.images.natural(p, 1.0) } }
    override val raised: List<KiteElement> get() = window.layers.top
    override fun controlText(e: KiteElement): String? = when (e.localName) {
        "input" -> when (typeOfInput(e)) {
            "checkbox", "radio", "range", "color", "hidden", "image" -> null
            "submit" -> e.attribute("value") ?: "Submit"
            "reset" -> e.attribute("value") ?: "Reset"
            "button" -> e.attribute("value") ?: ""
            "file" -> "No file chosen"
            "password" -> valueOf(e).let { if (it.isEmpty()) e.attribute("placeholder") else "\u2022".repeat(it.length) }
            else -> valueOf(e).ifEmpty { e.attribute("placeholder") }
        }
        "textarea" -> valueOf(e).ifEmpty { e.attribute("placeholder") }
        "select" -> optionsOf(e).firstOrNull { isSelected(it, e) }?.let { o -> o.attribute("label")?.ifEmpty { null } ?: optionText(o) } ?: ""
        else -> null
    }

    override fun isHint(e: KiteElement): Boolean = (e.localName == "input" || e.localName == "textarea") && valueOf(e).isEmpty() && e.attribute("placeholder") != null

    // ---- Scrolling ----

    private class Glide(val x0: Double, val y0: Double, val x1: Double, val y1: Double, val start: Double, val time: Double)
    /** The boxes on their way to a place, with `scroll-behavior: smooth`. */
    private val glides = LinkedHashMap<KiteElement?, Glide>()
    /** The boxes that a person moves, with the time when that is over. */
    private val quiet = LinkedHashMap<KiteElement?, Double>()
    private val ended = LinkedHashSet<KiteElement?>()
    private fun moved(e: KiteElement?) { scrolled.add(e); page.painter.scrolls++; window.painting.forget(); page.loop.wantFrame() }

    /** Scrolls [e], or the window for null. [how] is `auto`, `instant` or `smooth`. [dx] and [dy] say the way of a scroll that has one. */
    /** Whether something scrolled the window already. */
    var wasMoved = false; private set
    fun scroll(e: KiteElement?, x: Double, y: Double, how: String = "auto", dx: Int = 0, dy: Int = 0) {
        if (e == null) wasMoved = true
        val l = ready()
        var tx = if (x.isFinite()) x else 0.0; var ty = if (y.isFinite()) y else 0.0
        val b = if (e == null) null else l.boxOf(e) ?: return
        if (e != null && !l.canScroll(e)) return
        val r = l.scrollRange(b)
        tx = tx.coerceIn(r.x / 64.0, (r.x + r.width) / 64.0); ty = ty.coerceIn(r.y / 64.0, (r.y + r.height) / 64.0)
        if (snaps.isUsed) snaps.choose(e, tx, ty, dx, dy).let { tx = it.first; ty = it.second }
        val (ox, oy) = l.scrolled(e)
        val far = hypot(tx - ox, ty - oy)
        val isSmooth = how == "smooth" || how == "auto" && styles.tree.style(e ?: window.document.documentElement ?: return)?.word(P.SCROLL_BEHAVIOR) == "smooth"
        if (isSmooth && far >= 1 && page.paints && !page.reducesMotion) { glides[e] = Glide(ox, oy, tx, ty, page.now(), (120 + 18 * sqrt(far)).coerceAtMost(750.0)); page.loop.wantFrame(); return }
        glides.remove(e)
        if (l.scrollTo(e, tx, ty)) { ended.add(e); moved(e) }
        if (snaps.isUsed) snaps.rested(e)
    }
    fun isGliding(e: KiteElement?): Boolean = e in glides
    private fun glide() {
        if (glides.isEmpty()) return
        val now = page.now()
        for ((e, g) in glides.toList()) {
            val t = ((now - g.start) / g.time).coerceIn(0.0, 1.0); val part = if (t < 0.5) 4 * t * t * t else 1 - (2 - 2 * t).pow(3) / 2
            if (e != null && layout.boxOf(e) == null) { glides.remove(e); continue }
            if (layout.scrollTo(e, g.x0 + (g.x1 - g.x0) * part, g.y0 + (g.y1 - g.y0) * part)) moved(e)
            if (t >= 1) { glides.remove(e); ended.add(e); scrolled.add(e); if (snaps.isUsed) snaps.rested(e) }
        }
        if (glides.isNotEmpty()) page.loop.wantFrame()
    }

    /** The view moved a box itself, so it needs no news about it. */
    fun scrolledByView(e: KiteElement?, x: Double, y: Double) { glides.remove(e); quiet[e] = page.now() + 150; page.loop.wantFrame(); if (ready().scrollTo(e, x, y)) { scrolled.add(e); window.painting.moved() } }

    /** The first part of a frame: tells about new sizes, scrolling and media queries. */
    fun beforeFrame() {
        val size = window.size
        if (size != lastSize) { lastSize = size; window.fire(window, "resize", "UIEvent") }
        glide()
        if (quiet.isNotEmpty()) { val now = page.now(); for ((e, t) in quiet.toList()) if (now >= t) { quiet.remove(e); ended.add(e); if (snaps.isUsed) snaps.rested(e) }; if (quiet.isNotEmpty()) page.loop.wantFrame() }
        if (scrolled.isNotEmpty()) {
            val all = scrolled.toList(); scrolled.clear()
            for (e in all) { if (e == null) window.fire(window.document, "scroll", bubbles = true) else window.fire(e, "scroll") }
        }
        if (ended.isNotEmpty()) { val all = ended.toList(); ended.clear(); for (e in all) { if (e == null) window.fire(window.document, "scrollend", bubbles = true) else window.fire(e, "scrollend") } }
        styles.tellQueries()
    }

    var watchesSizes = false
    var watchesViews = false

    /** The last part of a frame: lays out and tells the observers. */
    fun afterFrame() {
        ready()
        fonts.tellReady()
        if (watchesSizes) window.call("tellSizes")
        if (watchesViews) { ready(); window.call("tellViews", page.now()) }
    }

    /** The sizes that a `ResizeObserver` tells: content, border box, padding, and whether lines go down the page. */
    fun sizes(e: KiteElement): List<Any?> {
        val l = ready()
        val r = l.resolved(e)
        val style = styles.tree.style(e)
        val vertical = style != null && !style.word(P.WRITING_MODE).startsWith("horizontal")
        if (r == null || r.isInline) return listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, vertical)
        val c = l.contentBox(e) ?: return listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, vertical)
        return listOf(c.width, c.height, r.borderWidth, r.borderHeight, r.padding[3], r.padding[0], vertical)
    }

    /** Where [e] is in [root], or in the window of the page for null: the box, the root and what of the box can be seen. */
    fun view(e: KiteElement, root: KiteNode?, margins: List<Double>, percents: List<Boolean>): List<Any?> {
        val l = ready()
        val box = l.rects(e).reduceOrNull(Box::covering)
        val implicit = root == null || root is KiteDocument
        var target: Window = window
        if (root == null) while (target.parent != null) target = target.parent!!
        val base = if (implicit) Box(0.0, 0.0, target.size.first, target.size.second) else {
            val r = l.rects(root as KiteElement).firstOrNull() ?: Box(0.0, 0.0, 0.0, 0.0)
            val c = l.client(root)
            if (styles.tree.style(root)?.word(P.OVERFLOW_X) == "visible") r else Box(r.x + c[0], r.y + c[1], c[2].toDouble(), c[3].toDouble())
        }
        fun m(i: Int, size: Double) = if (percents[i]) margins[i] * size / 100 else margins[i]
        val t = m(0, base.height); val ri = m(1, base.width); val b = m(2, base.height); val le = m(3, base.width)
        val area = Box(base.x - le, base.y - t, maxOf(0.0, base.width + le + ri), maxOf(0.0, base.height + t + b))
        if (box == null) return listOf(null, listOf(area.x, area.y, area.width, area.height), null, false)
        var seen: Box? = box
        val inside = implicit || (root as KiteElement) !== e && l.isInside(e, root)
        if (!inside) seen = null else {
            seen = l.clipped(e, seen!!, root as? KiteElement)
            // Out through the frames up to the window of the page.
            var w: Window = window
            while (seen != null && root == null && w.parent != null) {
                seen = meet(seen, Box(0.0, 0.0, w.size.first, w.size.second))
                val f = w.frame ?: break
                val up = w.parent!!.geometry
                val c = up.ready().contentPlace(f) ?: return listOf(listOf(box.x, box.y, box.width, box.height), null, null, false)
                seen = seen?.let { Box(it.x + c.x, it.y + c.y, it.width, it.height) }
                seen = seen?.let { up.layout.clipped(f, it, null) }
                w = w.parent!!
            }
            seen = seen?.let { meet(it, area) }
            // Back into the window of the element.
            if (seen != null && root == null) { var x = 0.0; var y = 0.0; w = window; while (w.parent != null) { val c = w.parent!!.geometry.layout.contentPlace(w.frame ?: break) ?: break; x += c.x; y += c.y; w = w.parent!! }; if (x != 0.0 || y != 0.0) seen = Box(seen.x - x, seen.y - y, seen.width, seen.height) }
        }
        val rootBounds = if (root == null && window.parent != null && target.origin.toString() != window.origin.toString()) null else listOf(area.x, area.y, area.width, area.height)
        return listOf(listOf(box.x, box.y, box.width, box.height), rootBounds, seen?.let { listOf(it.x, it.y, it.width, it.height) }, seen != null)
    }
    /** What two boxes share. Edges that only touch count, with an area of zero. */
    private fun meet(a: Box, b: Box): Box? { val x = maxOf(a.x, b.x); val y = maxOf(a.y, b.y); val r = minOf(a.right, b.right); val d = minOf(a.bottom, b.bottom); return if (r < x || d < y) null else Box(x, y, r - x, d - y) }

    /** Scrolls all boxes around [e] so that it can be seen. */
    fun reveal(e: KiteElement, block: String, inline: String, how: String = "auto") {
        val l = ready()
        var box = l.rects(e).reduceOrNull(Box::covering) ?: return
        val s = styles.tree.style(e)
        if (snaps.isUsed) snaps.isDirty = true
        fun m(p: Int) = s?.px(p) ?: 0.0
        if (s != null) { box = Box(box.x - m(P.SCROLL_MARGIN_LEFT), box.y - m(P.SCROLL_MARGIN_TOP), box.width + m(P.SCROLL_MARGIN_LEFT) + m(P.SCROLL_MARGIN_RIGHT), box.height + m(P.SCROLL_MARGIN_TOP) + m(P.SCROLL_MARGIN_BOTTOM)) }
        fun wanted(at: Double, size: Double, from: Double, room: Double, how: String): Double = when (how) {
            "needed" -> if (at >= from && at + size <= from + room) 0.0 else at + size / 2 - (from + room / 2)
            "start" -> at - from
            "end" -> at + size - (from + room)
            "center" -> at + size / 2 - (from + room / 2)
            else -> if (at >= from && at + size <= from + room || at < from && at + size > from + room) 0.0 else if (at < from && size <= room || at + size > from + room && size > room) at - from else at + size - (from + room)
        }
        for (p in l.scrollers(e) + listOf(null)) {
            val area: Box = if (p == null) Box(0.0, 0.0, window.size.first, window.size.second) else { val r = l.rects(p).firstOrNull() ?: continue; val c = l.client(p); Box(r.x + c[0], r.y + c[1], c[2].toDouble(), c[3].toDouble()) }
            val ps = styles.tree.style(p ?: window.document.documentElement ?: continue)
            fun pad(id: Int, of: Double) = ps?.get(id)?.let { (it as? Dimension)?.value ?: (it as? Percentage)?.let { v -> v.value * of / 100 } } ?: 0.0
            val inner = Box(area.x + pad(P.SCROLL_PADDING_LEFT, area.width), area.y + pad(P.SCROLL_PADDING_TOP, area.height), area.width - pad(P.SCROLL_PADDING_LEFT, area.width) - pad(P.SCROLL_PADDING_RIGHT, area.width), area.height - pad(P.SCROLL_PADDING_TOP, area.height) - pad(P.SCROLL_PADDING_BOTTOM, area.height))
            val dx = wanted(box.x, box.width, inner.x, inner.width, inline); val dy = wanted(box.y, box.height, inner.y, inner.height, block)
            if (dx == 0.0 && dy == 0.0) continue
            val old = l.scrolled(p)
            scroll(p, old.first + dx, old.second + dy, how)
            val now = glides[p]?.let { it.x1 to it.y1 } ?: l.scrolled(p)
            box = Box(box.x - (now.first - old.first), box.y - (now.second - old.second), box.width, box.height)
        }
        val f = window.frame ?: return
        val up = window.parent ?: return
        if (up.origin.toString() == window.origin.toString()) up.geometry.reveal(f, block, inline, how)
    }
}

/** A rectangle for scripts. */
internal class RectObject(var x: Double, var y: Double, var width: Double, var height: Double, iface: String = "DOMRect") : WebObject(iface)
internal class RectList(val all: List<RectObject>) : WebObject("DOMRectList")

private fun Box.script() = RectObject(x, y, width, height)

private fun Window.geometryOf(n: KiteNode): Geometry? = page.windows.firstOrNull { it.document === n.ownerDocument }?.geometry

/** The boxes of the elements in a range that are whole, and the pieces of its texts. */
private fun Window.rangeRects(r: RangeObject): List<Box> {
    val range = r.range
    val g = geometryOf(range.start.node) ?: return emptyList()
    val l = g.ready()
    val out = ArrayList<Box>()
    val from = range.start.node; val to = range.end.node
    if (from === to && from is KiteText) return l.rects(from, range.start.offset, range.end.offset)
    var n: KiteNode? = if (from is KiteText || from.firstChild == null) from else from.children.toList().getOrNull(range.start.offset) ?: from.lastDeep().next(null)
    val last: KiteNode? = if (to is KiteText) to else to.children.toList().getOrNull(range.end.offset) ?: to.lastDeep().next(null)
    val whole = ArrayList<KiteNode>()
    while (n != null) {
        if (n === last && n !is KiteText) break
        if (n is KiteText) out.addAll(l.rects(n, if (n === from) range.start.offset else 0, if (n === to) range.end.offset else n.data.length))
        else if (n is KiteElement && n !== from && !n.contains(to) && whole.none { it.contains(n!!) }) { whole.add(n); out.addAll(l.rects(n)) }
        if (n === last) break
        n = n.next(null)
    }
    return out
}
private fun KiteNode.lastDeep(): KiteNode { var n = this; while (true) n = n.lastChild ?: return n }

/** The places of `scrollTo(x, y)` and `scrollTo({ left, top })`, with NaN for what is not named. */
private fun Window.place(c: CallFrame): Triple<Double, Double, String> {
    val e = page.engine!!
    if (c.size > 1 && c.has(1)) return c.number(1).let { y -> Triple(number(c, 0), y, "auto") }
    val o = c.any(0) as? ScriptHandle ?: return if (c.isNull(0)) Triple(Double.NaN, Double.NaN, "auto") else throw ScriptError("TypeError", "The provided value is not of type 'ScrollToOptions'.")
    fun read(n: String): Double = when (val v = e.get(c.realm, o, n)) { is Number -> v.toDouble().let { if (it.isFinite()) it else 0.0 }; null -> 0.0; Undefined -> Double.NaN; is String -> v.toDoubleOrNull() ?: 0.0; else -> 0.0 }
    val how = e.get(c.realm, o, "behavior")
    if (how is String && how !in setOf("auto", "instant", "smooth")) throw ScriptError("TypeError", "The provided value '$how' is not a valid enum value of type ScrollBehavior.")
    return Triple(read("left"), read("top"), how as? String ?: "auto")
}
private fun number(c: CallFrame, i: Int): Double = when (val v = c.any(i)) { is Number -> v.toDouble().let { if (it.isFinite()) it else 0.0 }; is String -> v.trim().toDoubleOrNull() ?: 0.0; true -> 1.0; else -> 0.0 }

internal fun Behaviours.layout() {
    // ---- Rectangles ----
    for (kind in listOf("DOMRect", "DOMRectReadOnly")) add("$kind.new") { _, c -> val v = List(4) { i -> if (c.has(i)) c.number(i) else 0.0 }; RectObject(v[0], v[1], v[2], v[3], kind) }
    get<RectObject>("DOMRectReadOnly.x") { it.x }; get<RectObject>("DOMRectReadOnly.y") { it.y }
    get<RectObject>("DOMRectReadOnly.width") { it.width }; get<RectObject>("DOMRectReadOnly.height") { it.height }
    get<RectObject>("DOMRectReadOnly.left") { minOf(it.x, it.x + it.width) }; get<RectObject>("DOMRectReadOnly.right") { maxOf(it.x, it.x + it.width) }
    get<RectObject>("DOMRectReadOnly.top") { minOf(it.y, it.y + it.height) }; get<RectObject>("DOMRectReadOnly.bottom") { maxOf(it.y, it.y + it.height) }
    get<RectObject>("DOMRect.x") { it.x }; get<RectObject>("DOMRect.y") { it.y }; get<RectObject>("DOMRect.width") { it.width }; get<RectObject>("DOMRect.height") { it.height }
    set<RectObject>("DOMRect.x") { r, c -> r.x = c.number(0) }; set<RectObject>("DOMRect.y") { r, c -> r.y = c.number(0) }
    set<RectObject>("DOMRect.width") { r, c -> r.width = c.number(0) }; set<RectObject>("DOMRect.height") { r, c -> r.height = c.number(0) }
    on<RectObject>("DOMRectReadOnly.toJSON") { r, _ ->
        fun n(v: Double) = if (v.isFinite()) CssToken.formatNumber(v) else "null"
        ScriptJson("{\"x\":${n(r.x)},\"y\":${n(r.y)},\"width\":${n(r.width)},\"height\":${n(r.height)},\"top\":${n(minOf(r.y, r.y + r.height))},\"right\":${n(maxOf(r.x, r.x + r.width))},\"bottom\":${n(maxOf(r.y, r.y + r.height))},\"left\":${n(minOf(r.x, r.x + r.width))}}")
    }
    get<RectList>("DOMRectList.length") { it.all.size }
    on<RectList>("DOMRectList.index-get") { l, c -> l.all.getOrNull(c.int(0)) ?: Undefined }
    on<RectList>("DOMRectList.item") { l, c -> l.all.getOrNull(c.int(0)) }

    // ---- Elements ----
    on<KiteElement>("Element.getClientRects") { e, _ -> RectList(geometryOf(e)?.ready()?.rects(e).orEmpty().map { it.script() }) }
    on<KiteElement>("Element.getBoundingClientRect") { e, _ -> bounding(geometryOf(e)?.ready()?.rects(e).orEmpty()) }
    on<RangeObject>("Range.getClientRects") { r, _ -> RectList(rangeRects(r).map { it.script() }) }
    on<RangeObject>("Range.getBoundingClientRect") { r, _ -> bounding(rangeRects(r)) }
    listOf("clientLeft", "clientTop", "clientWidth", "clientHeight").forEachIndexed { i, n -> get<KiteElement>("Element.$n") { e -> geometryOf(e)?.ready()?.client(e)?.get(i) ?: 0 } }
    get<KiteElement>("Element.scrollWidth") { e -> geometryOf(e)?.ready()?.scrollSize(e)?.first ?: 0 }
    get<KiteElement>("Element.scrollHeight") { e -> geometryOf(e)?.ready()?.scrollSize(e)?.second ?: 0 }
    fun scroller(l: PageLayout, e: KiteElement): KiteElement? = if (l.isWindow(e)) null else e
    get<KiteElement>("Element.scrollLeft") { e -> geometryOf(e)?.ready()?.let { it.scrolled(scroller(it, e)).first } ?: 0.0 }
    get<KiteElement>("Element.scrollTop") { e -> geometryOf(e)?.ready()?.let { it.scrolled(scroller(it, e)).second } ?: 0.0 }
    fun move(g: Geometry, e: KiteElement?, x: Double, y: Double, by: Boolean = false, how: String = "auto") {
        val l = g.ready()
        val at = if (e == null) null else scroller(l, e)
        val old = l.scrolled(at)
        fun way(v: Double) = if (!by || v.isNaN() || v == 0.0) 0 else if (v > 0) 1 else -1
        if (by) g.scroll(at, if (x.isNaN()) old.first else old.first + x, if (y.isNaN()) old.second else old.second + y, how, way(x), way(y)) else g.scroll(at, if (x.isNaN()) old.first else x, if (y.isNaN()) old.second else y, how)
    }
    set<KiteElement>("Element.scrollLeft") { e, c -> geometryOf(e)?.let { move(it, e, c.number(0).let { v -> if (v.isFinite()) v else 0.0 }, Double.NaN) } }
    set<KiteElement>("Element.scrollTop") { e, c -> geometryOf(e)?.let { move(it, e, Double.NaN, c.number(0).let { v -> if (v.isFinite()) v else 0.0 }) } }
    for (n in listOf("scroll", "scrollTo", "scrollBy")) {
        on<KiteElement>("Element.$n") { e, c -> val (x, y, how) = place(c); geometryOf(e)?.let { move(it, e, x, y, n == "scrollBy", how) }; Undefined }
        on<Window>("Window.$n") { w, c -> val (x, y, how) = place(c); move(w.geometry, null, x, y, n == "scrollBy", how); Undefined }
    }
    on<KiteElement>("Element.scrollIntoView") { e, c ->
        var block = "start"; var inline = "nearest"; var how = "auto"
        val a = c.any(0)
        if (a == false) block = "end" else if (a is ScriptHandle) {
            fun word(n: String, d: String) = (page.engine!!.get(c.realm, a, n) as? String ?: d).also { if (it !in setOf("start", "end", "center", "nearest")) throw ScriptError("TypeError", "The provided value '$it' is not a valid enum value of type ScrollLogicalPosition.") }
            block = word("block", "start"); inline = word("inline", "nearest")
            (page.engine!!.get(c.realm, a, "behavior") as? String)?.let { if (it !in setOf("auto", "instant", "smooth")) throw ScriptError("TypeError", "The provided value '$it' is not a valid enum value of type ScrollBehavior."); how = it }
        }
        geometryOf(e)?.reveal(e, block, inline, how); Undefined
    }
    get<KiteElement>("HTMLElement.offsetWidth") { e -> geometryOf(e)?.ready()?.offsetSize(e)?.first ?: 0 }
    get<KiteElement>("HTMLElement.offsetHeight") { e -> geometryOf(e)?.ready()?.offsetSize(e)?.second ?: 0 }
    get<KiteElement>("HTMLElement.offsetLeft") { e -> geometryOf(e)?.ready()?.offsetPlace(e)?.first ?: 0 }
    get<KiteElement>("HTMLElement.offsetTop") { e -> geometryOf(e)?.ready()?.offsetPlace(e)?.second ?: 0 }
    get<KiteElement>("HTMLElement.offsetParent") { e -> geometryOf(e)?.ready()?.offsetParent(e) }
    get<KiteElement>("Element.currentCSSZoom") { e -> geometryOf(e)?.let { styles.ready().style(e)?.zoom } ?: 1.0 }
    on<KiteElement>("Element.checkVisibility") { e, c ->
        val g = geometryOf(e)
        val s = if (g == null || !e.isConnected) null else styles.ready().style(e)
        val o = c.any(0) as? ScriptHandle
        fun flag(n: String) = o != null && page.engine!!.get(c.realm, o, n) == true
        if (s == null || s.word(P.DISPLAY) == "none" || s.word(P.DISPLAY) == "contents" || g!!.ready().let { !it.hasBox(e) }) false
        else if ((flag("visibilityProperty") || flag("checkVisibilityCSS")) && s.word(P.VISIBILITY) != "visible") false
        else if (flag("opacityProperty") || flag("checkOpacity")) { var x: KiteElement? = e; var ok = true; while (x != null) { if (styles.tree.style(x)?.number(P.OPACITY) == 0.0) ok = false; x = styles.tree.flatParent(x) }; ok } else true
    }

    // ---- The window ----
    get<Window>("Window.innerWidth") { it.size.first.toInt() }
    get<Window>("Window.innerHeight") { it.size.second.toInt() }
    for (n in listOf("scrollX", "pageXOffset")) get<Window>("Window.$n") { it.geometry.ready().scrolled(null).first }
    for (n in listOf("scrollY", "pageYOffset")) get<Window>("Window.$n") { it.geometry.ready().scrolled(null).second }

    // ---- For the prelude ----
    on<Internals>("KiteInternals.watch") { _, c -> if (c.int(0) == 0) geometry.watchesSizes = c.flag(1) else geometry.watchesViews = c.flag(1); if (c.flag(1)) page.loop.wantFrame(); Undefined }
    on<Internals>("KiteInternals.sizes") { _, c -> val e = page.objectAt(c.host(0)) as KiteElement; geometryOf(e)?.sizes(e) ?: listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, false) }
    on<Internals>("KiteInternals.flatDepth") { _, c -> var n: KiteNode? = page.objectAt(c.host(0)) as KiteElement; var d = 0; while (n != null) { d++; n = if (n is KiteElement) styles.tree.flatParent(n) else null }; d }
    on<Internals>("KiteInternals.view") { _, c ->
        val e = page.objectAt(c.host(0)) as KiteElement
        val m = c.text(2).split(' ')
        val g = geometryOf(e)
        if (g == null || !e.isConnected) null else g.view(e, page.objectAt(c.host(1)) as KiteNode?, m.map { it.removeSuffix("%").removeSuffix("px").toDouble() }, m.map { it.endsWith("%") })
    }
    fonts()
    images()
    painting(); layers()
    animations()
}
private fun bounding(all: List<Box>): RectObject = (all.filter { it.width != 0.0 || it.height != 0.0 }.reduceOrNull(Box::covering) ?: all.firstOrNull())?.script() ?: RectObject(0.0, 0.0, 0.0, 0.0)

internal fun UrlValue.href(window: Window): String = resolved ?: KiteUrl.parse(text, base ?: window.page.baseOf(window.document))?.href() ?: text
