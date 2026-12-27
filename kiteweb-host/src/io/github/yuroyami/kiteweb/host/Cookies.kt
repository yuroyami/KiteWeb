package io.github.yuroyami.kiteweb.host

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.protocol.*

/** One cookie of a site. */
internal class Cookie(
    val name: String, val value: String, val domain: String, val isHostOnly: Boolean, val path: String,
    /** Milliseconds since 1970, or null until the session ends. */
    val expires: Long?, val isSecure: Boolean, val isHttpOnly: Boolean, val sameSite: String, val created: Long,
) {
    /** The site around the page when the cookie came. Another site around it sees nothing. */
    var used: Long = created
    fun write(o: ByteWriter) { o.text(name); o.text(value); o.text(domain); o.flag(isHostOnly); o.text(path); o.flag(expires != null); o.long(expires ?: 0); o.flag(isSecure); o.flag(isHttpOnly); o.text(sameSite); o.long(created) }
    companion object {
        fun read(r: ByteReader): Cookie { val n = r.text(); val v = r.text(); val d = r.text(); val h = r.flag(); val p = r.text(); val has = r.flag(); val e = r.long(); return Cookie(n, v, d, h, p, e.takeIf { has }, r.flag(), r.flag(), r.text(), r.long()) }
    }
}

/** The cookies of one site around the page: its own, and those of the strangers in its frames, which no other site shares. */
internal class CookieJar(private val now: () -> Long) {
    private val all = ArrayList<Cookie>()
    val cookies: List<Cookie> get() = all
    var onChange: () -> Unit = {}

    fun load(list: List<Cookie>) { all.addAll(list) }
    fun clear() { if (all.isNotEmpty()) { all.clear(); onChange() } }

    /** Takes a `Set-Cookie` header or what a script gave to `document.cookie`. False when the cookie is not right. */
    fun set(url: KiteUrl, text: String, fromScript: Boolean, isCrossSite: Boolean): Boolean {
        if (text.any { it.code < 32 && it != '\t' || it.code == 127 }) return false
        val parts = text.split(';')
        val pair = parts[0]; val eq = pair.indexOf('=')
        val name = (if (eq < 0) "" else pair.substring(0, eq)).trim(' ', '\t'); val value = (if (eq < 0) pair else pair.substring(eq + 1)).trim(' ', '\t')
        if (name.isEmpty() && value.isEmpty() || name.length + value.length > 4096) return false
        var expires: Long? = null; var hasAge = false; var domain: String? = null; var path: String? = null; var secure = false; var httpOnly = false; var same = "Default"
        for (p in parts.drop(1)) {
            val k = p.substringBefore('=').trim(' ', '\t').lowercase(); val v = if ('=' in p) p.substringAfter('=').trim(' ', '\t') else ""
            if (v.length > 1024) continue
            when (k) {
                "expires" -> if (!hasAge) CookieDates.parse(v)?.let { expires = it }
                "max-age" -> if (v.isNotEmpty() && (v[0] == '-' || v[0].isDigit()) && v.drop(1).all { it.isDigit() }) { hasAge = true; val s = v.toLongOrNull() ?: if (v[0] == '-') -1 else Long.MAX_VALUE; expires = if (s <= 0) Long.MIN_VALUE else now() + s.coerceAtMost(LIMIT / 1000) * 1000 }
                "domain" -> if (v.isNotEmpty()) domain = v.removePrefix(".").lowercase()
                "path" -> path = v.takeIf { it.startsWith("/") }
                "secure" -> secure = true
                "httponly" -> httpOnly = true
                "samesite" -> same = when (v.lowercase()) { "none" -> "None"; "strict" -> "Strict"; "lax" -> "Lax"; else -> "Default" }
            }
        }
        expires = expires?.coerceAtMost(now() + LIMIT)
        val host = url.host ?: return false
        var hostOnly = true
        domain?.let { d0 ->
            if (d0.any { it.code > 126 }) return false
            val d = KiteUrl.domainToAscii(d0) ?: return false
            if (d == host) { if (PublicSuffixes.registrableDomain(host) != null) hostOnly = false }
            else { if (PublicSuffixes.registrableDomain(d) == null || !host.endsWith(".$d") || isAddress(host)) return false; hostOnly = false }
            domain = d
        }
        val isSafe = url.scheme == "https" || url.scheme == "wss" || url.scheme == "app" || KiteOrigin.of(url).isTrustworthy
        if (secure && !isSafe) return false
        if (httpOnly && fromScript || path?.any { it.code > 126 } == true) return false
        if (same == "None" && !secure) return false
        if (isCrossSite && same != "None") return false
        val low = name.lowercase()
        if (low.startsWith("__secure-") && !secure) return false
        if (low.startsWith("__host-") && (!secure || !hostOnly || path != "/")) return false
        if ((low.startsWith("__http-") || low.startsWith("__host-http-")) && (!secure || !httpOnly)) return false
        if (name.isEmpty() && listOf("__secure-", "__host-", "__http-").any { value.startsWith(it, true) }) return false
        val d = if (hostOnly) host else domain!!
        val where = path ?: defaultPath(url)
        val old = all.firstOrNull { it.name == name && it.domain == d && it.isHostOnly == hostOnly && it.path == where }
        if (old != null && old.isHttpOnly && fromScript) return false
        // A page without encryption cannot replace a cookie that needs it.
        if (!isSafe && !secure && all.any { it.isSecure && it.name == name && (matches(it.domain, d) || matches(d, it.domain)) && pathMatches(where, it.path) }) return false
        if (old != null) all.remove(old)
        val t = now()
        if (expires == null || expires!! > t) all.add(Cookie(name, value, d, hostOnly, where, expires, secure, httpOnly, same, old?.created ?: t))
        trim(d)
        onChange()
        return true
    }

    /** The cookies for a request to [url], as the header writes them. */
    fun header(url: KiteUrl, forScript: Boolean = false, isCrossSite: Boolean = false, isTopNavigation: Boolean = false, method: String = "GET"): String {
        val host = url.host ?: return ""
        val t = now()
        if (all.removeAll { it.expires != null && it.expires <= t }) onChange()
        val isSafe = url.scheme == "https" || url.scheme == "wss" || url.scheme == "app" || KiteOrigin.of(url).isTrustworthy
        return all.filter { c ->
            (if (c.isHostOnly) c.domain == host else matches(host, c.domain)) && pathMatches(url.pathname.ifEmpty { "/" }, c.path) && (!c.isSecure || isSafe) && !(forScript && c.isHttpOnly) &&
                (!isCrossSite || c.sameSite == "None" || c.sameSite != "Strict" && isTopNavigation && (method == "GET" || method == "HEAD" || c.sameSite == "Default" && t - c.created < 120_000))
        }.sortedWith(compareBy({ -it.path.length }, { it.created })).joinToString("; ") { it.used = t; if (it.name.isEmpty()) it.value else "${it.name}=${it.value}" }
    }

    private fun trim(domain: String) {
        val own = all.filter { it.domain == domain }
        if (own.size > 180) own.sortedBy { it.used }.take(own.size - 150).forEach { all.remove(it) }
        if (all.size > 3000) all.sortedBy { it.used }.take(all.size - 2700).forEach { all.remove(it) }
    }

    private companion object {
        /** 400 days. */
        const val LIMIT = 400L * 24 * 3600 * 1000
        fun isAddress(h: String) = h.startsWith("[") || h.all { it.isDigit() || it == '.' }
        fun matches(host: String, domain: String) = host == domain || host.endsWith(".$domain") && !isAddress(host)
        fun pathMatches(path: String, of: String) = path == of || path.startsWith(of) && (of.endsWith("/") || path[of.length] == '/')
        fun defaultPath(u: KiteUrl): String { val p = u.pathname; val i = p.lastIndexOf('/'); return if (!p.startsWith("/") || i <= 0) "/" else p.substring(0, i) }
    }
}

/** Reads the dates of cookies, which come in many forms (RFC 6265). */
internal object CookieDates {
    private const val MONTHS = "janfebmaraprmayjunjulaugsepoctnovdec"
    fun parse(text: String): Long? {
        var time: Triple<Int, Int, Int>? = null; var day = -1; var month = -1; var year = -1
        for (t in text.split(Regex("[\\u0009\\u0020-\\u002F\\u003B-\\u0040\\u005B-\\u0060\\u007B-\\u007E]+"))) {
            if (t.isEmpty()) continue
            if (time == null) { val m = Regex("^(\\d{1,2}):(\\d{1,2}):(\\d{1,2})(?:\\D.*)?$").find(t); if (m != null) { time = Triple(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()); continue } }
            if (day < 0) { val m = Regex("^(\\d{1,2})(?:\\D.*)?$").find(t); if (m != null) { day = m.groupValues[1].toInt(); continue } }
            if (month < 0 && t.length >= 3) { val i = MONTHS.indexOf(t.take(3).lowercase()); if (i >= 0 && i % 3 == 0) { month = i / 3 + 1; continue } }
            if (year < 0) { val m = Regex("^(\\d{2,4})(?:\\D.*)?$").find(t); if (m != null) { year = m.groupValues[1].toInt(); if (year in 70..99) year += 1900 else if (year in 0..69) year += 2000 } }
        }
        val (h, m, s) = time ?: return null
        if (day !in 1..31 || month < 0 || year < 1601 || h > 23 || m > 59 || s > 59) return null
        val length = when (month) { 2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28; 4, 6, 9, 11 -> 30; else -> 31 }
        if (day > length) return null
        return (days(year, month, day) * 86400 + h * 3600 + m * 60 + s) * 1000
    }
    /** The days since 1970. */
    fun days(y0: Int, m: Int, d: Int): Long { val y = if (m <= 2) y0 - 1 else y0; val era = (if (y >= 0) y else y - 399) / 400; val yoe = y - era * 400; val doy = (153 * (m + (if (m > 2) -3 else 9)) + 2) / 5 + d - 1; val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy; return era * 146097L + doe - 719468 }
}
