package io.github.yuroyami.kiteweb.host

import kotlinx.coroutines.*
import kotlin.experimental.ExperimentalNativeApi

@OptIn(ExperimentalNativeApi::class)
private val os = Platform.osFamily
@OptIn(ExperimentalNativeApi::class)
internal actual val isPhone: Boolean = os == OsFamily.IOS || os == OsFamily.ANDROID || os == OsFamily.WATCHOS
@OptIn(ExperimentalNativeApi::class)
internal actual val systemWords: String = when (os) {
    OsFamily.IOS, OsFamily.WATCHOS, OsFamily.TVOS -> "iPhone; CPU iPhone OS 18_7 like Mac OS X"
    OsFamily.MACOSX -> "Macintosh; Intel Mac OS X 10_15_7"
    OsFamily.WINDOWS -> "Windows NT 10.0; Win64; x64"
    OsFamily.ANDROID -> "Linux; Android 10; K"
    else -> "X11; Linux x86_64"
}
@OptIn(ExperimentalNativeApi::class)
internal actual val isIos: Boolean = os == OsFamily.IOS
@OptIn(ExperimentalNativeApi::class)
internal actual val isDebug: Boolean = Platform.isDebugBinary
// Threads beside the first have 512 KB of stack on Apple systems and 1 MB or more elsewhere.
@OptIn(ExperimentalNativeApi::class)
internal actual val scriptStack: Int = when (os) { OsFamily.LINUX -> 4 shl 20; OsFamily.WINDOWS, OsFamily.ANDROID -> 512 shl 10; else -> 256 shl 10 }

@OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class)
internal actual fun newPageLane(): PageLane { val d = newSingleThreadContext("KiteWeb page"); return PageLane(d) { d.close() } }
internal actual fun <T> block(work: suspend () -> T): T = runBlocking { work() }
internal actual val isPageAlone: Boolean = false
