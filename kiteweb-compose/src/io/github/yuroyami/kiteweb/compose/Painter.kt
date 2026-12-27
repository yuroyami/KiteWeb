@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.compose

import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.*
import kotlin.math.*

/** The letters and pictures of a page, by the numbers that its scenes use. */
internal class Assets {
    class Letters(val em: Float) { val paths = HashMap<Int, Path>() }
    val fonts = HashMap<Int, Letters>()
    val pictures = HashMap<Int, ImageBitmap>()
    fun clear() { fonts.clear(); pictures.clear() }
    /** Reads the outlines of a message, on any thread. They count up from the baseline. */
    class Outlines(val font: Int, val em: Float, list: ByteArray) {
        val paths = ArrayList<Pair<Int, Path>>()
        init { val r = ByteReader(list); repeat(r.int()) { val id = r.int(); paths.add(id to path(r.bytes(), r.floats(), false, -1f)) } }
    }
    fun add(o: Outlines) { val f = fonts.getOrPut(o.font) { Letters(if (o.em > 0) o.em else 1000f) }; for ((id, p) in o.paths) f.paths[id] = p }
}

internal fun path(verbs: ByteArray, p: FloatArray, isEvenOdd: Boolean, up: Float = 1f): Path {
    val o = Path(); if (isEvenOdd) o.fillType = PathFillType.EvenOdd
    var i = 0
    for (v in verbs) {
        val n = when (v.toInt()) { 0, 1 -> 2; 2 -> 4; 3 -> 6; else -> 0 }
        if (i + n > p.size) break
        when (v.toInt()) {
            0 -> o.moveTo(p[i], p[i + 1] * up); 1 -> o.lineTo(p[i], p[i + 1] * up)
            2 -> o.quadraticTo(p[i], p[i + 1] * up, p[i + 2], p[i + 3] * up)
            3 -> o.cubicTo(p[i], p[i + 1] * up, p[i + 2], p[i + 3] * up, p[i + 4], p[i + 5] * up)
            4 -> o.close()
        }
        i += n
    }
    return o
}

/** Draws scenes on a Compose canvas. One painter keeps what it made for the shapes and lines of one frame. */
internal class Painter(private val assets: Assets) {
    private val paths = HashMap<Any, Path>()
    private val shaders = HashMap<Any, Shader>()
    /**
     * Draws a scene. With [cuts], the numbers of places that the app fills now, it draws only what lies between two of them:
     * [part] 0 is everything below the first one, and the last part everything above the last one.
     */
    fun draw(canvas: Canvas, scene: Scene, base: FloatArray, bounds: Rect, scroll: (SceneSpace.Scroll) -> Offset?, cuts: List<Int> = emptyList(), part: Int = 0) {
        val firsts = if (cuts.isEmpty()) null else IntArray(scene.chunks.size + 1).also { var n = 0; for ((i, c) in scene.chunks.withIndex()) { it[i] = n; n += c.items.count { x -> x is SceneItem.Slot && x.id in cuts } }; it[scene.chunks.size] = n }
        Run(canvas, scene, Places(scene, base, scroll), bounds, sizeOf(base), 0, firsts, cuts, part).all()
    }

    private inner class Run(var canvas: Canvas, val scene: Scene, val places: Places, val bounds: Rect, val pixel: Float, val depth: Int, val firsts: IntArray? = null, val cuts: List<Int> = emptyList(), val part: Int = 0) {
        private val layers = scene.layers
        private var clip = -2
        private var pushed = 0
        private var limit = -1

        fun all() { group(0, scene.chunks.size, -1, 0) }

        /** The layer of [c] that lies directly in [outer], or -1. */
        private fun inner(layer: Int, outer: Int): Int { var x = layer; while (x >= 0 && layers[x].parent != outer) x = layers[x].parent; return x }

        /** Whether something between these chunks belongs to the part that is drawn. */
        private fun concerns(from: Int, to: Int) = firsts == null || part >= firsts[from] && part <= firsts[to]
        private fun group(from: Int, to: Int, outer: Int, level: Int) {
            var i = from
            while (i < to) {
                val c = scene.chunks[i]
                // Hardly a page has a hundred layers in each other, and the stack of the UI thread has an end.
                val l = if (c.layer == outer || level > 60) -1 else inner(c.layer, outer)
                if (l < 0) { if (concerns(i, i + 1)) chunk(c, i); i++; continue }
                var end = i + 1; while (end < to && inner(scene.chunks[end].layer, outer) == l) end++
                if (concerns(i, end)) layer(layers[l], l, i, end, level)
                i = end
            }
            unclip()
        }

        private fun layer(n: SceneLayer, id: Int, from: Int, to: Int, level: Int) {
            clip(n.clip)
            val held = pushed; val heldLimit = limit
            pushed = 0; clip = -2; if (n.clip >= 0) limit = n.clip
            val m = places.of(n.space); val k = sizeOf(m)
            val b = n.backdropBox
            if (n.backdrop.isNotEmpty() && b != null) {
                canvas.save(); concat(m); canvas.clipPath(box(b)); drawBackdrop(canvas, Rect(b.left, b.top, b.right, b.bottom), n.backdrop, 1f, n.opacity); canvas.restore()
            }
            val blend = BLENDS.getOrElse(n.blend) { BlendMode.SrcOver }
            val body = { c: Canvas ->
                val old = canvas; canvas = c
                group(from, to, id, level + 1)
                for (mask in n.masks) {
                    val p = Paint().apply { blendMode = BlendMode.DstIn; if (mask.isLuminance) colorFilter = LIGHT }
                    c.saveLayer(bounds, p)
                    if (mask.isLuminance) c.drawRect(bounds, Paint().apply { color = Color.Black })
                    if (depth < 16) Run(c, mask.scene, Places(mask.scene, places.of(-1)) { null }, bounds, pixel, depth + 1).all()
                    c.restore()
                }
                canvas = old
            }
            if (n.filters.isEmpty()) {
                canvas.saveLayer(bounds, Paint().apply { alpha = n.opacity; blendMode = blend }); body(canvas); canvas.restore()
            } else drawFiltered(canvas, bounds, n.filters, k, n.opacity, blend, body)
            pushed = held; limit = heldLimit; clip = n.clip
            unclip()
        }

        // ---- Clips ----

        private fun clip(c: Int) {
            if (c == clip) return
            unclip(); clip = c
            val path = ArrayList<Int>(); var x = c
            while (x >= 0 && x != limit) { path.add(x); x = scene.clips[x].parent }
            for (n in path.asReversed()) { canvas.save(); pushed++; push(scene.clips[n]) }
        }
        private fun unclip() { while (pushed > 0) { canvas.restore(); pushed-- }; clip = -2 }
        private fun push(c: SceneClip) {
            if (places.isAway(c.space)) { canvas.clipRect(0f, 0f, 0f, 0f); return }
            val m = places.of(c.space); val s = c.shapes.singleOrNull()
            // Clips of plain boxes end on whole pixels.
            if (s is SceneShape.Box && s.radii == null && isStraight(m)) { canvas.clipRect(x(m, s.left), y(m, s.top), max(x(m, s.left), x(m, s.right)), max(y(m, s.top), y(m, s.bottom))); return }
            val p = if (s != null) shape(s) else paths.getOrPut(c) { Path().also { o -> for (k in c.shapes) o.addPath(shape(k)) } }
            canvas.clipPath(through(p, m))
        }
        private fun x(m: FloatArray, v: Float) = floor((m[0] * v + m[12]).coerceIn(-1e6f, 1e6f) + 0.5f)
        private fun y(m: FloatArray, v: Float) = floor((m[5] * v + m[13]).coerceIn(-1e6f, 1e6f) + 0.5f)
        /** [p] as the canvas sees it through [m]. */
        private fun through(p: Path, m: FloatArray): Path = Path().also { o -> o.fillType = p.fillType; o.addPath(p); o.transform(Matrix(m.copyOf())) }

        // ---- Items ----

        private fun concat(m: FloatArray) { canvas.concat(Matrix(m)) }
        private fun chunk(c: SceneChunk, at: Int) {
            if (places.isAway(c.space)) return
            clip(c.clip)
            val m = places.of(c.space)
            canvas.save(); concat(m)
            val straight = isStraight(m)
            var seen = firsts?.get(at) ?: 0
            for (i in c.items) { if (i is SceneItem.Slot && i.id in cuts) seen++ else if (firsts == null || seen == part) item(i, m, straight) }
            canvas.restore()
        }
        private fun item(i: SceneItem, m: FloatArray, straight: Boolean) {
            when (i) {
                is SceneItem.Fill -> {
                    val s = i.shape; val flat = i.brush as? SceneBrush.Flat
                    if (s is SceneShape.Box && s.isEmpty) return
                    if (s is SceneShape.Box && s.radii == null && straight && !i.isSmooth && flat != null) {
                        val p = Paint().apply { color = Color(flat.argb); isAntiAlias = false }
                        val l = x(m, s.left); val t = y(m, s.top)
                        canvas.drawRect((l - m[12]) / m[0], (t - m[13]) / m[5], (x(m, s.right) - m[12]) / m[0], (y(m, s.bottom) - m[13]) / m[5], p); return
                    }
                    fill(shape(s), i.brush, null)
                }
                is SceneItem.Stroke -> {
                    val k = if (i.isFixed) pixel / sizeOf(m).coerceAtLeast(1e-6f) else 1f
                    fill(shape(i.shape), i.brush) { pen(it, i.pen, k) }
                }
                is SceneItem.Glyphs -> glyphs(i, m, straight)
                is SceneItem.Image -> image(i, m, straight)
                is SceneItem.Shadow -> shadow(i)
                is SceneItem.Slot -> Unit
                is SceneItem.Drawing -> {
                    if (depth > 16) return
                    canvas.save()
                    i.box?.let { canvas.clipPath(shape(it)) }
                    // The drawing has matrices of its own, so what is around it stays on the canvas.
                    val inner = wide(i.matrix); val full = times(m, inner)
                    val b = Rect(-1e6f, -1e6f, 1e6f, 1e6f)
                    Run(canvas, i.scene, Places(i.scene, inner) { null }, if (i.scene.layers.isEmpty()) b else inside(m), sizeOf(full) / sizeOf(m).coerceAtLeast(1e-6f), depth + 1).all()
                    canvas.restore()
                }
            }
        }
        /** The bounds of the canvas in the space of [m]. */
        private fun inside(m: FloatArray): Rect { val i = Matrix(m.copyOf()); i.invert(); return i.map(bounds) }

        private fun pen(p: Paint, s: ScenePen, k: Float) {
            p.style = PaintingStyle.Stroke; p.strokeWidth = s.width * k
            p.strokeCap = when (s.cap) { 1 -> StrokeCap.Round; 2 -> StrokeCap.Square; else -> StrokeCap.Butt }
            p.strokeJoin = when (s.join) { 1 -> StrokeJoin.Round; 2 -> StrokeJoin.Bevel; else -> StrokeJoin.Miter }
            p.strokeMiterLimit = s.miter
            s.dashes?.takeIf { d -> d.isNotEmpty() && d.any { it > 0 } }?.let { d -> p.pathEffect = PathEffect.dashPathEffect(FloatArray(if (d.size % 2 == 0) d.size else d.size * 2) { d[it % d.size] * k }, s.phase * k) }
        }

        private fun box(b: SceneShape.Box): Path = shape(b)
        private fun shape(s: SceneShape): Path = paths.getOrPut(s) {
            when (s) {
                is SceneShape.Outline -> path(s.verbs, s.points, s.isEvenOdd)
                is SceneShape.Box -> Path().also { p ->
                    val r = s.radii
                    if (s.isEmpty) Unit else if (r == null) p.addRect(Rect(s.left, s.top, s.right, s.bottom))
                    else p.addRoundRect(RoundRect(s.left, s.top, s.right, s.bottom, CornerRadius(r[0], r[1]), CornerRadius(r[2], r[3]), CornerRadius(r[4], r[5]), CornerRadius(r[6], r[7])))
                }
            }
        }

        /** Fills [p], or draws its line when [style] says so. */
        private fun fill(p: Path, b: SceneBrush, style: ((Paint) -> Unit)?) {
            val paint = Paint(); style?.invoke(paint)
            when (b) {
                is SceneBrush.Flat -> { if (b.argb ushr 24 == 0) return; paint.color = Color(b.argb) }
                is SceneBrush.Linear, is SceneBrush.Radial -> {
                    val s = shader(b) ?: return
                    val m = if (b is SceneBrush.Linear) b.matrix else (b as SceneBrush.Radial).matrix
                    if (m != null) { under(p, wide(m), style) { paint.style = PaintingStyle.Fill; paint.pathEffect = null; paint.shader = s; it.drawRect(FAR, paint) }; return }
                    paint.shader = s
                }
                is SceneBrush.Sweep -> {
                    val s = shader(b) ?: return; val a = (b.angle - 90) * PI.toFloat() / 180; val c = cos(a); val d = sin(a)
                    under(p, floatArrayOf(c, d, 0f, 0f, -d, c, 0f, 0f, 0f, 0f, 1f, 0f, b.cx, b.cy, 0f, 1f), style) { it.drawRect(FAR, Paint().apply { shader = s }) }; return
                }
                is SceneBrush.Tiles -> { under(p, b.matrix?.let { wide(it) } ?: IDENTITY, style) { tiles(it, b, p.getBounds()) }; return }
            }
            canvas.drawPath(p, paint)
        }
        /** Draws with [draw] in the space of [m], and shows only what is in [p]. */
        private fun under(p: Path, m: FloatArray, style: ((Paint) -> Unit)?, draw: (Canvas) -> Unit) {
            if (style == null) { canvas.save(); canvas.clipPath(p); concat(m); draw(canvas); canvas.restore(); return }
            // The line cuts the brush in a layer of its own.
            val b = p.getBounds(); val s = Paint().also(style); val w = s.strokeWidth * max(1f, s.strokeMiterLimit) + 1
            val area = Rect(b.left - w, b.top - w, b.right + w, b.bottom + w)
            canvas.saveLayer(area, Paint()); canvas.drawPath(p, s)
            canvas.saveLayer(area, Paint().apply { blendMode = BlendMode.SrcIn }); concat(m); draw(canvas); canvas.restore(); canvas.restore()
        }
        private fun shader(b: SceneBrush): Shader? = shaders[b] ?: run {
            fun mode(t: Int) = when (t) { 1 -> TileMode.Repeated; 2 -> TileMode.Mirror; else -> TileMode.Clamp }
            fun colors(c: IntArray, o: FloatArray): Pair<List<Color>, List<Float>>? { if (c.isEmpty() || c.size != o.size) return null; return if (c.size == 1) List(2) { Color(c[0]) } to listOf(0f, 1f) else c.map { Color(it) } to o.toList() }
            when (b) {
                is SceneBrush.Linear -> colors(b.colors, b.offsets)?.let { (c, o) -> LinearGradientShader(Offset(b.x0, b.y0), Offset(b.x1, b.y1), c, o, mode(b.tile)) }
                is SceneBrush.Radial -> colors(b.colors, b.offsets)?.let { (c, o) ->
                    if (b.r <= 0) null else if (b.fx == b.cx && b.fy == b.cy && b.fr == 0f) RadialGradientShader(Offset(b.cx, b.cy), b.r, c, o, mode(b.tile))
                    else twoCircles(Offset(b.fx, b.fy), b.fr, Offset(b.cx, b.cy), b.r, c, o, mode(b.tile))
                }
                is SceneBrush.Sweep -> colors(b.colors, b.offsets)?.let { (c, o) -> SweepGradientShader(Offset.Zero, c, o) }
                else -> null
            }?.also { shaders[b] = it }
        }

        private fun tiles(c: Canvas, b: SceneBrush.Tiles, around: Rect) {
            val p = assets.pictures[b.picture] ?: return
            if (b.width <= 0 || b.height <= 0) return
            val quality = if (b.isSmooth) FilterQuality.Medium else FilterQuality.None
            val area = if (b.matrix == null) around else Matrix(wide(b.matrix!!)).let { it.invert(); it.map(around) }
            if (abs(b.stepX - b.width) < 1e-3f && abs(b.stepY - b.height) < 1e-3f) {
                c.save(); c.translate(b.x, b.y); val kx = b.width / p.width; val ky = b.height / p.height; c.scale(kx, ky)
                c.drawRect(Rect((area.left - b.x) / kx, (area.top - b.y) / ky, (area.right - b.x) / kx, (area.bottom - b.y) / ky), Paint().apply { shader = ImageShader(p, TileMode.Repeated, TileMode.Repeated); filterQuality = quality })
                c.restore(); return
            }
            val x0 = if (b.stepX > 0) floor((area.left - b.x - b.width) / b.stepX).toInt() + 1 else 0; val x1 = if (b.stepX > 0) ceil((area.right - b.x) / b.stepX).toInt() - 1 else 0
            val y0 = if (b.stepY > 0) floor((area.top - b.y - b.height) / b.stepY).toInt() + 1 else 0; val y1 = if (b.stepY > 0) ceil((area.bottom - b.y) / b.stepY).toInt() - 1 else 0
            if ((x1 - x0 + 1L) * (y1 - y0 + 1L) > 20_000) return
            val paint = Paint().apply { filterQuality = quality }
            for (y in y0..y1) for (x in x0..x1) { c.save(); c.translate(b.x + x * b.stepX, b.y + y * b.stepY); c.scale(b.width / p.width, b.height / p.height); c.drawImage(p, Offset.Zero, paint); c.restore() }
        }

        private fun image(i: SceneItem.Image, m: FloatArray, straight: Boolean) {
            val p = assets.pictures[i.picture] ?: return; val b = i.box
            if (b.isEmpty || i.sw <= 0 || i.sh <= 0) return
            var l = b.left; var t = b.top; var r = b.right; var o = b.bottom
            if (straight) { val x0 = x(m, l); val y0 = y(m, t); val x1 = max(x0 + 1, x(m, r)); val y1 = max(y0 + 1, y(m, o)); l = (x0 - m[12]) / m[0]; t = (y0 - m[13]) / m[5]; r = (x1 - m[12]) / m[0]; o = (y1 - m[13]) / m[5] }
            canvas.save()
            val isWhole = i.sx == 0f && i.sy == 0f && i.sw >= 0.9999f && i.sh >= 0.9999f
            if (!isWhole) canvas.clipRect(l, t, r, o)
            canvas.translate(l, t); canvas.scale((r - l) / (i.sw * p.width), (o - t) / (i.sh * p.height)); canvas.translate(-i.sx * p.width, -i.sy * p.height)
            canvas.drawImage(p, Offset.Zero, Paint().apply { filterQuality = if (i.isSmooth) FilterQuality.Medium else FilterQuality.None })
            canvas.restore()
        }

        private fun glyphs(i: SceneItem.Glyphs, m: FloatArray, straight: Boolean) {
            if (i.size <= 0 || (i.brush as? SceneBrush.Flat)?.argb?.let { it ushr 24 == 0 } == true) return
            val f = assets.fonts[i.font] ?: return
            val run = paths.getOrPut(i) {
                val k = i.size / f.em; val s = if (i.isSlanted) k * 0.25f else 0f
                val all = Path()
                for (g in i.ids.indices) {
                    val p = f.paths[i.ids[g]] ?: continue
                    // The outlines count down already.
                    val a: Float; val b: Float; val c: Float; val d: Float
                    when (i.turns) { 1 -> { a = 0f; b = k; c = -k; d = -s }; 2 -> { a = -k; b = 0f; c = s; d = -k }; 3 -> { a = 0f; b = -k; c = k; d = s }; else -> { a = k; b = 0f; c = -s; d = k } }
                    val one = Path().also { it.addPath(p); it.transform(Matrix(floatArrayOf(a, b, 0f, 0f, c, d, 0f, 0f, 0f, 0f, 1f, 0f, i.xs[g], i.ys[g], 0f, 1f))) }
                    all.addPath(one)
                }
                all
            }
            // The baseline of straight text stands on whole pixels.
            val dy = if (straight && i.matrix == null && i.turns == 0 && i.ys.isNotEmpty() && i.ys.all { it == i.ys[0] }) (y(m, i.ys[0]) - m[13]) / m[5] - i.ys[0] else 0f
            if (dy != 0f || i.matrix != null) { canvas.save(); i.matrix?.let { concat(wide(it)) }; canvas.translate(0f, dy) }
            val soft: ((Paint) -> Unit)? = null
            if (i.sigma > 0) { val p = Paint().apply { color = Color((i.brush as? SceneBrush.Flat)?.argb ?: 0xFF000000.toInt()); blurred(i.sigma) }; i.pen?.let { pen(p, it, 1f) }; canvas.drawPath(run, p) }
            else {
                fill(run, i.brush, i.pen?.let { s -> { p: Paint -> pen(p, s, 1f) } } ?: soft)
                if (i.bold > 0) fill(run, i.brush) { it.style = PaintingStyle.Stroke; it.strokeWidth = i.bold; it.strokeJoin = StrokeJoin.Miter }
            }
            if (dy != 0f || i.matrix != null) canvas.restore()
        }

        private fun shadow(i: SceneItem.Shadow) {
            canvas.save()
            canvas.clipPath(shape(i.cut), if (i.isInner) ClipOp.Intersect else ClipOp.Difference)
            val p = Paint().apply { color = Color(i.argb); if (i.sigma > 0.02f) blurred(i.sigma) }
            if (!i.isInner) canvas.drawPath(shape(i.shape), p)
            else {
                val c = i.cut; val far = i.sigma * 4 + 10
                canvas.drawPath(paths.getOrPut(i) { Path().also { o -> o.fillType = PathFillType.EvenOdd; o.addRect(Rect(min(c.left, i.shape.left) - far, min(c.top, i.shape.top) - far, max(c.right, i.shape.right) + far, max(c.bottom, i.shape.bottom) + far)); if (!i.shape.isEmpty) o.addPath(shape(i.shape)) } }, p)
            }
            canvas.restore()
        }
    }

    private companion object {
        val FAR = Rect(-1e5f, -1e5f, 1e5f, 1e5f)
        /** Turns brightness into alpha. */
        val LIGHT = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0.2126f, 0.7152f, 0.0722f, 0f, 0f)))
        val BLENDS = listOf(
            BlendMode.SrcOver, BlendMode.Multiply, BlendMode.Screen, BlendMode.Overlay, BlendMode.Darken, BlendMode.Lighten, BlendMode.ColorDodge, BlendMode.ColorBurn, BlendMode.Hardlight, BlendMode.Softlight,
            BlendMode.Difference, BlendMode.Exclusion, BlendMode.Hue, BlendMode.Saturation, BlendMode.Color, BlendMode.Luminosity, BlendMode.Plus,
        )
    }
}

/** Blurs the edge of what this paint draws, by [sigma] in the space of the canvas. */
internal expect fun Paint.blurred(sigma: Float)
/** A gradient between two circles. */
internal expect fun twoCircles(from: Offset, fromRadius: Float, to: Offset, toRadius: Float, colors: List<Color>, stops: List<Float>, tile: TileMode): Shader?
/** Draws [body] into a layer and that through [filters]. [scale] is the number of pixels for one CSS pixel. */
internal expect fun drawFiltered(canvas: Canvas, bounds: Rect, filters: List<SceneFilter>, scale: Float, alpha: Float, blend: BlendMode, body: (Canvas) -> Unit)
/** Draws what is on the canvas already once more in [area], through [filters]. It does nothing where the platform cannot. */
internal expect fun drawBackdrop(canvas: Canvas, area: Rect, filters: List<SceneFilter>, scale: Float, alpha: Float)
/** A picture from pixels: blue, green, red and alpha, with the alpha multiplied in. */
internal expect fun bitmapOf(width: Int, height: Int, pixels: ByteArray): ImageBitmap
