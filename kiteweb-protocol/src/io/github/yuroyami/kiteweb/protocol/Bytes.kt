package io.github.yuroyami.kiteweb.protocol

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** The other half sent bytes that are no message. */
@InternalKiteWebApi
public class ProtocolException(message: String) : RuntimeException(message)

@InternalKiteWebApi
public class ByteWriter(capacity: Int = 256) {
    private var bytes = ByteArray(capacity)
    public var size: Int = 0
        private set

    private fun room(n: Int) { if (size + n > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, size + n)) }
    public fun byte(v: Int) { room(1); bytes[size++] = v.toByte() }
    public fun flag(v: Boolean) { byte(if (v) 1 else 0) }

    /** A whole number. Small ones take one byte. */
    public fun int(v: Int) {
        var n = (v shl 1) xor (v shr 31)
        while (n and 127.inv() != 0) { byte(n and 127 or 128); n = n ushr 7 }
        byte(n)
    }

    public fun long(v: Long) { room(8); for (i in 0..7) bytes[size++] = (v ushr (8 * i)).toByte() }
    public fun float(v: Float) { room(4); val b = v.toRawBits(); for (i in 0..3) bytes[size++] = (b ushr (8 * i)).toByte() }
    public fun double(v: Double) { long(v.toRawBits()) }
    public fun bytes(v: ByteArray) { int(v.size); room(v.size); v.copyInto(bytes, size); size += v.size }

    /** UTF-16 units, because a script can make texts that UTF-8 cannot hold. Plain ones take a byte for each character. */
    public fun text(v: String) {
        val narrow = v.all { it.code < 256 }
        int(if (narrow) v.length else v.length.inv())
        room(if (narrow) v.length else v.length * 2)
        for (c in v) { bytes[size++] = c.code.toByte(); if (!narrow) bytes[size++] = (c.code shr 8).toByte() }
    }

    public fun textOrNull(v: String?) { flag(v != null); if (v != null) text(v) }
    public fun <T> list(v: Collection<T>, write: ByteWriter.(T) -> Unit) { int(v.size); for (x in v) write(x) }
    public fun ints(v: IntArray) { int(v.size); for (x in v) int(x) }
    public fun floats(v: FloatArray) { int(v.size); for (x in v) float(x) }
    public fun pairs(v: List<Pair<String, String>>) { list(v) { text(it.first); text(it.second) } }
    public fun texts(v: List<String>) { list(v) { text(it) } }
    public fun toByteArray(): ByteArray = bytes.copyOf(size)
}

/** Reads what a [ByteWriter] wrote. Each count is checked against what is left, because the bytes can come from a page that was taken over. */
@InternalKiteWebApi
public class ByteReader(private val bytes: ByteArray) {
    private var at = 0
    public val isAtEnd: Boolean get() = at == bytes.size

    private fun need(n: Int) { if (n < 0 || n > bytes.size - at) throw ProtocolException("$n bytes wanted, ${bytes.size - at} left") }
    public fun byte(): Int { need(1); return bytes[at++].toInt() and 255 }
    public fun flag(): Boolean = byte() != 0
    public fun int(): Int {
        var n = 0
        var shift = 0
        while (true) {
            val b = byte()
            n = n or ((b and 127) shl shift)
            if (b < 128) return (n ushr 1) xor -(n and 1)
            shift += 7
            if (shift > 28) throw ProtocolException("a number is too long")
        }
    }

    /** How many items follow, each of at least [size] bytes. */
    public fun count(size: Int = 1): Int = int().also { if (it < 0 || it > (bytes.size - at) / size) throw ProtocolException("$it items do not fit") }
    public fun long(): Long { need(8); var v = 0L; for (i in 0..7) v = v or ((bytes[at++].toLong() and 255) shl (8 * i)); return v }
    public fun float(): Float { need(4); var v = 0; for (i in 0..3) v = v or ((bytes[at++].toInt() and 255) shl (8 * i)); return Float.fromBits(v) }
    public fun double(): Double = Double.fromBits(long())
    public fun bytes(): ByteArray { val n = int(); need(n); return bytes.copyOfRange(at, at + n).also { at += n } }
    public fun text(): String {
        val n = int()
        if (n >= 0) { need(n); return CharArray(n) { (bytes[at++].toInt() and 255).toChar() }.concatToString() }
        val length = n.inv()
        if (length > (bytes.size - at) / 2) throw ProtocolException("a text is too long")
        return CharArray(length) { ((bytes[at++].toInt() and 255) or ((bytes[at++].toInt() and 255) shl 8)).toChar() }.concatToString()
    }

    public fun textOrNull(): String? = if (flag()) text() else null
    public fun <T> list(read: ByteReader.() -> T): List<T> { val n = count(); return List(n) { read() } }
    public fun ints(): IntArray = IntArray(count()) { int() }
    public fun floats(): FloatArray = FloatArray(count(4)) { float() }
    public fun pairs(): List<Pair<String, String>> = list { text() to text() }
    public fun texts(): List<String> = list { text() }
}
