package io.github.yuroyami.kiteweb.paint

import io.github.yuroyami.kitecanvas.vector.KiteBlendMode
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** One step of an SVG filter. [inputs] are numbers of earlier steps, or one of the constants. */
@InternalKiteWebApi
public class FilterStep(public val op: FilterOp, public val inputs: IntArray, /** The part of the page that the step fills, or null for that of the whole filter. */ public val area: RoundRect?, public val isLinear: Boolean) {
    public companion object { public const val SOURCE: Int = -1; public const val SOURCE_ALPHA: Int = -2; public const val NOTHING: Int = -3 }
}
/** What a step does. Lengths are in the space of the element. */
@InternalKiteWebApi
public sealed class FilterOp {
    public class Blur(public val x: Double, public val y: Double) : FilterOp()
    public class Offset(public val x: Double, public val y: Double) : FilterOp()
    public class DropShadow(public val dx: Double, public val dy: Double, public val x: Double, public val y: Double, public val argb: Int) : FilterOp()
    public class Flood(public val argb: Int) : FilterOp()
    public class Blend(public val mode: KiteBlendMode) : FilterOp()
    public class Composite(public val operator: String, public val k1: Double, public val k2: Double, public val k3: Double, public val k4: Double) : FilterOp()
    public object Merge : FilterOp()
    public object Tile : FilterOp()
    public class Colors(public val matrix: DoubleArray) : FilterOp()
    /** A table with 256 entries for red, green, blue and alpha; null changes nothing. */
    public class Transfer(public val tables: List<DoubleArray?>) : FilterOp()
    public class Morph(public val isDilate: Boolean, public val x: Double, public val y: Double) : FilterOp()
    public class Convolve(public val columns: Int, public val rows: Int, public val kernel: DoubleArray, public val divisor: Double, public val bias: Double, public val targetX: Int, public val targetY: Int, public val edge: String, public val keepsAlpha: Boolean) : FilterOp()
    public class Turbulence(public val x: Double, public val y: Double, public val octaves: Int, public val seed: Double, public val isFractal: Boolean, public val stitches: Boolean) : FilterOp()
    public class Displace(public val scale: Double, public val x: Int, public val y: Int) : FilterOp()
    /** [kind]: 0 distant, 1 point, 2 spot. */
    public class Light(public val kind: Int, public val v: DoubleArray)
    public class Lighting(public val isDiffuse: Boolean, public val surface: Double, public val constant: Double, public val exponent: Double, public val argb: Int, public val light: Light) : FilterOp()
    public class Drawing(public val chunks: List<Chunk>) : FilterOp()
}
