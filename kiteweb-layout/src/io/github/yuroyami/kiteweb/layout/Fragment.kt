package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.css.ComputedStyle

/** A rectangle on the page, in units. */
@InternalKiteWebApi
public class Rect internal constructor(public val x: Int, public val y: Int, public val width: Int, public val height: Int) {
    public val right: Int get() = x plusSafe width
    public val bottom: Int get() = y plusSafe height
    public fun moved(dx: Int, dy: Int): Rect = if (dx == 0 && dy == 0) this else Rect(x plusSafe dx, y plusSafe dy, width, height)
    public fun covering(o: Rect): Rect { val l = minOf(x, o.x); val t = minOf(y, o.y); return Rect(l, t, (maxOf(right, o.right).toLong() - l).coerceAtMost(MAX_UNITS.toLong()).toInt(), (maxOf(bottom, o.bottom).toLong() - t).coerceAtMost(MAX_UNITS.toLong()).toInt()) }
    public fun contains(px: Int, py: Int): Boolean = px in x until right && py in y until bottom
    public override fun equals(other: Any?): Boolean = other is Rect && other.x == x && other.y == y && other.width == width && other.height == height
    public override fun hashCode(): Int = x * 31 + y * 17 + width * 7 + height
    public override fun toString(): String = "${x.px},${y.px} ${width.px}x${height.px}"
}

/** The finished layout of a box or of a part of it. It never changes, so two pages of a history can share it. */
@InternalKiteWebApi
public sealed class Fragment protected constructor(public val width: Int, public val height: Int) {
    public class Child internal constructor(public val fragment: Fragment, /** The place in the border box of the parent. */ public val x: Int, public val y: Int)
    public open val children: List<Child> get() = emptyList()
    /** The boxes with `position: absolute` or `fixed` that still look for the box that they belong to. */
    internal open val seekers: List<Seeker> get() = emptyList()
    /** What the content covers, in the place of this fragment, or null when it stays inside. */
    public open val overflow: Rect? get() = null
}

/** One line, as tall as its content asks. */
@InternalKiteWebApi
public class LineFragment internal constructor(width: Int, height: Int, override public val children: List<Child>, public val baseline: Int, override internal val seekers: List<Seeker>, override public val overflow: Rect?, public val start: Int, public val end: Int, /** Whether text can stand here though nothing is in it. */ public val isEmpty: Boolean) : Fragment(width, height)

/** A part of a text on one line, in one font and one direction. */
@InternalKiteWebApi
public class TextFragment internal constructor(
    width: Int, height: Int, public val box: LayoutBox, internal val content: InlineContent, public val start: Int, public val end: Int, public val shape: Shape?, public val pick: FontPick?, public val css: ComputedStyle,
    /** From the top of the fragment to the baseline. */
    public val baseline: Int,
    /** Space after each cluster of letters, and after each space on top of that. */
    public val letterSpace: Double, public val wordSpace: Double,
    public val isRtl: Boolean, public val orientation: Orientation, /** Text that is not in the page: an ellipsis or a hyphen. */ public val isAdded: Boolean = false,
    /** More space after each space and each wide letter, to fill the line. */
    public val spread: Double = 0.0,
) : Fragment(width, height) {
    /** The text of the whole block, which [start] and [end] count in. */
    public val blockText: String get() = content.text
    /** The part of this text that the characters from [from] to [to] of its node are, as places in [blockText], or null. */
    public fun part(from: Int, to: Int): IntRange? { val m = content.maps[box] ?: return null; val a = maxOf(m.contentOf(from), start); val b = minOf(m.contentOf(to), end); return if (a >= b) null else a..b }
    /** Where the character [at] of the content starts, from the line-left side, in pixels. */
    public fun edge(at: Int): Double {
        val s = shape; val p = pick
        if (s == null || p == null) return if ((at > start) != isRtl) (if (box.direction.isVertical) height else width).px else 0.0
        val n = (at - start).coerceIn(0, end - start)
        var x = s.before[n] * p.size
        if (letterSpace != 0.0 || wordSpace != 0.0 || spread != 0.0) for (i in 0 until n) {
            if (letterSpace != 0.0 && s.isStart[i]) x += letterSpace
            if (content.text[start + i] == ' ' || content.text[start + i] == '\u00A0') x += wordSpace + spread
        }
        return if (isRtl) (if (box.direction.isVertical) height else width).px - x else x
    }
    /** The part from [from] to [to] of the text of the node, or null when none of it is here. */
    public fun range(from: Int, to: Int): Rect? {
        val a = (content.maps[box]?.contentOf(from) ?: return null); val b = (content.maps[box]?.contentOf(to) ?: return null)
        if (a > end || b < start || (a == end || b == start) && a != b && end > start && !(b == start && a == start)) return null
        val x = edge(maxOf(a, start)); val y = edge(minOf(b, end))
        val l = minOf(x, y).units(); val w = kotlin.math.abs(y - x).units()
        return if (box.direction.isVertical) Rect(0, if (box.direction.mode.isFlippedInline) height - l - w else l, width, w) else Rect(l, 0, w, height)
    }
}
@InternalKiteWebApi
public enum class Orientation { HORIZONTAL, /** Letters that lie on their side. */ TURNED, UPRIGHT, TURNED_LEFT }

/** A box, or the part of an inline box on one line. */
@InternalKiteWebApi
public class BoxFragment internal constructor(
    width: Int, height: Int, public val box: LayoutBox, override public val children: List<Child>,
    public val border: Sides, public val padding: Sides,
    /** The first and the last baseline, from the block start of the box in its own direction, or [INDEFINITE]. */
    public val firstBaseline: Int, public val lastBaseline: Int,
    override internal val seekers: List<Seeker>, override public val overflow: Rect?,
    /** For a part of a box: whether the start and the end of the box are in it. */
    public val hasStart: Boolean = true, public val hasEnd: Boolean = true,
    /** The place of the lines of a grid or a table, for the painter and for scripts. */
    public val extra: Any? = null,
    /** Which borders of a cell a table with joined borders lets the cell draw. */
    public val style: ComputedStyle = box.css,
) : Fragment(width, height) {
    /** How far below its block start the border of a fieldset begins, and the legend that interrupts it. */
    public var frameStart: Int = 0
    public var legend: Child? = null
    /** The margins that a flex box or a grid gave to `auto`: top, right, bottom, left. */
    public var autoMargins: IntArray? = null
    public val isInlineBox: Boolean get() = box.kind == BoxKind.INLINE
    /** The area inside of the borders. */
    public val paddingWidth: Int get() = (width - border.left - border.right).atLeastZero()
    public val paddingHeight: Int get() = (height - border.top - border.bottom).atLeastZero()
}
/** Physical sides. */
@InternalKiteWebApi
public class Sides internal constructor(public val top: Int, public val right: Int, public val bottom: Int, public val left: Int) {
    public operator fun plus(o: Sides): Sides = Sides(top + o.top, right + o.right, bottom + o.bottom, left + o.left)
    public companion object { public val NONE: Sides = Sides(0, 0, 0, 0); internal fun of(e: Edges, d: Direction) = if (e === Edges.NONE) NONE else Sides(e.physical(d, TOP), e.physical(d, RIGHT), e.physical(d, BOTTOM), e.physical(d, LEFT)) }
}

/** A box out of the flow, on its way up to the box that holds it. */
internal class Seeker(
    val box: LayoutBox,
    /** Where it would stand in the flow, in the border box of the fragment that carries this. */
    val x: Int, val y: Int,
    /** Which corner or edge of the box stands there, by the direction of the parent. */
    val direction: Direction, val inlineEdge: Edge, val blockEdge: Edge,
    /** The inline box that holds it, and where that box is. */
    val holder: LayoutBox? = null, val holderRect: Rect? = null,
) {
    enum class Edge { START, CENTER, END }
    fun moved(dx: Int, dy: Int) = if (dx == 0 && dy == 0) this else Seeker(box, x plusSafe dx, y plusSafe dy, direction, inlineEdge, blockEdge, holder, holderRect?.moved(dx, dy))
}

/** Where a layout goes on in the next column or page. */
internal class BreakToken(
    val box: LayoutBox,
    /** How much of the box is on the pages before. */
    val consumed: Int,
    /** The tokens of the children that did not end, and of those that did not start. */
    val children: List<BreakToken>,
    /** The first child that has not started. */
    val next: Int,
    /** Whether the whole box moved to the next page. */
    val isBefore: Boolean = false,
    /** The place in the lines. */
    val item: Int = 0, val offset: Int = 0,
    val isForced: Boolean = false,
    /** The element that stops the columns here and goes across all of them. */
    val across: LayoutBox? = null,
) {
    fun crossing(): LayoutBox? { var t: BreakToken? = this; while (t != null) { if (t.across != null) return t.across; t = t.children.lastOrNull() }; return null }
}

/** The space that a parent gives to a box. The same space gives the same fragment, as long as the box does not change. */
internal class Space(
    /** The direction of the container, by which all sizes here go. */
    val direction: Direction,
    /** The space that is there. */
    val inline: Int, val block: Int,
    /** What percentages count from. */
    val percentInline: Int, val percentBlock: Int,
    /** The size of the border box when the parent decides it. */
    val fixedInline: Int = INDEFINITE, val fixedBlock: Int = INDEFINITE,
    /** Whether percentages inside count from the fixed block size. */
    val isFixedBlockDefinite: Boolean = true,
    /** Whether `width: auto` fills the space, as blocks do, or shrinks to the content. */
    val fills: Boolean = false,
    val fillsBlock: Boolean = false,
    // The flow of blocks.
    val margin: Strut = Strut.ZERO,
    /** Where the box stands in its flow root, before [margin]. */
    val flowInline: Int = 0, val flowBlock: Int = 0,
    val floats: Floats? = null,
    /** The place of the top of the box when a layout before found that floats need it. */
    val forcedBlock: Int = INDEFINITE,
    val pages: Pages? = null, val token: BreakToken? = null,
    /** A baseline that the parent wants at this place, for cells. */
    val cellBaseline: Int = INDEFINITE,
    /** Lines that stand here before the rest is cut, for `line-clamp`. */
    val clamp: Clamp? = null,
    val table: Any? = null,
) {
    fun isSame(o: Space) = direction === o.direction && inline == o.inline && block == o.block && percentInline == o.percentInline && percentBlock == o.percentBlock && fixedInline == o.fixedInline && fixedBlock == o.fixedBlock &&
        isFixedBlockDefinite == o.isFixedBlockDefinite && fills == o.fills && fillsBlock == o.fillsBlock && margin == o.margin && forcedBlock == o.forcedBlock && pages == o.pages && token === o.token && cellBaseline == o.cellBaseline && clamp == null && o.clamp == null && table == o.table
}
internal class Clamp(var lines: Int) { var isDone = false }

/** A row of columns or pages with one height. */
internal class Pages(val size: Int, /** How much of the page is used before the box. */ val used: Int, /** Whether columns look for their height, and count what does not fit. */ val measure: Measure? = null, /** Whether an element here can go across all columns. */ val spans: Boolean = false) {
    fun at(used: Int, spans: Boolean = this.spans) = Pages(size, used, measure, spans)
    class Measure { var shortage = MAX_UNITS; var tallest = 0; var breaks = 0; /** Set when something hangs out of a column. */ var isOver = false }
    override fun equals(other: Any?) = other is Pages && other.size == size && other.used == used && other.measure === measure && other.spans == spans
    override fun hashCode() = size * 31 + used
}

/** Margins that meet: the largest positive one and the most negative one. */
internal class Strut(val positive: Int, val negative: Int) {
    val sum get() = positive + negative
    fun add(m: Int) = if (m > positive) Strut(m, negative) else if (m < negative) Strut(positive, m) else this
    override fun equals(other: Any?) = other is Strut && other.positive == positive && other.negative == negative
    override fun hashCode() = positive * 31 + negative
    companion object { val ZERO = Strut(0, 0) }
}

/** What a layout gives back. */
internal class Result(
    val fragment: BoxFragment,
    /** The top of the box in the flow root, or [INDEFINITE] when the margins of the box meet each other through it. */
    val flowBlock: Int = INDEFINITE,
    val end: Strut = Strut.ZERO,
    val token: BreakToken? = null,
    /** Floats that stand at another place than thought: the box has to be laid out again with this top. */
    val retry: Int = INDEFINITE,
    /** Whether floats changed the box or came out of it, so that its place matters. */
    val meetsFloats: Boolean = false,
    /** Set when nothing fits and a break before the box is better. */
    val isBad: Boolean = false,
    /** The height of the content, without what `height` says. */
    val contentBlock: Int = 0,
)
internal class Remembered(val space: Space, val result: Result)
/** Where a fragment stands: the fragments never change, so what a layout moves is only here. */
@InternalKiteWebApi
public class Piece internal constructor(public val fragment: Fragment, /** The box that shows the text or that the fragment belongs to. */ public val box: LayoutBox) {
    /** The place in the border box of [parent], before anything scrolls. */
    public var x: Int = 0; public var y: Int = 0
    public var parent: Piece? = null
}

/** The floats of one flow root, by their margin boxes: inline from line-left, block from the top of the root. */
internal class Floats {
    class Item(val left: Int, val top: Int, val right: Int, val bottom: Int, val isLeft: Boolean, val shape: FloatShape?)
    /** A free area: from [left] to [right], from [top] down to [bottom]. */
    class Gap(val left: Int, val right: Int, val top: Int, val bottom: Int) { val width get() = right - left }
    private val items = ArrayList<Item>()
    private var lowestTop = -MAX_UNITS
    var leftBottom = -MAX_UNITS; private set
    var rightBottom = -MAX_UNITS; private set
    val count get() = items.size
    val bottom get() = maxOf(leftBottom, rightBottom)
    /** The top of the last float, above which no other can stand. */
    val last get() = lowestTop

    fun add(i: Item) { items.add(i); account(i) }
    private fun account(i: Item) { if (i.top > lowestTop) lowestTop = i.top; if (i.isLeft) leftBottom = maxOf(leftBottom, i.bottom) else rightBottom = maxOf(rightBottom, i.bottom) }
    fun reset(n: Int) { if (items.size == n) return; while (items.size > n) items.removeAt(items.size - 1); lowestTop = -MAX_UNITS; leftBottom = -MAX_UNITS; rightBottom = -MAX_UNITS; for (i in items) account(i) }
    fun since(n: Int): List<Item> = items.subList(n, items.size).toList()
    fun clear(left: Boolean, right: Boolean): Int = maxOf(if (left) leftBottom else -MAX_UNITS, if (right) rightBottom else -MAX_UNITS)

    /** The first area from [top] down that is [width] wide and [height] tall, between the edges [from] and [to] of the container. */
    fun find(from: Int, to: Int, top: Int, width: Int, height: Int, useShapes: Boolean = false): Gap {
        var y = top
        while (true) {
            var l = from; var r = to
            var next = MAX_UNITS
            val until = y plusSafe maxOf(height, 1)
            for (i in items) {
                if (i.bottom <= y || i.bottom <= i.top) continue
                if (i.top >= until) { if (i.top < next && (if (i.isLeft) i.right > l else i.left < r)) next = i.top; continue }
                if (useShapes && i.shape != null) {
                    val edge = i.shape.edge(maxOf(y, i.top) - i.top, minOf(until, i.bottom) - i.top)
                    if (edge != INDEFINITE) { if (i.isLeft) l = maxOf(l, minOf(i.left + edge, i.right)) else r = minOf(r, maxOf(i.left + edge, i.left)) }
                } else if (i.isLeft) l = maxOf(l, i.right) else r = minOf(r, i.left)
                if (i.bottom < next) next = i.bottom
            }
            if (r - l >= width || next == MAX_UNITS || l <= from && r >= to) {
                // How far down the area goes.
                var end = MAX_UNITS
                for (i in items) if (i.bottom > y && i.top >= until && (if (i.isLeft) i.right > l else i.left < r) && i.top < end) end = i.top
                return Gap(l, maxOf(l, r), y, end)
            }
            // The next place where a float ends.
            var down = MAX_UNITS
            for (i in items) if (i.bottom > y && i.top < until && i.bottom < down) down = i.bottom
            y = if (useShapes && items.any { it.shape != null && it.bottom > y && it.top < until }) minOf(down, y + 64) else down
        }
    }
    /** Whether a float reaches below [y]. */
    fun reachesBelow(y: Int) = bottom > y
}
/** The outline of `shape-outside`: the edge to the text between two heights of the float, from its line-left side. */
internal fun interface FloatShape { fun edge(top: Int, bottom: Int): Int }
