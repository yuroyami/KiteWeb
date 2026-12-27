package io.github.yuroyami.kiteweb.engine

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

internal actual fun openFontFile(path: String): FontFile? = try {
    val f = RandomAccessFile(path, "r")
    object : FontFile {
        override fun read(at: Long, size: Int): ByteArray? = try { val n = minOf(size.toLong(), f.length() - at).toInt(); if (n <= 0 || at < 0) null else { f.seek(at); ByteArray(n).also { f.readFully(it) } } } catch (e: IOException) { null }
        override fun close() { f.close() }
    }
} catch (e: IOException) { null }
internal actual fun listFontFiles(roots: List<String>): List<String> = roots.flatMap { r -> File(r).walkTopDown().maxDepth(6).filter { it.extension.lowercase() in setOf("ttf", "otf", "ttc", "otc") }.map { it.path }.toList() }.distinct()
internal actual val fontFolders: List<String> = run {
    val home = System.getProperty("user.home").orEmpty(); val windows = System.getenv("WINDIR")
    if (System.getProperty("java.vendor").orEmpty().contains("Android")) listOf("/system/fonts", "/product/fonts")
    else if (windows != null) listOf("$windows\\Fonts", "$home\\AppData\\Local\\Microsoft\\Windows\\Fonts")
    else if (System.getProperty("os.name").orEmpty().startsWith("Mac")) listOf("/System/Library/Fonts", "/Library/Fonts", "$home/Library/Fonts")
    else listOf("/usr/share/fonts", "/usr/local/share/fonts", "$home/.fonts", "$home/.local/share/fonts")
}
internal actual class FontLock { actual fun <T> use(run: () -> T): T = synchronized(this) { run() } }
