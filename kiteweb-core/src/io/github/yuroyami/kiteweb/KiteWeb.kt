@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.engine.DeviceFonts
import io.github.yuroyami.kiteweb.engine.EnginePages
import io.github.yuroyami.kiteweb.host.*

/** The script engine of KiteWeb: QuickJS inside of a cage. Give it to `scripts(...)` in the settings of an engine. */
public object QuickJs : KiteWebScripts

/**
 * Makes an engine for pages. One is enough for an app, and all its pages share cookies, storage and cache.
 *
 * ```kotlin
 * val web = KiteWebEngine(KiteWebStorage.onDisk(folder), Foreign.NoScripts) {
 *     app("shop") { path -> readAsset(path) }
 *     scripts(QuickJs)
 *     loader(KtorLoader())
 * }
 * ```
 *
 * [storage] keeps what pages save. [foreign] says what happens with pages of strangers. Without a `loader` only `app://`
 * addresses open, and without `scripts` no page runs any.
 */
public fun KiteWebEngine(storage: KiteWebStorage = KiteWebStorage.inMemory(), foreign: Foreign = Foreign.NoScripts, settings: KiteWebConfig.() -> Unit = {}): KiteWebEngine =
    KiteWebEngine(storage, KiteWebConfig(foreign).apply { maker = EnginePages(DeviceFonts) }.apply(settings))
