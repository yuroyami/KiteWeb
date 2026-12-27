@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.net

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.host.headerBytes
import io.ktor.client.engine.*
import io.ktor.client.engine.curl.*

internal actual class PrivateAddress : Exception()
internal actual class Lookups { actual fun add(host: String) {}; actual fun remove(host: String) {} }
// The system looks names up by itself here, so only addresses that are written out are refused.
internal actual fun platformEngine(guard: Lookups?): HttpClientEngine = Curl.create()

internal actual fun outgoing(value: String): String = value
internal actual fun incoming(value: String): String = headerBytes(value)
internal actual val runsInBrowser: Boolean = false
