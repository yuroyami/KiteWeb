package io.github.yuroyami.kiteweb.script

/** What the engine in a cage may call. There is nothing else. */
internal fun interface CageHost {
    fun host(kind: Int, a: Int, b: Int, c: Int, d: Int): Int
}

/** The cage wrote an address or a size that cannot be true. */
internal class CageFault(message: String) : RuntimeException(message)

/**
 * One block of memory with the script engine in it.
 *
 * Every address is an offset into the block, and each platform checks it against the size of the block.
 * What is read here is input from a stranger. Nothing keeps an address or a length beyond the call.
 */
internal expect class CageBlock(size: Int, pages: Int, host: CageHost) {
    /** Runs the export with this number in native/exports.txt. */
    fun call(number: Int, a: Int, b: Int, c: Int, d: Int, stack: Int): Int

    /** Why the cage died, or 0. */
    val dead: Int

    /** Ends what runs in the cage. Any thread may call it. */
    fun stop()
    fun free()

    fun getInt(at: Int): Int
    fun putInt(at: Int, value: Int)
    fun getDouble(at: Int): Double
    fun putDouble(at: Int, value: Double)
    fun getBytes(at: Int, count: Int): ByteArray
    fun putBytes(at: Int, bytes: ByteArray)

    /** A text of [count] characters, with one byte each. */
    fun getLatin1(at: Int, count: Int): String

    /** A text of [count] characters, with two bytes each. */
    fun getUtf16(at: Int, count: Int): String
    fun putLatin1(at: Int, text: String)
    fun putUtf16(at: Int, text: String)
}

/** Whether a thread can end a cage from outside. In a browser there is one thread, and only the engine's own check ends a script. */
internal expect val cagesCanBeStopped: Boolean

/** The exports of the engine, in the order of native/exports.txt. */
internal object Export {
    const val INITIALIZE = 0
    const val IO = 1
    const val TRANSFER = 2
    const val ALLOC = 3
    const val FREE = 4
    const val START = 5
    const val TABLE = 6
    const val REALM = 7
    const val REALM_END = 8
    const val EVAL = 9
    const val MODULE_RUN = 10
    const val MODULE_NAMESPACE = 11
    const val MODULE_META = 12
    const val CALL = 13
    const val GET = 14
    const val SET = 15
    const val TEXT = 16
    const val HANDLE = 17
    const val DROP = 18
    const val KEEP = 19
    const val TOOLS = 20
    const val PROTO = 21
    const val JOBS = 22
    const val GC = 23
    const val USED = 24
    const val TREE_JOIN = 25
    const val TREE_SPLIT = 26
    const val PIN = 27
    const val HAS_WRAPPER = 28
    const val CHAIN = 29
    const val GLOBAL = 30
    const val COUNT = 31
}
