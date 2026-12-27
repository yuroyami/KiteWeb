package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import kotlin.math.*

/** The color spaces of CSS. */
@InternalKiteWebApi
public enum class ColorSpace(public val cssName: String, internal val hueAt: Int = -1) {
    SRGB("srgb"), SRGB_LINEAR("srgb-linear"), DISPLAY_P3("display-p3"), DISPLAY_P3_LINEAR("display-p3-linear"), A98("a98-rgb"), PROPHOTO("prophoto-rgb"), REC2020("rec2020"),
    XYZ_D50("xyz-d50"), XYZ_D65("xyz-d65"), LAB("lab"), LCH("lch", 2), OKLAB("oklab"), OKLCH("oklch", 2), HSL("hsl", 0), HWB("hwb", 0);

    /** Whether equal amounts of the channels give gray in the form `color()`. */
    internal val isInColorFunction get() = ordinal <= XYZ_D65.ordinal

    public companion object {
        public fun of(name: String): ColorSpace? = if (name == "xyz") XYZ_D65 else entries.firstOrNull { it.cssName == name }
    }
}

/**
 * A color. The channels of `srgb` and its family go from 0 to 1, lightness and percentages of the others from 0 to 100
 * (0 to 1 for the OK family), hues in degrees. A channel written as `none` is NaN.
 */
@InternalKiteWebApi
public class CssColor(
    public val space: ColorSpace, public val a: Double, public val b: Double, public val c: Double, public val alpha: Double = 1.0,
    /** Whether it was written in one of the old forms (`#fff`, `rgb()`, `hsl()`, a name), which look the same to scripts. */
    public val isLegacy: Boolean = false,
    /** The name that the page wrote. */
    public val name: String? = null,
) : CssValue() {
    override fun write(out: StringBuilder) {
        if (name != null) { out.append(name); return }
        fun n(v: Double, digits: Int = 6): String = if (v.isNaN()) "none" else CssToken.formatNumber(significant(v, digits))
        val al = alpha
        if (isLegacy) {
            val o = to(ColorSpace.SRGB)
            fun byte(v: Double) = (floor((if (v.isNaN()) 0.0 else v) * 255 + 0.5)).coerceIn(0.0, 255.0).toInt()
            val r = byte(o.a); val g = byte(o.b); val b = byte(o.c)
            if (al == 1.0) out.append("rgb($r, $g, $b)") else out.append("rgba($r, $g, $b, ${alphaText(if (al.isNaN()) 0.0 else al)})")
            return
        }
        when {
            space.isInColorFunction -> out.append("color(").append(space.cssName).append(' ')
            else -> out.append(space.cssName).append('(')
        }
        val unit = if (space == ColorSpace.HSL || space == ColorSpace.HWB) "%" else ""
        out.append(n(a)).append(' ').append(n(b)).append(if (b.isNaN()) "" else unit).append(' ').append(n(c)).append(if (c.isNaN()) "" else unit)
        if (al != 1.0) out.append(" / ").append(n(al))
        out.append(')')
    }

    /** The color as `0xAARRGGBB` in sRGB. */
    public val argb: Int get() {
        val o = to(ColorSpace.SRGB)
        fun byte(v: Double) = (floor((if (v.isNaN()) 0.0 else v) * 255 + 0.5)).coerceIn(0.0, 255.0).toInt()
        return (byte(alpha) shl 24) or (byte(o.a) shl 16) or (byte(o.b) shl 8) or byte(o.c)
    }

    /** The color on the way from this one to [other], [t] from 0 to 1, in [space] and with the alpha multiplied in. */
    public fun mix(other: CssColor, t: Double, space: ColorSpace, hue: String = "shorter"): CssColor = ColorMath.mix(this, other, t, space, hue)
    public fun withAlpha(alpha: Double): CssColor = CssColor(space, a, b, c, alpha, isLegacy)
    /** hsl and hwb become sRGB, but not when a channel is `none`, because sRGB has no place for that. */
    internal fun old() = if ((space == ColorSpace.HSL || space == ColorSpace.HWB) && !a.isNaN() && !b.isNaN() && !c.isNaN()) to(ColorSpace.SRGB) else this
    internal fun without() = if (name == null) this else CssColor(space, a, b, c, alpha, isLegacy)

    public fun to(target: ColorSpace): CssColor {
        if (target == space) return this
        val v = doubleArrayOf(zero(a), zero(b), zero(c))
        // hsl and hwb are other ways to write sRGB, so they need no trip through XYZ.
        fun toRgb(v: DoubleArray, s: ColorSpace) = if (s == ColorSpace.HSL) hslToRgb(v[0], v[1] / 100, v[2] / 100) else hwbToRgb(v[0], v[1] / 100, v[2] / 100)
        fun fromRgb(v: DoubleArray, t: ColorSpace) = if (t == ColorSpace.HSL) rgbToHsl(v) else rgbToHwb(v)
        val fromPolar = space == ColorSpace.HSL || space == ColorSpace.HWB
        val toPolar = target == ColorSpace.HSL || target == ColorSpace.HWB
        val rgb = if (fromPolar) toRgb(v, space) else v
        val source = if (fromPolar) ColorSpace.SRGB else space
        val aim = if (toPolar) ColorSpace.SRGB else target
        val moved = if (source == aim) rgb else ColorMath.convert(rgb, source, aim)
        val r = if (toPolar) fromRgb(moved, target) else moved
        return CssColor(target, r[0], r[1], r[2], alpha, isLegacy && target == ColorSpace.SRGB)
    }

    override fun equals(other: Any?): Boolean = other is CssColor && other.space == space && other.a == a && other.b == b && other.c == c && other.alpha == alpha && other.name == name && other.isLegacy == isLegacy
    override fun hashCode(): Int = ((a.hashCode() * 31 + b.hashCode()) * 31 + c.hashCode()) * 31 + alpha.hashCode()

    public companion object {
        public val TRANSPARENT: CssColor = CssColor(ColorSpace.SRGB, 0.0, 0.0, 0.0, 0.0, true)
        public val BLACK: CssColor = CssColor(ColorSpace.SRGB, 0.0, 0.0, 0.0, 1.0, true)
        public fun rgb(argb: Int): CssColor = CssColor(ColorSpace.SRGB, (argb shr 16 and 255) / 255.0, (argb shr 8 and 255) / 255.0, (argb and 255) / 255.0, (argb ushr 24) / 255.0, true)
        internal fun zero(v: Double) = if (v.isNaN()) 0.0 else v

        internal fun significant(v: Double, digits: Int): Double {
            if (v == 0.0 || !v.isFinite()) return if (v.isFinite()) 0.0 else v
            val e = digits - 1 - floor(log10(abs(v))).toInt()
            if (e > 12) return if (abs(v) < 1e-7) 0.0 else v
            val f = 10.0.pow(e)
            return round(v * f) / f
        }

        /** Two digits when they give the same byte, else three. */
        internal fun alphaText(v: Double): String {
            val byte = floor(v.coerceIn(0.0, 1.0) * 255 + 0.5)
            val two = floor(byte * 100 / 255 + 0.5) / 100
            if (floor(two * 255 + 0.5) == byte) return CssToken.formatNumber(two)
            return CssToken.formatNumber(floor(byte * 1000 / 255 + 0.5) / 1000)
        }

        internal fun hslToRgb(h: Double, s: Double, l: Double): DoubleArray {
            fun f(n: Int): Double { val k = (n + mod(h) / 30) % 12; return l - s * min(l, 1 - l) * max(-1.0, min(k - 3, min(9 - k, 1.0))) }
            return doubleArrayOf(f(0), f(8), f(4))
        }
        internal fun hwbToRgb(h: Double, w: Double, b: Double): DoubleArray {
            if (w + b >= 1) { val g = w / (w + b); return doubleArrayOf(g, g, g) }
            return hslToRgb(h, 1.0, 0.5).also { for (i in 0..2) it[i] = it[i] * (1 - w - b) + w }
        }
        private fun hue(v: DoubleArray): Double {
            val hi = max(v[0], max(v[1], v[2])); val lo = min(v[0], min(v[1], v[2])); val d = hi - lo
            if (d < 1e-7) return Double.NaN
            val h = when (hi) { v[0] -> (v[1] - v[2]) / d + (if (v[1] < v[2]) 6 else 0); v[1] -> (v[2] - v[0]) / d + 2; else -> (v[0] - v[1]) / d + 4 }
            return h * 60
        }
        internal fun rgbToHsl(v: DoubleArray): DoubleArray {
            val hi = max(v[0], max(v[1], v[2])); val lo = min(v[0], min(v[1], v[2])); val d = hi - lo; val l = (hi + lo) / 2
            var s = if (d < 1e-7 || l == 0.0 || l == 1.0) 0.0 else (hi - l) / min(l, 1 - l)
            var h = hue(v)
            if (s < 0) { h = mod(h + 180); s = abs(s) }
            return doubleArrayOf(h, s * 100, l * 100)
        }
        internal fun rgbToHwb(v: DoubleArray): DoubleArray = doubleArrayOf(rgbToHsl(v)[0], min(v[0], min(v[1], v[2])) * 100, (1 - max(v[0], max(v[1], v[2]))) * 100)
        internal fun mod(h: Double): Double = ((h % 360) + 360) % 360
    }
}

internal object ColorMath {
    private fun m(vararg v: Double) = v
    private fun mul(m: DoubleArray, v: DoubleArray) = DoubleArray(3) { m[it * 3] * v[0] + m[it * 3 + 1] * v[1] + m[it * 3 + 2] * v[2] }

    // Matrices of the CSS Color standard.
    private val RGB_XYZ = m(506752.0 / 1228815, 87881.0 / 245763, 12673.0 / 70218, 87098.0 / 409605, 175762.0 / 245763, 12673.0 / 175545, 7918.0 / 409605, 87881.0 / 737289, 1001167.0 / 1053270)
    private val XYZ_RGB = m(12831.0 / 3959, -329.0 / 214, -1974.0 / 3959, -851781.0 / 878810, 1648619.0 / 878810, 36519.0 / 878810, 705.0 / 12673, -2585.0 / 12673, 705.0 / 667)
    private val P3_XYZ = m(608311.0 / 1250200, 189793.0 / 714400, 198249.0 / 1000160, 35783.0 / 156275, 247089.0 / 357200, 198249.0 / 2500400, 0.0, 32229.0 / 714400, 5220557.0 / 5000800)
    private val XYZ_P3 = m(446124.0 / 178915, -333277.0 / 357830, -72051.0 / 178915, -14852.0 / 17905, 63121.0 / 35810, 423.0 / 17905, 11844.0 / 330415, -50337.0 / 660830, 316169.0 / 330415)
    private val A98_XYZ = m(573536.0 / 994567, 263643.0 / 1420810, 187206.0 / 994567, 591459.0 / 1989134, 6239551.0 / 9945670, 374412.0 / 4972835, 53769.0 / 1989134, 351524.0 / 4972835, 4929758.0 / 4972835)
    private val XYZ_A98 = m(1829569.0 / 896150, -506331.0 / 896150, -308931.0 / 896150, -851781.0 / 878810, 1648619.0 / 878810, 36519.0 / 878810, 16779.0 / 1248040, -147721.0 / 1248040, 1266979.0 / 1248040)
    private val REC_XYZ = m(63426534.0 / 99577255, 20160776.0 / 139408157, 47086771.0 / 278816314, 26158966.0 / 99577255, 472592308.0 / 697040785, 8267143.0 / 139408157, 0.0, 19567812.0 / 697040785, 295819943.0 / 278816314)
    private val XYZ_REC = m(30757411.0 / 17917100, -6372589.0 / 17917100, -4539589.0 / 17917100, -19765991.0 / 29648200, 47925759.0 / 29648200, 467509.0 / 29648200, 792561.0 / 44930125, -1921689.0 / 44930125, 42328811.0 / 44930125)
    private val PRO_XYZ50 = m(0.79776664490064230, 0.13518129740053308, 0.03134773412839220, 0.28807482881940130, 0.71183523424187300, 0.00008993693872564, 0.0, 0.0, 0.82510460251046020)
    private val XYZ50_PRO = m(1.34578688164715830, -0.25557208737979464, -0.05110186497554526, -0.54463070512490190, 1.50824774284514680, 0.02052744743642139, 0.0, 0.0, 1.21196754563894520)
    private val D65_D50 = m(1.0479297925449969, 0.022946870601609652, -0.05019226628920524, 0.02962780877005599, 0.9904344267538799, -0.017073799063418826, -0.009243040646204504, 0.015055191490298152, 0.7518742814281371)
    private val D50_D65 = m(0.955473421488075, -0.02309845494876471, 0.06325924320057072, -0.0283697093338637, 1.0099953980813041, 0.021041441191917323, 0.012314014864481998, -0.020507649298898964, 1.330365926242124)
    private val XYZ_LMS = m(0.8190224379967030, 0.3619062600528904, -0.1288737815209879, 0.0329836539323885, 0.9292868615863434, 0.0361446663506424, 0.0481771893596242, 0.2642395317527308, 0.6335478284694309)
    private val LMS_XYZ = m(1.2268798758459243, -0.5578149944602171, 0.2813910456659647, -0.0405757452148008, 1.1122868032803170, -0.0717110580655164, -0.0763729366746601, -0.4214933324022432, 1.5869240198367816)
    private val LMS_LAB = m(0.2104542683093140, 0.7936177747023054, -0.0040720430116193, 1.9779985324311684, -2.4285922420485799, 0.4505937096174110, 0.0259040424655478, 0.7827717124575296, -0.8086757549230774)
    private val LAB_LMS = m(1.0, 0.3963377773761749, 0.2158037573099136, 1.0, -0.1055613458156586, -0.0638541728258133, 1.0, -0.0894841775298119, -1.2914855480194092)
    private val WHITE = m(0.3457 / 0.3585, 1.0, (1.0 - 0.3457 - 0.3585) / 0.3585)

    private inline fun each(v: DoubleArray, f: (Double) -> Double) = DoubleArray(3) { val x = v[it]; val s = if (x < 0) -1.0 else 1.0; s * f(abs(x)) }
    private fun srgbIn(v: DoubleArray) = each(v) { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
    private fun srgbOut(v: DoubleArray) = each(v) { if (it > 0.0031308) 1.055 * it.pow(1 / 2.4) - 0.055 else 12.92 * it }

    fun convert(v: DoubleArray, from: ColorSpace, to: ColorSpace): DoubleArray {
        if (from == ColorSpace.LCH && to == ColorSpace.LAB || from == ColorSpace.OKLCH && to == ColorSpace.OKLAB) return flat(v)
        if (from == ColorSpace.LAB && to == ColorSpace.LCH || from == ColorSpace.OKLAB && to == ColorSpace.OKLCH) return polar(v, to)
        if (from == ColorSpace.SRGB && to == ColorSpace.SRGB_LINEAR) return srgbIn(v)
        if (from == ColorSpace.SRGB_LINEAR && to == ColorSpace.SRGB) return srgbOut(v)
        return fromXyz(toXyz(v, from), to)
    }
    private fun flat(v: DoubleArray) = doubleArrayOf(v[0], v[1] * cos(v[2] * PI / 180), v[1] * sin(v[2] * PI / 180))
    private fun polar(v: DoubleArray, to: ColorSpace): DoubleArray {
        val c = sqrt(v[1] * v[1] + v[2] * v[2])
        // Without color there is no hue.
        return doubleArrayOf(v[0], c, if (c <= (if (to == ColorSpace.OKLCH) 0.000004 else 0.0015)) Double.NaN else CssColor.mod(atan2(v[2], v[1]) * 180 / PI))
    }

    private fun toXyz(v: DoubleArray, from: ColorSpace): DoubleArray = when (from) {
        ColorSpace.SRGB -> mul(RGB_XYZ, srgbIn(v))
        ColorSpace.SRGB_LINEAR -> mul(RGB_XYZ, v)
        ColorSpace.DISPLAY_P3 -> mul(P3_XYZ, srgbIn(v))
        ColorSpace.DISPLAY_P3_LINEAR -> mul(P3_XYZ, v)
        ColorSpace.A98 -> mul(A98_XYZ, each(v) { it.pow(563.0 / 256) })
        ColorSpace.PROPHOTO -> mul(D50_D65, mul(PRO_XYZ50, each(v) { if (it <= 16.0 / 512) it / 16 else it.pow(1.8) }))
        ColorSpace.REC2020 -> mul(REC_XYZ, each(v) { it.pow(2.4) })
        ColorSpace.XYZ_D65 -> v
        ColorSpace.XYZ_D50 -> mul(D50_D65, v)
        ColorSpace.LCH -> toXyz(flat(v), ColorSpace.LAB)
        ColorSpace.OKLCH -> toXyz(flat(v), ColorSpace.OKLAB)
        ColorSpace.LAB -> {
            val k = 24389.0 / 27; val e = 216.0 / 24389
            val f1 = (v[0] + 16) / 116; val f0 = v[1] / 500 + f1; val f2 = f1 - v[2] / 200
            val x = doubleArrayOf(if (f0.pow(3) > e) f0.pow(3) else (116 * f0 - 16) / k, if (v[0] > k * e) f1.pow(3) else v[0] / k, if (f2.pow(3) > e) f2.pow(3) else (116 * f2 - 16) / k)
            mul(D50_D65, DoubleArray(3) { x[it] * WHITE[it] })
        }
        ColorSpace.OKLAB -> { val l = mul(LAB_LMS, v); mul(LMS_XYZ, DoubleArray(3) { l[it].pow(3) }) }
        ColorSpace.HSL, ColorSpace.HWB -> error("not reached")
    }

    private fun fromXyz(v: DoubleArray, to: ColorSpace): DoubleArray = when (to) {
        ColorSpace.SRGB -> srgbOut(mul(XYZ_RGB, v))
        ColorSpace.SRGB_LINEAR -> mul(XYZ_RGB, v)
        ColorSpace.DISPLAY_P3 -> srgbOut(mul(XYZ_P3, v))
        ColorSpace.DISPLAY_P3_LINEAR -> mul(XYZ_P3, v)
        ColorSpace.A98 -> each(mul(XYZ_A98, v)) { it.pow(256.0 / 563) }
        ColorSpace.PROPHOTO -> each(mul(XYZ50_PRO, mul(D65_D50, v))) { if (it >= 1.0 / 512) it.pow(1 / 1.8) else 16 * it }
        ColorSpace.REC2020 -> each(mul(XYZ_REC, v)) { it.pow(1 / 2.4) }
        ColorSpace.XYZ_D65 -> v
        ColorSpace.XYZ_D50 -> mul(D65_D50, v)
        ColorSpace.LCH -> polar(fromXyz(v, ColorSpace.LAB), to)
        ColorSpace.OKLCH -> polar(fromXyz(v, ColorSpace.OKLAB), to)
        ColorSpace.LAB -> {
            val k = 24389.0 / 27; val e = 216.0 / 24389
            val x = mul(D65_D50, v)
            val f = DoubleArray(3) { val q = x[it] / WHITE[it]; if (q > e) cbrt(q) else (k * q + 16) / 116 }
            doubleArrayOf(116 * f[1] - 16, 500 * (f[0] - f[1]), 200 * (f[1] - f[2]))
        }
        ColorSpace.OKLAB -> { val l = mul(XYZ_LMS, v); mul(LMS_LAB, DoubleArray(3) { cbrt(l[it]) }) }
        ColorSpace.HSL, ColorSpace.HWB -> error("not reached")
    }

    private val ALIKE = listOf(
        // Channels that carry over `none` from one space to another.
        mapOf(ColorSpace.LAB to 0, ColorSpace.LCH to 0, ColorSpace.OKLAB to 0, ColorSpace.OKLCH to 0, ColorSpace.HSL to 2),
        mapOf(ColorSpace.LCH to 1, ColorSpace.OKLCH to 1, ColorSpace.HSL to 1),
        mapOf(ColorSpace.LCH to 2, ColorSpace.OKLCH to 2, ColorSpace.HSL to 0, ColorSpace.HWB to 0),
        mapOf(ColorSpace.LAB to 1, ColorSpace.OKLAB to 1), mapOf(ColorSpace.LAB to 2, ColorSpace.OKLAB to 2),
    )
    private fun rgbLike(s: ColorSpace) = s.ordinal <= ColorSpace.REC2020.ordinal
    private fun xyzLike(s: ColorSpace) = s == ColorSpace.XYZ_D50 || s == ColorSpace.XYZ_D65

    /** Converts, and keeps channels that were `none` where the other space has a channel of the same meaning. */
    fun convertForMix(c: CssColor, to: ColorSpace): CssColor {
        val from = c.space
        if (from == to) return c
        val r = c.to(to)
        val v = doubleArrayOf(r.a, r.b, r.c)
        val old = doubleArrayOf(c.a, c.b, c.c)
        if (rgbLike(from) && rgbLike(to) || xyzLike(from) && xyzLike(to)) { for (i in 0..2) if (old[i].isNaN()) v[i] = Double.NaN }
        else for (m in ALIKE) { val i = m[from]; val j = m[to]; if (i != null && j != null && old[i].isNaN()) v[j] = Double.NaN }
        return CssColor(to, v[0], v[1], v[2], c.alpha, r.isLegacy)
    }

    /** A color between [x] and [y], at [t] from 0 to 1, by the rules of CSS Color 4. */
    fun mix(x: CssColor, y: CssColor, t: Double, space: ColorSpace, hue: String = "shorter", scale: Double = 1.0): CssColor {
        val p = convertForMix(x, space); val q = convertForMix(y, space)
        val pv = doubleArrayOf(p.a, p.b, p.c, p.alpha); val qv = doubleArrayOf(q.a, q.b, q.c, q.alpha)
        val none = BooleanArray(4)
        for (i in 0..3) { none[i] = pv[i].isNaN() && qv[i].isNaN(); if (pv[i].isNaN()) pv[i] = qv[i] else if (qv[i].isNaN()) qv[i] = pv[i] }
        val pa = CssColor.zero(pv[3]); val qa = CssColor.zero(qv[3])
        val alpha = pa + (qa - pa) * t
        val out = DoubleArray(3)
        for (i in 0..2) {
            if (none[i]) { out[i] = Double.NaN; continue }
            if (i == space.hueAt) {
                var h1 = CssColor.mod(pv[i]); var h2 = CssColor.mod(qv[i]); val d = h2 - h1
                when (hue) {
                    "longer" -> if (d > 0 && d < 180) h1 += 360 else if (d > -180 && d <= 0) h2 += 360
                    "increasing" -> if (d < 0) h2 += 360
                    "decreasing" -> if (d > 0) h1 += 360
                    else -> if (d > 180) h1 += 360 else if (d < -180) h2 += 360
                }
                out[i] = CssColor.mod(h1 + (h2 - h1) * t)
            } else {
                val a = pv[i] * (if (none[3]) 1.0 else pa); val b = qv[i] * (if (none[3]) 1.0 else qa)
                val v = a + (b - a) * t
                out[i] = if (none[3] || alpha == 0.0) v else v / alpha
            }
        }
        return CssColor(space, out[0], out[1], out[2], if (none[3]) Double.NaN else alpha * scale)
    }
}

/** `color-mix()` as the page wrote it. */
@InternalKiteWebApi
public class ColorMix internal constructor(internal val space: ColorSpace, internal val hue: String?, internal val parts: List<Pair<CssValue, CssValue?>>, private val showsSpace: Boolean) : CssValue() {
    override fun write(out: StringBuilder) {
        out.append("color-mix(")
        if (showsSpace) { out.append("in ").append(space.cssName); if (hue != null && hue != "shorter") out.append(' ').append(hue).append(" hue"); out.append(", ") }
        val half = parts.size == 2 && isHalf(0) && isHalf(1)
        parts.forEachIndexed { i, (c, p) ->
            if (i > 0) out.append(", ")
            c.write(out)
            // The second share says nothing when both give 100%.
            val redundant = p == null || half || parts.size == 2 && i == 1 && p is Percentage && (parts[0].second as? Percentage)?.value == 100 - p.value
            if (!redundant) { out.append(' '); p.write(out) }
        }
        if (parts.size == 2 && parts[0].second == null && !half) Unit
        out.append(')')
    }
    private fun isHalf(i: Int) = parts[i].second.let { it == null || it is Percentage && it.value == 50.0 }

    internal fun resolve(color: (CssValue) -> CssColor?, percent: (CssValue) -> Double): CssColor? {
        val colors = parts.map { color(it.first)?.without() ?: return null }
        val given = parts.map { p -> p.second?.let { percent(it) } }
        val sum = given.sumOf { it ?: 0.0 }
        val missing = given.count { it == null }
        val shares = given.map { it ?: ((100 - sum).coerceAtLeast(0.0) / missing) }
        val total = shares.sum()
        val alpha = if (total < 100) total / 100 else 1.0
        if (total == 0.0) return ColorMath.mix(colors[0], colors[1 % colors.size], 0.5, space, hue ?: "shorter", 0.0).old().let { it }
        var at = colors[0]
        var weight = shares[0]
        for (i in 1 until colors.size) { weight += shares[i]; at = ColorMath.mix(at, colors[i], if (weight == 0.0) 0.5 else shares[i] / weight, space, hue ?: "shorter") }
        return CssColor(at.space, at.a, at.b, at.c, at.alpha * alpha).old()
    }
    override fun equals(other: Any?): Boolean = other is ColorMix && other.toString() == toString()
    override fun hashCode(): Int = parts.hashCode()
}

/** A color made from another one, such as `rgb(from red r g calc(b + 1))`. */
@InternalKiteWebApi
public class RelativeColor internal constructor(internal val space: ColorSpace, internal val isRgb: Boolean, internal val hasAlpha: Boolean, internal val origin: CssValue, internal val channels: List<CssValue>, internal val alpha: CssValue?) : CssValue() {
    override fun write(out: StringBuilder) {
        out.append(if (isRgb) "rgb" else if (space.isInColorFunction) "color" else space.cssName).append("(from ")
        origin.write(out)
        if (space.isInColorFunction && !isRgb) out.append(' ').append(space.cssName)
        for (c in channels) { out.append(' '); c.write(out) }
        if (alpha != null) { out.append(" / "); alpha.write(out) }
        out.append(')')
    }
    override fun equals(other: Any?): Boolean = other is RelativeColor && other.toString() == toString()
    override fun hashCode(): Int = channels.hashCode()

    internal fun alpha(from: CssColor): Double? = read(from) { o, channel -> if (alpha == null) o.alpha else channel(alpha, 3)?.let { if (it.isNaN()) it else it.coerceIn(0.0, 1.0) } }
    private fun <T> read(from: CssColor, use: (CssColor, (CssValue, Int) -> Double?) -> T?): T? {
        val o = ColorMath.convertForMix(from.without(), space)
        val scale = if (isRgb) 255.0 else 1.0
        val names = Colors.channels(space, isRgb)
        val resolver = CalcResolver { v, n -> when (n) { names[0] -> CssColor.zero(o.a) * scale; names[1] -> CssColor.zero(o.b) * scale; names[2] -> CssColor.zero(o.c) * scale; "alpha" -> CssColor.zero(o.alpha); else -> if (Units.factor(n).isNaN()) null else v } }
        fun channel(v: CssValue, i: Int): Double? = when (v) {
            is Ident -> when (v.name) { names[0] -> o.a * scale; names[1] -> o.b * scale; names[2] -> o.c * scale; "alpha" -> o.alpha; else -> null }
            is Keyword -> Double.NaN
            is CalcValue -> (Calc.simplify(v.node, resolver) as? CalcNode.Leaf)?.let { if (it.unit == "%") Colors.percent(space, isRgb, i, it.value) else it.value }
            is NumberValue -> v.value
            is Percentage -> Colors.percent(space, isRgb, i, v.value)
            is Dimension -> v.value * Units.factor(v.unit)
            else -> null
        }
        return use(o, ::channel)
    }

    internal fun resolve(from: CssColor): CssColor? = read(from) { o, channel ->
        val scale = if (isRgb) 255.0 else 1.0
        val v = channels.mapIndexed { i, c -> (channel(c, i) ?: return@read null) / scale }
        val al = if (alpha == null) o.alpha else (channel(alpha, 3) ?: return@read null).let { if (it.isNaN()) it else it.coerceIn(0.0, 1.0) }
        val r = Colors.make(space, v[0], v[1], v[2], al)
        // The old forms show their relative colors as color(srgb ...).
        r.old()
    }
}

/** `alpha(from red / 50%)`: the same color with another alpha. */
@InternalKiteWebApi
public class AlphaColor internal constructor(internal val origin: CssValue, internal val alpha: CssValue?) : CssValue() {
    override fun write(out: StringBuilder) { out.append("alpha(from "); origin.write(out); if (alpha != null) { out.append(" / "); alpha.write(out) }; out.append(')') }
    override fun equals(other: Any?): Boolean = other is AlphaColor && other.toString() == toString()
    override fun hashCode(): Int = origin.hashCode()
    internal fun resolve(from: CssColor): CssColor? {
        val c = from.without()
        val a = if (alpha == null) c.alpha else RelativeColor(c.space, false, true, c, List(3) { NumberValue.ONE }, alpha).alpha(c) ?: return null
        return if (c.isLegacy) CssColor(ColorSpace.SRGB, CssColor.zero(c.a), CssColor.zero(c.b), CssColor.zero(c.c), a) else CssColor(c.space, c.a, c.b, c.c, a)
    }
}

@InternalKiteWebApi
public class LightDark internal constructor(internal val light: CssValue, internal val dark: CssValue) : CssValue() {
    override fun write(out: StringBuilder) { out.append("light-dark("); light.write(out); out.append(", "); dark.write(out); out.append(')') }
    override fun equals(other: Any?): Boolean = other is LightDark && other.light == light && other.dark == dark
    override fun hashCode(): Int = light.hashCode() * 31 + dark.hashCode()
}

@InternalKiteWebApi
public object Colors {
    internal fun channels(space: ColorSpace, isRgb: Boolean): List<String> = when (space) {
        ColorSpace.XYZ_D50, ColorSpace.XYZ_D65 -> listOf("x", "y", "z")
        ColorSpace.LAB, ColorSpace.OKLAB -> listOf("l", "a", "b")
        ColorSpace.LCH, ColorSpace.OKLCH -> listOf("l", "c", "h")
        ColorSpace.HSL -> listOf("h", "s", "l")
        ColorSpace.HWB -> listOf("h", "w", "b")
        else -> listOf("r", "g", "b")
    }

    /** What [p] percent of the channel [i] are. */
    internal fun percent(space: ColorSpace, isRgb: Boolean, i: Int, p: Double): Double = p / 100 * when {
        i == 3 -> 1.0
        isRgb -> 255.0
        space == ColorSpace.LAB -> if (i == 0) 100.0 else 125.0
        space == ColorSpace.LCH -> if (i == 0) 100.0 else 150.0
        space == ColorSpace.OKLAB || space == ColorSpace.OKLCH -> if (i == 0) 1.0 else 0.4
        space == ColorSpace.HSL || space == ColorSpace.HWB -> 100.0
        else -> 1.0
    }

    /** Keeps lightness and chroma in their range. */
    internal fun make(space: ColorSpace, a: Double, b: Double, c: Double, alpha: Double, legacy: Boolean = false): CssColor {
        fun range(v: Double, hi: Double) = if (v.isNaN()) v else v.coerceIn(0.0, hi)
        fun low(v: Double) = if (v.isNaN()) v else max(0.0, v)
        fun hue(v: Double) = if (v.isNaN()) v else if (v.isInfinite()) 0.0 else CssColor.mod(v)
        return when (space) {
            ColorSpace.LAB -> CssColor(space, range(a, 100.0), b, c, alpha)
            ColorSpace.OKLAB -> CssColor(space, range(a, 1.0), b, c, alpha)
            ColorSpace.LCH -> CssColor(space, range(a, 100.0), low(b), hue(c), alpha)
            ColorSpace.OKLCH -> CssColor(space, range(a, 1.0), low(b), hue(c), alpha)
            ColorSpace.HSL -> CssColor(space, hue(a), low(b), c, alpha, legacy)
            ColorSpace.HWB -> CssColor(space, hue(a), b, c, alpha, legacy)
            else -> CssColor(space, a, b, c, alpha, legacy)
        }
    }

    /** The colors with a name, `transparent` among them. */
    public fun named(name: String): CssColor? = NAMES[name]?.let { CssColor(ColorSpace.SRGB, (it shr 16 and 255) / 255.0, (it shr 8 and 255) / 255.0, (it and 255) / 255.0, if (name == "transparent") 0.0 else 1.0, true, name) }

    /** Colors of the system, in the light and in the dark look. */
    public fun system(name: String, dark: Boolean): CssColor? = SYSTEM[name]?.let { CssColor.rgb(if (dark) it.second else it.first) }

    public fun hex(text: String): CssColor? {
        if (text.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
        fun d(i: Int) = text[i].digitToInt(16)
        fun two(i: Int) = d(i) * 16 + d(i + 1)
        return when (text.length) {
            3, 4 -> CssColor.rgb(((if (text.length == 4) d(3) * 17 else 255) shl 24) or (d(0) * 17 shl 16) or (d(1) * 17 shl 8) or d(2) * 17)
            6, 8 -> CssColor.rgb(((if (text.length == 8) two(6) else 255) shl 24) or (two(0) shl 16) or (two(2) shl 8) or two(4))
            else -> null
        }
    }

    private fun ink(v: Long) = v.toInt()
    private val SYSTEM: Map<String, Pair<Int, Int>> = run {
        val text = ink(0xFF000000) to ink(0xFFFFFFFF); val back = ink(0xFFFFFFFF) to ink(0xFF121212)
        val face = ink(0xFFEFEFEF) to ink(0xFF6B6B6B); val gray = ink(0xFF808080) to ink(0xFF808080)
        mapOf(
            "canvas" to back, "canvastext" to text, "linktext" to (ink(0xFF0000EE) to ink(0xFF9E9EFF)), "visitedtext" to (ink(0xFF551A8B) to ink(0xFFD0ADF0)), "activetext" to (ink(0xFFFF0000) to ink(0xFFFF9E9E)),
            "buttonface" to face, "buttontext" to text, "buttonborder" to (ink(0xFF000000) to ink(0xFFFFFFFF)), "field" to (ink(0xFFFFFFFF) to ink(0xFF3B3B3B)), "fieldtext" to text,
            "highlight" to (ink(0xFF1E90FF) to ink(0xFF1E90FF)), "highlighttext" to (ink(0xFFFFFFFF) to ink(0xFFFFFFFF)), "selecteditem" to (ink(0xFF1967D2) to ink(0xFF99C8FF)), "selecteditemtext" to (ink(0xFFFFFFFF) to ink(0xFF3B3B3B)),
            "mark" to (ink(0xFFFFFF00) to ink(0xFFFFFF00)), "marktext" to (ink(0xFF000000) to ink(0xFF000000)), "graytext" to gray, "accentcolor" to (ink(0xFF0075FF) to ink(0xFF99C8FF)), "accentcolortext" to (ink(0xFFFFFFFF) to ink(0xFF000000)),
            // Old names stand for the new ones.
            "activeborder" to (text), "activecaption" to back, "appworkspace" to back, "background" to back, "buttonhighlight" to face, "buttonshadow" to face, "captiontext" to text, "inactiveborder" to text, "inactivecaption" to back,
            "-webkit-link" to (ink(0xFF0000EE) to ink(0xFF9E9EFF)), "-webkit-activelink" to (ink(0xFFFF0000) to ink(0xFFFF9E9E)), "-webkit-focus-ring-color" to (ink(0xFF005FCC) to ink(0xFF65ADFF)),
            "inactivecaptiontext" to gray, "infobackground" to back, "infotext" to text, "menu" to back, "menutext" to text, "scrollbar" to back, "threeddarkshadow" to text, "threedface" to face, "threedhighlight" to text,
            "threedlightshadow" to text, "threedshadow" to text, "window" to back, "windowframe" to text, "windowtext" to text,
        )
    }

    private val NAMES: Map<String, Int> = ("aliceblue f0f8ff antiquewhite faebd7 aqua 00ffff aquamarine 7fffd4 azure f0ffff beige f5f5dc bisque ffe4c4 black 000000 blanchedalmond ffebcd blue 0000ff blueviolet 8a2be2 brown a52a2a " +
        "burlywood deb887 cadetblue 5f9ea0 chartreuse 7fff00 chocolate d2691e coral ff7f50 cornflowerblue 6495ed cornsilk fff8dc crimson dc143c cyan 00ffff darkblue 00008b darkcyan 008b8b darkgoldenrod b8860b darkgray a9a9a9 " +
        "darkgreen 006400 darkgrey a9a9a9 darkkhaki bdb76b darkmagenta 8b008b darkolivegreen 556b2f darkorange ff8c00 darkorchid 9932cc darkred 8b0000 darksalmon e9967a darkseagreen 8fbc8f darkslateblue 483d8b darkslategray 2f4f4f " +
        "darkslategrey 2f4f4f darkturquoise 00ced1 darkviolet 9400d3 deeppink ff1493 deepskyblue 00bfff dimgray 696969 dimgrey 696969 dodgerblue 1e90ff firebrick b22222 floralwhite fffaf0 forestgreen 228b22 fuchsia ff00ff " +
        "gainsboro dcdcdc ghostwhite f8f8ff gold ffd700 goldenrod daa520 gray 808080 green 008000 greenyellow adff2f grey 808080 honeydew f0fff0 hotpink ff69b4 indianred cd5c5c indigo 4b0082 ivory fffff0 khaki f0e68c " +
        "lavender e6e6fa lavenderblush fff0f5 lawngreen 7cfc00 lemonchiffon fffacd lightblue add8e6 lightcoral f08080 lightcyan e0ffff lightgoldenrodyellow fafad2 lightgray d3d3d3 lightgreen 90ee90 lightgrey d3d3d3 " +
        "lightpink ffb6c1 lightsalmon ffa07a lightseagreen 20b2aa lightskyblue 87cefa lightslategray 778899 lightslategrey 778899 lightsteelblue b0c4de lightyellow ffffe0 lime 00ff00 limegreen 32cd32 linen faf0e6 " +
        "magenta ff00ff maroon 800000 mediumaquamarine 66cdaa mediumblue 0000cd mediumorchid ba55d3 mediumpurple 9370db mediumseagreen 3cb371 mediumslateblue 7b68ee mediumspringgreen 00fa9a mediumturquoise 48d1cc " +
        "mediumvioletred c71585 midnightblue 191970 mintcream f5fffa mistyrose ffe4e1 moccasin ffe4b5 navajowhite ffdead navy 000080 oldlace fdf5e6 olive 808000 olivedrab 6b8e23 orange ffa500 orangered ff4500 orchid da70d6 " +
        "palegoldenrod eee8aa palegreen 98fb98 paleturquoise afeeee palevioletred db7093 papayawhip ffefd5 peachpuff ffdab9 peru cd853f pink ffc0cb plum dda0dd powderblue b0e0e6 purple 800080 rebeccapurple 663399 red ff0000 " +
        "rosybrown bc8f8f royalblue 4169e1 saddlebrown 8b4513 salmon fa8072 sandybrown f4a460 seagreen 2e8b57 seashell fff5ee sienna a0522d silver c0c0c0 skyblue 87ceeb slateblue 6a5acd slategray 708090 slategrey 708090 " +
        "snow fffafa springgreen 00ff7f steelblue 4682b4 tan d2b48c teal 008080 thistle d8bfd8 tomato ff6347 transparent 000000 turquoise 40e0d0 violet ee82ee wheat f5deb3 white ffffff whitesmoke f5f5f5 yellow ffff00 yellowgreen 9acd32")
        .split(' ').chunked(2).associate { it[0] to it[1].toInt(16) }
    internal fun isSystem(name: String) = name in SYSTEM
}
