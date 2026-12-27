package io.github.yuroyami.kiteweb.compose

import androidx.compose.runtime.*
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIAccessibilityIsSwitchControlRunning
import platform.UIKit.UIAccessibilityIsVoiceOverRunning
import platform.UIKit.UIAccessibilitySwitchControlStatusDidChangeNotification
import platform.UIKit.UIAccessibilityVoiceOverStatusDidChangeNotification

private fun isRead() = UIAccessibilityIsVoiceOverRunning() || UIAccessibilityIsSwitchControlRunning()

/** VoiceOver and Switch Control. */
@Composable
internal actual fun platformReadsScreen(): Boolean {
    var isOn by remember { mutableStateOf(isRead()) }
    DisposableEffect(Unit) {
        val center = NSNotificationCenter.defaultCenter
        val all = listOf(UIAccessibilityVoiceOverStatusDidChangeNotification, UIAccessibilitySwitchControlStatusDidChangeNotification).map { n -> center.addObserverForName(n, null, NSOperationQueue.mainQueue) { isOn = isRead() } }
        onDispose { for (o in all) center.removeObserver(o) }
    }
    return isOn
}
