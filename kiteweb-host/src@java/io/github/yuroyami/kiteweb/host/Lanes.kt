package io.github.yuroyami.kiteweb.host

import kotlinx.coroutines.*
import java.util.concurrent.Executors

internal actual val isIos: Boolean = false
internal actual val isDebug: Boolean = false
internal actual val scriptStack: Int = 6 shl 20
internal actual fun newPageLane(): PageLane {
    val d = Executors.newSingleThreadExecutor { r -> Thread(null, r, "KiteWeb page", 32L shl 20).also { it.isDaemon = true } }.asCoroutineDispatcher()
    return PageLane(d) { d.close() }
}
internal actual fun <T> block(work: suspend () -> T): T = runBlocking { work() }
internal actual val isPageAlone: Boolean = false
