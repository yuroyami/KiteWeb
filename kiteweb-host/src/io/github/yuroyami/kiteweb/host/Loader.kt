package io.github.yuroyami.kiteweb.host

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
/** One request to a server. A loader sends it as it is: it follows no redirect and adds no cookies and no cache. */
public class LoadRequest(
    public val url: String,
    public val method: String = "GET",
    /** Each character of a value stands for one byte. */
    public val headers: List<Pair<String, String>> = emptyList(),
    public val body: ByteArray? = null,
    /** The request comes from the page of a stranger. A loader that looks names up itself must then refuse private addresses, see [isPrivateAddress]. */
    public val refusesPrivateAddresses: Boolean = false,
)

/** The answer of a server while it arrives. */
public interface LoadResponse {
    public val status: Int
    public val statusText: String get() = ""
    /** The headers in their order. Several `Set-Cookie` headers stay apart. Each character of a value is one byte, as for a request. */
    public val headers: List<Pair<String, String>>
    /** The next bytes of the body, without a content encoding such as gzip, or null at the end. */
    public suspend fun read(): ByteArray?
}

/** An open WebSocket. */
public interface LoadSocket {
    /** The protocol that the server chose, or an empty text. */
    public val protocol: String
    public suspend fun send(text: String)
    public suspend fun send(bytes: ByteArray)
    /** The next message, a [String] or a [ByteArray], or null when the other side has closed. */
    public suspend fun receive(): Any?
    public suspend fun close(code: Int, reason: String)
    /** The headers of the answer that opened the socket, with its cookies. */
    public val headers: List<Pair<String, String>> get() = emptyList()
    /** How the other side closed, once [receive] gave null. */
    public val closeCode: Int get() = 1005
    public val closeReason: String get() = ""
}

/** Brings answers from the network. All rules of the web sit above it, so an own loader cannot lose them. */
public interface KiteWebLoader {
    /**
     * Whether a browser stands around the app and lets this loader read only sites that allow it. The view then opens the
     * pages of strangers in a new tab. A loader that goes through a server of the app says false.
     */
    public val isInBrowser: Boolean get() = false
    /** Sends [request] and gives the answer to [take] while the body arrives. Throws a [LoadException] when there is none. */
    public suspend fun <T> load(request: LoadRequest, take: suspend (LoadResponse) -> T): T
    /** Opens a WebSocket at an address with `ws` or `wss`. */
    public suspend fun connect(request: LoadRequest, protocols: List<String>, take: suspend (LoadSocket) -> Unit) { throw LoadException("This loader opens no sockets.") }
}

/** A request that got no answer. */
public class LoadException(message: String, public val reason: Reason = Reason.OTHER, cause: Throwable? = null) : Exception(message, cause) {
    public enum class Reason { OFFLINE, NAME, REFUSED, CERTIFICATE, PRIVATE, TIME, OTHER }
}

/** Whether [host], an IP address as text, belongs to this device or to a local network, where a page from the internet has no business. */
public fun isPrivateAddress(host: String): Boolean {
    val h = host.removePrefix("[").removeSuffix("]").lowercase()
    val v4 = if (':' in h) null else h.split('.').takeIf { it.size == 4 }?.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return isLocalName(h) }
    if (v4 != null) return isPrivate(v4[0], v4[1], v4[2])
    if (':' !in h) return isLocalName(h)
    val g = groups(h.substringBefore('%')) ?: return true
    // An IPv4 address inside of an IPv6 one counts as itself.
    if (g.take(5).all { it == 0 } && (g[5] == 0xFFFF || g[5] == 0)) { if (g[5] == 0 && g[6] == 0) return true; return isPrivate(g[6] shr 8, g[6] and 255, g[7] shr 8) }
    if (g[0] == 0x64 && g[1] == 0xFF9B) return isPrivate(g[6] shr 8, g[6] and 255, g[7] shr 8)
    if (g[0] == 0x2002) return isPrivate(g[1] shr 8, g[1] and 255, g[2] shr 8)
    return g[0] and 0xFE00 == 0xFC00 || g[0] and 0xFFC0 == 0xFE80 || g[0] and 0xFFC0 == 0xFEC0 || g[0] and 0xFF00 == 0xFF00
}
private fun isLocalName(h: String): Boolean { val n = h.removeSuffix("."); return n == "localhost" || n.endsWith(".localhost") || n.endsWith(".local") || n.endsWith(".internal") || n.endsWith(".home.arpa") || n.endsWith(".lan") || n.isNotEmpty() && '.' !in n }
private fun isPrivate(a: Int, b: Int, c: Int): Boolean =
    a == 0 || a == 10 || a == 127 || a == 169 && b == 254 || a == 172 && b in 16..31 || a == 192 && b == 168 || a == 100 && b in 64..127 || a == 192 && b == 0 && c == 0 || a == 198 && b in 18..19 || a >= 224
private fun groups(h: String): List<Int>? {
    val halves = h.split("::"); if (halves.size > 2) return null
    fun part(s: String): List<Int>? {
        if (s.isEmpty()) return emptyList()
        val out = ArrayList<Int>()
        for (p in s.split(':')) { if ('.' in p) { val v = p.split('.').map { it.toIntOrNull() ?: return null }; if (v.size != 4) return null; out.add(v[0] * 256 + v[1]); out.add(v[2] * 256 + v[3]) } else out.add(p.toIntOrNull(16)?.takeIf { it in 0..0xFFFF } ?: return null) }
        return out
    }
    val a = part(halves[0]) ?: return null
    if (halves.size == 1) return a.takeIf { it.size == 8 }
    val b = part(halves[1]) ?: return null
    if (a.size + b.size > 7) return null
    return a + List(8 - a.size - b.size) { 0 } + b
}

/** The text that the bytes of a header mean in UTF-8. A value with other bytes stays as it is. */
@InternalKiteWebApi
public fun headerText(value: String): String = if (value.all { it.code < 128 } || value.any { it.code > 255 }) value else try { ByteArray(value.length) { value[it].code.toByte() }.decodeToString(throwOnInvalidSequence = true) } catch (_: CharacterCodingException) { value }
/** The bytes of a text in UTF-8, one in each character. */
@InternalKiteWebApi
public fun headerBytes(text: String): String = if (text.all { it.code < 128 }) text else text.encodeToByteArray().let { b -> buildString(b.size) { for (x in b) append((x.toInt() and 255).toChar()) } }
