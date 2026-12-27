package io.github.yuroyami.kiteweb.compose

// With "noopener" the answer is always null, so a tab that the browser held back looks the same.
internal actual fun openSystemSheet(url: String): Boolean { openTab(url); return true }

private fun openTab(url: String): Unit = js("{ window.open(url, '_blank', 'noopener'); }")
