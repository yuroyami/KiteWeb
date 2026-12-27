package io.github.yuroyami.kiteweb.paint

import io.github.yuroyami.kitecanvas.pixels.*
import io.github.yuroyami.kitecanvas.vector.*
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.css.Matrix
import kotlin.math.*

/**
 * Draws a [PaintFrame] into pixels, without a window and the same on every platform.
 *
 * It is the judge of the tests, and it draws pages that no view shows. One object keeps the outlines of letters between frames. It belongs to
 * one thread.
 */
@InternalKiteWebApi
public class Raster {
    private val glyphs = GlyphCache()

    /**
     * The pixels of [frame], [scale] of them for each CSS pixel. The picture is [width] by [height] CSS pixels large and starts at ([x], [y]) of
     * the window. [background] goes behind everything; null leaves the page clear where nothing is drawn.
     */
    public fun draw(frame: PaintFrame, width: Double = frame.width, height: Double = frame.height, scale: Double = 1.0, x: Double = 0.0, y: Double = 0.0, background: Int? = frame.background, spaces: Spaces = Spaces()): PixelBuffer {
        val s = RasterSurface(ceil(width * scale - 1e-6).toInt().coerceAtLeast(1), ceil(height * scale - 1e-6).toInt().coerceAtLeast(1))
        if (background != null) s.clear(KiteColor.argb(background))
        Replay(s, Matrix.scale(scale, scale) * Matrix.translate(-x, -y), spaces, 0).chunks(frame.chunks)
        return s.asPixelBuffer()
    }
    /** Draws [chunks] onto [surface]. */
    public fun draw(chunks: List<Chunk>, surface: RasterSurface, base: Matrix) { Replay(surface, base, Spaces(), 0).chunks(chunks) }

    private class Open(val node: EffectNode, val clips: Int, val target: RasterSurface, val old: RasterSurface?)

    private inner class Replay(var surface: RasterSurface, val base: Matrix, val spaces: Spaces, val depth: Int) {
        private val width = surface.width; private val height = surface.height
        private val bases = HashMap<SpaceNode?, Matrix>()
        private val hidden = HashMap<SpaceNode?, Boolean>()
        private val open = ArrayList<Open>()
        private var clip: ClipNode? = null
        private var pushed = 0

        fun matrix(s: SpaceNode?): Matrix = bases.getOrPut(s) { base * spaces.of(s) }
        private fun flat(m: Matrix): KiteMatrix? { val a = m.m; return if (a[3] == 0.0 && a[7] == 0.0 && a[15] == 1.0) KiteMatrix(a[0], a[1], a[4], a[5], a[12], a[13]) else null }

        fun chunks(list: List<Chunk>) {
            for (c in list) {
                if (hidden.getOrPut(c.space) { spaces.isTurnedAway(c.space) }) continue
                effect(c.effect)
                clip(c.clip)
                val m = matrix(c.space)
                val f = flat(m)
                if (surface.paintBounds().isEmpty()) continue
                for (i in c.items) item(i, m, f)
            }
            effect(null); clip(null)
        }

        // ---- Clips ----

        /** The clip that is already around the open layer, which a filter must not see inside of it. */
        private fun limit(): ClipNode? { for (o in open.asReversed()) if (o.node.clip != null) return o.node.clip; return null }
        private fun clip(c: ClipNode?) {
            if (c === clip && (c != null || pushed == 0)) return
            unclip()
            clip = c
            val l = limit()
            val path = ArrayList<ClipNode>(); var x = c
            val outer = HashSet<ClipNode>(); var y = l; while (y != null) { outer.add(y); y = y.parent }
            while (x != null && x !in outer) { path.add(x); x = x.parent }
            for (n in path.asReversed()) { push(n); pushed++ }
        }
        private fun unclip() { while (pushed > 0) { surface.popClip(); pushed-- }; clip = null }
        private fun push(n: ClipNode) {
            val m = matrix(n.space); val f = flat(m)
            val b = KitePath.Builder()
            fun one(g: Figure) { val p = outline(g); if (f != null) b.addPath(p, f) else b.addPath(project(p, m)) }
            one(n.figure); for (g in n.more) one(g)
            val rule = (n.figure as? PathFigure)?.rule ?: FillRule.NonZero
            surface.pushClip(if (f != null && n.more.isEmpty() && n.figure is RoundRect && n.figure.radii == null && f.b == 0.0 && f.c == 0.0) sharp(n.figure, f) else b.build(), KiteMatrix.IDENTITY, rule)
        }
        /** Clips of plain boxes end on whole pixels. */
        private fun sharp(r: RoundRect, f: KiteMatrix): KitePath {
            fun x(v: Double) = floor(f.transformX(v, 0.0).coerceIn(-1e6, 1e6) + 0.5)
            fun y(v: Double) = floor(f.transformY(0.0, v).coerceIn(-1e6, 1e6) + 0.5)
            val b = KitePath.Builder(); b.rectangle(x(r.left), y(r.top), x(r.right) - x(r.left), y(r.bottom) - y(r.top)); return b.build()
        }
        private fun outline(g: Figure) = when (g) { is PathFigure -> g.path; is RoundRect -> if (g.isEmpty) KitePath.EMPTY else g.toPath() }

        // ---- Layers ----

        private fun effect(e: EffectNode?) {
            if (open.lastOrNull()?.node === e) return
            unclip()
            val path = ArrayList<EffectNode>(); var x = e
            while (x != null) { path.add(x); x = x.parent }
            path.reverse()
            var same = 0
            while (same < path.size && same < open.size && open[same].node === path[same]) same++
            while (open.size > same) close()
            for (i in same until path.size) open(path[i])
        }
        private fun open(e: EffectNode) {
            if (e.clip != null) clip(e.clip)
            val n = pushed; pushed = 0; clip = null
            if (e.filters.isEmpty() && e.mask == null && e.backdrop.isEmpty()) { surface.pushLayer(e.opacity, e.blend); open.add(Open(e, n, surface, null)); return }
            val s = RasterSurface(width, height)
            open.add(Open(e, n, s, surface))
            if (e.backdrop.isNotEmpty()) {
                val under = Pixels(width, height, surface.snapshot().ints)
                val m = matrix(e.space); val f = flat(m)
                val done = filter(under, e.backdrop, m)
                val g = e.backdropFigure
                if (g != null) s.pushClip(if (f != null) outline(g) else project(outline(g), m), f ?: KiteMatrix.IDENTITY)
                s.drawPixels(buffer(done), 0, 0)
                if (g != null) s.popClip()
            }
            surface = s
        }
        private fun close() {
            unclip()
            val o = open.removeAt(open.size - 1)
            if (o.old == null) { surface.popLayer() }
            else {
                var p = Pixels(width, height, o.target.asPixelBuffer().ints)
                val m = matrix(o.node.space)
                if (o.node.filters.isNotEmpty()) p = filter(p, o.node.filters, m)
                surface = o.old
                val mask = o.node.mask?.let { mask(it) }
                surface.drawPixels(buffer(p), 0, 0, o.node.opacity, o.node.blend, mask)
            }
            // The clips around the layer are still on the stack.
            pushed = o.clips
            while (pushed > 0) { surface.popClip(); pushed-- }
        }
        private fun buffer(p: Pixels) = PixelBuffer.ofInts(p.data, p.width, p.height, AlphaKind.Premultiplied)
        private fun mask(n: MaskNode): AlphaMask {
            var out: FloatArray? = null
            var x: MaskNode? = n
            while (x != null) {
                val s = RasterSurface(width, height)
                if (depth < 16) Replay(s, base, spaces, depth + 1).chunks(x.chunks)
                val d = s.asPixelBuffer().ints
                val isLight = x.isLuminance
                val v = FloatArray(d.size) { val c = d[it]; if (isLight) ((c shr 16 and 255) * 0.2126f + (c shr 8 and 255) * 0.7152f + (c and 255) * 0.0722f) / 255f else (c ushr 24) / 255f }
                val o = out
                if (o == null) out = v else for (i in o.indices) o[i] *= v[i]
                x = x.next
            }
            return AlphaMask(PixelRect(0, 0, width, height), out!!)
        }

        // ---- Items ----

        private fun item(i: Item, m: Matrix, f: KiteMatrix?) {
            when (i) {
                is Item.Fill -> {
                    val g = i.figure
                    if (g is RoundRect && g.isEmpty) return
                    if (f == null) { fill(project(outline(g), m), i.ink, KiteMatrix.IDENTITY, affine(m, g), FillRule.NonZero); return }
                    // Plain boxes are already on whole pixels, and a scale can move them away from there.
                    val path = if (g is RoundRect && g.radii == null && i.ink is Ink.Flat && f.b == 0.0 && f.c == 0.0 && !i.isSmooth) sharp(g, f).transformed(f.invert() ?: return) else outline(g)
                    fill(path, i.ink, f, f, (g as? PathFigure)?.rule ?: FillRule.NonZero)
                }
                is Item.Stroke -> stroke(i, m, f)
                is Item.Glyphs -> glyphs(i, m, f)
                is Item.Image -> { val r = i.to; if (!r.isEmpty && i.sw > 0 && i.sh > 0) picture(i.picture, i.sx, i.sy, i.sw, i.sh, r, i.scaling, m, f) }
                is Item.Shadow -> shadow(i, m, f)
                is Item.Slot -> Unit
            }
        }
        /** The best flat matrix near the middle of [g], for the inks of things that turn in space. */
        private fun affine(m: Matrix, g: Figure): KiteMatrix {
            val x = (g.left + g.right) / 2; val y = (g.top + g.bottom) / 2
            val o = m.map(x, y) ?: return KiteMatrix.IDENTITY; val u = m.map(x + 1, y) ?: return KiteMatrix.IDENTITY; val v = m.map(x, y + 1) ?: return KiteMatrix.IDENTITY
            val a = u.first - o.first; val b = u.second - o.second; val c = v.first - o.first; val d = v.second - o.second
            return KiteMatrix(a, b, c, d, o.first - a * x - c * y, o.second - b * x - d * y)
        }
        /** The outline as the eye sees it. Parts behind the eye are cut off. */
        private fun project(p: KitePath, m: Matrix): KitePath {
            val a = m.m; val b = KitePath.Builder()
            val points = ArrayList<DoubleArray>()
            fun flush() {
                if (points.size < 2) { points.clear(); return }
                val near = 1e-3
                val out = ArrayList<DoubleArray>()
                for (i in points.indices) { val s = points[i]; val e = points[(i + 1) % points.size]; if (s[2] > near) out.add(s); if ((s[2] > near) != (e[2] > near)) { val t = (near - s[2]) / (e[2] - s[2]); out.add(doubleArrayOf(s[0] + (e[0] - s[0]) * t, s[1] + (e[1] - s[1]) * t, near)) } }
                for ((i, q) in out.withIndex()) { val x = (q[0] / q[2]).coerceIn(-1e6, 1e6); val y = (q[1] / q[2]).coerceIn(-1e6, 1e6); if (i == 0) b.moveTo(x, y) else b.lineTo(x, y) }
                if (out.isNotEmpty()) b.close()
                points.clear()
            }
            fun add(x: Double, y: Double) { points.add(doubleArrayOf(a[0] * x + a[4] * y + a[12], a[1] * x + a[5] * y + a[13], a[3] * x + a[7] * y + a[15])) }
            var x = 0.0; var y = 0.0
            for (s in p.segments) when (s) {
                is KitePath.Segment.MoveTo -> { flush(); x = s.x; y = s.y; add(x, y) }
                is KitePath.Segment.LineTo -> { x = s.x; y = s.y; add(x, y) }
                is KitePath.Segment.QuadTo -> { for (i in 1..12) { val t = i / 12.0; val u = 1 - t; add(u * u * x + 2 * u * t * s.x1 + t * t * s.x2, u * u * y + 2 * u * t * s.y1 + t * t * s.y2) }; x = s.x2; y = s.y2 }
                is KitePath.Segment.CurveTo -> { for (i in 1..16) { val t = i / 16.0; val u = 1 - t; add(u * u * u * x + 3 * u * u * t * s.x1 + 3 * u * t * t * s.x2 + t * t * t * s.x3, u * u * u * y + 3 * u * u * t * s.y1 + 3 * u * t * t * s.y2 + t * t * t * s.y3) }; x = s.x3; y = s.y3 }
                KitePath.Segment.Close -> flush()
            }
            flush()
            return b.build()
        }

        private fun stops(s: Ink.Stops): GradientColors {
            var clear = false; for (c in s.colors) if (c ushr 24 != 255) clear = true
            if (!clear) return GradientColors.Stops(List(s.offsets.size) { GradientStop(s.offsets[it], KiteColor.argb(s.colors[it])) })
            // Clear colors mix with their alpha multiplied in.
            return GradientColors.Table(List(1025) { KiteColor.argb(colorAt(s, it / 1024.0)) })
        }
        private fun colorAt(s: Ink.Stops, t: Double): Int {
            val o = s.offsets; val n = o.size
            if (n == 0) return 0
            if (t < o[0]) return s.colors[0]; if (t >= o[n - 1]) return s.colors[n - 1]
            var i = 1; while (i < n - 1 && o[i] <= t) i++
            val d = o[i] - o[i - 1]
            return if (d <= 0) s.colors[i] else Gradients.mix(s.colors[i - 1], s.colors[i], (t - o[i - 1]) / d)
        }
        private fun spread(r: Repeat) = when (r) { Repeat.PAD -> Spread.Pad; Repeat.REPEAT -> Spread.Repeat; Repeat.REFLECT -> Spread.Reflect }
        /** The paint of a simple ink, or null for one that is drawn in pixels. */
        private fun paint(i: Ink, m: KiteMatrix?): Paint? {
            fun under(k: KiteMatrix?) = if (m == null) k ?: KiteMatrix.IDENTITY else if (k == null) m else m.concat(k)
            return when (i) {
                is Ink.Flat -> Paint.Solid(KiteColor.argb(i.argb))
                is Ink.Linear -> Paint.LinearGradient(i.x0, i.y0, i.x1, i.y1, stops(i.stops), spread(i.spread), spread(i.spread), under(i.matrix))
                is Ink.Radial -> Paint.RadialGradient(i.fx, i.fy, i.fr, i.cx, i.cy, i.r, stops(i.stops), spread(i.spread), spread(i.spread), under(i.matrix))
                else -> null
            }
        }
        /** Fills [path], which [m] brings to pixels; [inkMatrix] does so for the ink. */
        private fun fill(path: KitePath, ink: Ink, m: KiteMatrix, inkMatrix: KiteMatrix, rule: FillRule) {
            if (ink is Ink.Flat && ink.argb ushr 24 == 0) return
            val p = paint(ink, if (inkMatrix === m) null else inkMatrix)
            if (p != null) { surface.fill(path, p, m, rule); return }
            surface.pushClip(path, m, rule)
            val area = surface.paintBounds()
            if (!area.isEmpty()) when (ink) { is Ink.Conic -> conic(ink, inkMatrix, area); is Ink.Tiles -> tiles(ink, inkMatrix, area); else -> Unit }
            surface.popClip()
        }
        private fun conic(i: Ink.Conic, m: KiteMatrix, area: PixelRect) {
            val b = m.invert() ?: return
            val table = IntArray(2049) { val c = colorAt(i.stops, it / 2048.0); val a = (c ushr 24).toDouble(); Filters.pack(a, (c shr 16 and 255) * a / 255, (c shr 8 and 255) * a / 255, (c and 255) * a / 255) }
            val first = i.stops.offsets.firstOrNull() ?: return; val span = i.stops.offsets.last() - first
            val d = IntArray(area.width * area.height)
            fun at(px: Double, py: Double): Int {
                val x = b.transformX(px, py) - i.cx; val y = b.transformY(px, py) - i.cy
                var t = (atan2(x, -y) * 180 / PI - i.angle) / 360; t -= floor(t)
                if (i.spread == Repeat.REPEAT && span > 0) { t = (t - first) / span; t = first + (t - floor(t)) * span }
                return table[(t * 2048).toInt().coerceIn(0, 2048)]
            }
            for (y in 0 until area.height) for (x in 0 until area.width) d[y * area.width + x] = at(area.left + x + 0.5, area.top + y + 0.5)
            surface.drawPixels(PixelBuffer.ofInts(d, area.width, area.height, AlphaKind.Premultiplied), area.left, area.top)
        }

        private fun tiles(i: Ink.Tiles, m0: KiteMatrix, area: PixelRect) {
            val m = if (i.matrix == null) m0 else m0.concat(i.matrix)
            val inv = m.invert() ?: return
            // The part of the pattern that shows, in its own space.
            var l = Double.MAX_VALUE; var t = Double.MAX_VALUE; var r = -Double.MAX_VALUE; var b = -Double.MAX_VALUE
            for (k in 0..3) { val x = (if (k and 1 == 0) area.left else area.right).toDouble(); val y = (if (k and 2 == 0) area.top else area.bottom).toDouble(); val px = inv.transformX(x, y); val py = inv.transformY(x, y); l = minOf(l, px); t = minOf(t, py); r = maxOf(r, px); b = maxOf(b, py) }
            val x0 = if (i.stepX > 0) floor((l - i.x - i.width) / i.stepX).toInt() + 1 else 0; val x1 = if (i.stepX > 0) ceil((r - i.x) / i.stepX).toInt() - 1 else 0
            val y0 = if (i.stepY > 0) floor((t - i.y - i.height) / i.stepY).toInt() + 1 else 0; val y1 = if (i.stepY > 0) ceil((b - i.y) / i.stepY).toInt() - 1 else 0
            val count = (x1 - x0 + 1L) * (y1 - y0 + 1L)
            if (count <= 0) return
            val p = i.picture
            val pw = if (p.width > 0) p.width else i.width; val ph = if (p.height > 0) p.height else i.height
            val sx = m.scaleX(); val sy = m.scaleY()
            if (count <= 4 && (p is VectorPicture || depth < 16)) {
                for (y in y0..y1) for (x in x0..x1) { val tx = i.x + x * i.stepX; val ty = i.y + y * i.stepY; picture(p, 0.0, 0.0, pw, ph, RoundRect(tx, ty, tx + i.width, ty + i.height), i.scaling, matrixOf(m), m) }
                return
            }
            // One tile in pixels of the screen, and then a look at it for each pixel.
            val dw = i.width * sx; val dh = i.height * sy
            val cols = maxOf(1, floor(dw + 0.5).toInt()).coerceAtMost(4096); val rows = maxOf(1, floor(dh + 0.5).toInt()).coerceAtMost(4096)
            val tile = RasterSurface(cols, rows)
            Replay(tile, Matrix.scale(cols / i.width, rows / i.height), Spaces(), depth + 1).picture(p, 0.0, 0.0, pw, ph, RoundRect(0.0, 0.0, i.width, i.height), i.scaling)
            val src = tile.asPixelBuffer().ints
            val isStraight = m.b == 0.0 && m.c == 0.0
            val stepW = if (i.stepX > 0) i.stepX else 1e12; val stepH = if (i.stepY > 0) i.stepY else 1e12
            val d = IntArray(area.width * area.height)
            for (y in 0 until area.height) for (x in 0 until area.width) {
                val ax = area.left + x + 0.5; val ay = area.top + y + 0.5
                val px = (if (isStraight) (ax - m.e) / m.a else inv.transformX(ax, ay)) - i.x; val py = (if (isStraight) (ay - m.f) / m.d else inv.transformY(ax, ay)) - i.y
                val u = px - floor(px / stepW) * stepW; val v = py - floor(py / stepH) * stepH
                if (u < i.width && v < i.height) d[y * area.width + x] = src[minOf(rows - 1, (v / i.height * rows).toInt()) * cols + minOf(cols - 1, (u / i.width * cols).toInt())]
            }
            surface.drawPixels(PixelBuffer.ofInts(d, area.width, area.height, AlphaKind.Premultiplied), area.left, area.top)
        }
        private fun matrixOf(k: KiteMatrix) = Matrix.flat(k.a, k.b, k.c, k.d, k.e, k.f)

        fun picture(p: Picture, sx: Double, sy: Double, sw: Double, sh: Double, to: RoundRect, scaling: Scaling) { val m = matrix(null); picture(p, sx, sy, sw, sh, to, scaling, m, flat(m)) }
        private fun picture(p: Picture, sx: Double, sy: Double, sw: Double, sh: Double, to: RoundRect, scaling: Scaling, m: Matrix, f: KiteMatrix?) {
            if (p is VectorPicture) {
                if (depth > 16) return
                val inner = m * Matrix.translate(to.left, to.top) * Matrix.scale(to.width / sw, to.height / sh) * Matrix.translate(-sx, -sy)
                surface.pushClip(if (f != null) { if (f.b == 0.0 && f.c == 0.0) sharp(to, f) else to.toPath().transformed(f) } else project(to.toPath(), m))
                Replay(surface, inner, Spaces(), depth + 1).chunks(p.chunks)
                surface.popClip(); return
            }
            if (p is FreePicture) { val q = p.at(to.width, to.height); picture(q, 0.0, 0.0, q.width, q.height, to, scaling, m, f); return }
            p as BitmapPicture
            val dw: Double; val dh: Double
            if (f != null) { dw = to.width * f.scaleX(); dh = to.height * f.scaleY() } else { dw = to.width * base.m[0]; dh = to.height * base.m[5] }
            // Pixels of the picture for each pixel of the page.
            val fullW = dw * p.width / sw; val fullH = dh * p.height / sh
            var pixels = p.load(ceil(fullW).toInt().coerceIn(1, 1 shl 20), ceil(fullH).toInt().coerceIn(1, 1 shl 20)) ?: return
            if (scaling == Scaling.SMOOTH) pixels = shrink(pixels, fullW, fullH)
            val kx = pixels.width / p.width; val ky = pixels.height / p.height
            if (f == null) { project(pixels, m, to, sx * kx, sy * ky, sw * kx, sh * ky, scaling); return }
            val isWhole = sx == 0.0 && sy == 0.0 && abs(sw - p.width) < 1e-9 && abs(sh - p.height) < 1e-9
            var t = f.concat(KiteMatrix(to.width / (sw * kx), 0.0, 0.0, to.height / (sh * ky), to.left - sx * kx * to.width / (sw * kx), to.top - sy * ky * to.height / (sh * ky)))
            if (isWhole && f.b == 0.0 && f.c == 0.0 && f.a > 0 && f.d > 0) {
                // The edges of a picture lie on whole pixels.
                val l = floor(f.transformX(to.left, 0.0) + 0.5); val tp = floor(f.transformY(0.0, to.top) + 0.5); val r = maxOf(l + 1, floor(f.transformX(to.right, 0.0) + 0.5)); val b = maxOf(tp + 1, floor(f.transformY(0.0, to.bottom) + 0.5))
                t = KiteMatrix((r - l) / pixels.width, 0.0, 0.0, (b - tp) / pixels.height, l, tp)
                if (r - l == pixels.width.toDouble() && b - tp == pixels.height.toDouble()) { surface.drawPixels(pixels, l.toInt(), tp.toInt()); return }
            }
            // What lies next to a cut part must not shine into its edges.
            val l = sx * kx; val o = sy * ky; val w = sw * kx; val h = sh * ky
            if (!isWhole && scaling == Scaling.SMOOTH && listOf(l, o, w, h).all { abs(it - floor(it + 0.5)) < 1e-6 } && w >= 1 && h >= 1 && l >= 0 && o >= 0 && l + w <= pixels.width && o + h <= pixels.height) {
                val x0 = (l + 0.5).toInt(); val y0 = (o + 0.5).toInt(); val cols = (w + 0.5).toInt(); val rows = (h + 0.5).toInt()
                pixels = pixels.subBuffer(x0, y0, cols, rows); t = f.concat(KiteMatrix(to.width / cols, 0.0, 0.0, to.height / rows, to.left, to.top))
            }
            if (!isWhole) surface.pushClip(if (f.b == 0.0 && f.c == 0.0) sharp(to, f) else to.toPath().transformed(f))
            surface.drawPixels(pixels, t, smooth = scaling == Scaling.SMOOTH)
            if (!isWhole) surface.popClip()
        }
        /** Averages the pixels of a picture that is shown much smaller than it is. */
        private fun shrink(p: PixelBuffer, w: Double, h: Double): PixelBuffer {
            val cols = maxOf(1, ceil(w - 0.01).toInt()); val rows = maxOf(1, ceil(h - 0.01).toInt())
            if (p.width < cols * 1.5 && p.height < rows * 1.5) return p
            val nw = minOf(cols, p.width); val nh = minOf(rows, p.height)
            val mid = Array(4) { FloatArray(nw * p.height) }
            fun spans(from: Int, to: Int): Array<Pair<Int, FloatArray>> = Array(to) { i -> val a = i.toDouble() * from / to; val b = (i + 1.0) * from / to; val s = floor(a).toInt(); val e = minOf(from, ceil(b - 1e-9).toInt()); s to FloatArray(maxOf(1, e - s)) { k -> ((minOf(b, s + k + 1.0) - maxOf(a, (s + k).toDouble())) / (b - a)).toFloat() } }
            val xs = spans(p.width, nw); val ys = spans(p.height, nh)
            val isPre = p.alphaKind == AlphaKind.Premultiplied && p.layout == PixelLayout.ArgbInt
            val ints = if (isPre) p.ints else null
            for (y in 0 until p.height) for (x in 0 until nw) {
                val (s, k) = xs[x]; var a = 0f; var r = 0f; var g = 0f; var b = 0f
                for (i in k.indices) { val c = minOf(p.width - 1, s + i)
                    if (ints != null) { val v = ints[p.offset + y * p.rowStride + c]; a += (v ushr 24) * k[i]; r += (v shr 16 and 255) * k[i]; g += (v shr 8 and 255) * k[i]; b += (v and 255) * k[i] }
                    else { val v = p.argbAt(c, y); val q = v ushr 24; val z = k[i] * q / 255f; a += q * k[i]; r += (v shr 16 and 255) * z; g += (v shr 8 and 255) * z; b += (v and 255) * z } }
                val o = y * nw + x; mid[0][o] = a; mid[1][o] = r; mid[2][o] = g; mid[3][o] = b
            }
            val out = IntArray(nw * nh)
            for (y in 0 until nh) { val (s, k) = ys[y]
                for (x in 0 until nw) { val c = DoubleArray(4); for (i in k.indices) { val o = minOf(p.height - 1, s + i) * nw + x; for (j in 0..3) c[j] += mid[j][o] * k[i].toDouble() }; out[y * nw + x] = Filters.pack(c[0], c[1], c[2], c[3]) } }
            return PixelBuffer.ofInts(out, nw, nh, AlphaKind.Premultiplied)
        }
        /** Draws a picture that turns in space. */
        private fun project(p: PixelBuffer, m: Matrix, to: RoundRect, sx: Double, sy: Double, sw: Double, sh: Double, scaling: Scaling) {
            surface.pushClip(project(to.toPath(), m))
            val area = surface.paintBounds()
            if (!area.isEmpty()) {
                val s = Spaces(); val node = SpaceNode.Transform(null, m)
                val d = IntArray(area.width * area.height)
                for (y in 0 until area.height) for (x in 0 until area.width) {
                    val q = s.inside(node, area.left + x + 0.5, area.top + y + 0.5) ?: continue
                    val u = sx + (q.first - to.left) / to.width * sw - 0.5; val v = sy + (q.second - to.top) / to.height * sh - 0.5
                    fun at(cx: Int, cy: Int): Int { val c = p.argbAt(cx.coerceIn(0, p.width - 1), cy.coerceIn(0, p.height - 1)); val a = (c ushr 24).toDouble(); return if (c ushr 24 == 255) c else Filters.pack(a, (c shr 16 and 255) * a / 255, (c shr 8 and 255) * a / 255, (c and 255) * a / 255) }
                    if (scaling == Scaling.NEAREST) { d[y * area.width + x] = at(floor(u + 0.5).toInt(), floor(v + 0.5).toInt()); continue }
                    val x0 = floor(u).toInt(); val y0 = floor(v).toInt(); val fx = u - x0; val fy = v - y0
                    val a = at(x0, y0); val b = at(x0 + 1, y0); val c = at(x0, y0 + 1); val e = at(x0 + 1, y0 + 1)
                    fun k(n: Int) = ((a ushr n and 255) * (1 - fx) + (b ushr n and 255) * fx) * (1 - fy) + ((c ushr n and 255) * (1 - fx) + (e ushr n and 255) * fx) * fy
                    d[y * area.width + x] = Filters.pack(k(24), k(16), k(8), k(0))
                }
                surface.drawPixels(PixelBuffer.ofInts(d, area.width, area.height, AlphaKind.Premultiplied), area.left, area.top)
            }
            surface.popClip()
        }

        private fun stroke(i: Item.Stroke, m: Matrix, f: KiteMatrix?) {
            if (f == null) { fill(project(i.path.strokeOutline(i.style), m), i.ink, KiteMatrix.IDENTITY, affine(m, PathFigure(i.path)), FillRule.NonZero); return }
            if (i.isFixed) {
                // The pen keeps its width on the screen, times the pixels of the screen for each CSS pixel.
                val k = sqrt(abs(base.m[0] * base.m[5] - base.m[1] * base.m[4]))
                val s = i.style; val pen = s.copy(width = s.width * k, dashes = s.dashes?.let { d -> DoubleArray(d.size) { d[it] * k } }, dashPhase = s.dashPhase * k)
                fill(i.path.transformed(f).strokeOutline(pen), i.ink, KiteMatrix.IDENTITY, f, FillRule.NonZero); return
            }
            val p = paint(i.ink, null)
            if (p != null) surface.stroke(i.path, p, i.style, f, StrokeFloor.NONE)
            else fill(i.path.strokeOutline(i.style), i.ink, f, f, FillRule.NonZero)
        }

        private fun shadow(i: Item.Shadow, m: Matrix, f: KiteMatrix?) {
            val k = f ?: affine(m, i.figure)
            val s = i.sigma * sqrt(abs(k.a * k.d - k.b * k.c))
            // Where the shadow shows: around the box, or inside of it.
            val b = KitePath.Builder()
            if (!i.isInner) { val o = i.figure.spread(0.0); val g = i.sigma * 3 + 2; b.rectangle(minOf(o.left, i.cut.left) - g, minOf(o.top, i.cut.top) - g, maxOf(o.right, i.cut.right) - minOf(o.left, i.cut.left) + 2 * g, maxOf(o.bottom, i.cut.bottom) - minOf(o.top, i.cut.top) + 2 * g); if (!i.cut.isEmpty) b.addPath(i.cut.toPath()) }
            else b.addPath(i.cut.toPath())
            surface.pushClip(b.build(), k, FillRule.EvenOdd)
            val area = surface.paintBounds()
            if (!area.isEmpty()) {
                if (s < 0.05) {
                    if (!i.isInner) surface.fill(outline(i.figure), Paint.Solid(KiteColor.argb(i.argb)), k)
                    else { val q = KitePath.Builder(); val c = i.cut; q.rectangle(c.left - 1, c.top - 1, c.width + 2, c.height + 2); if (!i.figure.isEmpty) q.addPath(outline(i.figure)); surface.fill(q.build(), Paint.Solid(KiteColor.argb(i.argb)), k, FillRule.EvenOdd) }
                } else {
                    val g = ceil(s * 3).toInt() + 1
                    // Only what can reach the visible part is drawn.
                    val w = area.width + 2 * g; val h = area.height + 2 * g
                    if (w.toLong() * h <= 40_000_000) {
                        val t = RasterSurface(w, h); val move = KiteMatrix.translation((g - area.left).toDouble(), (g - area.top).toDouble()).concat(k)
                        if (!i.isInner) t.fill(outline(i.figure), BLACK, move)
                        else { val q = KitePath.Builder(); val c = i.cut; val far = i.sigma * 4 + 10; val fl = minOf(c.left, i.figure.left) - far; val ft = minOf(c.top, i.figure.top) - far; q.rectangle(fl, ft, maxOf(c.right, i.figure.right) + far - fl, maxOf(c.bottom, i.figure.bottom) + far - ft); if (!i.figure.isEmpty) q.addPath(outline(i.figure)); t.fill(q.build(), BLACK, move, FillRule.EvenOdd) }
                        val p = Filters.tint(Filters.blur(Pixels(w, h, t.asPixelBuffer().ints), s, s), i.argb)
                        surface.drawPixels(buffer(p), area.left - g, area.top - g)
                    }
                }
            }
            surface.popClip()
        }

        private fun glyphs(i: Item.Glyphs, m: Matrix, f0: KiteMatrix?) {
            if (i.ink is Ink.Flat && i.ink.argb ushr 24 == 0 || i.size <= 0) return
            if (i.sigma > 0) {
                val f = f0 ?: return
                val s = i.sigma * sqrt(abs(f.a * f.d - f.b * f.c)); val g = ceil(s * 3).toInt() + 1
                val area = surface.paintBounds(); if (area.isEmpty()) return
                val w = area.width + 2 * g; val h = area.height + 2 * g
                val t = RasterSurface(w, h)
                val b = Matrix.translate((g - area.left).toDouble(), (g - area.top).toDouble()) * m
                val r = Replay(t, b, Spaces(), depth + 1)
                r.glyphs(Item.Glyphs(i.face, i.size, i.glyphs, i.xs, i.ys, Ink.Flat(0xFF000000.toInt()), i.turns, i.isSlanted, i.bold, i.stroke), b, r.flat(b))
                surface.drawPixels(buffer(Filters.tint(Filters.blur(Pixels(w, h, t.asPixelBuffer().ints), s, s), (i.ink as Ink.Flat).argb)), area.left - g, area.top - g); return
            }
            val area = surface.paintBounds()
            val all = if (i.ink is Ink.Flat || i.glyphs.size == 1) null else KitePath.Builder()
            for (g in i.glyphs.indices) {
                val o = glyphs.of(i.face, i.glyphs[g]); val path = o.path ?: continue
                if (path.isEmpty()) continue
                val k = i.size / o.em
                var x = i.xs[g]; var y = i.ys[g]
                var t = KiteMatrix(k, 0.0, if (i.isSlanted) k * 0.25 else 0.0, -k, 0.0, 0.0)
                when (i.turns) { 1 -> t = KiteMatrix(0.0, 1.0, -1.0, 0.0, 0.0, 0.0).concat(t); 2 -> t = KiteMatrix(-1.0, 0.0, 0.0, -1.0, 0.0, 0.0).concat(t); 3 -> t = KiteMatrix(0.0, -1.0, 1.0, 0.0, 0.0, 0.0).concat(t) }
                if (f0 == null) { surface.fill(project(path.transformed(KiteMatrix(t.a, t.b, t.c, t.d, x, y)), m), paint(i.ink, KiteMatrix.IDENTITY) ?: continue); continue }
                if (i.matrix == null && f0.b == 0.0 && f0.c == 0.0) {
                    // The baseline of straight text stands on whole pixels.
                    if (i.turns == 0) y = (floor(f0.transformY(0.0, y) + 0.5) - f0.f) / f0.d else if (i.turns != 2) x = (floor(f0.transformX(x, 0.0) + 0.5) - f0.e) / f0.a
                }
                val far = 3 * i.size
                val dx = f0.transformX(x, y); val dy = f0.transformY(x, y); val reach = far * maxOf(f0.scaleX(), f0.scaleY())
                if (dx < area.left - reach || dx > area.right + reach || dy < area.top - reach || dy > area.bottom + reach) continue
                val local = KiteMatrix(t.a, t.b, t.c, t.d, x, y).let { if (i.matrix == null) it else i.matrix.concat(it) }
                val s = i.stroke
                if (s != null) { val p = path.transformed(local); val ink = paint(i.ink, null); if (ink != null) surface.stroke(p, ink, s, f0) else fill(p.strokeOutline(s), i.ink, f0, f0, FillRule.NonZero); continue }
                if (all != null) { all.addPath(path, local); continue }
                val d = f0.concat(local)
                if (i.ink is Ink.Flat) {
                    val paint = Paint.Solid(KiteColor.argb(i.ink.argb))
                    surface.fill(path, paint, d)
                    if (i.bold > 0) surface.stroke(path, paint, StrokeStyle(i.bold / k), d)
                } else fill(path.transformed(local), i.ink, f0, f0, FillRule.NonZero)
            }
            if (all != null && f0 != null) fill(all.build(), i.ink, f0, f0, FillRule.NonZero)
        }

        // ---- Filters ----

        private fun filter(p: Pixels, list: List<Filter>, m: Matrix): Pixels {
            val f = flat(m) ?: KiteMatrix.IDENTITY; val sx = f.scaleX(); val sy = f.scaleY()
            var o = p
            for (x in list) o = when (x) {
                is Filter.Blur -> Filters.blur(o, x.sigmaX * sx, x.sigmaY * sy)
                is Filter.Colors -> Filters.colors(o, x.matrix)
                is Filter.Shadow -> { val dx = f.a * x.dx + f.c * x.dy; val dy = f.b * x.dx + f.d * x.dy; Filters.over(o, Filters.tint(Filters.blur(Filters.offset(o, dx.roundToInt(), dy.roundToInt()), x.sigma * sx, x.sigma * sy), x.argb)) }
                is Filter.Graph -> graph(o, x, m, f)
            }
            return o
        }
        private fun graph(source: Pixels, g: Filter.Graph, m: Matrix, f: KiteMatrix): Pixels {
            val w = source.width; val h = source.height; val sx = f.scaleX(); val sy = f.scaleY()
            fun box(r: RoundRect): IntArray {
                val b = r.toPath().bounds(f)!!
                fun c(v: Double, end: Int) = floor(v + 0.5).coerceIn(0.0, end.toDouble()).toInt()
                return intArrayOf(c(b.minX, w), c(b.minY, h), c(b.maxX, w), c(b.maxY, h))
            }
            fun cut(p: Pixels, r: RoundRect): Pixels { val b = box(r); if (b[0] == 0 && b[1] == 0 && b[2] == w && b[3] == h) return p; val o = Pixels(w, h); for (y in b[1] until b[3]) if (b[2] > b[0]) p.data.copyInto(o.data, y * w + b[0], y * w + b[0], y * w + b[2]); return o }
            val start = cut(source, g.area)
            val inv = f.invert() ?: return Pixels(w, h)
            fun back(x: Double, y: Double) = inv.transformX(x, y) to inv.transformY(x, y)
            class Result(val p: Pixels, val isLinear: Boolean)
            val done = ArrayList<Result>()
            fun input(s: FilterStep, k: Int, linear: Boolean): Pixels {
                val r = when (val n = s.inputs.getOrElse(k) { FilterStep.NOTHING }) { FilterStep.SOURCE -> Result(start, false); FilterStep.SOURCE_ALPHA -> Result(Filters.tint(start, 0xFF000000.toInt()), false); FilterStep.NOTHING -> return Pixels(w, h); else -> done.getOrNull(n) ?: return Pixels(w, h) }
                return if (r.isLinear == linear) r.p else if (linear) Filters.toLinear(r.p) else Filters.fromLinear(r.p)
            }
            fun color(argb: Int, linear: Boolean): Int = if (!linear) argb else { val o = Filters.toLinear(Pixels(1, 1, intArrayOf(argb or 0xFF000000.toInt()))).data[0]; (argb and 0xFF000000.toInt()) or (o and 0xFFFFFF) }
            for (s in g.steps) {
                val l = s.isLinear
                val p = when (val op = s.op) {
                    is FilterOp.Blur -> if (op.x < 0 || op.y < 0) input(s, 0, l) else Filters.blur(input(s, 0, l), op.x * sx, op.y * sy)
                    is FilterOp.Offset -> Filters.offset(input(s, 0, l), (f.a * op.x + f.c * op.y).roundToInt(), (f.b * op.x + f.d * op.y).roundToInt())
                    is FilterOp.DropShadow -> { val i = input(s, 0, l); Filters.over(i, Filters.tint(Filters.blur(Filters.offset(i, (f.a * op.dx + f.c * op.dy).roundToInt(), (f.b * op.dx + f.d * op.dy).roundToInt()), op.x * sx, op.y * sy), color(op.argb, l))) }
                    is FilterOp.Flood -> Filters.flood(w, h, color(op.argb, l))
                    is FilterOp.Blend -> { val t = RasterSurface(PixelBuffer.ofInts(input(s, 1, l).data.copyOf(), w, h, AlphaKind.Premultiplied)); t.drawPixels(buffer(input(s, 0, l)), 0, 0, 1.0, op.mode); Pixels(w, h, t.asPixelBuffer().ints) }
                    is FilterOp.Composite -> Filters.composite(input(s, 0, l), input(s, 1, l), op)
                    FilterOp.Merge -> { var o = Pixels(w, h); for (k in s.inputs.indices) o = Filters.over(input(s, k, l), o); o }
                    FilterOp.Tile -> { val i = input(s, 0, l); val b = box(s.inputs.firstOrNull()?.takeIf { it >= 0 }?.let { g.steps[it].area } ?: g.area); val tw = b[2] - b[0]; val th = b[3] - b[1]; val o = Pixels(w, h); if (tw > 0 && th > 0) for (y in 0 until h) for (x in 0 until w) o.data[y * w + x] = i.data[(b[1] + (y - b[1]).mod(th)) * w + b[0] + (x - b[0]).mod(tw)]; o }
                    is FilterOp.Colors -> Filters.colors(input(s, 0, l), op.matrix)
                    is FilterOp.Transfer -> Filters.transfer(input(s, 0, l), op.tables)
                    is FilterOp.Morph -> Filters.morph(input(s, 0, l), op.isDilate, (op.x * sx).roundToInt(), (op.y * sy).roundToInt())
                    is FilterOp.Convolve -> Filters.convolve(input(s, 0, l), op)
                    is FilterOp.Turbulence -> Filters.turbulence(w, h, op, s.area ?: g.area, ::back)
                    is FilterOp.Displace -> Filters.displace(input(s, 0, l), input(s, 1, l), op, op.scale * sx, op.scale * sy)
                    is FilterOp.Lighting -> Filters.light(input(s, 0, l), FilterOp.Lighting(op.isDiffuse, op.surface, op.constant, op.exponent, color(op.argb, l), op.light), sx, sy, ::back)
                    is FilterOp.Drawing -> { val t = RasterSurface(w, h); if (depth < 16) Replay(t, base, spaces, depth + 1).chunks(op.chunks); Pixels(w, h, t.asPixelBuffer().ints).let { if (l) Filters.toLinear(it) else it } }
                }
                done.add(Result(cut(if (s.area != null) cut(p, s.area) else p, g.area), l))
            }
            val last = done.lastOrNull() ?: return Pixels(w, h)
            return if (last.isLinear) Filters.fromLinear(last.p) else last.p
        }
    }
    private companion object { val BLACK = Paint.Solid(KiteColor(0.0, 0.0, 0.0, 1.0)) }
}
