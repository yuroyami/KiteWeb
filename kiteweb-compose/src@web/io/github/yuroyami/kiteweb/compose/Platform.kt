package io.github.yuroyami.kiteweb.compose

internal actual val wheelUnitsPerNotch: Float = 100f
internal actual val isPhone: Boolean = false
internal actual val usesCommandKey: Boolean = false
internal actual val hasSoftKeyboard: Boolean = true

@androidx.compose.runtime.Composable
internal actual fun PageBack(isOn: Boolean, onBack: () -> Unit) = androidx.compose.ui.backhandler.BackHandler(isOn, onBack)

@androidx.compose.runtime.Composable
internal actual fun HideSystemBars() = Unit
