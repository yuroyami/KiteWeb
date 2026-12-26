package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.script.ScriptError

/** The hashes of `crypto.subtle.digest` (FIPS 180-4). */
@OptIn(InternalKiteWebApi::class)
internal fun digest(name: String, data: ByteArray): ByteArray = when (name.uppercase()) {
    "SHA-1" -> sha1(data)
    "SHA-256" -> sha256(data)
    "SHA-384" -> sha512(data, SHA384).copyOf(48)
    "SHA-512" -> sha512(data, SHA512)
    else -> throw ScriptError("NotSupportedError", "Algorithm: Unrecognized name")
}

private val PRIMES = generateSequence(2) { p -> generateSequence(p + 1) { it + 1 }.first { n -> (2..n / 2).none { n % it == 0 } } }.take(80).toList()

/** The first 64 bits behind the point of the root of a prime, found with whole numbers only. */
private fun root(p: Int, cube: Boolean): Long {
    // x is the root times 2^64. It is built bit by bit, and a product of limbs of 16 bits decides each one.
    var x = LongArray(5)
    fun times(a: LongArray, b: LongArray): LongArray {
        val r = LongArray(a.size + b.size)
        for (i in a.indices) { var c = 0L; for (j in b.indices) { val t = r[i + j] + a[i] * b[j] + c; r[i + j] = t and 0xffff; c = t ushr 16 }; r[i + b.size] += c }
        return r
    }
    for (bit in 68 downTo 0) {
        val y = x.copyOf()
        y[bit / 16] = y[bit / 16] or (1L shl (bit % 16))
        val r = if (cube) times(times(y, y), y) else times(y, y)
        val whole = if (cube) 12 else 8
        var top = 0L
        for (i in r.size - 1 downTo whole) top = (top shl 16) or r[i]
        if (top < p) x = y
    }
    return (x[3] shl 48) or (x[2] shl 32) or (x[1] shl 16) or x[0]
}

private val K = LongArray(80) { root(PRIMES[it], true) }
private val SHA512 = LongArray(8) { root(PRIMES[it], false) }
private val SHA384 = LongArray(8) { root(PRIMES[it + 8], false) }

private fun padded(data: ByteArray, block: Int, lengthBytes: Int): ByteArray {
    val out = ByteArray((data.size + 1 + lengthBytes + block - 1) / block * block)
    data.copyInto(out)
    out[data.size] = 0x80.toByte()
    val bits = data.size * 8L
    for (i in 0..7) out[out.size - 1 - i] = (bits ushr (8 * i)).toByte()
    return out
}

private fun ByteArray.int(i: Int) = (this[i].toInt() and 255 shl 24) or (this[i + 1].toInt() and 255 shl 16) or (this[i + 2].toInt() and 255 shl 8) or (this[i + 3].toInt() and 255)

private fun sha1(data: ByteArray): ByteArray {
    val m = padded(data, 64, 8)
    val h = intArrayOf(0x67452301, 0xEFCDAB89.toInt(), 0x98BADCFE.toInt(), 0x10325476, 0xC3D2E1F0.toInt())
    val w = IntArray(80)
    for (at in m.indices step 64) {
        for (i in 0..15) w[i] = m.int(at + i * 4)
        for (i in 16..79) w[i] = (w[i - 3] xor w[i - 8] xor w[i - 14] xor w[i - 16]).rotateLeft(1)
        var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]; var e = h[4]
        for (i in 0..79) {
            val f = when (i / 20) { 0 -> (b and c or (b.inv() and d)) + 0x5A827999; 1 -> (b xor c xor d) + 0x6ED9EBA1; 2 -> (b and c or (b and d) or (c and d)) + 0x8F1BBCDC.toInt(); else -> (b xor c xor d) + 0xCA62C1D6.toInt() }
            val t = a.rotateLeft(5) + f + e + w[i]
            e = d; d = c; c = b.rotateLeft(30); b = a; a = t
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e
    }
    return ByteArray(20) { (h[it / 4] ushr (24 - it % 4 * 8)).toByte() }
}

private fun sha256(data: ByteArray): ByteArray {
    val m = padded(data, 64, 8)
    val h = IntArray(8) { (SHA512[it] ushr 32).toInt() }
    val w = IntArray(64)
    for (at in m.indices step 64) {
        for (i in 0..15) w[i] = m.int(at + i * 4)
        for (i in 16..63) {
            val a = w[i - 15]; val b = w[i - 2]
            w[i] = w[i - 16] + (a.rotateRight(7) xor a.rotateRight(18) xor (a ushr 3)) + w[i - 7] + (b.rotateRight(17) xor b.rotateRight(19) xor (b ushr 10))
        }
        val s = h.copyOf()
        for (i in 0..63) {
            val e = s[4]; val a = s[0]
            val t = s[7] + (e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)) + (e and s[5] xor (e.inv() and s[6])) + (K[i] ushr 32).toInt() + w[i]
            val u = (a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)) + (a and s[1] xor (a and s[2]) xor (s[1] and s[2]))
            s[7] = s[6]; s[6] = s[5]; s[5] = e; s[4] = s[3] + t; s[3] = s[2]; s[2] = s[1]; s[1] = a; s[0] = t + u
        }
        for (i in 0..7) h[i] += s[i]
    }
    return ByteArray(32) { (h[it / 4] ushr (24 - it % 4 * 8)).toByte() }
}

private fun sha512(data: ByteArray, start: LongArray): ByteArray {
    val m = padded(data, 128, 16)
    val h = start.copyOf()
    val w = LongArray(80)
    for (at in m.indices step 128) {
        for (i in 0..15) w[i] = (m.int(at + i * 8).toLong() shl 32) or (m.int(at + i * 8 + 4).toLong() and 0xffffffffL)
        for (i in 16..79) {
            val a = w[i - 15]; val b = w[i - 2]
            w[i] = w[i - 16] + (a.rotateRight(1) xor a.rotateRight(8) xor (a ushr 7)) + w[i - 7] + (b.rotateRight(19) xor b.rotateRight(61) xor (b ushr 6))
        }
        val s = h.copyOf()
        for (i in 0..79) {
            val e = s[4]; val a = s[0]
            val t = s[7] + (e.rotateRight(14) xor e.rotateRight(18) xor e.rotateRight(41)) + (e and s[5] xor (e.inv() and s[6])) + K[i] + w[i]
            val u = (a.rotateRight(28) xor a.rotateRight(34) xor a.rotateRight(39)) + (a and s[1] xor (a and s[2]) xor (s[1] and s[2]))
            s[7] = s[6]; s[6] = s[5]; s[5] = e; s[4] = s[3] + t; s[3] = s[2]; s[2] = s[1]; s[1] = a; s[0] = t + u
        }
        for (i in 0..7) h[i] += s[i]
    }
    return ByteArray(64) { (h[it / 8] ushr (56 - it % 8 * 8)).toByte() }
}
