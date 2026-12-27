package io.github.yuroyami.kiteweb.paint

import io.github.yuroyami.kitecanvas.pixels.PixelBuffer
import io.github.yuroyami.kitecanvas.vector.FillRule
import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kitecanvas.vector.KiteMatrix
import io.github.yuroyami.kitecanvas.vector.KitePath
import io.github.yuroyami.kitecanvas.vector.StrokeStyle
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.css.Matrix
import io.github.yuroyami.kiteweb.dom.KiteElement
import io.github.yuroyami.kiteweb.dom.KiteNode
import io.github.yuroyami.kiteweb.layout.FontFace

// All lengths are CSS pixels in the space of the chunk that holds the item.

/** What a drawing covers. */
@InternalKiteWebApi
public sealed class Figure {
    public abstract val left: Double
    public abstract val top: Double
    public abstract val right: Double
    public abstract val bottom: Double
}

/** A rectangle whose corners can be round. [radii] holds x and y for each corner: top left, top right, bottom right, bottom left. */
@InternalKiteWebApi
public class RoundRect(override val left: Double, override val top: Double, override val right: Double, override val bottom: Double, public val radii: DoubleArray? = null) : Figure() {
    public val width: Double get() = right - left
    public val height: Double get() = bottom - top
    public val isEmpty: Boolean get() = !(right > left && bottom > top)
    public val isRect: Boolean get() = radii == null

    public fun toPath(): KitePath = KitePath.Builder().also { addTo(it, false) }.build()
    /** Adds the outline. [turned] goes the other way around, so that the inside is cut out of a figure around it. */
    public fun addTo(b: KitePath.Builder, turned: Boolean) {
        val r = radii
        if (r == null) {
            b.moveTo(left, top)
            if (turned) { b.lineTo(left, bottom); b.lineTo(right, bottom); b.lineTo(right, top) } else { b.lineTo(right, top); b.lineTo(right, bottom); b.lineTo(left, bottom) }
            b.close(); return
        }
        val k = 0.5522847498307936
        if (!turned) {
            b.moveTo(left + r[0], top); b.lineTo(right - r[2], top)
            if (r[2] > 0 || r[3] > 0) b.curveTo(right - r[2] * (1 - k), top, right, top + r[3] * (1 - k), right, top + r[3])
            b.lineTo(right, bottom - r[5]); if (r[4] > 0 || r[5] > 0) b.curveTo(right, bottom - r[5] * (1 - k), right - r[4] * (1 - k), bottom, right - r[4], bottom)
            b.lineTo(left + r[6], bottom); if (r[6] > 0 || r[7] > 0) b.curveTo(left + r[6] * (1 - k), bottom, left, bottom - r[7] * (1 - k), left, bottom - r[7])
            b.lineTo(left, top + r[1]); if (r[0] > 0 || r[1] > 0) b.curveTo(left, top + r[1] * (1 - k), left + r[0] * (1 - k), top, left + r[0], top)
        } else {
            b.moveTo(left + r[0], top); if (r[0] > 0 || r[1] > 0) b.curveTo(left + r[0] * (1 - k), top, left, top + r[1] * (1 - k), left, top + r[1])
            b.lineTo(left, bottom - r[7]); if (r[6] > 0 || r[7] > 0) b.curveTo(left, bottom - r[7] * (1 - k), left + r[6] * (1 - k), bottom, left + r[6], bottom)
            b.lineTo(right - r[4], bottom); if (r[4] > 0 || r[5] > 0) b.curveTo(right - r[4] * (1 - k), bottom, right, bottom - r[5] * (1 - k), right, bottom - r[5])
            b.lineTo(right, top + r[3]); if (r[2] > 0 || r[3] > 0) b.curveTo(right, top + r[3] * (1 - k), right - r[2] * (1 - k), top, right - r[2], top)
            b.lineTo(left + r[0], top)
        }
        b.close()
    }
    /** The figure with each side moved in; the corners keep the same centre, as the inside of a border does. */
    public fun inset(t: Double, r: Double, b: Double, l: Double): RoundRect {
        val nl = left + l; val nt = top + t; val nr = maxOf(nl, right - r); val nb = maxOf(nt, bottom - b)
        val c = radii ?: return RoundRect(nl, nt, nr, nb)
        fun cut(v: Double, by: Double) = maxOf(0.0, v - by)
        return RoundRect(nl, nt, nr, nb, clean(doubleArrayOf(cut(c[0], l), cut(c[1], t), cut(c[2], r), cut(c[3], t), cut(c[4], r), cut(c[5], b), cut(c[6], l), cut(c[7], b))))
    }
    /** The figure grown by [d] on each side, as a shadow with a spread. Sharp corners stay sharp. */
    public fun spread(d: Double): RoundRect {
        if (d == 0.0) return this
        if (d < 0) return inset(-d, -d, -d, -d)
        val c = radii ?: return RoundRect(left - d, top - d, right + d, bottom + d)
        // Small corners grow less, so that they do not turn round at once.
        fun grow(v: Double): Double { if (v == 0.0) return 0.0; val x = v / d; return if (x >= 1) v + d else v + d * (1 + (x - 1) * (x - 1) * (x - 1)) }
        return RoundRect(left - d, top - d, right + d, bottom + d, DoubleArray(8) { grow(c[it]) }).fitted()
    }
    public fun moved(dx: Double, dy: Double): RoundRect = if (dx == 0.0 && dy == 0.0) this else RoundRect(left + dx, top + dy, right + dx, bottom + dy, radii)
    /** Makes the corners smaller until they fit beside each other. */
    public fun fitted(): RoundRect {
        val c = radii ?: return this
        var f = 1.0
        fun side(sum: Double, size: Double) { if (sum > size && sum > 0) f = minOf(f, maxOf(0.0, size) / sum) }
        side(c[0] + c[2], width); side(c[4] + c[6], width); side(c[1] + c[7], height); side(c[3] + c[5], height)
        return RoundRect(left, top, right, bottom, clean(if (f < 1) DoubleArray(8) { c[it] * f } else c))
    }
    public fun contains(x: Double, y: Double): Boolean {
        if (x < left || x >= right || y < top || y >= bottom) return false
        val c = radii ?: return true
        fun out(cx: Double, cy: Double, rx: Double, ry: Double): Boolean { if (rx <= 0 || ry <= 0) return false; val dx = (x - cx) / rx; val dy = (y - cy) / ry; return dx * dx + dy * dy > 1 }
        if (x < left + c[0] && y < top + c[1]) return !out(left + c[0], top + c[1], c[0], c[1])
        if (x > right - c[2] && y < top + c[3]) return !out(right - c[2], top + c[3], c[2], c[3])
        if (x > right - c[4] && y > bottom - c[5]) return !out(right - c[4], bottom - c[5], c[4], c[5])
        if (x < left + c[6] && y > bottom - c[7]) return !out(left + c[6], bottom - c[7], c[6], c[7])
        return true
    }
    public companion object {
        /** No radii at all when every corner is sharp. */
        public fun clean(r: DoubleArray): DoubleArray? { for (i in 0..3) if (r[i * 2] <= 0 || r[i * 2 + 1] <= 0) { r[i * 2] = 0.0; r[i * 2 + 1] = 0.0 }; return if (r.all { it == 0.0 }) null else r }
    }
}

@InternalKiteWebApi
public class PathFigure(public val path: KitePath, public val rule: FillRule = FillRule.NonZero) : Figure() {
    private val box = path.bounds()
    override val left: Double get() = box?.minX ?: 0.0
    override val top: Double get() = box?.minY ?: 0.0
    override val right: Double get() = box?.maxX ?: 0.0
    override val bottom: Double get() = box?.maxY ?: 0.0
}

/** What fills a figure. */
@InternalKiteWebApi
public sealed class Ink {
    public class Flat(public val argb: Int) : Ink()
    /** Colours at places from 0 to 1, mixed with their alpha multiplied in. */
    public class Stops(public val offsets: DoubleArray, public val colors: IntArray)
    public class Linear(public val x0: Double, public val y0: Double, public val x1: Double, public val y1: Double, public val stops: Stops, public val spread: Repeat, public val matrix: KiteMatrix? = null) : Ink()
    /** Circles from ([fx], [fy]) with the radius [fr] to ([cx], [cy]) with [r]. An ellipse has a [matrix]. */
    public class Radial(public val fx: Double, public val fy: Double, public val fr: Double, public val cx: Double, public val cy: Double, public val r: Double, public val stops: Stops, public val spread: Repeat, public val matrix: KiteMatrix? = null) : Ink()
    /** A sweep around a point, from [angle] in degrees, where 0 is up. */
    public class Conic(public val cx: Double, public val cy: Double, public val angle: Double, public val stops: Stops, public val spread: Repeat) : Ink()
    /** A picture again and again: the first one at ([x], [y]), the next ones [stepX] and [stepY] further. */
    public class Tiles(public val picture: Picture, public val x: Double, public val y: Double, public val width: Double, public val height: Double, public val stepX: Double, public val stepY: Double, public val scaling: Scaling = Scaling.SMOOTH, public val matrix: KiteMatrix? = null) : Ink()
}
@InternalKiteWebApi
public enum class Repeat { PAD, REPEAT, REFLECT }
/** How pixels of a picture become pixels of the page. */
@InternalKiteWebApi
public enum class Scaling { SMOOTH, NEAREST }

/** A picture that a page shows. */
@InternalKiteWebApi
public sealed class Picture(/** The size in CSS pixels at the density 1. A side that the picture does not have is 0. */ public val width: Double, public val height: Double, /** Width divided by height, or null. */ public val ratio: Double? = if (width > 0 && height > 0) width / height else null) {
    /** The picture for a place of this size. A drawing without a size of its own is made anew for it. */
    public open fun at(width: Double, height: Double): Picture = this
}
/** Pixels, which [load] reads when they are needed. [id] is the same as long as the pixels are. */
@InternalKiteWebApi
public class BitmapPicture(public val id: Any, public val columns: Int, public val rows: Int, width: Double, height: Double, public val load: (columns: Int, rows: Int) -> PixelBuffer?) : Picture(width, height)
/** Drawing commands. */
@InternalKiteWebApi
public class VectorPicture(width: Double, height: Double, public val chunks: List<Chunk>) : Picture(width, height)
/** A drawing that fits itself into the place where it is shown. */
@InternalKiteWebApi
public class FreePicture(width: Double, height: Double, ratio: Double?, private val draw: (Double, Double) -> List<Chunk>) : Picture(width, height, ratio) {
    private var last: VectorPicture? = null
    override fun at(width: Double, height: Double): Picture = last?.takeIf { it.width == width && it.height == height } ?: VectorPicture(width, height, draw(width, height)).also { last = it }
}

/** One drawing command. */
@InternalKiteWebApi
public sealed class Item {
    public class Fill(public val figure: Figure, public val ink: Ink, public val isSmooth: Boolean = true) : Item()
    public class Stroke(public val path: KitePath, public val style: StrokeStyle, public val ink: Ink, /** Whether the pen keeps its width when the space is scaled. */ public val isFixed: Boolean = false) : Item()
    /** Glyphs of one font with their places on the baseline. */
    public class Glyphs(
        public val face: FontFace, public val size: Double, public val glyphs: IntArray, public val xs: DoubleArray, public val ys: DoubleArray, public val ink: Ink,
        /** Turns by quarters, clockwise. */
        public val turns: Int = 0,
        public val isSlanted: Boolean = false,
        /** How much wider the pen makes the letters, for a bold style that the font lacks. */
        public val bold: Double = 0.0,
        /** Set for outlines only. */
        public val stroke: StrokeStyle? = null,
        /** The text itself, for copies and for readers. */
        public val text: String = "",
        /** The blur of a shadow. */
        public val sigma: Double = 0.0,
        public val matrix: KiteMatrix? = null,
    ) : Item()
    /** The part ([sx], [sy], [sw], [sh]) of [picture], in its own CSS pixels, in the rectangle [to]. */
    public class Image(public val picture: Picture, public val sx: Double, public val sy: Double, public val sw: Double, public val sh: Double, public val to: RoundRect, public val scaling: Scaling) : Item()
    /** The soft shadow of [figure], outside of [cut] or, for an inner shadow, inside of it. */
    public class Shadow(public val figure: RoundRect, public val sigma: Double, public val argb: Int, public val cut: RoundRect, public val isInner: Boolean) : Item()
    /** A hole that the app fills: a composable, a video, a page of its own. */
    public class Slot(public val element: KiteElement, public val box: RoundRect) : Item()
}

/** A place where coordinates start anew. */
@InternalKiteWebApi
public sealed class SpaceNode(public val parent: SpaceNode?) {
    public val depth: Int = (parent?.depth ?: 0) + 1
    public class Transform(parent: SpaceNode?, public val matrix: Matrix, /** Whether children keep their depth in space. */ public val keepsDepth: Boolean = false, public val hidesBack: Boolean = false, public val element: KiteElement? = null) : SpaceNode(parent)
    /** Content that scrolls: null stands for the window. */
    public class Scroll(parent: SpaceNode?, public val element: KiteElement?, /** Where the content is now. */ public val x: Double, public val y: Double, public val minX: Double, public val minY: Double, public val maxX: Double, public val maxY: Double, /** The box that shows it. */ public val port: RoundRect, /** For the window of a document: what stands for it. */ public val owner: Any? = null) : SpaceNode(parent)
    /** `position: sticky`. */
    public class Sticky(parent: SpaceNode?, public val rule: StickyRule) : SpaceNode(parent)
}
/** What holds a sticky box. All places are those without scrolling. */
@InternalKiteWebApi
public class StickyRule(
    public val scroller: SpaceNode.Scroll?, public val viewWidth: Double, public val viewHeight: Double,
    public val box: RoundRect, /** The area that the box cannot leave. */ public val area: RoundRect,
    public val top: Double?, public val right: Double?, public val bottom: Double?, public val left: Double?,
    /** Sticky boxes around this one in the same scroller. */
    public val outer: StickyRule?,
) {
    /** How far the box moves when its scroller stands at ([sx], [sy]). */
    public fun offset(sx: Double, sy: Double): Pair<Double, Double> {
        val o = outer?.let { val a = it.offset(sx, sy); val b = it.outer?.offset(sx, sy) ?: (0.0 to 0.0); a.first + b.first to a.second + b.second } ?: (0.0 to 0.0)
        val x = sx - o.first; val y = sy - o.second
        var dx = 0.0; var dy = 0.0
        if (right != null) { val limit = x + viewWidth - right; if (box.right > limit) dx = maxOf(limit - box.right, minOf(area.left - box.left, 0.0)) }
        if (left != null) { val limit = x + left; if (box.left + dx < limit) dx = minOf(limit - box.left, maxOf(area.right - box.right, 0.0)) }
        if (bottom != null) { val limit = y + viewHeight - bottom; if (box.bottom > limit) dy = maxOf(limit - box.bottom, minOf(area.top - box.top, 0.0)) }
        if (top != null) { val limit = y + top; if (box.top + dy < limit) dy = minOf(limit - box.top, maxOf(area.bottom - box.bottom, 0.0)) }
        return dx to dy
    }
}

/** Cuts what is drawn, on top of the cuts around it. */
@InternalKiteWebApi
public class ClipNode(public val parent: ClipNode?, public val space: SpaceNode?, public val figure: Figure, /** For a clip of several figures. */ public val more: List<Figure> = emptyList())

/** Draws a group into a picture of its own first. */
@InternalKiteWebApi
public class EffectNode(
    public val parent: EffectNode?, public val space: SpaceNode?, /** The cuts around the finished group. */ public val clip: ClipNode?,
    public val opacity: Double = 1.0, public val blend: KiteBlendMode = KiteBlendMode.Normal,
    public val filters: List<Filter> = emptyList(), public val backdrop: List<Filter> = emptyList(), /** Where [backdrop] works. */ public val backdropFigure: RoundRect? = null,
    public val mask: MaskNode? = null, public val element: KiteElement? = null,
) { public val depth: Int = (parent?.depth ?: 0) + 1 }
/** Lets through what [chunks] cover, by their alpha or by how bright they are. */
@InternalKiteWebApi
public class MaskNode(public val chunks: List<Chunk>, public val isLuminance: Boolean, public val next: MaskNode? = null)

@InternalKiteWebApi
public sealed class Filter {
    public class Blur(public val sigmaX: Double, public val sigmaY: Double = sigmaX) : Filter()
    /** Twenty numbers: four rows for red, green, blue and alpha, each with a factor for each channel and an addend from 0 to 1. */
    public class Colors(public val matrix: DoubleArray, public val isLinear: Boolean = false) : Filter()
    public class Shadow(public val dx: Double, public val dy: Double, public val sigma: Double, public val argb: Int) : Filter()
    /** An SVG `filter` element. [area] is the part of the page that it works on. */
    public class Graph(public val steps: List<FilterStep>, public val area: RoundRect) : Filter()
}

/** Commands that share their space, their clips and their effect. */
@InternalKiteWebApi
public class Chunk(public val space: SpaceNode?, public val clip: ClipNode?, public val effect: EffectNode?, public val items: List<Item>)

/** An area that answers to the pointer, in the order of painting. */
@InternalKiteWebApi
public class HitArea(public val node: KiteNode, public val figure: Figure, public val space: SpaceNode?, public val clip: ClipNode?, /** For a line, how wide the pen is. */ public val pen: Double = 0.0, /** The node inside a shadow tree or a pseudo-element can differ from the element that events go to. */ public val pseudo: String? = null)

/** Everything that a view has to show. */
@InternalKiteWebApi
public class PaintFrame(
    public val width: Double, public val height: Double,
    /** The size of the whole page. */
    public val pageWidth: Double, public val pageHeight: Double,
    /** The colour behind everything. */
    public val background: Int,
    public val chunks: List<Chunk>, public val hits: List<HitArea>,
    /** Whether something in it follows the window when it scrolls in a way that a view cannot do alone. */
    public val needsRepaintOnScroll: Boolean = false,
)

/** The color between two others as gradients mix them, with the alpha multiplied in. */
@InternalKiteWebApi
public fun mixColors(from: Int, to: Int, part: Double): Int = Gradients.mix(from, to, part)
