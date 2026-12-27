package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import kotlin.math.floor

/** A rectangle in CSS pixels. */
@InternalKiteWebApi
public class Box(public val x: Double, public val y: Double, public val width: Double, public val height: Double) {
    public val right: Double get() = x + width
    public val bottom: Double get() = y + height
    public fun contains(px: Double, py: Double): Boolean = px >= x && px < right && py >= y && py < bottom
    public fun covering(o: Box): Box { val l = minOf(x, o.x); val t = minOf(y, o.y); return Box(l, t, maxOf(right, o.right) - l, maxOf(bottom, o.bottom) - t) }
    override fun toString(): String = "$x,$y ${width}x$height"
}

/**
 * The layout of one page: the boxes of its elements, their sizes and their places.
 *
 * It listens to the tree and to the styles, and lays out only what a change touched. [layout] brings everything up to date; [begin] does the
 * same in parts, so that input can come in between.
 */
@InternalKiteWebApi
public class PageLayout(
    public val styles: StyleTree,
    public val fonts: FontBook,
    public val source: ContentSource = object : ContentSource {},
    private val hyphenator: Hyphenator? = null,
) : TreeListener {
    private val clock = Clock()
    internal val builder = BoxBuilder(styles, source, clock)
    private var fontVersion = -1
    private var width = -1; private var height = -1
    private var running: TreeLoop.Task<Unit>? = null
    private var dropped = 0
    /** The fragment of the first box, which is as big as the window. */
    public var top: BoxFragment? = null; private set
    public var topPiece: Piece? = null; private set
    /** How far the window is scrolled, in units. */
    public var scrollX: Int = 0; internal set
    public var scrollY: Int = 0; internal set
    /** The view is as high as the page, so the window does not scroll up or down although it is lower than the page. */
    public var showsWholeHeight: Boolean = false
    /** The size of the window, in units. */
    public val viewWidth: Int get() = width
    public val viewHeight: Int get() = height
    /** The box around the first element of the page. */
    public val rootBox: LayoutBox? get() = builder.root
    /** Whether something changed since the last layout. */
    public var isDirty: Boolean = true; private set
    /** Changes with each finished layout. */
    public var version: Int = 0; private set
    /** How many boxes the last layout had to look into, for tests. */
    public var boxesLaidOut: Int = 0; private set
    /** Called when a change makes a layout necessary. */
    public var onDirty: (() -> Unit)? = null
    /** Containers with the size that their content was styled by. */
    private val containers = HashMap<KiteElement, Pair<Double, Double>>()

    init {
        styles.fonts = fonts
        styles.onRestyle = { e, _, new, _ -> builder.styleChanged(e, new); dirty() }
        styles.containerSizes = { e -> (containers[e] ?: contentSize(e))?.also { containers[e] = it } }
    }

    private fun dirty() { running = null; if (!isDirty) { isDirty = true; onDirty?.invoke() } }

    override fun childrenChanged(parent: KiteNode, added: List<KiteNode>, removed: List<KiteNode>, previous: KiteNode?, next: KiteNode?) {
        if (parent is KiteDocument && parent === styles.document) { dirty(); return }
        val e = parent as? KiteElement ?: (parent as? KiteShadowRoot)?.host ?: return
        if (!e.isConnected || e.ownerDocument !== styles.document) return
        for (r in removed) if (r is KiteElement) containers.remove(r)
        builder.childrenChanged(e)
        // Slots show the children of the host somewhere else.
        if (e.shadowRoot != null || (e.renderData as? StyleData)?.layout != null && e.isHtml("slot")) slotted(e)
        dirty()
    }
    private fun slotted(host: KiteElement) { host.shadowRoot?.let { s -> for (d in s.descendants) if (d is KiteElement && d.isHtml("slot")) builder.childrenChanged(d) } }
    override fun textChanged(node: KiteCharacterData, old: String, offset: Int, removed: Int, added: Int) { if (node is KiteText && node.isConnected && node.ownerDocument === styles.document) { builder.textChanged(node); dirty() } }
    override fun textSplit(node: KiteText, rest: KiteText, offset: Int) { if (node.isConnected) styles.flatParent(node)?.let { builder.childrenChanged(it); dirty() } }
    override fun attributeChanged(element: KiteElement, attribute: KiteAttribute, old: String?, new: String?) {
        if (!element.isConnected || attribute.namespace != null) return
        when (attribute.localName) {
            "colspan", "rowspan", "span", "type", "size", "cols", "rows", "multiple" -> kindChanged(element)
            "open" -> if (element.isHtml("details")) { builder.childrenChanged(element); dirty() }
            "slot", "name" -> { val host = (element.parent as? KiteElement)?.takeIf { it.shadowRoot != null } ?: (element.root as? KiteShadowRoot)?.host; if (host != null) { builder.childrenChanged(host); slotted(host); dirty() } }
        }
    }
    override fun shadowAttached(host: KiteElement) { if (host.isConnected) { builder.childrenChanged(host); dirty() } }

    /** The size of the content of [e] changed: a picture arrived, or a frame got another size. */
    public fun contentChanged(e: KiteElement) { builder.boxOf(e)?.markDirty() ?: return; dirty() }
    /** Something came to stand above the page, or left. */
    public fun layersChanged() { dirty() }
    /** [e] became another kind of thing, or a control shows another text. */
    public fun kindChanged(e: KiteElement) { if (e.isConnected) { builder.kindChanged(e); dirty() } }

    // ---- Running ----

    /** Brings styles, boxes and places up to date. */
    public fun layout() {
        var rounds = 0
        while (true) {
            begin()?.finish()
            // Styles that ask for the size of a container can change now, and with them the size of another one.
            if (!containersMoved() || ++rounds > 6) break
        }
    }
    /** Starts a layout, or returns the one that is under way. Null when there is nothing to do. The caller calls [layout] after the last part. */
    public fun begin(): TreeLoop.Task<Unit>? {
        running?.let { if (!it.isDone) return it }
        styles.update()
        val v = styles.environment
        val w = v.width.units(); val h = v.height.units()
        val isMoved = w != width || h != height || fontVersion != fonts.version
        if (!isDirty && !isMoved && top != null) return null
        if (fontVersion != fonts.version) { if (fontVersion >= 0) { forgetText(); styles.fontsChanged(); styles.update() }; fontVersion = fonts.version }
        width = w; height = h
        TreeLoop.run { with(builder) { update() } }
        isDirty = false
        clock.now++
        val root = builder.root
        if (root == null) { top = null; topPiece = null; version++; return null }
        return TreeLoop.task {
            val engine = Engine(this, fonts, source, styles.isQuirks, w, h, hyphenator)
            val r = engine.layout(root, Space(root.direction, if (root.direction.isVertical) h else w, if (root.direction.isVertical) w else h, if (root.direction.isVertical) h else w, if (root.direction.isVertical) w else h, fixedInline = if (root.direction.isVertical) h else w, fixedBlock = if (root.direction.isVertical) w else h))
            boxesLaidOut = engine.count
            top = r.fragment
            place(r.fragment)
            version++
            running = null
        }.also { running = it }
    }
    /** A font arrived: every text has to be measured again. */
    private fun forgetText() {
        val stack = ArrayList<LayoutBox>(); builder.root?.let { stack.add(it) }
        while (stack.isNotEmpty()) { val b = stack.removeAt(stack.size - 1); b.memory.clear(); b.minMax = null; stack.addAll(b.children); b.marker?.let { stack.add(it) } }
        isDirty = true
    }
    private fun containersMoved(): Boolean {
        var moved = false
        for (e in containers.keys.toList()) {
            val new = contentSize(e)
            if (new == null) { containers.remove(e); continue }
            if (new != containers[e]) { containers[e] = new; styles.containerChanged(e); moved = true }
        }
        return moved
    }
    private fun contentSize(e: KiteElement): Pair<Double, Double>? {
        val b = builder.boxOf(e) ?: return null
        val f = b.firstFragment ?: return 0.0 to 0.0
        return (f.paddingWidth - f.padding.left - f.padding.right).atLeastZero().px to (f.paddingHeight - f.padding.top - f.padding.bottom).atLeastZero().px
    }

    /** Tells each box where it stands. A fragment that was there before keeps everything below it. */
    private fun place(f: BoxFragment) {
        val now = clock.now
        class Step(val fragment: Fragment, val x: Int, val y: Int, val parent: Piece?)
        val stack = ArrayList<Step>()
        stack.add(Step(f, 0, 0, null))
        while (stack.isNotEmpty()) {
            val s = stack.removeAt(stack.size - 1)
            val g = s.fragment
            var up = s.parent; var ox = 0; var oy = 0
            when (g) {
                is LineFragment -> { ox = s.x; oy = s.y }
                is TextFragment -> { put(Piece(g, g.box), s.x, s.y, s.parent, now); continue }
                is BoxFragment -> {
                    val old = g.box.pieces
                    if (old.size == 1 && old[0].fragment === g) { val p = old[0]; p.x = s.x; p.y = s.y; p.parent = s.parent; g.box.placedBy = now; if (s.parent == null) topPiece = p; continue }
                    val p = Piece(g, g.box)
                    put(p, s.x, s.y, s.parent, now)
                    if (s.parent == null) topPiece = p
                    up = p
                }
            }
            val c = g.children
            for (i in c.indices.reversed()) stack.add(Step(c[i].fragment, ox + c[i].x, oy + c[i].y, up))
        }
    }
    private fun put(p: Piece, x: Int, y: Int, parent: Piece?, now: Int) {
        p.x = x; p.y = y; p.parent = parent
        val b = p.box
        if (b.placedBy != now) { b.placedBy = now; b.pieces = listOf(p) } else b.pieces = (b.pieces as? ArrayList<Piece> ?: ArrayList(b.pieces)).also { it.add(p) }
    }

    // ---- Places ----

    public fun boxOf(e: KiteElement): LayoutBox? = builder.boxOf(e)
    internal fun textBox(t: KiteText): LayoutBox? = builder.boxOf(t)

    /** The scrolling box around [p], with the way to it. */
    public fun isScroller(p: Piece): Boolean = p.box.style.scrolls && p.box.kind != BoxKind.INLINE && p.fragment is BoxFragment
    public fun isFixedToWindow(p: Piece): Boolean = p.box.style.position == Position.FIXED && p.parent === topPiece

    /** How far `position: sticky` moves [p] now. */
    internal fun stickyOffset(p: Piece): Pair<Int, Int> {
        val st = p.box.style
        if (st.position != Position.STICKY || p.fragment !is BoxFragment) return 0 to 0
        val holder = p.parent ?: return 0 to 0
        // The place in the content of the next scrolling box.
        var x = p.x; var y = p.y
        var hx = 0; var hy = 0
        var up: Piece = holder
        while (up !== topPiece && !isScroller(up)) { val s = stickyOffset(up); x += up.x + s.first; y += up.y + s.second; hx += up.x + s.first; hy += up.y + s.second; up = up.parent ?: break }
        val f = up.fragment as? BoxFragment ?: return 0 to 0
        val isWindow = up === topPiece
        val viewW = if (isWindow) width else f.paddingWidth; val viewH = if (isWindow) height else f.paddingHeight
        val viewX = if (isWindow) scrollX else up.box.scrollX + f.border.left; val viewY = if (isWindow) scrollY else up.box.scrollY + f.border.top
        val h = holder.fragment as? BoxFragment ?: return 0 to 0
        val m = st.direction.let { d -> Sides.of(st.margins(d, h.paddingWidth), d) }
        val left = hx + h.border.left + h.padding.left; val top = hy + h.border.top + h.padding.top
        val right = hx + h.width - h.border.right - h.padding.right; val bottom = hy + h.height - h.border.bottom - h.padding.bottom
        var dx = 0; var dy = 0
        val l = st.inset(LEFT).of(viewW); val r = st.inset(RIGHT).of(viewW); val t = st.inset(TOP).of(viewH); val b = st.inset(BOTTOM).of(viewH)
        val w = p.fragment.width; val ht = p.fragment.height
        if (r != null) { val limit = viewX + viewW - r; if (x + w > limit) dx = maxOf(limit - (x + w), minOf(left + m.left - x, 0)) }
        if (l != null) { val limit = viewX + l; if (x + dx < limit) dx = minOf(limit - x, maxOf(right - m.right - w - x, 0)) }
        if (b != null) { val limit = viewY + viewH - b; if (y + ht > limit) dy = maxOf(limit - (y + ht), minOf(top + m.top - y, 0)) }
        if (t != null) { val limit = viewY + t; if (y + dy < limit) dy = minOf(limit - y, maxOf(bottom - m.bottom - ht - y, 0)) }
        return dx to dy
    }

    /** The transform of [p] around its origin, in its own border box, or null. */
    public fun transform(f: BoxFragment): Matrix? = if (f.box.kind == BoxKind.INLINE || !f.box.style.isTransformed) null else Matrix.of(f.box.css, 0.0, 0.0, f.width.px, f.height.px)
    public fun transform(p: Piece): Matrix? {
        if (p.box.kind == BoxKind.INLINE || p.fragment !is BoxFragment || !p.box.style.isTransformed) return null
        return Matrix.of(p.box.css, 0.0, 0.0, p.fragment.width.px, p.fragment.height.px)
    }

    /** The corners of a rectangle in the border box of [p], on the screen. */
    internal fun toWindow(p: Piece, x: Int, y: Int, w: Int, h: Int, usesTransforms: Boolean = true): Box = place(p, x, y, usesTransforms) { m, ax, ay ->
        if (m == null) Box(ax / 64.0, ay / 64.0, w.px, h.px) else corners(Matrix.translate(ax / 64.0, ay / 64.0) * m, 0.0, 0.0, w.px, h.px)
    }
    /** A place of the window in the border box of [e], from its padding edge or from its content, with all transforms undone. */
    public fun inside(e: KiteElement, x: Double, y: Double, content: Boolean = false): Pair<Double, Double>? {
        val p = builder.boxOf(e)?.pieces?.firstOrNull() ?: return null
        val f = p.fragment as? BoxFragment
        val dx = if (f == null) 0 else f.border.left + if (content) f.padding.left else 0
        val dy = if (f == null) 0 else f.border.top + if (content) f.padding.top else 0
        return place(p, dx, dy, true) { m, ax, ay -> if (m == null) x - ax / 64.0 to y - ay / 64.0 else (Matrix.translate(ax / 64.0, ay / 64.0) * m).inverse()?.map(x, y) }
    }
    private inline fun <T> place(p: Piece, x: Int, y: Int, usesTransforms: Boolean, use: (Matrix?, Long, Long) -> T): T {
        var ax = x.toLong(); var ay = y.toLong()
        var m: Matrix? = null
        var q: Piece? = p
        while (q != null) {
            val t = if (usesTransforms) transform(q) else null
            if (t != null) { m = t * (Matrix.translate(ax / 64.0, ay / 64.0).let { if (m == null) it else it * m!! }); ax = 0; ay = 0 }
            val s = stickyOffset(q)
            ax += q.x + s.first; ay += q.y + s.second
            val up = q.parent
            if (up == null || isFixedToWindow(q)) break
            if (up === topPiece) { ax -= scrollX; ay -= scrollY }
            else if (isScroller(up)) { ax -= up.box.scrollX; ay -= up.box.scrollY }
            q = up
        }
        return use(m, ax, ay)
    }
    private fun corners(m: Matrix, x: Double, y: Double, w: Double, h: Double): Box {
        var l = Double.POSITIVE_INFINITY; var t = Double.POSITIVE_INFINITY; var r = Double.NEGATIVE_INFINITY; var b = Double.NEGATIVE_INFINITY
        for (i in 0..3) { val q = m.map(if (i and 1 == 0) x else x + w, if (i and 2 == 0) y else y + h) ?: continue; l = minOf(l, q.first); r = maxOf(r, q.first); t = minOf(t, q.second); b = maxOf(b, q.second) }
        return if (l > r) Box(0.0, 0.0, 0.0, 0.0) else Box(l, t, r - l, b - t)
    }

    /** The border boxes of [e] in the window. An inline element has one for each line. */
    public fun rects(e: KiteElement): List<Box> {
        val b = builder.boxOf(e) ?: return emptyList()
        return b.pieces.map { toWindow(it, 0, 0, it.fragment.width, it.fragment.height) }
    }
    /** The rectangles around the characters from [from] to [to] of [t]. */
    public fun rects(t: KiteText, from: Int = 0, to: Int = t.data.length): List<Box> {
        val b = builder.boxOf(t) ?: return emptyList()
        val out = ArrayList<Box>()
        for (p in b.pieces) {
            val f = p.fragment as? TextFragment ?: continue
            if (f.isAdded) continue
            val r = f.range(from - b.textStart, to - b.textStart) ?: continue
            out.add(toWindow(p, r.x, r.y, r.width, r.height))
        }
        return out
    }

    public fun hasBox(e: KiteElement): Boolean = builder.boxOf(e)?.pieces?.isNotEmpty() == true
    /** The content box of [e] with its size, from the left and the top of the border box, or null when it has none. */
    public fun contentBox(e: KiteElement): Box? {
        val b = builder.boxOf(e) ?: return null
        val f = b.pieces.firstOrNull()?.fragment as? BoxFragment ?: return null
        if (b.kind == BoxKind.INLINE) return null
        return Box((f.border.left + f.padding.left).px, (f.border.top + f.padding.top).px, (f.paddingWidth - f.padding.left - f.padding.right).atLeastZero().px, (f.paddingHeight - f.padding.top - f.padding.bottom).atLeastZero().px)
    }
    /** The content box of [e] in the window. */
    public fun contentPlace(e: KiteElement): Box? {
        val p = builder.boxOf(e)?.pieces?.firstOrNull() ?: return null
        val f = p.fragment as? BoxFragment ?: return null
        return toWindow(p, f.border.left + f.padding.left, f.border.top + f.padding.top, (f.paddingWidth - f.padding.left - f.padding.right).atLeastZero(), (f.paddingHeight - f.padding.top - f.padding.bottom).atLeastZero())
    }
    /** Whether the box of [root] holds that of [e], by the blocks that contain them. */
    public fun isInside(e: KiteElement, root: KiteElement): Boolean {
        val r = builder.boxOf(root) ?: return false
        var p = builder.boxOf(e)?.pieces?.firstOrNull()?.parent
        while (p != null) { if (p.box === r) return true; p = p.parent }
        return false
    }
    /** What is left of [box], which belongs to [e] and stands in the window, after the boxes between it and [root] cut it. Null for nothing. */
    public fun clipped(e: KiteElement, box: Box, root: KiteElement?): Box? {
        val r = root?.let { builder.boxOf(it) }
        var p = builder.boxOf(e)?.pieces?.firstOrNull()?.parent
        var out = box
        while (p != null && p !== topPiece && p.box !== r) {
            val f = p.fragment
            val s = p.box.style
            if (f is BoxFragment && p.box.kind != BoxKind.INLINE && (s.clipsX || s.clipsY)) {
                val c = toWindow(p, f.border.left, f.border.top, f.paddingWidth, f.paddingHeight)
                val x = if (s.clipsX) maxOf(out.x, c.x) else out.x; val y = if (s.clipsY) maxOf(out.y, c.y) else out.y
                val right = if (s.clipsX) minOf(out.right, c.right) else out.right; val bottom = if (s.clipsY) minOf(out.bottom, c.bottom) else out.bottom
                if (right < x || bottom < y) return null
                out = Box(x, y, right - x, bottom - y)
            }
            p = p.parent
        }
        return out
    }
    /** The boxes around [e] that scroll, from the inside out, without the window. */
    public fun scrollers(e: KiteElement): List<KiteElement> {
        val out = ArrayList<KiteElement>()
        var q = builder.boxOf(e)?.pieces?.firstOrNull()
        while (q != null) { if (isFixedToWindow(q)) break; q = q.parent; if (q != null && q !== topPiece && isScroller(q)) q.box.element?.let { out.add(it) } }
        return out
    }
    /** A picture of a style arrived: list markers, `content` and shapes ask for its size again. */
    public fun pictureArrived() {
        if (!waitsForPictures) return
        waitsForPictures = false
        val stack = ArrayList<LayoutBox>(); builder.root?.let { stack.add(it) }
        while (stack.isNotEmpty()) {
            val b = stack.removeAt(stack.size - 1)
            if (b.css[P.LIST_STYLE_IMAGE] != Keyword.NONE || b.css[P.SHAPE_OUTSIDE] is UrlValue) b.element?.let { builder.kindChanged(it) }
            if (b.css[P.CONTENT] is UrlValue) { var e = b.element; var p = b.parent; while (e == null && p != null) { e = p.element; p = p.parent }; if (e != null) builder.kindChanged(e) }
            stack.addAll(b.children)
        }
        dirtyAll()
    }
    private var waitsForPictures = false
    /** Tells that the size of a picture was asked for before it was there. */
    public fun waitForPicture() { waitsForPictures = true }
    private fun dirtyAll() { isDirty = false; dirty() }

    /** The width and the height of the border box as `offsetWidth` tells them. */
    public fun offsetSize(e: KiteElement): Pair<Int, Int> {
        val b = builder.boxOf(e) ?: return 0 to 0
        if (b.pieces.isEmpty()) return 0 to 0
        if (b.kind == BoxKind.INLINE) { val r = plain(b.pieces); return snap(r.x, r.width) to snap(r.y, r.height) }
        val p = b.pieces[0]
        return snap(p.x, b.pieces.maxOf { it.fragment.width }) to snap(p.y, b.pieces.sumOf { it.fragment.height })
    }
    private fun snap(at: Int, size: Int): Int { val f = at and 63; return round(f + size) - round(f) }
    private fun round(v: Int) = floor(v / 64.0 + 0.5).toInt()
    /** The rectangle around all pieces, in the place of the page before scrolling and transforms. */
    private fun plain(all: List<Piece>): Rect { var r: Rect? = null; for (p in all) { val o = origin(p); val q = Rect(o.first, o.second, p.fragment.width, p.fragment.height); r = r?.covering(q) ?: q }; return r!! }
    private fun origin(p: Piece): Pair<Int, Int> { var x = 0; var y = 0; var q: Piece? = p; while (q != null) { val s = stickyOffset(q); x += q.x + s.first; y += q.y + s.second; q = q.parent }; return x to y }

    /** The element that `offsetLeft` counts from. */
    public fun offsetParent(e: KiteElement): KiteElement? {
        val b = builder.boxOf(e) ?: return null
        val root = styles.document.documentElement
        if (e === root || e.isHtml("body") && e.parent === root || b.style.position == Position.FIXED && b.pieces.firstOrNull()?.let { isFixedToWindow(it) } != false) return null
        var up = styles.flatParent(e)
        while (up != null) {
            val c = builder.boxOf(up)
            if (c != null && (c.style.isPositioned || c.style.holdsFixed)) return up
            if (up.isHtml("body") && up.parent === root) return up
            if (c != null && b.style.position == Position.STATIC && up.isHtml && (up.localName == "td" || up.localName == "th" || up.localName == "table")) return up
            if (c != null && c.css.zoom != b.css.zoom) return up
            up = styles.flatParent(up)
        }
        return null
    }
    public fun offsetPlace(e: KiteElement): Pair<Int, Int> {
        val p = builder.boxOf(e)?.pieces?.firstOrNull() ?: return 0 to 0
        if (e === styles.document.documentElement) return 0 to 0
        if (e.isHtml("body") && e.parent === styles.document.documentElement) return 0 to 0
        var (x, y) = origin(p)
        val parent = offsetParent(e)?.let { builder.boxOf(it) }
        val q = parent?.pieces?.firstOrNull()
        if (q != null && !(parent.element!!.isHtml("body") && !parent.style.isPositioned)) { val o = origin(q); x -= o.first; y -= o.second; (q.fragment as? BoxFragment)?.let { x -= it.border.left; y -= it.border.top } }
        return round(x) to round(y)
    }

    /** `clientLeft`, `clientTop`, `clientWidth` and `clientHeight`. */
    public fun client(e: KiteElement): IntArray {
        val b = builder.boxOf(e)
        if (isWindow(e)) return intArrayOf(0, 0, round(width.atLeastZero()), round(height.atLeastZero()))
        val p = b?.pieces?.firstOrNull() ?: return IntArray(4)
        val f = p.fragment as? BoxFragment ?: return IntArray(4)
        if (b.kind == BoxKind.INLINE) return IntArray(4)
        return intArrayOf(round(f.border.left), round(f.border.top), snap(p.x + f.border.left, f.paddingWidth), snap(p.y + f.border.top, f.paddingHeight))
    }
    /** Whether [e] stands for the window when a script asks about scrolling. */
    public fun isWindow(e: KiteElement): Boolean = e.parent is KiteDocument && !styles.isQuirks || styles.isQuirks && e.isHtml("body") && e.parent === styles.document.documentElement && !(builder.boxOf(e)?.style?.scrolls == true && builder.boxOf(styles.document.documentElement!!)?.style?.scrolls == true)

    /** The area that can be scrolled, in units: how far left and up, and how far right and down, from the padding box. */
    public fun scrollRange(b: LayoutBox?): Rect = overflowRange(b).let { if (b == null && showsWholeHeight) Rect(it.x, 0, it.width, 0) else it }
    /** The same, whatever the view shows. */
    public fun overflowRange(b: LayoutBox?): Rect {
        val f: BoxFragment; val w: Int; val h: Int; val d: Direction
        if (b == null) { f = top ?: return Rect(0, 0, 0, 0); w = width; h = height; d = f.box.direction } else { f = b.firstFragment ?: return Rect(0, 0, 0, 0); w = f.paddingWidth; h = f.paddingHeight; d = b.direction }
        val o = f.overflow ?: return Rect(0, 0, 0, 0)
        val l = o.x - f.border.left; val t = o.y - f.border.top; val r = o.right - f.border.left; val bt = o.bottom - f.border.top
        val starts = f.box.startSides()
        val toLeft = RIGHT in starts; val toTop = BOTTOM in starts
        return if (toLeft) Rect(minOf(l, 0), if (toTop) minOf(t, 0) else 0, maxOf(0, -minOf(l, 0)), if (toTop) maxOf(0, -minOf(t, 0)) else maxOf(0, bt - h)) else Rect(0, if (toTop) minOf(t, 0) else 0, maxOf(0, r - w), if (toTop) maxOf(0, -minOf(t, 0)) else maxOf(0, bt - h))
    }
    /** `scrollWidth` and `scrollHeight`. */
    public fun scrollSize(e: KiteElement): Pair<Int, Int> {
        if (isWindow(e)) { val r = overflowRange(null); return round(width + r.width) to round(height + r.height) }
        val b = builder.boxOf(e) ?: return 0 to 0
        if (b.kind == BoxKind.INLINE) return 0 to 0
        val p = b.pieces.firstOrNull() ?: return 0 to 0
        val f = p.fragment as? BoxFragment ?: return 0 to 0
        val r = scrollRange(b)
        return snap(p.x + f.border.left, f.paddingWidth + r.width) to snap(p.y + f.border.top, f.paddingHeight + r.height)
    }
    /** How far [e], or the window for null, is scrolled. */
    public fun scrolled(e: KiteElement?): Pair<Double, Double> { if (e == null) return scrollX.px to scrollY.px; val b = builder.boxOf(e) ?: return 0.0 to 0.0; if (!b.style.scrolls) { b.scrollX = 0; b.scrollY = 0 }; return b.scrollX.px to b.scrollY.px }
    /** Whether [e] has a box that scrolls. */
    public fun canScroll(e: KiteElement): Boolean = builder.boxOf(e)?.let { it.style.scrolls && it.kind != BoxKind.INLINE } == true
    /** Scrolls and returns whether something moved. */
    public fun scrollTo(e: KiteElement?, x: Double, y: Double): Boolean {
        val b = if (e == null) null else builder.boxOf(e) ?: return false
        if (b != null && !(b.style.scrolls && b.kind != BoxKind.INLINE)) return false
        val r = scrollRange(b)
        // Places to scroll to are whole pixels, so that text stays sharp.
        fun limit(v: Double, from: Int, by: Int) = v.units().coerceIn(from, from + by).let { if (it == from + by) it / 64 * 64 else round(it) * 64 }
        val nx = limit(x, r.x, r.width); val ny = limit(y, r.y, r.height)
        val moved: Boolean
        if (b == null) { moved = nx != scrollX || ny != scrollY; scrollX = nx; scrollY = ny } else { moved = nx != b.scrollX || ny != b.scrollY; b.scrollX = nx; b.scrollY = ny }
        return moved
    }

    /** What `getComputedStyle()` has to know about the box of [e], or null when there is none. */
    public fun resolved(e: KiteElement, pseudo: String? = null): ResolvedBox? {
        val m = builder.memory(e)
        val b = (when (pseudo) { null -> m.box; "before" -> m.before; "after" -> m.after; "marker" -> m.marker; else -> null }) ?: return null
        val p = b.pieces.firstOrNull() ?: return null
        val f = p.fragment as? BoxFragment ?: return null
        val s = b.style
        val pad = f.padding; val bord = f.border
        val w = if (s.isBorderBox) f.width else (f.width - pad.left - pad.right - bord.left - bord.right).atLeastZero()
        val h = if (s.isBorderBox) f.height else (f.height - pad.top - pad.bottom - bord.top - bord.bottom).atLeastZero()
        val up = p.parent?.fragment as? BoxFragment
        val base = up?.let { if (s.isOutOfFlow) it.paddingWidth else (it.paddingWidth - it.padding.left - it.padding.right).atLeastZero() } ?: width
        val baseH = up?.let { if (s.isOutOfFlow) it.paddingHeight else (it.paddingHeight - it.padding.top - it.padding.bottom).atLeastZero() } ?: height
        val margins = usedMargins(b, p, up, base)
        val inset = if (!s.isPositioned) null else insets(b, p, up, base, baseH)
        val tracks = f.extra as? Tracks
        return ResolvedBox(w.px, h.px, f.width.px, f.height.px, margins, listOf(pad.top.px, pad.right.px, pad.bottom.px, pad.left.px), inset, tracks?.columns, tracks?.rows, b.kind == BoxKind.INLINE, b.parent?.style?.inner.let { it == Inner.FLEX || it == Inner.GRID || it == Inner.OLD_BOX })
    }
    private fun usedMargins(b: LayoutBox, p: Piece, up: BoxFragment?, base: Int): List<Double> {
        val s = b.style
        val m = IntArray(4) { s.margin(it).orZero(base) }
        if (up != null && b.kind != BoxKind.INLINE) {
            val left = up.border.left + if (s.isOutOfFlow) 0 else up.padding.left; val right = up.width - up.border.right - if (s.isOutOfFlow) 0 else up.padding.right
            val top = up.border.top + if (s.isOutOfFlow) 0 else up.padding.top; val bottom = up.height - up.border.bottom - if (s.isOutOfFlow) 0 else up.padding.bottom
            fun auto(side: Int) = s.margin(side).isAuto
            fun inset(side: Int, of: Int) = if (s.isOutOfFlow) s.inset(side).orZero(of) else 0
            if (s.isOutOfFlow || up.box.style.inner != Inner.GRID && up.box.style.inner != Inner.FLEX) {
                if (auto(LEFT)) m[LEFT] = (p.x - left - inset(LEFT, base)).atLeastZero()
                if (auto(RIGHT)) m[RIGHT] = (right - p.x - p.fragment.width - inset(RIGHT, base)).atLeastZero()
                if (s.isOutOfFlow) { if (auto(TOP)) m[TOP] = (p.y - top - inset(TOP, bottom - top)).atLeastZero(); if (auto(BOTTOM)) m[BOTTOM] = (bottom - p.y - p.fragment.height - inset(BOTTOM, bottom - top)).atLeastZero() }
            } else for (side in 0..3) if (auto(side)) m[side] = (p.fragment as BoxFragment).autoMargins?.get(side) ?: 0
        }
        return m.map { it.px }
    }
    private fun insets(b: LayoutBox, p: Piece, up: BoxFragment?, base: Int, baseH: Int): List<Double>? {
        val s = b.style
        fun of(side: Int) = s.inset(side).of(if (side == LEFT || side == RIGHT) base else baseH)
        if (s.position == Position.RELATIVE) {
            val t = of(TOP) ?: of(BOTTOM)?.let { -it } ?: 0; val l = of(LEFT) ?: of(RIGHT)?.let { -it } ?: 0
            return listOf(t.px, (of(RIGHT) ?: -l).px, (of(BOTTOM) ?: -t).px, l.px)
        }
        if (s.position == Position.STICKY) return null
        up ?: return null
        val m = IntArray(4) { s.margin(it).orZero(base) }
        return listOf((of(TOP) ?: (p.y - up.border.top - m[TOP])).px, (of(RIGHT) ?: (up.width - up.border.right - p.x - p.fragment.width - m[RIGHT])).px, (of(BOTTOM) ?: (up.height - up.border.bottom - p.y - p.fragment.height - m[BOTTOM])).px, (of(LEFT) ?: (p.x - up.border.left - m[LEFT])).px)
    }
}

/** The sizes of the rows and columns of a grid, as a script reads them. */
internal class Tracks(val columns: CssValue?, val rows: CssValue?)
