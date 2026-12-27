package io.github.yuroyami.kiteweb.compose

import java.awt.Desktop
import java.net.URI

internal actual fun openSystemSheet(url: String): Boolean {
    if (runCatching { Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE) }.getOrDefault(false))
        if (runCatching { Desktop.getDesktop().browse(URI(url)) }.isSuccess) return true
    // Many Linux desktops have this program and no support in Java.
    return System.getProperty("os.name").orEmpty().startsWith("Linux") && runCatching { ProcessBuilder("xdg-open", url).start() }.isSuccess
}
