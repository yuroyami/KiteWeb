package io.github.yuroyami.kiteweb.compose

import platform.AppKit.NSWorkspace
import platform.Foundation.NSURL

internal actual fun openSystemSheet(url: String): Boolean = NSURL.URLWithString(url)?.let { NSWorkspace.sharedWorkspace.openURL(it) } ?: false
