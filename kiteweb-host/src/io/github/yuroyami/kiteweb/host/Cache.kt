package io.github.yuroyami.kiteweb.host

/** An answer that is kept for the next time. */
internal class Kept(val url: String, val status: Int, val statusText: String, val headers: List<Pair<String, String>>, val body: ByteArray, val asked: Long, val answered: Long, val vary: List<Pair<String, String?>>) {
    fun header(n: String): String? = headers.filter { it.first.equals(n, true) }.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.second }
    private val rules = header("cache-control")?.lowercase()?.split(',')?.map { it.trim() } ?: emptyList()
    fun has(rule: String) = rule in rules
    private fun seconds(rule: String): Long? = rules.firstOrNull { it.startsWith("$rule=") }?.substringAfter('=')?.trim('"')?.toLongOrNull()
    private val date = header("date")?.let { CookieDates.parse(it) } ?: answered
    /** How long it is fresh, in milliseconds. */
    val freshFor: Long = seconds("max-age")?.times(1000) ?: header("expires")?.let { (CookieDates.parse(it) ?: 0L) - date } ?: header("last-modified")?.let { CookieDates.parse(it) }?.let { if (status in setOf(200, 203, 300, 301, 308, 410)) (date - it) / 10 else 0 } ?: if (status == 301 || status == 308) 86_400_000 else 0
    fun age(now: Long): Long = maxOf(maxOf(0, answered - date), (header("age")?.toLongOrNull() ?: 0) * 1000 + (answered - asked)) + (now - answered)
    fun isFresh(now: Long) = !has("no-cache") && age(now) < freshFor
    /** Whether it may be shown at once while a new one is on its way. */
    fun mayBeStale(now: Long) = age(now) < freshFor + (seconds("stale-while-revalidate") ?: 0) * 1000
    val canAsk: Boolean get() = header("etag") != null || header("last-modified") != null
}

/** The cache of one engine (RFC 9111), divided by the site around the page. It lives in memory. */
internal class HttpCache(private val limit: Long) {
    private val all = LinkedHashMap<String, Kept>()
    private var size = 0L
    private fun key(site: String, url: String) = "$site $url"
    fun find(site: String, url: String, headers: List<Pair<String, String>>): Kept? {
        val k = key(site, url); val e = all[k] ?: return null
        if (e.vary.any { (n, v) -> headers.firstOrNull { it.first.equals(n, true) }?.second != v }) return null
        all.remove(k); all[k] = e
        return e
    }
    fun mayKeep(method: String, status: Int, headers: List<Pair<String, String>>): Boolean {
        val cc = headers.filter { it.first.equals("cache-control", true) }.joinToString(",") { it.second }.lowercase()
        val vary = headers.filter { it.first.equals("vary", true) }.joinToString(",") { it.second }
        return method == "GET" && status in setOf(200, 203, 300, 301, 308, 404, 410) && "no-store" !in cc && "*" !in vary
    }
    fun keep(site: String, e: Kept) {
        val k = key(site, e.url); drop(k)
        if (e.freshFor <= 0 && !e.canAsk || e.body.size > limit / 8) return
        all[k] = e; size += weight(e)
        while (size > limit) drop(all.keys.first())
    }
    fun remove(site: String, url: String) = drop(key(site, url))
    fun clear(site: String? = null) { if (site == null) { all.clear(); size = 0 } else for (k in all.keys.filter { it.startsWith("$site ") }) drop(k) }
    private fun weight(e: Kept) = e.body.size + 1000L + e.headers.sumOf { it.first.length + it.second.length }
    private fun drop(k: String) { all.remove(k)?.let { size -= weight(it) } }
}
