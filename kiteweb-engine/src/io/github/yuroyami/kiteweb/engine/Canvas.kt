@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.imagekodec.KiteBitmap
import io.github.yuroyami.kitecanvas.pixels.*
import io.github.yuroyami.kitecanvas.vector.*
import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.paint.*
import io.github.yuroyami.kiteweb.script.*
import io.github.yuroyami.kiteweb.paint.Picture as Drawn
import kotlin.math.*

/** Something with pixels that a canvas can draw. */
internal interface PixelSource { val columns: Int; val rows: Int; val isTainted: Boolean; fun drawn(): Drawn? }

/** The pixels of one canvas and its context. An element or an `OffscreenCanvas` holds it. */
internal class CanvasBits(val window: Window, val element: KiteElement?, override var columns: Int, override var rows: Int) : PixelSource {
    private val page get() = window.page
    var surface: RasterSurface? = null; private set
    var context: Context2D? = null
    /** Drawn with pictures of other sites, so scripts cannot read it. */
    override var isTainted = false
    /** Its pixels went to an `OffscreenCanvas`. */
    var isGiven = false
    /** The number of the canvas on the other side, when this one belongs to a page and a worker draws it. */
    var remote = 0
    private var version = Any()
    private var picture: BitmapPicture? = null
    private var charged = 0L

    /** The pixels, made at the first use. Null when the canvas has none, or more than KiteWeb allows. */
    fun ready(): RasterSurface? {
        surface?.let { return it }
        if (columns <= 0 || rows <= 0 || columns.toLong() * rows > MOST) return null
        charged = columns * rows * 4L
        page.account.charge(charged)
        return RasterSurface(columns, rows, MOST).also { surface = it; if (context?.isOpaque == true) it.clear(KiteColor.argb(0xFF000000.toInt())) }
    }
    fun touched() {
        if (picture != null) { picture = null; version = Any() }
        if (remote != 0) page.workers.changed(remote, this)
        if (element != null && element.isConnected) { page.drawings++; page.loop.wantFrame() }
    }
    /** Takes the picture that a worker drew. */
    fun show(w: Int, h: Int, pixels: IntArray?, isForeign: Boolean) {
        if (w != columns || h != rows) { surface = null; page.account.charge(-charged); charged = 0; columns = w; rows = h }
        isTainted = isForeign
        if (pixels != null) ready()?.asPixelBuffer()?.ints?.let { pixels.copyInto(it) }
        touched()
    }
    fun resize(w: Int, h: Int) {
        surface = null; page.account.charge(-charged); charged = 0; columns = w; rows = h; isTainted = false
        context?.reset(); touched()
    }
    override fun drawn(): Drawn? {
        if (columns <= 0 || rows <= 0) return null
        val s = (if (context?.isOpaque == true) ready() else surface) ?: return null
        return picture ?: BitmapPicture(version, columns, rows, columns.toDouble(), rows.toDouble()) { _, _ -> s.asPixelBuffer() }.also { picture = it }
    }
    /** The pixels with their real colors. Null when there are none. */
    fun bitmap(): KiteBitmap? = if (columns <= 0 || rows <= 0 || columns.toLong() * rows > MOST) null else KiteBitmap(columns, rows, ready()?.asPixelBuffer()?.ints?.let { p -> IntArray(p.size) { straight(p[it]) } } ?: IntArray(columns * rows))

    companion object {
        const val MOST = 1L shl 26
        fun straight(p: Int): Int { val a = p ushr 24; if (a == 255 || a == 0) return if (a == 0) 0 else p
            fun c(s: Int) = minOf(255, ((p shr s and 255) * 255 + a / 2) / a) shl s
            return a shl 24 or c(16) or c(8) or c(0) }
        fun multiplied(p: Int): Int { val a = p ushr 24; if (a == 255) return p; if (a == 0) return 0
            fun c(s: Int) = ((p shr s and 255) * a + 127) / 255 shl s
            return a shl 24 or c(16) or c(8) or c(0) }
    }
}

internal class OffscreenObject(var bits: CanvasBits) : WebObject("OffscreenCanvas") {
    /** Moved to another realm. */
    var isGone = false
}
internal class BitmapObject(var pixels: IntArray?, override var columns: Int, override var rows: Int, override val isTainted: Boolean) : WebObject("ImageBitmap"), PixelSource {
    private val picture by lazy { val p = pixels!!; BitmapPicture(this, columns, rows, columns.toDouble(), rows.toDouble()) { _, _ -> PixelBuffer.ofInts(p, columns, rows, AlphaKind.Premultiplied) } }
    override fun drawn(): Drawn? = if (pixels == null) null else picture
}
internal class GradientObject(val kind: Int, val at: DoubleArray) : WebObject("CanvasGradient") {
    val offsets = ArrayList<Double>(); val colors = ArrayList<Int>()
    fun ink(): Ink {
        // Stops in the order of their places. Those at the same place stay as they came.
        val order = offsets.indices.sortedBy { offsets[it] }
        val isPoint = kind == 0 && at[0] == at[2] && at[1] == at[3] || kind == 1 && at[0] == at[3] && at[1] == at[4] && at[2] == at[5]
        if (order.isEmpty() || isPoint) return Ink.Flat(0)
        val o = order.map { offsets[it] }.toMutableList(); val c = order.map { colors[it] }.toMutableList()
        if (o.first() > 0) { o.add(0, 0.0); c.add(0, c.first()) }; if (o.last() < 1) { o.add(1.0); c.add(c.last()) }
        // A canvas mixes the plain colors, the painter mixes them with their alpha. Stops in between bring both together.
        var k = 0
        while (k + 1 < o.size) {
            val a = c[k]; val b = c[k + 1]; val from = o[k]; val to = o[k + 1]
            if (a ushr 24 != b ushr 24 && a and 0xFFFFFF != b and 0xFFFFFF && to > from) for (n in 1 until 16) {
                fun mix(s: Int) = ((a ushr s and 255) + ((b ushr s and 255) - (a ushr s and 255)) * n / 16.0).roundToInt() shl s
                k++; o.add(k, from + (to - from) * n / 16); c.add(k, mix(24) or mix(16) or mix(8) or mix(0))
            }
            k++
        }
        val s = Ink.Stops(o.toDoubleArray(), c.toIntArray())
        return when (kind) {
            0 -> Ink.Linear(at[0], at[1], at[2], at[3], s, Repeat.PAD)
            1 -> Ink.Radial(at[0], at[1], at[2], at[3], at[4], at[5], s, Repeat.PAD)
            else -> Ink.Conic(at[1], at[2], at[0] * 180 / PI + 90, s, Repeat.PAD)
        }
    }
}
internal class PatternObject(val source: Drawn, val columns: Double, val rows: Double, val repeat: String, val isTainted: Boolean) : WebObject("CanvasPattern") {
    var matrix: KiteMatrix = KiteMatrix.IDENTITY
    fun ink(scaling: Scaling): Ink = Ink.Tiles(source, 0.0, 0.0, columns, rows, if (repeat == "repeat" || repeat == "repeat-x") columns else 0.0, if (repeat == "repeat" || repeat == "repeat-y") rows else 0.0, scaling, matrix)
}
internal class MetricsObject(val line: TextLine, val start: Double, val base: Double) : WebObject("TextMetrics")

/** A path that grows. The points go through [matrix] when they are added. */
internal class Track(iface: String = "Path2D") : WebObject(iface) {
    var path = KitePath.Builder(); private set
    var matrix: KiteMatrix = KiteMatrix.IDENTITY
    private var isOpen = false
    // The last point and the start of the part, before the matrix.
    private var x = 0.0; private var y = 0.0; private var sx = 0.0; private var sy = 0.0
    private var built: KitePath? = null
    fun build(): KitePath = built ?: path.build().also { built = it }
    fun clear() { path = KitePath.Builder(); isOpen = false; built = null }
    /** The matrix of the canvas changed: the last point is now somewhere else in the numbers of the script. */
    fun turn(m: KiteMatrix) {
        if (isOpen) m.invert()?.let { i -> val a = matrix; val move = { px: Double, py: Double -> i.transformPoint(a.transformX(px, py), a.transformY(px, py)) }; val p = move(x, y); val s = move(sx, sy); x = p.first; y = p.second; sx = s.first; sy = s.second }
        matrix = m
    }
    private fun ok(vararg v: Double) = v.all { it.isFinite() }
    private fun tx(px: Double, py: Double) = matrix.transformX(px, py)
    private fun ty(px: Double, py: Double) = matrix.transformY(px, py)
    fun moveTo(px: Double, py: Double) { if (!ok(px, py)) return; built = null; path.moveTo(tx(px, py), ty(px, py)); x = px; y = py; sx = px; sy = py; isOpen = true }
    fun lineTo(px: Double, py: Double) { if (!ok(px, py)) return; if (!isOpen) { moveTo(px, py); return }; built = null; path.lineTo(tx(px, py), ty(px, py)); x = px; y = py }
    fun quadTo(a: Double, b: Double, px: Double, py: Double) { if (!ok(a, b, px, py)) return; if (!isOpen) moveTo(a, b); built = null; path.quadTo(tx(a, b), ty(a, b), tx(px, py), ty(px, py)); x = px; y = py }
    fun curveTo(a: Double, b: Double, c: Double, d: Double, px: Double, py: Double) { if (!ok(a, b, c, d, px, py)) return; if (!isOpen) moveTo(a, b); built = null; path.curveTo(tx(a, b), ty(a, b), tx(c, d), ty(c, d), tx(px, py), ty(px, py)); x = px; y = py }
    fun close() { if (!isOpen) return; built = null; path.close(); x = sx; y = sy; path.moveTo(tx(x, y), ty(x, y)) }
    fun rect(l: Double, t: Double, w: Double, h: Double) { if (!ok(l, t, w, h)) return; moveTo(l, t); lineTo(l + w, t); lineTo(l + w, t + h); lineTo(l, t + h); close() }
    fun roundRect(v: DoubleArray) {
        if (!ok(*v)) return
        var (l, t, w, h) = v; val r = v.copyOfRange(4, 12)
        // A negative size turns the figure over, and the corners go with it.
        fun swap(a: Int, b: Int) { for (k in 0..1) { val z = r[a * 2 + k]; r[a * 2 + k] = r[b * 2 + k]; r[b * 2 + k] = z } }
        val isTurned = (w < 0) != (h < 0)
        if (w < 0) { l += w; w = -w; swap(0, 1); swap(3, 2) }; if (h < 0) { t += h; h = -h; swap(0, 3); swap(1, 2) }
        val b = KitePath.Builder(); RoundRect(l, t, l + w, t + h, RoundRect.clean(r)).fitted().addTo(b, isTurned)
        built = null; path.addPath(b.build(), matrix); moveTo(v[0], v[1])
    }
    fun add(p: KitePath, m: KiteMatrix) { built = null; path.addPath(p, matrix.concat(m)); isOpen = !path.isEmpty(); p.segments.lastOrNull()?.let { s -> val e = when (s) { is KitePath.Segment.MoveTo -> s.x to s.y; is KitePath.Segment.LineTo -> s.x to s.y; is KitePath.Segment.QuadTo -> s.x2 to s.y2; is KitePath.Segment.CurveTo -> s.x3 to s.y3; KitePath.Segment.Close -> null }; if (e != null) { x = m.transformX(e.first, e.second); y = m.transformY(e.first, e.second); sx = x; sy = y } } }
    fun arcTo(x1: Double, y1: Double, x2: Double, y2: Double, r: Double) {
        if (!ok(x1, y1, x2, y2, r)) return
        if (r < 0) throw ScriptError("IndexSizeError", "The radius provided (${numberText(r)}) is negative.")
        if (!isOpen) moveTo(x1, y1)
        val ax = x - x1; val ay = y - y1; val bx = x2 - x1; val by = y2 - y1
        val la = hypot(ax, ay); val lb = hypot(bx, by); val cross = ax * by - ay * bx
        if (la == 0.0 || lb == 0.0 || r == 0.0 || abs(cross) < 1e-9 * la * lb) { lineTo(x1, y1); return }
        val angle = acos(((ax * bx + ay * by) / (la * lb)).coerceIn(-1.0, 1.0))
        val d = r / tan(angle / 2)
        val px = x1 + ax / la * d; val py = y1 + ay / la * d; val qx = x1 + bx / lb * d; val qy = y1 + by / lb * d
        // The centre is on the line that cuts the corner in half.
        val mx = ax / la + bx / lb; val my = ay / la + by / lb; val lm = hypot(mx, my); val h = hypot(r, d)
        val cx = x1 + mx / lm * h; val cy = y1 + my / lm * h
        lineTo(px, py)
        arc(cx, cy, r, r, 0.0, atan2(py - cy, px - cx), atan2(qy - cy, qx - cx), cross > 0)
    }
    /** An arc of an ellipse, with a line to its start. */
    fun arc(cx: Double, cy: Double, rx: Double, ry: Double, turn: Double, start: Double, to: Double, isBack: Boolean) {
        if (!ok(cx, cy, rx, ry, turn, start, to)) return
        for (r in listOf(rx, ry)) if (r < 0) throw ScriptError("IndexSizeError", "The radius provided (${numberText(r)}) is negative.")
        val full = 2 * PI
        var sweep = to - start
        if (!isBack && sweep >= full || isBack && -sweep >= full) sweep = if (isBack) -full else full
        else { sweep = ((sweep % full) + full) % full; if (sweep == 0.0 && start != to) sweep = if (isBack) -full else full else if (isBack && sweep != 0.0) sweep -= full }
        val from = start % full
        val ct = cos(turn); val st = sin(turn)
        fun px(a: Double) = cx + rx * cos(a) * ct - ry * sin(a) * st
        fun py(a: Double) = cy + rx * cos(a) * st + ry * sin(a) * ct
        if (isOpen) lineTo(px(from), py(from)) else moveTo(px(from), py(from))
        if (sweep == 0.0 || rx == 0.0 && ry == 0.0) return
        val n = ceil(abs(sweep) / (PI / 2) - 1e-9).toInt().coerceAtLeast(1); val step = sweep / n; val k = 4.0 / 3 * tan(step / 4)
        for (i in 0 until n) {
            val a = from + step * i; val b = a + step
            fun dx(t: Double) = -rx * sin(t) * ct - ry * cos(t) * st
            fun dy(t: Double) = -rx * sin(t) * st + ry * cos(t) * ct
            curveTo(px(a) + k * dx(a), py(a) + k * dy(a), px(b) - k * dx(b), py(b) - k * dy(b), px(b), py(b))
        }
    }
}

/** `CanvasRenderingContext2D`. */
internal class Context2D(val bits: CanvasBits, val holder: Any, val isOpaque: Boolean) : WebObject(if (holder is KiteElement) "CanvasRenderingContext2D" else "OffscreenCanvasRenderingContext2D") {
    override val owner: KiteNode? get() = bits.element
    private val window get() = bits.window
    private val text get() = window.canvasText

    class State {
        var matrix: KiteMatrix = KiteMatrix.IDENTITY; var clip: ClipNode? = null
        /** A color, a gradient or a pattern. */
        var fill: Any = CssColor.BLACK; var stroke: Any = CssColor.BLACK
        var alpha = 1.0; var operation = "source-over"; var isSmooth = true; var quality = "low"
        var shadowX = 0.0; var shadowY = 0.0; var shadowBlur = 0.0; var shadowColor: CssColor = CssColor.rgb(0); var filter = "none"; var filters: List<Filter> = emptyList()
        var lineWidth = 1.0; var cap = "butt"; var join = "miter"; var miter = 10.0; var dash = DoubleArray(0); var dashOffset = 0.0
        var look = TextLook(); var align = "start"; var baseline = "alphabetic"; var direction = "inherit"; var language = "inherit"
        fun copy() = State().also { s ->
            s.matrix = matrix; s.clip = clip; s.fill = fill; s.stroke = stroke; s.alpha = alpha; s.operation = operation; s.isSmooth = isSmooth; s.quality = quality
            s.shadowX = shadowX; s.shadowY = shadowY; s.shadowBlur = shadowBlur; s.shadowColor = shadowColor; s.filter = filter; s.filters = filters
            s.lineWidth = lineWidth; s.cap = cap; s.join = join; s.miter = miter; s.dash = dash; s.dashOffset = dashOffset
            s.look = look; s.align = align; s.baseline = baseline; s.direction = direction; s.language = language
        }
    }
    var state = State(); private set
    private val saved = ArrayList<State>()
    val track = Track("")

    fun save() { if (saved.size < 100_000) saved.add(state.copy()) }
    fun restore() { state = saved.removeLastOrNull() ?: return; track.turn(state.matrix) }
    /** Everything as in the beginning. The pixels are cleared by who calls. */
    fun reset() { state = State(); saved.clear(); track.clear(); track.matrix = KiteMatrix.IDENTITY }
    fun matrix(m: KiteMatrix) { state.matrix = m; track.turn(m) }
    fun apply(m: KiteMatrix) { if (listOf(m.a, m.b, m.c, m.d, m.e, m.f).all { it.isFinite() }) matrix(state.matrix.concat(m)) }

    // ---- Drawing ----

    private fun ink(style: Any): Ink = when (style) { is GradientObject -> style.ink(); is PatternObject -> style.ink(scaling()); else -> Ink.Flat((style as CssColor).argb) }
    private fun scaling() = if (state.isSmooth) Scaling.SMOOTH else Scaling.NEAREST
    private fun space(m: KiteMatrix): SpaceNode? = if (m == KiteMatrix.IDENTITY) null else SpaceNode.Transform(null, Matrix(doubleArrayOf(m.a, m.b, 0.0, 0.0, m.c, m.d, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, m.e, m.f, 0.0, 1.0)))

    private fun draw(ink: Ink, make: (Ink) -> List<Item>, m: KiteMatrix = state.matrix) {
        val s = state; if (bits.ready() == null) return
        var i = ink; var alpha = s.alpha
        // The alpha goes into a plain color, which saves a layer. A picture has no color.
        if (i is Ink.Flat && i !== PICTURE && alpha < 1) { i = Ink.Flat(((i.argb ushr 24) * alpha + 0.5).toInt() shl 24 or (i.argb and 0xFFFFFF)); alpha = 1.0 }
        val items = make(i); if (items.isEmpty()) return
        // Filters see the picture with its alpha.
        var filters = s.filters
        if (alpha < 1 && filters.isNotEmpty()) { filters = listOf(Filter.Colors(DoubleArray(20) { k -> if (k == 18) alpha else if (k % 6 == 0) 1.0 else 0.0 })) + filters; alpha = 1.0 }
        // The shadow is a drawing of its own, which comes first.
        val c = s.shadowColor.argb
        if (c ushr 24 != 0 && (s.shadowBlur > 0 || s.shadowX != 0.0 || s.shadowY != 0.0)) {
            val tint = DoubleArray(20); tint[4] = (c shr 16 and 255) / 255.0; tint[9] = (c shr 8 and 255) / 255.0; tint[14] = (c and 255) / 255.0; tint[18] = (c ushr 24) / 255.0 * alpha
            val f = filters + Filter.Colors(tint)
            put(items, KiteMatrix.translation(s.shadowX, s.shadowY).concat(m), 1.0, if (s.shadowBlur > 0) f + Filter.Blur(s.shadowBlur / 2) else f)
        }
        put(items, m, alpha, filters)
        bits.touched()
    }
    /** Mixes [items] with what is there, by the operation of the state. */
    private fun put(items: List<Item>, m: KiteMatrix, alpha: Double, filters: List<Filter>) {
        val s = state; val target = bits.ready()!!
        val blend = BLENDS[s.operation]; val at = space(m); val raster = window.page.canvasRaster
        if (blend != null) {
            val e = if (alpha < 1 || filters.isNotEmpty() || blend != KiteBlendMode.Normal) EffectNode(null, null, s.clip, alpha, blend, filters) else null
            raster.draw(listOf(Chunk(at, s.clip, e, items)), target, Matrix.IDENTITY)
            return
        }
        // These also change what lies outside of the figure.
        val w = target.width; val h = target.height
        val over = RasterSurface(w, h, CanvasBits.MOST)
        val e = if (alpha < 1 || filters.isNotEmpty()) EffectNode(null, null, null, alpha, KiteBlendMode.Normal, filters) else null
        raster.draw(listOf(Chunk(at, null, e, items)), over, Matrix.IDENTITY)
        val cover = s.clip?.let { c -> RasterSurface(w, h, CanvasBits.MOST).also { raster.draw(listOf(Chunk(null, c, null, listOf(Item.Fill(RoundRect(0.0, 0.0, w.toDouble(), h.toDouble()), Ink.Flat(-1))))), it, Matrix.IDENTITY) }.asPixelBuffer().ints }
        compose(target.asPixelBuffer().ints, over.asPixelBuffer().ints, cover, s.operation)
        if (isOpaque) { val p = target.asPixelBuffer().ints; for (k in p.indices) p[k] = p[k] or 0xFF000000.toInt() }
    }
    private fun compose(to: IntArray, from: IntArray, cover: IntArray?, operation: String) {
        for (i in to.indices) {
            val s = from[i]; val d = to[i]; val c = if (cover == null) 255 else cover[i] ushr 24
            if (c == 0) continue
            val sa = (s ushr 24) / 255f; val da = (d ushr 24) / 255f
            val fs: Float; val fd: Float
            when (operation) {
                "source-in" -> { fs = da; fd = 0f }; "source-out" -> { fs = 1 - da; fd = 0f }; "source-atop" -> { fs = da; fd = 1 - sa }
                "destination-over" -> { fs = 1 - da; fd = 1f }; "destination-in" -> { fs = 0f; fd = sa }; "destination-out" -> { fs = 0f; fd = 1 - sa }; "destination-atop" -> { fs = 1 - da; fd = sa }
                "copy" -> { fs = 1f; fd = 0f }; "clear" -> { fs = 0f; fd = 0f }; else -> { fs = 1 - da; fd = 1 - sa }
            }
            val k = c / 255f; var r = 0
            for (sh in intArrayOf(24, 16, 8, 0)) { val x = (s ushr sh and 255); val y = (d ushr sh and 255); val v = (x * fs + y * fd) * k + y * (1 - k); r = r or (minOf(255, (v + 0.5f).toInt()) shl sh) }
            to[i] = r
        }
    }
    private fun check(style: Any) { if (style is PatternObject && style.isTainted) bits.isTainted = true }

    /** Fills [path], whose numbers are pixels of the canvas. */
    fun fill(path: KitePath, rule: FillRule) { if (path.isEmpty()) return; val back = state.matrix.invert() ?: return; val s = state.fill; check(s); val i = ink(s); if (i is Ink.Flat) draw(i, { listOf(Item.Fill(PathFigure(path, rule), it)) }, KiteMatrix.IDENTITY) else draw(i, { listOf(Item.Fill(PathFigure(path.transformed(back), rule), it)) }) }
    fun pen() = state.let { s -> StrokeStyle(s.lineWidth, when (s.cap) { "round" -> Cap.Round; "square" -> Cap.Square; else -> Cap.Butt }, when (s.join) { "round" -> Join.Round; "bevel" -> Join.Bevel; else -> Join.Miter }, s.miter, s.dash.takeIf { it.isNotEmpty() && it.any { v -> v > 0 } }, s.dashOffset) }
    /** Without the lines that have no length, which a canvas does not draw, not even their ends. */
    private fun pruned(p: KitePath): KitePath {
        val b = KitePath.Builder(); var x = 0.0; var y = 0.0; var sx = 0.0; var sy = 0.0; var isOpen = false
        fun open() { if (!isOpen) { b.moveTo(x, y); isOpen = true } }
        for (s in p.segments) when (s) {
            is KitePath.Segment.MoveTo -> { x = s.x; y = s.y; sx = x; sy = y; isOpen = false }
            is KitePath.Segment.LineTo -> if (s.x != x || s.y != y) { open(); b.lineTo(s.x, s.y); x = s.x; y = s.y }
            is KitePath.Segment.QuadTo -> if (s.x1 != x || s.y1 != y || s.x2 != x || s.y2 != y) { open(); b.quadTo(s.x1, s.y1, s.x2, s.y2); x = s.x2; y = s.y2 }
            is KitePath.Segment.CurveTo -> if (s.x1 != x || s.y1 != y || s.x2 != x || s.y2 != y || s.x3 != x || s.y3 != y) { open(); b.curveTo(s.x1, s.y1, s.x2, s.y2, s.x3, s.y3); x = s.x3; y = s.y3 }
            KitePath.Segment.Close -> { if (isOpen) b.close(); x = sx; y = sy; isOpen = false }
        }
        return b.build()
    }
    fun stroke(whole: KitePath) { val path = pruned(whole); if (path.isEmpty()) return; val back = state.matrix.invert() ?: return; check(state.stroke); draw(ink(state.stroke), { listOf(Item.Stroke(path.transformed(back), pen(), it)) }) }
    fun clip(path: KitePath, rule: FillRule) { state.clip = ClipNode(state.clip, null, PathFigure(path, rule)) }
    fun clear(x: Double, y: Double, w: Double, h: Double) {
        if (!(x.isFinite() && y.isFinite() && w.isFinite() && h.isFinite()) || w == 0.0 || h == 0.0) return
        val t = bits.surface ?: return
        val m = state.matrix; val empty = if (isOpaque) 0xFF000000.toInt() else 0
        if (state.clip == null && m.b == 0.0 && m.c == 0.0) {
            val x0 = m.transformX(x, 0.0); val x1 = m.transformX(x + w, 0.0); val y0 = m.transformY(0.0, y); val y1 = m.transformY(0.0, y + h)
            val l = minOf(x0, x1).coerceIn(0.0, t.width.toDouble()); val r = maxOf(x0, x1).coerceIn(0.0, t.width.toDouble()); val a = minOf(y0, y1).coerceIn(0.0, t.height.toDouble()); val b = maxOf(y0, y1).coerceIn(0.0, t.height.toDouble())
            if (listOf(l, r, a, b).all { abs(it - it.roundToInt()) < 1e-6 }) {
                val p = t.asPixelBuffer().ints
                for (row in a.roundToInt() until b.roundToInt()) p.fill(empty, row * t.width + l.roundToInt(), row * t.width + r.roundToInt())
                bits.touched(); return
            }
        }
        val before = state; val s = State(); s.matrix = m; s.clip = before.clip; s.operation = "destination-out"
        state = s; try { fill(box(x, y, w, h), FillRule.NonZero) } finally { state = before }
    }
    fun box(x: Double, y: Double, w: Double, h: Double): KitePath { val t = Track(""); t.matrix = state.matrix; t.rect(x, y, w, h); return t.build() }

    fun image(p: PixelSource, sx0: Double, sy0: Double, sw0: Double, sh0: Double, dx0: Double, dy0: Double, dw0: Double, dh0: Double) {
        if (listOf(sx0, sy0, sw0, sh0, dx0, dy0, dw0, dh0).any { !it.isFinite() } || sw0 == 0.0 || sh0 == 0.0 || dw0 == 0.0 || dh0 == 0.0) return
        fun turn(a: Double, b: Double) = if (b < 0) a + b to -b else a to b
        var (sx, sw) = turn(sx0, sw0); var (sy, sh) = turn(sy0, sh0); var (dx, dw) = turn(dx0, dw0); var (dy, dh) = turn(dy0, dh0)
        // The part of the picture that exists.
        val kx = dw / sw; val ky = dh / sh; val w = p.columns.toDouble(); val h = p.rows.toDouble()
        val l = max(sx, 0.0); val r = min(sx + sw, w); val t = max(sy, 0.0); val b = min(sy + sh, h)
        if (r <= l || b <= t) return
        dx += (l - sx) * kx; dy += (t - sy) * ky; dw = (r - l) * kx; dh = (b - t) * ky; sx = l; sy = t; sw = r - l; sh = b - t
        if (p is CanvasBits) p.ready()
        var d = p.drawn() ?: return
        if (p === bits) { val copy = bits.surface!!.snapshot(); d = BitmapPicture(Any(), bits.columns, bits.rows, w, h) { _, _ -> copy } }
        if (p.isTainted) bits.isTainted = true
        // A dense picture counts in its own pixels here.
        val u = if (d.width > 0) d.width / w else 1.0; val v = if (d.height > 0) d.height / h else 1.0
        draw(PICTURE, { listOf(Item.Image(d, sx * u, sy * v, sw * u, sh * v, RoundRect(dx, dy, dx + dw, dy + dh), scaling())) })
    }

    // ---- Text ----

    fun isRtl(): Boolean = when (state.direction) { "rtl" -> true; "ltr" -> false; else -> bits.element?.takeIf { it.isConnected }?.let { window.styles.ready().let { t -> t.update(); t.style(it) } }?.isRtl == true }
    fun line(t: String): TextLine {
        val s = state; val language = if (s.language != "inherit") s.language else { var e: KiteElement? = bits.element; while (e != null && e.attribute("lang") == null) e = e.parent as? KiteElement; e?.attribute("lang").orEmpty() }
        return text.line(s.look.copy(isRtl = isRtl(), language = language), t.map { if (it in " \t\n\r\u000C") ' ' else it }.joinToString(""))
    }
    /** How far the start of the line is to the left of the place that the script names, and how far that place is above the baseline. */
    fun anchor(l: TextLine): Pair<Double, Double> {
        val s = state; val end = isRtl()
        val x = when (s.align) { "center" -> l.width / 2; "right" -> l.width; "end" -> if (end) 0.0 else l.width; "start" -> if (end) l.width else 0.0; else -> 0.0 }
        val y = when (s.baseline) { "top" -> l.emAscent; "hanging" -> l.ascent * 0.8; "middle" -> (l.emAscent - l.emDescent) / 2; "ideographic", "bottom" -> if (s.baseline == "bottom") -l.emDescent else -l.descent; else -> 0.0 }
        return x to y
    }
    fun write(t: String, x: Double, y: Double, most: Double?, isStroke: Boolean) {
        if (!x.isFinite() || !y.isFinite() || most != null && (!most.isFinite() || most <= 0)) return
        val l = line(t); if (l.items.isEmpty()) return
        val (ax, ay) = anchor(l)
        val k = if (most != null && l.width > most) most / l.width else 1.0
        val m = if (k == 1.0) null else KiteMatrix(k, 0.0, 0.0, 1.0, x - x * k, 0.0)
        val style = if (isStroke) state.stroke else state.fill; check(style)
        val pen = if (isStroke) pen() else null
        draw(ink(style), { i -> l.items.map { g -> Item.Glyphs(g.face, g.size, g.glyphs, DoubleArray(g.xs.size) { g.xs[it] + x - ax }, DoubleArray(g.ys.size) { g.ys[it] + y + ay }, i, g.turns, g.isSlanted, g.bold, pen, g.text, 0.0, m) } })
    }

    fun setFont(v: String) { val f = text.font(v, bits.element?.takeIf { it.isConnected }?.let { window.styles.ready().let { t -> t.update(); t.style(it) } }) ?: return; state.look = state.look.copy(font = f) }
    fun setFilter(v: String) { val f = text.filters(v, bits.columns.toDouble(), bits.rows.toDouble(), state.look, bits.element) ?: return; state.filter = v; state.filters = f }
    fun color(v: String) = text.color(v, bits.element)

    private companion object {
        /** Stands for the ink of a picture, which has its own colors. */
        val PICTURE = Ink.Flat(-1)
        /** The operations that change only pixels under the figure, as the rasterizer has them. */
        val BLENDS = mapOf(
            "source-over" to KiteBlendMode.Normal, "lighter" to KiteBlendMode.Plus, "multiply" to KiteBlendMode.Multiply, "screen" to KiteBlendMode.Screen, "overlay" to KiteBlendMode.Overlay, "darken" to KiteBlendMode.Darken,
            "lighten" to KiteBlendMode.Lighten, "color-dodge" to KiteBlendMode.ColorDodge, "color-burn" to KiteBlendMode.ColorBurn, "hard-light" to KiteBlendMode.HardLight, "soft-light" to KiteBlendMode.SoftLight,
            "difference" to KiteBlendMode.Difference, "exclusion" to KiteBlendMode.Exclusion, "hue" to KiteBlendMode.Hue, "saturation" to KiteBlendMode.Saturation, "color" to KiteBlendMode.Color, "luminosity" to KiteBlendMode.Luminosity,
        )
    }
}

internal val OPERATIONS = setOf("clear", "source-over", "source-in", "source-out", "source-atop", "destination-over", "destination-in", "destination-out", "destination-atop", "lighter", "copy", "xor", "multiply", "screen", "overlay", "darken", "lighten", "color-dodge", "color-burn", "hard-light", "soft-light", "difference", "exclusion", "hue", "saturation", "color", "luminosity")

private fun canvasSide(e: KiteElement, name: String, other: Int): Int = parseInteger(e.attribute(name))?.takeIf { it in 0..Int.MAX_VALUE }?.toInt() ?: other
internal fun Window.canvasOf(e: KiteElement): CanvasBits = e.more.canvas ?: CanvasBits(page.windows.firstOrNull { it.document === e.ownerDocument } ?: this, e, canvasSide(e, "width", 300), canvasSide(e, "height", 150)).also { e.more.canvas = it }
/** `width` or `height` was written, which clears a canvas even when the number is the same. */
internal fun canvasResized(e: KiteElement) { val c = e.moreOrNull?.canvas ?: return; if (!c.isGiven) c.resize(canvasSide(e, "width", 300), canvasSide(e, "height", 150)) }

/** A picture of an `img` or an SVG `image` as a source. */
private class ElementPicture(override val columns: Int, override val rows: Int, override val isTainted: Boolean, private val d: Drawn) : PixelSource { override fun drawn() = d }

/** What [o] shows, or null when it has nothing yet. */
private fun Window.source(o: Any?, what: String): PixelSource? = when {
    o is KiteElement && o.isHtml("canvas") -> canvasOf(o).also { if (it.columns == 0 || it.rows == 0) throw ScriptError("InvalidStateError", "$what: The image argument is a canvas element with a width or height of 0.") }
    o is OffscreenObject -> o.bits.also { if (it.columns == 0 || it.rows == 0) throw ScriptError("InvalidStateError", "$what: The image argument is an OffscreenCanvas element with a width or height of 0.") }
    o is BitmapObject -> { if (o.pixels == null) throw ScriptError("InvalidStateError", "$what: The image source is detached."); o }
    o is KiteElement && (o.isHtml("img") || o.isSvg && o.localName == "image") -> {
        if (o.isHtml && page.images.isWaiting(o)) return null
        val p = if (o.isSvg) (o.attribute("href") ?: o.getAttributeNS("http://www.w3.org/1999/xlink", "href"))?.let { page.resolve(o.ownerDocument, it) }?.let { page.images.load(this, it) } else page.images.of(o)
        if (p?.hasFailed == true) throw ScriptError("InvalidStateError", "$what: The HTMLImageElement provided is in the 'broken' state.")
        val d = if (p?.isReady == true) painting.picture(o) else null
        val s = p?.size
        if (d == null || p == null || p.isEmpty) null else ElementPicture((s?.width ?: s?.height?.let { h -> s.ratio?.times(h) } ?: 300.0).roundToInt(), (s?.height ?: s?.width?.let { w -> s.ratio?.let { w / it } } ?: 150.0).roundToInt(), p.isForeign, d)
    }
    o is KiteElement && o.isHtml("video") -> null
    else -> throw ScriptError("TypeError", "$what: The provided value is not of type '(CSSImageValue or HTMLCanvasElement or HTMLImageElement or HTMLVideoElement or ImageBitmap or OffscreenCanvas or SVGImageElement or VideoFrame)'.")
}
private fun Window.bitsOf(o: Any?): CanvasBits = if (o is OffscreenObject) o.bits else canvasOf(o as KiteElement)

private fun colorText(c: CssColor): String { if (c.space != ColorSpace.SRGB || !c.isLegacy && c.name == null) return c.toString(); val p = c.argb; return if (c.alpha >= 1) "#" + (p and 0xFFFFFF).toString(16).padStart(6, '0') else CssColor(ColorSpace.SRGB, c.a, c.b, c.c, c.alpha, true).toString() }

internal fun Behaviours.canvas() {
    fun side(v: Double) { if (!v.isFinite() || v <= -1 || v > 9007199254740991.0) throw ScriptError("TypeError", "Value is outside the 'unsigned long long' value range.") }
    for (n in listOf("width" to 300, "height" to 150)) {
        get<KiteElement>("HTMLCanvasElement.${n.first}") { it.moreOrNull?.canvas?.takeIf { b -> b.isGiven }?.let { b -> if (n.first == "width") b.columns else b.rows } ?: canvasSide(it, n.first, n.second) }
        set<KiteElement>("HTMLCanvasElement.${n.first}") { e, c -> if (e.moreOrNull?.canvas?.isGiven == true) throw ScriptError("InvalidStateError", "Cannot resize canvas after call to transferControlToOffscreen()."); val v = c.number(0).toLong() and 0xffffffffL; e.setAttribute(n.first, (if (v > Int.MAX_VALUE) n.second else v).toString()) }
        get<OffscreenObject>("OffscreenCanvas.${n.first}") { if (n.first == "width") it.bits.columns else it.bits.rows }
        set<OffscreenObject>("OffscreenCanvas.${n.first}") { o, c -> side(c.number(0)); val v = c.number(0).toInt().coerceAtLeast(0); if (n.first == "width") o.bits.resize(v, o.bits.rows) else o.bits.resize(o.bits.columns, v) }
    }
    add("OffscreenCanvas.new") { _, c -> side(c.number(0)); side(c.number(1)); OffscreenObject(CanvasBits(this, null, c.number(0).toInt().coerceAtLeast(0), c.number(1).toInt().coerceAtLeast(0))) }
    on<Internals>("KiteInternals.canvasContext") { _, c ->
        val o = page.objectAt(c.host(0)); val b = bitsOf(o)
        if (b.isGiven && o is KiteElement) throw ScriptError("InvalidStateError", "Failed to execute 'getContext' on 'HTMLCanvasElement': Cannot get context from a canvas that has transferred its control to offscreen.")
        b.context ?: Context2D(b, o!!, c.flag(1)).also { b.context = it }
    }
    on<Internals>("KiteInternals.canvasGive") { _, c ->
        val b = canvasOf(page.objectAt(c.host(0)) as KiteElement)
        if (b.context != null || b.isGiven) throw ScriptError("InvalidStateError", "Failed to execute 'transferControlToOffscreen' on 'HTMLCanvasElement': Cannot transfer control from a canvas that ${if (b.isGiven) "has already been transferred" else "has a rendering context"}.")
        // Both show the same pixels.
        b.isGiven = true; OffscreenObject(b)
    }
    for (n in listOf("CanvasRenderingContext2D", "OffscreenCanvasRenderingContext2D")) context(n)
    on<GradientObject>("CanvasGradient.addColorStop") { g, c ->
        val o = c.number(0); if (o < 0 || o > 1) throw ScriptError("IndexSizeError", "Failed to execute 'addColorStop' on 'CanvasGradient': The provided value (${numberText(o)}) is outside the range (0.0, 1.0).")
        val v = canvasText.color(c.text(1), null) ?: throw ScriptError("SyntaxError", "Failed to execute 'addColorStop' on 'CanvasGradient': The value provided ('${c.text(1)}') could not be parsed as a color.")
        g.offsets.add(o); g.colors.add(v.argb); Undefined
    }
    on<Internals>("KiteInternals.canvasPattern") { _, c -> val m = c.text(1).split(' ').map { it.toDouble() }; (page.objectAt(c.host(0)) as PatternObject).matrix = KiteMatrix(m[0], m[1], m[2], m[3], m[4], m[5]); Undefined }
    get<BitmapObject>("ImageBitmap.width") { if (it.pixels == null) 0 else it.columns }; get<BitmapObject>("ImageBitmap.height") { if (it.pixels == null) 0 else it.rows }
    on<BitmapObject>("ImageBitmap.close") { b, _ -> b.pixels?.let { page.account.charge(-it.size * 4L) }; b.pixels = null }

    add("Path2D.new") { _, c -> Track().also { t -> val from = page.objectAt(c.host(0)) as? Track; if (from != null) t.add(from.build(), KiteMatrix.IDENTITY) else if (c.isText(0)) t.add(Shapes.path(c.text(0)), KiteMatrix.IDENTITY) } }
    path<Track>("Path2D") { it }

    fun metric(n: String, f: (MetricsObject) -> Double) = get<MetricsObject>("TextMetrics.$n") { f(it) }
    metric("width") { it.line.width }
    metric("actualBoundingBoxLeft") { it.start - it.line.left }; metric("actualBoundingBoxRight") { it.line.right - it.start }
    metric("fontBoundingBoxAscent") { it.line.ascent - it.base }; metric("fontBoundingBoxDescent") { it.line.descent + it.base }
    metric("actualBoundingBoxAscent") { -it.line.top - it.base }; metric("actualBoundingBoxDescent") { it.line.bottom + it.base }
    metric("emHeightAscent") { it.line.emAscent - it.base }; metric("emHeightDescent") { it.line.emDescent + it.base }
    metric("hangingBaseline") { it.line.ascent * 0.8 - it.base }; metric("alphabeticBaseline") { -it.base }; metric("ideographicBaseline") { -it.line.descent - it.base }

    // ---- What the prelude asks ----

    fun on(n: String, f: Window.(CallFrame) -> Any?) = on<Internals>("KiteInternals.$n") { _, c -> f(this, c) }
    on("canvasRound") { c ->
        val v = c.text(1).split(' ').map { it.toDoubleOrNull() ?: Double.NaN }.toDoubleArray()
        when (val o = page.objectAt(c.host(0))) { is Context2D -> o.track.roundRect(v); is Track -> o.roundRect(v) }; Undefined
    }
    on("canvasDash") { c ->
        val s = (page.objectAt(c.host(0)) as Context2D).state
        if (c.has(1)) { val v = c.text(1).split(' ').filter { it.isNotEmpty() }.map { it.toDoubleOrNull() ?: -1.0 }; if (v.all { it >= 0 && it.isFinite() }) s.dash = (if (v.size % 2 == 0) v else v + v).toDoubleArray() }
        s.dash.toList()
    }
    on("pathAdd") { c -> val m = c.text(2).split(' ').map { it.toDouble() }; if (m.all { it.isFinite() }) (page.objectAt(c.host(0)) as Track).add((page.objectAt(c.host(1)) as Track).build(), KiteMatrix(m[0], m[1], m[2], m[3], m[4], m[5])); Undefined }
    // A CSS transform as sixteen numbers and whether it is flat, or null for a wrong one.
    on("matrixText") { c -> canvasText.matrix(c.text(0))?.let { m -> m.first.m.toList() + if (m.second) 1.0 else 0.0 } }
    on("canvasMatrix") { c -> val m = (page.objectAt(c.host(0)) as Context2D).state.matrix; listOf(m.a, m.b, m.c, m.d, m.e, m.f) }
    on("canvasRead") { c ->
        val o = page.objectAt(c.host(0)) as Context2D; val b = o.bits
        if (b.isTainted) throw ScriptError("SecurityError", "Failed to execute 'getImageData' on '${o.iface}': The canvas has been tainted by cross-origin data.")
        val x = c.int(1); val y = c.int(2); val w = c.int(3); val h = c.int(4)
        if (w.toLong() * h > CanvasBits.MOST) throw ScriptError("RangeError", "Failed to execute 'getImageData' on '${o.iface}': Out of memory at ImageData creation")
        val out = ByteArray(w * h * 4); val p = b.ready()?.asPixelBuffer()?.ints
        if (p != null) for (r in maxOf(0, -y) until minOf(h.toLong(), b.rows.toLong() - y).toInt()) for (k in maxOf(0, -x) until minOf(w.toLong(), b.columns.toLong() - x).toInt()) {
            val v = CanvasBits.straight(p[(y + r) * b.columns + x + k]); val i = (r * w + k) * 4
            out[i] = (v shr 16).toByte(); out[i + 1] = (v shr 8).toByte(); out[i + 2] = v.toByte(); out[i + 3] = (v ushr 24).toByte()
        }
        ScriptBytes(out)
    }
    on("canvasWrite") { c ->
        val b = (page.objectAt(c.host(0)) as Context2D).bits; val data = c.bytes(1)!!
        val (w, h, dx, dy, sx, sy, sw, sh) = c.text(2).split(' ').map { it.toDouble().toInt() }.let { Eight(it) }
        val p = b.ready()?.asPixelBuffer()?.ints
        if (p != null) {
            val isOpaque = b.context?.isOpaque == true
            for (r in maxOf(0, sy, -dy) until minOf(h, sy + sh, b.rows - dy)) for (k in maxOf(0, sx, -dx) until minOf(w, sx + sw, b.columns - dx)) {
                val i = (r * w + k) * 4; if (i + 3 >= data.size) continue
                val v = CanvasBits.multiplied((data[i + 3].toInt() and 255 shl 24) or (data[i].toInt() and 255 shl 16) or (data[i + 1].toInt() and 255 shl 8) or (data[i + 2].toInt() and 255))
                p[(dy + r) * b.columns + dx + k] = if (isOpaque) v or 0xFF000000.toInt() else v
            }
            b.touched()
        }
        Undefined
    }
    fun encode(w: Window, c: CallFrame): Pair<String, ByteArray>? {
        val o = w.page.objectAt(c.host(0)); val b = w.bitsOf(o)
        if (b.isTainted) throw ScriptError("SecurityError", "Tainted canvases may not be exported.")
        val m = b.bitmap() ?: return null
        val quality = c.number(2)
        if (c.text(1) == "image/jpeg" && m.width < 65536 && m.height < 65536) {
            // This format has no alpha: what is behind counts as black.
            val p = w.bitsOf(o).ready()!!.asPixelBuffer().ints
            return "image/jpeg" to Jpeg.encode(p, m.width, m.height, if (quality in 0.0..1.0) quality else 0.92)
        }
        return if (c.text(1) == "image/webp") "image/webp" to (if (quality >= 1) ImageKodec.encodeWebp(m) else ImageKodec.encodeWebp(m, ((if (quality in 0.0..1.0) quality else 0.8) * 100).roundToInt())) else "image/png" to ImageKodec.encodePng(m)
    }
    on("canvasEncode") { c -> encode(this, c)?.let { ScriptBytes(it.second) } }
    on("canvasUrl") { c -> encode(this, c)?.let { "data:${it.first};base64,${kotlin.io.encoding.Base64.encode(it.second)}" } ?: "data:," }
    // A picture from a source, cut and scaled: "x y width height newWidth newHeight flip nearest", with - for what is not said.
    on("canvasBitmap") { c ->
        val what = "Failed to execute 'createImageBitmap' on 'Window'"
        val o = page.objectAt(c.host(0)); val p = source(o, what) ?: throw ScriptError("InvalidStateError", "$what: The provided element is not ready.")
        val a = c.text(1).split(' ').map { it.toDoubleOrNull() }
        val sx = a[0] ?: 0.0; val sy = a[1] ?: 0.0; val sw = a[2] ?: p.columns.toDouble(); val sh = a[3] ?: p.rows.toDouble()
        val w = (a[4] ?: a[5]?.let { it * abs(sw) / abs(sh) } ?: abs(sw)).let { ceil(it).toInt() }; val h = (a[5] ?: a[4]?.let { it * abs(sh) / abs(sw) } ?: abs(sh)).let { ceil(it).toInt() }
        if (w.toLong() * h > CanvasBits.MOST) throw ScriptError("InvalidStateError", "$what: The ImageBitmap could not be allocated.")
        val b = CanvasBits(this, null, w, h); val x = Context2D(b, b, false)
        if (a[7] != null) x.state.isSmooth = false
        if (a[6] != null) x.matrix(KiteMatrix(1.0, 0.0, 0.0, -1.0, 0.0, h.toDouble()))
        x.image(p, sx, sy, sw, sh, 0.0, 0.0, w.toDouble(), h.toDouble())
        BitmapObject(b.ready()!!.asPixelBuffer().ints, w, h, p.isTainted)
    }
    on("canvasDecode") { c ->
        val b = (try { ImageKodec.decode(c.bytes(0)!!, applyOrientation = true) } catch (e: Exception) { null }) ?: throw ScriptError("InvalidStateError", "The source image could not be decoded.")
        page.account.charge(b.argb.size * 4L); BitmapObject(IntArray(b.argb.size) { CanvasBits.multiplied(b.argb[it]) }, b.width, b.height, false)
    }
    // The pixels of an OffscreenCanvas move out, and it starts anew.
    // Another OffscreenCanvas with the same pixels, for a transfer. The old one is empty after it.
    on("canvasMove") { c ->
        val o = page.objectAt(c.host(0)) as OffscreenObject
        if (o.isGone) throw ScriptError("DataCloneError", "Failed to execute 'postMessage' on 'Window': An OffscreenCanvas could not be cloned because it was detached.")
        if (o.bits.context != null) throw ScriptError("InvalidStateError", "Failed to execute 'postMessage' on 'Window': Cannot transfer an OffscreenCanvas that has a rendering context.")
        OffscreenObject(o.bits).also { o.isGone = true; o.bits = CanvasBits(this, null, 0, 0) }
    }
    on("canvasGone") { c -> (page.objectAt(c.host(0)) as? OffscreenObject)?.isGone == true }
    on("canvasTake") { c -> val b = (page.objectAt(c.host(0)) as OffscreenObject).bits; if (b.context == null) throw ScriptError("InvalidStateError", "Failed to execute 'transferToImageBitmap' on 'OffscreenCanvas': Cannot transfer an ImageBitmap from an OffscreenCanvas with no context"); val s = b.ready()!!; BitmapObject(s.snapshot().ints, b.columns, b.rows, b.isTainted).also { s.clear(KiteColor.TRANSPARENT); b.touched() } }
}
private class Eight(private val v: List<Int>) { operator fun component1() = v[0]; operator fun component2() = v[1]; operator fun component3() = v[2]; operator fun component4() = v[3]; operator fun component5() = v[4]; operator fun component6() = v[5]; operator fun component7() = v[6]; operator fun component8() = v[7] }

/** The members that a context and a `Path2D` share. */
private inline fun <reified T> Behaviours.path(i: String, crossinline of: (T) -> Track) {
    on<T>("$i.closePath") { t, _ -> of(t).close() }
    on<T>("$i.moveTo") { t, c -> of(t).moveTo(c.number(0), c.number(1)) }
    on<T>("$i.lineTo") { t, c -> of(t).lineTo(c.number(0), c.number(1)) }
    on<T>("$i.quadraticCurveTo") { t, c -> of(t).quadTo(c.number(0), c.number(1), c.number(2), c.number(3)) }
    on<T>("$i.bezierCurveTo") { t, c -> of(t).curveTo(c.number(0), c.number(1), c.number(2), c.number(3), c.number(4), c.number(5)) }
    on<T>("$i.arcTo") { t, c -> of(t).arcTo(c.number(0), c.number(1), c.number(2), c.number(3), c.number(4)) }
    on<T>("$i.rect") { t, c -> of(t).rect(c.number(0), c.number(1), c.number(2), c.number(3)) }
    on<T>("$i.arc") { t, c -> of(t).arc(c.number(0), c.number(1), c.number(2), c.number(2), 0.0, c.number(3), c.number(4), c.flag(5)) }
    on<T>("$i.ellipse") { t, c -> of(t).arc(c.number(0), c.number(1), c.number(2), c.number(3), c.number(4), c.number(5), c.number(6), c.flag(7)) }
}

private fun Behaviours.context(i: String) {
    fun <V> attribute(n: String, read: (Context2D.State) -> V, write: Window.(Context2D, CallFrame) -> Unit) { get<Context2D>("$i.$n") { read(it.state) }; set<Context2D>("$i.$n") { o, c -> write(this, o, c) } }
    fun number(n: String, read: (Context2D.State) -> Double, isGood: (Double) -> Boolean, write: (Context2D.State, Double) -> Unit) = attribute(n, read) { o, c -> val v = c.number(0); if (v.isFinite() && isGood(v)) write(o.state, v) }
    fun word(n: String, words: Set<String>, read: (Context2D.State) -> String, write: (Context2D.State, String) -> Unit) = attribute(n, read) { o, c -> val v = c.text(0); if (v in words) write(o.state, v) }
    get<Context2D>("$i.canvas") { it.holder }
    number("globalAlpha", { it.alpha }, { it in 0.0..1.0 }) { s, v -> s.alpha = v }
    word("globalCompositeOperation", OPERATIONS, { it.operation }) { s, v -> s.operation = v }
    attribute("imageSmoothingEnabled", { it.isSmooth }) { o, c -> o.state.isSmooth = c.flag(0) }
    word("imageSmoothingQuality", setOf("low", "medium", "high"), { it.quality }) { s, v -> s.quality = v }
    fun style(n: String, read: (Context2D.State) -> Any, write: (Context2D.State, Any) -> Unit) = attribute(n, { s -> read(s).let { if (it is CssColor) colorText(it) else it } }) { o, c ->
        val v = if (c.host(0) != 0) page.objectAt(c.host(0)).takeIf { it is GradientObject || it is PatternObject } else if (c.isText(0)) o.color(c.text(0)) else null
        if (v != null) write(o.state, v)
    }
    style("fillStyle", { it.fill }) { s, v -> s.fill = v }; style("strokeStyle", { it.stroke }) { s, v -> s.stroke = v }
    number("shadowOffsetX", { it.shadowX }, { true }) { s, v -> s.shadowX = v }; number("shadowOffsetY", { it.shadowY }, { true }) { s, v -> s.shadowY = v }; number("shadowBlur", { it.shadowBlur }, { it >= 0 }) { s, v -> s.shadowBlur = v }
    attribute("shadowColor", { colorText(it.shadowColor) }) { o, c -> o.color(c.text(0))?.let { o.state.shadowColor = it } }
    attribute("filter", { it.filter }) { o, c -> o.setFilter(c.text(0)) }
    number("lineWidth", { it.lineWidth }, { it > 0 }) { s, v -> s.lineWidth = v }; number("miterLimit", { it.miter }, { it > 0 }) { s, v -> s.miter = v }; number("lineDashOffset", { it.dashOffset }, { true }) { s, v -> s.dashOffset = v }
    word("lineCap", setOf("butt", "round", "square"), { it.cap }) { s, v -> s.cap = v }; word("lineJoin", setOf("miter", "round", "bevel"), { it.join }) { s, v -> s.join = v }
    attribute("lang", { it.language }) { o, c -> o.state.language = c.text(0) }
    attribute("font", { it.look.font }) { o, c -> o.setFont(c.text(0)) }
    word("textAlign", setOf("start", "end", "left", "right", "center"), { it.align }) { s, v -> s.align = v }
    word("textBaseline", setOf("top", "hanging", "middle", "alphabetic", "ideographic", "bottom"), { it.baseline }) { s, v -> s.baseline = v }
    word("direction", setOf("ltr", "rtl", "inherit"), { it.direction }) { s, v -> s.direction = v }
    fun spacing(n: String, read: (TextLook) -> String, write: (TextLook, String) -> TextLook) = attribute(n, { read(it.look) }) { o, c -> val v = DeclarationBlock.parse("letter-spacing:${c.text(0)}").declarations.firstOrNull()?.value; if (v is Dimension) o.state.look = write(o.state.look, v.toString()) }
    spacing("letterSpacing", { it.letters }) { l, v -> l.copy(letters = v) }; spacing("wordSpacing", { it.words }) { l, v -> l.copy(words = v) }
    word("fontKerning", setOf("auto", "normal", "none"), { it.look.kerning }) { s, v -> s.look = s.look.copy(kerning = v) }
    word("fontStretch", setOf("ultra-condensed", "extra-condensed", "condensed", "semi-condensed", "normal", "semi-expanded", "expanded", "extra-expanded", "ultra-expanded"), { it.look.stretch }) { s, v -> s.look = s.look.copy(stretch = v) }
    word("fontVariantCaps", setOf("normal", "small-caps", "all-small-caps", "petite-caps", "all-petite-caps", "unicase", "titling-caps"), { it.look.caps }) { s, v -> s.look = s.look.copy(caps = v) }
    word("textRendering", setOf("auto", "optimizeSpeed", "optimizeLegibility", "geometricPrecision"), { it.look.rendering }) { s, v -> s.look = s.look.copy(rendering = v) }

    on<Context2D>("$i.save") { o, _ -> o.save() }; on<Context2D>("$i.restore") { o, _ -> o.restore() }
    on<Context2D>("$i.reset") { o, _ -> o.bits.resize(o.bits.columns, o.bits.rows) }
    on<Context2D>("$i.isContextLost") { _, _ -> false }
    on<Context2D>("$i.scale") { o, c -> o.apply(KiteMatrix.scaling(c.number(0), c.number(1))) }
    on<Context2D>("$i.rotate") { o, c -> val a = c.number(0); if (a.isFinite()) o.apply(KiteMatrix(cos(a), sin(a), -sin(a), cos(a), 0.0, 0.0)) }
    on<Context2D>("$i.translate") { o, c -> o.apply(KiteMatrix.translation(c.number(0), c.number(1))) }
    fun six(c: CallFrame) = KiteMatrix(c.number(0), c.number(1), c.number(2), c.number(3), c.number(4), c.number(5))
    on<Context2D>("$i.transform") { o, c -> o.apply(six(c)) }
    on<Context2D>("$i.resetTransform") { o, _ -> o.matrix(KiteMatrix.IDENTITY) }
    on<Context2D>("$i.setTransform") { o, c -> val m = if (c.has(5)) six(c) else KiteMatrix.IDENTITY; if (listOf(m.a, m.b, m.c, m.d, m.e, m.f).all { it.isFinite() }) o.matrix(m) }
    on<Context2D>("$i.createLinearGradient") { _, c -> GradientObject(0, DoubleArray(4) { c.number(it) }) }
    on<Context2D>("$i.createRadialGradient") { _, c -> for (k in listOf(2, 5)) if (c.number(k) < 0) throw ScriptError("IndexSizeError", "Failed to execute 'createRadialGradient' on '$i': The ${if (k == 2) "r0" else "r1"} provided is less than 0."); GradientObject(1, DoubleArray(6) { c.number(it) }) }
    on<Context2D>("$i.createConicGradient") { _, c -> GradientObject(2, DoubleArray(3) { c.number(it) }) }
    on<Context2D>("$i.createPattern") { _, c ->
        val what = "Failed to execute 'createPattern' on '$i'"; val r = c.text(1).ifEmpty { "repeat" }
        if (r !in setOf("repeat", "repeat-x", "repeat-y", "no-repeat")) throw ScriptError("SyntaxError", "$what: The provided type ('$r') is not one of 'repeat', 'no-repeat', 'repeat-x', or 'repeat-y'.")
        val p = source(page.objectAt(c.host(0)), what)
        if (p == null || p.columns == 0 || p.rows == 0) null else {
            val d = if (p is CanvasBits) { val s = p.ready()?.snapshot(); if (s == null) null else BitmapPicture(Any(), p.columns, p.rows, p.columns.toDouble(), p.rows.toDouble()) { _, _ -> s } } else p.drawn()
            d?.let { PatternObject(it, p.columns.toDouble(), p.rows.toDouble(), r, p.isTainted) }
        }
    }
    on<Context2D>("$i.clearRect") { o, c -> o.clear(c.number(0), c.number(1), c.number(2), c.number(3)) }
    on<Context2D>("$i.fillRect") { o, c -> val w = c.number(2); val h = c.number(3); if (w != 0.0 && h != 0.0) o.fill(o.box(c.number(0), c.number(1), w, h), FillRule.NonZero) }
    on<Context2D>("$i.strokeRect") { o, c ->
        val x = c.number(0); val y = c.number(1); val w = c.number(2); val h = c.number(3)
        if (w == 0.0 && h == 0.0) Unit else if (w == 0.0 || h == 0.0) { val t = Track(""); t.matrix = o.state.matrix; t.moveTo(x, y); t.lineTo(x + w, y + h); t.close(); o.stroke(t.build()) } else o.stroke(o.box(x, y, w, h))
    }
    on<Context2D>("$i.beginPath") { o, _ -> o.track.clear() }
    path<Context2D>(i) { it.track }
    fun rule(c: CallFrame, k: Int): FillRule { if (!c.has(k)) return FillRule.NonZero; return when (val v = c.text(k)) { "nonzero" -> FillRule.NonZero; "evenodd" -> FillRule.EvenOdd; else -> throw ScriptError("TypeError", "The provided value '$v' is not a valid enum value of type CanvasFillRule.") } }
    fun figure(w: Window, o: Context2D, c: CallFrame): KitePath? = (w.page.objectAt(c.host(0)) as? Track)?.build()?.transformed(o.state.matrix)
    on<Context2D>("$i.fill") { o, c -> val p = figure(this, o, c); o.fill(p ?: o.track.build(), rule(c, if (p == null) 0 else 1)) }
    on<Context2D>("$i.stroke") { o, c -> o.stroke(figure(this, o, c) ?: o.track.build()) }
    on<Context2D>("$i.clip") { o, c -> val p = figure(this, o, c); o.clip(p ?: o.track.build(), rule(c, if (p == null) 0 else 1)) }
    on<Context2D>("$i.isPointInPath") { o, c -> val p = figure(this, o, c); val k = if (p == null) 0 else 1; val r = rule(c, k + 2); val x = c.number(k); val y = c.number(k + 1); o.state.matrix.invert() != null && x.isFinite() && y.isFinite() && covers(PathFigure(p ?: o.track.build(), r), x, y) }
    on<Context2D>("$i.isPointInStroke") { o, c ->
        val p = figure(this, o, c); val k = if (p == null) 0 else 1; val x = c.number(k); val y = c.number(k + 1); val back = o.state.matrix.invert()
        back != null && x.isFinite() && y.isFinite() && covers(PathFigure((p ?: o.track.build()).transformed(back).strokeOutline(o.pen())), back.transformX(x, y), back.transformY(x, y))
    }
    if (i[0] == 'C') on<Context2D>("$i.drawFocusIfNeeded") { o, c ->
        val p = figure(this, o, c); val e = page.objectAt(c.host(if (p == null) 0 else 1)) as? KiteElement ?: throw ScriptError("TypeError", "Failed to execute 'drawFocusIfNeeded' on '$i': parameter 1 is not of type 'Element'.")
        if (focused === e) { o.save(); o.state.stroke = CssColor.rgb(0xFF005FCC.toInt()); o.state.lineWidth = 2.0; o.stroke(p ?: o.track.build()); o.restore() }
    }
    on<Context2D>("$i.fillText") { o, c -> o.write(c.text(0), c.number(1), c.number(2), if (c.has(3)) c.number(3) else null, false) }
    on<Context2D>("$i.strokeText") { o, c -> o.write(c.text(0), c.number(1), c.number(2), if (c.has(3)) c.number(3) else null, true) }
    on<Context2D>("$i.measureText") { o, c -> val l = o.line(c.text(0)); val (x, y) = o.anchor(l); MetricsObject(l, x, y) }
    on<Context2D>("$i.drawImage") { o, c ->
        val what = "Failed to execute 'drawImage' on '$i'"
        val n = (0 until c.size).count { c.has(it) }
        if (n != 3 && n != 5 && n != 9) throw ScriptError("TypeError", "$what: Valid arities are: [3, 5, 9], but $n arguments provided.")
        val p = source(page.objectAt(c.host(0)), what)
        fun v(k: Int) = c.number(k)
        if (p != null) { val w = p.columns.toDouble(); val h = p.rows.toDouble(); when (n) { 3 -> o.image(p, 0.0, 0.0, w, h, v(1), v(2), w, h); 5 -> o.image(p, 0.0, 0.0, w, h, v(1), v(2), v(3), v(4)); else -> o.image(p, v(1), v(2), v(3), v(4), v(5), v(6), v(7), v(8)) } }
    }
}
/** Whether a point is inside of a figure or on its edge. */
private fun covers(f: PathFigure, x: Double, y: Double): Boolean {
    if (HitTest.covers(f, x, y)) return true
    val b = f.path.bounds() ?: return false
    if (x < b.minX || x > b.maxX || y < b.minY || y > b.maxY) return false
    var px = 0.0; var py = 0.0; var sx = 0.0; var sy = 0.0
    // A part that is not closed ends where it began.
    fun near(qx: Double, qy: Double): Boolean { val dx = qx - px; val dy = qy - py; val l = dx * dx + dy * dy; val t = if (l == 0.0) 0.0 else (((x - px) * dx + (y - py) * dy) / l).coerceIn(0.0, 1.0); val d = hypot(px + dx * t - x, py + dy * t - y); px = qx; py = qy; return d < 1e-6 }
    fun along(point: (Double) -> Pair<Double, Double>): Boolean { for (k in 1..32) { val p = point(k / 32.0); if (near(p.first, p.second)) return true }; return false }
    for (s in f.path.segments) {
        val x0 = px; val y0 = py
        val hit = when (s) {
            is KitePath.Segment.MoveTo -> { val h = near(sx, sy); px = s.x; py = s.y; sx = px; sy = py; h }
            is KitePath.Segment.LineTo -> near(s.x, s.y)
            is KitePath.Segment.QuadTo -> along { t -> val u = 1 - t; (u * u * x0 + 2 * u * t * s.x1 + t * t * s.x2) to (u * u * y0 + 2 * u * t * s.y1 + t * t * s.y2) }
            is KitePath.Segment.CurveTo -> along { t -> val u = 1 - t; (u * u * u * x0 + 3 * u * u * t * s.x1 + 3 * u * t * t * s.x2 + t * t * t * s.x3) to (u * u * u * y0 + 3 * u * u * t * s.y1 + 3 * u * t * t * s.y2 + t * t * t * s.y3) }
            KitePath.Segment.Close -> near(sx, sy)
        }
        if (hit) return true
    }
    return near(sx, sy)
}
