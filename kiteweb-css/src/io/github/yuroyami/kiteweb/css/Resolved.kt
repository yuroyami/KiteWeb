package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** The box of an element as `getComputedStyle()` shows it. */
@InternalKiteWebApi
public class ResolvedBox(
    /** The size that `width` and `height` name, by `box-sizing`. */
    public val width: Double, public val height: Double,
    /** The size of the border box, for transforms. */
    public val borderWidth: Double, public val borderHeight: Double,
    /** Used values of the margins and paddings: top, right, bottom, left. */
    public val margin: List<Double>, public val padding: List<Double>,
    /** Used offsets of a positioned box, or null. */
    public val inset: List<Double>?,
    /** The sizes of the tracks of a grid, in pixels. */
    public val columns: CssValue? = null, public val rows: CssValue? = null,
    public val isInline: Boolean = false,
    /** Whether the box is an item of a flex box or a grid, whose smallest size can come from its content. */
    public val isItem: Boolean = false,
)

/** What `getComputedStyle()` answers. */
@InternalKiteWebApi
public object Resolved {
    /** The names of a computed style in the order of the specification: normal ones by the alphabet, then those with a prefix. */
    public val names: List<String> by lazy { (0 until Properties.longhandCount).map { Properties[it].name }.sortedWith(compareBy({ it.startsWith("-") }, { it })) }

    /** Whether the value of the property [name] can depend on the box. */
    public fun needsBox(name: String): Boolean {
        val p = Properties[name.lowercase()] ?: return false
        return if (p.isShorthand) p.kind != "all" && p.longhands.any { it in BOXED } else p.id in BOXED || LOGICAL.any { it in p.name }
    }
    private val BOXED = setOf(P.WIDTH, P.HEIGHT, P.MARGIN_TOP, P.MARGIN_RIGHT, P.MARGIN_BOTTOM, P.MARGIN_LEFT, P.PADDING_TOP, P.PADDING_RIGHT, P.PADDING_BOTTOM, P.PADDING_LEFT, P.TOP, P.RIGHT, P.BOTTOM, P.LEFT,
        P.TRANSFORM_ORIGIN, P.PERSPECTIVE_ORIGIN, P.GRID_TEMPLATE_COLUMNS, P.GRID_TEMPLATE_ROWS, P.TRANSFORM, P.MIN_WIDTH, P.MIN_HEIGHT)
    private val LOGICAL = listOf("inline", "block")

    public fun value(s: ComputedStyle, name: String, box: ResolvedBox? = null): String {
        if (name.startsWith("--")) return s.custom[name]?.text?.trim() ?: ""
        val p = Properties[name.lowercase()] ?: return ""
        if (p.kind == "all") return ""
        if (!p.isShorthand) return one(s, p.id, box)?.toString() ?: ""
        return Shorthands.write(p, p.longhands.map { one(s, it, box)!! })
    }

    private fun one(s: ComputedStyle, id0: Int, box: ResolvedBox?): CssValue? {
        val id = Logical.physical(id0, s.word(P.WRITING_MODE), s.isRtl)
        val v = s[id]
        fun px(x: Double): CssValue = Dimension.px(x / s.zoom)
        if (box != null) when (id) {
            P.WIDTH -> if (!box.isInline) return px(box.width)
            P.HEIGHT -> if (!box.isInline) return px(box.height)
            P.MARGIN_TOP, P.MARGIN_RIGHT, P.MARGIN_BOTTOM, P.MARGIN_LEFT -> if (v !is Dimension) return px(box.margin[id - P.MARGIN_TOP])
            P.PADDING_TOP, P.PADDING_RIGHT, P.PADDING_BOTTOM, P.PADDING_LEFT -> if (v !is Dimension) return px(box.padding[id - P.PADDING_TOP])
            P.TOP, P.RIGHT, P.BOTTOM, P.LEFT -> if (v !is Dimension && box.inset != null) return px(box.inset[listOf(P.TOP, P.RIGHT, P.BOTTOM, P.LEFT).indexOf(id)])
            P.TRANSFORM_ORIGIN, P.PERSPECTIVE_ORIGIN -> { val i = v.spaceItems; val a = px(Matrix.length(i[0], box.borderWidth)); val b = px(Matrix.length(i.getOrNull(1) ?: Percentage(50.0), box.borderHeight)); return ListValue(listOfNotNull(a, b, i.getOrNull(2)?.takeIf { (it as? Dimension)?.value != 0.0 }), ' ') }
            P.GRID_TEMPLATE_COLUMNS -> box.columns?.let { return it }
            P.GRID_TEMPLATE_ROWS -> box.rows?.let { return it }
        }
        return when {
            id == P.LINE_HEIGHT -> if (v is NumberValue) px(v.value * s.fontSize) else unzoom(v, s.zoom)
            id == P.TRANSFORM -> Matrix.ofTransform(v, box?.borderWidth ?: 0.0, box?.borderHeight ?: 0.0)?.let { Ident(it.toString()).let { i -> TokenLike(i.name) } } ?: v
            id == P.OUTLINE_COLOR && v == Keyword.AUTO -> s.textColor
            id in COLORS -> if (v.isKeyword("auto") && id != P.CARET_COLOR) v else if (v.isKeyword("none")) v else s.color(v)
            id == P.CARET_COLOR -> s.color(v)
            id == P.BORDER_SPACING -> { val i = v.spaceItems; unzoom(if (i.size == 2 && i[0] == i[1]) i[0] else v, s.zoom) }
            id == P.MIN_WIDTH || id == P.MIN_HEIGHT -> if (v == Keyword.AUTO && box?.isItem != true) Dimension.ZERO else unzoom(v, s.zoom)
            id == P.OFFSET_ROTATE && v == Keyword.AUTO -> ListValue(listOf(v, Dimension(0.0, "deg")), ' ')
            else -> unzoom(colors(v, s), s.zoom)
        }
    }

    /** `currentcolor` inside of shadows and gradients is told as the color. */
    private fun colors(v: CssValue, s: ComputedStyle): CssValue = when {
        v == Keyword.CURRENT_COLOR || v is ColorMix || v is RelativeColor || v is AlphaColor || v is LightDark -> s.color(v)
        v is ListValue -> if (v.items.any { has(it) }) ListValue(v.items.map { colors(it, s) }, v.separator) else v
        v is FunctionValue && v.argument != null && has(v.argument) -> FunctionValue(v.name, colors(v.argument, s))
        else -> v
    }
    private fun has(v: CssValue): Boolean = v == Keyword.CURRENT_COLOR || v is ColorMix || v is RelativeColor || v is AlphaColor || v is LightDark || v is ListValue && v.items.any { has(it) } || v is FunctionValue && v.argument != null && has(v.argument)

    private fun unzoom(v: CssValue, zoom: Double): CssValue = if (zoom == 1.0) v else when (v) {
        is Dimension -> if (v.unit == "px") Dimension.px(v.value / zoom) else v
        is ListValue -> ListValue(v.items.map { unzoom(it, zoom) }, v.separator)
        is FunctionValue -> FunctionValue(v.name, v.argument?.let { unzoom(it, zoom) })
        else -> v
    }

    private val COLORS: Set<Int> by lazy { (0 until Properties.computedCount).filter { Properties[it].name.let { n -> n == "color" || n.endsWith("-color") || n == "-webkit-text-fill-color" } }.toSet() }
}

/** Text that is written as it is. */
internal class TokenLike(val text: String) : CssValue() {
    override fun write(out: StringBuilder) { out.append(text) }
    override fun equals(other: Any?) = other is TokenLike && other.text == text
    override fun hashCode() = text.hashCode()
}
