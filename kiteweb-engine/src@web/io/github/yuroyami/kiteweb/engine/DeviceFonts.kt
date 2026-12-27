package io.github.yuroyami.kiteweb.engine

// A page in a browser cannot read the fonts of the device. Fonts come from the page or the app.
internal actual fun openFontFile(path: String): FontFile? = null
internal actual fun listFontFiles(roots: List<String>): List<String> = emptyList()
internal actual val fontFolders: List<String> = emptyList()
internal actual class FontLock { actual fun <T> use(run: () -> T): T = run() }
