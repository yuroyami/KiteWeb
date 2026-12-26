package io.github.yuroyami.kiteweb.script

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The functions of cage_jni.c. */
internal object CageNative {
    init {
        load()
    }

    @JvmStatic external fun create(size: Int, pages: Int, target: Any): Long
    @JvmStatic external fun free(handle: Long)
    @JvmStatic external fun memory(handle: Long, size: Long): ByteBuffer
    @JvmStatic external fun call(handle: Long, number: Int, a: Int, b: Int, c: Int, d: Int, stack: Int): Int
    @JvmStatic external fun dead(handle: Long): Int
    @JvmStatic external fun stop(handle: Long)

    private fun load() {
        if (System.getProperty("java.vm.vendor").orEmpty().contains("Android")) {
            System.loadLibrary("kiteweb")
            return
        }
        val name = System.getProperty("os.name").lowercase()
        val os = if ("mac" in name) "macos" else if ("win" in name) "windows" else "linux"
        val cpu = if (System.getProperty("os.arch") in listOf("aarch64", "arm64")) "arm64" else "x64"
        val file = when (os) { "macos" -> "libkiteweb.dylib"; "windows" -> "kiteweb.dll"; else -> "libkiteweb.so" }
        val bytes = CageNative::class.java.getResourceAsStream("/kiteweb/$os-$cpu/$file")?.use { it.readBytes() }
            ?: throw UnsatisfiedLinkError("KiteWeb has no script engine for $os-$cpu")
        val copy = File.createTempFile("kiteweb", file)
        copy.writeBytes(bytes)
        try {
            @Suppress("UnsafeDynamicallyLoadedCode")
            System.load(copy.absolutePath)
        } finally {
            // Windows keeps the file while it is loaded.
            if (!copy.delete()) copy.deleteOnExit()
        }
    }
}

internal actual val cagesCanBeStopped: Boolean get() = true

internal actual class CageBlock actual constructor(private val size: Int, pages: Int, private val host: CageHost) {
    private var handle = CageNative.create(size, pages, this)
    private val memory: ByteBuffer
    private val chars: java.nio.CharBuffer

    init {
        if (handle == 0L) throw OutOfMemoryError("no room for a script engine")
        memory = CageNative.memory(handle, size.toLong()).order(ByteOrder.LITTLE_ENDIAN)
        chars = memory.asCharBuffer()
    }

    /** cage_jni.c calls this. */
    @Suppress("unused")
    fun host(kind: Int, a: Int, b: Int, c: Int, d: Int): Int = host.host(kind, a, b, c, d)

    private fun open(): Long = handle.also { check(it != 0L) { "the cage is closed" } }

    actual fun call(number: Int, a: Int, b: Int, c: Int, d: Int, stack: Int): Int = CageNative.call(open(), number, a, b, c, d, stack)
    actual val dead: Int get() = CageNative.dead(open())
    actual fun stop() = synchronized(this) { if (handle != 0L) CageNative.stop(handle) }
    actual fun free() = synchronized(this) {
        if (handle != 0L) CageNative.free(handle)
        handle = 0
    }

    private fun check(at: Int, bytes: Long) {
        if (handle == 0L || at < 0 || bytes < 0 || at + bytes > size) throw CageFault("$bytes bytes at $at")
    }

    actual fun getInt(at: Int): Int { check(at, 4); return memory.getInt(at) }
    actual fun putInt(at: Int, value: Int) { check(at, 4); memory.putInt(at, value) }
    actual fun getDouble(at: Int): Double { check(at, 8); return memory.getDouble(at) }
    actual fun putDouble(at: Int, value: Double) { check(at, 8); memory.putDouble(at, value) }

    actual fun getBytes(at: Int, count: Int): ByteArray {
        check(at, count.toLong())
        val out = ByteArray(count)
        (memory.duplicate().position(at) as ByteBuffer).get(out)
        return out
    }

    actual fun putBytes(at: Int, bytes: ByteArray) {
        check(at, bytes.size.toLong())
        (memory.duplicate().position(at) as ByteBuffer).put(bytes)
    }

    actual fun getLatin1(at: Int, count: Int): String = String(getBytes(at, count), Charsets.ISO_8859_1)

    actual fun getUtf16(at: Int, count: Int): String {
        check(at, count * 2L)
        if (at and 1 != 0) throw CageFault("odd address")
        val out = CharArray(count)
        (chars.duplicate().position(at shr 1) as java.nio.CharBuffer).get(out)
        return String(out)
    }

    actual fun putLatin1(at: Int, text: String) = putBytes(at, text.toByteArray(Charsets.ISO_8859_1))

    actual fun putUtf16(at: Int, text: String) {
        check(at, text.length * 2L)
        if (at and 1 != 0) throw CageFault("odd address")
        (chars.duplicate().position(at shr 1) as java.nio.CharBuffer).put(text)
    }
}
