package io.github.yuroyami.kiteweb.compose

internal actual val wheelUnitsPerNotch: Float = 1f
internal actual val isPhone: Boolean = true
internal actual val usesCommandKey: Boolean = false
internal actual val hasSoftKeyboard: Boolean = true

@androidx.compose.runtime.Composable
internal actual fun PageBack(isOn: Boolean, onBack: () -> Unit) = androidx.compose.ui.backhandler.BackHandler(isOn, onBack)

@Suppress("DEPRECATION") // The new way begins with API 30.
@androidx.compose.runtime.Composable
internal actual fun HideSystemBars() {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        val window = generateSequence<Any>(view) { (it as? android.view.View)?.parent }.filterIsInstance<androidx.compose.ui.window.DialogWindowProvider>().firstOrNull()?.window
        window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        window?.decorView?.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        onDispose { }
    }
}
