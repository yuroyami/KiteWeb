package io.github.yuroyami.kiteweb.paint

import io.github.yuroyami.kiteweb.css.*

internal fun Int.toPx(): Double = this / 64.0

/** Properties that only the painter asks for. */
internal object Q {
    private fun id(n: String) = Properties.id(n)
    val BACKGROUND_COLOR = id("background-color"); val BACKGROUND_IMAGE = id("background-image")
    val BACKGROUND_X = id("background-position-x"); val BACKGROUND_Y = id("background-position-y")
    val BACKGROUND_SIZE = id("background-size"); val BACKGROUND_REPEAT = id("background-repeat")
    val BACKGROUND_ATTACHMENT = id("background-attachment"); val BACKGROUND_ORIGIN = id("background-origin")
    val BACKGROUND_CLIP = id("background-clip"); val BACKGROUND_BLEND = id("background-blend-mode")
    val RADII = intArrayOf(id("border-top-left-radius"), id("border-top-right-radius"), id("border-bottom-right-radius"), id("border-bottom-left-radius"))
    val BORDER_STYLES = intArrayOf(P.BORDER_TOP_STYLE, P.BORDER_RIGHT_STYLE, P.BORDER_BOTTOM_STYLE, P.BORDER_LEFT_STYLE)
    val BORDER_COLORS = intArrayOf(id("border-top-color"), id("border-right-color"), id("border-bottom-color"), id("border-left-color"))
    val BORDER_IMAGE = id("border-image-source"); val BORDER_SLICE = id("border-image-slice"); val BORDER_IMAGE_WIDTH = id("border-image-width")
    val BORDER_OUTSET = id("border-image-outset"); val BORDER_REPEAT = id("border-image-repeat")
    val BOX_SHADOW = id("box-shadow"); val TEXT_SHADOW = id("text-shadow")
    val OUTLINE_WIDTH = id("outline-width"); val OUTLINE_STYLE = id("outline-style"); val OUTLINE_COLOR = id("outline-color"); val OUTLINE_OFFSET = id("outline-offset")
    val OPACITY = id("opacity"); val FILTER = id("filter"); val BACKDROP = id("backdrop-filter"); val BLEND = id("mix-blend-mode"); val ISOLATION = id("isolation")
    val CLIP_PATH = id("clip-path"); val CLIP = id("clip"); val WILL_CHANGE = id("will-change")
    val MASK_IMAGE = id("mask-image"); val MASK_POSITION = id("mask-position"); val MASK_SIZE = id("mask-size"); val MASK_REPEAT = id("mask-repeat")
    val MASK_ORIGIN = id("mask-origin"); val MASK_CLIP = id("mask-clip"); val MASK_COMPOSITE = id("mask-composite"); val MASK_MODE = id("mask-mode"); val MASK_TYPE = id("mask-type")
    val PERSPECTIVE = id("perspective"); val PERSPECTIVE_ORIGIN = id("perspective-origin"); val TRANSFORM_STYLE = id("transform-style"); val BACKFACE = id("backface-visibility"); val TRANSFORM_BOX = id("transform-box")
    val OBJECT_FIT = id("object-fit"); val OBJECT_POSITION = id("object-position"); val IMAGE_RENDERING = id("image-rendering")
    val LINE = id("text-decoration-line"); val LINE_STYLE = id("text-decoration-style"); val LINE_COLOR = id("text-decoration-color"); val LINE_THICKNESS = id("text-decoration-thickness")
    val UNDERLINE_OFFSET = id("text-underline-offset"); val UNDERLINE_POSITION = id("text-underline-position"); val SKIP_INK = id("text-decoration-skip-ink")
    val EMPHASIS = id("text-emphasis-style"); val EMPHASIS_COLOR = id("text-emphasis-color"); val EMPHASIS_POSITION = id("text-emphasis-position")
    val TEXT_FILL = id("-webkit-text-fill-color"); val TEXT_STROKE = id("-webkit-text-stroke-color"); val TEXT_STROKE_WIDTH = id("-webkit-text-stroke-width")
    val RULE_WIDTH = id("column-rule-width"); val RULE_STYLE = id("column-rule-style"); val RULE_COLOR = id("column-rule-color")
    val EMPTY_CELLS = id("empty-cells"); val APPEARANCE = id("appearance"); val ACCENT = id("accent-color"); val CLIP_MARGIN = id("overflow-clip-margin")
    val POINTER_EVENTS = id("pointer-events"); val BREAK = id("box-decoration-break"); val SCROLLBAR_WIDTH = id("scrollbar-width"); val SCROLLBAR_COLOR = id("scrollbar-color")
    val FILL = id("fill"); val FILL_OPACITY = id("fill-opacity"); val FILL_RULE = id("fill-rule"); val CLIP_RULE = id("clip-rule")
    val STROKE = id("stroke"); val STROKE_OPACITY = id("stroke-opacity"); val STROKE_WIDTH = id("stroke-width"); val STROKE_CAP = id("stroke-linecap"); val STROKE_JOIN = id("stroke-linejoin")
    val STROKE_MITER = id("stroke-miterlimit"); val STROKE_DASHES = id("stroke-dasharray"); val STROKE_OFFSET = id("stroke-dashoffset"); val PAINT_ORDER = id("paint-order")
    val MARKER_START = id("marker-start"); val MARKER_MID = id("marker-mid"); val MARKER_END = id("marker-end")
    val STOP_COLOR = id("stop-color"); val STOP_OPACITY = id("stop-opacity"); val FLOOD_COLOR = id("flood-color"); val FLOOD_OPACITY = id("flood-opacity"); val LIGHTING = id("lighting-color")
    val X = id("x"); val Y = id("y"); val CX = id("cx"); val CY = id("cy"); val R = id("r"); val RX = id("rx"); val RY = id("ry"); val D = id("d")
    val TEXT_ANCHOR = id("text-anchor"); val BASELINE = id("dominant-baseline"); val ALIGNMENT_BASELINE = id("alignment-baseline"); val BASELINE_SHIFT = id("baseline-shift")
    val VECTOR_EFFECT = id("vector-effect"); val SHAPE_RENDERING = id("shape-rendering"); val FILTER_COLORS = id("color-interpolation-filters")
    val DISPLAY = P.DISPLAY; val VISIBILITY = P.VISIBILITY
    val TEXT_OVERFLOW = id("text-overflow"); val CARET = id("caret-color")
}

/** A length on an axis that is [base] long. */
internal fun CssValue?.length(base: Double, other: Double = 0.0): Double = when (this) {
    is Dimension -> value; is Percentage -> value * base / 100; is CalcValue -> Calc.evaluate(node, base); is NumberValue -> value; else -> other
}
/** A number, where a percentage is a part of one. */
internal fun CssValue?.part(other: Double = 0.0): Double = when (this) { is NumberValue -> value; is Percentage -> value / 100; is CalcValue -> Calc.evaluate(node, 1.0); else -> other }
/** The item for layer [i] of a list with commas, which starts again when it is too short. */
internal fun CssValue.layer(i: Int): CssValue { val l = commaItems; return l[i % l.size] }

/** A place such as `right 10px bottom 20%` in a free area. The value is already computed, so it has one or two parts. */
internal fun place(v: CssValue, freeX: Double, freeY: Double): Pair<Double, Double> {
    val i = v.spaceItems
    return axis(i[0], freeX) to axis(i.getOrNull(1), freeY)
}
internal fun axis(v: CssValue?, free: Double): Double = when (v) {
    null -> free / 2
    is Keyword -> when (v.name) { "left", "top", "x-start", "y-start" -> 0.0; "right", "bottom", "x-end", "y-end" -> free; else -> free / 2 }
    is ListValue -> { val side = (v.items[0] as? Keyword)?.name; val by = v.items.getOrNull(1).length(free); if (side == "right" || side == "bottom") free - by else by }
    else -> v.length(free)
}
/** The center in `at <position>`, whose words can still be there. */
internal fun point(items: List<CssValue>, w: Double, h: Double): Pair<Double, Double> {
    if (items.isEmpty()) return w / 2 to h / 2
    fun isY(v: CssValue) = v.isKeyword("top") || v.isKeyword("bottom")
    fun isX(v: CssValue) = v.isKeyword("left") || v.isKeyword("right")
    if (items.size <= 2) {
        val a = items[0]; val b = items.getOrNull(1)
        if (isY(a) || b != null && isX(b)) return axis(b ?: Keyword.of("center"), w) to axis(a, h)
        return axis(a, w) to axis(b ?: Keyword.of("center"), h)
    }
    var x = w / 2; var y = h / 2; var k = 0
    while (k < items.size) {
        val s = items[k]; val by = items.getOrNull(k + 1)?.takeIf { it !is Keyword }
        val p = by.length(if (isY(s)) h else w)
        if (isX(s)) x = if (s.isKeyword("right")) w - p else p else if (isY(s)) y = if (s.isKeyword("bottom")) h - p else p
        k += if (by != null) 2 else 1
    }
    return x to y
}
/** Text with `%41` in place of letters, as in the fragment of an address. */
internal fun percentDecode(t: String): String {
    val out = ArrayList<Byte>()
    var i = 0
    while (i < t.length) {
        if (t[i] == '%' && i + 2 < t.length) { val n = t.substring(i + 1, i + 3).toIntOrNull(16); if (n != null) { out.add(n.toByte()); i += 3; continue } }
        val end = if (t[i].isHighSurrogate() && i + 1 < t.length) i + 2 else i + 1
        for (b in t.substring(i, end).encodeToByteArray()) out.add(b); i = end
    }
    return out.toByteArray().decodeToString()
}
