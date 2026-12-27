@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.layout.*
import io.github.yuroyami.kiteweb.paint.*

/** How a canvas writes. It is a key of the cache, so it has only plain values. */
internal data class TextLook(
    val font: String = "10px sans-serif", val letters: String = "0px", val words: String = "0px", val kerning: String = "auto", val stretch: String = "normal",
    val caps: String = "normal", val rendering: String = "auto", val isRtl: Boolean = false, val language: String = "",
)

/** A line of text of a canvas. The places of the letters count from the start of the line and its baseline. */
internal class TextLine(val items: List<Item.Glyphs>, val width: Double, val ascent: Double, val descent: Double, val size: Double, val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val emAscent: Double get() = if (ascent + descent > 0) ascent / (ascent + descent) * size else 0.0
    val emDescent: Double get() = size - emAscent
}

/** Sets the lines of canvases with the layout of the page: a document of its own with one box, in the fonts of the window. */
internal class CanvasText(private val window: Window) {
    private val document = KiteDocument.parse("<!doctype html><html style=\"font-size:10px\"><body style=\"margin:0\"><div style=\"position:absolute;white-space:pre\">x</div>")
    private val tree = StyleTree(document, window.styles.tree.environment)
    private val layout = PageLayout(tree, window.geometry.fonts.book)
    private val box = document.body!!.children.first() as KiteElement
    private val lines = LinkedHashMap<Pair<TextLook, String>, TextLine>()
    private var version = -1
    init { document.listeners += tree; document.listeners += layout }

    fun line(look: TextLook, text: String): TextLine {
        val book = window.geometry.fonts.book
        // A font of the page can have arrived.
        window.geometry.fonts.update()
        if (version != book.version) { version = book.version; lines.clear() }
        val key = look to text
        lines.remove(key)?.let { lines[key] = it; return it }
        // A drawing keeps its size when the phone wants larger text.
        val font = if (book.textScale == 1.0) look.font else (SIZE.find(look.font)?.let { m -> look.font.replaceRange(m.range, "${m.groupValues[1].toDouble() / book.textScale}px") } ?: look.font)
        box.setAttribute("style", "position:absolute;white-space:pre;font:$font;letter-spacing:${look.letters};word-spacing:${look.words};font-kerning:${look.kerning};" +
            (if (look.stretch != "normal") "font-stretch:${look.stretch};" else "") + (if (look.caps != "normal") "font-variant-caps:${look.caps};" else "") + "text-rendering:${look.rendering};direction:${if (look.isRtl) "rtl" else "ltr"}")
        if (look.language.isEmpty()) box.removeAttribute("lang") else box.setAttribute("lang", look.language)
        box.textContent = text
        layout.layout()
        val made = Painter(layout, object : PaintSource {}).paint().chunks.flatMap { it.items }.filterIsInstance<Item.Glyphs>()
        val b = layout.boxOf(box)!!
        val piece = b.pieces.first()
        // The first font of the list says where the baseline is, also for a text without letters.
        val css = b.css; val face = book.primaryFace(css)
        val size = css.fontSize * book.textScale
        val up = (face?.ascent ?: 0.8) * size; val down = (face?.descent ?: 0.2) * size
        var width = 0.0; var base = Double.NaN
        fun walk(f: Fragment, y: Double) { if (f is TextFragment) { width += widthOf(f); if (base.isNaN()) base = y + f.baseline.toPx() } else for (c in f.children) walk(c.fragment, y + c.y.toPx()) }
        walk(piece.fragment, piece.y.toPx())
        if (base.isNaN()) base = 0.0
        val x0 = piece.x.toPx()
        val items = made.map { g -> Item.Glyphs(g.face, g.size, g.glyphs, DoubleArray(g.xs.size) { g.xs[it] - x0 }, DoubleArray(g.ys.size) { g.ys[it] - base }, g.ink, g.turns, g.isSlanted, g.bold, null, g.text) }
        var l = Double.MAX_VALUE; var t = Double.MAX_VALUE; var r = -Double.MAX_VALUE; var d = -Double.MAX_VALUE
        for (i in items) i.inkBox()?.let { l = minOf(l, it[0]); t = minOf(t, it[1]); r = maxOf(r, it[2]); d = maxOf(d, it[3]) }
        val line = if (l > r) TextLine(items, width, up, down, size, 0.0, 0.0, 0.0, 0.0) else TextLine(items, width, up, down, size, l, t, r, d)
        lines[key] = line
        if (lines.size > 600) lines.remove(lines.keys.first())
        return line
    }
    private val SIZE = Regex("([0-9.]+)px")
    private fun Int.toPx() = this / 64.0
    private fun widthOf(f: TextFragment): Double {
        val s = f.shape ?: return f.width.toPx(); val p = f.pick ?: return f.width.toPx()
        var w = s.width * p.size
        for (i in s.text.indices) { if (s.isStart[i]) w += f.letterSpace; if (s.text[i] == ' ' || s.text[i] == '\u00A0') w += f.wordSpace }
        return w
    }

    /** [text] as the attribute `font` of a canvas shows it, or null when it is no font. Sizes such as `em` count from [parent]. */
    fun font(text: String, parent: ComputedStyle?): String? {
        if (';' in text || listOf("var(", "if(", "env(", "attr(").any { text.contains(it, true) }) return null
        val b = DeclarationBlock.parse("font:$text")
        if (b.find(P.FONT_SIZE) == null || b.declarations.any { it.value is WideKeyword }) return null
        // Lengths such as `rem` count from the page, the others from the canvas.
        val root = window.document.documentElement?.let { window.styles.ready().let { t -> t.update(); t.style(it) } }
        document.documentElement!!.setAttribute("style", "font-size:${root?.fontSize ?: 16.0}px;font-family:${root?.get(P.FONT_FAMILY) ?: "serif"}")
        document.body!!.setAttribute("style", "margin:0;font-family:${parent?.get(P.FONT_FAMILY) ?: "sans-serif"};font-size:${parent?.fontSize ?: 10.0}px;font-weight:${parent?.let { it[P.FONT_WEIGHT].toString() } ?: "400"}")
        box.setAttribute("style", ""); b.declarations.forEach { box.setAttribute("style", "${box.attribute("style")};${it.name}:${it.value}") }
        tree.update()
        val s = tree.style(box) ?: return null
        val out = StringBuilder()
        if (s.word(P.FONT_STYLE) != "normal") out.append(s[P.FONT_STYLE]).append(' ')
        if (s.word(P.FONT_VARIANT_CAPS) == "small-caps") out.append("small-caps ")
        if (s.number(P.FONT_WEIGHT, 400.0) != 400.0) out.append(s[P.FONT_WEIGHT].toString().let { if (it == "700") "bold" else it }).append(' ')
        STRETCH[(s[P.FONT_STRETCH] as? Percentage)?.value]?.let { out.append(it).append(' ') }
        out.append(s[P.FONT_SIZE]).append(' ').append(s[P.FONT_FAMILY])
        return out.toString()
    }

    /** The color that [text] names, or null. `currentcolor` is that of [owner]. */
    fun color(text: String, owner: KiteElement?): CssColor? {
        colors[text]?.let { return it }
        val v = DeclarationBlock.parse("color:$text").find(P.COLOR)?.value ?: return null
        if (v is WideKeyword) return null
        if (v is CssColor && v.name == null) { if (colors.size > 500) colors.clear(); colors[text] = v; return v }
        val isLocal = text.contains("current", true) || text.contains("light-dark", true)
        // Without an element there is nothing that these could mean.
        if (isLocal && owner == null) return null
        val of = owner?.takeIf { it.isConnected }?.let { window.styles.ready().let { t -> t.update(); t.style(it) } } ?: ComputedStyle.initial
        val c = of.color(v)
        if (!isLocal) colors[text] = c
        return c
    }
    private val colors = HashMap<String, CssColor>()

    /** A CSS transform and whether it stays in the plane. Null for one that is wrong or that needs an element. */
    fun matrix(text: String): Pair<Matrix, Boolean>? {
        if (text.isBlank()) return Matrix.IDENTITY to true
        val v = DeclarationBlock.parse("transform:$text").find(P.TRANSFORM)?.value ?: return null
        if (v is WideKeyword) return null
        if (v is Keyword) return if (v == Keyword.NONE) Matrix.IDENTITY to true else null
        val written = v.toString()
        if ('%' in written || RELATIVE.containsMatchIn(written) || "var(" in written) return null
        box.setAttribute("style", "transform:$text"); tree.update()
        val m = Matrix.of(tree.style(box) ?: return null, 0.0, 0.0, 0.0, 0.0) ?: return null
        return m to v.spaceItems.all { f -> f is FunctionValue && !f.name.contains("3d") && !f.name.endsWith("z", true) && !f.name.endsWith("rotatex", true) && !f.name.endsWith("rotatey", true) && f.name != "perspective" }
    }

    fun filters(text: String, width: Double, height: Double, look: TextLook, owner: KiteElement?): List<Filter>? {
        val v = DeclarationBlock.parse("filter:$text").find(Properties.id("filter"))?.value ?: return null
        if (v is WideKeyword) return null
        if (v is Keyword) return if (v == Keyword.NONE) emptyList() else null
        // Lengths become pixels of the font of the canvas.
        box.setAttribute("style", "font:${look.font};filter:$text"); tree.update()
        val s = tree.style(box) ?: return null
        val names = v.spaceItems.any { it is UrlValue }
        return filtersOf(s[Properties.id("filter")], s, if (names && owner != null) window.styles.tree else tree, window.geometry.fonts.book, width, height)
    }

    private companion object {
        val RELATIVE = Regex("[0-9.](em|rem|ex|rex|ch|rch|cap|rcap|ic|ric|lh|rlh|[sld]?v[wh]|[sld]?v(min|max|i|b)|cq[a-z]+)\\b")
        val STRETCH = mapOf(50.0 to "ultra-condensed", 62.5 to "extra-condensed", 75.0 to "condensed", 87.5 to "semi-condensed", 112.5 to "semi-expanded", 125.0 to "expanded", 150.0 to "extra-expanded", 200.0 to "ultra-expanded")
    }
}
