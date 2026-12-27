package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import kotlin.math.*

/** A change of coordinates in space. The numbers stand by columns, as in `matrix3d()`. */
@InternalKiteWebApi
public class Matrix(public val m: DoubleArray) {
    public val isFlat: Boolean get() = m[2] == 0.0 && m[3] == 0.0 && m[6] == 0.0 && m[7] == 0.0 && m[8] == 0.0 && m[9] == 0.0 && m[10] == 1.0 && m[11] == 0.0 && m[14] == 0.0 && m[15] == 1.0
    public val isIdentity: Boolean get() = m.contentEquals(IDENTITY.m)

    /** First [other], then this. */
    public operator fun times(other: Matrix): Matrix {
        val r = DoubleArray(16)
        for (c in 0..3) for (row in 0..3) { var s = 0.0; for (k in 0..3) s += m[k * 4 + row] * other.m[c * 4 + k]; r[c * 4 + row] = s }
        return Matrix(r)
    }
    /** The point on the screen, or null when it lies behind the eye. */
    public fun map(x: Double, y: Double): Pair<Double, Double>? {
        val w = m[3] * x + m[7] * y + m[15]
        if (w <= 0) return null
        return (m[0] * x + m[4] * y + m[12]) / w to (m[1] * x + m[5] * y + m[13]) / w
    }
    public fun inverse(): Matrix? {
        val a = Array(4) { r -> DoubleArray(8) { c -> if (c < 4) m[c * 4 + r] else if (c - 4 == r) 1.0 else 0.0 } }
        for (i in 0..3) {
            var p = i
            for (r in i..3) if (abs(a[r][i]) > abs(a[p][i])) p = r
            if (abs(a[p][i]) < 1e-14) return null
            val t = a[i]; a[i] = a[p]; a[p] = t
            val d = a[i][i]
            for (c in 0..7) a[i][c] /= d
            for (r in 0..3) if (r != i) { val f = a[r][i]; if (f != 0.0) for (c in 0..7) a[r][c] -= f * a[i][c] }
        }
        return Matrix(DoubleArray(16) { a[it % 4][4 + it / 4] })
    }
    override fun toString(): String {
        fun n(v: Double) = CssToken.formatNumber(if (abs(v) < 1e-10) 0.0 else v)
        return if (isFlat) "matrix(${listOf(0, 1, 4, 5, 12, 13).joinToString(", ") { n(m[it]) }})" else "matrix3d(${m.joinToString(", ") { n(it) }})"
    }

    public companion object {
        public val IDENTITY: Matrix = Matrix(DoubleArray(16) { if (it % 5 == 0) 1.0 else 0.0 })
        public fun flat(a: Double, b: Double, c: Double, d: Double, e: Double, f: Double): Matrix = Matrix(doubleArrayOf(a, b, 0.0, 0.0, c, d, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, e, f, 0.0, 1.0))
        public fun translate(x: Double, y: Double, z: Double = 0.0): Matrix = Matrix(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, x, y, z, 1.0))
        public fun scale(x: Double, y: Double, z: Double = 1.0): Matrix = Matrix(doubleArrayOf(x, 0.0, 0.0, 0.0, 0.0, y, 0.0, 0.0, 0.0, 0.0, z, 0.0, 0.0, 0.0, 0.0, 1.0))
        public fun perspective(d: Double): Matrix = Matrix(IDENTITY.m.copyOf().also { it[11] = -1 / maxOf(1.0, d) })
        public fun skew(x: Double, y: Double): Matrix = flat(1.0, tan(y * PI / 180), tan(x * PI / 180), 1.0, 0.0, 0.0)
        private fun turn(deg: Double, f: (Double) -> Double): Double { val d = ((deg % 360) + 360) % 360; return if (d % 90 == 0.0) f(round(d / 90) * PI / 2).let { round(it) } else f(deg * PI / 180) }
        public fun rotate(x0: Double, y0: Double, z0: Double, deg: Double): Matrix {
            val s = turn(deg) { sin(it) }; val c = turn(deg) { cos(it) }
            if (x0 == 0.0 && y0 == 0.0 && z0 > 0) return flat(c, s, -s, c, 0.0, 0.0)
            val l = sqrt(x0 * x0 + y0 * y0 + z0 * z0)
            if (l == 0.0) return IDENTITY
            val x = x0 / l; val y = y0 / l; val z = z0 / l; val t = 1 - c
            return Matrix(doubleArrayOf(t * x * x + c, t * x * y + s * z, t * x * z - s * y, 0.0, t * x * y - s * z, t * y * y + c, t * y * z + s * x, 0.0, t * x * z + s * y, t * y * z - s * x, t * z * z + c, 0.0, 0.0, 0.0, 0.0, 1.0))
        }

        /** A length on an axis that is [base] long. */
        internal fun length(v: CssValue?, base: Double): Double = when (v) { is Dimension -> v.value; is Percentage -> v.value * base / 100; is CalcValue -> Calc.evaluate(v.node, base); is NumberValue -> v.value; else -> 0.0 }
        internal fun number(v: CssValue?): Double = when (v) { is NumberValue -> v.value; is Percentage -> v.value / 100; is Dimension -> v.value; is CalcValue -> Calc.evaluate(v.node, 0.0); else -> 0.0 }

        /** One function of a transform list for a box of this size. */
        public fun of(f: FunctionValue, w: Double, h: Double): Matrix {
            val a = f.argument?.commaItems ?: emptyList()
            if (f.name == Interpolation.MIXED) {
                fun all(v: CssValue): Matrix { var m = IDENTITY; for (x in v.spaceItems) m = m * of(x as FunctionValue, w, h); return m }
                return Interpolation.mixMatrices(all(a[0]), all(a[1]), number(a[2]), number(a[3]))
            }
            fun n(i: Int, other: Double = 0.0) = if (i < a.size) number(a[i]) else other
            fun x(i: Int) = length(a.getOrNull(i), w)
            fun y(i: Int) = length(a.getOrNull(i), h)
            return when (f.name.lowercase()) {
                "matrix" -> flat(n(0), n(1), n(2), n(3), n(4), n(5)); "matrix3d" -> Matrix(DoubleArray(16) { n(it) })
                "translate" -> translate(x(0), y(1)); "translatex" -> translate(x(0), 0.0); "translatey" -> translate(0.0, y(0)); "translatez" -> translate(0.0, 0.0, n(0)); "translate3d" -> translate(x(0), y(1), n(2))
                "scale" -> scale(n(0), n(1, n(0))); "scalex" -> scale(n(0), 1.0); "scaley" -> scale(1.0, n(0)); "scalez" -> scale(1.0, 1.0, n(0)); "scale3d" -> scale(n(0), n(1), n(2))
                "rotate", "rotatez" -> rotate(0.0, 0.0, 1.0, n(0)); "rotatex" -> rotate(1.0, 0.0, 0.0, n(0)); "rotatey" -> rotate(0.0, 1.0, 0.0, n(0)); "rotate3d" -> rotate(n(0), n(1), n(2), n(3))
                "skew" -> skew(n(0), n(1)); "skewx" -> skew(n(0), 0.0); "skewy" -> skew(0.0, n(0))
                "perspective" -> if (a.getOrNull(0) is Keyword) IDENTITY else perspective(n(0))
                else -> IDENTITY
            }
        }

        /** The value of `transform` for a box of this size, without its origin. Null for `none`. */
        public fun ofTransform(v: CssValue, w: Double, h: Double): Matrix? = if (v.isKeyword("none")) null else v.spaceItems.filterIsInstance<FunctionValue>().fold(IDENTITY) { m, f -> m * of(f, w, h) }

        /** `translate`, `rotate`, `scale` and `transform` together, around their origin. Null when nothing is changed. */
        public fun of(s: ComputedStyle, x: Double, y: Double, w: Double, h: Double): Matrix? {
            val t = s[P.TRANSFORM]; val tr = s[P.TRANSLATE]; val ro = s[P.ROTATE]; val sc = s[P.SCALE]
            if (t.isKeyword("none") && tr.isKeyword("none") && ro.isKeyword("none") && sc.isKeyword("none")) return null
            val o = s[P.TRANSFORM_ORIGIN].spaceItems
            val ox = x + length(o[0], w); val oy = y + length(o.getOrNull(1) ?: Percentage(50.0), h); val oz = length(o.getOrNull(2), 0.0)
            var m = translate(ox, oy, oz)
            if (!tr.isKeyword("none")) { val i = tr.spaceItems; m *= translate(length(i[0], w), length(i.getOrNull(1), h), length(i.getOrNull(2), 0.0)) }
            if (!ro.isKeyword("none")) m *= rotation(ro)
            if (!sc.isKeyword("none")) { val i = sc.spaceItems; m *= scale(number(i[0]), number(i.getOrNull(1) ?: i[0]), if (i.size > 2) number(i[2]) else 1.0) }
            ofTransform(t, w, h)?.let { m *= it }
            return m * translate(-ox, -oy, -oz)
        }
        internal fun rotation(v: CssValue): Matrix {
            val i = v.spaceItems
            if (i.size == 1) return rotate(0.0, 0.0, 1.0, number(i[0]))
            val angle = i.firstOrNull { it is Dimension } ?: i.last()
            val axis = i.filter { it !== angle }
            return when { axis.size == 3 -> rotate(number(axis[0]), number(axis[1]), number(axis[2]), number(angle)); axis[0].isKeyword("x") -> rotate(1.0, 0.0, 0.0, number(angle)); axis[0].isKeyword("y") -> rotate(0.0, 1.0, 0.0, number(angle)); else -> rotate(0.0, 0.0, 1.0, number(angle)) }
        }
    }
}
