@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.net

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.host.*
import io.ktor.client.*
import io.ktor.client.engine.*
import io.ktor.client.plugins.*
import io.ktor.client.plugins.websocket.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.*
import io.ktor.websocket.*
import kotlinx.coroutines.CancellationException

/**
 * Loads with Ktor, with the engine that fits the platform: OkHttp, Darwin, Curl, WinHttp or the browser.
 *
 * An [engine] of your own does not look at the address behind a name. A foreign page can then reach a device in the local
 * network through a name that leads there.
 */
public class KtorLoader(engine: HttpClientEngine? = null) : KiteWebLoader, AutoCloseable {
    override val isInBrowser: Boolean get() = runsInBrowser
    private fun client(e: HttpClientEngine) = HttpClient(e) {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) { connectTimeoutMillis = 30_000; socketTimeoutMillis = 120_000 }
        install(WebSockets)
    }
    private val open = client(engine ?: platformEngine(null))
    private val lookups = Lookups()
    /** For pages of strangers. */
    private val guarded = if (engine != null) open else client(platformEngine(lookups))

    override suspend fun <T> load(request: LoadRequest, take: suspend (LoadResponse) -> T): T {
        val host = Url(request.url).host
        if (request.refusesPrivateAddresses) lookups.add(host)
        try {
            var inside: Throwable? = null; var tries = 0
            while (true) try {
                return (if (request.refusesPrivateAddresses) guarded else open).prepareRequest {
                    url.takeFrom(request.url)
                    method = HttpMethod(request.method)
                    var type: String? = null
                    for ((n, v) in request.headers) if (n.equals("content-type", true) && request.body != null) type = v else if (!n.equals("content-length", true)) headers.append(n, outgoing(headerText(v)))
                    request.body?.let { b -> setBody(Body(b, type)) }
                }.execute { r ->
                    val channel = r.bodyAsChannel(); val buffer = ByteArray(32 * 1024)
                    val answer = object : LoadResponse {
                        override val status = r.status.value
                        override val statusText = r.status.description
                        // The body comes without its encoding, so its length on the way says nothing.
                        override val headers = r.headers.entries().flatMap { (n, all) -> all.map { n to incoming(it) } }.let { l -> if (l.any { it.first.equals("content-encoding", true) }) l.filter { !it.first.equals("content-encoding", true) && !it.first.equals("content-length", true) } else l }
                        override suspend fun read(): ByteArray? { val n = try { channel.readAvailable(buffer, 0, buffer.size) } catch (e: CancellationException) { throw e } catch (e: Throwable) { throw failure(e, host) }; return if (n < 0) null else buffer.copyOf(n) }
                    }
                    try { take(answer) } catch (e: Throwable) { inside = e; throw e }
                }
            } catch (e: Throwable) {
                // What the caller threw goes on as it is.
                inside?.let { throw it }
                if (e is CancellationException && e !is HttpRequestTimeoutException) throw e
                // What a server wrote after the end of its last answer spoils the connection for the next one. A new connection is fine.
                if (tries++ > 2 || request.body != null || !generateSequence(e) { it.cause }.take(5).any { "status line" in it.message.orEmpty() }) throw failure(e, host)
            }
        } finally { if (request.refusesPrivateAddresses) lookups.remove(host) }
    }

    override suspend fun connect(request: LoadRequest, protocols: List<String>, take: suspend (LoadSocket) -> Unit) {
        val host = Url(request.url).host
        if (request.refusesPrivateAddresses) lookups.add(host)
        try {
            (if (request.refusesPrivateAddresses) guarded else open).webSocket({
                url.takeFrom(request.url)
                for ((n, v) in request.headers) headers.append(n, outgoing(headerText(v)))
                if (protocols.isNotEmpty()) headers.append(HttpHeaders.SecWebSocketProtocol, protocols.joinToString(", "))
            }) {
                val session = this
                take(object : LoadSocket {
                    override val protocol = call.response.headers[HttpHeaders.SecWebSocketProtocol].orEmpty()
                    override val headers = call.response.headers.entries().flatMap { (n, all) -> all.map { n to incoming(it) } }
                    override suspend fun send(text: String) { session.send(Frame.Text(text)) }
                    override suspend fun send(bytes: ByteArray) { session.send(Frame.Binary(true, bytes)) }
                    override suspend fun receive(): Any? {
                        while (true) when (val f = incoming.receiveCatching().getOrNull()) { null -> { session.closeReason.await()?.let { why = it }; return null }; else -> {
                            // Most engines cannot limit this themselves.
                            if (f.data.size > MESSAGE) { why = CloseReason(CloseReason.Codes.TOO_BIG, ""); session.close(CloseReason(CloseReason.Codes.TOO_BIG, "")); return null }
                            if (f is Frame.Text) return f.readText() else if (f is Frame.Binary) return f.readBytes()
                        } }
                    }
                    private var why: CloseReason? = null
                    private var isBare = false
                    override suspend fun close(code: Int, reason: String) { isBare = code == 1005; session.close(CloseReason(if (code == 1005) 1000 else code.toShort(), reason)) }
                    override val closeCode: Int get() = why?.code?.toInt()?.takeIf { it != 1000 || !isBare } ?: 1005
                    override val closeReason: String get() = why?.message.orEmpty()
                })
            }
        } catch (e: CancellationException) { throw e } catch (e: Throwable) { throw if (e is LoadException) e else failure(e, host) } finally { if (request.refusesPrivateAddresses) lookups.remove(host) }
    }

    private class Body(private val bytes: ByteArray, type: String?) : OutgoingContent.ByteArrayContent() {
        override val headers: Headers = if (type == null) Headers.Empty else headersOf(HttpHeaders.ContentType, type)
        override val contentLength: Long get() = bytes.size.toLong()
        override fun bytes(): ByteArray = bytes
    }

    private fun failure(e: Throwable, host: String): LoadException {
        var x: Throwable? = e; val names = StringBuilder(); var n = 0
        while (x != null && n++ < 10) { if (x is LoadException) return x; if (x is PrivateAddress) return LoadException("A foreign page wanted to reach $host, which leads to a private address.", LoadException.Reason.PRIVATE, e); names.append(x::class.simpleName).append(' ').append(x.message).append('\n'); x = x.cause }
        val t = names.toString()
        fun has(vararg w: String) = w.any { t.contains(it, true) }
        val (reason, text) = when {
            has("UnknownHost", "UnresolvedAddress", "resolve host", "resolve proxy", "Code=-1003", "nodename") -> LoadException.Reason.NAME to "There is no server with the name $host."
            has("SSL", "CertPath", "certificate", "TLS", "Code=-1202", "Code=-1200") -> LoadException.Reason.CERTIFICATE to "The connection to $host is not safe: its certificate is not right."
            has("Code=-1009", "unreachable", "No route") -> LoadException.Reason.OFFLINE to "There is no way to $host from this network."
            has("Timeout", "timed out") -> LoadException.Reason.TIME to "$host took too long to answer."
            has("ConnectException", "refused", "Failed to connect") -> LoadException.Reason.REFUSED to "$host does not take connections."
            else -> LoadException.Reason.OTHER to "The connection to $host ended."
        }
        return LoadException(text, reason, e)
    }

    override fun close() { open.close(); if (guarded !== open) guarded.close() }
}

/** The names that pages of strangers ask for right now. */
internal expect class Lookups() { fun add(host: String); fun remove(host: String) }
/** A name that leads to a private address. */
internal expect class PrivateAddress : Exception
/** The engine for this platform. With [guard] it refuses names that lead to private addresses, where the platform shows them. */
internal expect fun platformEngine(guard: Lookups?): HttpClientEngine

/** Makes the value of a header one that the engine takes, when it has characters beyond ASCII. */
internal expect fun outgoing(value: String): String
/** The value of a header as the engine gives it, with one character for each byte. */
internal expect fun incoming(value: String): String

/** The largest message of a socket. */
private const val MESSAGE = 64 shl 20
internal expect val runsInBrowser: Boolean
