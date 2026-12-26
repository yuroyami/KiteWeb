package io.github.yuroyami.kiteweb.base

/**
 * Marks what the KiteWeb modules share between each other. It is no part of the stable API and can change in
 * any release.
 */
@RequiresOptIn("This is shared between the modules of KiteWeb and can change in any release.")
@Retention(AnnotationRetention.BINARY)
public annotation class InternalKiteWebApi
