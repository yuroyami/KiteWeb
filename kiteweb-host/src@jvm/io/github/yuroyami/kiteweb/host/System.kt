package io.github.yuroyami.kiteweb.host

internal actual val systemWords: String = System.getProperty("os.name").orEmpty().lowercase().let { if ("windows" in it) "Windows NT 10.0; Win64; x64" else if ("mac" in it) "Macintosh; Intel Mac OS X 10_15_7" else "X11; Linux x86_64" }
internal actual val isPhone: Boolean = false
