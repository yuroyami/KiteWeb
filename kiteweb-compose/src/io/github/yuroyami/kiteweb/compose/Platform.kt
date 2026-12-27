package io.github.yuroyami.kiteweb.compose

import androidx.compose.runtime.Composable

/** Whether the platform asks apps for less motion. False where it has no such setting. */
@Composable
internal expect fun platformPrefersReducedMotion(): Boolean
/** How many units of `scrollDelta` one notch of a wheel is. */
internal expect val wheelUnitsPerNotch: Float
/** Whether pages for a desktop are shown whole and small, as browsers of phones do. */
internal expect val isPhone: Boolean
/** Whether shortcuts take the Command key. */
internal expect val usesCommandKey: Boolean
/** What the person wants to do is on the way: text from the keyboard of the system comes through a field. */
internal expect val hasSoftKeyboard: Boolean
/** Calls [onBack] for the back gesture of the system while [isOn]. */
@Composable
internal expect fun PageBack(isOn: Boolean, onBack: () -> Unit)

/** Hides the bars of the system while the window around this fills the screen, where the platform lets an app do that. */
@Composable
internal expect fun HideSystemBars()

/** Whether something reads the screen aloud or uses it for the person. Where nobody tells, the answer is yes. */
@Composable
internal expect fun platformReadsScreen(): Boolean
