package io.github.yuroyami.kiteweb.compose

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.base.KiteUrl

/**
 * The browser sheet of the system: Custom Tabs on Android and `SFSafariViewController` on iOS. Elsewhere the browser of the
 * person opens.
 *
 * It is the right place for a payment or a sign-in at another site. The person is signed in there already, password
 * managers work, and the app sees nothing of what happens in it.
 */
public object KiteWebSheet {
    /** Opens [url], which has to begin with `https:` or `http:`. False when nothing on this device shows it. */
    @OptIn(InternalKiteWebApi::class)
    public fun open(url: String): Boolean {
        val u = KiteUrl.parse(url)
        require(u != null && (u.scheme == "https" || u.scheme == "http")) { "'$url' is not an address of the web." }
        return openSystemSheet(u.href())
    }
}

internal expect fun openSystemSheet(url: String): Boolean
