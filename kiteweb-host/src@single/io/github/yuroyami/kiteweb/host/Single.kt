package io.github.yuroyami.kiteweb.host

import kotlinx.coroutines.*
import kotlin.coroutines.*

internal actual val systemWords: String = "Linux; Android 10; K"
internal actual val isPhone: Boolean = true
internal actual val isIos: Boolean = false
internal actual val isDebug: Boolean = false
internal actual val scriptStack: Int = 512 shl 10
internal actual fun newPageLane(): PageLane = PageLane(Dispatchers.Default) {}
internal actual fun <T> block(work: suspend () -> T): T {
    var result: Result<T>? = null
    work.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
    return (result ?: throw IllegalStateException("A page in a browser cannot wait.")).getOrThrow()
}
internal actual val isPageAlone: Boolean = true
