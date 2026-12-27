@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.net

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.host.headerBytes
import io.github.yuroyami.kiteweb.host.isPrivateAddress
import io.ktor.client.engine.*
import io.ktor.client.engine.okhttp.*
import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

internal actual class PrivateAddress(host: String) : Exception(host)

internal actual class Lookups {
    private val all = ConcurrentHashMap<String, Int>()
    actual fun add(host: String) { all.merge(host, 1, Int::plus) }
    actual fun remove(host: String) { all.computeIfPresent(host) { _, n -> if (n == 1) null else n - 1 } }
    /** The name of a proxy is not in the list, and it may well be a private one. */
    fun has(host: String) = all.containsKey(host)
}

internal actual fun platformEngine(guard: Lookups?): HttpClientEngine = OkHttp.create {
    config {
        followRedirects(false); followSslRedirects(false); retryOnConnectionFailure(true)
        // OkHttp takes only ASCII where Ktor hands the headers over, so other values travel in disguise until here.
        addNetworkInterceptor { chain ->
            val q = chain.request()
            if (q.headers.none { it.second.startsWith(DISGUISE) }) chain.proceed(q)
            else chain.proceed(q.newBuilder().headers(okhttp3.Headers.Builder().apply { for ((n, v) in q.headers) addUnsafeNonAscii(n, if (v.startsWith(DISGUISE)) java.net.URLDecoder.decode(v.substring(DISGUISE.length), "UTF-8") else v) }.build()).build())
        }
        if (guard != null) dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val found = Dns.SYSTEM.lookup(hostname)
                if (guard.has(hostname) && found.any { isPrivateAddress(it.hostAddress.orEmpty().substringBefore('%')) }) throw UnknownHostException(hostname).apply { initCause(PrivateAddress(hostname)) }
                return found
            }
        })
    }
}

private const val DISGUISE = "=?kiteweb?"
internal actual fun outgoing(value: String): String = if (value.all { it.code < 128 } && !value.startsWith(DISGUISE)) value else DISGUISE + java.net.URLEncoder.encode(value, "UTF-8")
internal actual fun incoming(value: String): String = headerBytes(value)
internal actual val runsInBrowser: Boolean = false
