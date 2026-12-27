package io.github.yuroyami.kiteweb.net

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
        if (guard != null) dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val found = Dns.SYSTEM.lookup(hostname)
                if (guard.has(hostname) && found.any { isPrivateAddress(it.hostAddress.orEmpty().substringBefore('%')) }) throw UnknownHostException(hostname).apply { initCause(PrivateAddress(hostname)) }
                return found
            }
        })
    }
}
