package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.css.ComputedStyle
import io.github.yuroyami.kiteweb.css.CssValue
import io.github.yuroyami.kiteweb.css.P
import io.github.yuroyami.kiteweb.dom.KiteElement
import io.github.yuroyami.kiteweb.dom.KiteNode

@InternalKiteWebApi
public enum class BoxKind {
    /** Holds blocks, or lines, by the display of its style. */
    BOX,
    /** A piece of a line that holds other pieces, such as a `span`. */
    INLINE,
    TEXT,
    /** `br` and `wbr`. */
    BREAK, WORD_BREAK,
    /** A picture, a video, a frame: something with a size of its own. */
    REPLACED,
    /** The `svg` element, whose inside has a layout of its own. */
    SVG,
}

/**
 * One box of the page. The tree of boxes follows the tree of elements, with boxes that no element stands for where CSS asks for them.
 * A box lives as long as its element keeps its kind, and it remembers its last layouts.
 */
@InternalKiteWebApi
public class LayoutBox internal constructor(internal val clock: Clock, public val node: KiteNode?, public var css: ComputedStyle, public val kind: BoxKind, /** `before`, `after`, `marker`, or null. */ public val pseudo: String? = null) {
    public var parent: LayoutBox? = null
    public var children: List<LayoutBox> = emptyList()
    internal var style: LayoutStyle = LayoutStyle.of(css)
        private set
    public val element: KiteElement? get() = node as? KiteElement
    public val isAnonymous: Boolean get() = node == null

    /** What a text that the browser makes waits for: a counter or a quote. */
    internal var waits: CssValue? = null
    /** The text of a text box. */
    public var text: String = ""
    /** The marker outside of a list item. */
    public var marker: LayoutBox? = null
    /** The `legend` that stands in the border of a fieldset, and how much more room than the border it takes. */
    public var legend: LayoutBox? = null
    internal var legendRoom = 0
    /** Where the text of a box starts in the text of its node: more than zero after a `::first-letter`. */
    internal var textStart = 0
    /** Text that the browser made, from `content` or for a marker. */
    public var isGenerated: Boolean = false
    internal var firstLine: ComputedStyle? = null
    /** Set for controls such as `input`, whose size does not come from what is inside. */
    public var control: Control? = null
    /** The place of a cell and what it covers, from the attributes. */
    internal var columnSpan = 1
    internal var rowSpan = 1

    /** Whether the children are lines and not blocks. */
    internal var hasInlineChildren = false
    /** The text and the pieces of the lines, kept as long as nothing inside changes. */
    internal var inline: InlineContent? = null

    // ---- What is known from the last layouts ----
    internal val memory = ArrayList<Remembered>(1)
    internal var minMax: MinMax? = null
    /** The pieces of the box in the last finished layout of the page. */
    public var pieces: List<Piece> = emptyList()
    /** The layout of the page that [pieces] come from. */
    internal var placedBy = -1
    /** How far the content is scrolled, in units. */
    public var scrollX: Int = 0; public var scrollY: Int = 0
    public val firstFragment: BoxFragment? get() = pieces.firstOrNull()?.fragment as? BoxFragment

    internal fun changeStyle(s: ComputedStyle) { css = s; style = LayoutStyle.of(s) }

    private var marked = -1
    /** Forgets what is known about the box and all around it. The walk ends at a box that was marked since the last layout. */
    internal fun markDirty() {
        var b: LayoutBox? = this
        // Only the nearest block has text that this box is a part of.
        var hasText = true
        while (b != null && b.marked != clock.now) {
            b.marked = clock.now; b.memory.clear(); b.minMax = null
            if (hasText) { b.inline = null; if (b.kind == BoxKind.BOX && b !== this) hasText = false }
            b = b.parent
        }
        // The block can have been marked for another reason, and still hold the old text.
        if (hasText) { b = parent; while (b != null) { b.inline = null; if (b.kind == BoxKind.BOX) break; b = b.parent } }
        inline = null
    }

    public val isInlineLevel: Boolean get() = kind == BoxKind.INLINE || kind == BoxKind.TEXT || kind == BoxKind.BREAK || kind == BoxKind.WORD_BREAK || style.isInlineLevel && !style.isOutOfFlow && !style.isFloat
    /** Whether the box stands in a line as one piece. */
    public val isAtomic: Boolean get() = kind == BoxKind.REPLACED || kind == BoxKind.SVG || kind == BoxKind.BOX && style.isInlineLevel
    public val isText: Boolean get() = kind == BoxKind.TEXT
    public val isReplaced: Boolean get() = kind == BoxKind.REPLACED || kind == BoxKind.SVG
    internal val isFlowRoot get() = element?.isHtml("fieldset") == true || style.isFlowRoot || isReplaced || control != null || parent == null || parent!!.parent == null && isAnonymousTop(parent!!) || isAtomic
    /** Whether [b] is the box around the first element of the page. */
    private fun isAnonymousTop(b: LayoutBox) = b.node == null && pseudo == null
    public val direction: Direction get() = style.direction

    override fun toString(): String = (if (pseudo != null) "::$pseudo " else "") + (if (isText) "\"$text\"" else (element?.localName ?: "anonymous") + " " + style.display)
}

/** A control of a form, which gets its size from its type. */
@InternalKiteWebApi
public class Control internal constructor(public val type: String, /** The width in letters, or 0. */ public val columns: Int, public val rows: Int)

/** Counts the layouts of a page. */
/** What the painter asks about a box. */
@InternalKiteWebApi
public val LayoutBox.position: Position get() = style.position
@InternalKiteWebApi
public val LayoutBox.isFloat: Boolean get() = style.isFloat
@InternalKiteWebApi
public val LayoutBox.isOutOfFlow: Boolean get() = style.isOutOfFlow
@InternalKiteWebApi
public val LayoutBox.clipsX: Boolean get() = style.clipsX
@InternalKiteWebApi
public val LayoutBox.clipsY: Boolean get() = style.clipsY
@InternalKiteWebApi
public val LayoutBox.scrolls: Boolean get() = style.scrolls && kind != BoxKind.INLINE
@InternalKiteWebApi
public val LayoutBox.containsPaint: Boolean get() = style.containsPaint
@InternalKiteWebApi
public val LayoutBox.isTransformed: Boolean get() = style.isTransformed && kind != BoxKind.INLINE
@InternalKiteWebApi
public val LayoutBox.isTableWithJoinedBorders: Boolean get() = style.inner == Inner.TABLE && css.word(P.BORDER_COLLAPSE) == "collapse"
@InternalKiteWebApi
public val LayoutBox.role: Role get() = style.role
/** Whether the children are items of a flex box or a grid, whose `z-index` counts without a position. */
@InternalKiteWebApi
public val LayoutBox.holdsItems: Boolean get() = style.inner == Inner.FLEX || style.inner == Inner.GRID || style.inner == Inner.OLD_BOX

internal class Clock { var now = 0 }

/** The sides where the content starts, which nobody can scroll past. A flex box can turn its axes around. */
internal fun LayoutBox.startSides(): List<Int> {
    val d = direction
    if (style.inner != Inner.FLEX || kind == BoxKind.TEXT) return listOf(d.inlineStart, d.blockStart)
    val main = css.word(P.FLEX_DIRECTION); val turned = main.endsWith("reverse"); val crossTurned = css.word(P.FLEX_WRAP) == "wrap-reverse"
    val isRow = main.startsWith("row")
    return listOf(if (if (isRow) turned else crossTurned) d.inlineEnd else d.inlineStart, if (if (isRow) crossTurned else turned) d.blockEnd else d.blockStart)
}
