package io.github.yuroyami.kiteweb.paint

import kotlin.math.*

/** Pixels with their alpha multiplied in, as 0xAARRGGBB. */
internal class Pixels(val width: Int, val height: Int, val data: IntArray = IntArray(width * height)) {
    fun copy() = Pixels(width, height, data.copyOf())
}

/** The operations of filters on whole pictures. */
internal object Filters {
    // ---- Blur ----

    /** A blur by three passes of a box, which comes close to that of a Gauss curve, as browsers do it. */
    fun blur(p: Pixels, sx: Double, sy: Double): Pixels {
        var o = p
        if (sx > 0.01) o = pass(o, sx, true)
        if (sy > 0.01) o = pass(o, sy, false)
        return o
    }
    private fun pass(p: Pixels, sigma: Double, isAcross: Boolean): Pixels {
        val out = Pixels(p.width, p.height)
        val n = if (isAcross) p.width else p.height; val lines = if (isAcross) p.height else p.width
        val step = if (isAcross) 1 else p.width; val next = if (isAcross) p.width else 1
        if (n == 0 || lines == 0) return out
        if (sigma < 2.0) {
            // Small blurs use the curve itself.
            val r = ceil(sigma * 3).toInt(); val k = DoubleArray(2 * r + 1) { exp(-(it - r.toDouble()).pow(2) / (2 * sigma * sigma)) }; val sum = k.sum(); for (i in k.indices) k[i] /= sum
            for (l in 0 until lines) { val base = l * next
                for (i in 0 until n) { var a = 0.0; var c = 0.0; var g = 0.0; var b = 0.0
                    for (j in maxOf(0, i - r)..minOf(n - 1, i + r)) { val v = p.data[base + j * step]; if (v == 0) continue; val w = k[j - i + r]; a += (v ushr 24) * w; c += (v shr 16 and 255) * w; g += (v shr 8 and 255) * w; b += (v and 255) * w }
                    out.data[base + i * step] = pack(a, c, g, b) } }
            return out
        }
        val d = maxOf(1, floor(sigma * 3 * sqrt(2 * PI) / 4 + 0.5).toInt())
        val ch = Array(4) { DoubleArray(n) }; val tmp = DoubleArray(n)
        for (l in 0 until lines) {
            val base = l * next
            var any = false
            for (i in 0 until n) { val v = p.data[base + i * step]; if (v != 0) any = true; ch[0][i] = (v ushr 24).toDouble(); ch[1][i] = (v shr 16 and 255).toDouble(); ch[2][i] = (v shr 8 and 255).toDouble(); ch[3][i] = (v and 255).toDouble() }
            if (!any) continue
            for (c in ch) {
                if (d % 2 == 1) { box(c, tmp, d, -(d / 2)); box(tmp, c, d, -(d / 2)); box(c, tmp, d, -(d / 2)) }
                else { box(c, tmp, d, -(d / 2)); box(tmp, c, d, -(d / 2) + 1); box(c, tmp, d + 1, -(d / 2)) }
                tmp.copyInto(c)
            }
            for (i in 0 until n) out.data[base + i * step] = pack(ch[0][i], ch[1][i], ch[2][i], ch[3][i])
        }
        return out
    }
    /** The average of [d] values that start [from] behind each place. */
    private fun box(a: DoubleArray, out: DoubleArray, d: Int, from: Int) {
        val n = a.size
        var sum = 0.0
        for (i in from until from + d) if (i in 0 until n) sum += a[i]
        for (i in 0 until n) { out[i] = sum / d; val leave = i + from; val enter = i + from + d; if (leave in 0 until n) sum -= a[leave]; if (enter in 0 until n) sum += a[enter] }
    }
    fun pack(a: Double, r: Double, g: Double, b: Double): Int { val x = (a + 0.5).toInt().coerceIn(0, 255); return x shl 24 or ((r + 0.5).toInt().coerceIn(0, x) shl 16) or ((g + 0.5).toInt().coerceIn(0, x) shl 8) or (b + 0.5).toInt().coerceIn(0, x) }

    // ---- Colors ----

    private val TO_LINEAR = DoubleArray(256) { val c = it / 255.0; if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4) }
    private fun toSrgb(c: Double): Double = if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1 / 2.4) - 0.055
    private val FROM_LINEAR = IntArray(4097) { (toSrgb(it / 4096.0) * 255 + 0.5).toInt() }
    fun toLinear(p: Pixels): Pixels = curve(p) { (TO_LINEAR[it] * 255 + 0.5).toInt() }
    fun fromLinear(p: Pixels): Pixels = curve(p) { FROM_LINEAR[(it / 255.0 * 4096 + 0.5).toInt()] }
    private fun curve(p: Pixels, f: (Int) -> Int): Pixels {
        val t = IntArray(256) { f(it) }
        return Pixels(p.width, p.height, IntArray(p.data.size) { i -> val v = p.data[i]; val a = v ushr 24; if (a == 0) 0 else if (a == 255) -0x1000000 or (t[v shr 16 and 255] shl 16) or (t[v shr 8 and 255] shl 8) or t[v and 255] else {
            fun c(s: Int) = (t[minOf(255, ((v shr s and 255) * 255 + a / 2) / a)] * a + 127) / 255
            a shl 24 or (c(16) shl 16) or (c(8) shl 8) or c(0) } })
    }
    fun colors(p: Pixels, m: DoubleArray): Pixels {
        val out = IntArray(p.data.size)
        var last = 0; var lastOut = 0; var has = false
        for (i in out.indices) {
            val v = p.data[i]
            if (has && v == last) { out[i] = lastOut; continue }
            val a = (v ushr 24) / 255.0; val r: Double; val g: Double; val b: Double
            if (a == 0.0) { r = 0.0; g = 0.0; b = 0.0 } else { r = (v shr 16 and 255) / 255.0 / a; g = (v shr 8 and 255) / 255.0 / a; b = (v and 255) / 255.0 / a }
            fun row(k: Int) = (m[k] * r + m[k + 1] * g + m[k + 2] * b + m[k + 3] * a + m[k + 4]).coerceIn(0.0, 1.0)
            val na = row(15) * 255
            val o = pack(na, row(0) * na, row(5) * na, row(10) * na)
            out[i] = o; last = v; lastOut = o; has = true
        }
        return Pixels(p.width, p.height, out)
    }
    fun transfer(p: Pixels, t: List<DoubleArray?>): Pixels = Pixels(p.width, p.height, IntArray(p.data.size) { i ->
        val v = p.data[i]; val a = v ushr 24
        fun c(s: Int, k: Int): Double { val x = if (a == 0) 0 else minOf(255, ((v shr s and 255) * 255 + a / 2) / a); return t[k]?.get(x) ?: (x / 255.0) }
        val na = (t[3]?.get(a) ?: (a / 255.0)) * 255
        pack(na, c(16, 0) * na, c(8, 1) * na, c(0, 2) * na)
    })

    fun offset(p: Pixels, dx: Int, dy: Int): Pixels {
        if (dx == 0 && dy == 0) return p
        val o = Pixels(p.width, p.height)
        for (y in 0 until p.height) { val f = y - dy; if (f !in 0 until p.height) continue; val a = maxOf(0, dx); val b = minOf(p.width, p.width + dx); if (b > a) p.data.copyInto(o.data, y * p.width + a, f * p.width + a - dx, f * p.width + b - dx) }
        return o
    }
    /** The shape of [p] in one color. */
    fun tint(p: Pixels, argb: Int): Pixels {
        val ca = argb ushr 24; val t = IntArray(256) { a -> val k = a * ca / 255.0; pack(k, (argb shr 16 and 255) * k / 255, (argb shr 8 and 255) * k / 255, (argb and 255) * k / 255) }
        return Pixels(p.width, p.height, IntArray(p.data.size) { t[p.data[it] ushr 24] })
    }
    fun flood(w: Int, h: Int, argb: Int): Pixels { val a = (argb ushr 24).toDouble(); val v = pack(a, (argb shr 16 and 255) * a / 255, (argb shr 8 and 255) * a / 255, (argb and 255) * a / 255); return Pixels(w, h, IntArray(w * h) { v }) }
    private inline fun each(p: Pixels, q: Pixels, f: (Int, Int) -> Int) = Pixels(p.width, p.height, IntArray(p.data.size) { f(p.data[it], q.data[it]) })
    private fun mix(s: Int, d: Int, f: (Double, Double, Double, Double) -> Double): Int { val sa = (s ushr 24) / 255.0; val da = (d ushr 24) / 255.0
        fun c(k: Int) = f((s shr k and 255) / 255.0, (d shr k and 255) / 255.0, sa, da) * 255
        return pack(c(24), c(16), c(8), c(0)) }
    fun over(top: Pixels, under: Pixels): Pixels = each(top, under) { s, d -> val a = s ushr 24; if (a == 255 || d == 0) s else if (s == 0) d else { val k = 255 - a; fun c(b: Int) = (s ushr b and 255) + ((d ushr b and 255) * k + 127) / 255
        c(24) shl 24 or (c(16) shl 16) or (c(8) shl 8) or c(0) } }
    fun composite(s: Pixels, d: Pixels, op: FilterOp.Composite): Pixels = when (op.operator) {
        "in" -> each(s, d) { a, b -> mix(a, b) { x, _, _, da -> x * da } }
        "out" -> each(s, d) { a, b -> mix(a, b) { x, _, _, da -> x * (1 - da) } }
        "atop" -> each(s, d) { a, b -> mix(a, b) { x, y, sa, da -> x * da + y * (1 - sa) } }
        "xor" -> each(s, d) { a, b -> mix(a, b) { x, y, sa, da -> x * (1 - da) + y * (1 - sa) } }
        "lighter" -> each(s, d) { a, b -> mix(a, b) { x, y, _, _ -> minOf(1.0, x + y) } }
        "arithmetic" -> each(s, d) { a, b -> mix(a, b) { x, y, _, _ -> (op.k1 * x * y + op.k2 * x + op.k3 * y + op.k4).coerceIn(0.0, 1.0) } }
        else -> over(s, d)
    }

    fun morph(p: Pixels, isDilate: Boolean, rx: Int, ry: Int): Pixels {
        if (rx < 0 || ry < 0 || rx == 0 && ry == 0) return if (rx < 0 || ry < 0) Pixels(p.width, p.height) else p
        fun pass(q: Pixels, r: Int, n: Int, lines: Int, step: Int, next: Int): Pixels {
            if (r == 0) return q
            val o = Pixels(q.width, q.height)
            for (l in 0 until lines) for (i in 0 until n) {
                var v = if (isDilate) 0 else -1
                for (j in i - r..i + r) { val x = if (j in 0 until n) q.data[l * next + j * step] else 0
                    var m = 0; for (s in intArrayOf(0, 8, 16, 24)) { val a = v ushr s and 255; val b = x ushr s and 255; m = m or ((if (isDilate) maxOf(a, b) else minOf(a, b)) shl s) }; v = m }
                o.data[l * next + i * step] = v
            }
            return o
        }
        return pass(pass(p, minOf(rx, p.width), p.width, p.height, 1, p.width), minOf(ry, p.height), p.height, p.width, p.width, 1)
    }
    fun convolve(p: Pixels, f: FilterOp.Convolve): Pixels {
        val o = Pixels(p.width, p.height)
        fun at(x: Int, y: Int): Int {
            if (x in 0 until p.width && y in 0 until p.height) return p.data[y * p.width + x]
            return when (f.edge) { "none" -> 0; "wrap" -> p.data[y.mod(p.height) * p.width + x.mod(p.width)]; else -> p.data[y.coerceIn(0, p.height - 1) * p.width + x.coerceIn(0, p.width - 1)] }
        }
        for (y in 0 until p.height) for (x in 0 until p.width) {
            var a = 0.0; var r = 0.0; var g = 0.0; var b = 0.0
            for (j in 0 until f.rows) for (i in 0 until f.columns) {
                var v = at(x - f.targetX + i, y - f.targetY + j); val k = f.kernel[f.kernel.size - 1 - (j * f.columns + i)]
                if (f.keepsAlpha) { val z = v ushr 24; if (z != 0 && z != 255) { fun c(s: Int) = minOf(255, (v shr s and 255) * 255 / z)
                    v = z shl 24 or (c(16) shl 16) or (c(8) shl 8) or c(0) } }
                a += (v ushr 24) * k; r += (v shr 16 and 255) * k; g += (v shr 8 and 255) * k; b += (v and 255) * k
            }
            val own = at(x, y) ushr 24
            val na = if (f.keepsAlpha) own.toDouble() else (a / f.divisor + f.bias * own).coerceIn(0.0, 255.0)
            fun c(v: Double) = if (f.keepsAlpha) (v / f.divisor + f.bias * 255).coerceIn(0.0, 255.0) * na / 255 else v / f.divisor + f.bias * own
            o.data[y * p.width + x] = pack(na, c(r), c(g), c(b))
        }
        return o
    }
    fun displace(p: Pixels, map: Pixels, f: FilterOp.Displace, scaleX: Double, scaleY: Double): Pixels {
        val o = Pixels(p.width, p.height)
        fun c(v: Int, k: Int): Double { val a = v ushr 24; if (k == 3) return a / 255.0; if (a == 0) return 0.0; return (v shr (16 - 8 * k) and 255) / a.toDouble() }
        for (y in 0 until p.height) for (x in 0 until p.width) { val m = map.data[y * p.width + x]
            val sx = floor(x + 0.5 + scaleX * (c(m, f.x) - 0.5)).toInt(); val sy = floor(y + 0.5 + scaleY * (c(m, f.y) - 0.5)).toInt()
            if (sx in 0 until p.width && sy in 0 until p.height) o.data[y * p.width + x] = p.data[sy * p.width + sx] }
        return o
    }

    /** The noise of `feTurbulence`, by the program in the specification (Filter Effects 1, 9.21). */
    private class Noise(seed0: Double) {
        val lattice = IntArray(514); val gradient = Array(4) { Array(514) { DoubleArray(2) } }
        init {
            var seed = (if (seed0 < 0) ceil(seed0) else floor(seed0)).toLong().let { if (it <= 0) -(it % 2147483646) + 1 else it }.let { if (it > 2147483646) 2147483646 else it }
            fun random(): Long { var r = 16807 * (seed % 127773) - 2836 * (seed / 127773); if (r <= 0) r += 2147483647; seed = r; return r }
            for (k in 0..3) for (i in 0..255) { lattice[i] = i; for (j in 0..1) gradient[k][i][j] = ((random() % 512) - 256) / 256.0; val s = hypot(gradient[k][i][0], gradient[k][i][1]); gradient[k][i][0] /= s; gradient[k][i][1] /= s }
            for (i in 255 downTo 1) { val k = lattice[i]; val j = (random() % 256).toInt(); lattice[i] = lattice[j]; lattice[j] = k }
            for (i in 0..257) { lattice[256 + i] = lattice[i]; for (k in 0..3) for (j in 0..1) gradient[k][256 + i][j] = gradient[k][i][j] }
        }
        fun at(k: Int, x: Double, y: Double, wrapX: Int, wrapY: Int, w: Int, h: Int): Double {
            val t = x + 4096; var bx0 = t.toInt(); var bx1 = bx0 + 1; val rx0 = t - t.toInt(); val rx1 = rx0 - 1
            val u = y + 4096; var by0 = u.toInt(); var by1 = by0 + 1; val ry0 = u - u.toInt(); val ry1 = ry0 - 1
            if (w > 0) { if (bx0 >= wrapX) bx0 -= w; if (bx1 >= wrapX) bx1 -= w; if (by0 >= wrapY) by0 -= h; if (by1 >= wrapY) by1 -= h }
            bx0 = bx0 and 255; bx1 = bx1 and 255; by0 = by0 and 255; by1 = by1 and 255
            val i = lattice[bx0]; val j = lattice[bx1]
            val g = gradient[k]
            val b00 = g[lattice[i + by0]]; val b10 = g[lattice[j + by0]]; val b01 = g[lattice[i + by1]]; val b11 = g[lattice[j + by1]]
            val sx = rx0 * rx0 * (3 - 2 * rx0); val sy = ry0 * ry0 * (3 - 2 * ry0)
            val a = (rx0 * b00[0] + ry0 * b00[1]).let { it + sx * (rx1 * b10[0] + ry0 * b10[1] - it) }
            val b = (rx0 * b01[0] + ry1 * b01[1]).let { it + sx * (rx1 * b11[0] + ry1 * b11[1] - it) }
            return a + sy * (b - a)
        }
    }
    fun turbulence(w: Int, h: Int, f: FilterOp.Turbulence, tile: RoundRect, toSpace: (Double, Double) -> Pair<Double, Double>): Pixels {
        val n = Noise(f.seed); val o = Pixels(w, h)
        var fx = f.x; var fy = f.y; var tw = 0; var th = 0; var wx = 0; var wy = 0
        if (f.stitches) {
            fun fit(v: Double, size: Double): Double { if (v == 0.0 || size <= 0) return v; val lo = floor(size * v) / size; val hi = ceil(size * v) / size; return if (lo != 0.0 && v / lo < hi / v) lo else hi }
            fx = fit(fx, tile.width); fy = fit(fy, tile.height)
            tw = (tile.width * fx + 0.5).toInt(); wx = (tile.left * fx + 4096 + tw).toInt(); th = (tile.height * fy + 0.5).toInt(); wy = (tile.top * fy + 4096 + th).toInt()
        }
        val c = DoubleArray(4)
        for (y in 0 until h) for (x in 0 until w) {
            val (px, py) = toSpace(x + 0.5, y + 0.5)
            for (k in 0..3) {
                var vx = px * fx; var vy = py * fy; var ratio = 1.0; var sum = 0.0; var sw = tw; var sh = th; var ex = wx; var ey = wy
                for (i in 0 until f.octaves) { val v = n.at(k, vx, vy, ex, ey, sw, sh); sum += (if (f.isFractal) v else abs(v)) / ratio; vx *= 2; vy *= 2; ratio *= 2; if (tw > 0) { sw *= 2; ex = 2 * ex - 4096; sh *= 2; ey = 2 * ey - 4096 } }
                c[k] = (if (f.isFractal) (sum + 1) / 2 else sum).coerceIn(0.0, 1.0)
            }
            val a = c[3] * 255; o.data[y * w + x] = pack(a, c[0] * a, c[1] * a, c[2] * a)
        }
        return o
    }
    fun light(p: Pixels, f: FilterOp.Lighting, sx: Double, sy: Double, toSpace: (Double, Double) -> Pair<Double, Double>): Pixels {
        val w = p.width; val h = p.height; val o = Pixels(w, h)
        fun a(x: Int, y: Int) = (p.data[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)] ushr 24) / 255.0
        val v = f.light.v; val lc = doubleArrayOf((f.argb shr 16 and 255).toDouble(), (f.argb shr 8 and 255).toDouble(), (f.argb and 255).toDouble())
        var dx = 0.0; var dy = 0.0; var dz = 0.0
        if (f.light.kind == 0) { val az = v[0] * PI / 180; val el = v[1] * PI / 180; dx = cos(az) * cos(el); dy = sin(az) * cos(el); dz = sin(el) }
        var ax = 0.0; var ay = 0.0; var az = 0.0
        if (f.light.kind == 2) { ax = v[3] - v[0]; ay = v[4] - v[1]; az = v[5] - v[2]; val n = sqrt(ax * ax + ay * ay + az * az); if (n > 0) { ax /= n; ay /= n; az /= n } }
        for (y in 0 until h) for (x in 0 until w) {
            // The slope of the surface that the alpha makes, by the Sobel masks of the specification.
            val l = if (x > 0) 1 else 0; val r = if (x < w - 1) 1 else 0; val t = if (y > 0) 1 else 0; val b = if (y < h - 1) 1 else 0
            fun col(cx: Int) = (if (t == 1) a(cx, y - 1) else 0.0) + 2 * a(cx, y) + (if (b == 1) a(cx, y + 1) else 0.0)
            fun row(cy: Int) = (if (l == 1) a(x - 1, cy) else 0.0) + 2 * a(x, cy) + (if (r == 1) a(x + 1, cy) else 0.0)
            var nx = -f.surface * (col(x + r) - col(x - l)) / ((2.0 + t + b) * maxOf(1, l + r)); var ny = -f.surface * (row(y + b) - row(y - t)) / ((2.0 + l + r) * maxOf(1, t + b))
            nx *= sx; ny *= sy
            val nn = sqrt(nx * nx + ny * ny + 1); nx /= nn; ny /= nn; val nz = 1 / nn
            var power = 1.0
            if (f.light.kind != 0) {
                val (px, py) = toSpace(x + 0.5, y + 0.5)
                dx = v[0] - px; dy = v[1] - py; dz = v[2] - f.surface * a(x, y); val n = sqrt(dx * dx + dy * dy + dz * dz); if (n > 0) { dx /= n; dy /= n; dz /= n }
                if (f.light.kind == 2) { val m = -(dx * ax + dy * ay + dz * az); power = if (m <= 0 || !v[7].isNaN() && m < cos(abs(v[7]) * PI / 180)) 0.0 else m.pow(v[6]) }
            }
            if (f.isDiffuse) { val k = maxOf(0.0, f.constant * (nx * dx + ny * dy + nz * dz)) * power; o.data[y * w + x] = pack(255.0, lc[0] * k, lc[1] * k, lc[2] * k) }
            else { val hx = dx; val hy = dy; val hz = dz + 1; val hn = sqrt(hx * hx + hy * hy + hz * hz); val m = if (hn > 0) maxOf(0.0, (nx * hx + ny * hy + nz * hz) / hn) else 0.0
                val k = f.constant * m.pow(f.exponent) * power; val cr = minOf(255.0, lc[0] * k); val cg = minOf(255.0, lc[1] * k); val cb = minOf(255.0, lc[2] * k); o.data[y * w + x] = pack(maxOf(cr, cg, cb), cr, cg, cb) }
        }
        return o
    }
}
