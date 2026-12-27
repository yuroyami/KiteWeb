package io.github.yuroyami.kiteweb.host

import kotlinx.serialization.json.*

/**
 * Data that ships with KiteWeb and can be newer than it: the number of Chrome in the name for sites, words and styles for
 * single sites, and the brake, which switches a feature or all foreign scripts off for versions with a known hole.
 *
 * A file can only switch off, and an older file never replaces a newer one.
 */
internal class Rules private constructor(val number: Int, val chrome: Int, private val brakes: List<Brake>, private val sites: Map<String, Site>) {
    private class Brake(val feature: String, val below: List<Int>)
    class Site(val words: String?, val css: String?, val off: Set<String>)

    fun isOff(feature: String, version: String): Boolean { val v = parts(version); return brakes.any { it.feature == feature && compare(v, it.below) < 0 } }
    fun site(host: String): Site? { var h = host; while (true) { sites[h]?.let { return it }; val i = h.indexOf('.'); if (i < 0) return null; h = h.substring(i + 1) } }

    companion object {
        const val SHIPPED: String = """{"number":1,"chrome":158,"off":[],"sites":{}}"""
        val shipped: Rules by lazy { parse(SHIPPED)!! }

        private fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        private fun compare(a: List<Int>, b: List<Int>): Int { for (i in 0 until maxOf(a.size, b.size)) { val d = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 }); if (d != 0) return d }; return 0 }

        fun parse(text: String): Rules? = try {
            val o = Json.parseToJsonElement(text).jsonObject
            fun JsonElement?.words() = (this as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
            Rules(o.getValue("number").jsonPrimitive.int, o.getValue("chrome").jsonPrimitive.int,
                (o["off"] as? JsonArray)?.map { b -> b.jsonObject.let { Brake(it.getValue("feature").jsonPrimitive.content, parts(it.getValue("below").jsonPrimitive.content)) } } ?: emptyList(),
                (o["sites"] as? JsonObject)?.mapValues { (_, v) -> v.jsonObject.let { s -> Site((s["words"] as? JsonPrimitive)?.contentOrNull, (s["css"] as? JsonPrimitive)?.contentOrNull, s["off"].words().toSet()) } } ?: emptyMap())
        } catch (e: IllegalArgumentException) { null } catch (e: NoSuchElementException) { null }

        /** Reads a file that came from the network: a line with the signature of the rest in hexadecimal digits, then the rules. */
        fun signed(file: ByteArray, key: ByteArray): Rules? {
            val end = file.indexOf('\n'.code.toByte()); if (end != 128) return null
            val sign = hex(file.copyOf(128).decodeToString()) ?: return null
            val body = file.copyOfRange(129, file.size)
            return if (Ed25519.isSigned(body, sign, key)) parse(body.decodeToString()) else null
        }
        fun hex(t: String): ByteArray? { if (t.length % 2 != 0) return null; return ByteArray(t.length / 2) { i -> (t.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null).toByte() } }
    }
}

/** Checks Ed25519 signatures (RFC 8032). It holds no secret, so it need not run in constant time. */
internal object Ed25519 {
    // Numbers modulo 2^255 - 19 in sixteen parts of 16 bits.
    private fun gf(vararg v: Long) = LongArray(16).also { v.copyInto(it) }
    private val D = words(0x78a3, 0x1359, 0x4dca, 0x75eb, 0xd8ab, 0x4141, 0x0a4d, 0x0070, 0xe898, 0x7779, 0x4079, 0x8cc7, 0xfe73, 0x2b6f, 0x6cee, 0x5203)
    private val D2 = words(0xf159, 0x26b2, 0x9b94, 0xebd6, 0xb156, 0x8283, 0x149a, 0x00e0, 0xd130, 0xeef3, 0x80f2, 0x198e, 0xfce7, 0x56df, 0xd9dc, 0x2406)
    private val X = words(0xd51a, 0x8f25, 0x2d60, 0xc956, 0xa7b2, 0x9525, 0xc760, 0x692c, 0xdc5c, 0xfdd6, 0xe231, 0xc0a4, 0x53fe, 0xcd6e, 0x36d3, 0x2169)
    private val Y = words(0x6658, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666)
    private val I = words(0xa0b0, 0x4a0e, 0x1b27, 0xc4ee, 0xe478, 0xad2f, 0x1806, 0x2f43, 0xd7a7, 0x3dfb, 0x0099, 0x2b4d, 0xdf0b, 0x4fc1, 0x2480, 0x2b83)
    private fun words(vararg v: Int) = LongArray(16) { v[it].toLong() }

    private fun carry(o: LongArray) { for (i in 0..15) { o[i] += 65536L; val c = o[i] shr 16; o[if (i < 15) i + 1 else 0] += if (i < 15) c - 1 else 38 * (c - 1); o[i] -= c shl 16 } }
    private fun add(a: LongArray, b: LongArray) = LongArray(16) { a[it] + b[it] }
    private fun sub(a: LongArray, b: LongArray) = LongArray(16) { a[it] - b[it] }
    private fun mul(a: LongArray, b: LongArray): LongArray {
        val t = LongArray(31); for (i in 0..15) for (j in 0..15) t[i + j] += a[i] * b[j]
        for (i in 0..14) t[i] += 38 * t[i + 16]
        val o = t.copyOf(16); carry(o); carry(o); return o
    }
    private fun power(a: LongArray, from: Int, skip: Int, also: Int): LongArray { var c = a.copyOf(); for (i in from downTo 0) { c = mul(c, c); if (i != skip && i != also) c = mul(c, a) }; return c }
    private fun invert(a: LongArray) = power(a, 253, 2, 4)
    private fun root(a: LongArray) = power(a, 250, 1, -1)
    private fun pack(n: LongArray): ByteArray {
        var t = n.copyOf(); carry(t); carry(t); carry(t)
        repeat(2) {
            val m = LongArray(16); m[0] = t[0] - 0xffed
            for (i in 1..14) { m[i] = t[i] - 0xffff - ((m[i - 1] shr 16) and 1); m[i - 1] = m[i - 1] and 0xffff }
            m[15] = t[15] - 0x7fff - ((m[14] shr 16) and 1); val b = (m[15] shr 16) and 1; m[14] = m[14] and 0xffff
            if (b == 0L) t = m
        }
        return ByteArray(32) { (t[it / 2] shr (8 * (it and 1))).toByte() }
    }
    private fun unpack(n: ByteArray) = LongArray(16) { (n[2 * it].toLong() and 255) + ((n[2 * it + 1].toLong() and 255) shl 8) }.also { it[15] = it[15] and 0x7fff }
    private fun isOdd(a: LongArray) = pack(a)[0].toInt() and 1

    private fun plus(p: Array<LongArray>, q: Array<LongArray>): Array<LongArray> {
        val a = mul(sub(p[1], p[0]), sub(q[1], q[0])); val b = mul(add(p[0], p[1]), add(q[0], q[1])); val c = mul(mul(p[3], q[3]), D2); val d = mul(p[2], q[2]).let { add(it, it) }
        val e = sub(b, a); val f = sub(d, c); val g = add(d, c); val h = add(b, a)
        return arrayOf(mul(e, f), mul(h, g), mul(g, f), mul(e, h))
    }
    private fun times(p0: Array<LongArray>, s: ByteArray): Array<LongArray> {
        var r = arrayOf(gf(), gf(1), gf(1), gf()); val p = p0
        for (i in 255 downTo 0) { r = plus(r, r); if ((s[i / 8].toInt() shr (i and 7)) and 1 == 1) r = plus(r, p) }
        return r
    }
    private fun negated(key: ByteArray): Array<LongArray>? {
        val y = unpack(key); val y2 = mul(y, y); val num = sub(y2, gf(1)); val den = add(gf(1), mul(y2, D))
        val d2 = mul(den, den); val d4 = mul(d2, d2); val d6 = mul(d4, d2)
        var t = mul(mul(d6, num), den); t = root(t); t = mul(mul(mul(t, num), den), den); var x = mul(t, den)
        if (!pack(mul(mul(x, x), den)).contentEquals(pack(num))) x = mul(x, I)
        if (!pack(mul(mul(x, x), den)).contentEquals(pack(num))) return null
        if (isOdd(x) == (key[31].toInt() and 255) shr 7) x = sub(gf(), x)
        return arrayOf(x, y, gf(1), mul(x, y))
    }
    private val L = longArrayOf(0xed, 0xd3, 0xf5, 0x5c, 0x1a, 0x63, 0x12, 0x58, 0xd6, 0x9c, 0xf7, 0xa2, 0xde, 0xf9, 0xde, 0x14, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x10)
    private fun reduce(h: ByteArray): ByteArray {
        val x = LongArray(64) { h[it].toLong() and 255 }
        for (i in 63 downTo 32) { var c = 0L; var j = i - 32; while (j < i - 12) { x[j] += c - 16 * x[i] * L[j - (i - 32)]; c = (x[j] + 128) shr 8; x[j] -= c shl 8; j++ }; x[j] += c; x[i] = 0 }
        var c = 0L
        for (j in 0..31) { x[j] += c - (x[31] shr 4) * L[j]; c = x[j] shr 8; x[j] = x[j] and 255 }
        for (j in 0..31) x[j] -= c * L[j]
        for (i in 0..31) { x[i + 1] += x[i] shr 8 }
        return ByteArray(32) { x[it].toByte() }
    }
    fun isSigned(message: ByteArray, sign: ByteArray, key: ByteArray): Boolean {
        if (sign.size != 64 || key.size != 32) return false
        // The second half has to be smaller than the order of the group.
        for (i in 31 downTo 0) { val v = sign[32 + i].toLong() and 255; if (v < L[i]) break; if (v > L[i] || i == 0) return false }
        val q = negated(key) ?: return false
        val h = reduce(Sha512.of(sign.copyOf(32) + key + message))
        val base = arrayOf(X, Y, gf(1), mul(X, Y))
        val r = plus(times(q, h), times(base, sign.copyOfRange(32, 64)))
        val z = invert(r[2]); val x = mul(r[0], z); val y = pack(mul(r[1], z)); y[31] = (y[31].toInt() xor (isOdd(x) shl 7)).toByte()
        return y.contentEquals(sign.copyOf(32))
    }
}

internal object Sha512 {
    // The first 64 bits behind the point of the cube roots and square roots of the first primes.
    private val primes = generateSequence(2) { p -> var n = p + 1; while ((2 until n).any { n % it == 0 }) n++; n }.take(80).toList()
    private val K = LongArray(80) { root(primes[it], 3) }
    private val H = LongArray(8) { root(primes[it], 2) }
    /** The part behind the point of the root of [n], with 64 bits, found bit by bit with whole numbers of 16 bits. */
    private fun root(n: Int, degree: Int): Long {
        var whole = 1; while (power(whole + 1, degree) <= n) whole++
        // x = whole * 2^64 + part. A bit stays when x^degree <= n * 2^(64 * degree).
        var part = 0L
        val goal = IntArray(4 * degree + 2).also { it[4 * degree] = n }
        for (b in 63 downTo 0) {
            val t = part or (1L shl b)
            val x = IntArray(5) { if (it < 4) (t ushr (16 * it)).toInt() and 0xFFFF else whole }
            var p = x; repeat(degree - 1) { p = times(p, x) }
            if (compare(p, goal) <= 0) part = t
        }
        return part
    }
    private fun power(a: Int, n: Int): Int { var r = 1; repeat(n) { r *= a }; return r }
    private fun times(a: IntArray, b: IntArray): IntArray { val o = IntArray(a.size + b.size); for (i in a.indices) { var c = 0L; for (j in b.indices) { val v = a[i].toLong() * b[j] + o[i + j] + c; o[i + j] = (v and 0xFFFF).toInt(); c = v shr 16 }; o[i + b.size] = c.toInt() }; return o }
    private fun compare(a: IntArray, b: IntArray): Int { for (i in maxOf(a.size, b.size) - 1 downTo 0) { val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }; if (x != y) return x.compareTo(y) }; return 0 }

    fun of(m: ByteArray): ByteArray {
        val h = H.copyOf(); val size = (m.size + 17 + 127) / 128 * 128; val d = m.copyOf(size); d[m.size] = 0x80.toByte()
        val bits = m.size.toLong() * 8; for (i in 0..7) d[size - 1 - i] = (bits ushr (8 * i)).toByte()
        val w = LongArray(80)
        for (at in 0 until size step 128) {
            for (i in 0..15) { var v = 0L; for (k in 0..7) v = v shl 8 or (d[at + i * 8 + k].toLong() and 255); w[i] = v }
            for (i in 16..79) { val a = w[i - 15]; val b = w[i - 2]; w[i] = w[i - 16] + (a.rotateRight(1) xor a.rotateRight(8) xor (a ushr 7)) + w[i - 7] + (b.rotateRight(19) xor b.rotateRight(61) xor (b ushr 6)) }
            val s = h.copyOf()
            for (i in 0..79) {
                val t1 = s[7] + (s[4].rotateRight(14) xor s[4].rotateRight(18) xor s[4].rotateRight(41)) + ((s[4] and s[5]) xor (s[4].inv() and s[6])) + K[i] + w[i]
                val t2 = (s[0].rotateRight(28) xor s[0].rotateRight(34) xor s[0].rotateRight(39)) + ((s[0] and s[1]) xor (s[0] and s[2]) xor (s[1] and s[2]))
                for (j in 7 downTo 1) s[j] = s[j - 1]; s[4] += t1; s[0] = t1 + t2
            }
            for (i in 0..7) h[i] += s[i]
        }
        return ByteArray(64) { (h[it / 8] ushr (56 - 8 * (it % 8))).toByte() }
    }
}
