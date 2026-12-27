package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import kotlin.math.floor
import kotlin.math.round

// Every size and place in the layout is an Int that counts 1/64 of a CSS pixel. Sums of Ints do not round, so a box far down
// a long page is as exact as the first one, and all platforms get the same result.

/** A size that is not known, such as the available height of a page. */
internal const val INDEFINITE: Int = Int.MIN_VALUE

/** The largest size, 16 million pixels. Sizes beyond it stay here. */
internal const val MAX_UNITS: Int = 1 shl 30

/** This many pixels as units, cut to a whole unit toward zero as browsers do. */
internal fun Double.units(): Int = when {
    isNaN() -> 0
    this >= MAX_UNITS / 64.0 -> MAX_UNITS
    this <= -MAX_UNITS / 64.0 -> -MAX_UNITS
    else -> (this * 64).toInt()
}
internal fun Double.unitsUp(): Int = (this + 63.0 / 64 / 64).let { v -> val u = kotlin.math.ceil(this * 64 - 1e-6); if (v.isNaN()) 0 else if (u >= MAX_UNITS) MAX_UNITS else if (u <= -MAX_UNITS) -MAX_UNITS else u.toInt() }

/** Units as pixels. */
@InternalKiteWebApi
public val Int.px: Double get() = this / 64.0

internal fun Int.roundPx(): Int = floor(this / 64.0 + 0.5).toInt()
internal fun Int.floorPx(): Int = this shr 6
internal fun Int.ceilPx(): Int = (this + 63) shr 6

/** Adds without leaving the range. */
internal infix fun Int.plusSafe(o: Int): Int = (toLong() + o).coerceIn(-MAX_UNITS.toLong(), MAX_UNITS.toLong()).toInt()
/** [part] of [whole] of this, without overflow on the way. */
internal fun Int.scaled(part: Int, whole: Int): Int = if (whole == 0) 0 else (toLong() * part / whole).coerceIn(-MAX_UNITS.toLong(), MAX_UNITS.toLong()).toInt()
internal fun Int.orZero(): Int = if (this == INDEFINITE) 0 else this
internal fun Int.atLeastZero(): Int = if (this < 0) 0 else this
/** [this] less [by], which stays unknown when this is, and does not go below zero. */
internal fun Int.shrink(by: Int): Int = if (this == INDEFINITE) INDEFINITE else (this - by).atLeastZero()

/** The four modes of `writing-mode`, and the two sideways ones. */
@InternalKiteWebApi
public enum class WritingMode(public val isVertical: Boolean, /** Whether blocks go to the left. */ public val isFlippedBlocks: Boolean) {
    HORIZONTAL(false, false), VERTICAL_RL(true, true), VERTICAL_LR(true, false), SIDEWAYS_RL(true, true), SIDEWAYS_LR(true, false);

    /** Whether the line runs from bottom to top. */
    public val isFlippedInline: Boolean get() = this == SIDEWAYS_LR
    /** Whether the top of the letters points to the block start: `vertical-lr` is the one mode where it does not. */
    public val isFlippedLines: Boolean get() = this == VERTICAL_LR
}

// Physical sides, as CSS writes them.
internal const val TOP = 0
internal const val RIGHT = 1
internal const val BOTTOM = 2
internal const val LEFT = 3

/** A writing mode and a direction: the way from logical places, which the algorithms use, to places on the page. */
@InternalKiteWebApi
public class Direction private constructor(public val mode: WritingMode, public val isRtl: Boolean) {
    public val isVertical: Boolean get() = mode.isVertical
    public val blockStart: Int = if (!mode.isVertical) TOP else if (mode.isFlippedBlocks) RIGHT else LEFT
    public val blockEnd: Int = (blockStart + 2) % 4
    public val inlineStart: Int = if (!mode.isVertical) (if (isRtl) RIGHT else LEFT) else if (isRtl != mode.isFlippedInline) BOTTOM else TOP
    public val inlineEnd: Int = (inlineStart + 2) % 4
    /** The side where the line starts for left-to-right text, whatever the direction is. `float: left` means this side. */
    public val lineLeft: Int = if (isRtl) inlineEnd else inlineStart

    public fun width(inline: Int, block: Int): Int = if (isVertical) block else inline
    public fun height(inline: Int, block: Int): Int = if (isVertical) inline else block
    public fun inline(width: Int, height: Int): Int = if (isVertical) height else width
    public fun block(width: Int, height: Int): Int = if (isVertical) width else height

    /** The x of a box at ([inline], [block]) with the physical size [w] in a container that is [cw] wide. */
    public fun x(inline: Int, block: Int, w: Int, cw: Int): Int = if (isVertical) { if (blockStart == LEFT) block else cw - block - w } else if (inlineStart == LEFT) inline else cw - inline - w
    public fun y(inline: Int, block: Int, h: Int, ch: Int): Int = if (!isVertical) block else if (inlineStart == TOP) inline else ch - inline - h
    public fun inlineOf(x: Int, y: Int, w: Int, h: Int, cw: Int, ch: Int): Int = when (inlineStart) { LEFT -> x; RIGHT -> cw - x - w; TOP -> y; else -> ch - y - h }
    public fun blockOf(x: Int, y: Int, w: Int, h: Int, cw: Int, ch: Int): Int = when (blockStart) { TOP -> y; LEFT -> x; else -> cw - x - w }
    /** Whether lines of [other] stand across the lines of this. */
    public fun isAcross(other: Direction): Boolean = isVertical != other.isVertical

    public companion object {
        private val all = Array(WritingMode.entries.size * 2) { Direction(WritingMode.entries[it / 2], it % 2 == 1) }
        public fun of(mode: WritingMode, rtl: Boolean): Direction = all[mode.ordinal * 2 + if (rtl) 1 else 0]
        public val DEFAULT: Direction = of(WritingMode.HORIZONTAL, false)
    }
}

/** The width of a border, a padding or a margin on the four logical sides. */
internal class Edges(val inlineStart: Int, val inlineEnd: Int, val blockStart: Int, val blockEnd: Int) {
    val inline get() = inlineStart + inlineEnd
    val block get() = blockStart + blockEnd
    operator fun plus(o: Edges) = if (o === NONE) this else if (this === NONE) o else Edges(inlineStart + o.inlineStart, inlineEnd + o.inlineEnd, blockStart + o.blockStart, blockEnd + o.blockEnd)
    fun physical(d: Direction, side: Int) = when (side) { d.blockStart -> blockStart; d.blockEnd -> blockEnd; d.inlineStart -> inlineStart; else -> inlineEnd }
    /** The same edges as another direction sees them. */
    fun seenFrom(own: Direction, other: Direction) = if (own === other || this === NONE) this else Edges(physical(own, other.inlineStart), physical(own, other.inlineEnd), physical(own, other.blockStart), physical(own, other.blockEnd))
    companion object { val NONE = Edges(0, 0, 0, 0) }
}

/** The size of a box at its smallest without overflow, and at the size that it would like. */
internal class MinMax(val min: Int, val max: Int) {
    operator fun plus(v: Int) = if (v == 0) this else MinMax(min plusSafe v, max plusSafe v)
    /** `fit-content`: the wish, but not more than [available] and not less than the smallest size. */
    fun fit(available: Int) = if (available == INDEFINITE) max else maxOf(min, minOf(max, available))
    fun covering(o: MinMax) = MinMax(maxOf(min, o.min), maxOf(max, o.max))
    companion object { val ZERO = MinMax(0, 0) }
}
