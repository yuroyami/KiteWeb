package io.github.yuroyami.kiteweb.compose

internal actual val wheelUnitsPerNotch: Float = 1f
internal actual val isPhone: Boolean = false
internal actual val usesCommandKey: Boolean = System.getProperty("os.name").orEmpty().startsWith("Mac")
internal actual val hasSoftKeyboard: Boolean = false

@androidx.compose.runtime.Composable
internal actual fun PageBack(isOn: Boolean, onBack: () -> Unit) = androidx.compose.ui.backhandler.BackHandler(isOn, onBack)

@androidx.compose.runtime.Composable
internal actual fun HideSystemBars() = Unit
