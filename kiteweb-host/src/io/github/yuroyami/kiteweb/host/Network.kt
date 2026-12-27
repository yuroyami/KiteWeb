package io.github.yuroyami.kiteweb.host

import io.github.yuroyami.kiteweb.base.*
import kotlinx.coroutines.*

/** A request that a page wants to send, as the app sees it. */
public class PageRequest internal constructor(
    public val url: String, public val method: String,
    /** `document`, `script`, `style`, `image`, `font`, and the other words of the Fetch Standard. Empty for `fetch()`. */
    public val kind: String,
    /** The site in the address bar, such as `https://example.com`. */
    public val site: String,
    public val isForeign: Boolean,
)

/** Who asks: the document that sent a request and the page around it. */
internal class Asker(
    val origin: KiteOrigin, val referrer: String, val topUrl: KiteUrl?, val isForeign: Boolean, val store: SiteStore, /** All documents from the asking one up to the page. */ val chain: List<KiteOrigin>,
    /** The site that divides the cache. */ val partition: String,
)

internal class Fetch(
    val url: KiteUrl, val method: String = "GET", val headers: List<Pair<String, String>> = emptyList(), val body: ByteArray? = null,
    val destination: String = "", val mode: String = "no-cors", val credentials: String = "same-origin", val cache: String = "default", val redirect: String = "follow",
    /** The main document of a page, and whether the page has to be one of a stranger. */
    val isNavigation: Boolean = false, val byPerson: Boolean = false,
    /** What the content security policies of the page say about redirects, as [ContentPolicy.broken] reads it. */
    val rules: String = "",
)

/** The head of an answer after all rules. [kind] is `basic`, `cors`, `opaque`, `opaqueredirect`. */
internal class Head(val url: KiteUrl, val status: Int, val statusText: String, val headers: List<Pair<String, String>>, val kind: String, val isEncrypted: Boolean) {
    /** The size of the whole file and whether this is a part of it, for players. The page half does not learn it for the files of others. */
    var length: Long? = null
    fun header(n: String): String? = headers.filter { it.first.equals(n, true) }.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.second }
}

/** A rule said no, or nothing answered. [setting] names what an app can change. */
internal class FetchError(message: String, val reason: LoadException.Reason = LoadException.Reason.OTHER, val setting: String? = null, val url: KiteUrl? = null, val isHttpsFailure: Boolean = false, /** Where a frame has to go on as a page of its own. */ val stranger: KiteUrl? = null, /** The numbers of the policies of the page that refused, with commas. */ val policies: String? = null) : Exception(message) {
    /** A rule said no, so asking again helps nothing. */
    val isFinal: Boolean get() = url == null && (reason == LoadException.Reason.OTHER || reason == LoadException.Reason.PRIVATE)
}

/** Sends the requests of pages by the rules of the Fetch Standard: redirects, cookies, cache, CORS and mixed content. */
internal class Network(private val engine: KiteWebEngine) {
    private val config get() = engine.config
    val cache = HttpCache(config.cacheSize)
    /** Which servers allow a method and its headers for how long. */
    private val allowed = HashMap<String, Pair<Long, Set<String>>>()
    private fun now() = engine.now()

    /** Runs [f]. [head] comes once, then [data] for each part of the body. */
    suspend fun fetch(f: Fetch, by: Asker, head: suspend (Head) -> Unit, data: suspend (ByteArray) -> Unit) {
        var url = f.url; var method = f.method; var body = f.body; var headers = f.headers
        var hops = 0; var tainted = false; var wasCross = false; var far = 0
        val broken = ArrayList<Int>()
        // Only the page may learn which of its policies a redirect broke.
        val head: suspend (Head) -> Unit = { h -> head(if (broken.isEmpty()) h else Head(h.url, h.status, h.statusText, h.headers + (":csp" to broken.distinct().joinToString(",")), h.kind, h.isEncrypted).also { it.length = h.length }) }
        // The origin of a request that went through strangers becomes "null".
        var origin: KiteOrigin = by.origin
        var kind = "basic"
        while (true) {
            if (url.scheme == "app") { app(f, by, url, hops, head, data); return }
            if (url.scheme != "http" && url.scheme != "https") throw FetchError("KiteWeb cannot load addresses with ${url.scheme}:.")
            check(f, by, url)
            url = upgraded(f, by, url)
            val target = KiteOrigin.of(url)
            if (by.chain.isNotEmpty()) far = maxOf(far, if (by.origin == target) 0 else if (by.origin.isSameSite(target)) 1 else 2)
            val isCross = target != by.origin && !f.isNavigation
            if (tainted || isCross) when (f.mode) {
                "same-origin" -> throw FetchError("The address is on another origin, and the page asked for its own only.")
                "cors", "cors-with-forced-preflight" -> kind = "cors"
                "navigate" -> {}
                else -> { if (f.redirect != "follow" && f.destination.isEmpty()) throw FetchError("A request without CORS to another origin has to follow redirects."); kind = "opaque" }
            }
            if (kind == "cors") tainted = true
            val sends = f.isNavigation || f.credentials == "include" || f.credentials == "same-origin" && kind != "cors" && !tainted && !(isCross)
            if (kind == "cors" && needsAsking(method, headers)) ask(url, method, headers, origin, by, sends)
            // A stranger on the way makes the whole request one of strangers.
            wasCross = wasCross || by.chain.isNotEmpty() && !by.origin.isSameSite(target)
            val isCrossSite = wasCross || by.chain.any { !it.isSameSite(target) }
            val out = headers(f, by, url, method, headers, origin, kind, isCrossSite, far)
            if (sends) by.store.cookies.header(url, isCrossSite = isCrossSite, isTopNavigation = f.isNavigation && f.destination == "document", method = method).let { if (it.isNotEmpty()) out.add("Cookie" to headerBytes(it)) }

            // What is still fresh needs no server.
            val site = by.partition; val address = url.href(true)
            val kept = if (method == "GET" && f.cache != "no-store" && f.cache != "reload" && headers.none { it.first.equals("range", true) }) cache.find(site, address, out) else null
            val hit = kept != null && (f.cache == "force-cache" || f.cache == "only-if-cached" || f.cache != "no-cache" && kept.isFresh(now()))
            if (f.cache == "only-if-cached" && !hit) throw FetchError("The answer is not in the cache.")
            var next: String? = null; var status = 0
            if (hit) {
                status = kept!!.status
                next = if (isRedirect(status)) kept.header("location") else null
                if (next == null) { val h = finish(f, by, url, kept.status, kept.statusText, kept.headers, kind, origin, sends, target); head(h); if (method != "HEAD") data(kept.body); return }
                corsOnRedirect(kind, kept.headers, origin, sends)
            } else {
                if (kept?.canAsk == true) { kept.header("etag")?.let { out.add("If-None-Match" to it) }; kept.header("last-modified")?.let { out.add("If-Modified-Since" to it) } }
                else if (f.cache == "no-cache" || f.cache == "reload" || f.cache == "no-store") { out.add("Cache-Control" to if (f.cache == "no-cache") "max-age=0" else "no-cache"); if (f.cache != "no-cache") out.add("Pragma" to "no-cache") }
                val asked = now()
                val loader = config.loader ?: throw FetchError("The engine has no loader, so it reaches no network.", setting = "loader(...)")
                val at = url
                try {
                    loader.load(LoadRequest(address, method, out, body, by.isForeign && !config.isAllowedPrivate(url))) { r ->
                        status = r.status
                        val got = r.headers
                        if (sends) for ((n, v) in got) if (n.equals("set-cookie", true)) by.store.cookies.set(at, headerText(v), false, isCrossSite && !f.isNavigation)
                        val fresh = got.filter { !it.first.equals("set-cookie", true) && !it.first.equals("set-cookie2", true) }
                        next = if (isRedirect(status)) fresh.firstOrNull { it.first.equals("location", true) }?.second?.let(::headerText) else null
                        if (status == 304 && kept != null) {
                            // The server says that nothing changed, and may give new dates.
                            val names = fresh.map { it.first.lowercase() }.toSet()
                            val e = Kept(address, kept.status, kept.statusText, kept.headers.filter { it.first.lowercase() !in names || it.first.lowercase().startsWith("content-") } + fresh.filter { !it.first.lowercase().startsWith("content-") }, kept.body, asked, now(), kept.vary)
                            cache.keep(site, e); status = kept.status
                            if (!isRedirect(kept.status)) { head(finish(f, by, at, e.status, e.statusText, e.headers, kind, origin, sends, target)); data(e.body) } else next = e.header("location")
                            return@load
                        }
                        val keeps = f.cache != "no-store" && cache.mayKeep(method, status, fresh)
                        if (method != "GET" && method != "HEAD" && status < 400) cache.remove(site, address)
                        val vary = fresh.filter { it.first.equals("vary", true) }.flatMap { it.second.split(',') }.map { it.trim() }.filter { it.isNotEmpty() && !it.equals("accept-encoding", true) }.map { n -> n to out.firstOrNull { it.first.equals(n, true) }?.second }
                        if (next != null && f.redirect != "manual") { if (keeps) cache.keep(site, Kept(address, status, r.statusText, fresh, ByteArray(0), asked, now(), vary)); corsOnRedirect(kind, fresh, origin, sends); return@load }
                        val h = finish(f, by, at, status, r.statusText, fresh, kind, origin, sends, target)
                        fun first(n: String) = fresh.firstOrNull { it.first.equals(n, true) }?.second
                        h.length = if (status == 206) first("content-range")?.substringAfter('/')?.trim()?.toLongOrNull() else if (first("content-encoding") == null) first("content-length")?.toLongOrNull() else null
                        head(h)
                        val parts = if (keeps) ArrayList<ByteArray>() else null; var size = 0L
                        while (true) {
                            val b = r.read() ?: break
                            if (b.isEmpty()) continue
                            size += b.size
                            if (size > config.answerLimit && f.destination != "video") throw FetchError("The answer is larger than ${config.answerLimit shr 20} MB.", setting = "answerLimit")
                            if (parts != null && size < 16 shl 20) parts.add(b)
                            data(b)
                        }
                        if (parts != null && size < 16 shl 20) { val all = ByteArray(size.toInt()); var i = 0; for (p in parts) { p.copyInto(all, i); i += p.size }; cache.keep(site, Kept(address, status, r.statusText, fresh, all, asked, now(), vary)) }
                    }
                } catch (e: LoadException) {
                    throw FetchError(e.message ?: "Nothing answered.", e.reason, url = at, isHttpsFailure = at.scheme == "https" && f.url.scheme == "http" && f.isNavigation && e.reason != LoadException.Reason.OFFLINE)
                }
            }
            val to = next ?: return
            if (f.redirect == "manual") return
            if (f.redirect == "error") throw FetchError("The server sent a redirect, which the page did not want.")
            if (++hops > 20) throw FetchError("The server redirected more than 20 times.")
            val n = KiteUrl.parse(to, url) ?: throw FetchError("The server redirected to an address that is none.")
            if (n.scheme != "http" && n.scheme != "https" && !(n.scheme == "app" && f.isNavigation)) throw FetchError("A redirect to ${n.scheme}: is not allowed.")
            // A redirect from the network never leads into the content of the app with rights of its own.
            if (n.scheme == "app" && by.isForeign) throw FetchError("A foreign page cannot open pages of the app.")
            if (n.fragment == null) n.fragment = url.fragment
            if (f.rules.startsWith("U") && n.scheme == "http") n.scheme = "https"
            if (f.rules.isNotEmpty()) ContentPolicy.broken(f.rules, n).let { b -> if (b.any { it.second }) throw FetchError("The content security policy of the page does not allow the redirect to ${n.href()}.", policies = b.joinToString(",") { it.first.toString() }); broken += b.map { it.first } }
            if ((status == 301 || status == 302) && method == "POST" || status == 303 && method != "GET" && method != "HEAD") { method = "GET"; body = null; headers = headers.filter { !it.first.lowercase().startsWith("content-") } }
            val from = KiteOrigin.of(url); val into = KiteOrigin.of(n)
            if (f.destination == "document" && !f.isNavigation && into != by.origin) throw FetchError("The frame goes to another origin.", stranger = n)
            if (from != into) { headers = headers.filter { !it.first.equals("authorization", true) }; if (by.origin != from && kind != "basic") origin = KiteOrigin.opaque() }
            if ((n.username.isNotEmpty() || n.password.isNotEmpty()) && f.mode == "cors" && into != by.origin) throw FetchError("A redirect with a name and a password is not allowed.")
            url = n
        }
    }

    private fun isRedirect(s: Int) = s == 301 || s == 302 || s == 303 || s == 307 || s == 308

    /** Says no to what no rule of the web allows, and to what the app does not want. */
    private suspend fun check(f: Fetch, by: Asker, url: KiteUrl) {
        val host = url.host.orEmpty()
        if ((url.port ?: 0) in BAD_PORTS) throw FetchError("The port ${url.port} is not for web pages.")
        if (by.isForeign && isPrivateAddress(host) && !config.isAllowedPrivate(url)) throw FetchError("A foreign page wanted to reach the private address $host.", LoadException.Reason.PRIVATE, "insecure(\"${KiteOrigin.of(url)}\")")
        val isOwn = engine.isOwn(url)
        if (f.isNavigation && !isOwn && config.foreign == Foreign.Off) throw FetchError("$host belongs to a stranger, and the app opens its own pages only.", setting = "foreign")
        if (isOwn && url.scheme == "http" && !KiteOrigin.of(url).isTrustworthy && !config.isInsecure(url)) throw FetchError("Pages of the app need HTTPS.", setting = "insecure(\"${KiteOrigin.of(url)}\")")
        val filter = config.requestFilter
        if (filter != null && !filter(PageRequest(url.href(), f.method, f.destination, by.topUrl?.let { siteOf(it) } ?: siteOf(url), by.isForeign))) throw FetchError("The app refused the request to $host.", setting = "requests")
    }
    /** Pages without encryption: a page asks with HTTPS first, and a safe page loads nothing without it. */
    private fun upgraded(f: Fetch, by: Asker, url: KiteUrl): KiteUrl {
        if (url.scheme != "http" || KiteOrigin.of(url).isTrustworthy || config.isInsecure(url) || isPrivateAddress(url.host.orEmpty())) return url
        fun https(): KiteUrl { val u = KiteUrl.parse(url.href())!!; u.scheme = "https"; if (u.port == 80) u.port = null; return u }
        if (f.isNavigation) return if (engine.isHttpAllowed(url) || f.destination == "iframe" && by.topUrl?.scheme == "http") url else https()
        val top = by.topUrl ?: return url
        if (top.scheme != "https" && top.scheme != "app") return url
        if (f.destination in setOf("image", "audio", "video")) return https()
        throw FetchError("A page with HTTPS cannot load ${url.href()} without it.")
    }

    // ---- CORS ----

    private fun needsAsking(method: String, headers: List<Pair<String, String>>) = method !in setOf("GET", "HEAD", "POST") || headers.any { !isSafe(it.first, it.second) }
    private fun isSafe(name: String, value: String): Boolean {
        if (value.length > 128) return false
        fun plain() = value.none { it.code < 32 && it != '\t' || it in "\"():<>?@[\\]{}" || it.code == 127 }
        return when (name.lowercase()) {
            "accept" -> plain()
            "accept-language", "content-language" -> value.all { it in '0'..'9' || it in 'A'..'Z' || it in 'a'..'z' || it in " *,-.;=" }
            "content-type" -> plain() && MimeType.parse(value)?.essence in setOf("application/x-www-form-urlencoded", "multipart/form-data", "text/plain")
            "range" -> Regex("bytes=(\\d+)-(\\d*)").matchEntire(value)?.destructured?.let { (a, b) -> b.isEmpty() || (a.toLongOrNull() ?: return false) <= (b.toLongOrNull() ?: return false) } == true
            else -> false
        }
    }
    private suspend fun ask(url: KiteUrl, method: String, headers: List<Pair<String, String>>, origin: KiteOrigin, by: Asker, sends: Boolean) {
        val names = headers.filter { !isSafe(it.first, it.second) }.map { it.first.lowercase() }.distinct().sorted()
        val key = "${by.partition} $origin ${url.href(true)} $sends"
        val known = allowed[key]
        if (known != null && known.first > now() && (method in setOf("GET", "HEAD", "POST") || "m:$method" in known.second) && names.all { "h:$it" in known.second }) return
        val out = arrayListOf("Accept" to "*/*", "Access-Control-Request-Method" to method, "Origin" to origin.toString(), "User-Agent" to engine.userAgent(url), "Sec-Fetch-Mode" to "cors")
        if (names.isNotEmpty()) out.add("Access-Control-Request-Headers" to names.joinToString(","))
        val loader = config.loader ?: throw FetchError("The engine has no loader, so it reaches no network.", setting = "loader(...)")
        try {
            loader.load(LoadRequest(url.href(true), "OPTIONS", out, null, by.isForeign && !config.isAllowedPrivate(url))) { r ->
                val h = r.headers
                if (r.status !in 200..299) throw FetchError("The server refused to say whether the page may ask: status ${r.status}.")
                matchCors(h, origin, sends)
                fun list(n: String) = h.filter { it.first.equals(n, true) }.flatMap { it.second.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }
                val m = list("access-control-allow-methods"); val n = list("access-control-allow-headers").map { it.lowercase() }
                if (method !in setOf("GET", "HEAD", "POST") && method !in m && !(!sends && "*" in m)) throw FetchError("The server does not allow the method $method.")
                for (x in names) if (x !in n && (sends || "*" !in n || x == "authorization")) throw FetchError("The server does not allow the header $x.")
                val age = (list("access-control-max-age").firstOrNull()?.toLongOrNull() ?: 5).coerceIn(0, 7200)
                if (allowed.size > 500) allowed.clear()
                allowed[key] = now() + age * 1000 to (m.map { "m:$it" } + names.map { "h:$it" } + "m:$method").toSet()
            }
        } catch (e: LoadException) { throw FetchError(e.message ?: "Nothing answered.", e.reason) }
    }
    private fun matchCors(headers: List<Pair<String, String>>, origin: KiteOrigin, sends: Boolean) {
        val a = headers.filter { it.first.equals("access-control-allow-origin", true) }.map { it.second.trim(' ', '\t') }
        if (a.isEmpty()) throw FetchError("The server has no Access-Control-Allow-Origin header, so the page cannot read the answer.")
        val v = a.singleOrNull() ?: throw FetchError("The server has more than one Access-Control-Allow-Origin header.")
        if (v == "*" && !sends) return
        if (v != origin.toString()) throw FetchError("The server allows $v to read the answer, and not $origin.")
        if (sends && headers.none { it.first.equals("access-control-allow-credentials", true) && it.second.trim(' ', '\t') == "true" }) throw FetchError("The server does not allow requests with cookies.")
    }
    private fun corsOnRedirect(kind: String, headers: List<Pair<String, String>>, origin: KiteOrigin, sends: Boolean) { if (kind == "cors") matchCors(headers, origin, sends) }

    private fun finish(f: Fetch, by: Asker, url: KiteUrl, status: Int, text: String, headers: List<Pair<String, String>>, kind: String, origin: KiteOrigin, sends: Boolean, target: KiteOrigin): Head {
        val safe = url.scheme == "https"
        if (isRedirect(status) && f.redirect == "manual" && headers.any { it.first.equals("location", true) }) return Head(url, 0, "", emptyList(), "opaqueredirect", safe)
        // Whether the page may see how long it took, for its `performance`.
        val timing = if (headers.filter { it.first.equals("timing-allow-origin", true) }.flatMap { it.second.split(',') }.any { it.trim(' ', '\t').let { x -> x == "*" || x == by.origin.toString() } }) listOf(":timing" to "1") else emptyList()
        if (kind == "cors") {
            matchCors(headers, origin, sends)
            val shown = headers.filter { it.first.equals("access-control-expose-headers", true) }.flatMap { it.second.split(',') }.map { it.trim(' ', '\t').lowercase() }.filter { it.isNotEmpty() }.toSet()
                .let { l -> if (l.all { n -> n.all { it in 'a'..'z' || it in '0'..'9' || it in "!#$%&'*+-.^_`|~" } }) l else emptySet() }
            return Head(url, status, text, headers.filter { val n = it.first.lowercase(); n in SAFE_ANSWERS || n in shown || "*" in shown && !sends } + timing, "cors", safe)
        }
        if (kind == "opaque") {
            val policy = headers.firstOrNull { it.first.equals("cross-origin-resource-policy", true) }?.second?.trim()
            if (policy == "same-origin" || policy == "same-site" && !by.origin.isSameSite(target)) throw FetchError("The server allows only its own pages to use ${url.href()}.")
            // Data that no page of a stranger should hold does not enter the page half at all.
            val type = headers.firstOrNull { it.first.equals("content-type", true) }?.second?.let { MimeType.parse(it)?.essence }.orEmpty()
            val isSealed = headers.any { it.first.equals("x-content-type-options", true) && it.second.trim().equals("nosniff", true) }
            if (f.destination != "document" && isSealed && (type == "text/html" || type == "application/json" || type.endsWith("+json") || type == "text/xml" || type == "application/xml")) throw FetchError("The answer of ${url.href()} is $type, which the page cannot use from another origin.")
            return Head(url, status, text, headers.filter { it.first.lowercase() in setOf("content-type", "x-content-type-options") } + timing, "opaque", safe)
        }
        return Head(url, status, text, headers, "basic", safe)
    }

    // ---- Headers ----

    private fun headers(f: Fetch, by: Asker, url: KiteUrl, method: String, own: List<Pair<String, String>>, origin: KiteOrigin, kind: String, isCrossSite: Boolean, /** 0 while every address was of the asking origin, 1 for its site, 2 for others. */ site: Int): ArrayList<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val target = KiteOrigin.of(url)
        out.add("User-Agent" to engine.userAgent(url))
        out.addAll(own.filter { !isForbidden(it.first) })
        fun missing(n: String) = out.none { it.first.equals(n, true) }
        if (missing("accept")) out.add("Accept" to when (f.destination) {
            "document", "iframe", "frame" -> "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"
            "image" -> "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8"
            "style" -> "text/css,*/*;q=0.1"
            else -> "*/*"
        })
        if (missing("accept-language")) out.add("Accept-Language" to config.languages.withIndex().joinToString(",") { (i, l) -> if (i == 0) l else "$l;q=0.${(9 - i).coerceAtLeast(1)}" })
        if (kind == "cors" || method != "GET" && method != "HEAD") out.add("Origin" to origin.toString())
        // Between origins only the origin goes along, and nothing goes from a safe page to an open one.
        val from = KiteUrl.parse(by.referrer)
        if (from != null && (from.scheme == "http" || from.scheme == "https") && !(from.scheme == "https" && url.scheme == "http")) {
            from.username = ""; from.password = ""; from.fragment = null
            out.add("Referer" to if (KiteOrigin.of(from) == target) from.href(true) else KiteOrigin.of(from).toString() + "/")
        }
        if (target.isTrustworthy) {
            out.add("Sec-Fetch-Site" to if (f.isNavigation && by.chain.isEmpty()) "none" else if (isCrossSite && !by.origin.isSameSite(target) || site == 2) "cross-site" else if (by.origin == target && site == 0) "same-origin" else "same-site")
            out.add("Sec-Fetch-Mode" to if (f.isNavigation) "navigate" else f.mode)
            if (f.isNavigation && f.byPerson) out.add("Sec-Fetch-User" to "?1")
            out.add("Sec-Fetch-Dest" to f.destination.ifEmpty { "empty" })
        }
        if (f.isNavigation) out.add("Upgrade-Insecure-Requests" to "1")
        return out
    }
    private fun isForbidden(n: String): Boolean { val l = n.lowercase(); return l in FORBIDDEN || l.startsWith("sec-") || l.startsWith("proxy-") }

    // ---- What the app serves ----

    private suspend fun app(f: Fetch, by: Asker, url: KiteUrl, hops: Int, head: suspend (Head) -> Unit, data: suspend (ByteArray) -> Unit) {
        if (by.isForeign && !f.isNavigation || f.isNavigation && by.isForeign && by.chain.isNotEmpty()) throw FetchError("A foreign page cannot read the content of the app.")
        val o = KiteOrigin.of(url)
        if (!f.isNavigation && o != by.origin && f.mode != "no-cors") throw FetchError("${by.origin} and $o are different origins.")
        val content = config.apps[url.host] ?: throw FetchError("The app serves nothing at app://${url.host}.", setting = "app(\"${url.host}\")")
        val path = KiteUrl.utf8Decode(KiteUrl.percentDecode(url.pathname.ifEmpty { "/" }))
        // No way out of the folder of the app.
        if (path.split('/', '\\').any { it == ".." } || '\u0000' in path) throw FetchError("The path $path is not allowed.")
        val r = withContext(Dispatchers.Default) { content.answer(if (path.endsWith("/")) path + "index.html" else path) }
        if (r == null) { head(Head(url, 404, "Not Found", listOf("Content-Type" to "text/plain"), "basic", true)); data("There is nothing at ${url.href()}.".encodeToByteArray()); return }
        head(Head(url, 200, "OK", listOf("Content-Type" to (r.type ?: typeOf(path)), "Content-Length" to r.bytes.size.toString()) + r.headers, "basic", true))
        if (f.method != "HEAD") data(r.bytes)
    }

    companion object {
        private val BAD_PORTS = setOf(1, 7, 9, 11, 13, 15, 17, 19, 20, 21, 22, 23, 25, 37, 42, 43, 53, 69, 77, 79, 87, 95, 101, 102, 103, 104, 109, 110, 111, 113, 115, 117, 119, 123, 135, 137, 139, 143, 161, 179, 389, 427, 465, 512, 513, 514, 515, 526, 530, 531, 532, 540, 548, 554, 556, 563, 587, 601, 636, 989, 990, 993, 995, 1719, 1720, 1723, 2049, 3659, 4045, 4190, 5060, 5061, 6000, 6566, 6665, 6666, 6667, 6668, 6669, 6679, 6697, 10080)
        private val FORBIDDEN = setOf("accept-charset", "accept-encoding", "access-control-request-headers", "access-control-request-method", "connection", "content-length", "cookie", "cookie2", "date", "dnt", "expect", "host", "keep-alive", "origin", "referer", "set-cookie", "te", "trailer", "transfer-encoding", "upgrade", "via", "user-agent")
        private val SAFE_ANSWERS = setOf("cache-control", "content-language", "content-length", "content-type", "expires", "last-modified", "pragma")
        fun typeOf(path: String): String = when (path.substringAfterLast('/').substringAfterLast('.', "").lowercase()) {
            "html", "htm" -> "text/html"; "js", "mjs" -> "text/javascript"; "css" -> "text/css"; "json", "map" -> "application/json"; "svg" -> "image/svg+xml"; "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"; "webp" -> "image/webp"; "avif" -> "image/avif"; "ico" -> "image/x-icon"; "woff" -> "font/woff"; "woff2" -> "font/woff2"; "ttf" -> "font/ttf"; "otf" -> "font/otf"; "xml" -> "application/xml"
            "xhtml" -> "application/xhtml+xml"; "txt", "md" -> "text/plain;charset=utf-8"; "mp4" -> "video/mp4"; "webm" -> "video/webm"; "mp3" -> "audio/mpeg"; "ogg" -> "audio/ogg"; "wav" -> "audio/wav"; "pdf" -> "application/pdf"; "wasm" -> "application/wasm"; "webmanifest" -> "application/manifest+json"
            // Routes of an app such as app://shop/ or app://shop/cart have no ending, and are pages.
            "" -> "text/html;charset=utf-8"
            else -> "application/octet-stream"
        }
    }
}
