package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.dom.*
import kotlin.math.*

/** A place between two letters: in a text of the page, or in what a control such as `<input>` shows. */
@InternalKiteWebApi
public class TextPlace(public val text: KiteText?, public val control: KiteElement?, public val offset: Int)

/** Finds letters by places on the screen, and the places of letters. */
@InternalKiteWebApi
public class TextPlaces(private val layout: PageLayout) {
    /** The place in the text inside of [inside] that is nearest to a point of the window. */
    public fun at(inside: KiteElement, x: Double, y: Double): TextPlace? {
        val top = layout.boxOf(inside) ?: return null
        var best: Pair<LayoutBox, Piece>? = null; var far = Double.MAX_VALUE; var place: Box? = null
        val stack = ArrayList<LayoutBox>(); stack.add(top)
        while (stack.isNotEmpty()) {
            val b = stack.removeAt(stack.size - 1)
            for (i in b.children.indices.reversed()) stack.add(b.children[i])
            if (b.kind != BoxKind.TEXT || b.node == null && b.pseudo != "control") continue
            for (p in b.pieces) {
                val f = p.fragment as? TextFragment ?: continue
                if (f.isAdded) continue
                val r = layout.toWindow(p, 0, 0, f.width, f.height)
                val dx = max(0.0, max(r.x - x, x - r.right)); val dy = max(0.0, max(r.y - y, y - r.bottom))
                // The line decides first, then the place in it.
                val d = if (f.box.direction.isVertical) dx * 1000 + dy else dy * 1000 + dx
                if (d < far) { far = d; best = b to p; place = r }
            }
        }
        val (b, p) = best ?: return if (top.control != null) TextPlace(null, inside, 0) else null
        val f = p.fragment as TextFragment; val r = place!!
        val vertical = f.box.direction.isVertical
        val along = if (vertical) (if (r.height > 0) (y - r.y) / r.height * f.height.px else 0.0) else if (r.width > 0) (x - r.x) / r.width * f.width.px else 0.0
        var at = f.start; var near = Double.MAX_VALUE
        for (i in f.start..f.end) {
            if (i > f.start && i < f.end && f.shape?.isStart?.get(i - f.start) == false) continue
            val d = abs(f.edge(i) - along)
            if (d < near || d == near && !f.isRtl) { near = d; at = i }
        }
        val m = f.content.maps[b] ?: return null
        var o = m.sourceOf(at)
        // The break at the end of a line belongs to the line.
        val t = (b.node as? KiteText)?.data ?: b.text
        o = o.coerceIn(0, t.length)
        while (at == f.end && o > 0 && t[o - 1] == '\n') o--
        return TextPlace(b.node as? KiteText, if (b.node == null) inside else null, o)
    }

    /** The line of the caret before the letter [offset], without a width. */
    public fun caret(text: KiteText, offset: Int): Box? { val b = layout.textBox(text) ?: return null; return caret(b, offset) }
    public fun caret(control: KiteElement, offset: Int): Box? {
        val c = layout.contentPlace(control) ?: return null
        val b = textOf(control)
        if (b != null) caret(b, offset)?.let { return it }
        val size = layout.boxOf(control)?.css?.fontSize ?: 16.0
        val h = min(size * 1.2, c.height)
        return Box(c.x, if (control.isHtml("textarea")) c.y else c.y + (c.height - h) / 2, 0.0, h)
    }
    private fun textOf(control: KiteElement): LayoutBox? = layout.boxOf(control)?.let { find(it) }
    private fun find(b: LayoutBox): LayoutBox? { val s = ArrayList<LayoutBox>(); s.add(b); while (s.isNotEmpty()) { val x = s.removeAt(s.size - 1); if (x.kind == BoxKind.TEXT && x.pseudo == "control") return x; s.addAll(x.children) }; return null }
    private fun caret(b: LayoutBox, offset: Int): Box? {
        var last: Box? = null; var lastEnd = -1
        for (p in b.pieces) {
            val f = p.fragment as? TextFragment ?: continue
            if (f.isAdded) continue
            val m = f.content.maps[b] ?: continue
            val at = m.contentOf(offset)
            val inside = at in f.start..f.end
            if (!inside) { if (f.end <= at) { last = end(p, f); lastEnd = f.end }; continue }
            val r = f.range(offset - 0, offset) ?: continue
            val box = layout.toWindow(p, r.x, r.y, r.width, r.height)
            if (at < f.end || offset >= m.sourceOf(f.end)) { if (at == f.end && isAfterBreak(b, offset)) { last = end(p, f); lastEnd = f.end; continue }; return box }
            last = box; lastEnd = f.end
        }
        val l = last ?: return null
        // After a line break at the end there is a line without letters.
        return if (isAfterBreak(b, offset)) { val c = b.parent?.element?.let { layout.contentPlace(it) }; Box(c?.x ?: l.x, l.y + l.height, 0.0, l.height) } else l.also { if (lastEnd < 0) return null }
    }
    private fun isAfterBreak(b: LayoutBox, offset: Int): Boolean { val t = (b.node as? KiteText)?.data ?: b.text; return offset in 1..t.length && t[offset - 1] == '\n' && b.css.word(io.github.yuroyami.kiteweb.css.P.WHITE_SPACE_COLLAPSE).let { it != "collapse" } }
    private fun end(p: Piece, f: TextFragment): Box { val e = f.edge(f.end).units(); return if (f.box.direction.isVertical) layout.toWindow(p, 0, e, f.width, 0) else layout.toWindow(p, e, 0, 0, f.height) }

    /** The boxes around a part of what a control shows. */
    public fun rects(control: KiteElement, from: Int, to: Int): List<Box> {
        val b = textOf(control) ?: return emptyList()
        return b.pieces.mapNotNull { p -> (p.fragment as? TextFragment)?.takeIf { !it.isAdded }?.range(from, to)?.let { layout.toWindow(p, it.x, it.y, it.width, it.height) } }
    }

    public companion object {
        /** The end of what a person sees as one letter, from [from] on. */
        public fun next(t: String, from: Int): Int = if (from >= t.length) t.length else Characters.clusterEnd(t, from)
        public fun previous(t: String, from: Int): Int { if (from <= 0) return 0; var i = max(0, from - 32); if (i > 0 && t[i].isLowSurrogate()) i--; while (true) { val n = Characters.clusterEnd(t, i); if (n >= from) return i; i = n } }
        /** The word around a place. */
        public fun word(t: String, at: Int): IntRange {
            if (t.isEmpty()) return 0..0
            val p = if (at >= t.length) t.length - 1 else at
            fun kind(c: Char) = if (c.isLetterOrDigit() || c == '_' || c.isSurrogate() || c == '\'') 0 else if (c.isWhitespace()) 1 else 2
            val k = kind(t[p]); var a = p; var b = p + 1
            while (a > 0 && kind(t[a - 1]) == k) a--
            while (b < t.length && kind(t[b]) == k) b++
            return a..b
        }
    }
}
