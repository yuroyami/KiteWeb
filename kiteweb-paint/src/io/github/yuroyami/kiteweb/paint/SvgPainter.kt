package io.github.yuroyami.kiteweb.paint

import io.github.yuroyami.kitecanvas.vector.*
import io.github.yuroyami.kiteweb.base.TreeLoop
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.layout.*
import kotlin.math.*

/** Draws SVG elements, and what CSS takes from them: clips, masks and filters. */
internal class SvgPainter(private val sink: Sink, private val source: PaintSource, private val styles: StyleTree, private val fonts: FontBook) {
    /** What an element inherits besides its style: the size that percentages mean, and the ink around a marker. */
    private class View(val width: Double, val height: Double, val hits: ArrayList<HitArea>?, val target: KiteElement? = null, val fill: Ink? = null, val stroke: Ink? = null, val clipOnly: Boolean = false) {
        fun with(w: Double = width, h: Double = height, target: KiteElement? = this.target, fill: Ink? = this.fill, stroke: Ink? = this.stroke) = View(w, h, hits, target, fill, stroke, clipOnly)
        val diagonal get() = sqrt((width * width + height * height) / 2)
    }
    /** References that are being followed, so that one inside of itself ends. */
    private val active = HashSet<KiteElement>()
    private inline fun <T> follow(e: KiteElement, other: T, f: () -> T): T { if (active.size > 24 || !active.add(e)) return other; try { return f() } finally { active.remove(e) } }

    // ---- The outermost element ----

    /** Draws the `svg` element [e], whose box CSS has laid out. */
    fun root(e: KiteElement, a: BoxPainter.Areas, s: ComputedStyle, hits: ArrayList<HitArea>?, space: SpaceNode?, clip: ClipNode?) {
        val c = a.content
        if (c.isEmpty) return
        val effect = sink.effect
        val overflow = s.word(P.OVERFLOW_X)
        val inner = if (overflow == "visible") clip else ClipNode(clip, space, if (overflow == "clip" || overflow == "hidden" || overflow == "") if (c.left == a.padding.left && c.top == a.padding.top && c.right == a.padding.right && c.bottom == a.padding.bottom) a.padding else c else c)
        val z = s.zoom
        val m = Matrix.translate(c.left, c.top) * Matrix.scale(z, z) * viewBox(e, c.width / z, c.height / z)
        sink.at(SpaceNode.Transform(space, m), inner, effect)
        val (w, h) = viewSize(e, c.width / z, c.height / z)
        val v = View(w, h, hits)
        TreeLoop.run { for (k in e.children) if (k is KiteElement) nest { node(k, s, v) } }
        sink.at(space, clip, effect)
    }
    /** Draws a whole SVG document, as a picture of this size. */
    fun picture(e: KiteElement, width: Double, height: Double) {
        val s = styles.shown(e) ?: return
        val box = RoundRect(0.0, 0.0, width, height)
        root(e, BoxPainter.Areas(box, box, box), s, null, null, null)
    }

    private fun box(e: KiteElement): DoubleArray? = e.attribute("viewBox")?.let { Shapes.numbers(it) }?.takeIf { it.size == 4 && it[2] >= 0 && it[3] >= 0 }?.toDoubleArray()
    private fun viewSize(e: KiteElement, w: Double, h: Double): Pair<Double, Double> = box(e)?.takeIf { it[2] > 0 && it[3] > 0 }?.let { it[2] to it[3] } ?: (w to h)
    private fun viewBox(e: KiteElement, w: Double, h: Double): Matrix { val b = box(e) ?: return Matrix.IDENTITY; return fit(b, e.attribute("preserveAspectRatio"), w, h) }
    private fun fit(b: DoubleArray, ratio: String?, w: Double, h: Double): Matrix {
        if (b[2] == 0.0 || b[3] == 0.0) return Matrix.IDENTITY
        val words = ratio?.trim()?.split(' ', '\t', '\n')?.filter { it.isNotEmpty() } ?: emptyList()
        val align = words.firstOrNull()?.takeIf { it == "none" || it.length == 8 && it.startsWith("x") } ?: "xMidYMid"
        var sx = w / b[2]; var sy = h / b[3]
        if (align == "none") return Matrix.scale(sx, sy) * Matrix.translate(-b[0], -b[1])
        val k = if (words.getOrNull(1) == "slice") maxOf(sx, sy) else minOf(sx, sy); sx = k; sy = k
        val fx = w - b[2] * k; val fy = h - b[3] * k
        val x = when (align.substring(1, 4)) { "Min" -> 0.0; "Max" -> fx; else -> fx / 2 }; val y = when (align.substring(5)) { "Min" -> 0.0; "Max" -> fy; else -> fy / 2 }
        return Matrix.translate(x, y) * Matrix.scale(sx, sy) * Matrix.translate(-b[0], -b[1])
    }

    // ---- Attributes ----

    private fun number(e: KiteElement, name: String, other: Double, base: Double, style: ComputedStyle? = null): Double {
        val t = e.attribute(name)?.trim() ?: return other
        if (t.endsWith("%")) return t.dropLast(1).toDoubleOrNull()?.let { it * base / 100 } ?: other
        t.toDoubleOrNull()?.let { return it }
        val i = t.indexOfLast { it.isDigit() || it == '.' } + 1
        val n = t.substring(0, i).toDoubleOrNull() ?: return other
        return n * when (t.substring(i).lowercase()) { "px" -> 1.0; "pt" -> 4.0 / 3; "pc" -> 16.0; "in" -> 96.0; "cm" -> 96 / 2.54; "mm" -> 9.6 / 2.54; "q" -> 2.4 / 2.54; "em" -> style?.fontSize ?: 16.0; "ex" -> (style?.fontSize ?: 16.0) / 2; "rem" -> 16.0; else -> return other }
    }
    private fun href(e: KiteElement): String? = e.attribute("href") ?: e.getAttributeNS("http://www.w3.org/1999/xlink", "href")
    private fun find(id: String, near: KiteElement?): KiteElement? {
        val root = near?.root
        if (root is KiteShadowRoot) root.descendants.firstOrNull { it is KiteElement && it.attribute("id") == id }?.let { return it as KiteElement }
        return styles.document.getElementById(id)
    }
    /** The element that a `url(#id)` means, in this page only. */
    fun target(v: CssValue, near: KiteElement?): KiteElement? {
        val t = (v as? UrlValue)?.let { it.resolved ?: it.text } ?: return null
        return target(t, near)
    }
    private fun target(t: String, near: KiteElement?): KiteElement? {
        val i = t.indexOf('#'); if (i < 0) return null
        if (i > 0 && t.substring(0, i) != styles.pageUrl?.substringBefore('#')) return null
        val id = t.substring(i + 1)
        return find(id, near) ?: (if ('%' in id) find(percentDecode(id), near) else null)
    }

    // ---- Elements ----

    private suspend fun TreeLoop.node(e: KiteElement, parent: ComputedStyle, v: View) {
        if (!e.isSvg) return
        checkpoint()
        val s = styles.styleUnder(e, parent)
        if (s.word(P.DISPLAY) == "none") return
        val n = e.localName
        if (n in HIDDEN) return
        val space = sink.space; val clip = sink.clip; val effect = sink.effect
        transform(e, s, v)?.let { sink.at(SpaceNode.Transform(space, it), clip, effect) }
        if (!v.clipOnly) effects(e, s, v)
        when (n) {
            "g", "a", "switch" -> {
                val kids = e.children.filterIsInstance<KiteElement>()
                if (n == "switch") kids.firstOrNull { it.attribute("requiredExtensions").isNullOrEmpty() && language(it) }?.let { nest { node(it, s, v) } }
                else for (k in kids) nest { node(k, s, v) }
            }
            "svg" -> nest { inner(e, s, v, null, null) }
            "use" -> nest { use(e, s, v) }
            "image" -> image(e, s, v)
            "text" -> text(e, s, v)
            else -> shape(e, s, v)?.let { draw(e, it, s, v) }
        }
        sink.at(space, clip, effect)
    }
    private fun language(e: KiteElement): Boolean { val l = e.attribute("systemLanguage") ?: return true; return l.split(',').any { it.trim().lowercase().let { x -> x == "en" || x.startsWith("en-") } } }
    private fun transform(e: KiteElement, s: ComputedStyle, v: View): Matrix? {
        if (s[P.TRANSFORM] == Keyword.NONE && s[P.TRANSLATE] == Keyword.NONE && s[P.ROTATE] == Keyword.NONE && s[P.SCALE] == Keyword.NONE) return null
        val b = when (s.word(Q.TRANSFORM_BOX)) { "fill-box", "content-box", "stroke-box", "border-box" -> bounds(e, s, v) ?: RoundRect(0.0, 0.0, 0.0, 0.0); else -> RoundRect(0.0, 0.0, v.width, v.height) }
        return Matrix.of(s, b.left, b.top, b.width, b.height)
    }
    private fun effects(e: KiteElement, s: ComputedStyle, v: View) {
        val opacity = s.number(Q.OPACITY, 1.0).coerceIn(0.0, 1.0)
        val blend = BoxPainter.blendOf(s.word(Q.BLEND))
        val hasClip = s[Q.CLIP_PATH] != Keyword.NONE; val hasMask = s[Q.MASK_IMAGE] != Keyword.NONE; val hasFilter = s[Q.FILTER] != Keyword.NONE
        val isolates = s.word(Q.ISOLATION) == "isolate"
        if (opacity == 1.0 && blend == KiteBlendMode.Normal && !hasClip && !hasMask && !hasFilter && !isolates) return
        val b = if (hasClip || hasMask || hasFilter) bounds(e, s, v) ?: RoundRect(0.0, 0.0, 0.0, 0.0) else RoundRect(0.0, 0.0, 0.0, 0.0)
        var mask: MaskNode? = null
        if (hasClip) mask = clipPath(s[Q.CLIP_PATH], s, BoxPainter.Areas(b, b, b), e, v)
        if (hasMask) s[Q.MASK_IMAGE].commaItems.firstOrNull { it is UrlValue }?.let { mask(it as UrlValue, b, e, v)?.let { m -> mask = MaskNode(m.chunks, m.isLuminance, mask) } }
        val filters = if (hasFilter) filters(s[Q.FILTER], s, b, e, v) else emptyList()
        val space = sink.space; val clip = sink.clip
        sink.at(space, clip, EffectNode(sink.effect, space, if (filters.isEmpty()) null else clip, opacity, blend, filters, mask = mask, element = e))
    }

    private suspend fun TreeLoop.inner(e: KiteElement, s: ComputedStyle, v: View, width: Double?, height: Double?) {
        val x = s[Q.X].length(v.width); val y = s[Q.Y].length(v.height)
        val w = width ?: s[P.WIDTH].let { if (it == Keyword.AUTO) v.width else it.length(v.width, v.width) }; val h = height ?: s[P.HEIGHT].let { if (it == Keyword.AUTO) v.height else it.length(v.height, v.height) }
        if (w <= 0 || h <= 0 || box(e)?.let { it[2] == 0.0 || it[3] == 0.0 } == true) return
        val space = sink.space; val clip = sink.clip
        val c = if (s.word(P.OVERFLOW_X) == "visible") clip else ClipNode(clip, space, RoundRect(x, y, x + w, y + h))
        sink.at(SpaceNode.Transform(space, Matrix.translate(x, y) * viewBox(e, w, h)), c, sink.effect)
        val (vw, vh) = viewSize(e, w, h)
        for (k in e.children) if (k is KiteElement) nest { node(k, s, v.with(vw, vh)) }
        sink.at(space, clip, sink.effect)
    }
    private suspend fun TreeLoop.use(e: KiteElement, s: ComputedStyle, v: View) {
        val t = href(e)?.let { target(it, e) } ?: return
        if (!t.isSvg || t.contains(e) || active.size > 24 || !active.add(t)) return
        try {
            val space = sink.space
            val x = s[Q.X].length(v.width); val y = s[Q.Y].length(v.height)
            if (x != 0.0 || y != 0.0) sink.at(SpaceNode.Transform(space, Matrix.translate(x, y)), sink.clip, sink.effect)
            val w = v.with(target = v.target ?: e)
            if (t.localName == "symbol" || t.localName == "svg") {
                val ts = styles.styleUnder(t, s)
                val space2 = sink.space
                val width = s[P.WIDTH].let { if (it == Keyword.AUTO) null else it.length(v.width) }; val height = s[P.HEIGHT].let { if (it == Keyword.AUTO) null else it.length(v.height) }
                Matrix.of(ts, 0.0, 0.0, v.width, v.height)?.let { sink.at(SpaceNode.Transform(space2, it), sink.clip, sink.effect) }
                nest { inner(t, ts, w, width, height) }
            } else nest { node(t, s, w) }
            sink.at(space, sink.clip, sink.effect)
        } finally { active.remove(t) }
    }
    private fun image(e: KiteElement, s: ComputedStyle, v: View) {
        if (!isSeen(s)) return
        val free = source.picture(e) ?: return
        val x = s[Q.X].length(v.width); val y = s[Q.Y].length(v.height)
        var iw = if (free.width > 0) free.width else 300.0; var ih = if (free.height > 0) free.height else 150.0
        val aw = s[P.WIDTH] == Keyword.AUTO; val ah = s[P.HEIGHT] == Keyword.AUTO
        val h0 = if (ah) null else s[P.HEIGHT].length(v.height); val w0 = if (aw) null else s[P.WIDTH].length(v.width)
        val w = w0 ?: if (h0 != null) h0 * iw / ih else iw; val h = h0 ?: if (w0 != null) w0 * ih / iw else ih
        if (w <= 0 || h <= 0) return
        val p = free.at(w, h); if (p !== free) { iw = w; ih = h }
        val m = fit(doubleArrayOf(0.0, 0.0, iw, ih), e.attribute("preserveAspectRatio"), w, h)
        val space = sink.space; val clip = sink.clip
        val c = if (s.word(P.OVERFLOW_X) == "visible") clip else ClipNode(clip, space, RoundRect(x, y, x + w, y + h))
        sink.at(SpaceNode.Transform(space, Matrix.translate(x, y) * m), c, sink.effect)
        sink.add(Item.Image(p, 0.0, 0.0, iw, ih, RoundRect(0.0, 0.0, iw, ih), if (s.word(Q.IMAGE_RENDERING) in setOf("pixelated", "crisp-edges")) Scaling.NEAREST else Scaling.SMOOTH))
        sink.at(space, clip, sink.effect)
        hit(e, s, v, RoundRect(x, y, x + w, y + h), true, false, 0.0)
    }
    private fun isSeen(s: ComputedStyle) = s.word(P.VISIBILITY).let { it != "hidden" && it != "collapse" }

    /** The outline of a shape in its own space. */
    fun shape(e: KiteElement, s: ComputedStyle, w: Double, h: Double): Figure? = shape(e, s, View(w, h, null))
    private fun shape(e: KiteElement, s: ComputedStyle, v: View): Figure? {
        fun x(id: Int) = s[id].length(v.width)
        fun y(id: Int) = s[id].length(v.height)
        return when (e.localName) {
            "rect" -> {
                val w = x(P.WIDTH); val h = y(P.HEIGHT)
                if (w <= 0 || h <= 0) return null
                val ax = s[Q.RX] == Keyword.AUTO; val ay = s[Q.RY] == Keyword.AUTO
                var rx = if (ax) (if (ay) 0.0 else y(Q.RY)) else x(Q.RX); var ry = if (ay) (if (ax) 0.0 else x(Q.RX)) else y(Q.RY)
                rx = minOf(rx, w / 2); ry = minOf(ry, h / 2)
                RoundRect(x(Q.X), y(Q.Y), x(Q.X) + w, y(Q.Y) + h, if (rx > 0 && ry > 0) doubleArrayOf(rx, ry, rx, ry, rx, ry, rx, ry) else null)
            }
            "circle" -> { val r = s[Q.R].length(v.diagonal); if (r <= 0) null else Shapes.ellipse(x(Q.CX), y(Q.CY), r, r) }
            "ellipse" -> { val rx = if (s[Q.RX] == Keyword.AUTO) y(Q.RY) else x(Q.RX); val ry = if (s[Q.RY] == Keyword.AUTO) x(Q.RX) else y(Q.RY); if (rx <= 0 || ry <= 0) null else Shapes.ellipse(x(Q.CX), y(Q.CY), rx, ry) }
            "path" -> { val d = s[Q.D] as? FunctionValue ?: return null; (Shapes.basic(d, 0.0, 0.0, 0.0, 0.0) as? PathFigure)?.takeIf { !it.path.isEmpty() } }
            "line" -> PathFigure(KitePath.Builder().also { it.moveTo(number(e, "x1", 0.0, v.width, s), number(e, "y1", 0.0, v.height, s)); it.lineTo(number(e, "x2", 0.0, v.width, s), number(e, "y2", 0.0, v.height, s)) }.build())
            "polyline", "polygon" -> {
                val n = Shapes.numbers(e.attribute("points") ?: return null); if (n.size < 2) return null
                val b = KitePath.Builder(); for (i in 0 until n.size / 2) if (i == 0) b.moveTo(n[0], n[1]) else b.lineTo(n[2 * i], n[2 * i + 1])
                if (e.localName == "polygon") b.close(); PathFigure(b.build())
            }
            else -> null
        }
    }
    private fun rule(w: String) = if (w == "evenodd") FillRule.EvenOdd else FillRule.NonZero

    private fun draw(e: KiteElement, f: Figure, s: ComputedStyle, v: View) {
        if (!isSeen(s)) return
        val ruled = if (f is PathFigure) PathFigure(f.path, rule(s.word(if (v.clipOnly) Q.CLIP_RULE else Q.FILL_RULE))) else f
        if (v.clipOnly) { sink.add(Item.Fill(ruled, Ink.Flat(-1))); return }
        val b = RoundRect(f.left, f.top, f.right, f.bottom)
        val fill = if (e.localName == "line") null else ink(s[Q.FILL], s, b, e, v, s[Q.FILL_OPACITY].part(1.0))
        val stroke = ink(s[Q.STROKE], s, b, e, v, s[Q.STROKE_OPACITY].part(1.0))
        val pen = if (stroke == null) null else pen(s, v, e)
        for (step in order(s)) when (step) {
            0 -> if (fill != null) sink.add(Item.Fill(ruled, fill, s.word(Q.SHAPE_RENDERING) != "crispEdges" && s.word(Q.SHAPE_RENDERING) != "crispedges"))
            1 -> if (stroke != null && pen != null) sink.add(Item.Stroke(pathOf(f), pen, stroke, s[Q.VECTOR_EFFECT].spaceItems.any { it.isKeyword("non-scaling-stroke") }))
            else -> if (e.localName in MARKED) markers(e, f, s, v, fill, stroke)
        }
        hit(e, s, v, ruled, s[Q.FILL] != Keyword.NONE, s[Q.STROKE] != Keyword.NONE, s[Q.STROKE_WIDTH].length(v.diagonal))
    }
    private fun hit(e: KiteElement, s: ComputedStyle, v: View, f: Figure, isFilled: Boolean, isStroked: Boolean, pen: Double) {
        val hits = v.hits ?: return
        val p = s.word(Q.POINTER_EVENTS)
        if (p == "none" || (p == "auto" || p.startsWith("visible")) && !isSeen(s)) return
        val fills = when (p) { "stroke", "visiblestroke" -> false; "fill", "all", "visiblefill", "visible" -> true; else -> isFilled }
        val strokes = when (p) { "fill", "visiblefill" -> false; "stroke", "all", "visiblestroke", "visible" -> true; else -> isStroked }
        if (fills) hits.add(HitArea(v.target ?: e, f, sink.space, sink.clip))
        if (strokes && pen > 0) hits.add(HitArea(v.target ?: e, PathFigure(pathOf(f)), sink.space, sink.clip, pen))
    }
    private fun pathOf(f: Figure) = when (f) { is PathFigure -> f.path; is RoundRect -> f.toPath() }
    /** 0 for the fill, 1 for the stroke, 2 for the markers. */
    private fun order(s: ComputedStyle): List<Int> {
        val out = ArrayList<Int>(3)
        for (w in s[Q.PAINT_ORDER].spaceItems) when ((w as? Keyword)?.name) { "fill" -> out.add(0); "stroke" -> out.add(1); "markers" -> out.add(2) }
        for (i in 0..2) if (i !in out) out.add(i)
        return out
    }
    private fun pen(s: ComputedStyle, v: View, e: KiteElement): StrokeStyle? {
        val w = s[Q.STROKE_WIDTH].length(v.diagonal, 1.0)
        if (w <= 0) return null
        val total = e.attribute("pathLength")?.trim()?.toDoubleOrNull()?.takeIf { it > 0 }
        val k = if (total != null && s[Q.STROKE_DASHES] != Keyword.NONE) shape(e, s, v)?.let { Shapes.Track(pathOf(it)).length / total } ?: 1.0 else 1.0
        val d = s[Q.STROKE_DASHES].let { x -> if (x == Keyword.NONE) null else (if (x is ListValue) x.items.flatMap { it.spaceItems } else listOf(x)).map { it.length(v.diagonal) * k }.let { l -> if (l.size % 2 == 1) l + l else l }.toDoubleArray() }
        return StrokeStyle(w, when (s.word(Q.STROKE_CAP)) { "round" -> Cap.Round; "square" -> Cap.Square; else -> Cap.Butt }, when (s.word(Q.STROKE_JOIN)) { "round" -> Join.Round; "bevel" -> Join.Bevel; else -> Join.Miter },
            s.number(Q.STROKE_MITER, 4.0), d, s[Q.STROKE_OFFSET].length(v.diagonal) * k)
    }

    // ---- Inks ----

    private fun ink(paint: CssValue, s: ComputedStyle, b: RoundRect, e: KiteElement?, v: View, opacity: Double): Ink? {
        val o = opacity.coerceIn(0.0, 1.0)
        if (paint == Keyword.NONE) return null
        if (paint.isKeyword("context-fill")) return v.fill
        if (paint.isKeyword("context-stroke")) return v.stroke
        val url = paint as? UrlValue ?: (paint as? ListValue)?.items?.firstOrNull() as? UrlValue
        if (url != null) {
            val t = target(url, e)
            if (t != null) {
                val i = when (t.localName) { "linearGradient", "radialGradient" -> gradient(t, b, v, o); "pattern" -> pattern(t, b, v, o); else -> null }
                if (i != null) return if (i is Ink.Flat && i.argb ushr 24 == 0) null else i
                if (t.localName in SERVERS) return null
            }
            val rest = (paint as? ListValue)?.items?.getOrNull(1) ?: return null
            return ink(rest, s, b, e, v, opacity)
        }
        val c = s.color(paint)
        val argb = c.withAlpha(c.alpha * o).argb
        return if (argb ushr 24 == 0) null else Ink.Flat(argb)
    }
    private fun chain(e: KiteElement): List<KiteElement> { val out = arrayListOf(e); var x = e; while (out.size < 32) { x = href(x)?.let { target(it, x) } ?: break; if (x in out) break; out.add(x) }; return out }
    private fun affine(m: Matrix) = KiteMatrix(m.m[0], m.m[1], m.m[4], m.m[5], m.m[12], m.m[13])
    private fun gradient(e: KiteElement, b: RoundRect, v: View, opacity: Double): Ink? {
        val all = chain(e)
        val owner = all.firstOrNull { x -> x.children.any { it is KiteElement && it.localName == "stop" } } ?: return null
        val offsets = ArrayList<Double>(); val colors = ArrayList<Int>()
        for (k in owner.children) {
            if (k !is KiteElement || k.localName != "stop") continue
            val s = styles.shown(k) ?: continue
            val o = maxOf(number(k, "offset", 0.0, 1.0).coerceIn(0.0, 1.0), offsets.lastOrNull() ?: 0.0)
            val c = s.color(Q.STOP_COLOR)
            offsets.add(o); colors.add(c.withAlpha(c.alpha * s[Q.STOP_OPACITY].part(1.0) * opacity).argb)
        }
        if (offsets.size == 1) return Ink.Flat(colors[0])
        fun from(n: String): KiteElement? = all.firstOrNull { it.hasAttribute(n) && (it.localName == e.localName || n == "gradientUnits" || n == "gradientTransform" || n == "spreadMethod") }
        val isUser = from("gradientUnits")?.attribute("gradientUnits") == "userSpaceOnUse"
        if (!isUser && (b.width <= 0 || b.height <= 0)) return null
        val bw = if (isUser) v.width else 1.0; val bh = if (isUser) v.height else 1.0
        fun n(name: String, part: Double, base: Double) = from(name)?.let { number(it, name, part * base, base) } ?: (part * base)
        var m = if (isUser) KiteMatrix.IDENTITY else KiteMatrix(b.width, 0.0, 0.0, b.height, b.left, b.top)
        from("gradientTransform")?.let { t -> Matrix.of(styles.shown(t) ?: return@let null, 0.0, 0.0, 0.0, 0.0)?.let { affine(it) } ?: transformOf(t.attribute("gradientTransform")!!)?.let { affine(it) } }?.let { m = m.concat(it) }
        val spread = when (from("spreadMethod")?.attribute("spreadMethod")) { "repeat" -> Repeat.REPEAT; "reflect" -> Repeat.REFLECT; else -> Repeat.PAD }
        val stops = Ink.Stops(offsets.toDoubleArray(), colors.toIntArray())
        if (e.localName == "linearGradient") {
            val x0 = n("x1", 0.0, bw); val y0 = n("y1", 0.0, bh); val x1 = n("x2", 1.0, bw); val y1 = n("y2", 0.0, bh)
            if (x0 == x1 && y0 == y1) return Ink.Flat(colors.last())
            return Ink.Linear(x0, y0, x1, y1, stops, spread, m)
        }
        val d = if (isUser) v.diagonal else 1.0
        val cx = n("cx", 0.5, bw); val cy = n("cy", 0.5, bh); val r = n("r", 0.5, d)
        if (r <= 0) return Ink.Flat(colors.last())
        var fx = from("fx")?.let { number(it, "fx", cx, bw) } ?: cx; var fy = from("fy")?.let { number(it, "fy", cy, bh) } ?: cy; val fr = n("fr", 0.0, d)
        // A focus outside of the circle moves to its edge.
        val far = hypot(fx - cx, fy - cy); if (far > r * 0.999) { val k = r * 0.999 / far; fx = cx + (fx - cx) * k; fy = cy + (fy - cy) * k }
        return Ink.Radial(fx, fy, fr, cx, cy, r, stops, spread, m)
    }
    private val lists = HashMap<String, Matrix?>()
    /** The value of an attribute such as `gradientTransform`. */
    private fun transformOf(t: String): Matrix? = lists.getOrPut(t) {
        var rest = t.trim(); var m = Matrix.IDENTITY; var any = false
        while (rest.isNotEmpty()) {
            val open = rest.indexOf('('); val close = rest.indexOf(')'); if (open < 0 || close < open) break
            val a = Shapes.numbers(rest.substring(open + 1, close))
            m *= when (rest.substring(0, open).trim(' ', ',', '\n', '\t', '\r')) {
                "translate" -> Matrix.translate(a.getOrElse(0) { 0.0 }, a.getOrElse(1) { 0.0 }); "scale" -> Matrix.scale(a.getOrElse(0) { 1.0 }, a.getOrElse(1) { a.getOrElse(0) { 1.0 } })
                "rotate" -> { val x = a.getOrElse(1) { 0.0 }; val y = a.getOrElse(2) { 0.0 }; Matrix.translate(x, y) * Matrix.rotate(0.0, 0.0, 1.0, a.getOrElse(0) { 0.0 }) * Matrix.translate(-x, -y) }
                "skewX" -> Matrix.skew(a.getOrElse(0) { 0.0 }, 0.0); "skewY" -> Matrix.skew(0.0, a.getOrElse(0) { 0.0 })
                "matrix" -> if (a.size == 6) Matrix.flat(a[0], a[1], a[2], a[3], a[4], a[5]) else return@getOrPut null
                else -> return@getOrPut null
            }
            any = true; rest = rest.substring(close + 1).trim(' ', ',', '\n', '\t', '\r')
        }
        if (any) m else null
    }
    private fun pattern(e: KiteElement, b: RoundRect, v: View, opacity: Double): Ink? = follow(e, null) {
        val all = chain(e)
        val owner = all.firstOrNull { x -> x.children.any { it is KiteElement } } ?: return null
        fun from(n: String): KiteElement? = all.firstOrNull { it.hasAttribute(n) }
        val isUser = from("patternUnits")?.attribute("patternUnits") == "userSpaceOnUse"
        val bw = if (isUser) v.width else 1.0; val bh = if (isUser) v.height else 1.0
        fun n(name: String, base: Double) = from(name)?.let { number(it, name, 0.0, base) } ?: 0.0
        var x = n("x", bw); var y = n("y", bh); var w = n("width", bw); var h = n("height", bh)
        if (!isUser) { x = b.left + x * b.width; y = b.top + y * b.height; w *= b.width; h *= b.height }
        if (w <= 0 || h <= 0) return Ink.Flat(0)
        val vb = from("viewBox")?.let { box(it) }
        val m = if (vb != null) fit(vb, from("preserveAspectRatio")?.attribute("preserveAspectRatio"), w, h)
            else if (from("patternContentUnits")?.attribute("patternContentUnits") == "objectBoundingBox") Matrix.translate(b.left - x, b.top - y) * Matrix.scale(b.width, b.height) else Matrix.translate(-x, -y)
        val s = styles.shown(owner) ?: return null
        val chunks = sink.take {
            val clip = if (s.word(P.OVERFLOW_X) == "visible") null else ClipNode(null, null, RoundRect(0.0, 0.0, w, h))
            sink.at(SpaceNode.Transform(null, m), clip, if (opacity < 1) EffectNode(null, null, null, opacity) else null)
            val inner = View(v.width, v.height, null)
            TreeLoop.run { for (k in owner.children) if (k is KiteElement) nest { node(k, s, inner) } }
        }
        val t = from("patternTransform")?.let { transformOf(it.attribute("patternTransform")!!) }?.let { affine(it) }
        Ink.Tiles(VectorPicture(w, h, chunks), x, y, w, h, w, h, Scaling.SMOOTH, t)
    }

    // ---- Markers ----

    private fun markers(e: KiteElement, f: Figure, s: ComputedStyle, v: View, fill: Ink?, stroke: Ink?) {
        val a = s[Q.MARKER_START]; val m = s[Q.MARKER_MID]; val z = s[Q.MARKER_END]
        if (a == Keyword.NONE && m == Keyword.NONE && z == Keyword.NONE) return
        val list = Shapes.vertices(pathOf(f))
        for ((i, p) in list.withIndex()) {
            if (i == 0) marker(a, p, e, s, v, fill, stroke, true)
            if (i > 0 && i < list.size - 1) marker(m, p, e, s, v, fill, stroke, false)
            if (i == list.size - 1) marker(z, p, e, s, v, fill, stroke, false)
        }
    }
    private fun marker(value: CssValue, p: Shapes.Vertex, e: KiteElement, s: ComputedStyle, v: View, fill: Ink?, stroke: Ink?, isStart: Boolean) {
        val t = target(value, e) ?: return
        if (t.localName != "marker") return
        follow(t, Unit) {
            val w = number(t, "markerWidth", 3.0, v.width); val h = number(t, "markerHeight", 3.0, v.height)
            if (w <= 0 || h <= 0) return
            val orient = t.attribute("orient")?.trim()
            val angle = when (orient) { "auto" -> p.angle; "auto-start-reverse" -> if (isStart) p.angle + 180 else p.angle; null -> 0.0; else -> orient.removeSuffix("deg").toDoubleOrNull() ?: 0.0 }
            val unit = if (t.attribute("markerUnits") == "userSpaceOnUse") 1.0 else s[Q.STROKE_WIDTH].length(v.diagonal, 1.0)
            val view = viewBox(t, w, h)
            val vb = box(t)
            fun ref(n: String, start: Double, size: Double) = when (val r = t.attribute(n)?.trim()) { null, "left", "top" -> if (r == null) 0.0 else start; "center" -> start + size / 2; "right", "bottom" -> start + size; else -> number(t, n, 0.0, size) }
            val r = view.map(ref("refX", vb?.get(0) ?: 0.0, vb?.get(2) ?: w), ref("refY", vb?.get(1) ?: 0.0, vb?.get(3) ?: h)) ?: (0.0 to 0.0)
            val ms = styles.shown(t) ?: return
            val m = Matrix.translate(p.x, p.y) * Matrix.rotate(0.0, 0.0, 1.0, angle) * Matrix.scale(unit, unit) * Matrix.translate(-r.first, -r.second)
            val space = sink.space; val clip = sink.clip
            val base = SpaceNode.Transform(space, m)
            val c = if (ms.word(P.OVERFLOW_X) == "visible") clip else ClipNode(clip, base, RoundRect(0.0, 0.0, w, h))
            sink.at(SpaceNode.Transform(base, view), c, sink.effect)
            val (vw, vh) = viewSize(t, w, h)
            val inner = View(vw, vh, null, null, fill, stroke)
            TreeLoop.run { for (k in t.children) if (k is KiteElement) nest { node(k, ms, inner) } }
            sink.at(space, clip, sink.effect)
        }
    }

    // ---- Bounds ----

    /** The box around the filled shapes in [e], in its own space, or null for nothing. */
    fun bounds(e: KiteElement, s: ComputedStyle, w: Double, h: Double): RoundRect? = bounds(e, s, View(w, h, null))
    private fun bounds(e: KiteElement, s: ComputedStyle, v: View): RoundRect? {
        val out = doubleArrayOf(Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
        class Step(val e: KiteElement, val s: ComputedStyle, val m: Matrix, val v: View, val depth: Int)
        val stack = ArrayList<Step>(); stack.add(Step(e, s, Matrix.IDENTITY, v, 0))
        var steps = 0
        fun add(l: Double, t: Double, r: Double, b: Double, m: Matrix) { for (k in 0..3) { val p = m.map(if (k and 1 == 0) l else r, if (k and 2 == 0) t else b) ?: continue; out[0] = minOf(out[0], p.first); out[1] = minOf(out[1], p.second); out[2] = maxOf(out[2], p.first); out[3] = maxOf(out[3], p.second) } }
        while (stack.isNotEmpty() && steps++ < 100_000) {
            val x = stack.removeAt(stack.size - 1)
            fun kids(of: KiteElement, st: ComputedStyle, m: Matrix, w: View) { for (k in of.children) if (k is KiteElement && k.isSvg && k.localName !in HIDDEN) { val ks = styles.styleUnder(k, st); if (ks.word(P.DISPLAY) == "none") continue; stack.add(Step(k, ks, own(k, ks, w)?.let { m * it } ?: m, w, x.depth)) } }
            when (x.e.localName) {
                "g", "a", "switch" -> kids(x.e, x.s, x.m, x.v)
                "svg", "symbol" -> { val w = x.s[P.WIDTH].let { if (it == Keyword.AUTO) x.v.width else it.length(x.v.width) }; val h = x.s[P.HEIGHT].let { if (it == Keyword.AUTO) x.v.height else it.length(x.v.height) }
                    val sz = viewSize(x.e, w, h); if (x.e !== e) kids(x.e, x.s, x.m * Matrix.translate(x.s[Q.X].length(x.v.width), x.s[Q.Y].length(x.v.height)) * viewBox(x.e, w, h), x.v.with(sz.first, sz.second)) else kids(x.e, x.s, x.m, x.v) }
                "use" -> { val t = href(x.e)?.let { target(it, x.e) }; if (t != null && x.depth < 12 && t.isSvg && !t.contains(x.e)) { val ts = styles.styleUnder(t, x.s); val m = x.m * Matrix.translate(x.s[Q.X].length(x.v.width), x.s[Q.Y].length(x.v.height)); stack.add(Step(t, ts, own(t, ts, x.v)?.let { m * it } ?: m, x.v, x.depth + 1)) } }
                "image", "foreignObject" -> { val l = x.s[Q.X].length(x.v.width); val t = x.s[Q.Y].length(x.v.height); val p = source.picture(x.e); add(l, t, l + x.s[P.WIDTH].length(x.v.width, p?.width ?: 0.0), t + x.s[P.HEIGHT].length(x.v.height, p?.height ?: 0.0), x.m) }
                "text", "tspan" -> for (r in lay(x.e, x.s, x.v)) { val f = r.run.pick; add(r.x, r.y - f.face.ascent * f.size, r.x + r.run.width, r.y + f.face.descent * f.size, x.m * r.turn()) }
                else -> shape(x.e, x.s, x.v)?.let { f -> if (x.m === Matrix.IDENTITY || f is RoundRect) add(f.left, f.top, f.right, f.bottom, x.m) else (f as PathFigure).path.bounds(affine(x.m))?.let { add(it.minX, it.minY, it.maxX, it.maxY, Matrix.IDENTITY) } }
            }
        }
        return if (out[0] > out[2]) null else RoundRect(out[0], out[1], out[2], out[3])
    }
    private fun own(e: KiteElement, s: ComputedStyle, v: View): Matrix? = if (s.word(Q.TRANSFORM_BOX) == "view-box") Matrix.of(s, 0.0, 0.0, v.width, v.height) else transform(e, s, v)

    // ---- Text ----

    private class Letter(val c: Char, val e: KiteElement, val s: ComputedStyle) { var x: Double? = null; var y: Double? = null; var dx = 0.0; var dy = 0.0; var turn = 0.0; var path: KiteElement? = null; var isFirstOfPath = false }
    private class TextRun(val run: FontBook.Run, val s: ComputedStyle, val e: KiteElement, var x: Double, var y: Double, var angle: Double) {
        fun turn(): Matrix = if (angle == 0.0) Matrix.IDENTITY else Matrix.translate(x, y) * Matrix.rotate(0.0, 0.0, 1.0, angle) * Matrix.translate(-x, -y)
    }
    private fun lay(root: KiteElement, rootStyle: ComputedStyle, v: View): List<TextRun> {
        val letters = ArrayList<Letter>()
        class Step(val n: KiteNode, val s: ComputedStyle, val path: KiteElement?, val end: (() -> Unit)?)
        val stack = ArrayList<Step>(); stack.add(Step(root, rootStyle, null, null))
        val keep = root.getAttributeNS("http://www.w3.org/XML/1998/namespace", "space") == "preserve" || root.getAttribute("xml:space") == "preserve"
        while (stack.isNotEmpty()) {
            val x = stack.removeAt(stack.size - 1)
            if (x.end != null) { x.end.invoke(); continue }
            val n = x.n
            if (n is KiteText) {
                val e = n.parent as KiteElement
                val preserves = keep || x.s.word(P.WHITE_SPACE_COLLAPSE).let { it == "preserve" || it == "preserve-breaks" || it == "break-spaces" }
                for (c in n.data) {
                    val d = if (c == '\n' || c == '\t' || c == '\r') ' ' else c
                    if (d == ' ' && !preserves && (letters.isEmpty() || letters.last().c == ' ')) continue
                    letters.add(Letter(d, e, x.s).also { it.path = x.path })
                }
                continue
            }
            val e = n as? KiteElement ?: continue
            if (n !== root && e.localName !in TEXTS) continue
            val from = letters.size
            fun list(name: String, base: Double) = e.attribute(name)?.let { t -> t.trim().split(Regex("[\\s,]+")).filter { it.isNotEmpty() }.map { part(it, base, x.s) } }
            val ax = list("x", v.width); val ay = list("y", v.height); val dx = list("dx", v.width); val dy = list("dy", v.height); val turn = e.attribute("rotate")?.let { Shapes.numbers(it) }
            val path = if (e.localName == "textPath") e else x.path
            stack.add(Step(e, x.s, null) {
                // Lists of an inner element win, so they are set last to first only where nothing is set.
                for (i in from until letters.size) {
                    val l = letters[i]; val k = i - from
                    if (l.x == null) ax?.getOrNull(k)?.let { l.x = it }; if (l.y == null) ay?.getOrNull(k)?.let { l.y = it }
                    if (l.dx == 0.0) dx?.getOrNull(k)?.let { l.dx = it }; if (l.dy == 0.0) dy?.getOrNull(k)?.let { l.dy = it }
                    if (l.turn == 0.0 && !turn.isNullOrEmpty()) l.turn = turn.getOrElse(k) { turn.last() }
                }
                if (e.localName == "textPath" && from < letters.size) letters[from].isFirstOfPath = true
            })
            for (c in e.children.toList().asReversed()) { if (c is KiteText) stack.add(Step(c, x.s, path, null)) else if (c is KiteElement) { val cs = styles.styleUnder(c, x.s); if (cs.word(P.DISPLAY) != "none") stack.add(Step(c, cs, path, null)) } }
        }
        if (!keep && letters.isNotEmpty() && letters.last().c == ' ' && !letters.last().s.word(P.WHITE_SPACE_COLLAPSE).startsWith("preserve")) letters.removeAt(letters.size - 1)
        val out = ArrayList<TextRun>()
        var x = 0.0; var y = 0.0
        var i = 0; var chunk = 0; var chunkStart = 0.0
        fun anchor(end: Double) {
            if (chunk >= out.size) return
            val s = out[chunk].s
            val by = when (s.word(Q.TEXT_ANCHOR)) { "middle" -> (end - chunkStart) / 2; "end" -> end - chunkStart; else -> 0.0 } * (if (s.word(P.DIRECTION) == "rtl") -1 else 1) + if (s.word(P.DIRECTION) == "rtl" && s.word(Q.TEXT_ANCHOR) != "middle") (end - chunkStart) else 0.0
            if (by != 0.0) for (k in chunk until out.size) out[k].x -= by
            chunk = out.size
        }
        var path: KiteElement? = null; var track: Shapes.Track? = null; var along = 0.0; var side = 0.0
        while (i < letters.size) {
            val l = letters[i]
            if (l.path !== path || l.isFirstOfPath) {
                anchor(x); path = l.path
                val t = path?.let { p -> href(p)?.let { target(it, p) } }
                track = t?.let { shape(it, styles.shown(it) ?: return@let null, v)?.let { f -> Shapes.Track(affineOf(it)?.let { m -> pathOf(f).transformed(m) } ?: pathOf(f)) } }
                if (track != null) { along = path!!.attribute("startOffset")?.let { part(it.trim(), track!!.length, l.s) } ?: 0.0; side = 0.0
                    val all = letters.subList(i, letters.size).takeWhile { it.path === path }; val w = all.groupRuns().sumOf { g -> width(g) }
                    when (l.s.word(Q.TEXT_ANCHOR)) { "middle" -> along -= w / 2; "end" -> along -= w } }
                chunkStart = x
            }
            if (l.path == null && (l.x != null || l.y != null)) { anchor(x); l.x?.let { x = it }; l.y?.let { y = it }; chunkStart = x }
            if (l.path != null) { along += l.dx; side += l.dy } else { x += l.dx; y += l.dy }
            // Letters stay together as long as nothing moves or turns one of them.
            var j = i + 1
            val isAlone = l.turn != 0.0 || track != null
            val spacing = l.s[P.LETTER_SPACING].length(l.s.fontSize); val words = l.s[P.WORD_SPACING].length(l.s.fontSize)
            if (l.c.isHighSurrogate() && j < letters.size) j++
            while (j < letters.size && !isAlone && spacing == 0.0) { val n = letters[j]; if (n.s !== l.s || n.x != null || n.y != null || n.dx != 0.0 || n.dy != 0.0 || n.turn != 0.0 || n.path !== l.path || words != 0.0 && letters[j - 1].c == ' ') break; j++ }
            val t = CharArray(j - i) { letters[i + it].c }.concatToString()
            val shift = baseline(l.s)
            for (r in fonts.runs(l.s, t, l.s.word(P.DIRECTION) == "rtl", null, true)) {
                if (track != null) {
                    val p = track.point(along + r.width / 2)
                    if (p != null) { val a = p.third * PI / 180; val back = r.width / 2; val up = side + shift; out.add(TextRun(r, l.s, l.e, p.first - cos(a) * back - sin(a) * up, p.second - sin(a) * back + cos(a) * up, p.third + l.turn)) }
                    along += r.width
                } else if (l.path == null) { out.add(TextRun(r, l.s, l.e, x, y + shift, l.turn)); x += r.width }
            }
            val more = spacing + if (l.c == ' ' && j == i + 1 || t.endsWith(' ')) words else 0.0
            x += more; along += more
            if (track != null) chunk = out.size
            i = j
        }
        anchor(x)
        // `textLength` moves the letters apart, or makes them wider.
        val want = root.attribute("textLength")?.let { part(it.trim(), v.width, rootStyle) }
        if (want != null && want > 0 && out.isNotEmpty() && out.all { it.angle == 0.0 }) {
            val start = out.minOf { it.x }; val now = out.maxOf { it.x + it.run.width } - start
            if (now > 0 && out.size > 1 && root.attribute("lengthAdjust") != "spacingAndGlyphs") for ((k, r) in out.withIndex()) r.x += (want - now) * k / (out.size - 1)
        }
        return out
    }
    private fun affineOf(e: KiteElement): KiteMatrix? = styles.shown(e)?.let { Matrix.of(it, 0.0, 0.0, 0.0, 0.0) }?.let { affine(it) }
    private fun List<Letter>.groupRuns(): List<List<Letter>> { val out = ArrayList<List<Letter>>(); var a = 0; for (i in 1..size) if (i == size || this[i].s !== this[a].s) { out.add(subList(a, i)); a = i }; return out }
    private fun width(l: List<Letter>) = fonts.runs(l[0].s, CharArray(l.size) { l[it].c }.concatToString(), isDrawing = true).sumOf { it.width } + l.size * l[0].s[P.LETTER_SPACING].length(l[0].s.fontSize)
    private fun part(t: String, base: Double, s: ComputedStyle): Double { if (t.endsWith("%")) return (t.dropLast(1).toDoubleOrNull() ?: 0.0) * base / 100; return t.toDoubleOrNull() ?: styles.length(t) ?: (t.removeSuffix("em").toDoubleOrNull()?.times(s.fontSize)) ?: 0.0 }
    private fun baseline(s: ComputedStyle): Double {
        val f = fonts.runs(s, "x", isDrawing = true).firstOrNull()?.pick ?: return 0.0
        val a = f.face.ascent * f.size; val d = f.face.descent * f.size
        val word = s.word(Q.ALIGNMENT_BASELINE).takeIf { it != "auto" && it != "baseline" && it != "" } ?: s.word(Q.BASELINE)
        val by = when (word) { "middle" -> s.fontSize * 0.25; "central" -> (a - d) / 2; "hanging" -> a * 0.8; "text-before-edge", "text-top" -> a; "text-after-edge", "text-bottom", "ideographic" -> -d; "mathematical" -> a / 2; else -> 0.0 }
        val shift = s[Q.BASELINE_SHIFT]
        return by - if (shift.isKeyword("super")) s.fontSize * 0.4 else if (shift.isKeyword("sub")) -s.fontSize * 0.2 else shift.length(s.fontSize)
    }
    private fun text(e: KiteElement, s: ComputedStyle, v: View) {
        val runs = lay(e, s, v)
        if (runs.isEmpty()) return
        val b = bounds(e, s, v) ?: return
        for (r in runs) {
            val q = r.s
            if (!isSeen(q)) continue
            val f = r.run.pick; val g = r.run.shape
            val fill = if (v.clipOnly) Ink.Flat(-1) else ink(q[Q.FILL], q, b, r.e, v, q[Q.FILL_OPACITY].part(1.0))
            val stroke = if (v.clipOnly) null else ink(q[Q.STROKE], q, b, r.e, v, q[Q.STROKE_OPACITY].part(1.0))
            val space = sink.space
            if (r.angle != 0.0) sink.at(SpaceNode.Transform(space, r.turn()), sink.clip, sink.effect)
            val xs = DoubleArray(g.glyphs.size) { r.x + g.x[it] * f.size }; val ys = DoubleArray(g.glyphs.size) { r.y - g.y[it] * f.size }
            fun item(i: Ink, p: StrokeStyle?) = Item.Glyphs(f.face, f.size, g.glyphs, xs, ys, i, 0, f.isFakeItalic, if (f.isFakeBold) f.size / 24 else 0.0, p, if (p == null) g.text else "")
            for (step in order(q)) if (step == 0) { if (fill != null) sink.add(item(fill, null)) } else if (step == 1 && stroke != null) pen(q, v, e)?.let { sink.add(item(stroke, it)) }
            if (fill != null) for (w in q[Q.LINE].spaceItems) {
                val t = maxOf(1.0, f.size / 12); val at = when ((w as? Keyword)?.name) { "underline" -> r.y + f.face.descent * f.size * 0.45; "overline" -> r.y - f.face.ascent * f.size; "line-through" -> r.y - f.face.ascent * f.size / 3; else -> continue }
                sink.add(Item.Fill(RoundRect(r.x, at, r.x + r.run.width, at + t), fill))
            }
            hit(r.e, q, v, RoundRect(r.x, r.y - f.face.ascent * f.size, r.x + r.run.width, r.y + f.face.descent * f.size), true, false, 0.0)
            if (r.angle != 0.0) sink.at(space, sink.clip, sink.effect)
        }
    }

    // ---- For CSS ----

    /** The mask for a value of `clip-path`, or null when it cuts nothing. */
    fun clipPath(value: CssValue, s: ComputedStyle, a: BoxPainter.Areas, e: KiteElement?): MaskNode? = clipPath(value, s, a, e, null)
    private fun clipPath(value: CssValue, s: ComputedStyle, a: BoxPainter.Areas, e: KiteElement?, v: View?): MaskNode? {
        val space = sink.space
        if (value is UrlValue) {
            val t = target(value, e) ?: return null
            if (t.localName != "clipPath" || !t.isSvg) return null
            return clipElement(t, a.border, v ?: View(a.border.width, a.border.height, null), if (v == null) a.border else null)
        }
        val items = value.spaceItems
        val f = items.firstNotNullOfOrNull { it as? FunctionValue }
        val word = items.firstNotNullOfOrNull { (it as? Keyword)?.name } ?: "border-box"
        val b = if (v != null && word == "view-box") RoundRect(0.0, 0.0, v.width, v.height) else a.of(if (word == "margin-box" || word == "stroke-box" || word == "view-box") "border-box" else if (word == "fill-box") "content-box" else word)
        val figure = if (f == null) b else Shapes.basic(f, b.left, b.top, b.width, b.height) ?: return null
        return MaskNode(listOf(Chunk(space, null, null, listOf(Item.Fill(figure, Ink.Flat(-1))))), false)
    }
    private fun clipElement(t: KiteElement, b: RoundRect, v: View, cssBox: RoundRect?): MaskNode? = follow(t, null) {
        val s = styles.shown(t) ?: return null
        val space = sink.space
        val isBox = t.attribute("clipPathUnits") == "objectBoundingBox"
        val base = if (isBox) Matrix.translate(b.left, b.top) * Matrix.scale(b.width, b.height) else if (cssBox != null) Matrix.translate(cssBox.left, cssBox.top) else null
        val own = Matrix.of(s, 0.0, 0.0, v.width, v.height)
        val m = if (base == null) own else if (own == null) base else base * own
        val chunks = sink.take {
            val inner = if (m == null) space else SpaceNode.Transform(space, m)
            sink.at(inner, null, null)
            val w = View(v.width, v.height, null, clipOnly = true)
            for (k in t.children) {
                if (k !is KiteElement || !k.isSvg || k.localName !in CLIPS) continue
                val ks = styles.styleUnder(k, s)
                val more = if (ks[Q.CLIP_PATH] != Keyword.NONE) { val kb = bounds(k, ks, w) ?: RoundRect(0.0, 0.0, 0.0, 0.0); clipPath(ks[Q.CLIP_PATH], ks, BoxPainter.Areas(kb, kb, kb), k, w) } else null
                sink.at(inner, null, if (more != null) EffectNode(null, inner, null, mask = more) else null)
                TreeLoop.run { with(this) { nest { node(k, s, w) } } }
            }
        }
        val next = if (s[Q.CLIP_PATH] != Keyword.NONE) clipPath(s[Q.CLIP_PATH], s, BoxPainter.Areas(b, b, b), t, v) else null
        MaskNode(chunks, false, next)
    }

    /** The mask of a `mask` element, or null when [url] means something else. */
    fun mask(url: UrlValue, b: RoundRect, e: KiteElement?): MaskNode? = mask(url, b, e, null)
    private fun mask(url: UrlValue, b: RoundRect, e: KiteElement?, v0: View?): MaskNode? {
        val t = target(url, e) ?: return null
        if (t.localName != "mask" || !t.isSvg) return null
        val v = v0 ?: View(b.width, b.height, null)
        return follow(t, null) {
            val s = styles.shown(t) ?: return null
            val isUser = t.attribute("maskUnits") == "userSpaceOnUse"
            val ox = if (v0 == null) b.left else 0.0; val oy = if (v0 == null) b.top else 0.0
            val area = if (isUser) RoundRect(ox + number(t, "x", -0.1 * v.width, v.width), oy + number(t, "y", -0.1 * v.height, v.height), 0.0, 0.0).let { RoundRect(it.left, it.top, it.left + number(t, "width", 1.2 * v.width, v.width), it.top + number(t, "height", 1.2 * v.height, v.height)) }
                else RoundRect(b.left + number(t, "x", -0.1, 1.0) * b.width, b.top + number(t, "y", -0.1, 1.0) * b.height, 0.0, 0.0).let { RoundRect(it.left, it.top, it.left + number(t, "width", 1.2, 1.0) * b.width, it.top + number(t, "height", 1.2, 1.0) * b.height) }
            val space = sink.space
            val m = if (t.attribute("maskContentUnits") == "objectBoundingBox") Matrix.translate(b.left, b.top) * Matrix.scale(b.width, b.height) else if (v0 == null) Matrix.translate(ox, oy) else null
            val chunks = sink.take {
                sink.at(if (m == null) space else SpaceNode.Transform(space, m), ClipNode(null, space, area), null)
                val w = View(v.width, v.height, null)
                TreeLoop.run { for (k in t.children) if (k is KiteElement) nest { node(k, s, w) } }
            }
            val next = if (s[Q.MASK_IMAGE] != Keyword.NONE) (s[Q.MASK_IMAGE].commaItems[0] as? UrlValue)?.let { mask(it, b, t, v0) } else null
            MaskNode(chunks, s.word(Q.MASK_TYPE) != "alpha", next)
        }
    }

    fun filters(value: CssValue, s: ComputedStyle, b: RoundRect): List<Filter> = if (value == Keyword.NONE) emptyList() else filters(value, s, b, null, null)
    private fun filters(value: CssValue, s: ComputedStyle, b: RoundRect, e: KiteElement?, v: View?): List<Filter> {
        val out = ArrayList<Filter>()
        for (x in value.spaceItems) {
            if (x is UrlValue) { val t = target(x, e) ?: continue; if (t.localName == "filter") out.add(graph(t, b, v ?: View(b.width, b.height, null)) ?: continue); continue }
            val f = x as? FunctionValue ?: continue
            val a = f.argument
            val n = if (a == null) 1.0 else a.part(1.0)
            fun mix(k: Double, r: DoubleArray) = Filter.Colors(DoubleArray(20) { i -> val row = i / 5; val c = i % 5; if (row == 3 || c > 2) (if (row == c) 1.0 else 0.0) else r[row * 3 + c] * k + (if (row == c) 1 - k else 0.0) })
            fun line(k: Double, d: Double, alpha: Double = 1.0) = Filter.Colors(doubleArrayOf(k, 0.0, 0.0, 0.0, d, 0.0, k, 0.0, 0.0, d, 0.0, 0.0, k, 0.0, d, 0.0, 0.0, 0.0, alpha, 0.0))
            when (f.name) {
                "blur" -> { val r = a.length(0.0); if (r > 0) out.add(Filter.Blur(r)) }
                "brightness" -> out.add(line(maxOf(0.0, n), 0.0)); "contrast" -> out.add(line(maxOf(0.0, n), 0.5 - 0.5 * maxOf(0.0, n)))
                "invert" -> { val k = n.coerceIn(0.0, 1.0); out.add(line(1 - 2 * k, k)) }
                "opacity" -> out.add(line(1.0, 0.0, n.coerceIn(0.0, 1.0)))
                "grayscale" -> out.add(mix(n.coerceIn(0.0, 1.0), GRAY)); "saturate" -> out.add(mix(1 - maxOf(0.0, n), GRAY)); "sepia" -> out.add(mix(n.coerceIn(0.0, 1.0), SEPIA))
                "hue-rotate" -> out.add(Filter.Colors(hue(a.length(0.0))))
                "drop-shadow" -> {
                    val i = a?.spaceItems ?: continue
                    val l = i.filter { it is Dimension || it is CalcValue || it is NumberValue }.map { it.length(0.0) }
                    val c = i.firstOrNull { !(it is Dimension || it is CalcValue || it is NumberValue) }
                    if (l.size >= 2) out.add(Filter.Shadow(l[0], l[1], l.getOrElse(2) { 0.0 }, if (c == null) s.textColor.argb else s.color(c).argb))
                }
            }
        }
        return out
    }
    private fun hue(deg: Double): DoubleArray {
        val c = cos(deg * PI / 180); val s = sin(deg * PI / 180)
        return doubleArrayOf(0.213 + c * 0.787 - s * 0.213, 0.715 - c * 0.715 - s * 0.715, 0.072 - c * 0.072 + s * 0.928, 0.0, 0.0, 0.213 - c * 0.213 + s * 0.143, 0.715 + c * 0.285 + s * 0.140, 0.072 - c * 0.072 - s * 0.283, 0.0, 0.0,
            0.213 - c * 0.213 - s * 0.787, 0.715 - c * 0.715 + s * 0.715, 0.072 + c * 0.928 + s * 0.072, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)
    }

    private fun graph(t: KiteElement, b: RoundRect, v: View): Filter.Graph? = follow(t, null) {
        val isUser = t.attribute("filterUnits") == "userSpaceOnUse"
        val byBox = t.attribute("primitiveUnits") == "objectBoundingBox"
        fun span(e: KiteElement, inBox: Boolean, x: Double, y: Double, w: Double, h: Double, isDefault: Boolean): RoundRect {
            fun one(n: String, d: Double, start: Double, size: Double, base: Double, isPlace: Boolean): Double {
                if (!e.hasAttribute(n)) return if (isDefault) d else if (inBox) (if (isPlace) start else 0.0) + d * size else d * base
                return if (inBox) (if (isPlace) start else 0.0) + number(e, n, 0.0, 1.0) * size else number(e, n, 0.0, base)
            }
            val l = one("x", x, b.left, b.width, v.width, true); val tp = one("y", y, b.top, b.height, v.height, true)
            return RoundRect(l, tp, l + one("width", w, 0.0, b.width, v.width, false), tp + one("height", h, 0.0, b.height, v.height, false))
        }
        val area = span(t, !isUser, -0.1, -0.1, 1.2, 1.2, false)
        val steps = ArrayList<FilterStep>(); val names = HashMap<String, Int>()
        for (k in t.children) {
            if (k !is KiteElement || !k.isSvg) continue
            val s = styles.shown(k) ?: continue
            fun input(n: String): Int = when (val w = k.attribute(n)?.trim()) { null, "" -> if (steps.isEmpty()) FilterStep.SOURCE else steps.size - 1; "SourceGraphic" -> FilterStep.SOURCE; "SourceAlpha" -> FilterStep.SOURCE_ALPHA; "BackgroundImage", "BackgroundAlpha", "FillPaint", "StrokePaint" -> FilterStep.NOTHING; else -> names[w] ?: if (steps.isEmpty()) FilterStep.SOURCE else steps.size - 1 }
            fun n(name: String, d: Double) = k.attribute(name)?.trim()?.toDoubleOrNull() ?: d
            fun two(name: String, d: Double): Pair<Double, Double> { val l = k.attribute(name)?.let { Shapes.numbers(it) } ?: emptyList(); val a = l.getOrElse(0) { d }; return a to l.getOrElse(1) { a } }
            val sx = if (byBox) b.width else 1.0; val sy = if (byBox) b.height else 1.0
            val op: FilterOp = when (k.localName) {
                "feGaussianBlur" -> { val d = two("stdDeviation", 0.0); FilterOp.Blur(d.first * sx, d.second * sy) }
                "feOffset" -> FilterOp.Offset(n("dx", 0.0) * sx, n("dy", 0.0) * sy)
                "feDropShadow" -> { val d = two("stdDeviation", 2.0); FilterOp.DropShadow(n("dx", 2.0) * sx, n("dy", 2.0) * sy, d.first * sx, d.second * sy, flood(s)) }
                "feFlood" -> FilterOp.Flood(flood(s))
                "feBlend" -> FilterOp.Blend(BoxPainter.blendOf(k.attribute("mode") ?: "normal"))
                "feComposite" -> FilterOp.Composite(k.attribute("operator") ?: "over", n("k1", 0.0), n("k2", 0.0), n("k3", 0.0), n("k4", 0.0))
                "feMerge" -> FilterOp.Merge
                "feTile" -> FilterOp.Tile
                "feColorMatrix" -> FilterOp.Colors(matrixOf(k))
                "feComponentTransfer" -> FilterOp.Transfer(listOf("feFuncR", "feFuncG", "feFuncB", "feFuncA").map { f -> table(k.children.lastOrNull { it is KiteElement && it.localName == f } as KiteElement?) })
                "feMorphology" -> { val r = two("radius", 0.0); FilterOp.Morph(k.attribute("operator") == "dilate", r.first * sx, r.second * sy) }
                "feConvolveMatrix" -> { val o = two("order", 3.0); val m = Shapes.numbers(k.attribute("kernelMatrix") ?: ""); val ox = o.first.toInt(); val oy = o.second.toInt()
                    if (ox < 1 || oy < 1 || m.size != ox * oy) FilterOp.Flood(0) else FilterOp.Convolve(ox, oy, m.toDoubleArray(), n("divisor", 0.0).let { d -> if (d == 0.0) m.sum().let { if (it == 0.0) 1.0 else it } else d }, n("bias", 0.0), n("targetX", (ox / 2).toDouble()).toInt(), n("targetY", (oy / 2).toDouble()).toInt(), k.attribute("edgeMode") ?: "duplicate", k.attribute("preserveAlpha") == "true") }
                "feTurbulence" -> { val f = two("baseFrequency", 0.0); FilterOp.Turbulence(f.first, f.second, n("numOctaves", 1.0).toInt().coerceIn(0, 12), n("seed", 0.0), k.attribute("type") == "fractalNoise", k.attribute("stitchTiles") == "stitch") }
                "feDisplacementMap" -> FilterOp.Displace(n("scale", 0.0) * sx, "RGBA".indexOf(k.attribute("xChannelSelector") ?: "A").coerceAtLeast(0), "RGBA".indexOf(k.attribute("yChannelSelector") ?: "A").coerceAtLeast(0))
                "feDiffuseLighting", "feSpecularLighting" -> {
                    val l = k.children.firstOrNull { it is KiteElement && it.localName in LIGHTS } as KiteElement?
                    if (l == null) FilterOp.Flood(0) else { fun g(a: String, d: Double = 0.0) = l.attribute(a)?.trim()?.toDoubleOrNull() ?: d
                        val light = when (l.localName) { "feDistantLight" -> FilterOp.Light(0, doubleArrayOf(g("azimuth"), g("elevation"))); "fePointLight" -> FilterOp.Light(1, doubleArrayOf(g("x"), g("y"), g("z"))); else -> FilterOp.Light(2, doubleArrayOf(g("x"), g("y"), g("z"), g("pointsAtX"), g("pointsAtY"), g("pointsAtZ"), g("specularExponent", 1.0), g("limitingConeAngle", Double.NaN))) }
                        val isDiffuse = k.localName == "feDiffuseLighting"
                        FilterOp.Lighting(isDiffuse, n("surfaceScale", 1.0), if (isDiffuse) n("diffuseConstant", 1.0) else n("specularConstant", 1.0), n("specularExponent", 1.0), s.color(Q.LIGHTING).argb, light) }
                }
                "feImage" -> {
                    val inside = href(k)?.let { target(it, k) }
                    if (inside != null) { val space = sink.space; val chunks = sink.take { sink.at(space, null, null); TreeLoop.run { with(this) { nest { node(inside, styles.shown(inside.parentElement ?: inside) ?: s, View(v.width, v.height, null)) } } } }; FilterOp.Drawing(chunks) }
                    else { val p = source.picture(k)?.at(300.0, 150.0); val a = span(k, byBox, area.left, area.top, area.width, area.height, true); val space = sink.space
                        if (p == null) FilterOp.Flood(0) else { val iw = if (p.width > 0) p.width else a.width; val ih = if (p.height > 0) p.height else a.height
                            FilterOp.Drawing(listOf(Chunk(SpaceNode.Transform(space, Matrix.translate(a.left, a.top) * fit(doubleArrayOf(0.0, 0.0, iw, ih), k.attribute("preserveAspectRatio"), a.width, a.height)), null, null, listOf(Item.Image(p, 0.0, 0.0, iw, ih, RoundRect(0.0, 0.0, iw, ih), Scaling.SMOOTH))))) } }
                }
                else -> continue
            }
            val inputs = when (k.localName) { "feMerge" -> k.children.filter { it is KiteElement && it.localName == "feMergeNode" }.map { m -> when (val w = (m as KiteElement).attribute("in")?.trim()) { null, "" -> steps.size - 1; "SourceGraphic" -> FilterStep.SOURCE; "SourceAlpha" -> FilterStep.SOURCE_ALPHA; else -> names[w] ?: (steps.size - 1) } }.toList().toIntArray()
                "feBlend", "feComposite", "feDisplacementMap" -> intArrayOf(input("in"), input("in2")); "feFlood", "feTurbulence", "feImage" -> IntArray(0); else -> intArrayOf(input("in")) }
            val own = if (k.hasAttribute("x") || k.hasAttribute("y") || k.hasAttribute("width") || k.hasAttribute("height")) span(k, byBox, area.left, area.top, area.width, area.height, true) else null
            steps.add(FilterStep(op, inputs, own, s.word(Q.FILTER_COLORS) != "srgb"))
            k.attribute("result")?.trim()?.takeIf { it.isNotEmpty() }?.let { names[it] = steps.size - 1 }
        }
        Filter.Graph(steps, area)
    }
    private fun flood(s: ComputedStyle): Int { val c = s.color(Q.FLOOD_COLOR); return c.withAlpha(c.alpha * s[Q.FLOOD_OPACITY].part(1.0)).argb }
    private fun matrixOf(e: KiteElement): DoubleArray {
        val v = Shapes.numbers(e.attribute("values") ?: "")
        val id = DoubleArray(20) { if (it % 6 == 0) 1.0 else 0.0 }
        return when (e.attribute("type") ?: "matrix") {
            "saturate" -> { val k = 1 - (v.firstOrNull() ?: 1.0); DoubleArray(20) { i -> val r = i / 5; val c = i % 5; if (r == 3 || c > 2) id[i] else GRAY[r * 3 + c] * k + (if (r == c) 1 - k else 0.0) } }
            "hueRotate" -> hue(v.firstOrNull() ?: 0.0)
            "luminanceToAlpha" -> DoubleArray(20).also { it[15] = 0.2125; it[16] = 0.7154; it[17] = 0.0721 }
            else -> if (v.size == 20) v.toDoubleArray() else id
        }
    }
    private fun table(e: KiteElement?): DoubleArray? {
        if (e == null) return null
        fun n(name: String, d: Double) = e.attribute(name)?.trim()?.toDoubleOrNull() ?: d
        val t = Shapes.numbers(e.attribute("tableValues") ?: "")
        return DoubleArray(256) { i ->
            val c = i / 255.0
            when (e.attribute("type")) {
                "table" -> if (t.isEmpty()) c else if (t.size == 1) t[0] else { val k = minOf(t.size - 2, (c * (t.size - 1)).toInt()); t[k] + (c * (t.size - 1) - k) * (t[k + 1] - t[k]) }
                "discrete" -> if (t.isEmpty()) c else t[minOf(t.size - 1, (c * t.size).toInt())]
                "linear" -> n("slope", 1.0) * c + n("intercept", 0.0)
                "gamma" -> n("amplitude", 1.0) * c.pow(n("exponent", 1.0)) + n("offset", 0.0)
                else -> c
            }.coerceIn(0.0, 1.0)
        }
    }

    private companion object {
        val HIDDEN = setOf("defs", "linearGradient", "radialGradient", "symbol", "clipPath", "mask", "marker", "pattern", "filter", "title", "desc", "metadata", "style", "script", "stop", "foreignObject")
        val SERVERS = setOf("linearGradient", "radialGradient", "pattern")
        val MARKED = setOf("path", "line", "polyline", "polygon")
        val TEXTS = setOf("tspan", "textPath", "a", "tref")
        val CLIPS = setOf("path", "rect", "circle", "ellipse", "line", "polyline", "polygon", "text", "use")
        val LIGHTS = setOf("feDistantLight", "fePointLight", "feSpotLight")
        val GRAY = doubleArrayOf(0.2126, 0.7152, 0.0722, 0.2126, 0.7152, 0.0722, 0.2126, 0.7152, 0.0722)
        val SEPIA = doubleArrayOf(0.393, 0.769, 0.189, 0.349, 0.686, 0.168, 0.272, 0.534, 0.131)
    }
}

/** The drawing of an SVG file for a place of [width] by [height]. */
@io.github.yuroyami.kiteweb.base.InternalKiteWebApi
public fun drawSvg(styles: StyleTree, fonts: FontBook, width: Double, height: Double, scale: Double = 1.0, source: PaintSource = object : PaintSource {}): List<Chunk> {
    val sink = Sink(scale)
    styles.document.documentElement?.let { SvgPainter(sink, source, styles, fonts).picture(it, width, height) }
    return sink.finish()
}
