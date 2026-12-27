@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kitecanvas.pixels.AlphaKind
import io.github.yuroyami.kitecanvas.pixels.PixelBuffer
import io.github.yuroyami.kitecanvas.vector.*
import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.Matrix
import io.github.yuroyami.kiteweb.css.P
import io.github.yuroyami.kiteweb.dom.KiteElement
import io.github.yuroyami.kiteweb.layout.FontFace
import io.github.yuroyami.kiteweb.paint.*
import io.github.yuroyami.kiteweb.paint.Picture
import io.github.yuroyami.kiteweb.protocol.*
import kotlin.math.*

/** Turns frames into scenes for a view, and sends the letters and bitmaps that the view does not have yet. */
internal class Scenes(private val page: Page) {
    private class Sent(val id: Int, val columns: Int, val rows: Int) { var used = 0 }
    private val fonts = HashMap<FontFace, Pair<Int, HashSet<Int>>>()
    private val pictures = HashMap<Any, Sent>()
    private var last = 0
    private var round = 0
    private val raster = Raster()
    /** The letters that the view needs before the next scene. */
    private val letters = LinkedHashMap<FontFace, LinkedHashSet<Int>>()
    /** The number of each box that scrolls. A window stands for itself with its layout, and the first one is 0. */
    val scrollers = HashMap<Any, Int>()
    fun forget() { fonts.clear(); pictures.clear(); letters.clear() }
    fun scroller(id: Int): Any? = scrollers.entries.firstOrNull { it.value == id }?.key
    private var scrollerCount = 0
    /** The number of a box that scrolls, or of one that the app fills. */
    fun numberOf(e: KiteElement): Int = scrollers.getOrPut(e) { ++scrollerCount }

    /** The whole [frame], or only the part between the heights [from] and [to] of the page. */
    fun frame(frame: PaintFrame, scrolls: Int, from: Double, to: Double, regions: (space: (SpaceNode?) -> Int) -> List<SceneRegion>): ByteArray {
        round++
        val build = Build(frame.chunks, from, to)
        val scene = build.scene()
        val f = SceneFrame(scrolls, frame.width.toFloat(), frame.height.toFloat(), frame.pageWidth.toFloat(), frame.pageHeight.toFloat(), frame.background, from.toFloat(), to.toFloat(), scene, regions(build::space))
        sendLetters()
        // A bitmap that was not shown for a while goes away.
        val old = pictures.entries.filter { it.value.used < round - 30 }
        if (old.isNotEmpty()) { for (e in old) pictures.remove(e.key); page.host.send(FromPage.Forget(old.joinToString(",") { it.value.id.toString() })) }
        return f.toBytes()
    }
    private fun sendLetters() {
        for ((face, ids) in letters) {
            val w = ByteWriter(4096)
            w.list(ids) { g ->
                val o = try { face.font.outline(g) } catch (e: Exception) { null }
                val s = o?.let { shape(it, false) }
                int(g); bytes(s?.verbs ?: ByteArray(0)); floats(s?.points ?: FloatArray(0))
            }
            page.host.send(FromPage.Outlines(fonts.getValue(face).first, face.font.unitsPerEm.toFloat(), w.toByteArray()))
        }
        letters.clear()
    }
    private fun font(face: FontFace, glyphs: IntArray): Int {
        val (id, known) = fonts.getOrPut(face) { ++last to HashSet() }
        for (g in glyphs) if (known.add(g)) letters.getOrPut(face) { LinkedHashSet() }.add(g)
        return id
    }
    private fun bitmap(key: Any, columns: Int, rows: Int, load: () -> PixelBuffer?): Int {
        val known = pictures[key]
        if (known != null && known.columns >= columns && known.rows >= rows) { known.used = round; return known.id }
        val p = load() ?: return known?.id ?: -1
        // A small picture stays small, whatever size was asked for.
        if (known != null && known.columns >= p.width && known.rows >= p.height) { known.used = round; pictures[key] = Sent(known.id, maxOf(columns, p.width), maxOf(rows, p.height)).also { it.used = round }; return known.id }
        val id = ++last
        val bytes = ByteArray(p.width * p.height * 4)
        var at = 0
        val q = if (p.alphaKind == AlphaKind.Premultiplied) p.ints else null
        for (y in 0 until p.height) for (x in 0 until p.width) {
            var c = if (q != null) q[p.offset + y * p.rowStride + x] else p.argbAt(x, y)
            if (q == null) { val a = c ushr 24; if (a != 255) c = a shl 24 or (((c shr 16 and 255) * a + 127) / 255 shl 16) or (((c shr 8 and 255) * a + 127) / 255 shl 8) or ((c and 255) * a + 127) / 255 }
            bytes[at] = c.toByte(); bytes[at + 1] = (c shr 8).toByte(); bytes[at + 2] = (c shr 16).toByte(); bytes[at + 3] = (c ushr 24).toByte(); at += 4
        }
        page.host.send(FromPage.Pixels(id, p.width, p.height, bytes))
        if (known != null) page.host.send(FromPage.Forget(known.id.toString()))
        pictures[key] = Sent(id, maxOf(columns, p.width), maxOf(rows, p.height)).also { it.used = round }
        return id
    }

    // ---- Shapes ----

    private fun box(r: RoundRect) = SceneShape.Box(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), r.radii?.let { c -> FloatArray(8) { c[it].toFloat() } })
    private fun shape(f: Figure): SceneShape = when (f) { is RoundRect -> box(f); is PathFigure -> shape(f.path, f.rule == FillRule.EvenOdd) }
    private fun shape(p: KitePath, isEvenOdd: Boolean): SceneShape.Outline {
        val s = p.segments
        val v = ByteArray(s.size); val out = ArrayList<Float>(s.size * 3); var n = 0
        fun add(x: Double, y: Double) { out.add(x.toFloat()); out.add(y.toFloat()) }
        for (k in s) v[n++] = when (k) {
            is KitePath.Segment.MoveTo -> { add(k.x, k.y); 0 }
            is KitePath.Segment.LineTo -> { add(k.x, k.y); 1 }
            is KitePath.Segment.QuadTo -> { add(k.x1, k.y1); add(k.x2, k.y2); 2 }
            is KitePath.Segment.CurveTo -> { add(k.x1, k.y1); add(k.x2, k.y2); add(k.x3, k.y3); 3 }
            KitePath.Segment.Close -> 4
        }.toByte()
        if (v.isNotEmpty() && v[0].toInt() != 0) return SceneShape.Outline(ByteArray(0), FloatArray(0), false)
        return SceneShape.Outline(v, out.toFloatArray(), isEvenOdd)
    }
    private fun pen(s: StrokeStyle) = ScenePen(s.width.toFloat(), s.cap.ordinal, when (s.join.name) { "Miter" -> 0; "Round" -> 1; else -> 2 }, s.miterLimit.toFloat(), s.dashes?.let { d -> if (d.size % 2 == 0) FloatArray(d.size) { d[it].toFloat() } else FloatArray(d.size * 2) { d[it % d.size].toFloat() } }, s.dashPhase.toFloat())
    private fun six(m: KiteMatrix?): FloatArray? = m?.let { floatArrayOf(it.a.toFloat(), it.b.toFloat(), it.c.toFloat(), it.d.toFloat(), it.e.toFloat(), it.f.toFloat()) }

    /** Colour stops in order and inside of 0 to 1. Between colours of different alpha more stops keep the mix right. */
    private fun stops(s: Ink.Stops): Pair<FloatArray, IntArray> {
        val o = ArrayList<Float>(); val c = ArrayList<Int>()
        fun add(t: Double, color: Int) { o.add(t.toFloat().coerceIn(o.lastOrNull() ?: 0f, 1f)); c.add(color) }
        val n = s.offsets.size
        if (n == 0) return floatArrayOf(0f, 1f) to intArrayOf(0, 0)
        for (i in 0 until n) {
            if (i > 0 && s.offsets[i] > s.offsets[i - 1] && s.colors[i] ushr 24 != s.colors[i - 1] ushr 24) for (k in 1..15) add(s.offsets[i - 1] + (s.offsets[i] - s.offsets[i - 1]) * k / 16, mixColors(s.colors[i - 1], s.colors[i], k / 16.0))
            add(s.offsets[i], s.colors[i])
        }
        if (o.first() > 0f) { o.add(0, 0f); c.add(0, c.first()) }
        if (o.last() < 1f) { o.add(1f); c.add(c.last()) }
        if (o.size == 1) { o.add(1f); c.add(c[0]) }
        return o.toFloatArray() to c.toIntArray()
    }

    /** Builds one scene out of chunks. */
    private inner class Build(private val source: List<Chunk>, private val from: Double = -1e9, private val to: Double = 1e9, private val scale: Double = page.viewport.density.toDouble().coerceAtLeast(0.1), private val depth: Int = 0) {
        private val spaces = ArrayList<SceneSpace>(); private val spaceIds = HashMap<SpaceNode, Int>()
        private val rules = ArrayList<SceneSticky>(); private val ruleIds = HashMap<StickyRule, Int>()
        private val clips = ArrayList<SceneClip>(); private val clipIds = HashMap<ClipNode, Int>()
        private val layers = ArrayList<SceneLayer>(); private val layerIds = HashMap<EffectNode, Int>()
        private val chunks = ArrayList<SceneChunk>()

        fun scene(): Scene {
            var i = 0
            while (i < source.size) {
                val c = source[i]
                val hard = hard(c.effect)
                if (hard != null) {
                    // What a view cannot do is drawn here, and the view gets a bitmap.
                    var e = i
                    while (e < source.size && isInside(source[e].effect, hard)) e++
                    drawn(hard, source.subList(i, e)); i = e; continue
                }
                val isRoot = c.space.let { it == null || it is SpaceNode.Scroll && it.element == null && it.parent == null }
                val items = ArrayList<SceneItem>(c.items.size)
                for (x in c.items) { if (isRoot && c.space != null && isFar(x)) continue; item(x)?.let { items.add(it) } }
                if (items.isNotEmpty()) chunks.add(SceneChunk(space(c.space), clip(c.clip), layer(c.effect), items))
                i++
            }
            return Scene(spaces, rules, clips, layers, chunks)
        }
        private fun isFar(i: Item): Boolean {
            fun out(t: Double, b: Double) = b < from || t > to
            return when (i) {
                is Item.Fill -> out(i.figure.top, i.figure.bottom)
                is Item.Glyphs -> i.matrix == null && i.ys.isNotEmpty() && out(i.ys.min() - i.size * 3, i.ys.max() + i.size * 3)
                is Item.Image -> out(i.to.top, i.to.bottom)
                else -> false
            }
        }

        // ---- Tables ----

        fun space(s: SpaceNode?): Int {
            if (s == null) return -1
            spaceIds[s]?.let { return it }
            val path = ArrayList<SpaceNode>(); var x = s
            while (x != null && x !in spaceIds) { path.add(x); x = x.parent }
            for (n in path.asReversed()) {
                val p = n.parent?.let { spaceIds.getValue(it) } ?: -1
                val made = when (n) {
                    is SpaceNode.Transform -> SceneSpace.Transform(p, FloatArray(16) { n.matrix.m[it].toFloat() }, n.keepsDepth, n.hidesBack)
                    is SpaceNode.Scroll -> { val (snapX, snapY) = snaps(n); SceneSpace.Scroll(p, (n.element ?: n.owner)?.let { e -> if (e === page.top?.geometry?.layout) 0 else scrollers.getOrPut(e) { ++scrollerCount } } ?: 0, n.x.toFloat(), n.y.toFloat(), n.minX.toFloat(), n.minY.toFloat(), maxOf(n.minX, n.maxX).toFloat(), maxOf(n.minY, n.maxY).toFloat(), box(n.port), limits(n) or (if (snapX.size + snapY.size > 0) 8 else 0), snapX, snapY) }
                    is SpaceNode.Sticky -> SceneSpace.Sticky(p, rule(n.rule))
                }
                spaceIds[n] = spaces.size; spaces.add(made)
            }
            return spaceIds.getValue(s)
        }
        private fun snaps(n: SpaceNode.Scroll): Pair<FloatArray, FloatArray> {
            val g = (if (n.element == null) page.windows.firstOrNull { it.geometry.layout === n.owner } ?: page.top else page.windows.firstOrNull { it.document === n.element!!.ownerDocument })?.geometry
            return if (g == null || !g.snaps.isUsed) FloatArray(0) to FloatArray(0) else g.snaps.lists(n.element)
        }
        /** Whether a scroll that comes to the end of this box goes on in the one around it: not when `overscroll-behavior` keeps it. */
        private fun limits(n: SpaceNode.Scroll): Int {
            val e = n.element ?: page.top?.document?.documentElement ?: return 0
            val s = page.windows.firstOrNull { it.document === e.ownerDocument }?.styles?.tree?.shown(e) ?: return 0
            return if (s.word(P.OVERSCROLL_BEHAVIOR_Y).let { it != null && it != "auto" } || s.word(P.OVERSCROLL_BEHAVIOR_X).let { it != null && it != "auto" }) 1 else 0
        }
        private fun rule(r: StickyRule): Int = ruleIds[r] ?: run {
            val outer = r.outer?.let { rule(it) } ?: -1
            fun f(v: Double?) = v?.toFloat() ?: Float.NaN
            rules.add(SceneSticky(space(r.scroller), r.viewWidth.toFloat(), r.viewHeight.toFloat(), box(r.box), box(r.area), f(r.top), f(r.right), f(r.bottom), f(r.left), outer))
            ruleIds[r] = rules.size - 1; rules.size - 1
        }
        private fun clip(c: ClipNode?): Int {
            if (c == null) return -1
            val path = ArrayList<ClipNode>(); var x = c
            while (x != null && x !in clipIds) { path.add(x); x = x.parent }
            for (n in path.asReversed()) { val s = SceneClip(n.parent?.let { clipIds.getValue(it) } ?: -1, space(n.space), listOf(shape(n.figure)) + n.more.map { shape(it) }); clipIds[n] = clips.size; clips.add(s) }
            return clipIds.getValue(c)
        }
        private fun layer(e: EffectNode?): Int {
            if (e == null) return -1
            val path = ArrayList<EffectNode>(); var x = e
            while (x != null && x !in layerIds) { path.add(x); x = x.parent }
            for (n in path.asReversed()) {
                val masks = ArrayList<SceneMask>(); var m = n.mask
                while (m != null) { if (depth < 12) masks.add(SceneMask(Build(m.chunks, scale = scale, depth = depth + 1).scene(), m.isLuminance)); m = m.next }
                val l = SceneLayer(n.parent?.let { layerIds.getValue(it) } ?: -1, space(n.space), clip(n.clip), n.opacity.toFloat(), n.blend.ordinal, n.filters.mapNotNull { filter(it) }, n.backdrop.mapNotNull { filter(it) }, n.backdropFigure?.let { box(it) }, masks)
                layerIds[n] = layers.size; layers.add(l)
            }
            return layerIds.getValue(e)
        }
        private fun filter(f: Filter): SceneFilter? = when (f) {
            is Filter.Blur -> SceneFilter.Blur(f.sigmaX.toFloat(), f.sigmaY.toFloat())
            is Filter.Colors -> SceneFilter.Colors(FloatArray(20) { f.matrix[it].toFloat() })
            is Filter.Shadow -> SceneFilter.Shadow(f.dx.toFloat(), f.dy.toFloat(), f.sigma.toFloat(), f.argb)
            is Filter.Graph -> null
        }

        // ---- What is drawn here ----

        private fun hard(e: EffectNode?): EffectNode? { var x = e; var out: EffectNode? = null; while (x != null) { if (x.filters.any { it is Filter.Graph }) out = x; x = x.parent }; return out }
        private fun isInside(e: EffectNode?, of: EffectNode): Boolean { var x = e; while (x != null) { if (x === of) return true; x = x.parent }; return false }
        private fun drawn(e: EffectNode, list: List<Chunk>) {
            val g = e.filters.first { it is Filter.Graph } as Filter.Graph
            val a = g.area
            val w = ceil(a.width * scale).coerceIn(1.0, 4096.0).toInt(); val h = ceil(a.height * scale).coerceIn(1.0, 4096.0).toInt()
            // The group without what stands around it, in the space of its element.
            val top = e.space
            fun space(s: SpaceNode?): SpaceNode? = if (s === top) null else when (s) { null -> null; is SpaceNode.Transform -> SpaceNode.Transform(space(s.parent), s.matrix, s.keepsDepth, s.hidesBack, s.element); is SpaceNode.Scroll -> SpaceNode.Scroll(space(s.parent), s.element, s.x, s.y, s.minX, s.minY, s.maxX, s.maxY, s.port, s.owner); is SpaceNode.Sticky -> space(s.parent) }
            val known = HashMap<SpaceNode?, SpaceNode?>(); fun moved(s: SpaceNode?) = known.getOrPut(s) { space(s) }
            val clipsNow = HashMap<ClipNode, ClipNode?>()
            fun clip(c: ClipNode?): ClipNode? { if (c == null || c === e.clip) return null; return clipsNow.getOrPut(c) { ClipNode(clip(c.parent), moved(c.space), c.figure, c.more) } }
            val effects = HashMap<EffectNode, EffectNode>()
            fun effect(n: EffectNode?): EffectNode? { if (n == null) return null; return effects.getOrPut(n) { EffectNode(if (n === e) null else effect(n.parent), moved(n.space), if (n === e) null else clip(n.clip), if (n === e) 1.0 else n.opacity, if (n === e) KiteBlendMode.Normal else n.blend, n.filters, n.backdrop, n.backdropFigure, n.mask, n.element) } }
            val inner = list.map { Chunk(moved(it.space), clip(it.clip), effect(it.effect), it.items) }
            val s = RasterSurface(w, h)
            raster.draw(inner, s, Matrix.scale(w / a.width, h / a.height) * Matrix.translate(-a.left, -a.top))
            val id = bitmap(Any(), w, h) { s.asPixelBuffer() }
            val outer = if (e.opacity == 1.0 && e.blend == KiteBlendMode.Normal) e.parent else EffectNode(e.parent, e.space, e.clip, e.opacity, e.blend)
            chunks.add(SceneChunk(space(e.space).let { this.space(e.space) }, clip(null).let { this.clip(e.clip) }, layer(outer), listOf(SceneItem.Image(id, 0f, 0f, 1f, 1f, box(a), true))))
        }

        // ---- Items ----

        private fun item(i: Item): SceneItem? = when (i) {
            is Item.Fill -> brush(i.ink)?.let { b -> if (b is SceneBrush.Flat && b.argb ushr 24 == 0 || (i.figure as? RoundRect)?.isEmpty == true) null else SceneItem.Fill(shape(i.figure), b, i.isSmooth) }
            is Item.Stroke -> brush(i.ink)?.let { SceneItem.Stroke(shape(i.path, false), pen(i.style), it, i.isFixed) }
            is Item.Glyphs -> if (i.glyphs.isEmpty() || (i.ink as? Ink.Flat)?.let { it.argb ushr 24 == 0 } == true) null else brush(i.ink)?.let { b ->
                SceneItem.Glyphs(font(i.face, i.glyphs), i.size.toFloat(), i.glyphs, FloatArray(i.xs.size) { i.xs[it].toFloat() }, FloatArray(i.ys.size) { i.ys[it].toFloat() }, b, i.turns, i.isSlanted, i.bold.toFloat(), i.stroke?.let { pen(it) }, i.sigma.toFloat(), six(i.matrix))
            }
            is Item.Image -> picture(i.picture, i.sx, i.sy, i.sw, i.sh, i.to, i.scaling)
            is Item.Shadow -> SceneItem.Shadow(box(i.figure), i.sigma.toFloat(), i.argb, box(i.cut), i.isInner)
            is Item.Slot -> SceneItem.Slot(numberOf(i.element), box(i.box))
        }
        private fun picture(p: Picture, sx: Double, sy: Double, sw: Double, sh: Double, to: RoundRect, scaling: Scaling): SceneItem? {
            if (to.isEmpty || sw <= 0 || sh <= 0) return null
            when (p) {
                is FreePicture -> { val q = p.at(to.width, to.height); return picture(q, 0.0, 0.0, q.width, q.height, to, scaling) }
                is VectorPicture -> {
                    if (depth >= 12) return null
                    val kx = to.width / sw; val ky = to.height / sh
                    return SceneItem.Drawing(Build(p.chunks, scale = scale * max(kx, ky), depth = depth + 1).scene(), box(to), floatArrayOf(kx.toFloat(), 0f, 0f, ky.toFloat(), (to.left - sx * kx).toFloat(), (to.top - sy * ky).toFloat()))
                }
                is BitmapPicture -> {
                    val c = ceil(to.width * scale * p.width / sw).coerceIn(1.0, 16384.0).toInt(); val r = ceil(to.height * scale * p.height / sh).coerceIn(1.0, 16384.0).toInt()
                    val id = bitmap(p.id, min(c, p.columns), min(r, p.rows)) { p.load(c, r) }
                    if (id < 0) return null
                    return SceneItem.Image(id, (sx / p.width).toFloat(), (sy / p.height).toFloat(), (sw / p.width).toFloat(), (sh / p.height).toFloat(), box(to), scaling == Scaling.SMOOTH)
                }
            }
        }

        private fun brush(i: Ink): SceneBrush? = when (i) {
            is Ink.Flat -> SceneBrush.Flat(i.argb)
            is Ink.Linear -> stops(i.stops).let { (o, c) -> SceneBrush.Linear(i.x0.toFloat(), i.y0.toFloat(), i.x1.toFloat(), i.y1.toFloat(), o, c, i.spread.ordinal, six(i.matrix)) }
            is Ink.Radial -> stops(i.stops).let { (o, c) -> SceneBrush.Radial(i.fx.toFloat(), i.fy.toFloat(), i.fr.toFloat(), i.cx.toFloat(), i.cy.toFloat(), i.r.toFloat(), o, c, i.spread.ordinal, six(i.matrix)) }
            is Ink.Conic -> {
                val s = i.stops; val n = s.offsets.size
                val full = if (i.spread != Repeat.REPEAT || n < 2 || s.offsets[n - 1] - s.offsets[0] !in 1e-3..0.9999) s else {
                    // The view has no repeating sweep, so the colours are written out.
                    val first = s.offsets[0]; val span = s.offsets[n - 1] - first
                    val o = ArrayList<Double>(); val c = ArrayList<Int>()
                    var k = floor(-first / span).toInt()
                    fun at(t: Double): Int { var x = (t - first) / span; x = first + (x - floor(x)) * span; var j = 1; while (j < n - 1 && s.offsets[j] <= x) j++; val d = s.offsets[j] - s.offsets[j - 1]; return if (d <= 0) s.colors[j] else mixColors(s.colors[j - 1], s.colors[j], ((x - s.offsets[j - 1]) / d).coerceIn(0.0, 1.0)) }
                    o.add(0.0); c.add(at(0.0))
                    while (first + k * span < 1 && o.size < 4000) { for (j in 0 until n) { val t = s.offsets[j] + k * span; if (t > 0 && t < 1) { o.add(t); c.add(s.colors[j]) } }; k++ }
                    o.add(1.0); c.add(at(1 - 1e-9))
                    Ink.Stops(o.toDoubleArray(), c.toIntArray())
                }
                stops(full).let { (o, c) -> SceneBrush.Sweep(i.cx.toFloat(), i.cy.toFloat(), i.angle.toFloat(), o, c) }
            }
            is Ink.Tiles -> tiles(i)
        }
        /** The bitmap of one tile. A tiny tile stands several times in it, so that the view draws fewer of them. */
        private fun tiles(i: Ink.Tiles): SceneBrush? {
            if (i.width <= 0 || i.height <= 0) return null
            val p = i.picture.at(i.width, i.height)
            val nx = if (i.stepX > 0 && i.stepX * scale < 64) ceil(64 / (i.stepX * scale)).toInt() else 1
            val ny = if (i.stepY > 0 && i.stepY * scale < 64) ceil(64 / (i.stepY * scale)).toInt() else 1
            val pw = if (p.width > 0) p.width else i.width; val ph = if (p.height > 0) p.height else i.height
            if (p is BitmapPicture && nx == 1 && ny == 1) {
                val c = ceil(i.width * scale).toInt().coerceIn(1, 8192); val r = ceil(i.height * scale).toInt().coerceIn(1, 8192)
                val id = bitmap(p.id, min(c, p.columns), min(r, p.rows)) { p.load(c, r) }
                return if (id < 0) null else SceneBrush.Tiles(id, i.x.toFloat(), i.y.toFloat(), i.width.toFloat(), i.height.toFloat(), i.stepX.toFloat(), i.stepY.toFloat(), i.scaling == Scaling.SMOOTH, six(i.matrix))
            }
            val w = if (nx > 1) i.stepX * nx else i.width; val h = if (ny > 1) i.stepY * ny else i.height
            val c = round(w * scale).toInt().coerceIn(1, 4096); val r = round(h * scale).toInt().coerceIn(1, 4096)
            val key = listOf(if (p is BitmapPicture) p.id else p, i.width, i.height, i.stepX, i.stepY, c, r)
            if (p is BitmapPicture && p.load(1, 1) == null) return null
            val id = bitmap(key, c, r) {
                val s = RasterSurface(c, r)
                val all = ArrayList<Item>()
                for (y in 0 until ny) for (x in 0 until nx) all.add(Item.Image(p, 0.0, 0.0, pw, ph, RoundRect(x * i.stepX, y * i.stepY, x * i.stepX + i.width, y * i.stepY + i.height), i.scaling))
                raster.draw(listOf(Chunk(null, null, null, all)), s, Matrix.scale(c / w, r / h))
                s.asPixelBuffer()
            }
            return if (id < 0) null else SceneBrush.Tiles(id, i.x.toFloat(), i.y.toFloat(), w.toFloat(), h.toFloat(), if (nx > 1) w.toFloat() else i.stepX.toFloat(), if (ny > 1) h.toFloat() else i.stepY.toFloat(), i.scaling == Scaling.SMOOTH, six(i.matrix))
        }
    }
}
