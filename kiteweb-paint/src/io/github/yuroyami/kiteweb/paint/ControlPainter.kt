package io.github.yuroyami.kiteweb.paint

import io.github.yuroyami.kitecanvas.vector.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.KiteElement
import io.github.yuroyami.kiteweb.layout.*

/** The look of form controls that a page has not styled itself. */
internal class ControlPainter(private val sink: Sink, private val source: PaintSource, private val fonts: FontBook) {
    /** Whether [b] has its own look, instead of the backgrounds and borders of CSS. */
    fun draws(b: LayoutBox): Boolean {
        val c = b.control ?: return false; val s = b.css
        if (s.word(Q.APPEARANCE) == "none") return false
        return when (c.type) {
            "checkbox", "radio", "range" -> true
            "progress", "meter" -> s[Q.BACKGROUND_IMAGE] == Keyword.NONE && s.color(Q.BACKGROUND_COLOR).alpha == 0.0 && s.word(P.BORDER_TOP_STYLE) == "none"
            "file" -> false
            else -> isPlain(s, c.type == "list")
        }
    }
    private fun isPlain(s: ComputedStyle, isList: Boolean): Boolean {
        if (s[Q.BACKGROUND_IMAGE] != Keyword.NONE || !isList && (0..3).any { s[Q.RADII[it]].let { r -> r is Dimension && r.value != 0.0 || r is Percentage } }) return false
        if (s.color(Q.BACKGROUND_COLOR).argb !in GROUNDS) return false
        val style = s.word(P.BORDER_TOP_STYLE)
        return (0..3).all { s.color(Q.BORDER_COLORS[it]).argb in LINES && s.word(Q.BORDER_STYLES[it]) == style } && style != "none" && s.px(P.BORDER_TOP_WIDTH) > 0
    }
    private fun accent(s: ComputedStyle, isOff: Boolean): Int = if (isOff) 0x4D767676 else s[Q.ACCENT].let { if (it == Keyword.AUTO) (if (s.isDark) 0xFF99C8FF.toInt() else 0xFF0075FF.toInt()) else s.color(it).argb }
    private fun isOff(e: KiteElement?): Boolean = e?.hasAttribute("disabled") == true
    private fun ring(r: RoundRect, w: Double, argb: Int) { val b = KitePath.Builder(); r.addTo(b, false); r.inset(w, w, w, w).addTo(b, true); sink.add(Item.Fill(PathFigure(b.build()), Ink.Flat(argb))) }
    private fun round(l: Double, t: Double, r: Double, b: Double, k: Double) = RoundRect(l, t, r, b, DoubleArray(8) { k }).fitted()

    fun frame(b: LayoutBox, a: BoxPainter.Areas, s: ComputedStyle) {
        val r = a.border; val e = b.element
        if (r.isEmpty) return
        val off = isOff(e); val line = if (off) 0x4D767676 else if (s.isDark) 0xFF858585.toInt() else 0xFF767676.toInt()
        when (b.control!!.type) {
            "checkbox", "radio" -> {
                val isRadio = b.control!!.type == "radio"
                val size = minOf(r.width, r.height)
                val box = round(r.left + (r.width - size) / 2, r.top + (r.height - size) / 2, r.left + (r.width + size) / 2, r.top + (r.height + size) / 2, if (isRadio) size / 2 else size * 2 / 13)
                val mixed = e != null && !isRadio && source.isIndeterminate(e); val on = e != null && source.isChecked(e)
                val ground = if (s.isDark) 0xFF3B3B3B.toInt() else -1
                if (isRadio) {
                    sink.add(Item.Fill(box, Ink.Flat(ground))); ring(box, maxOf(1.0, size / 13), if (on) accent(s, off) else line)
                    if (on) { val k = size * 2.6 / 13; sink.add(Item.Fill(box.inset(k, k, k, k), Ink.Flat(accent(s, off)))) }
                } else if (on || mixed) {
                    sink.add(Item.Fill(box, Ink.Flat(accent(s, off))))
                    val p = KitePath.Builder(); fun x(v: Double) = box.left + v * size / 13
                    fun y(v: Double) = box.top + v * size / 13
                    if (mixed) { p.moveTo(x(3.0), y(6.5)); p.lineTo(x(10.0), y(6.5)) } else { p.moveTo(x(2.6), y(6.9)); p.lineTo(x(5.2), y(9.5)); p.lineTo(x(10.5), y(3.0)) }
                    sink.add(Item.Stroke(p.build(), StrokeStyle(size * 2 / 13), Ink.Flat(if (s.isDark) 0xFF3B3B3B.toInt() else -1)))
                } else { sink.add(Item.Fill(box, Ink.Flat(ground))); ring(box, maxOf(1.0, size / 13), line) }
            }
            "range" -> {
                val v = (e?.let { source.progress(it) } ?: 0.5).let { if (it < 0) 0.5 else it.coerceIn(0.0, 1.0) }
                val vertical = r.height > r.width && s.word(P.WRITING_MODE) != "horizontal-tb"
                val thumb = 16.0
                if (!vertical) {
                    val y = (r.top + r.bottom) / 2; val rtl = s.word(P.DIRECTION) == "rtl"
                    val track = round(r.left, y - 4, r.right, y + 4, 4.0); val x = r.left + thumb / 2 + (r.width - thumb) * (if (rtl) 1 - v else v)
                    track(track, if (rtl) round(x, y - 4, r.right, y + 4, 4.0) else round(r.left, y - 4, x, y + 4, 4.0), accent(s, off), off)
                    sink.add(Item.Fill(Shapes.ellipse(x, y, 8.0, 8.0), Ink.Flat(if (off) 0xFFCBCBCB.toInt() else accent(s, false))))
                } else {
                    val x = (r.left + r.right) / 2; val y = r.top + thumb / 2 + (r.height - thumb) * v
                    track(round(x - 4, r.top, x + 4, r.bottom, 4.0), round(x - 4, r.top, x + 4, y, 4.0), accent(s, off), off)
                    sink.add(Item.Fill(Shapes.ellipse(x, y, 8.0, 8.0), Ink.Flat(accent(s, off))))
                }
            }
            "progress", "meter" -> {
                val isMeter = b.control!!.type == "meter"
                val h = minOf(r.height, if (isMeter) r.height / 2.5 else r.height / 2.2).coerceAtLeast(2.0); val y = sink.snap((r.top + r.bottom) / 2 - h / 2)
                val track = round(r.left, y, r.right, y + h, h / 2)
                val v = e?.let { source.progress(it) } ?: -1.0
                val done = if (v < 0) 0.2 else v.coerceIn(0.0, 1.0)
                sink.add(Item.Fill(track, Ink.Flat(0xFFEFEFEF.toInt())))
                if (done > 0) {
                    val clip = sink.clip; val rtl = s.word(P.DIRECTION) == "rtl"
                    sink.at(sink.space, ClipNode(clip, sink.space, track), sink.effect)
                    val color = if (isMeter) meter(e) else accent(s, false)
                    sink.add(Item.Fill(if (rtl) RoundRect(r.right - r.width * done, y, r.right, y + h) else RoundRect(r.left, y, r.left + r.width * done, y + h), Ink.Flat(color)))
                    sink.at(sink.space, clip, sink.effect)
                }
                ring(track, 1.0, 0x33000000)
            }
            else -> {
                val w = minOf(1.0, maxOf(1 / sink.scale, s.px(P.BORDER_TOP_WIDTH)))
                val isButton = b.control!!.type == "button" || b.control!!.type == "color"
                val inset = if (isButton || b.control!!.type == "text") 0.0 else 0.0
                val box = round(r.left + inset, r.top + inset, r.right - inset, r.bottom - inset, 2.5)
                sink.add(Item.Fill(box, Ink.Flat(if (b.control!!.type == "select") (if (s.isDark) 0xFF3B3B3B.toInt() else -1) else s.color(Q.BACKGROUND_COLOR).argb))); ring(box, w, s.color(Q.BORDER_COLORS[0]).argb.let { if (it == 0xFF000000.toInt()) line else it })
            }
        }
    }
    private fun track(all: RoundRect, done: RoundRect, argb: Int, off: Boolean) {
        sink.add(Item.Fill(all, Ink.Flat(0xFFEFEFEF.toInt()))); ring(all, 1.0, if (off) 0x4DB2B2B2 else 0xFFB2B2B2.toInt())
        if (!done.isEmpty) sink.add(Item.Fill(done, Ink.Flat(argb)))
    }
    private fun meter(e: KiteElement?): Int {
        fun n(a: String) = e?.attribute(a)?.trim()?.toDoubleOrNull()
        val min = n("min") ?: 0.0; val max = maxOf(min, n("max") ?: 1.0); val v = (n("value") ?: 0.0).coerceIn(min, max)
        val low = (n("low") ?: min).coerceIn(min, max); val high = (n("high") ?: max).coerceIn(low, max); val best = n("optimum") ?: ((min + max) / 2)
        fun zone(x: Double) = if (x < low) 0 else if (x > high) 2 else 1
        return when (kotlin.math.abs(zone(v) - zone(best)).let { if (zone(best) == 1 && it == 1) 1 else it }) { 0 -> 0xFF107C10.toInt(); 1 -> 0xFFFFB900.toInt(); else -> 0xFFD83B01.toInt() }
    }

    /** What stands in front of the frame, also when CSS draws that. */
    fun content(b: LayoutBox, a: BoxPainter.Areas, s: ComputedStyle) {
        val e = b.element ?: return
        when (b.control!!.type) {
            "select" -> if (s.word(Q.APPEARANCE) != "none") {
                val rtl = s.word(P.DIRECTION) == "rtl"
                val x = if (rtl) a.padding.left + 9.0 else a.padding.right - 9.0; val y = (a.padding.top + a.padding.bottom) / 2
                val p = KitePath.Builder(); p.moveTo(x - 4, y - 2); p.lineTo(x, y + 2); p.lineTo(x + 4, y - 2)
                sink.add(Item.Stroke(p.build(), StrokeStyle(2.0), Ink.Flat(s.textColor.argb)))
            }
            "color" -> {
                val c = Colors.hex((e.attribute("value") ?: "#000000").removePrefix("#")) ?: CssColor.rgb(0xFF000000.toInt())
                val r = a.content.inset(4.0, 2.0, 4.0, 2.0)
                if (!r.isEmpty) { sink.add(Item.Fill(r, Ink.Flat(c.argb))); ring(r, 1.0, 0xFF777777.toInt()) }
            }
            "textarea" -> if (s.word(RESIZE) != "none") {
                val x = a.padding.right - 2; val y = a.padding.bottom - 2
                for (k in listOf(7.0, 3.0)) { val p = KitePath.Builder(); p.moveTo(x - k, y); p.lineTo(x, y - k); sink.add(Item.Stroke(p.build(), StrokeStyle(1.0), Ink.Flat(0xFF767676.toInt()))) }
            }
        }
    }

    private companion object {
        val RESIZE = Properties.id("resize")
        val GROUNDS = setOf(-1, 0xFFEFEFEF.toInt(), 0x4CEFEFEF, 0x4DEFEFEF, 0xFF3B3B3B.toInt(), 0xFF6B6B6B.toInt(), 0x4D3B3B3B, 0x4C3B3B3B)
        val LINES = setOf(0xFF767676.toInt(), 0xFF858585.toInt(), 0x4C767676, 0x4D767676, 0xFF000000.toInt(), -1)
    }
}
