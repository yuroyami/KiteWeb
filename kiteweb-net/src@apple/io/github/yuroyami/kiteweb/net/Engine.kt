package io.github.yuroyami.kiteweb.net

import io.ktor.client.engine.*
import io.ktor.client.engine.darwin.*

internal actual class PrivateAddress : Exception()
internal actual class Lookups { actual fun add(host: String) {}; actual fun remove(host: String) {} }
// The system looks names up by itself here, so only addresses that are written out are refused.
internal actual fun platformEngine(guard: Lookups?): HttpClientEngine = Darwin.create {
    configureSession { setHTTPCookieStorage(null); setURLCache(null); setHTTPShouldSetCookies(false) }
}
