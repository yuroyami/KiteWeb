package io.github.yuroyami.kiteweb.engine

import kotlin.math.*

/** Writes pictures as baseline JPEG files (ITU-T T.81), for `toBlob` and `toDataURL` of a canvas. */
internal class Jpeg private constructor(private val argb: IntArray, private val width: Int, private val height: Int, private val quality: Int) {
    private var out = ByteArray(width * height / 4 + 1024); private var size = 0
    private var bits = 0; private var count = 0
    private val light = table(LIGHT); private val color = table(COLOR)

    private fun table(base: IntArray): IntArray { val k = if (quality < 50) 5000 / quality else 200 - quality * 2; return IntArray(64) { ((base[it] * k + 50) / 100).coerceIn(1, 255) } }
    private fun byte(v: Int) { if (size == out.size) out = out.copyOf(size * 2); out[size++] = v.toByte() }
    private fun word(v: Int) { byte(v shr 8); byte(v) }
    private fun put(code: Int, length: Int) { bits = bits shl length or code; count += length; while (count >= 8) { val b = bits shr (count - 8) and 255; byte(b); if (b == 255) byte(0); count -= 8 }; bits = bits and ((1 shl count) - 1) }

    fun write(): ByteArray {
        word(0xFFD8); word(0xFFE0); word(16); for (c in "JFIF\u0000") byte(c.code); word(0x0101); byte(0); word(1); word(1); word(0)
        for ((i, t) in listOf(light, color).withIndex()) { word(0xFFDB); word(67); byte(i); for (k in ZIGZAG) byte(t[k]) }
        // Fine pictures keep all of their color.
        val step = if (quality >= 90) 1 else 2
        word(0xFFC0); word(17); byte(8); word(height); word(width); byte(3); byte(1); byte(step * 16 + step); byte(0); byte(2); byte(0x11); byte(1); byte(3); byte(0x11); byte(1)
        for ((i, t) in listOf(DC_LIGHT, AC_LIGHT, DC_COLOR, AC_COLOR).withIndex()) { word(0xFFC4); word(19 + t.symbols.size); byte((i and 1) * 16 + i / 2); for (n in t.counts) byte(n); for (s in t.symbols) byte(s) }
        word(0xFFDA); word(12); byte(3); byte(1); byte(0); byte(2); byte(0x11); byte(3); byte(0x11); byte(0); byte(63); byte(0)
        val last = IntArray(3); val block = FloatArray(64); val side = 8 * step
        for (y in 0 until height step side) for (x in 0 until width step side) {
            for (v in 0 until step) for (h in 0 until step) { read(block, x + h * 8, y + v * 8, 1, 0); last[0] = code(block, light, last[0], DC_LIGHT, AC_LIGHT) }
            for (c in 1..2) { read(block, x, y, step, c); last[c] = code(block, color, last[c], DC_COLOR, AC_COLOR) }
        }
        if (count > 0) put((1 shl (8 - count)) - 1, 8 - count)
        word(0xFFD9)
        return out.copyOf(size)
    }

    private fun read(to: FloatArray, x0: Int, y0: Int, step: Int, part: Int) {
        for (y in 0 until 8) for (x in 0 until 8) {
            var sum = 0f
            for (v in 0 until step) for (h in 0 until step) {
                val p = argb[min(y0 + y * step + v, height - 1) * width + min(x0 + x * step + h, width - 1)]
                val r = p shr 16 and 255; val g = p shr 8 and 255; val b = p and 255
                sum += when (part) { 0 -> 0.299f * r + 0.587f * g + 0.114f * b - 128; 1 -> -0.168736f * r - 0.331264f * g + 0.5f * b; else -> 0.5f * r - 0.418688f * g - 0.081312f * b }
            }
            to[y * 8 + x] = sum / (step * step)
        }
    }

    private fun code(b: FloatArray, table: IntArray, before: Int, dc: Codes, ac: Codes): Int {
        val half = FloatArray(64); val q = IntArray(64)
        for (y in 0 until 8) for (u in 0 until 8) { var s = 0f; for (x in 0 until 8) s += b[y * 8 + x] * WAVES[u * 8 + x]; half[y * 8 + u] = s }
        for (u in 0 until 8) for (v in 0 until 8) { var s = 0f; for (y in 0 until 8) s += half[y * 8 + u] * WAVES[v * 8 + y]; q[v * 8 + u] = (s / table[v * 8 + u]).roundToInt() }
        fun number(v: Int): Int = 32 - abs(v).countLeadingZeroBits()
        fun value(v: Int, n: Int) { if (n > 0) put(if (v < 0) v + (1 shl n) - 1 else v, n) }
        val d = q[0] - before; val n = number(d)
        put(dc.codes[n], dc.lengths[n]); value(d, n)
        var zeros = 0
        for (k in 1 until 64) {
            val v = q[ZIGZAG[k]]
            if (v == 0) { zeros++; continue }
            while (zeros > 15) { put(ac.codes[0xF0], ac.lengths[0xF0]); zeros -= 16 }
            val m = number(v); val s = zeros * 16 + m
            put(ac.codes[s], ac.lengths[s]); value(v, m); zeros = 0
        }
        if (zeros > 0) put(ac.codes[0], ac.lengths[0])
        return q[0]
    }

    private class Codes(val counts: IntArray, val symbols: IntArray) {
        val codes = IntArray(256); val lengths = IntArray(256)
        init { var c = 0; var k = 0; for (l in 1..16) { repeat(counts[l - 1]) { codes[symbols[k]] = c++; lengths[symbols[k++]] = l }; c = c shl 1 } }
    }

    companion object {
        /** The file for opaque pixels. [quality] goes from 0 to 1. */
        fun encode(argb: IntArray, width: Int, height: Int, quality: Double): ByteArray = Jpeg(argb, width, height, (quality * 100).roundToInt().coerceIn(1, 100)).write()

        private val WAVES = FloatArray(64) { val u = it / 8; val x = it % 8; ((if (u == 0) sqrt(0.125) else 0.5) * cos((2 * x + 1) * u * PI / 16)).toFloat() }
        private val ZIGZAG = intArrayOf(0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28, 35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63)
        // The tables of annex K.
        private val LIGHT = intArrayOf(16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55, 14, 13, 16, 24, 40, 57, 69, 56, 14, 17, 22, 29, 51, 87, 80, 62, 18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113, 92, 49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99)
        private val COLOR = IntArray(64) { 99 }.also { t -> intArrayOf(17, 18, 24, 47).copyInto(t, 0); intArrayOf(18, 21, 26, 66).copyInto(t, 8); intArrayOf(24, 26, 56).copyInto(t, 16); intArrayOf(47, 66).copyInto(t, 24) }
        private fun hex(s: String) = IntArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16) }
        private val DC_LIGHT = Codes(intArrayOf(0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0), IntArray(12) { it })
        private val DC_COLOR = Codes(intArrayOf(0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0), IntArray(12) { it })
        private val AC_LIGHT = Codes(intArrayOf(0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 125), hex("01020300041105122131410613516107227114328191a1082342b1c11552d1f02433627282090a161718191a25262728292a3435363738393a434445464748494a535455565758595a636465666768696a737475767778797a838485868788898a92939495969798999aa2a3a4a5a6a7a8a9aab2b3b4b5b6b7b8b9bac2c3c4c5c6c7c8c9cad2d3d4d5d6d7d8d9dae1e2e3e4e5e6e7e8e9eaf1f2f3f4f5f6f7f8f9fa"))
        private val AC_COLOR = Codes(intArrayOf(0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 119), hex("0001020311040521310612415107617113223281081442" + "91a1b1c109233352f0156272d10a162434e125f11718191a262728292a35363738393a434445464748494a535455565758595a636465666768696a737475767778797a82838485868788898a92939495969798999aa2a3a4a5a6a7a8a9aab2b3b4b5b6b7b8b9bac2c3c4c5c6c7c8c9cad2d3d4d5d6d7d8d9dae2e3e4e5e6e7e8e9eaf2f3f4f5f6f7f8f9fa"))
    }
}
