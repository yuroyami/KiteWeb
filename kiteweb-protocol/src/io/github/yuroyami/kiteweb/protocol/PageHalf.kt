package io.github.yuroyami.kiteweb.protocol

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** The half that holds one page, as the host half sees it. One thread uses it, apart from [stopScripts]. */
@InternalKiteWebApi
public interface PageHalf {
    public fun receive(message: ToPage)
    /** Works for about [budget] milliseconds. True when more is due at once. */
    public fun run(budget: Double): Boolean
    /** Ends the scripts of the page for good. Any thread can call it, also while a script runs. */
    public fun stopScripts()
    public fun close()
}

/** What a page half has to know before it starts. */
@InternalKiteWebApi
public class PageSettings(
    public val userAgent: String, public val languages: List<String>, public val runsScripts: Boolean,
    /** The block of memory of the script engine, a power of two, and how much of the stack it can use, in bytes. */
    public val scriptMemory: Int, public val scriptStack: Int,
    public val memory: Long,
)

/** Makes page halves. */
@InternalKiteWebApi
public fun interface PageHalfMaker {
    /** [clock] tells milliseconds that only go up. */
    public fun make(host: PageHost, clock: () -> Double, settings: PageSettings): PageHalf
}
