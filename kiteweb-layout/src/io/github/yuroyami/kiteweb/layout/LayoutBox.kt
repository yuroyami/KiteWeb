package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.css.ComputedStyle
import io.github.yuroyami.kiteweb.css.CssValue
import io.github.yuroyami.kiteweb.css.P
import io.github.yuroyami.kiteweb.dom.KiteElement
import io.github.yuroyami.kiteweb.dom.KiteNode

internal enum class BoxKind {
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
internal class LayoutBox(val clock: Clock, val node: KiteNode?, var css: ComputedStyle, val kind: BoxKind, /** `before`, `after`, `marker`, or null. */ val pseudo: String? = null) {
    var parent: LayoutBox? = null
    var children: List<LayoutBox> = emptyList()
    var style: LayoutStyle = LayoutStyle.of(css)
        private set
    val element: KiteElement? get() = node as? KiteElement
    val isAnonymous get() = node == null

    /** What a text that the browser makes waits for: a counter or a quote. */
    var waits: CssValue? = null
    /** The text of a text box. */
    var text: String = ""
    /** The marker outside of a list item. */
    var marker: LayoutBox? = null
    /** Where the text of a box starts in the text of its node: more than zero after a `::first-letter`. */
    var textStart = 0
    /** Text that the browser made, from `content` or for a marker. */
    var isGenerated = false
    var firstLine: ComputedStyle? = null
    /** Set for controls such as `input`, whose size does not come from what is inside. */
    var control: Control? = null
    /** The place of a cell and what it covers, from the attributes. */
    var columnSpan = 1
    var rowSpan = 1

    /** Whether the children are lines and not blocks. */
    var hasInlineChildren = false
    /** The text and the pieces of the lines, kept as long as nothing inside changes. */
    var inline: InlineContent? = null

    // ---- What is known from the last layouts ----
    val memory = ArrayList<Remembered>(1)
    var minMax: MinMax? = null
    /** The pieces of the box in the last finished layout of the page. */
    var pieces: List<Piece> = emptyList()
    /** The layout of the page that [pieces] come from. */
    var placedBy = -1
    /** How far the content is scrolled, in units. */
    var scrollX = 0; var scrollY = 0
    val firstFragment: BoxFragment? get() = pieces.firstOrNull()?.fragment as? BoxFragment

    fun changeStyle(s: ComputedStyle) { css = s; style = LayoutStyle.of(s) }

    private var marked = -1
    /** Forgets what is known about the box and all around it. The walk ends at a box that was marked since the last layout. */
    fun markDirty() {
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

    val isInlineLevel get() = kind == BoxKind.INLINE || kind == BoxKind.TEXT || kind == BoxKind.BREAK || kind == BoxKind.WORD_BREAK || style.isInlineLevel && !style.isOutOfFlow && !style.isFloat
    /** Whether the box stands in a line as one piece. */
    val isAtomic get() = kind == BoxKind.REPLACED || kind == BoxKind.SVG || kind == BoxKind.BOX && style.isInlineLevel
    val isText get() = kind == BoxKind.TEXT
    val isReplaced get() = kind == BoxKind.REPLACED || kind == BoxKind.SVG
    val isFlowRoot get() = style.isFlowRoot || isReplaced || control != null || parent == null || parent!!.parent == null && isAnonymousTop(parent!!) || isAtomic
    /** Whether [b] is the box around the first element of the page. */
    private fun isAnonymousTop(b: LayoutBox) = b.node == null && pseudo == null
    val direction get() = style.direction

    override fun toString() = (if (pseudo != null) "::$pseudo " else "") + (if (isText) "\"$text\"" else (element?.localName ?: "anonymous") + " " + style.display)
}

/** A control of a form, which gets its size from its type. */
internal class Control(val type: String, /** The width in letters, or 0. */ val columns: Int, val rows: Int)

/** Counts the layouts of a page. */
internal class Clock { var now = 0 }

/** The sides where the content starts, which nobody can scroll past. A flex box can turn its axes around. */
internal fun LayoutBox.startSides(): List<Int> {
    val d = direction
    if (style.inner != Inner.FLEX || kind == BoxKind.TEXT) return listOf(d.inlineStart, d.blockStart)
    val main = css.word(P.FLEX_DIRECTION); val turned = main.endsWith("reverse"); val crossTurned = css.word(P.FLEX_WRAP) == "wrap-reverse"
    val isRow = main.startsWith("row")
    return listOf(if (if (isRow) turned else crossTurned) d.inlineEnd else d.inlineStart, if (if (isRow) crossTurned else turned) d.blockEnd else d.blockStart)
}
