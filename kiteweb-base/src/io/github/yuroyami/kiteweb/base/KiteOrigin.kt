package io.github.yuroyami.kiteweb.base

/**
 * The origin of a page: the part of its address before the path, such as `https://help.example.com`, or an opaque
 * origin that equals only itself.
 */
public class KiteOrigin private constructor(
    /** The scheme, or empty for an opaque origin. */
    public val scheme: String,
    /** The host, or empty for an opaque origin. */
    public val host: String,
    /** The port, or null when it is the usual one of [scheme]. */
    public val port: Int?,
    private val opaqueId: Any?,
) {
    /** Whether this origin equals only itself, as that of a page from a `data:` address does. */
    public val isOpaque: Boolean get() = opaqueId != null

    /**
     * The site: the scheme and the registered part of the host, such as `https://example.com`. A host without a
     * registered part, for example an IP address, is a site by itself.
     */
    public val site: String
        get() = if (isOpaque) "null" else "$scheme://" + (PublicSuffixes.registrableDomain(host) ?: host)

    /** Whether both origins belong to one site. */
    public fun isSameSite(other: KiteOrigin): Boolean = if (isOpaque || other.isOpaque) this == other else site == other.site

    /**
     * Whether the connection is safe from others on the network: HTTPS, the device itself, or content of the app.
     */
    public val isTrustworthy: Boolean
        get() = when (scheme) {
            "https", "wss", "app", "file" -> true
            else -> host == "localhost" || host.endsWith(".localhost") || host == "[::1]" ||
                (host.startsWith("127.") && host.all { it.isDigit() || it == '.' })
        }

    /** The origin as a page sees it: `https://example.com:8443`, or `null` for an opaque one. */
    override fun toString(): String = if (isOpaque) "null" else "$scheme://$host" + (port?.let { ":$it" } ?: "")

    override fun equals(other: Any?): Boolean =
        other is KiteOrigin && opaqueId === other.opaqueId && scheme == other.scheme && host == other.host && port == other.port

    override fun hashCode(): Int = opaqueId?.hashCode() ?: ((scheme.hashCode() * 31 + host.hashCode()) * 31 + (port ?: 0))

    public companion object {
        private val TUPLE_SCHEMES = setOf("ftp", "http", "https", "ws", "wss", "app")

        /** A new origin that equals only itself. */
        public fun opaque(): KiteOrigin = KiteOrigin("", "", null, Any())

        /** The origin of [url]. The origin of a `blob:` address is that of the address inside it. */
        public fun of(url: KiteUrl): KiteOrigin {
            val host = url.host
            if (url.scheme in TUPLE_SCHEMES && !host.isNullOrEmpty()) return KiteOrigin(url.scheme, host, url.port, null)
            if (url.scheme == "blob") {
                val inner = KiteUrl.parse(url.pathname)
                if (inner != null && (inner.scheme == "http" || inner.scheme == "https" || inner.scheme == "app")) return of(inner)
            }
            return opaque()
        }

        /** The origin of [address], such as `app://shop` or `https://example.com/a`, or null when it is no address with an origin. */
        public fun parse(address: String): KiteOrigin? = KiteUrl.parse(address)?.let { of(it) }?.takeIf { !it.isOpaque }
    }
}
