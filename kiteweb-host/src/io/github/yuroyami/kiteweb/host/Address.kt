package io.github.yuroyami.kiteweb.host

import io.github.yuroyami.kiteweb.base.*

/** An address that the app names: a site such as `https://help.example.com`, `app://shop`, or a part of one with a path. */
internal class Address private constructor(val origin: KiteOrigin, private val path: String) {
    fun covers(url: KiteUrl): Boolean {
        if (KiteOrigin.of(url) != origin) return false
        val p = url.pathname
        return path == "/" || path.isEmpty() || p == path || p.startsWith(if (path.endsWith("/")) path else "$path/")
    }
    override fun toString(): String = origin.toString() + if (path == "/") "" else path
    companion object {
        fun of(text: String): Address {
            val u = KiteUrl.parse(text) ?: throw IllegalArgumentException("'$text' is not an address.")
            require(!u.host.isNullOrEmpty() && (u.isSpecial || u.scheme == "app")) { "'$text' names no site. Write it like https://help.example.com or app://shop." }
            return Address(KiteOrigin.of(u), u.pathname)
        }
    }
}

/** The site that divides the data: the origin without the parts of the host in front of the registered name. */
internal fun siteOf(url: KiteUrl): String = KiteOrigin.of(url).let { if (it.isOpaque) "null" else it.site }
