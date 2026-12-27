package io.github.yuroyami.kiteweb.host

import kotlinx.coroutines.CoroutineDispatcher

/** The words for the system in the name for sites. They are the frozen ones of Chrome. */
internal expect val systemWords: String
internal expect val isPhone: Boolean
internal expect val isIos: Boolean
/** Whether the app was built to find mistakes, where the platform knows that. */
internal expect val isDebug: Boolean
/** How much of the stack of a page thread scripts can use, in bytes. */
internal expect val scriptStack: Int

/** A thread of its own for the pages, where the platform has threads. */
internal class PageLane(val dispatcher: CoroutineDispatcher, val close: () -> Unit)
internal expect fun newPageLane(): PageLane

/** Waits for [work] on the page thread. Where a thread cannot wait, only work that is done at once has a result. */
internal expect fun <T> block(work: suspend () -> T): T
