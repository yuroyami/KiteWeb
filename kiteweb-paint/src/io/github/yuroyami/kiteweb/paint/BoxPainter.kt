package io.github.yuroyami.kiteweb.paint

import io.github.yuroyami.kitecanvas.vector.*
import io.github.yuroyami.kiteweb.css.*
import kotlin.math.*

/** Draws what a box has of its own: shadows, backgrounds, borders and outlines. */
internal class BoxPainter(private val sink: Sink, private val source: PaintSource) {
    /** The corners of a box, from its style, for a border box of this size. */
    fun radii(s: ComputedStyle, w: Double, h: Double): DoubleArray? {
        var out: DoubleArray? = null
        for (i in 0..3) {
            val v = s[Q.RADII[i]]
            if (v is Dimension && v.value == 0.0 || v is Percentage && v.value == 0.0) continue
            val x = v.spaceItems
            val a = x[0].length(w); val b = (x.getOrNull(1) ?: x[0]).length(h)
            if (a > 0 && b > 0) { if (out == null) out = DoubleArray(8); out[i * 2] = a; out[i * 2 + 1] = b }
        }
        return out
    }

    fun shadows(s: ComputedStyle, border: RoundRect, padding: RoundRect, inner: Boolean) {
        val v = s[Q.BOX_SHADOW]
        if (v == Keyword.NONE) return
        for (x in v.commaItems.asReversed()) {
            val i = x.spaceItems
            if (i.any { it.isKeyword("inset") } != inner) continue
            val n = i.filter { it is Dimension || it is CalcValue || it is NumberValue }.map { it.length(0.0) }
            val c = i.firstOrNull { !(it is Dimension || it is CalcValue || it is NumberValue || it.isKeyword("inset")) }
            val argb = if (c == null) s.textColor.argb else s.color(c).argb
            if (argb ushr 24 == 0 || n.size < 2) continue
            val sigma = (n.getOrNull(2) ?: 0.0) / 2; val spread = n.getOrNull(3) ?: 0.0
            if (inner) {
                if (padding.isEmpty) continue
                sink.add(Item.Shadow(padding.spread(-spread).moved(n[0], n[1]), sigma, argb, padding, true))
            } else {
                val f = border.spread(spread).moved(n[0], n[1])
                if (f.isEmpty) continue
                sink.add(Item.Shadow(f, sigma, argb, border, false))
            }
        }
    }

    /** The boxes that a background can mean. */
    class Areas(val border: RoundRect, val padding: RoundRect, val content: RoundRect) {
        fun of(word: String) = when (word) { "padding-box" -> padding; "content-box" -> content; else -> border }
    }

    /** Whether a background is there at all. */
    fun hasBackground(s: ComputedStyle) = s[Q.BACKGROUND_IMAGE] != Keyword.NONE || s.color(Q.BACKGROUND_COLOR).alpha > 0

    /**
     * Draws the background of [s]. [cover] is what it fills when that is not the box, as for the window; [fixed] is the window for
     * `background-attachment: fixed`. [asText] draws the text of the box, for `background-clip: text`.
     */
    fun background(s: ComputedStyle, areas: Areas, cover: RoundRect? = null, fixed: RoundRect? = null, asText: ((Ink) -> Unit)? = null, skipColor: Boolean = false, local: Local? = null) {
        val images = s[Q.BACKGROUND_IMAGE]
        val list = images.commaItems
        val clips = s[Q.BACKGROUND_CLIP]
        val color = s.color(Q.BACKGROUND_COLOR).argb
        if (color ushr 24 != 0 && !skipColor) {
            val word = (clips.layer(list.size - 1) as? Keyword)?.name ?: "border-box"
            if (local != null && cover == null && s[Q.BACKGROUND_ATTACHMENT].layer(list.size - 1).isKeyword("local")) scrolled(local, areas) { fill(null, local.areas, word, Ink.Flat(color), asText) }
            else fill(cover, areas, word, Ink.Flat(color), asText)
        }
        if (images == Keyword.NONE) return
        for (i in list.indices.reversed()) {
            val v = list[i]
            if (v == Keyword.NONE) continue
            val word = (clips.layer(i) as? Keyword)?.name ?: "border-box"
            val isFixed = s[Q.BACKGROUND_ATTACHMENT].layer(i).isKeyword("fixed") && fixed != null
            if (local != null && cover == null && s[Q.BACKGROUND_ATTACHMENT].layer(i).isKeyword("local")) {
                val whole = local.areas
                val k = image(v, s, s[Q.BACKGROUND_X].layer(i), s[Q.BACKGROUND_Y].layer(i), s[Q.BACKGROUND_SIZE].layer(i), s[Q.BACKGROUND_REPEAT].layer(i), whole.of((s[Q.BACKGROUND_ORIGIN].layer(i) as? Keyword)?.name ?: "padding-box"), whole.of(if (word == "text" || word == "border-area") "border-box" else word)) ?: continue
                scrolled(local, areas) { fill(null, whole, word, k.first, asText, k.second) }
                continue
            }
            val origin = if (isFixed) fixed!! else areas.of((s[Q.BACKGROUND_ORIGIN].layer(i) as? Keyword)?.name ?: "padding-box")
            val target = cover ?: areas.of(if (word == "text" || word == "border-area") "border-box" else word)
            val ink = image(v, s, s[Q.BACKGROUND_X].layer(i), s[Q.BACKGROUND_Y].layer(i), s[Q.BACKGROUND_SIZE].layer(i), s[Q.BACKGROUND_REPEAT].layer(i), origin, target) ?: continue
            val blend = blendOf((s[Q.BACKGROUND_BLEND].layer(i) as? Keyword)?.name ?: "normal")
            val cut = if (ink.second == null) null else ink.second!!
            if (blend != KiteBlendMode.Normal) {
                val e = sink.effect
                sink.at(sink.space, sink.clip, EffectNode(e, sink.space, null, blend = blend))
                fill(cover, areas, word, ink.first, asText, cut, s)
                sink.at(sink.space, sink.clip, e)
            } else fill(cover, areas, word, ink.first, asText, cut, s)
        }
    }
    /** The content of a box that scrolls, for `background-attachment: local`: the space that moves with it, and its size. */
    class Local(val space: SpaceNode, val areas: Areas)
    private inline fun scrolled(l: Local, areas: Areas, draw: () -> Unit) {
        val space = sink.space; val clip = sink.clip
        sink.at(l.space, ClipNode(clip, space, areas.padding), sink.effect); draw(); sink.at(space, clip, sink.effect)
    }
    private fun fill(cover: RoundRect?, areas: Areas, word: String, ink: Ink, asText: ((Ink) -> Unit)?, cut: RoundRect? = null, s: ComputedStyle? = null) {
        if (word == "text") { asText?.invoke(ink); return }
        var f = cover ?: areas.of(word)
        if (cut != null) {
            // Without repeats, the picture ends before the box does.
            val l = maxOf(f.left, cut.left); val t = maxOf(f.top, cut.top); val r = minOf(f.right, cut.right); val b = minOf(f.bottom, cut.bottom)
            if (r <= l || b <= t) return
            if (f.radii == null) f = RoundRect(l, t, r, b)
            else if (l > f.left || t > f.top || r < f.right || b < f.bottom) {
                val c = sink.clip
                sink.at(sink.space, ClipNode(c, sink.space, f), sink.effect); sink.add(Item.Fill(RoundRect(l, t, r, b), ink)); sink.at(sink.space, c, sink.effect); return
            }
        }
        if (word == "border-area") {
            // The borders are the hole that the background shows through.
            if (s == null) { ring(areas.border, areas.padding, ink); return }
            inkOver = ink
            border(s, areas.border, doubleArrayOf(areas.padding.top - areas.border.top, areas.border.right - areas.padding.right, areas.border.bottom - areas.padding.bottom, areas.padding.left - areas.border.left))
            inkOver = null; return
        }
        if (!f.isEmpty) sink.add(Item.Fill(f, ink))
    }
    private fun ring(outer: RoundRect, inner: RoundRect, ink: Ink) {
        val b = KitePath.Builder(); outer.addTo(b, false); if (!inner.isEmpty) inner.addTo(b, true)
        sink.add(Item.Fill(PathFigure(b.build()), ink))
    }

    /** The ink for one picture of a background or a mask, and the rectangle that it covers when it does not repeat. */
    fun image(v: CssValue, s: ComputedStyle, px: CssValue, py: CssValue, size: CssValue, repeat: CssValue, origin: RoundRect, target: RoundRect): Pair<Ink, RoundRect?>? {
        val ow = origin.width; val oh = origin.height
        val isGradient = Gradients.isGradient(v)
        val picture = if (isGradient) null else source.picture(v) ?: return null
        val nw = picture?.width?.takeIf { it > 0 }; val nh = picture?.height?.takeIf { it > 0 }
        val zoom = s.zoom; val ratio = picture?.ratio
        var w: Double; var h: Double
        val si = size.spaceItems
        if (size.isKeyword("cover") || size.isKeyword("contain")) {
            if (ratio == null) { w = ow; h = oh }
            else if (size.isKeyword("cover") == (ow / oh > ratio)) { w = ow; h = ow / ratio } else { h = oh; w = oh * ratio }
        } else {
            val a = si[0]; val b = si.getOrNull(1) ?: Keyword.AUTO
            val aa = a == Keyword.AUTO; val ab = b == Keyword.AUTO
            if (aa && ab) {
                w = nw?.times(zoom) ?: if (ratio != null) (if (nh != null) nh * zoom * ratio else minOf(ow, oh * ratio)) else ow
                h = nh?.times(zoom) ?: if (ratio != null) w / ratio else oh
            }
            else if (aa) { h = b.length(oh); w = if (ratio != null) h * ratio else nw?.times(zoom) ?: ow }
            else if (ab) { w = a.length(ow); h = if (ratio != null) w / ratio else nh?.times(zoom) ?: oh }
            else { w = a.length(ow); h = b.length(oh) }
        }
        val ri = repeat.spaceItems
        val word = (ri[0] as? Keyword)?.name ?: "repeat"
        val rx = when (word) { "repeat-x" -> "repeat"; "repeat-y" -> "no-repeat"; else -> word }
        val ry = when (word) { "repeat-x" -> "no-repeat"; "repeat-y" -> "repeat"; else -> (ri.getOrNull(1) as? Keyword)?.name ?: word }
        if (w <= 0 || h <= 0) return null
        if (rx == "round") { val n = maxOf(1.0, floor(ow / w + 0.5)); val was = w; w = ow / n; if (ri.size >= 1 && si.getOrNull(1).let { it == null || it == Keyword.AUTO } && ry != "round" && !size.isKeyword("cover") && !size.isKeyword("contain")) h *= w / was }
        if (ry == "round") { val n = maxOf(1.0, floor(oh / h + 0.5)); val was = h; h = oh / n; if (si[0] == Keyword.AUTO && rx != "round") w *= h / was }
        // Pictures start and end on whole pixels, so that their edges stay sharp.
        if (rx != "round") w = snapSize(w); if (ry != "round") h = snapSize(h)
        var x = origin.left + axis(px, ow - w); var y = origin.top + axis(py, oh - h)
        var stepX = w; var stepY = h
        var fx = rx; var fy = ry
        if (rx == "space") { val n = floor(ow / w + 1e-6); if (n >= 2) { stepX = w + (ow - n * w) / (n - 1); x = origin.left; fx = "repeat" } else fx = "no-repeat" }
        if (ry == "space") { val n = floor(oh / h + 1e-6); if (n >= 2) { stepY = h + (oh - n * h) / (n - 1); y = origin.top; fy = "repeat" } else fy = "no-repeat" }
        x = sink.snap(x); y = sink.snap(y)
        val l = if (fx == "no-repeat") x else target.left; val r = if (fx == "no-repeat") x + w else target.right
        val t = if (fy == "no-repeat") y else target.top; val b = if (fy == "no-repeat") y + h else target.bottom
        val cut = if (fx == "no-repeat" || fy == "no-repeat") RoundRect(l, t, r, b) else null
        val scaling = scaling(s)
        if (isGradient) {
            val ink = Gradients.ink(v as FunctionValue, w, h, s) ?: return null
            if (ink is Ink.Flat) return if (stepX == w && stepY == h) ink to cut else Ink.Tiles(VectorPicture(w, h, listOf(Chunk(null, null, null, listOf(Item.Fill(RoundRect(0.0, 0.0, w, h), ink))))), x, y, w, h, stepX, stepY) to cut
            // One tile that covers everything needs no tiles.
            if ((fx == "no-repeat" || x <= target.left && x + w >= target.right) && (fy == "no-repeat" || y <= target.top && y + h >= target.bottom)) return moved(ink, x, y) to cut
            return Ink.Tiles(VectorPicture(w, h, listOf(Chunk(null, null, null, listOf(Item.Fill(RoundRect(0.0, 0.0, w, h), ink))))), x, y, w, h, stepX, stepY) to cut
        }
        return Ink.Tiles(picture!!.at(w, h), x, y, w, h, if (fx == "no-repeat") 0.0 else stepX, if (fy == "no-repeat") 0.0 else stepY, scaling) to cut
    }
    private fun snapSize(v: Double): Double = maxOf(1 / sink.scale, sink.snap(v))
    fun scaling(s: ComputedStyle) = when (s.word(Q.IMAGE_RENDERING)) { "pixelated", "crisp-edges", "-webkit-optimize-contrast", "optimizespeed" -> Scaling.NEAREST; else -> Scaling.SMOOTH }

    // ---- Borders ----

    /** [widths] in the order top, right, bottom, left. */
    /** Replaces the colors of borders, for `background-clip: border-area`. */
    private var inkOver: Ink? = null
    private fun flat(argb: Int): Ink = inkOver ?: Ink.Flat(argb)
    fun border(s: ComputedStyle, outer: RoundRect, widths: DoubleArray, hasStart: Boolean = true, hasEnd: Boolean = true) {
        if (borderImage(s, outer, widths)) return
        if (widths.all { it <= 0 }) return
        val styles = Array(4) { s.word(Q.BORDER_STYLES[it]) }
        val colors = IntArray(4) { if (inkOver != null) 0xFF000000.toInt() else s.color(Q.BORDER_COLORS[it]).argb }
        sides(outer, widths, styles, colors)
    }
    fun sides(outer: RoundRect, widths: DoubleArray, styles: Array<String>, colors: IntArray) {
        fun seen(i: Int) = widths[i] > 0 && styles[i] != "none" && styles[i] != "hidden" && colors[i] ushr 24 != 0
        val shown = (0..3).filter { seen(it) }
        if (shown.isEmpty()) return
        val inner = outer.inset(widths[0], widths[1], widths[2], widths[3])
        val first = shown[0]
        val isEven = shown.size == 4 && shown.all { styles[it] == styles[first] && colors[it] == colors[first] }
        if (isEven && styles[first] == "solid") { ring(outer, inner, flat(colors[first])); return }
        if (isEven && styles[first] == "double" && widths.all { it >= 3 }) {
            fun third(k: Double) = DoubleArray(4) { sink.snap(widths[it] * k) }
            val a = third(1 / 3.0); ring(outer, outer.inset(a[0], a[1], a[2], a[3]), flat(colors[first]))
            ring(outer.inset(widths[0] - a[0], widths[1] - a[1], widths[2] - a[2], widths[3] - a[3]), inner, flat(colors[first])); return
        }
        // Straight sides that do not touch another color need no clip.
        val opaqueFirst = shown.sortedBy { if (styles[it] == "solid") 1 else 0 }
        for (i in opaqueFirst) side(outer, inner, widths, i, styles[i], colors[i], shown)
    }

    private fun side(outer: RoundRect, inner: RoundRect, w: DoubleArray, i: Int, style: String, argb: Int, shown: List<Int>) {
        val before = (i + 3) % 4; val after = (i + 1) % 4
        val alone = outer.radii == null && (before !in shown || w[before] <= 0) && (after !in shown || w[after] <= 0)
        if (alone && style == "solid") { sink.add(Item.Fill(strip(outer, i, w[i]), flat(argb))); return }
        val clip = sink.clip
        // The part of the ring that belongs to this side: up to the line through the outer and the inner corner.
        if (!alone) sink.at(sink.space, ClipNode(clip, sink.space, PathFigure(wedge(outer, inner, w, i))), sink.effect)
        when (style) {
            "solid" -> if (outer.radii == null) sink.add(Item.Fill(strip(outer, i, w[i]), flat(argb))) else ring(outer, inner, flat(argb))
            "double" -> if (w[i] < 3) ring(outer, inner, flat(argb)) else {
                val a = DoubleArray(4) { sink.snap(w[it] / 3) }
                ring(outer, outer.inset(a[0], a[1], a[2], a[3]), flat(argb))
                ring(outer.inset(w[0] - a[0], w[1] - a[1], w[2] - a[2], w[3] - a[3]), inner, flat(argb))
            }
            "groove", "ridge" -> if (w[i] * sink.scale < 1.5) ring(outer, inner, flat(argb)) else {
                val dark = shaded(argb); val bright = lit(argb); val isLight = (style == "ridge") == (i == 0 || i == 3)
                fun half(v: Double) = ceil(v * sink.scale / 2 - 1e-9) / sink.scale
                val m = outer.inset(half(w[0]), half(w[1]), half(w[2]), half(w[3]))
                ring(outer, m, flat(if (isLight) bright else dark)); ring(m, inner, flat(if (isLight) dark else bright))
            }
            "inset" -> ring(outer, inner, flat(if (i == 0 || i == 3) shaded(argb) else lit(argb)))
            "outset" -> ring(outer, inner, flat(if (i == 1 || i == 2) shaded(argb) else lit(argb)))
            "dotted", "dashed" -> dashes(outer, w, i, style == "dotted", argb)
        }
        if (!alone) sink.at(sink.space, clip, sink.effect)
    }
    private fun strip(o: RoundRect, i: Int, w: Double) = when (i) { 0 -> RoundRect(o.left, o.top, o.right, minOf(o.bottom, o.top + w)); 1 -> RoundRect(maxOf(o.left, o.right - w), o.top, o.right, o.bottom); 2 -> RoundRect(o.left, maxOf(o.top, o.bottom - w), o.right, o.bottom); else -> RoundRect(o.left, o.top, minOf(o.right, o.left + w), o.bottom) }

    private fun wedge(o: RoundRect, n: RoundRect, w: DoubleArray, i: Int): KitePath {
        val b = KitePath.Builder()
        val cx = (n.left + n.right) / 2; val cy = (n.top + n.bottom) / 2
        // From an outer corner through the inner one to the middle of the box, so that wide corners belong to someone.
        class C(val ox: Double, val oy: Double, val ix: Double, val iy: Double)
        val corners = listOf(C(o.left, o.top, n.left, n.top), C(o.right, o.top, n.right, n.top), C(o.right, o.bottom, n.right, n.bottom), C(o.left, o.bottom, n.left, n.bottom))
        val p = corners[i]; val q = corners[(i + 1) % 4]
        fun reach(c: C): Pair<Double, Double> {
            if (o.radii == null) return c.ix to c.iy
            // Along the line of the corner until the middle of the box.
            val dx = c.ix - c.ox; val dy = c.iy - c.oy
            if (dx == 0.0 && dy == 0.0) return c.ix to c.iy
            val tx = if (dx != 0.0) (cx - c.ox) / dx else Double.MAX_VALUE; val ty = if (dy != 0.0) (cy - c.oy) / dy else Double.MAX_VALUE
            val t = maxOf(1.0, minOf(tx, ty)); return c.ox + dx * t to c.oy + dy * t
        }
        val a = reach(p); val z = reach(q)
        b.moveTo(p.ox, p.oy); b.lineTo(q.ox, q.oy); b.lineTo(z.first, z.second); b.lineTo(a.first, a.second); b.close()
        return b.build()
    }

    private fun dashes(o: RoundRect, w: DoubleArray, i: Int, isDotted: Boolean, argb: Int) {
        val t = w[i]
        val isRound = isDotted && t * sink.scale >= 3
        if (o.radii != null) {
            // Around the corners the dashes follow the middle of the border.
            val m = o.inset(w[0] / 2, w[1] / 2, w[2] / 2, w[3] / 2)
            val length = (m.width + m.height) * 2 * 0.95
            sink.add(Item.Stroke(m.toPath(), pen(t, length, isDotted, isRound, true), flat(argb))); return
        }
        val b = KitePath.Builder()
        val x0: Double; val y0: Double; val x1: Double; val y1: Double
        when (i) { 0 -> { x0 = o.left; x1 = o.right; y0 = o.top + t / 2; y1 = y0 }; 2 -> { x0 = o.left; x1 = o.right; y0 = o.bottom - t / 2; y1 = y0 }; 1 -> { x0 = o.right - t / 2; x1 = x0; y0 = o.top; y1 = o.bottom }; else -> { x0 = o.left + t / 2; x1 = x0; y0 = o.top; y1 = o.bottom } }
        val length = abs(x1 - x0) + abs(y1 - y0)
        if (isRound) {
            val dx = if (y0 == y1) t / 2 else 0.0; val dy = if (y0 == y1) 0.0 else t / 2
            b.moveTo(x0 + dx, y0 + dy); b.lineTo(maxOf(x0 + dx, x1 - dx), maxOf(y0 + dy, y1 - dy))
        } else { b.moveTo(x0, y0); b.lineTo(x1, y1) }
        sink.add(Item.Stroke(b.build(), pen(t, if (isRound) length - t else length, isDotted, isRound, false), flat(argb)))
    }
    /** Dashes with gaps that make the last dash end at the corner. */
    fun pen(t: Double, length: Double, isDotted: Boolean, isRound: Boolean, isClosed: Boolean): StrokeStyle {
        if (isRound) {
            val n = maxOf(1.0, floor(length / (2 * t) + 0.5))
            val step = length / n
            return StrokeStyle(t, Cap.Round, Join.Round, dashes = doubleArrayOf(0.0, if (step > 0) maxOf(step, 0.01) else 1.0))
        }
        val dash = if (isDotted) t else if (t >= 3) t * 2 else t * 3
        val gap = if (isDotted) t else if (t >= 3) t else t * 2
        if (length <= dash * 2) return StrokeStyle(t)
        val n = if (isClosed) floor(length / (dash + gap)) else floor((length + gap) / (dash + gap))
        val low = (length - n * dash) / if (isClosed) maxOf(1.0, n) else maxOf(1.0, n - 1)
        val high = (length - (n + 1) * dash) / if (isClosed) n + 1 else n
        val g = if (high <= 0 || abs(low - gap) < abs(high - gap)) low else high
        return StrokeStyle(t, dashes = doubleArrayOf(dash, maxOf(g, 0.01)))
    }
    /** The colors of the shaded and of the lit sides of a border that looks carved, as Chrome picks them. */
    private fun shaded(c: Int): Int = if (luminance(c) < 0.0144) light(c) else dark(c)
    private fun lit(c: Int): Int { val l = luminance(c); return if (l < 0.0144) light(light(c)) else if (l > 0.83) c else light(c) }
    private fun luminance(c: Int): Double { fun l(s: Int) = (((c shr s and 255) / 255.0 + 0.055) / 1.055).pow(2.4)
        return 0.2126 * l(16) + 0.7152 * l(8) + 0.0722 * l(0) }
    private fun scaled(c: Int, k: Double): Int { fun p(s: Int) = ((c shr s and 255) * k + 0.5).toInt().coerceIn(0, 255) shl s
        return (c and 0xFF000000.toInt()) or p(16) or p(8) or p(0) }
    private fun most(c: Int) = maxOf(c shr 16 and 255, c shr 8 and 255, c and 255) / 255.0
    private fun dark(c: Int): Int { val v = most(c); if (v == 0.0) return c; return scaled(c, maxOf(0.0, (v - 0.33) / v)) }
    private fun light(c: Int): Int { val v = most(c); if (v == 0.0) return (c and 0xFF000000.toInt()) or 0x545454; return scaled(c, minOf(1.0, v + 0.33) / v) }

    private fun borderImage(s: ComputedStyle, o: RoundRect, w: DoubleArray): Boolean {
        val v = s[Q.BORDER_IMAGE]
        if (v == Keyword.NONE) return false
        val out = four(s[Q.BORDER_OUTSET]).mapIndexed { i, x -> if (x is NumberValue) x.value * w[i] else x.length(0.0) }
        val a = RoundRect(o.left - out[3], o.top - out[0], o.right + out[1], o.bottom + out[2])
        val gradient = Gradients.isGradient(v)
        val pic: Picture = if (gradient) { val ink = Gradients.ink(v as FunctionValue, a.width, a.height, s) ?: return false; VectorPicture(a.width, a.height, listOf(Chunk(null, null, null, listOf(Item.Fill(RoundRect(0.0, 0.0, a.width, a.height), ink))))) }
            else source.picture(v)?.let { it.at(if (it.width > 0) it.width else a.width, if (it.height > 0) it.height else a.height) } ?: return false
        val pw = if (pic.width > 0) pic.width else a.width; val ph = if (pic.height > 0) pic.height else a.height
        val sliceItems = s[Q.BORDER_SLICE].spaceItems
        val isFilled = sliceItems.any { it.isKeyword("fill") }
        val slices = four(ListValue.spaces(sliceItems.filter { !it.isKeyword("fill") })).mapIndexed { i, x -> val size = if (i % 2 == 0) ph else pw; minOf(size, if (x is NumberValue) x.value else x.length(size)) }
        var side = four(s[Q.BORDER_IMAGE_WIDTH]).mapIndexed { i, x -> if (x is NumberValue) x.value * w[i] else if (x == Keyword.AUTO) slices[i] else x.length(if (i % 2 == 0) a.height else a.width) }
        val f = minOf(1.0, a.width / maxOf(1e-9, side[1] + side[3]), a.height / maxOf(1e-9, side[0] + side[2])); if (f < 1) side = side.map { it * f }
        val rep = s[Q.BORDER_REPEAT].spaceItems.map { (it as? Keyword)?.name ?: "stretch" }
        val rx = rep[0]; val ry = rep.getOrNull(1) ?: rx
        val sx = doubleArrayOf(0.0, slices[3], pw - slices[1], pw); val sy = doubleArrayOf(0.0, slices[0], ph - slices[2], ph)
        val dx = doubleArrayOf(a.left, a.left + side[3], a.right - side[1], a.right); val dy = doubleArrayOf(a.top, a.top + side[0], a.bottom - side[2], a.bottom)
        val scaling = scaling(s)
        for (r in 0..2) for (c in 0..2) {
            if (r == 1 && c == 1 && !isFilled) continue
            val pw1 = sx[c + 1] - sx[c]; val ph1 = sy[r + 1] - sy[r]; val dw = dx[c + 1] - dx[c]; val dh = dy[r + 1] - dy[r]
            if (pw1 <= 0 || ph1 <= 0 || dw <= 0 || dh <= 0) continue
            // The size of one tile: edges keep the scale of their side.
            var tw = if (c == 1) { val k = if (r == 0) side[0] / slices[0] else if (r == 2) side[2] / slices[2] else if (slices[0] > 0 && side[0] > 0) side[0] / slices[0] else if (slices[2] > 0) side[2] / slices[2] else 1.0; pw1 * k } else dw
            var th = if (r == 1) { val k = if (c == 0) side[3] / slices[3] else if (c == 2) side[1] / slices[1] else if (slices[3] > 0 && side[3] > 0) side[3] / slices[3] else if (slices[1] > 0) side[1] / slices[1] else 1.0; ph1 * k } else dh
            var gx = 0.0; var gy = 0.0; var ox = 0.0; var oy = 0.0
            if (c == 1) when (rx) { "stretch" -> tw = dw; "round" -> tw = dw / maxOf(1.0, floor(dw / tw + 0.5)); "space" -> { val n = floor(dw / tw + 1e-6); if (n < 1) continue; gx = (dw - n * tw) / (n + 1); ox = gx }; else -> ox = (dw - tw) / 2 - ceil((dw - tw) / 2 / tw) * tw }
            if (r == 1) when (ry) { "stretch" -> th = dh; "round" -> th = dh / maxOf(1.0, floor(dh / th + 0.5)); "space" -> { val n = floor(dh / th + 1e-6); if (n < 1) continue; gy = (dh - n * th) / (n + 1); oy = gy }; else -> oy = (dh - th) / 2 - ceil((dh - th) / 2 / th) * th }
            if (!(tw > 0.01 && th > 0.01) || dw / tw * (dh / th) > 20000) continue
            val isOne = tw >= dw - 1e-6 && th >= dh - 1e-6
            val to = RoundRect(dx[c], dy[r], dx[c + 1], dy[r + 1])
            val clip = sink.clip
            if (!isOne) sink.at(sink.space, ClipNode(clip, sink.space, to), sink.effect)
            var y = dy[r] + oy
            while (y < dy[r + 1] - 1e-6) { var x = dx[c] + ox; while (x < dx[c + 1] - 1e-6) { sink.add(Item.Image(pic, sx[c], sy[r], pw1, ph1, RoundRect(x, y, x + tw, y + th), scaling)); x += tw + gx }; y += th + gy }
            if (!isOne) sink.at(sink.space, clip, sink.effect)
        }
        return true
    }
    private fun four(v: CssValue): List<CssValue> { val i = v.spaceItems; return listOf(i[0], i.getOrElse(1) { i[0] }, i.getOrElse(2) { i[0] }, i.getOrElse(3) { i.getOrElse(1) { i[0] } }) }

    fun outline(s: ComputedStyle, box: RoundRect) {
        val style = s.word(Q.OUTLINE_STYLE)
        if (style == "none") return
        val isAuto = style == "auto"
        val w = if (isAuto) maxOf(2.0, 1.0) else s.px(Q.OUTLINE_WIDTH)
        if (w <= 0) return
        val color = if (isAuto && s[Q.OUTLINE_COLOR].let { it == Keyword.AUTO || it == Keyword.CURRENT_COLOR }) FOCUS else s.color(Q.OUTLINE_COLOR).argb
        val off = if (isAuto) maxOf(0.0, s.px(Q.OUTLINE_OFFSET)) else s.px(Q.OUTLINE_OFFSET)
        val inner = box.spread(maxOf(off, -minOf(box.width, box.height) / 2))
        val outer = if (isAuto && inner.radii == null) RoundRect(inner.left - w, inner.top - w, inner.right + w, inner.bottom + w, DoubleArray(8) { w }) else RoundRect(inner.left - w, inner.top - w, inner.right + w, inner.bottom + w, inner.radii?.let { r -> DoubleArray(8) { if (r[it] > 0) r[it] + w else 0.0 } })
        val words = if (isAuto) "solid" else style
        sides(outer, doubleArrayOf(w, w, w, w), Array(4) { words }, IntArray(4) { color })
    }

    companion object {
        const val FOCUS = 0xFF101010.toInt()
        fun moved(i: Ink, x: Double, y: Double): Ink = when (i) {
            is Ink.Flat -> i
            is Ink.Linear -> Ink.Linear(i.x0 + x, i.y0 + y, i.x1 + x, i.y1 + y, i.stops, i.spread, i.matrix)
            is Ink.Radial -> Ink.Radial(i.fx, i.fy, i.fr, i.cx, i.cy, i.r, i.stops, i.spread, KiteMatrix.translation(x, y).let { t -> if (i.matrix == null) t else t.concat(i.matrix) })
            is Ink.Conic -> Ink.Conic(i.cx + x, i.cy + y, i.angle, i.stops, i.spread)
            is Ink.Tiles -> Ink.Tiles(i.picture, i.x + x, i.y + y, i.width, i.height, i.stepX, i.stepY, i.scaling, i.matrix)
        }
        fun blendOf(n: String) = when (n) {
            "multiply" -> KiteBlendMode.Multiply; "screen" -> KiteBlendMode.Screen; "overlay" -> KiteBlendMode.Overlay; "darken" -> KiteBlendMode.Darken; "lighten" -> KiteBlendMode.Lighten
            "color-dodge" -> KiteBlendMode.ColorDodge; "color-burn" -> KiteBlendMode.ColorBurn; "hard-light" -> KiteBlendMode.HardLight; "soft-light" -> KiteBlendMode.SoftLight
            "difference" -> KiteBlendMode.Difference; "exclusion" -> KiteBlendMode.Exclusion; "hue" -> KiteBlendMode.Hue; "saturation" -> KiteBlendMode.Saturation
            "color" -> KiteBlendMode.Color; "luminosity" -> KiteBlendMode.Luminosity; "plus-lighter" -> KiteBlendMode.Plus; else -> KiteBlendMode.Normal
        }
    }
}
