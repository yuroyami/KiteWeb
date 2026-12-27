package io.github.yuroyami.kiteweb.compose

import android.annotation.SuppressLint
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/** What makes a view of an address a Custom Tab: a session, which can be null. androidx.browser does the same. */
private const val SESSION = "android.support.customtabs.extra.SESSION"
private const val TITLE = "android.support.customtabs.extra.TITLE_VISIBILITY"

internal actual fun openSystemSheet(url: String): Boolean {
    val app = application ?: return false
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    intent.putExtras(Bundle().apply { putBinder(SESSION, null); putInt(TITLE, 1) })
    return try { app.startActivity(intent); true } catch (_: ActivityNotFoundException) { false }
}

/** The app itself, so that one line opens the sheet from anywhere. A method without a public name gives it, on all versions so far. */
private val application: Application? by lazy {
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    val found = runCatching { Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as? Application }
    found.getOrNull()
}
