@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)

package io.github.yuroyami.kiteweb.engine

import kotlinx.cinterop.*
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import platform.posix.*
import kotlin.concurrent.AtomicInt
import kotlin.experimental.ExperimentalNativeApi

internal actual fun openFontFile(path: String): FontFile? {
    val f = fopen(path, "rb") ?: return null
    return object : FontFile {
        override fun read(at: Long, size: Int): ByteArray? {
            if (size <= 0 || at < 0 || fseek(f, at.convert(), SEEK_SET) != 0) return null
            val b = ByteArray(size); val n = b.usePinned { fread(it.addressOf(0), 1.convert(), size.convert(), f) }.toInt()
            return if (n <= 0) null else if (n == size) b else b.copyOf(n)
        }
        override fun close() { fclose(f) }
    }
}
internal actual fun listFontFiles(roots: List<String>): List<String> {
    val out = ArrayList<String>(); val todo = ArrayDeque(roots.map { Path(it) to 0 })
    while (true) {
        val (p, depth) = todo.removeFirstOrNull() ?: break
        val list = try { SystemFileSystem.list(p) } catch (e: Exception) { continue }
        for (x in list) if (x.name.substringAfterLast('.').lowercase() in setOf("ttf", "otf", "ttc", "otc")) out.add(x.toString()) else if (depth < 6 && SystemFileSystem.metadataOrNull(x)?.isDirectory == true) todo.add(x to depth + 1)
    }
    return out
}
internal actual val fontFolders: List<String> = run {
    fun env(n: String) = getenv(n)?.toKString().orEmpty()
    when (Platform.osFamily) {
        OsFamily.MACOSX -> listOf("/System/Library/Fonts", "/Library/Fonts", env("HOME") + "/Library/Fonts")
        OsFamily.IOS -> listOf(env("SIMULATOR_ROOT") + "/System/Library/Fonts")
        OsFamily.WINDOWS -> listOf(env("WINDIR") + "\\Fonts", env("LOCALAPPDATA") + "\\Microsoft\\Windows\\Fonts")
        else -> listOf("/usr/share/fonts", "/usr/local/share/fonts", env("HOME") + "/.fonts", env("HOME") + "/.local/share/fonts")
    }
}
internal actual class FontLock {
    private val taken = AtomicInt(0)
    actual fun <T> use(run: () -> T): T {
        // Another page can hold it for the time of one lookup.
        while (!taken.compareAndSet(0, 1)) usleep(200u)
        try { return run() } finally { taken.value = 0 }
    }
}
