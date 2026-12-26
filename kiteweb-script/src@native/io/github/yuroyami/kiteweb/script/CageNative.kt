@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.yuroyami.kiteweb.script

import io.github.yuroyami.kiteweb.script.native.*
import kotlin.concurrent.Volatile
import kotlinx.cinterop.*

internal actual val cagesCanBeStopped: Boolean get() = true

internal actual class CageBlock actual constructor(private val size: Int, pages: Int, private val host: CageHost) {
    private val self = StableRef.create(host)

    @Volatile
    private var cage = kiteweb_cage_new(size.toUInt(), pages.toUInt(), staticCFunction { user, kind, a, b, c, d ->
        user!!.asStableRef<CageHost>().get().host(kind, a, b, c, d)
    }, self.asCPointer())
    private val memory: CPointer<ByteVar>

    init {
        if (cage == null) {
            self.dispose()
            throw OutOfMemoryError("no room for a script engine")
        }
        memory = kiteweb_cage_memory(cage)!!.reinterpret()
    }

    private fun open() = checkNotNull(cage) { "the cage is closed" }

    actual fun call(number: Int, a: Int, b: Int, c: Int, d: Int, stack: Int): Int =
        kiteweb_cage_call(open(), number, a.toUInt(), b.toUInt(), c.toUInt(), d.toUInt(), stack.toUInt()).toInt()

    actual val dead: Int get() = kiteweb_cage_dead(open())
    actual fun stop() { cage?.let { kiteweb_cage_stop(it) } }
    actual fun free() {
        val old = cage ?: return
        cage = null
        kiteweb_cage_free(old)
        self.dispose()
    }

    private fun at(at: Int, bytes: Long): CPointer<ByteVar> {
        if (cage == null || at < 0 || bytes < 0 || at + bytes > size) throw CageFault("$bytes bytes at $at")
        return (memory + at)!!
    }

    actual fun getInt(at: Int): Int { val p = at(at, 4); if (at and 3 != 0) throw CageFault("odd address"); return p.reinterpret<IntVar>()[0] }
    actual fun putInt(at: Int, value: Int) { val p = at(at, 4); if (at and 3 != 0) throw CageFault("odd address"); p.reinterpret<IntVar>()[0] = value }
    actual fun getDouble(at: Int): Double { val p = at(at, 8); if (at and 7 != 0) throw CageFault("odd address"); return p.reinterpret<DoubleVar>()[0] }
    actual fun putDouble(at: Int, value: Double) { val p = at(at, 8); if (at and 7 != 0) throw CageFault("odd address"); p.reinterpret<DoubleVar>()[0] = value }
    actual fun getBytes(at: Int, count: Int): ByteArray = at(at, count.toLong()).readBytes(count)

    actual fun putBytes(at: Int, bytes: ByteArray) {
        val to = at(at, bytes.size.toLong())
        for (i in bytes.indices) to[i] = bytes[i]
    }

    actual fun getLatin1(at: Int, count: Int): String {
        val from = at(at, count.toLong())
        return CharArray(count) { (from[it].toInt() and 255).toChar() }.concatToString()
    }

    actual fun getUtf16(at: Int, count: Int): String {
        val from = at(at, count * 2L)
        if (at and 1 != 0) throw CageFault("odd address")
        val units = from.reinterpret<UShortVar>()
        return CharArray(count) { units[it].toInt().toChar() }.concatToString()
    }

    actual fun putLatin1(at: Int, text: String) {
        val to = at(at, text.length.toLong())
        for (i in text.indices) to[i] = text[i].code.toByte()
    }

    actual fun putUtf16(at: Int, text: String) {
        val to = at(at, text.length * 2L)
        if (at and 1 != 0) throw CageFault("odd address")
        val units = to.reinterpret<UShortVar>()
        for (i in text.indices) units[i] = text[i].code.toUShort()
    }
}
