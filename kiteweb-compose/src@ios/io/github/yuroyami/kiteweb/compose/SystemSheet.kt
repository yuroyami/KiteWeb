package io.github.yuroyami.kiteweb.compose

import platform.Foundation.NSURL
import platform.SafariServices.SFSafariViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIWindow

internal actual fun openSystemSheet(url: String): Boolean {
    val address = NSURL.URLWithString(url) ?: return false
    @Suppress("DEPRECATION")
    val windows = UIApplication.sharedApplication.windows.mapNotNull { it as? UIWindow }
    var top = (windows.firstOrNull { it.isKeyWindow() } ?: windows.firstOrNull())?.rootViewController ?: return false
    while (true) top = top.presentedViewController ?: break
    top.presentViewController(SFSafariViewController(address), animated = true, completion = null)
    return true
}
