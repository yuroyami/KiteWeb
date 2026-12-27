package io.github.yuroyami.kiteweb.compose

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

/** TalkBack, switches, and other services of Android. */
@Composable
internal actual fun platformReadsScreen(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager } ?: return true
    var isOn by remember(manager) { mutableStateOf(manager.isEnabled) }
    DisposableEffect(manager) {
        val l = AccessibilityManager.AccessibilityStateChangeListener { isOn = it }
        manager.addAccessibilityStateChangeListener(l); isOn = manager.isEnabled
        onDispose { manager.removeAccessibilityStateChangeListener(l) }
    }
    return isOn
}
