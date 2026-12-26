package io.github.yuroyami.kiteweb.base

/** A page asked for more memory than it may take. */
public class KiteMemoryLimitException(message: String) : RuntimeException(message)

/**
 * Counts the bytes that a page keeps outside its script engine. A page needs no bug to fill the memory of an app, so
 * each byte is charged before it is taken, and a page over its [limit] gets an error.
 */
@InternalKiteWebApi
public class MemoryAccount(public val limit: Long, private val parent: MemoryAccount? = null) {
    /** How many bytes are taken now. */
    public var used: Long = 0
        private set

    /** Takes [bytes], or gives them back when negative. Throws [KiteMemoryLimitException] over the limit. */
    public fun charge(bytes: Long) {
        val next = used + bytes
        if (bytes > 0 && next > limit) throw KiteMemoryLimitException("the page asks for $next bytes and may have $limit")
        parent?.charge(bytes)
        used = maxOf(0, next)
    }

    /** Gives everything back, when the page closes. */
    public fun close() {
        parent?.charge(-used)
        used = 0
    }
}
