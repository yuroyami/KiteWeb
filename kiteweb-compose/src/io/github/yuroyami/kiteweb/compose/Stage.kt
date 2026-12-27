@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.compose

import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.host.KiteWebPage
import io.github.yuroyami.kiteweb.host.PageView
import io.github.yuroyami.kiteweb.protocol.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import kotlin.math.max
import kotlin.math.min

/** The selection of the page, or its caret. The boxes are where they were when the page stood at [at]. */
internal class Marks(val text: String, val boxes: List<Rect>, val isCaret: Boolean, val isEditable: Boolean, val color: Int, val at: Offset)

/** What the viewport tag of a page wants. */
internal class ViewportTag(val width: Float?, val start: Float?, val least: Float, val most: Float, val mayZoom: Boolean) {
    companion object {
        /** Null for the width means the width of the view. */
        fun of(content: String?, isForeign: Boolean, isPhone: Boolean): ViewportTag {
            if (content == null) return ViewportTag(if (isForeign && isPhone) 980f else null, null, 0.25f, 5f, true)
            val all = content.lowercase().split(',', ';').mapNotNull { p -> val i = p.indexOf('='); if (i < 0) null else p.substring(0, i).trim() to p.substring(i + 1).trim() }.toMap()
            fun number(name: String): Float? = all[name]?.let { v -> Regex("^[+-]?[0-9]*\\.?[0-9]+").find(v)?.value?.toFloatOrNull() }
            val start = number("initial-scale")?.takeIf { it > 0 }?.coerceIn(0.1f, 10f)
            val width = number("width")?.takeIf { it > 0 }?.coerceIn(1f, 10000f)
            val least = number("minimum-scale")?.takeIf { it > 0 }?.coerceIn(0.1f, 10f) ?: 0.25f
            // A person can always make the text of a foreign page larger, as in the browsers of phones.
            val most = if (isForeign) 5f else number("maximum-scale")?.takeIf { it > 0 }?.coerceIn(0.1f, 10f) ?: 5f
            val may = isForeign || all["user-scalable"].let { it != "no" && it != "0" }
            return ViewportTag(if (!isPhone) null else width ?: if (start == null && "width" !in all) (if (isForeign) 980f else null) else null, start, least, max(least, most), may)
        }
    }
}

/** What a view shows of a page, and where it stands. All of it belongs to the UI thread but [receive] and [reset]. */
internal class Stage(val page: KiteWebPage) : PageView {
    /** A picture with the letters and bitmaps that it needs. */
    class Shown(val frame: SceneFrame, val painter: Painter)

    var shown by mutableStateOf<Shown?>(null); private set
    /** Grows when something moves, so the picture is drawn again without a new layout. */
    var moves by mutableIntStateOf(0)
    var marks by mutableStateOf<Marks?>(null)
    var input by mutableStateOf<FromPage.Input?>(null)
    var menu by mutableStateOf<FromPage.Menu?>(null)
    var heard by mutableStateOf<Heard?>(null)
    var cursor by mutableStateOf("default")
    /** Whether an element of the page wants the whole screen. */
    var isFull by mutableStateOf(false)
    /** The elements that the app fills, with the number of what it shows there. */
    var fills by mutableStateOf(emptyList<Fill>()); private set
    class Fill(val id: Int, val rule: Int, val media: Int = 0, val hasPicture: Boolean = false, val hasControls: Boolean = false, val fit: String = "") { var wanted: Size? = null
        /** A video without controls lets the page have the taps. */
        val takesHand get() = rule != -1 || hasControls
        fun isSame(o: Fill) = id == o.id && rule == o.rule && media == o.media && hasPicture == o.hasPicture && hasControls == o.hasControls && fit == o.fit }
    var zoom by mutableFloatStateOf(1f); private set
    /** The part of the window that a zoomed view shows begins here, in CSS pixels. */
    var look = Offset.Zero; private set

    private var assets = Assets()
    private val offsets = HashMap<Int, Offset>()
    private var lastScrolls = -1
    private var tag: ViewportTag? = null
    private var isStart = true

    // ---- Messages ----

    /** What the UI thread has to do, in order. */
    val inbox = Channel<() -> Unit>(Channel.UNLIMITED)
    val wants = Channel<Unit>(Channel.CONFLATED)
    var onTouched: (Int, Boolean) -> Unit = { _, _ -> }
    var onClipboard: (String) -> Unit = {}
    var onPaste: () -> Unit = {}
    var onLeave: (Boolean) -> Unit = {}
    private fun later(f: () -> Unit) { inbox.trySend(f) }

    override fun reset() = later {
        assets = Assets(); isFull = false; offsets.clear(); lastScrolls = -1; marks = null; input = null; menu = null; heard = null; fills = emptyList(); cursor = "default"; tag = null; isStart = true; look = Offset.Zero
    }
    override fun receive(message: FromPage) {
        // What takes long happens here, on the thread of the engine.
        when (message) {
            is FromPage.WantFrame -> wants.trySend(Unit)
            is FromPage.Paint -> { val f = SceneFrame.of(message.list); later { take(f) } }
            is FromPage.Outlines -> { val o = Assets.Outlines(message.font, message.em, message.list); later { assets.add(o) } }
            is FromPage.Pixels -> { val b = bitmapOf(message.columns, message.rows, message.pixels); later { assets.pictures[message.id] = b } }
            is FromPage.Forget -> later { for (n in message.pictures.split(',')) assets.pictures.remove(n.toIntOrNull() ?: continue) }
            is FromPage.Touched -> later { onTouched(message.id, message.isTaken) }
            is FromPage.Selected -> { val m = marks(message); later { marks = m?.let { Marks(it.text, it.boxes, it.isCaret, it.isEditable, it.color, offsetOf(0)) } } }
            is FromPage.Input -> later { val isNew = message.isActive && input?.isActive != true; input = message; if (isNew) uncover() }
            is FromPage.Reading -> { val h = Heard.of(message.json); later { heard = h } }
            is FromPage.Menu -> later { menu = message }
            is FromPage.Slots -> { val l = runCatching { Json.parseToJsonElement(message.json).jsonArray.map { it.jsonArray.let { p -> if (p.size < 6) Fill(p[0].jsonPrimitive.int, p[1].jsonPrimitive.int, p.getOrNull(2)?.jsonPrimitive?.int ?: 0) else Fill(p[0].jsonPrimitive.int, -1, p[2].jsonPrimitive.int, p[3].jsonPrimitive.int != 0, p[4].jsonPrimitive.int != 0, p[5].jsonPrimitive.content) } } }.getOrNull().orEmpty()
                later { val old = fills; fills = l.map { n -> old.firstOrNull { it.isSame(n) } ?: n }; moves++ } }
            is FromPage.Fullscreen -> later { isFull = message.isOn }
            is FromPage.Cursor -> later { cursor = message.name }
            is FromPage.Clipboard -> later { onClipboard(message.text) }
            is FromPage.WantPaste -> later { onPaste() }
            is FromPage.LeaveFocus -> later { onLeave(message.isForward) }
            is FromPage.ViewportTag -> if (!page.isFramed) later { tag = ViewportTag.of(message.content, page.state.value.isForeign, isPhone); measure() }
            else -> Unit
        }
    }
    private fun marks(m: FromPage.Selected): Marks? = runCatching {
        val o = Json.parseToJsonElement(m.boxes).jsonObject
        val boxes = o["boxes"]!!.jsonArray.map { b -> val n = b.jsonArray.map { it.jsonPrimitive.float }; Rect(n[0], n[1], n[2], n[3]) }
        if (boxes.isEmpty()) null else Marks(m.text, boxes, o["isCaret"]!!.jsonPrimitive.boolean, o["isEditable"]!!.jsonPrimitive.boolean, o["color"]!!.jsonPrimitive.int, Offset.Zero)
    }.getOrNull()

    private fun take(f: SceneFrame) {
        // A script has scrolled, so its places count.
        if (f.scrolls != lastScrolls) { offsets.clear(); lastScrolls = f.scrolls }
        shown = Shown(f, Painter(assets)); moves++
    }

    // ---- Sizes ----

    private var size = Size.Zero
    private var density = 1f; private var windowHeight: Float? = null; private var settings = "{}"; private var screen = Size.Zero
    /** The width of the page's window in CSS pixels. */
    var layoutWidth = 0f; private set
    private var layoutHeight = 0f
    /** The scale at which the whole width of the window fits the view. */
    private val fit: Float get() = if (layoutWidth > 0) size.width / density / layoutWidth else 1f
    /** Pixels of the screen for one CSS pixel. */
    val scale: Float get() = density * zoom
    val matrix: FloatArray get() = scale(scale, scale, -look.x * scale, -look.y * scale)

    /** The view is [size] pixels large. [windowHeight] is what `vh` means, when the view is as high as the page. */
    fun resize(size: Size, density: Float, windowHeight: Float?, screen: Size, settings: String) {
        if (this.size == size && this.density == density && this.windowHeight == windowHeight && this.settings == settings && this.screen == screen) return
        this.size = size; this.density = density; this.windowHeight = windowHeight; this.settings = settings; this.screen = screen
        measure()
    }
    private var sent: ToPage.Viewport? = null
    private fun measure() {
        if (size.width <= 0 || size.height <= 0) return
        val t = tag ?: if (page.isFramed) ViewportTag(null, 1f, 1f, 1f, false) else ViewportTag.of(if (page.state.value.isForeign) null else "", page.state.value.isForeign, isPhone)
        val dp = size.width / density
        layoutWidth = t.width ?: dp
        layoutHeight = (windowHeight ?: size.height) / density / fit
        if (isStart) { zoom = (t.start ?: fit).coerceIn(least, most); if (tag != null) isStart = false } else zoom = zoom.coerceIn(least, most)
        look = bound(look)
        val v = ToPage.Viewport(layoutWidth, layoutHeight, density, screen.width / density, screen.height / density, settings)
        if (sent.let { it == null || it.width != v.width || it.height != v.height || it.density != v.density || it.settings != v.settings || it.screenWidth != v.screenWidth || it.screenHeight != v.screenHeight }) { sent = v; page.send(v) }
        moves++
    }
    /** Tells the page its size again, for example because it is a new one. */
    fun attached() { sent = null; measure() }
    private val least: Float get() = max(fit, tag?.least?.takeIf { tag?.width != null } ?: 0f)
    private val most: Float get() = max(least, tag?.most ?: 5f)
    val mayZoom: Boolean get() = tag?.mayZoom ?: true

    /** The height of the page in pixels, for a view that is as high as its page. */
    val pageHeight: Float get() = shown?.frame?.let { it.pageHeight * scale } ?: 0f

    /** How much of the window the view shows, in CSS pixels. */
    private val visible: Size get() = Size(size.width / scale, max(1f, size.height - covered) / scale)
    /** How many pixels the keyboard of the system takes at the bottom. The page keeps its size, and what is seen of it gets smaller. */
    private var covered = 0f
    fun cover(pixels: Float) {
        if (pixels == covered) return
        val grows = pixels > covered; covered = pixels; look = bound(look); looked()
        if (grows) uncover()
    }
    /** Brings the field that takes the text above the keyboard. */
    fun uncover() {
        val f = input?.takeIf { it.isActive } ?: return
        if (covered <= 0) return
        val bottom = toView(Offset(f.x, f.y + f.height)).y; val top = toView(Offset(f.x, f.y)).y; val room = size.height - covered; val gap = 12 * density
        val by = min(bottom + gap - room, top - gap)
        if (by > 0) scroll(listOf(0), Offset(0f, -by))
    }
    private fun bound(o: Offset): Offset = Offset(o.x.coerceIn(0f, max(0f, layoutWidth - visible.width)), o.y.coerceIn(0f, max(0f, layoutHeight - visible.height)))
    fun toCss(p: Offset): Offset = Offset(p.x / scale + look.x, p.y / scale + look.y)
    fun toView(p: Offset): Offset = Offset((p.x - look.x) * scale, (p.y - look.y) * scale)

    /** Zooms by [factor], so that what is at [center] of the view stays there. */
    fun zoomBy(factor: Float, center: Offset) {
        val at = toCss(center); val new = (zoom * factor).coerceIn(least, most)
        if (new == zoom) return
        zoom = new; look = bound(Offset(at.x - center.x / scale, at.y - center.y / scale)); looked()
    }
    private fun looked() { moves++; val v = visible; page.send(ToPage.Visual(look.x, look.y, min(v.width, layoutWidth), min(v.height, layoutHeight), zoom / fit)) }

    // ---- Scrolling ----

    fun offsetOf(id: Int): Offset { offsets[id]?.let { return it }; val s = shown?.frame?.scene?.spaces?.firstOrNull { it is SceneSpace.Scroll && it.id == id } as? SceneSpace.Scroll; return if (s == null) Offset.Zero else Offset(s.x, s.y) }
    fun place(s: SceneSpace.Scroll): Offset? = offsets[s.id]?.let { Offset(it.x.coerceIn(s.minX, max(s.minX, s.maxX)), it.y.coerceIn(s.minY, max(s.minY, s.maxY))) }
    fun places(scene: Scene): Places = Places(scene, matrix, ::place)

    /** The boxes that a scroll at [p] moves, from the inside to the outside. The window is the last one. */
    fun chain(p: Offset): List<Int> {
        val f = shown?.frame ?: return emptyList(); val scene = f.scene; val at = places(scene)
        val inside = HashMap<Int, Boolean>()
        fun isIn(space: Int, id: Int): Boolean { var x = space; var n = 0; while (x >= 0 && n++ < 10_000) { if (x == id) return true; x = scene.spaces[x].parent }; return false }
        // The last thing that was drawn there. What it covers does not scroll.
        val top = scene.chunks.indexOfLast { c -> !at.isAway(c.space) && at.inside(c.space, p)?.let { q -> c.items.any { covers(it, q) } } == true }
        val out = ArrayList<Int>()
        for (i in scene.spaces.indices.reversed()) {
            val s = scene.spaces[i] as? SceneSpace.Scroll ?: continue
            if (s.id == 0) continue
            val q = at.inside(s.parent, p) ?: continue
            if (q.x < s.port.left || q.x >= s.port.right || q.y < s.port.top || q.y >= s.port.bottom) continue
            if (s.maxX <= s.minX && s.maxY <= s.minY) continue
            // A box inside of another one has to be seen through that one.
            var x = s.parent; var ok = true
            while (x >= 0) { val o = scene.spaces[x]; if (o is SceneSpace.Scroll && o.id != 0 && inside.getOrPut(x) { at.inside(o.parent, p)?.let { it.x >= o.port.left && it.x < o.port.right && it.y >= o.port.top && it.y < o.port.bottom } == true } == false) { ok = false; break }; x = o.parent }
            if (!ok) continue
            val last = scene.chunks.indexOfLast { isIn(it.space, i) }
            if (last >= 0 && top > last && !isIn(scene.chunks[top].space, i) && scene.chunks[top].clip != scene.chunks[last].clip) continue
            // Only boxes around the first one go on with its scroll.
            if (out.isNotEmpty() && !isIn(out.last(), i)) continue
            out.add(i)
        }
        val ids = ArrayList<Int>(); for (i in out) { val s = scene.spaces[i] as SceneSpace.Scroll; ids.add(s.id); if (s.flags and 1 != 0) return ids }
        ids.add(0); return ids
    }
    private fun covers(i: SceneItem, q: Offset): Boolean {
        val b = when (i) { is SceneItem.Fill -> { if ((i.brush as? SceneBrush.Flat)?.argb?.ushr(24) == 0) return false; i.shape as? SceneShape.Box ?: return false }; is SceneItem.Image -> i.box; is SceneItem.Slot -> i.box; else -> return false }
        return q.x >= b.left && q.x < b.right && q.y >= b.top && q.y < b.bottom
    }
    /** Whether the topmost thing at [p] is a composable of the app. */
    fun isApps(p: Offset): Boolean {
        if (fills.isEmpty()) return false
        val f = shown?.frame ?: return false; val at = places(f.scene)
        for (c in f.scene.chunks.asReversed()) { val q = if (at.isAway(c.space)) null else at.inside(c.space, p); if (q != null) for (i in c.items.asReversed()) if (covers(i, q)) return i is SceneItem.Slot && fills.any { it.id == i.id && it.takesHand } && slotPlaces(size).any { it.id == i.id && it.shows(p) } }
        return false
    }
    /** Tells the page how large the composable at [fill] would like to be, in CSS pixels. */
    fun want(fill: Fill, size: Size) { if (fill.wanted != size) { fill.wanted = size; page.send(ToPage.Slot(fill.id, size.width, size.height)) } }

    /** Whether the scroll of the window ends here even when nothing is left, because the page says so. */
    val keepsScroll: Boolean get() = (window?.flags ?: 0) and 1 != 0
    /** How far down the window can go, in CSS pixels. */
    val highest: Float get() = window?.maxY ?: 0f
    private val window: SceneSpace.Scroll? get() = shown?.frame?.scene?.spaces?.firstOrNull { it is SceneSpace.Scroll && it.id == 0 } as? SceneSpace.Scroll

    /** Moves the content of the boxes in [chain] by [by] pixels, and gives back what it used. Down and right are positive, as a finger goes. */
    fun scroll(chain: List<Int>, by: Offset): Offset {
        var restX = -by.x / scale; var restY = -by.y / scale
        val scene = shown?.frame?.scene ?: return Offset.Zero
        for (id in chain) {
            if (restX == 0f && restY == 0f) break
            if (id == 0) {
                val to = bound(look + Offset(restX, restY)); val d = to - look
                if (d != Offset.Zero) { look = to; restX -= d.x; restY -= d.y; looked() }
            }
            val s = scene.spaces.firstOrNull { it is SceneSpace.Scroll && it.id == id } as? SceneSpace.Scroll ?: continue
            val old = place(s) ?: Offset(s.x, s.y)
            val new = Offset((old.x + restX).coerceIn(s.minX, max(s.minX, s.maxX)), (old.y + restY).coerceIn(s.minY, max(s.minY, s.maxY)))
            if (new == old) continue
            offsets[id] = new; restX -= new.x - old.x; restY -= new.y - old.y
            page.send(ToPage.Scroll(id, new.x, new.y)); moves++
        }
        return Offset(by.x + restX * scale, by.y + restY * scale)
    }

    /** The first box of [chain] that can rest only at certain places. A box that does not snap comes first when it still moves. */
    fun snapper(chain: List<Int>): Int? {
        val scene = shown?.frame?.scene ?: return null
        for (id in chain) { val s = scene.spaces.firstOrNull { it is SceneSpace.Scroll && it.id == id } as? SceneSpace.Scroll ?: continue; if (s.flags and 8 != 0) return id; if (s.maxX > s.minX || s.maxY > s.minY) return null }
        return null
    }
    /** How far box [id] goes in CSS pixels until it rests, when it began at [start] and would go on by [far]. */
    fun settle(id: Int, start: Offset, far: Offset, isMoving: Boolean): Offset? {
        val s = shown?.frame?.scene?.spaces?.firstOrNull { it is SceneSpace.Scroll && it.id == id } as? SceneSpace.Scroll ?: return null
        val now = place(s) ?: Offset(s.x, s.y)
        fun axis(list: FloatArray, port: Float, at: Float, from: Float, by: Float, lo: Float, hi: Float): Float {
            val end = (at + by).coerceIn(lo, max(lo, hi)); val way = if (!isMoving) 0 else if (end - from > 1) 1 else if (end - from < -1) -1 else 0
            return (Snaps.choose(list, port, end, from, way) ?: end) - at
        }
        val o = Offset(axis(s.snapX, s.port.right - s.port.left, now.x, start.x, far.x, s.minX, s.maxX), axis(s.snapY, s.port.bottom - s.port.top, now.y, start.y, far.y, s.minY, s.maxY))
        return if (o.getDistance() < 0.5f) Offset.Zero else o
    }

    /** What a finger may do at [p]: 1 a script may take it, 2 no scrolling sideways, 4 none up and down, 8 no zoom. */
    fun flags(p: Offset): Int { val f = shown?.frame ?: return 0; val at = places(f.scene); var n = 0; for (r in f.regions) { val q = at.inside(r.space, p) ?: continue; if (q.x >= r.box.left && q.x < r.box.right && q.y >= r.box.top && q.y < r.box.bottom) n = n or r.flags }; return n }
}
