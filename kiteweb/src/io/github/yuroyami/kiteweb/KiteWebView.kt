package io.github.yuroyami.kiteweb

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.yuroyami.kiteweb.compose.rememberKiteWebViewState
import io.github.yuroyami.kiteweb.host.KiteWebEngine
import io.github.yuroyami.kiteweb.net.KtorLoader

/** The engine of [KiteWebView] with an address. It forgets everything when the app ends, and pages run no scripts. */
private val plain: KiteWebEngine by lazy { KiteWebEngine { loader(KtorLoader()) } }

/**
 * Shows the page at [url], without scripts and without a memory. An app that wants more makes a [KiteWebEngine] of its own
 * and a state with `rememberKiteWebViewState`.
 */
@Composable
public fun KiteWebView(url: String, modifier: Modifier = Modifier): Unit = io.github.yuroyami.kiteweb.compose.KiteWebView(rememberKiteWebViewState(plain, url), modifier)
