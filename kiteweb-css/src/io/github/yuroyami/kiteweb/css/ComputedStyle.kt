package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** The value of a custom property on one element. */
@InternalKiteWebApi
public class CustomValue(public val tokens: List<CssToken>, public val text: String) {
    override fun equals(other: Any?): Boolean = other is CustomValue && other.text == text
    override fun hashCode(): Int = text.hashCode()
}

/**
 * The style of one element: a value for each property, in groups. Elements with equal groups share the object of the
 * group, so a comparison of two styles is mostly a comparison of ten references.
 */
@InternalKiteWebApi
public class ComputedStyle internal constructor(
    internal val groups: Array<Array<CssValue>>,
    /** The custom properties, with those that come from the parent. */
    public val custom: Map<String, CustomValue>,
    /** Whether the style changes with the window, the container or the place among siblings. */
    internal val dependence: Int,
    /** The product of all `zoom` factors down to here. */
    public val zoom: Double,
    public val isDark: Boolean,
) {
    internal val seed: Int = kotlin.random.Random.nextInt()
    /** A place for what the layout derives from this style once. */
    public var derived: Any? = null

    /** Whether the box would stand in a line if it were not out of the flow, a float or an item of a flex box. */
    public val wasInline: Boolean get() = dependence and WAS_INLINE != 0

    public operator fun get(id: Int): CssValue = groups[GROUP[id]][SLOT[id]]
    public operator fun get(name: String): CssValue = get(Properties.id(name))

    /** Whether the element can start animations or transitions. */
    public val isAnimated: Boolean get() { val g = GROUP[P.ANIMATION_NAME]; return groups[g] !== initial.groups[g] }

    /** The word that the property [id] is, or an empty text. */
    public fun word(id: Int): String = (get(id) as? Keyword)?.name ?: ""

    /** A finished length in pixels, or [other] for anything else. */
    public fun px(id: Int, other: Double = 0.0): Double = (get(id) as? Dimension)?.value ?: other
    public fun number(id: Int, other: Double = 0.0): Double = (get(id) as? NumberValue)?.value ?: other

    public val fontSize: Double get() = px(P.FONT_SIZE, 16.0)
    public val isVertical: Boolean get() = word(P.WRITING_MODE) != "horizontal-tb"
    public val isRtl: Boolean get() = get(P.DIRECTION).isKeyword("rtl")

    /** The color of the property [id], with `currentcolor` replaced. */
    public fun color(id: Int): CssColor = color(get(id))
    public val textColor: CssColor get() = get(P.COLOR) as? CssColor ?: CssColor.BLACK
    public fun color(v: CssValue): CssColor = when (v) {
        is CssColor -> v
        is Keyword -> if (v == Keyword.CURRENT_COLOR || v == Keyword.AUTO) textColor else Colors.system(v.name, isDark) ?: textColor
        is LightDark -> color(if (isDark) v.dark else v.light)
        is ColorMix -> v.resolve({ color(it) }) { (it as? Percentage)?.value ?: 0.0 } ?: CssColor.TRANSPARENT
        is AlphaColor -> v.resolve(color(v.origin)) ?: CssColor.TRANSPARENT
        is RelativeColor -> v.resolve(color(v.origin)) ?: CssColor.TRANSPARENT
        else -> textColor
    }

    /** The strongest effect among the properties in which the two styles differ. */
    public fun difference(other: ComputedStyle): Effect {
        if (this === other) return Effect.NOTHING
        var out = Effect.NOTHING
        for (g in groups.indices) {
            val a = groups[g]; val b = other.groups[g]
            if (a === b) continue
            for (i in a.indices) if (a[i] !== b[i] && a[i] != b[i]) { val e = EFFECTS[g][i]; if (e > out) out = e }
        }
        if (zoom != other.zoom) out = maxOf(out, Effect.LAYOUT)
        if (isDark != other.isDark) out = maxOf(out, Effect.PAINT)
        return out
    }
    /** Whether children of an element with this style get the same from [other]. */
    internal fun inheritsLike(other: ComputedStyle): Boolean {
        if (this === other) return true
        if (custom !== other.custom && custom != other.custom || zoom != other.zoom || isDark != other.isDark || (dependence xor other.dependence) and FIXED_SIZE != 0) return false
        for (g in groups.indices) if (Properties.groupInherits[g] && groups[g] !== other.groups[g] && !groups[g].contentEquals(other.groups[g])) return false
        return true
    }

    /** A copy with some values changed, for boxes that no element stands for and for animations. */
    public fun with(changes: Map<Int, CssValue>): ComputedStyle {
        if (changes.isEmpty()) return this
        val copy = arrayOfNulls<Array<CssValue>>(groups.size)
        for ((id, v) in changes) { val g = GROUP[id]; val c = copy[g] ?: groups[g].copyOf().also { copy[g] = it }; c[SLOT[id]] = v }
        return ComputedStyle(Array(groups.size) { copy[it] ?: groups[it] }, custom, dependence, zoom, isDark)
    }

    /** What a box without an element inherits from this style. */
    public fun anonymous(display: String): ComputedStyle {
        val initial = initial.groups
        val g = Array(groups.size) { if (Properties.groupInherits[it]) groups[it] else initial[it] }
        val box = GROUP[P.DISPLAY]
        g[box] = g[box].copyOf().also { it[SLOT[P.DISPLAY]] = Keyword.of(display) }
        return ComputedStyle(g, custom, dependence, zoom, isDark)
    }

    public companion object {
        internal val GROUP = IntArray(Properties.computedCount) { Properties[it].group }
        internal val SLOT = IntArray(Properties.computedCount) { Properties[it].slot }
        private val EFFECTS: Array<Array<Effect>> by lazy { Array(Properties.groupSizes.size) { g -> Array(Properties.groupSizes[g]) { Effect.NOTHING } }.also { for (id in GROUP.indices) it[GROUP[id]][SLOT[id]] = Properties[id].effect } }
        internal const val USES_WINDOW = 1
        internal const val USES_CONTAINER = 2
        internal const val USES_PLACE = 4
        internal const val USES_FONT = 8
        internal const val USES_ROOT = 16
        internal const val WAS_INLINE = 32
        /** The font size comes from a length, so it does not follow the usual size of the font family. */
        internal const val FIXED_SIZE = 64
        /** Some rule was `!important`, so an animation may not show. */
        internal const val HAS_IMPORTANT = 128

        /** The style that the root inherits from. */
        public val initial: ComputedStyle by lazy {
            val groups = Array(Properties.groupSizes.size) { g -> Array<CssValue>(Properties.groupSizes[g]) { Keyword.NONE } }
            for (id in GROUP.indices) groups[GROUP[id]][SLOT[id]] = Computer.initial(id)
            ComputedStyle(groups, emptyMap(), 0, 1.0, false)
        }
    }
}

/** The ids of the properties that code asks for by name. */
@InternalKiteWebApi
public object P {
    public val COLOR: Int = Properties.id("color")
    public val DIRECTION: Int = Properties.id("direction")
    public val FONT_FAMILY: Int = Properties.id("font-family")
    public val FONT_SIZE: Int = Properties.id("font-size")
    public val FONT_WEIGHT: Int = Properties.id("font-weight")
    public val FONT_STYLE: Int = Properties.id("font-style")
    public val FONT_STRETCH: Int = Properties.id("font-stretch")
    public val FONT_SIZE_ADJUST: Int = Properties.id("font-size-adjust")
    public val FONT_KERNING: Int = Properties.id("font-kerning")
    public val FONT_OPTICAL_SIZING: Int = Properties.id("font-optical-sizing")
    public val FONT_FEATURE_SETTINGS: Int = Properties.id("font-feature-settings")
    public val FONT_VARIATION_SETTINGS: Int = Properties.id("font-variation-settings")
    public val FONT_LANGUAGE_OVERRIDE: Int = Properties.id("font-language-override")
    public val FONT_PALETTE: Int = Properties.id("font-palette")
    public val FONT_VARIANT_LIGATURES: Int = Properties.id("font-variant-ligatures")
    public val FONT_VARIANT_CAPS: Int = Properties.id("font-variant-caps")
    public val FONT_VARIANT_ALTERNATES: Int = Properties.id("font-variant-alternates")
    public val FONT_VARIANT_NUMERIC: Int = Properties.id("font-variant-numeric")
    public val FONT_VARIANT_EAST_ASIAN: Int = Properties.id("font-variant-east-asian")
    public val FONT_VARIANT_POSITION: Int = Properties.id("font-variant-position")
    public val FONT_VARIANT_EMOJI: Int = Properties.id("font-variant-emoji")
    public val FONT_SYNTHESIS_WEIGHT: Int = Properties.id("font-synthesis-weight")
    public val FONT_SYNTHESIS_STYLE: Int = Properties.id("font-synthesis-style")
    public val FONT_SYNTHESIS_SMALL_CAPS: Int = Properties.id("font-synthesis-small-caps")
    public val LINE_HEIGHT: Int = Properties.id("line-height")
    public val WEBKIT_TEXT_SIZE_ADJUST: Int = Properties.id("-webkit-text-size-adjust")
    public val MATH_DEPTH: Int = Properties.id("math-depth")
    public val MATH_STYLE: Int = Properties.id("math-style")
    public val MATH_SHIFT: Int = Properties.id("math-shift")
    public val WRITING_MODE: Int = Properties.id("writing-mode")
    public val TEXT_ORIENTATION: Int = Properties.id("text-orientation")
    public val TEXT_ALIGN: Int = Properties.id("text-align")
    public val TEXT_ALIGN_LAST: Int = Properties.id("text-align-last")
    public val TEXT_INDENT: Int = Properties.id("text-indent")
    public val TEXT_TRANSFORM: Int = Properties.id("text-transform")
    public val TEXT_WRAP_MODE: Int = Properties.id("text-wrap-mode")
    public val TEXT_WRAP_STYLE: Int = Properties.id("text-wrap-style")
    public val WHITE_SPACE_COLLAPSE: Int = Properties.id("white-space-collapse")
    public val WORD_BREAK: Int = Properties.id("word-break")
    public val OVERFLOW_WRAP: Int = Properties.id("overflow-wrap")
    public val LINE_BREAK: Int = Properties.id("line-break")
    public val HYPHENS: Int = Properties.id("hyphens")
    public val HYPHENATE_CHARACTER: Int = Properties.id("hyphenate-character")
    public val HYPHENATE_LIMIT_CHARS: Int = Properties.id("hyphenate-limit-chars")
    public val LETTER_SPACING: Int = Properties.id("letter-spacing")
    public val WORD_SPACING: Int = Properties.id("word-spacing")
    public val TAB_SIZE: Int = Properties.id("tab-size")
    public val ORPHANS: Int = Properties.id("orphans")
    public val WIDOWS: Int = Properties.id("widows")
    public val QUOTES: Int = Properties.id("quotes")
    public val TEXT_COMBINE_UPRIGHT: Int = Properties.id("text-combine-upright")
    public val RUBY_ALIGN: Int = Properties.id("ruby-align")
    public val RUBY_POSITION: Int = Properties.id("ruby-position")
    public val TEXT_SHADOW: Int = Properties.id("text-shadow")
    public val TEXT_UNDERLINE_OFFSET: Int = Properties.id("text-underline-offset")
    public val TEXT_UNDERLINE_POSITION: Int = Properties.id("text-underline-position")
    public val TEXT_DECORATION_SKIP_INK: Int = Properties.id("text-decoration-skip-ink")
    public val TEXT_EMPHASIS_STYLE: Int = Properties.id("text-emphasis-style")
    public val TEXT_EMPHASIS_COLOR: Int = Properties.id("text-emphasis-color")
    public val TEXT_EMPHASIS_POSITION: Int = Properties.id("text-emphasis-position")
    public val WEBKIT_TEXT_FILL_COLOR: Int = Properties.id("-webkit-text-fill-color")
    public val WEBKIT_TEXT_STROKE_COLOR: Int = Properties.id("-webkit-text-stroke-color")
    public val WEBKIT_TEXT_STROKE_WIDTH: Int = Properties.id("-webkit-text-stroke-width")
    public val WEBKIT_TEXT_SECURITY: Int = Properties.id("-webkit-text-security")
    public val TEXT_RENDERING: Int = Properties.id("text-rendering")
    public val BORDER_COLLAPSE: Int = Properties.id("border-collapse")
    public val BORDER_SPACING: Int = Properties.id("border-spacing")
    public val CAPTION_SIDE: Int = Properties.id("caption-side")
    public val EMPTY_CELLS: Int = Properties.id("empty-cells")
    public val LIST_STYLE_TYPE: Int = Properties.id("list-style-type")
    public val LIST_STYLE_POSITION: Int = Properties.id("list-style-position")
    public val LIST_STYLE_IMAGE: Int = Properties.id("list-style-image")
    public val VISIBILITY: Int = Properties.id("visibility")
    public val CURSOR: Int = Properties.id("cursor")
    public val POINTER_EVENTS: Int = Properties.id("pointer-events")
    public val CARET_COLOR: Int = Properties.id("caret-color")
    public val ACCENT_COLOR: Int = Properties.id("accent-color")
    public val COLOR_SCHEME: Int = Properties.id("color-scheme")
    public val IMAGE_RENDERING: Int = Properties.id("image-rendering")
    public val IMAGE_ORIENTATION: Int = Properties.id("image-orientation")
    public val PRINT_COLOR_ADJUST: Int = Properties.id("print-color-adjust")
    public val INTERACTIVITY: Int = Properties.id("interactivity")
    public val INTERPOLATE_SIZE: Int = Properties.id("interpolate-size")
    public val SCROLLBAR_COLOR: Int = Properties.id("scrollbar-color")
    public val FORCED_COLOR_ADJUST: Int = Properties.id("forced-color-adjust")
    public val FILL: Int = Properties.id("fill")
    public val FILL_OPACITY: Int = Properties.id("fill-opacity")
    public val FILL_RULE: Int = Properties.id("fill-rule")
    public val CLIP_RULE: Int = Properties.id("clip-rule")
    public val STROKE: Int = Properties.id("stroke")
    public val STROKE_OPACITY: Int = Properties.id("stroke-opacity")
    public val STROKE_WIDTH: Int = Properties.id("stroke-width")
    public val STROKE_LINECAP: Int = Properties.id("stroke-linecap")
    public val STROKE_LINEJOIN: Int = Properties.id("stroke-linejoin")
    public val STROKE_MITERLIMIT: Int = Properties.id("stroke-miterlimit")
    public val STROKE_DASHARRAY: Int = Properties.id("stroke-dasharray")
    public val STROKE_DASHOFFSET: Int = Properties.id("stroke-dashoffset")
    public val MARKER_START: Int = Properties.id("marker-start")
    public val MARKER_MID: Int = Properties.id("marker-mid")
    public val MARKER_END: Int = Properties.id("marker-end")
    public val PAINT_ORDER: Int = Properties.id("paint-order")
    public val SHAPE_RENDERING: Int = Properties.id("shape-rendering")
    public val COLOR_INTERPOLATION: Int = Properties.id("color-interpolation")
    public val COLOR_INTERPOLATION_FILTERS: Int = Properties.id("color-interpolation-filters")
    public val TEXT_ANCHOR: Int = Properties.id("text-anchor")
    public val DOMINANT_BASELINE: Int = Properties.id("dominant-baseline")
    public val DISPLAY: Int = Properties.id("display")
    public val POSITION: Int = Properties.id("position")
    public val FLOAT: Int = Properties.id("float")
    public val CLEAR: Int = Properties.id("clear")
    public val BOX_SIZING: Int = Properties.id("box-sizing")
    public val WIDTH: Int = Properties.id("width")
    public val HEIGHT: Int = Properties.id("height")
    public val MIN_WIDTH: Int = Properties.id("min-width")
    public val MIN_HEIGHT: Int = Properties.id("min-height")
    public val MAX_WIDTH: Int = Properties.id("max-width")
    public val MAX_HEIGHT: Int = Properties.id("max-height")
    public val ASPECT_RATIO: Int = Properties.id("aspect-ratio")
    public val OVERFLOW_X: Int = Properties.id("overflow-x")
    public val OVERFLOW_Y: Int = Properties.id("overflow-y")
    public val OVERFLOW_CLIP_MARGIN: Int = Properties.id("overflow-clip-margin")
    public val VERTICAL_ALIGN: Int = Properties.id("vertical-align")
    public val UNICODE_BIDI: Int = Properties.id("unicode-bidi")
    public val Z_INDEX: Int = Properties.id("z-index")
    public val ZOOM: Int = Properties.id("zoom")
    public val CONTAIN: Int = Properties.id("contain")
    public val CONTENT_VISIBILITY: Int = Properties.id("content-visibility")
    public val CONTAINER_TYPE: Int = Properties.id("container-type")
    public val CONTAINER_NAME: Int = Properties.id("container-name")
    public val ISOLATION: Int = Properties.id("isolation")
    public val TABLE_LAYOUT: Int = Properties.id("table-layout")
    public val TEXT_OVERFLOW: Int = Properties.id("text-overflow")
    public val WEBKIT_LINE_CLAMP: Int = Properties.id("-webkit-line-clamp")
    public val WEBKIT_BOX_ORIENT: Int = Properties.id("-webkit-box-orient")
    public val WEBKIT_BOX_ALIGN: Int = Properties.id("-webkit-box-align")
    public val WEBKIT_BOX_PACK: Int = Properties.id("-webkit-box-pack")
    public val WEBKIT_BOX_DIRECTION: Int = Properties.id("-webkit-box-direction")
    public val WEBKIT_BOX_FLEX: Int = Properties.id("-webkit-box-flex")
    public val WEBKIT_BOX_ORDINAL_GROUP: Int = Properties.id("-webkit-box-ordinal-group")
    public val CONTENT: Int = Properties.id("content")
    public val COUNTER_INCREMENT: Int = Properties.id("counter-increment")
    public val COUNTER_RESET: Int = Properties.id("counter-reset")
    public val COUNTER_SET: Int = Properties.id("counter-set")
    public val OBJECT_FIT: Int = Properties.id("object-fit")
    public val OBJECT_POSITION: Int = Properties.id("object-position")
    public val BREAK_BEFORE: Int = Properties.id("break-before")
    public val BREAK_AFTER: Int = Properties.id("break-after")
    public val BREAK_INSIDE: Int = Properties.id("break-inside")
    public val PAGE: Int = Properties.id("page")
    public val BOX_DECORATION_BREAK: Int = Properties.id("box-decoration-break")
    public val INITIAL_LETTER: Int = Properties.id("initial-letter")
    public val SHAPE_OUTSIDE: Int = Properties.id("shape-outside")
    public val SHAPE_MARGIN: Int = Properties.id("shape-margin")
    public val SHAPE_IMAGE_THRESHOLD: Int = Properties.id("shape-image-threshold")
    public val FIELD_SIZING: Int = Properties.id("field-sizing")
    public val TEXT_BOX_TRIM: Int = Properties.id("text-box-trim")
    public val TEXT_BOX_EDGE: Int = Properties.id("text-box-edge")
    public val MARGIN_TOP: Int = Properties.id("margin-top")
    public val MARGIN_RIGHT: Int = Properties.id("margin-right")
    public val MARGIN_BOTTOM: Int = Properties.id("margin-bottom")
    public val MARGIN_LEFT: Int = Properties.id("margin-left")
    public val PADDING_TOP: Int = Properties.id("padding-top")
    public val PADDING_RIGHT: Int = Properties.id("padding-right")
    public val PADDING_BOTTOM: Int = Properties.id("padding-bottom")
    public val PADDING_LEFT: Int = Properties.id("padding-left")
    public val TOP: Int = Properties.id("top")
    public val RIGHT: Int = Properties.id("right")
    public val BOTTOM: Int = Properties.id("bottom")
    public val LEFT: Int = Properties.id("left")
    public val BORDER_TOP_WIDTH: Int = Properties.id("border-top-width")
    public val BORDER_RIGHT_WIDTH: Int = Properties.id("border-right-width")
    public val BORDER_BOTTOM_WIDTH: Int = Properties.id("border-bottom-width")
    public val BORDER_LEFT_WIDTH: Int = Properties.id("border-left-width")
    public val BORDER_TOP_STYLE: Int = Properties.id("border-top-style")
    public val BORDER_RIGHT_STYLE: Int = Properties.id("border-right-style")
    public val BORDER_BOTTOM_STYLE: Int = Properties.id("border-bottom-style")
    public val BORDER_LEFT_STYLE: Int = Properties.id("border-left-style")
    public val BORDER_TOP_COLOR: Int = Properties.id("border-top-color")
    public val BORDER_RIGHT_COLOR: Int = Properties.id("border-right-color")
    public val BORDER_BOTTOM_COLOR: Int = Properties.id("border-bottom-color")
    public val BORDER_LEFT_COLOR: Int = Properties.id("border-left-color")
    public val BORDER_TOP_LEFT_RADIUS: Int = Properties.id("border-top-left-radius")
    public val BORDER_TOP_RIGHT_RADIUS: Int = Properties.id("border-top-right-radius")
    public val BORDER_BOTTOM_RIGHT_RADIUS: Int = Properties.id("border-bottom-right-radius")
    public val BORDER_BOTTOM_LEFT_RADIUS: Int = Properties.id("border-bottom-left-radius")
    public val BORDER_IMAGE_SOURCE: Int = Properties.id("border-image-source")
    public val BORDER_IMAGE_SLICE: Int = Properties.id("border-image-slice")
    public val BORDER_IMAGE_WIDTH: Int = Properties.id("border-image-width")
    public val BORDER_IMAGE_OUTSET: Int = Properties.id("border-image-outset")
    public val BORDER_IMAGE_REPEAT: Int = Properties.id("border-image-repeat")
    public val BACKGROUND_COLOR: Int = Properties.id("background-color")
    public val BACKGROUND_IMAGE: Int = Properties.id("background-image")
    public val BACKGROUND_POSITION_X: Int = Properties.id("background-position-x")
    public val BACKGROUND_POSITION_Y: Int = Properties.id("background-position-y")
    public val BACKGROUND_SIZE: Int = Properties.id("background-size")
    public val BACKGROUND_REPEAT: Int = Properties.id("background-repeat")
    public val BACKGROUND_ATTACHMENT: Int = Properties.id("background-attachment")
    public val BACKGROUND_ORIGIN: Int = Properties.id("background-origin")
    public val BACKGROUND_CLIP: Int = Properties.id("background-clip")
    public val BACKGROUND_BLEND_MODE: Int = Properties.id("background-blend-mode")
    public val FLEX_DIRECTION: Int = Properties.id("flex-direction")
    public val FLEX_WRAP: Int = Properties.id("flex-wrap")
    public val FLEX_GROW: Int = Properties.id("flex-grow")
    public val FLEX_SHRINK: Int = Properties.id("flex-shrink")
    public val FLEX_BASIS: Int = Properties.id("flex-basis")
    public val ORDER: Int = Properties.id("order")
    public val ALIGN_ITEMS: Int = Properties.id("align-items")
    public val ALIGN_SELF: Int = Properties.id("align-self")
    public val ALIGN_CONTENT: Int = Properties.id("align-content")
    public val JUSTIFY_CONTENT: Int = Properties.id("justify-content")
    public val JUSTIFY_ITEMS: Int = Properties.id("justify-items")
    public val JUSTIFY_SELF: Int = Properties.id("justify-self")
    public val ROW_GAP: Int = Properties.id("row-gap")
    public val COLUMN_GAP: Int = Properties.id("column-gap")
    public val GRID_TEMPLATE_COLUMNS: Int = Properties.id("grid-template-columns")
    public val GRID_TEMPLATE_ROWS: Int = Properties.id("grid-template-rows")
    public val GRID_TEMPLATE_AREAS: Int = Properties.id("grid-template-areas")
    public val GRID_AUTO_COLUMNS: Int = Properties.id("grid-auto-columns")
    public val GRID_AUTO_ROWS: Int = Properties.id("grid-auto-rows")
    public val GRID_AUTO_FLOW: Int = Properties.id("grid-auto-flow")
    public val GRID_ROW_START: Int = Properties.id("grid-row-start")
    public val GRID_COLUMN_START: Int = Properties.id("grid-column-start")
    public val GRID_ROW_END: Int = Properties.id("grid-row-end")
    public val GRID_COLUMN_END: Int = Properties.id("grid-column-end")
    public val COLUMN_COUNT: Int = Properties.id("column-count")
    public val COLUMN_WIDTH: Int = Properties.id("column-width")
    public val COLUMN_FILL: Int = Properties.id("column-fill")
    public val COLUMN_SPAN: Int = Properties.id("column-span")
    public val COLUMN_RULE_WIDTH: Int = Properties.id("column-rule-width")
    public val COLUMN_RULE_STYLE: Int = Properties.id("column-rule-style")
    public val COLUMN_RULE_COLOR: Int = Properties.id("column-rule-color")
    public val OPACITY: Int = Properties.id("opacity")
    public val TRANSFORM: Int = Properties.id("transform")
    public val TRANSFORM_ORIGIN: Int = Properties.id("transform-origin")
    public val TRANSFORM_BOX: Int = Properties.id("transform-box")
    public val TRANSFORM_STYLE: Int = Properties.id("transform-style")
    public val TRANSLATE: Int = Properties.id("translate")
    public val ROTATE: Int = Properties.id("rotate")
    public val SCALE: Int = Properties.id("scale")
    public val PERSPECTIVE: Int = Properties.id("perspective")
    public val PERSPECTIVE_ORIGIN: Int = Properties.id("perspective-origin")
    public val BACKFACE_VISIBILITY: Int = Properties.id("backface-visibility")
    public val OFFSET_PATH: Int = Properties.id("offset-path")
    public val OFFSET_DISTANCE: Int = Properties.id("offset-distance")
    public val OFFSET_ROTATE: Int = Properties.id("offset-rotate")
    public val OFFSET_ANCHOR: Int = Properties.id("offset-anchor")
    public val OFFSET_POSITION: Int = Properties.id("offset-position")
    public val FILTER: Int = Properties.id("filter")
    public val OVERLAY: Int = Properties.id("overlay")
    public val BACKDROP_FILTER: Int = Properties.id("backdrop-filter")
    public val MIX_BLEND_MODE: Int = Properties.id("mix-blend-mode")
    public val BOX_SHADOW: Int = Properties.id("box-shadow")
    public val CLIP_PATH: Int = Properties.id("clip-path")
    public val CLIP: Int = Properties.id("clip")
    public val MASK_IMAGE: Int = Properties.id("mask-image")
    public val MASK_POSITION: Int = Properties.id("mask-position")
    public val MASK_SIZE: Int = Properties.id("mask-size")
    public val MASK_REPEAT: Int = Properties.id("mask-repeat")
    public val MASK_ORIGIN: Int = Properties.id("mask-origin")
    public val MASK_CLIP: Int = Properties.id("mask-clip")
    public val MASK_COMPOSITE: Int = Properties.id("mask-composite")
    public val MASK_MODE: Int = Properties.id("mask-mode")
    public val MASK_TYPE: Int = Properties.id("mask-type")
    public val OUTLINE_WIDTH: Int = Properties.id("outline-width")
    public val OUTLINE_STYLE: Int = Properties.id("outline-style")
    public val OUTLINE_COLOR: Int = Properties.id("outline-color")
    public val OUTLINE_OFFSET: Int = Properties.id("outline-offset")
    public val TEXT_DECORATION_LINE: Int = Properties.id("text-decoration-line")
    public val TEXT_DECORATION_STYLE: Int = Properties.id("text-decoration-style")
    public val TEXT_DECORATION_COLOR: Int = Properties.id("text-decoration-color")
    public val TEXT_DECORATION_THICKNESS: Int = Properties.id("text-decoration-thickness")
    public val WILL_CHANGE: Int = Properties.id("will-change")
    public val APPEARANCE: Int = Properties.id("appearance")
    public val RESIZE: Int = Properties.id("resize")
    public val USER_SELECT: Int = Properties.id("user-select")
    public val TOUCH_ACTION: Int = Properties.id("touch-action")
    public val SCROLL_BEHAVIOR: Int = Properties.id("scroll-behavior")
    public val SCROLL_SNAP_TYPE: Int = Properties.id("scroll-snap-type")
    public val SCROLL_SNAP_ALIGN: Int = Properties.id("scroll-snap-align")
    public val SCROLL_SNAP_STOP: Int = Properties.id("scroll-snap-stop")
    public val SCROLL_MARGIN_TOP: Int = Properties.id("scroll-margin-top")
    public val SCROLL_MARGIN_RIGHT: Int = Properties.id("scroll-margin-right")
    public val SCROLL_MARGIN_BOTTOM: Int = Properties.id("scroll-margin-bottom")
    public val SCROLL_MARGIN_LEFT: Int = Properties.id("scroll-margin-left")
    public val SCROLL_PADDING_TOP: Int = Properties.id("scroll-padding-top")
    public val SCROLL_PADDING_RIGHT: Int = Properties.id("scroll-padding-right")
    public val SCROLL_PADDING_BOTTOM: Int = Properties.id("scroll-padding-bottom")
    public val SCROLL_PADDING_LEFT: Int = Properties.id("scroll-padding-left")
    public val OVERSCROLL_BEHAVIOR_X: Int = Properties.id("overscroll-behavior-x")
    public val OVERSCROLL_BEHAVIOR_Y: Int = Properties.id("overscroll-behavior-y")
    public val OVERFLOW_ANCHOR: Int = Properties.id("overflow-anchor")
    public val SCROLLBAR_WIDTH: Int = Properties.id("scrollbar-width")
    public val SCROLLBAR_GUTTER: Int = Properties.id("scrollbar-gutter")
    public val WEBKIT_TAP_HIGHLIGHT_COLOR: Int = Properties.id("-webkit-tap-highlight-color")
    public val WEBKIT_USER_DRAG: Int = Properties.id("-webkit-user-drag")
    public val WEBKIT_FONT_SMOOTHING: Int = Properties.id("-webkit-font-smoothing")
    public val ANIMATION_NAME: Int = Properties.id("animation-name")
    public val ANIMATION_DURATION: Int = Properties.id("animation-duration")
    public val ANIMATION_TIMING_FUNCTION: Int = Properties.id("animation-timing-function")
    public val ANIMATION_DELAY: Int = Properties.id("animation-delay")
    public val ANIMATION_ITERATION_COUNT: Int = Properties.id("animation-iteration-count")
    public val ANIMATION_DIRECTION: Int = Properties.id("animation-direction")
    public val ANIMATION_FILL_MODE: Int = Properties.id("animation-fill-mode")
    public val ANIMATION_PLAY_STATE: Int = Properties.id("animation-play-state")
    public val ANIMATION_COMPOSITION: Int = Properties.id("animation-composition")
    public val TRANSITION_PROPERTY: Int = Properties.id("transition-property")
    public val TRANSITION_DURATION: Int = Properties.id("transition-duration")
    public val TRANSITION_TIMING_FUNCTION: Int = Properties.id("transition-timing-function")
    public val TRANSITION_DELAY: Int = Properties.id("transition-delay")
    public val TRANSITION_BEHAVIOR: Int = Properties.id("transition-behavior")
    public val X: Int = Properties.id("x")
    public val Y: Int = Properties.id("y")
    public val CX: Int = Properties.id("cx")
    public val CY: Int = Properties.id("cy")
    public val R: Int = Properties.id("r")
    public val RX: Int = Properties.id("rx")
    public val RY: Int = Properties.id("ry")
    public val D: Int = Properties.id("d")
    public val STOP_COLOR: Int = Properties.id("stop-color")
    public val STOP_OPACITY: Int = Properties.id("stop-opacity")
    public val FLOOD_COLOR: Int = Properties.id("flood-color")
    public val FLOOD_OPACITY: Int = Properties.id("flood-opacity")
    public val LIGHTING_COLOR: Int = Properties.id("lighting-color")
    public val VECTOR_EFFECT: Int = Properties.id("vector-effect")
    public val BASELINE_SHIFT: Int = Properties.id("baseline-shift")
    public val ALIGNMENT_BASELINE: Int = Properties.id("alignment-baseline")
    public val BLOCK_SIZE: Int = Properties.id("block-size")
    public val INLINE_SIZE: Int = Properties.id("inline-size")
    public val MIN_BLOCK_SIZE: Int = Properties.id("min-block-size")
    public val MIN_INLINE_SIZE: Int = Properties.id("min-inline-size")
    public val MAX_BLOCK_SIZE: Int = Properties.id("max-block-size")
    public val MAX_INLINE_SIZE: Int = Properties.id("max-inline-size")
    public val MARGIN_BLOCK_START: Int = Properties.id("margin-block-start")
    public val MARGIN_BLOCK_END: Int = Properties.id("margin-block-end")
    public val MARGIN_INLINE_START: Int = Properties.id("margin-inline-start")
    public val MARGIN_INLINE_END: Int = Properties.id("margin-inline-end")
    public val PADDING_BLOCK_START: Int = Properties.id("padding-block-start")
    public val PADDING_BLOCK_END: Int = Properties.id("padding-block-end")
    public val PADDING_INLINE_START: Int = Properties.id("padding-inline-start")
    public val PADDING_INLINE_END: Int = Properties.id("padding-inline-end")
    public val INSET_BLOCK_START: Int = Properties.id("inset-block-start")
    public val INSET_BLOCK_END: Int = Properties.id("inset-block-end")
    public val INSET_INLINE_START: Int = Properties.id("inset-inline-start")
    public val INSET_INLINE_END: Int = Properties.id("inset-inline-end")
    public val BORDER_BLOCK_START_WIDTH: Int = Properties.id("border-block-start-width")
    public val BORDER_BLOCK_END_WIDTH: Int = Properties.id("border-block-end-width")
    public val BORDER_INLINE_START_WIDTH: Int = Properties.id("border-inline-start-width")
    public val BORDER_INLINE_END_WIDTH: Int = Properties.id("border-inline-end-width")
    public val BORDER_BLOCK_START_STYLE: Int = Properties.id("border-block-start-style")
    public val BORDER_BLOCK_END_STYLE: Int = Properties.id("border-block-end-style")
    public val BORDER_INLINE_START_STYLE: Int = Properties.id("border-inline-start-style")
    public val BORDER_INLINE_END_STYLE: Int = Properties.id("border-inline-end-style")
    public val BORDER_BLOCK_START_COLOR: Int = Properties.id("border-block-start-color")
    public val BORDER_BLOCK_END_COLOR: Int = Properties.id("border-block-end-color")
    public val BORDER_INLINE_START_COLOR: Int = Properties.id("border-inline-start-color")
    public val BORDER_INLINE_END_COLOR: Int = Properties.id("border-inline-end-color")
    public val BORDER_START_START_RADIUS: Int = Properties.id("border-start-start-radius")
    public val BORDER_START_END_RADIUS: Int = Properties.id("border-start-end-radius")
    public val BORDER_END_START_RADIUS: Int = Properties.id("border-end-start-radius")
    public val BORDER_END_END_RADIUS: Int = Properties.id("border-end-end-radius")
    public val OVERFLOW_BLOCK: Int = Properties.id("overflow-block")
    public val OVERFLOW_INLINE: Int = Properties.id("overflow-inline")
    public val OVERSCROLL_BEHAVIOR_BLOCK: Int = Properties.id("overscroll-behavior-block")
    public val OVERSCROLL_BEHAVIOR_INLINE: Int = Properties.id("overscroll-behavior-inline")
    public val SCROLL_MARGIN_BLOCK_START: Int = Properties.id("scroll-margin-block-start")
    public val SCROLL_MARGIN_BLOCK_END: Int = Properties.id("scroll-margin-block-end")
    public val SCROLL_MARGIN_INLINE_START: Int = Properties.id("scroll-margin-inline-start")
    public val SCROLL_MARGIN_INLINE_END: Int = Properties.id("scroll-margin-inline-end")
    public val SCROLL_PADDING_BLOCK_START: Int = Properties.id("scroll-padding-block-start")
    public val SCROLL_PADDING_BLOCK_END: Int = Properties.id("scroll-padding-block-end")
    public val SCROLL_PADDING_INLINE_START: Int = Properties.id("scroll-padding-inline-start")
    public val SCROLL_PADDING_INLINE_END: Int = Properties.id("scroll-padding-inline-end")
}
