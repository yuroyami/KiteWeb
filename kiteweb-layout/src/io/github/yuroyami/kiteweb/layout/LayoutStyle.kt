package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.css.*

/** A size as a style gives it. */
internal sealed class Length {
    object Auto : Length()
    object MaxNone : Length()
    object MinContent : Length()
    object MaxContent : Length()
    object Stretch : Length()
    /** `fit-content`, or `fit-content(limit)`. */
    class FitContent(val limit: Length?) : Length()
    object Content : Length()
    class Fixed(val value: Int) : Length()
    class Percent(val value: Double) : Length()
    class Calc(val node: CalcNode, val min: Double, val max: Double) : Length()
    class CalcSize(val basis: Length, val node: CalcNode) : Length()

    val isAuto get() = this === Auto
    val isIntrinsic get() = this === MinContent || this === MaxContent || this is FitContent
    /** Whether a percentage is in it, so that it depends on the container. */
    val hasPercent: Boolean get() = this is Percent || this is Calc || this is CalcSize && basis.hasPercent
    val isZero get() = this is Fixed && value == 0

    /** The size in units, where [base] stands for 100%. Null when this is no plain length, or when it needs a base and there is none. */
    fun of(base: Int): Int? = when (this) {
        is Fixed -> value
        is Percent -> if (base == INDEFINITE) null else (base.toDouble() * value / 100).let { if (it >= MAX_UNITS) MAX_UNITS else if (it <= -MAX_UNITS) -MAX_UNITS else it.toInt() }
        is Calc -> if (base == INDEFINITE) null else io.github.yuroyami.kiteweb.css.Calc.evaluate(node, base.px).coerceIn(min, max).units()
        else -> null
    }
    fun orZero(base: Int): Int = of(if (base == INDEFINITE) 0 else base) ?: 0

    companion object {
        val ZERO = Fixed(0)
        fun of(v: CssValue): Length = when (v) {
            is Dimension -> if (v.value == 0.0) ZERO else Fixed(v.value.units())
            is NumberValue -> if (v.value == 0.0) ZERO else Fixed(v.value.units())
            is Percentage -> Percent(v.value)
            is CalcValue -> Calc(v.node, v.min, v.max)
            is Keyword -> when (v.name) {
                "none" -> MaxNone
                "min-content", "-webkit-min-content" -> MinContent
                "max-content", "-webkit-max-content", "intrinsic" -> MaxContent
                "fit-content", "-webkit-fit-content", "-moz-fit-content" -> FitContent(null)
                "stretch", "-webkit-fill-available" -> Stretch
                "content" -> Content
                else -> Auto
            }
            is FunctionValue -> if (v.name == "fit-content") FitContent(v.argument?.let { of(it) }) else Auto
            else -> Auto
        }
    }
}

internal enum class Inner { FLOW, FLOW_ROOT, FLEX, GRID, TABLE, RUBY, OLD_BOX, MATH, }
@InternalKiteWebApi
public enum class Role { NONE, TABLE_CELL, TABLE_ROW, TABLE_ROW_GROUP, TABLE_HEADER_GROUP, TABLE_FOOTER_GROUP, TABLE_COLUMN, TABLE_COLUMN_GROUP, TABLE_CAPTION, RUBY_BASE, RUBY_TEXT }
@InternalKiteWebApi
public enum class Position { STATIC, RELATIVE, STICKY, ABSOLUTE, FIXED }
internal enum class Overflow { VISIBLE, HIDDEN, CLIP, SCROLL, AUTO }

/** Where items stand in the space that is left: the values of `align-*` and `justify-*`. */
internal class Alignment(val word: String, val isSafe: Boolean, val isLegacy: Boolean = false, /** `last baseline`. */ val isLast: Boolean = false) {
    companion object {
        val NORMAL = Alignment("normal", false)
        fun of(v: CssValue): Alignment {
            var safe = false; var last = false; var legacy = false; var word = ""
            for (x in v.spaceItems) when (val n = (x as? Keyword)?.name) { null -> Unit; "safe" -> safe = true; "unsafe", "first" -> Unit; "last" -> last = true; "legacy" -> legacy = true; "flow-start" -> word = "flex-start"; "flow-end" -> word = "flex-end"; else -> word = n }
            return Alignment(word.ifEmpty { "normal" }, safe, legacy, last)
        }
    }
}

/** What the layout reads out of a computed style, once for each style. */
internal class LayoutStyle(val css: ComputedStyle) {
    val display: String = css.word(P.DISPLAY)
    val isNone get() = display == "none"
    val isContents get() = display == "contents"
    /** Whether the box takes part in a line. */
    val isInlineLevel: Boolean
    val inner: Inner
    val role: Role
    val isListItem: Boolean = display == "list-item" || " list-item" in display

    init {
        var inline = false
        var inside = Inner.FLOW
        var r = Role.NONE
        when (display) {
            "inline" -> inline = true
            "block", "list-item" -> Unit
            "inline-block" -> { inline = true; inside = Inner.FLOW_ROOT }
            "flow-root" -> inside = Inner.FLOW_ROOT
            "flex" -> inside = Inner.FLEX; "inline-flex" -> { inline = true; inside = Inner.FLEX }
            "grid" -> inside = Inner.GRID; "inline-grid" -> { inline = true; inside = Inner.GRID }
            "table" -> inside = Inner.TABLE; "inline-table" -> { inline = true; inside = Inner.TABLE }
            "-webkit-box" -> inside = Inner.OLD_BOX; "-webkit-inline-box" -> { inline = true; inside = Inner.OLD_BOX }
            "-webkit-flex" -> inside = Inner.FLEX
            "ruby" -> { inline = true; inside = Inner.RUBY }
            "block ruby" -> inside = Inner.RUBY
            "math", "inline math" -> { inline = true; inside = Inner.MATH }
            "block math" -> inside = Inner.MATH
            "table-cell" -> { r = Role.TABLE_CELL; inside = Inner.FLOW_ROOT }
            "table-row" -> r = Role.TABLE_ROW
            "table-row-group" -> r = Role.TABLE_ROW_GROUP
            "table-header-group" -> r = Role.TABLE_HEADER_GROUP
            "table-footer-group" -> r = Role.TABLE_FOOTER_GROUP
            "table-column" -> r = Role.TABLE_COLUMN
            "table-column-group" -> r = Role.TABLE_COLUMN_GROUP
            "table-caption" -> { r = Role.TABLE_CAPTION; inside = Inner.FLOW_ROOT }
            "ruby-base" -> { inline = true; r = Role.RUBY_BASE }
            "ruby-text" -> { inline = true; r = Role.RUBY_TEXT; inside = Inner.FLOW_ROOT }
            else -> { inline = display.startsWith("inline"); if ("flow-root" in display) inside = Inner.FLOW_ROOT }
        }
        isInlineLevel = inline; inner = inside; role = r
    }

    val position: Position = when (css.word(P.POSITION)) { "relative" -> Position.RELATIVE; "sticky", "-webkit-sticky" -> Position.STICKY; "absolute" -> Position.ABSOLUTE; "fixed" -> Position.FIXED; else -> Position.STATIC }
    val isOutOfFlow get() = position == Position.ABSOLUTE || position == Position.FIXED
    val isPositioned get() = position != Position.STATIC

    val direction: Direction = Direction.of(when (css.word(P.WRITING_MODE)) {
        "vertical-rl", "tb", "tb-rl" -> WritingMode.VERTICAL_RL; "vertical-lr" -> WritingMode.VERTICAL_LR
        "sideways-rl" -> WritingMode.SIDEWAYS_RL; "sideways-lr" -> WritingMode.SIDEWAYS_LR; else -> WritingMode.HORIZONTAL
    }, css.word(P.DIRECTION) == "rtl")

    /** The word of `float` and `clear`: left, right, inline-start, inline-end, both or none. */
    private val floatWord = css.word(P.FLOAT)
    val isFloat: Boolean = floatWord != "none" && !isOutOfFlow
    private val clearWord = css.word(P.CLEAR)
    private fun isLeft(word: String, d: Direction) = word == "left" || word == (if (d.isRtl) "inline-end" else "inline-start")
    /** Whether the float goes to the line-left side in a container with the direction [d]. */
    fun floatsLeft(d: Direction) = isLeft(floatWord, d)
    fun clearsLeft(d: Direction) = clearWord == "both" || clearWord != "none" && isLeft(clearWord, d)
    fun clearsRight(d: Direction) = clearWord == "both" || clearWord != "none" && !isLeft(clearWord, d)
    val clears get() = clearWord != "none"

    val isBorderBox: Boolean = css.word(P.BOX_SIZING) == "border-box"
    val width = Length.of(css[P.WIDTH])
    val height = Length.of(css[P.HEIGHT])
    val minWidth = Length.of(css[P.MIN_WIDTH])
    val minHeight = Length.of(css[P.MIN_HEIGHT])
    val maxWidth = Length.of(css[P.MAX_WIDTH])
    val maxHeight = Length.of(css[P.MAX_HEIGHT])
    fun inlineSize(d: Direction) = if (d.isVertical) height else width
    fun blockSize(d: Direction) = if (d.isVertical) width else height
    fun minInline(d: Direction) = if (d.isVertical) minHeight else minWidth
    fun minBlock(d: Direction) = if (d.isVertical) minWidth else minHeight
    fun maxInline(d: Direction) = if (d.isVertical) maxHeight else maxWidth
    fun maxBlock(d: Direction) = if (d.isVertical) maxWidth else maxHeight

    /** Width divided by height, or 0. */
    val aspectRatio: Double
    /** `aspect-ratio: auto 1 / 2`, which gives way to the ratio of a picture. */
    val hasAutoRatio: Boolean
    init {
        val v = css[P.ASPECT_RATIO].spaceItems
        val n = v.filterIsInstance<NumberValue>()
        hasAutoRatio = v.any { it.isKeyword("auto") }
        aspectRatio = if (n.isEmpty()) 0.0 else (n[0].value / (n.getOrNull(1)?.value ?: 1.0)).let { if (it.isFinite() && it > 0) it else 0.0 }
    }

    private val margins = Array(4) { Length.of(css[intArrayOf(P.MARGIN_TOP, P.MARGIN_RIGHT, P.MARGIN_BOTTOM, P.MARGIN_LEFT)[it]]) }
    private val paddings = Array(4) { Length.of(css[intArrayOf(P.PADDING_TOP, P.PADDING_RIGHT, P.PADDING_BOTTOM, P.PADDING_LEFT)[it]]) }
    private val insets = Array(4) { Length.of(css[intArrayOf(P.TOP, P.RIGHT, P.BOTTOM, P.LEFT)[it]]) }
    private val borders = IntArray(4) { if (css.word(intArrayOf(P.BORDER_TOP_STYLE, P.BORDER_RIGHT_STYLE, P.BORDER_BOTTOM_STYLE, P.BORDER_LEFT_STYLE)[it]).let { s -> s == "none" || s == "hidden" }) 0 else css.px(intArrayOf(P.BORDER_TOP_WIDTH, P.BORDER_RIGHT_WIDTH, P.BORDER_BOTTOM_WIDTH, P.BORDER_LEFT_WIDTH)[it]).units() }
    fun margin(side: Int) = margins[side]
    fun inset(side: Int) = insets[side]
    fun borderWidth(side: Int) = borders[side]
    fun hasPadding(side: Int) = !paddings[side].isZero
    private val hasMargin = margins.any { !it.isZero }
    private val hasPadding = paddings.any { !it.isZero }
    private val hasPercentPadding = paddings.any { it.hasPercent }
    private val borderEdges: Edges = if (borders.all { it == 0 }) Edges.NONE else direction.let { d -> Edges(borders[d.inlineStart], borders[d.inlineEnd], borders[d.blockStart], borders[d.blockEnd]) }
    private val fixedPadding: Edges? = if (!hasPadding) Edges.NONE else if (hasPercentPadding) null else paddingOf(0)
    private fun paddingOf(base: Int) = direction.let { d -> Edges(paddings[d.inlineStart].orZero(base), paddings[d.inlineEnd].orZero(base), paddings[d.blockStart].orZero(base), paddings[d.blockEnd].orZero(base)) }

    /** All four in the direction of the box itself. Percentages count from the inline size of the container, [base]. */
    val border: Edges get() = borderEdges
    fun padding(base: Int): Edges = fixedPadding ?: paddingOf(base)
    /** The margins as [d] sees them. `auto` is zero. */
    fun margins(d: Direction, base: Int): Edges = if (!hasMargin) Edges.NONE else Edges(margins[d.inlineStart].orZero(base), margins[d.inlineEnd].orZero(base), margins[d.blockStart].orZero(base), margins[d.blockEnd].orZero(base))

    val overflowX = overflow(P.OVERFLOW_X)
    val overflowY = overflow(P.OVERFLOW_Y)
    private fun overflow(id: Int) = when (css.word(id)) { "hidden" -> Overflow.HIDDEN; "clip" -> Overflow.CLIP; "scroll" -> Overflow.SCROLL; "auto", "overlay" -> Overflow.AUTO; else -> Overflow.VISIBLE }
    /** Whether the box is a scroll container. `clip` cuts but does not scroll. */
    val scrolls = overflowX != Overflow.VISIBLE && overflowX != Overflow.CLIP || overflowY != Overflow.VISIBLE && overflowY != Overflow.CLIP

    val clipsX = overflowX != Overflow.VISIBLE
    val clipsY = overflowY != Overflow.VISIBLE

    private val contain: Set<String> = css[P.CONTAIN].spaceItems.mapNotNull { (it as? Keyword)?.name }.toSet()
    private val containerType: Set<String> = css[P.CONTAINER_TYPE].spaceItems.mapNotNull { (it as? Keyword)?.name }.toSet()
    private val isSkipped = css.word(P.CONTENT_VISIBILITY) == "hidden"
    private val canContain = !(isInlineLevel && inner == Inner.FLOW) && role.let { it == Role.NONE || it == Role.TABLE_CELL || it == Role.TABLE_CAPTION } && inner != Inner.RUBY
    val containsSize = canContain && ("size" in contain || "strict" in contain || "size" in containerType || isSkipped)
    val containsInlineSize = canContain && (containsSize || "inline-size" in contain || "inline-size" in containerType)
    val containsLayout = canContain && ("layout" in contain || "strict" in contain || "content" in contain || containerType.any { it != "normal" } || css.word(P.CONTENT_VISIBILITY) != "visible")
    val containsPaint = canContain && ("paint" in contain || "strict" in contain || "content" in contain || css.word(P.CONTENT_VISIBILITY) != "visible")

    /** Whether the box is the containing block of absolute boxes inside of it, and of fixed ones. */
    val holdsFixed: Boolean = !(isInlineLevel && inner == Inner.FLOW) && (css[P.TRANSFORM] != Keyword.NONE || css[P.TRANSLATE] != Keyword.NONE || css[P.ROTATE] != Keyword.NONE || css[P.SCALE] != Keyword.NONE || css[P.PERSPECTIVE] != Keyword.NONE ||
        css.word(P.TRANSFORM_STYLE) == "preserve-3d" || css[P.OFFSET_PATH] != Keyword.NONE) || css[P.FILTER] != Keyword.NONE || css[P.BACKDROP_FILTER] != Keyword.NONE ||
        css[P.WILL_CHANGE].commaItems.any { w -> (w as? Ident)?.name in HOLDERS || (w as? Keyword)?.name in HOLDERS } || containsLayout || containsPaint
    val isTransformed: Boolean = css[P.TRANSFORM] != Keyword.NONE || css[P.TRANSLATE] != Keyword.NONE || css[P.ROTATE] != Keyword.NONE || css[P.SCALE] != Keyword.NONE
    val holdsAbsolute: Boolean = isPositioned || holdsFixed

    // ---- Flex and grid ----
    val flexGrow = css.number(P.FLEX_GROW)
    val flexShrink = css.number(P.FLEX_SHRINK)
    val flexBasis = Length.of(css[P.FLEX_BASIS])
    val order: Int = css.number(P.ORDER).toInt()
    val alignItems by lazy(LazyThreadSafetyMode.NONE) { Alignment.of(css[P.ALIGN_ITEMS]) }
    val alignSelf by lazy(LazyThreadSafetyMode.NONE) { Alignment.of(css[P.ALIGN_SELF]) }
    val alignContent by lazy(LazyThreadSafetyMode.NONE) { Alignment.of(css[P.ALIGN_CONTENT]) }
    val justifyContent by lazy(LazyThreadSafetyMode.NONE) { Alignment.of(css[P.JUSTIFY_CONTENT]) }
    val justifyItems by lazy(LazyThreadSafetyMode.NONE) { Alignment.of(css[P.JUSTIFY_ITEMS]) }
    val justifySelf by lazy(LazyThreadSafetyMode.NONE) { Alignment.of(css[P.JUSTIFY_SELF]) }
    fun gap(id: Int, base: Int): Int = css[id].let { if (it == Keyword.NORMAL) 0 else Length.of(it).orZero(base) }

    // ---- Text ----
    val fontSize = css.fontSize
    val textAlign: String = css.word(P.TEXT_ALIGN)
    val collapse: String = css.word(P.WHITE_SPACE_COLLAPSE)
    val keepsSpaces = collapse == "preserve" || collapse == "break-spaces" || collapse == "preserve-spaces"
    val keepsLines = collapse == "preserve" || collapse == "break-spaces" || collapse == "preserve-breaks"
    val wraps = css.word(P.TEXT_WRAP_MODE) != "nowrap"
    val isVisible = css.word(P.VISIBILITY) == "visible"

    /** The font, as long as the book of fonts does not change. */
    var font: TextFont? = null

    val isMultiColumn = (inner == Inner.FLOW && !isInlineLevel || inner == Inner.FLOW_ROOT) && role != Role.TABLE_ROW && (css[P.COLUMN_COUNT] != Keyword.AUTO || css[P.COLUMN_WIDTH] != Keyword.AUTO)

    /** Whether the box keeps floats and margins inside. */
    val isFlowRoot: Boolean = inner != Inner.FLOW && inner != Inner.RUBY || isFloat || isOutOfFlow || scrolls && !(isInlineLevel && inner == Inner.FLOW) || containsLayout || containsPaint || isMultiColumn ||
        css.word(P.COLUMN_SPAN) == "all" || css[P.ALIGN_CONTENT].let { it != Keyword.NORMAL } && !(isInlineLevel && inner == Inner.FLOW)

    companion object {
        private val HOLDERS = setOf("transform", "translate", "rotate", "scale", "perspective", "filter", "backdrop-filter", "contain")
        fun of(s: ComputedStyle): LayoutStyle = s.derived as? LayoutStyle ?: LayoutStyle(s).also { s.derived = it }
    }
}
