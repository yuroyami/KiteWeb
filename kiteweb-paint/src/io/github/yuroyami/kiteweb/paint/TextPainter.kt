package io.github.yuroyami.kiteweb.paint

import io.github.yuroyami.kitecanvas.vector.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.layout.*
import kotlin.math.*

/** Draws the text of lines with its shadows, lines and marks. */
internal class TextPainter(private val sink: Sink, private val fonts: FontBook, private val outlines: GlyphCache) {
    /** A box whose `text-decoration` goes on to the text inside of it. */
    class Lines(val box: LayoutBox, val outer: Lines?)
    private val lines = HashMap<LayoutBox, Lines?>()

    fun linesOf(text: LayoutBox): Lines? {
        val path = ArrayList<LayoutBox>()
        var b = text.parent
        while (b != null && b !in lines) { path.add(b); b = if (b.isFloat || b.isOutOfFlow || b.isAtomic) null else b.parent }
        var l = if (b == null) null else lines[b]
        for (x in path.asReversed()) { if (x.css[Q.LINE] != Keyword.NONE) l = Lines(x, l); lines[x] = l }
        return l
    }

    private class Place(val glyphs: IntArray, val xs: DoubleArray, val ys: DoubleArray, val turns: Int)

    private fun place(f: TextFragment, x: Double, y: Double): Place? {
        val s = f.shape ?: return null; val p = f.pick ?: return null
        val n = s.glyphs.size
        val text = f.blockText
        // What letter-spacing and justified text add before each character.
        var extra: DoubleArray? = null
        if (f.letterSpace != 0.0 || f.wordSpace != 0.0 || f.spread != 0.0) {
            extra = DoubleArray(s.text.length + 1)
            var e = 0.0
            for (i in 0 until s.text.length) {
                extra[i] = e
                if (f.letterSpace != 0.0 && s.isStart[i]) e += f.letterSpace
                val c = text.getOrElse(f.start + i) { ' ' }
                if (c == ' ' || c == '\u00A0') e += f.wordSpace + f.spread
            }
            extra[s.text.length] = e
        }
        fun by(g: Int): Double { val a = extra ?: return 0.0; var c = s.starts[g]; if (c < 0) { var k = g; while (k > 0 && s.starts[k] < 0) k--; c = maxOf(0, s.starts[k]) }; return if (s.isRtl) a[s.text.length] - a[c] else a[c] }
        val xs = DoubleArray(n); val ys = DoubleArray(n)
        val w = f.width.toPx(); val h = f.height.toPx(); val base = f.baseline.toPx()
        when (f.orientation) {
            Orientation.HORIZONTAL -> { for (g in 0 until n) { xs[g] = x + s.x[g] * p.size + by(g); ys[g] = y + base - s.y[g] * p.size }; return Place(s.glyphs, xs, ys, 0) }
            Orientation.TURNED -> { val bx = x + w - base; for (g in 0 until n) { xs[g] = bx + s.y[g] * p.size; ys[g] = y + s.x[g] * p.size + by(g) }; return Place(s.glyphs, xs, ys, 1) }
            Orientation.TURNED_LEFT -> { val bx = x + base; for (g in 0 until n) { xs[g] = bx - s.y[g] * p.size; ys[g] = y + h - s.x[g] * p.size - by(g) }; return Place(s.glyphs, xs, ys, 3) }
            Orientation.UPRIGHT -> {
                var at = y
                for (g in 0 until n) {
                    val v = p.face.verticalAdvance(s.glyphs[g]) * p.size; val a = s.advances[g] * p.size
                    xs[g] = x + w / 2 - a / 2 + 0.0
                    ys[g] = at + (v - (p.face.ascent + p.face.descent) * p.size) / 2 + p.face.ascent * p.size
                    if (s.advances[g] != 0f) at += v + f.letterSpace
                }
                return Place(s.glyphs, xs, ys, 0)
            }
        }
    }
    private fun glyphs(f: TextFragment, p: Place, ink: Ink, sigma: Double = 0.0, dx: Double = 0.0, dy: Double = 0.0, stroke: StrokeStyle? = null): Item.Glyphs {
        val k = f.pick!!
        val moved = dx != 0.0 || dy != 0.0
        return Item.Glyphs(k.face, k.size, p.glyphs, if (moved) DoubleArray(p.xs.size) { p.xs[it] + dx } else p.xs, if (moved) DoubleArray(p.ys.size) { p.ys[it] + dy } else p.ys, ink, p.turns, k.isFakeItalic, if (k.isFakeBold) k.size / 24 + 0.0 else 0.0, stroke, if (sigma == 0.0 && !moved) f.shape!!.text else "", sigma)
    }

    /** The text with its lines, all in [ink], for backgrounds that show through text. */
    fun plain(f: TextFragment, x: Double, y: Double, lineBase: Double, ink: Ink) { inkOver = ink; text(f, x, y, lineBase, null); inkOver = null }
    private var inkOver: Ink? = null
    private fun flat(argb: Int): Ink = inkOver ?: Ink.Flat(argb)

    /** The text [f] at ([x], [y]). [lineBase] is the baseline of its line, across the line. */
    fun text(f: TextFragment, x: Double, y: Double, lineBase: Double, selected: IntRange?) {
        val s = f.css
        if (s.word(P.VISIBILITY).let { it == "hidden" || it == "collapse" }) return
        if (f.pick?.isHidden == true) return
        val isVertical = f.orientation != Orientation.HORIZONTAL
        val w = f.width.toPx(); val h = f.height.toPx()
        val from = if (isVertical) y else x; val length = if (isVertical) h else w
        val color = s[Q.TEXT_FILL].let { if (it == Keyword.CURRENT_COLOR) s.textColor else s.color(it) }.argb
        val p = place(f, x, y)
        val chain = if (f.width > 0 || f.height > 0) linesOf(f.box) else null
        class Line(val word: String, val style: String, val argb: Int, val thickness: Double, val at: Double)
        val under = ArrayList<Line>(); val through = ArrayList<Line>()
        var l = chain
        val base = if (isVertical) f.width.toPx() - f.baseline.toPx() + x else y + f.baseline.toPx()
        while (l != null) {
            val b = l.box; val bs = b.css
            // Text that `vertical-align` moved keeps the line where the outer box has it.
            var isMoved = false; var q: LayoutBox? = f.box.parent
            while (q != null && q !== b) { if (q.kind == BoxKind.INLINE && !q.css[P.VERTICAL_ALIGN].isKeyword("baseline")) { isMoved = true; break }; q = q.parent }
            val at = if (isMoved) lineBase else base
            val size = bs.fontSize * fonts.textScale
            val face = fonts.runs(bs, "x").firstOrNull()?.pick
            val t = when (val v = bs[Q.LINE_THICKNESS]) { is Keyword -> if (v.name == "from-font" && face != null) face.face.underlineThickness * face.size else size / 10; else -> v.length(size) }
            val thick = maxOf(1 / sink.scale, round(t * sink.scale) / sink.scale).let { if (t < 1) maxOf(1.0, it) else floor(maxOf(1.0, t)) }
            val c = bs.color(Q.LINE_COLOR).argb
            val style = bs.word(Q.LINE_STYLE)
            val ascent = if (face != null) round(face.face.ascent * face.size) else size * 0.8
            for (i in bs[Q.LINE].spaceItems) when ((i as? Keyword)?.name) {
                "underline" -> {
                    val off = bs[Q.UNDERLINE_OFFSET]
                    val pos = bs[Q.UNDERLINE_POSITION].spaceItems
                    val gap = if (pos.any { it.isKeyword("from-font") } && face != null) face.face.underlinePosition * face.size - thick / 2 + (if (off is Keyword) 0.0 else off.length(size))
                        else if (pos.any { it.isKeyword("under") } && face != null) round(face.face.descent * face.size) + (if (off is Keyword) 0.0 else off.length(size))
                        else if (off is Keyword) maxOf(1.0, ceil(thick / 2)) else round(off.length(size))
                    under.add(Line("underline", style, c, thick, at + (if (f.orientation == Orientation.TURNED || f.orientation == Orientation.UPRIGHT) -gap - thick else gap)))
                }
                "overline" -> under.add(Line("overline", style, c, thick, at + (if (isVertical && f.orientation != Orientation.TURNED_LEFT) ascent else -ascent - 0.0)))
                "line-through" -> through.add(Line("line-through", style, c, thick, at + (if (isVertical && f.orientation != Orientation.TURNED_LEFT) ascent / 3 - thick / 2 else -ascent / 3 - thick / 2)))
            }
            l = l.outer
        }
        val skips = s.word(Q.SKIP_INK) != "none"
        fun draw(n: Line, sigma: Double = 0.0, argb: Int = n.argb, dx: Double = 0.0, dy: Double = 0.0) {
            if (argb ushr 24 == 0 && inkOver == null) return
            val gaps = if (skips && n.word != "line-through" && p != null && n.style != "wavy" && f.orientation != Orientation.UPRIGHT) crossings(f, p, n.at, n.thickness, isVertical) else emptyList()
            var a = from
            for ((g0, g1) in gaps + listOf(from + length to from + length)) { val e = minOf(g0, from + length); if (e > a) bar(a + if (isVertical) dy else dx, e + if (isVertical) dy else dx, n.at + if (isVertical) dx else dy, n.thickness, n.style, argb, isVertical, sigma); a = maxOf(a, g1) }
        }
        val strokeWidth = s.px(Q.TEXT_STROKE_WIDTH)
        val shadows = s[Q.TEXT_SHADOW]
        if (shadows != Keyword.NONE && inkOver == null) for (v in shadows.commaItems.asReversed()) {
            val i = v.spaceItems
            val n = i.filter { it is Dimension || it is CalcValue || it is NumberValue }.map { it.length(0.0) }
            if (n.size < 2) continue
            val c = i.firstOrNull { !(it is Dimension || it is CalcValue || it is NumberValue) }
            val argb = if (c == null) s.textColor.argb else s.color(c).argb
            if (argb ushr 24 == 0) continue
            val sigma = (n.getOrNull(2) ?: 0.0) / 2
            for (u in under) draw(u, sigma, argb, n[0], n[1])
            if (p != null) sink.add(glyphs(f, p, Ink.Flat(argb), sigma, n[0], n[1]))
            for (u in through) draw(u, sigma, argb, n[0], n[1])
        }
        if (selected != null) {
            val a = f.edge(selected.first); val b = f.edge(selected.last)
            val lo = minOf(a, b); val hi = maxOf(a, b)
            if (hi > lo) sink.add(Item.Fill(if (isVertical) RoundRect(x, y + lo, x + w, y + hi) else RoundRect(x + lo, y, x + hi, y + h), Ink.Flat(SELECTION)))
        }
        for (u in under) draw(u)
        if (p != null) {
            val strokeFirst = s[Q.PAINT_ORDER].spaceItems.firstOrNull { it.isKeyword("fill") || it.isKeyword("stroke") }.let { it != null && it.isKeyword("stroke") }
            fun pen() { if (strokeWidth > 0) { val c = s.color(Q.TEXT_STROKE).argb; if (c ushr 24 != 0 || inkOver != null) sink.add(glyphs(f, p, flat(c), stroke = StrokeStyle(strokeWidth, join = Join.Miter, miterLimit = 4.0))) } }
            if (strokeFirst) pen()
            if (color ushr 24 != 0 || inkOver != null) sink.add(glyphs(f, p, flat(color)))
            if (!strokeFirst) pen()
        }
        emphasis(f, x, y, isVertical)
        for (u in through) draw(u)
    }

    private fun bar(a: Double, b: Double, at: Double, t: Double, style: String, argb: Int, isVertical: Boolean, sigma: Double) {
        fun rect(from: Double, to: Double, top: Double, h: Double) {
            val y = sink.snap(top)
            val r = if (isVertical) RoundRect(y, from, y + h, to) else RoundRect(from, y, to, y + h)
            if (sigma > 0) sink.add(Item.Shadow(r, sigma, argb, RoundRect(0.0, 0.0, 0.0, 0.0), false)) else sink.add(Item.Fill(r, flat(argb)))
        }
        when (style) {
            "double" -> { rect(a, b, at, t); rect(a, b, at + t + maxOf(1.0, t), t) }
            "dotted", "dashed" -> {
                val y = sink.snap(at) + t / 2
                val k = KitePath.Builder(); if (isVertical) { k.moveTo(y, a); k.lineTo(y, b) } else { k.moveTo(a, y); k.lineTo(b, y) }
                val isRound = style == "dotted" && t >= 3
                sink.add(Item.Stroke(k.build(), StrokeStyle(t, if (isRound) Cap.Round else Cap.Butt, dashes = if (isRound) doubleArrayOf(0.0, t * 2) else if (style == "dotted") doubleArrayOf(t, t) else doubleArrayOf(t * 3, t * 2)), flat(argb)))
            }
            "wavy" -> {
                val step = 2 * t + 1.0 * 0 + 2; val high = t + 1.5
                val k = KitePath.Builder(); val y = at + t / 2 + high / 2
                var q = floor(a / (2 * step)) * 2 * step
                val clip = sink.clip
                sink.at(sink.space, ClipNode(clip, sink.space, if (isVertical) RoundRect(y - high - t * 2, a, y + high + t * 2, b) else RoundRect(a, y - high - t * 2, b, y + high + t * 2)), sink.effect)
                fun pt(px: Double, py: Double) = if (isVertical) py to px else px to py
                pt(q, y).let { k.moveTo(it.first, it.second) }
                while (q < b) { val c1 = pt(q + step, y + high * 1.5); val c2 = pt(q + step, y - high * 1.5); val e = pt(q + 2 * step, y); k.curveTo(c1.first, c1.second, c2.first, c2.second, e.first, e.second); q += 2 * step }
                sink.add(Item.Stroke(k.build(), StrokeStyle(t), flat(argb)))
                sink.at(sink.space, clip, sink.effect)
            }
            else -> rect(a, b, at, t)
        }
    }

    /** Where letters such as `g` cross a line, along the line, with some air on both sides. */
    private fun crossings(f: TextFragment, p: Place, at: Double, t: Double, isVertical: Boolean): List<Pair<Double, Double>> {
        val k = f.pick!!
        val out = ArrayList<Pair<Double, Double>>()
        for (i in p.glyphs.indices) {
            // In the space of the glyph the baseline is at zero and up is positive.
            val base = if (isVertical) p.xs[i] else p.ys[i]
            val hi = if (isVertical) (if (p.turns == 1) at + t - base else base - at) else base - at
            val lo = hi - t
            val x = outlines.of(k.face, p.glyphs[i]).crossing(lo / k.size, hi / k.size) ?: continue
            val start = if (isVertical) p.ys[i] else p.xs[i]
            val air = maxOf(t, 0.0)
            val a = if (p.turns == 3) start - x.second * k.size - air else start + x.first * k.size - air; val b = if (p.turns == 3) start - x.first * k.size + air else start + x.second * k.size + air
            val last = out.lastOrNull()
            if (last != null && a <= last.second) out[out.size - 1] = minOf(last.first, a) to maxOf(last.second, b) else out.add(a to b)
        }
        return out.sortedBy { it.first }
    }

    private fun emphasis(f: TextFragment, x: Double, y: Double, isVertical: Boolean) {
        val s = f.css
        val v = s[Q.EMPHASIS]
        if (v == Keyword.NONE || f.isAdded) return
        val mark = if (v is StringValue) v.text else {
            val i = v.spaceItems.map { (it as? Keyword)?.name }
            val isOpen = "open" in i
            when { "dot" in i -> if (isOpen) "\u25E6" else "\u2022"; "double-circle" in i -> if (isOpen) "\u25CE" else "\u25C9"; "triangle" in i -> if (isOpen) "\u25B3" else "\u25B2"; "sesame" in i -> if (isOpen) "\uFE46" else "\uFE45"; else -> if (isVertical && "circle" !in i) (if (isOpen) "\uFE46" else "\uFE45") else if (isOpen) "\u25CB" else "\u25CF" }
        }
        val small = s.with(mapOf(P.FONT_SIZE to Dimension.px(s.fontSize / 2)))
        val runs = fonts.runs(small, mark); if (runs.isEmpty()) return
        val shape = f.shape ?: return
        val color = Ink.Flat(s.color(Q.EMPHASIS_COLOR).argb)
        val isUnder = s[Q.EMPHASIS_POSITION].spaceItems.any { it.isKeyword("under") } && !isVertical
        val width = runs.sumOf { it.width }
        val face = f.pick!!
        val up = round(face.face.ascent * face.size); val down = round(face.face.descent * face.size)
        for (i in 0 until shape.text.length) {
            if (!shape.isStart[i]) continue
            val c = shape.text[i]
            if (c.isWhitespace() || c == '\u00AD' || c.isISOControl()) continue
            var e = i + 1; while (e < shape.text.length && !shape.isStart[e]) e++
            val a = f.edge(f.start + i); val b = f.edge(f.start + e) - if (e < shape.text.length || !shape.isRtl) f.letterSpace else 0.0
            val mid = (a + b) / 2
            for (r in runs) {
                val m = r.pick
                val md = m.face.descent * m.size; val ma = m.face.ascent * m.size
                if (isVertical) { val bx = x + f.width.toPx() - f.baseline.toPx() + up; sink.add(Item.Glyphs(m.face, m.size, r.shape.glyphs, DoubleArray(r.shape.glyphs.size) { bx + r.shape.x[it] * m.size }, DoubleArray(r.shape.glyphs.size) { y + mid + (ma - md) / 2 }, color)) }
                else { val by = if (isUnder) y + f.baseline.toPx() + down + ma else y + f.baseline.toPx() - up - md; sink.add(Item.Glyphs(m.face, m.size, r.shape.glyphs, DoubleArray(r.shape.glyphs.size) { x + mid - width / 2 + r.shape.x[it] * m.size }, DoubleArray(r.shape.glyphs.size) { by }, color)) }
            }
        }
    }

    companion object {
        const val SELECTION = 0x663390FF
    }
}

/** Outlines of glyphs that were drawn before. Each thread needs its own. */
internal class GlyphCache {
    private val faces = HashMap<FontFace, Outlines>()
    fun of(face: FontFace, glyph: Int): Outline { if (faces.size > 200) faces.clear(); return faces.getOrPut(face) { Outlines(face) }.of(glyph) }
}
/** The outlines of the glyphs of one face, in units of the font. Up is positive. */
internal class Outlines(private val face: FontFace) {
    private val all = HashMap<Int, Outline>()
    fun of(glyph: Int): Outline = all.getOrPut(glyph) { Outline(try { face.font.outline(glyph) } catch (e: Exception) { null }, face.font.unitsPerEm.toDouble()) }
}
internal class Outline(val path: KitePath?, val em: Double) {
    private val box = path?.bounds()
    /** The first and the last place where the letter is between two heights, or null. */
    fun crossing(lo: Double, hi: Double): Pair<Double, Double>? {
        val b = box ?: return null
        val a = lo * em; val z = hi * em
        if (b.maxY <= a || b.minY >= z) return null
        var l = Double.MAX_VALUE; var r = -Double.MAX_VALUE
        fun line(x0: Double, y0: Double, x1: Double, y1: Double) {
            if (maxOf(y0, y1) < a || minOf(y0, y1) > z) return
            fun at(y: Double) = if (y1 == y0) x0 else x0 + (x1 - x0) * ((y - y0) / (y1 - y0))
            val p = if (y0 < a) at(a) else if (y0 > z) at(z) else x0; val q = if (y1 < a) at(a) else if (y1 > z) at(z) else x1
            l = minOf(l, p, q); r = maxOf(r, p, q)
        }
        var x = 0.0; var y = 0.0; var sx = 0.0; var sy = 0.0
        for (s in path!!.segments) when (s) {
            is KitePath.Segment.MoveTo -> { x = s.x; y = s.y; sx = x; sy = y }
            is KitePath.Segment.LineTo -> { line(x, y, s.x, s.y); x = s.x; y = s.y }
            is KitePath.Segment.QuadTo -> { val x0 = x; val y0 = y; for (i in 1..6) { val t = i / 6.0; val u = 1 - t; val nx = u * u * x0 + 2 * u * t * s.x1 + t * t * s.x2; val ny = u * u * y0 + 2 * u * t * s.y1 + t * t * s.y2; line(x, y, nx, ny); x = nx; y = ny } }
            is KitePath.Segment.CurveTo -> { val x0 = x; val y0 = y; for (i in 1..8) { val t = i / 8.0; val u = 1 - t; val nx = u * u * u * x0 + 3 * u * u * t * s.x1 + 3 * u * t * t * s.x2 + t * t * t * s.x3; val ny = u * u * u * y0 + 3 * u * u * t * s.y1 + 3 * u * t * t * s.y2 + t * t * t * s.y3; line(x, y, nx, ny); x = nx; y = ny } }
            KitePath.Segment.Close -> { line(x, y, sx, sy); x = sx; y = sy }
        }
        return if (r < l) null else l / em to r / em
    }
}
