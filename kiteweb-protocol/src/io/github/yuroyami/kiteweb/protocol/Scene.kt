package io.github.yuroyami.kiteweb.protocol

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

// The picture of a page as it crosses the border: flat tables of numbers that a view can draw without knowing the page.
// Lengths are CSS pixels. Reading checks every number that names something, so a wrong scene throws and never draws.

/** An outline: a box whose corners can be round, or a path. */
@InternalKiteWebApi
public sealed class SceneShape {
    /** [radii] holds x and y for each corner: top left, top right, bottom right, bottom left. */
    public class Box(public val left: Float, public val top: Float, public val right: Float, public val bottom: Float, public val radii: FloatArray? = null) : SceneShape() {
        public val width: Float get() = right - left
        public val height: Float get() = bottom - top
        public val isEmpty: Boolean get() = !(right > left && bottom > top)
    }
    /** [verbs]: 0 move, 1 line, 2 a curve with one control point, 3 with two, 4 close. */
    public class Outline(public val verbs: ByteArray, public val points: FloatArray, public val isEvenOdd: Boolean) : SceneShape()
}

/** What fills a shape. [tile] is 0 for the last colour, 1 for again, 2 for back and forth. A matrix has six numbers. */
@InternalKiteWebApi
public sealed class SceneBrush {
    public class Flat(public val argb: Int) : SceneBrush()
    public class Linear(public val x0: Float, public val y0: Float, public val x1: Float, public val y1: Float, public val offsets: FloatArray, public val colors: IntArray, public val tile: Int, public val matrix: FloatArray?) : SceneBrush()
    public class Radial(public val fx: Float, public val fy: Float, public val fr: Float, public val cx: Float, public val cy: Float, public val r: Float, public val offsets: FloatArray, public val colors: IntArray, public val tile: Int, public val matrix: FloatArray?) : SceneBrush()
    /** [angle] in degrees, where 0 is up. */
    public class Sweep(public val cx: Float, public val cy: Float, public val angle: Float, public val offsets: FloatArray, public val colors: IntArray) : SceneBrush()
    public class Tiles(public val picture: Int, public val x: Float, public val y: Float, public val width: Float, public val height: Float, public val stepX: Float, public val stepY: Float, public val isSmooth: Boolean, public val matrix: FloatArray?) : SceneBrush()
}

/** A pen. [cap]: 0 butt, 1 round, 2 square. [join]: 0 miter, 1 round, 2 bevel. */
@InternalKiteWebApi
public class ScenePen(public val width: Float, public val cap: Int, public val join: Int, public val miter: Float, public val dashes: FloatArray?, public val phase: Float)

@InternalKiteWebApi
public sealed class SceneItem {
    public class Fill(public val shape: SceneShape, public val brush: SceneBrush, public val isSmooth: Boolean) : SceneItem()
    /** With [isFixed] the pen keeps its width on the screen. */
    public class Stroke(public val shape: SceneShape.Outline, public val pen: ScenePen, public val brush: SceneBrush, public val isFixed: Boolean) : SceneItem()
    /** Glyphs on the baseline. [turns] are quarters, clockwise. [bold] makes the letters wider, [sigma] blurs them. */
    public class Glyphs(
        public val font: Int, public val size: Float, public val ids: IntArray, public val xs: FloatArray, public val ys: FloatArray, public val brush: SceneBrush,
        public val turns: Int, public val isSlanted: Boolean, public val bold: Float, public val pen: ScenePen?, public val sigma: Float, public val matrix: FloatArray?,
    ) : SceneItem()
    /** The part ([sx], [sy], [sw], [sh]) of a picture, in parts of its size from 0 to 1, in [box]. */
    public class Image(public val picture: Int, public val sx: Float, public val sy: Float, public val sw: Float, public val sh: Float, public val box: SceneShape.Box, public val isSmooth: Boolean) : SceneItem()
    /** A drawing of its own, cut by [box] when there is one, and moved by [matrix]. */
    public class Drawing(public val scene: Scene, public val box: SceneShape.Box?, public val matrix: FloatArray) : SceneItem()
    public class Shadow(public val shape: SceneShape.Box, public val sigma: Float, public val argb: Int, public val cut: SceneShape.Box, public val isInner: Boolean) : SceneItem()
    /** A place that the app fills. */
    public class Slot(public val id: Int, public val box: SceneShape.Box) : SceneItem()
}

/** A place where coordinates start anew. [parent] is the number of an earlier one, or -1. */
@InternalKiteWebApi
public sealed class SceneSpace(public val parent: Int) {
    /** [matrix] has sixteen numbers, column by column. */
    public class Transform(parent: Int, public val matrix: FloatArray, public val keepsDepth: Boolean, public val hidesBack: Boolean) : SceneSpace(parent)
    /** [id] names the box for messages. 0 is the window. [flags]: 1 the scroll ends here (`overscroll-behavior`), 2 no scrolling by fingers sideways, 4 none up and down, 8 snaps. [snapX] and [snapY] are lists for [Snaps]. */
    public class Scroll(parent: Int, public val id: Int, public val x: Float, public val y: Float, public val minX: Float, public val minY: Float, public val maxX: Float, public val maxY: Float, public val port: SceneShape.Box, public val flags: Int, public val snapX: FloatArray, public val snapY: FloatArray) : SceneSpace(parent)
    /** `position: sticky`. [rule] is the number of its rule. */
    public class Sticky(parent: Int, public val rule: Int) : SceneSpace(parent)
}

/** What holds a sticky box. A side without a limit is not a number. [scroller] is a space, or -1. [outer] is the rule of a sticky box around it. */
@InternalKiteWebApi
public class SceneSticky(
    public val scroller: Int, public val viewWidth: Float, public val viewHeight: Float, public val box: SceneShape.Box, public val area: SceneShape.Box,
    public val top: Float, public val right: Float, public val bottom: Float, public val left: Float, public val outer: Int,
)

/** Cuts what is drawn. The shapes together make one hole. */
@InternalKiteWebApi
public class SceneClip(public val parent: Int, public val space: Int, public val shapes: List<SceneShape>)

@InternalKiteWebApi
public sealed class SceneFilter {
    public class Blur(public val x: Float, public val y: Float) : SceneFilter()
    /** Twenty numbers: four rows for red, green, blue and alpha, each with four factors and an addend from 0 to 1. */
    public class Colors(public val matrix: FloatArray) : SceneFilter()
    public class Shadow(public val dx: Float, public val dy: Float, public val sigma: Float, public val argb: Int) : SceneFilter()
}

/** Draws a group into a layer of its own first. [blend] is the number of a mode of [SceneBlend]. */
@InternalKiteWebApi
public class SceneLayer(
    public val parent: Int, public val space: Int, public val clip: Int, public val opacity: Float, public val blend: Int,
    public val filters: List<SceneFilter>, public val backdrop: List<SceneFilter>, public val backdropBox: SceneShape.Box?, public val masks: List<SceneMask>,
)
@InternalKiteWebApi
public class SceneMask(public val scene: Scene, public val isLuminance: Boolean)

/** Items that share their space, clip and layer, as numbers or -1. */
@InternalKiteWebApi
public class SceneChunk(public val space: Int, public val clip: Int, public val layer: Int, public val items: List<SceneItem>)

/** A drawing. */
@InternalKiteWebApi
public class Scene(public val spaces: List<SceneSpace>, public val rules: List<SceneSticky>, public val clips: List<SceneClip>, public val layers: List<SceneLayer>, public val chunks: List<SceneChunk>) {
    public companion object {
        public val EMPTY: Scene = Scene(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        /** The names of the blend modes by their number. */
        public val BLENDS: List<String> = listOf("normal", "multiply", "screen", "overlay", "darken", "lighten", "color-dodge", "color-burn", "hard-light", "soft-light", "difference", "exclusion", "hue", "saturation", "color", "luminosity", "plus-lighter")
    }
}

/** A place where a finger can do something else than scroll: 1 a script may stop the scroll, 2 no scrolling sideways, 4 none up and down, 8 no zoom, and the ways in which no scroll can begin: 16 to the left, 32 to the right, 64 up, 128 down. */
@InternalKiteWebApi
public class SceneRegion(public val space: Int, public val box: SceneShape.Box, public val flags: Int)

/** Everything a view shows between two messages. */
@InternalKiteWebApi
public class SceneFrame(
    /** Grows when a script scrolled. The view then takes the places of the scrollers over from the frame. */
    public val scrolls: Int,
    public val width: Float, public val height: Float, public val pageWidth: Float, public val pageHeight: Float, public val background: Int,
    /** The part of the page that has content, from top to bottom. */
    public val from: Float, public val to: Float,
    public val scene: Scene, public val regions: List<SceneRegion>,
) {
    public fun toBytes(): ByteArray = ByteWriter(4096).also { SceneWriter(it).frame(this) }.toByteArray()
    public companion object {
        /** Throws [ProtocolException] for a frame that is not right. */
        public fun of(bytes: ByteArray): SceneFrame { val r = ByteReader(bytes); val f = SceneReader(r).frame(); if (!r.isAtEnd) throw ProtocolException("a frame is too long"); return f }
    }
}

private class SceneWriter(private val o: ByteWriter) {
    fun frame(f: SceneFrame) {
        o.int(f.scrolls); o.float(f.width); o.float(f.height); o.float(f.pageWidth); o.float(f.pageHeight); o.int(f.background); o.float(f.from); o.float(f.to)
        scene(f.scene)
        o.list(f.regions) { int(it.space); box(it.box); byte(it.flags) }
    }
    fun scene(s: Scene) {
        o.list(s.spaces) { x ->
            int(x.parent)
            when (x) {
                is SceneSpace.Transform -> { byte(0); floats(x.matrix); byte((if (x.keepsDepth) 1 else 0) or (if (x.hidesBack) 2 else 0)) }
                is SceneSpace.Scroll -> { byte(1); int(x.id); float(x.x); float(x.y); float(x.minX); float(x.minY); float(x.maxX); float(x.maxY); box(x.port); byte(x.flags); floats(x.snapX); floats(x.snapY) }
                is SceneSpace.Sticky -> { byte(2); int(x.rule) }
            }
        }
        o.list(s.rules) { r -> int(r.scroller); float(r.viewWidth); float(r.viewHeight); box(r.box); box(r.area); float(r.top); float(r.right); float(r.bottom); float(r.left); int(r.outer) }
        o.list(s.clips) { c -> int(c.parent); int(c.space); list(c.shapes) { shape(it) } }
        o.list(s.layers) { l ->
            int(l.parent); int(l.space); int(l.clip); float(l.opacity); byte(l.blend); list(l.filters) { filter(it) }; list(l.backdrop) { filter(it) }
            flag(l.backdropBox != null); l.backdropBox?.let { box(it) }
            list(l.masks) { flag(it.isLuminance); scene(it.scene) }
        }
        o.list(s.chunks) { c -> int(c.space); int(c.clip); int(c.layer); list(c.items) { item(it) } }
    }
    private fun filter(f: SceneFilter) { when (f) { is SceneFilter.Blur -> { o.byte(0); o.float(f.x); o.float(f.y) }; is SceneFilter.Colors -> { o.byte(1); o.floats(f.matrix) }; is SceneFilter.Shadow -> { o.byte(2); o.float(f.dx); o.float(f.dy); o.float(f.sigma); o.int(f.argb) } } }
    private fun box(b: SceneShape.Box) { o.float(b.left); o.float(b.top); o.float(b.right); o.float(b.bottom); o.flag(b.radii != null); b.radii?.let { for (i in 0..7) o.float(it[i]) } }
    private fun shape(s: SceneShape) { when (s) { is SceneShape.Box -> { o.byte(0); box(s) }; is SceneShape.Outline -> { o.byte(1); outline(s) } } }
    private fun outline(s: SceneShape.Outline) { o.bytes(s.verbs); o.floats(s.points); o.flag(s.isEvenOdd) }
    private fun matrix(m: FloatArray?) { o.flag(m != null); if (m != null) for (i in 0..5) o.float(m[i]) }
    private fun pen(p: ScenePen) { o.float(p.width); o.byte(p.cap or (p.join shl 2)); o.float(p.miter); o.flag(p.dashes != null); p.dashes?.let { o.floats(it) }; o.float(p.phase) }
    private fun brush(b: SceneBrush) {
        when (b) {
            is SceneBrush.Flat -> { o.byte(0); o.int(b.argb) }
            is SceneBrush.Linear -> { o.byte(1); o.float(b.x0); o.float(b.y0); o.float(b.x1); o.float(b.y1); o.floats(b.offsets); o.ints(b.colors); o.byte(b.tile); matrix(b.matrix) }
            is SceneBrush.Radial -> { o.byte(2); o.float(b.fx); o.float(b.fy); o.float(b.fr); o.float(b.cx); o.float(b.cy); o.float(b.r); o.floats(b.offsets); o.ints(b.colors); o.byte(b.tile); matrix(b.matrix) }
            is SceneBrush.Sweep -> { o.byte(3); o.float(b.cx); o.float(b.cy); o.float(b.angle); o.floats(b.offsets); o.ints(b.colors) }
            is SceneBrush.Tiles -> { o.byte(4); o.int(b.picture); o.float(b.x); o.float(b.y); o.float(b.width); o.float(b.height); o.float(b.stepX); o.float(b.stepY); o.flag(b.isSmooth); matrix(b.matrix) }
        }
    }
    private fun item(i: SceneItem) {
        when (i) {
            is SceneItem.Fill -> { o.byte(0); shape(i.shape); brush(i.brush); o.flag(i.isSmooth) }
            is SceneItem.Stroke -> { o.byte(1); outline(i.shape); pen(i.pen); brush(i.brush); o.flag(i.isFixed) }
            is SceneItem.Glyphs -> {
                o.byte(2); o.int(i.font); o.float(i.size); o.ints(i.ids); o.floats(i.xs); o.floats(i.ys); brush(i.brush); o.byte(i.turns or (if (i.isSlanted) 4 else 0)); o.float(i.bold)
                o.flag(i.pen != null); i.pen?.let { pen(it) }; o.float(i.sigma); matrix(i.matrix)
            }
            is SceneItem.Image -> { o.byte(3); o.int(i.picture); o.float(i.sx); o.float(i.sy); o.float(i.sw); o.float(i.sh); box(i.box); o.flag(i.isSmooth) }
            is SceneItem.Drawing -> { o.byte(4); scene(i.scene); o.flag(i.box != null); i.box?.let { box(it) }; matrix(i.matrix) }
            is SceneItem.Shadow -> { o.byte(5); box(i.shape); o.float(i.sigma); o.int(i.argb); box(i.cut); o.flag(i.isInner) }
            is SceneItem.Slot -> { o.byte(6); o.int(i.id); box(i.box) }
        }
    }
}

private class SceneReader(private val r: ByteReader) {
    private var depth = 0
    private fun fail(what: String): Nothing = throw ProtocolException("a frame with $what")
    /** The number of an earlier thing of a table with [size] things, or -1. */
    private fun index(size: Int): Int = r.int().also { if (it < -1 || it >= size) fail("a wrong number") }
    /** A length. Nothing is drawn beyond the places that a drawing library can hold. */
    private fun len(): Float { val v = r.float(); return if (v.isNaN()) 0f else v.coerceIn(-1e7f, 1e7f) }

    fun frame(): SceneFrame {
        val scrolls = r.int(); val w = len(); val h = len(); val pw = len(); val ph = len(); val bg = r.int(); val from = len(); val to = len()
        val s = scene()
        return SceneFrame(scrolls, w, h, pw, ph, bg, from, to, s, r.list { SceneRegion(index(s.spaces.size), box(), byte()) })
    }
    fun scene(): Scene {
        if (++depth > 24) fail("too many drawings inside each other")
        val spaces = ArrayList<SceneSpace>(); val sticky = ArrayList<Int>()
        repeat(r.count()) { i ->
            val p = index(i)
            spaces.add(when (r.byte()) {
                0 -> SceneSpace.Transform(p, r.floats().also { if (it.size != 16) fail("a wrong matrix") }, false, false).let { t -> val f = r.byte(); SceneSpace.Transform(p, t.matrix, f and 1 != 0, f and 2 != 0) }
                1 -> SceneSpace.Scroll(p, r.int(), len(), len(), len(), len(), len(), len(), box(), r.byte(), r.floats(), r.floats()).also { if (!(it.maxX >= it.minX && it.maxY >= it.minY)) fail("a wrong scroller") }
                2 -> SceneSpace.Sticky(p, r.int().also { sticky.add(it) })
                else -> fail("an unknown space")
            })
        }
        val rules = ArrayList<SceneSticky>()
        repeat(r.count()) { i -> rules.add(SceneSticky(index(spaces.size).also { if (it >= 0 && spaces[it] !is SceneSpace.Scroll) fail("a sticky box without a scroller") }, len(), len(), box(), box(), r.float(), r.float(), r.float(), r.float(), index(i))) }
        if (sticky.any { it !in rules.indices }) fail("a sticky box without a rule")
        val clips = ArrayList<SceneClip>()
        repeat(r.count()) { i -> clips.add(SceneClip(index(i), index(spaces.size), r.list { shape() })) }
        val layers = ArrayList<SceneLayer>()
        repeat(r.count()) { i ->
            layers.add(SceneLayer(index(i), index(spaces.size), index(clips.size), r.float().let { if (it.isNaN()) 1f else it.coerceIn(0f, 1f) }, r.byte().also { if (it !in Scene.BLENDS.indices) fail("an unknown blend mode") },
                r.list { filter() }, r.list { filter() }, if (r.flag()) box() else null, r.list { val l = flag(); SceneMask(scene(), l) }))
        }
        val chunks = r.list { SceneChunk(index(spaces.size), index(clips.size), index(layers.size), list { item() }) }
        depth--
        return Scene(spaces, rules, clips, layers, chunks)
    }
    private fun filter(): SceneFilter = when (r.byte()) { 0 -> SceneFilter.Blur(len(), len()); 1 -> SceneFilter.Colors(r.floats().also { if (it.size != 20) fail("a wrong color matrix") }); 2 -> SceneFilter.Shadow(len(), len(), len(), r.int()); else -> fail("an unknown filter") }
    private fun box() = SceneShape.Box(len(), len(), len(), len(), if (r.flag()) FloatArray(8) { len() } else null)
    private fun shape(): SceneShape = when (r.byte()) { 0 -> box(); 1 -> outline(); else -> fail("an unknown shape") }
    private fun outline(): SceneShape.Outline {
        val v = r.bytes(); var n = 0
        for (b in v) n += when (b.toInt()) { 0, 1 -> 2; 2 -> 4; 3 -> 6; 4 -> 0; else -> fail("an unknown part of a path") }
        val p = r.floats(); if (p.size != n) fail("a path with missing points")
        if (v.isNotEmpty() && v[0].toInt() != 0) fail("a path without a start")
        for (i in p.indices) p[i] = if (p[i].isNaN()) 0f else p[i].coerceIn(-1e7f, 1e7f)
        return SceneShape.Outline(v, p, r.flag())
    }
    private fun matrix(): FloatArray? = if (r.flag()) FloatArray(6) { r.float().let { if (it.isNaN() || it.isInfinite()) 0f else it } } else null
    private fun pen(): ScenePen { val w = len(); val k = r.byte(); return ScenePen(w, (k and 3).coerceAtMost(2), (k shr 2).coerceAtMost(2), len(), if (r.flag()) r.floats().also { d -> if (d.any { !(it >= 0) } || d.size % 2 != 0) fail("wrong dashes") }.takeIf { d -> d.any { it > 0 } } else null, len()) }
    private inline fun <T> stops(make: (FloatArray, IntArray) -> T): T { val o = r.floats(); val c = r.ints(); if (o.size != c.size || o.size < 2) fail("a gradient without colors"); for (i in o.indices) if (!(o[i] in 0f..1f) || i > 0 && o[i] < o[i - 1]) fail("a gradient in no order"); return make(o, c) }
    private fun brush(): SceneBrush = when (r.byte()) {
        0 -> SceneBrush.Flat(r.int())
        1 -> { val a = FloatArray(4) { len() }; stops { o, c -> SceneBrush.Linear(a[0], a[1], a[2], a[3], o, c, r.byte().coerceAtMost(2), matrix()) } }
        2 -> { val a = FloatArray(6) { len() }; stops { o, c -> SceneBrush.Radial(a[0], a[1], a[2], a[3], a[4], a[5], o, c, r.byte().coerceAtMost(2), matrix()) } }
        3 -> { val a = FloatArray(3) { len() }; stops { o, c -> SceneBrush.Sweep(a[0], a[1], a[2], o, c) } }
        4 -> SceneBrush.Tiles(r.int(), len(), len(), len(), len(), len(), len(), r.flag(), matrix())
        else -> fail("an unknown brush")
    }
    private fun item(): SceneItem = when (r.byte()) {
        0 -> SceneItem.Fill(shape(), brush(), r.flag())
        1 -> SceneItem.Stroke(outline(), pen(), brush(), r.flag())
        2 -> {
            val font = r.int(); val size = len(); val ids = r.ints(); val xs = r.floats(); val ys = r.floats()
            if (xs.size != ids.size || ys.size != ids.size) fail("glyphs without a place")
            if (ids.any { it !in 0..0xFFFF }) fail("a wrong glyph")
            val b = brush(); val k = r.byte()
            SceneItem.Glyphs(font, size, ids, xs, ys, b, k and 3, k and 4 != 0, len(), if (r.flag()) pen() else null, len(), matrix())
        }
        3 -> SceneItem.Image(r.int(), len(), len(), len(), len(), box(), r.flag())
        4 -> SceneItem.Drawing(scene(), if (r.flag()) box() else null, matrix() ?: fail("a drawing without a matrix"))
        5 -> SceneItem.Shadow(box(), len(), r.int(), box(), r.flag())
        6 -> SceneItem.Slot(r.int(), box())
        else -> fail("an unknown item")
    }
}
