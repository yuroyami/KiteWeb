package io.github.yuroyami.kiteweb.compose

internal actual val wheelUnitsPerNotch: Float = 1f
internal actual val isPhone: Boolean = true
internal actual val usesCommandKey: Boolean = false
internal actual val hasSoftKeyboard: Boolean = true

@androidx.compose.runtime.Composable
internal actual fun PageBack(isOn: Boolean, onBack: () -> Unit) = androidx.compose.ui.backhandler.BackHandler(isOn, onBack)
