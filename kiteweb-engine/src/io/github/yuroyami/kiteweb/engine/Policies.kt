package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.script.*

/** Who asks for an address, for the policies. */
@OptIn(InternalKiteWebApi::class)
internal class Guard(val element: KiteElement? = null, val isParserInserted: Boolean = false, val integrity: String? = null, val nonce: String? = element?.let { Policies.nonceOf(it) })

/** The content security policies of a window: it asks them, tells the page what they forbid, and sends their reports. */
@OptIn(InternalKiteWebApi::class)
internal class Policies(private val window: Window, /** The policies of the page that started this worker, which hears what they forbid. */ private val isOfOwner: Boolean = false) {
    private val all = ArrayList<ContentPolicy>()
    private val page get() = window.page
    val isEmpty: Boolean get() = all.isEmpty()
    /** A header brought a policy, so the page cannot read nonces from the markup. */
    var hidesNonces = false; private set
    var upgrades = false; private set
    private var endpoints: Map<String, String> = emptyMap()
    /** The status of the answer that brought the document. */
    var status = 0

    fun clear() { all.clear(); hidesNonces = false; upgrades = false; endpoints = emptyMap(); status = 0; if (window.realm >= 0) guard() }
    private fun put(list: List<ContentPolicy>) {
        if (list.isEmpty()) return
        page.scripts.hasPolicies = true
        all.addAll(list); if (list.any { !it.isReport && "upgrade-insecure-requests" in it.directives }) upgrades = true
        if (isOfOwner) return
        if (window.workerKind.isEmpty() && list.any { !it.isReport && it.sources("style-src-attr") != null || it.isReport }) window.styles.tree.inlineGuard = { e, text -> allowsInline("style-src-attr", e, text, ContentPolicy.Inline.ATTRIBUTE) }
        guard()
    }
    /** The script engine asks only when a policy says something about it. */
    fun guard() { if (window.realm >= 0) window.call("guardEval", all.any { !it.allowsEval }) }
    fun headers(headers: List<Pair<String, String>>, url: String) {
        put(ContentPolicy.of(headers, url)); hidesNonces = all.isNotEmpty()
        headers.filter { it.first.equals("reporting-endpoints", true) }.forEach { h -> endpoints = endpoints + Regex("([a-zA-Z*][\\w.*-]*)\\s*=\\s*\"([^\"]*)\"").findAll(h.second).mapNotNull { m -> KiteUrl.parse(m.groupValues[2], url)?.let { m.groupValues[1] to it.href() } } }
    }
    /** A `<meta>` in the head. Some directives have no effect there. */
    fun meta(text: String) { put(ContentPolicy.parse(text.replace(',', ' ').split(';').filter { d -> d.trim().substringBefore(' ').lowercaseAscii() !in setOf("report-uri", "frame-ancestors", "sandbox") }.joinToString(";"), false, window.origin.takeIf { !it.isOpaque }?.toString() ?: window.url.href())) }
    fun inherit(from: Policies) { put(from.all); hidesNonces = from.hidesNonces; endpoints = from.endpoints; status = from.status }
    fun inherit(text: String) { put(ContentPolicy.read(text)); hidesNonces = all.isNotEmpty() }
    override fun toString(): String = ContentPolicy.write(all)

    fun allows(name: String, url: String, g: Guard? = null): Boolean {
        if (all.isEmpty()) return true
        val u = KiteUrl.parse(url) ?: return true
        var ok = true
        for (p in all.toList()) if (!p.allows(name, u, g?.nonce, g?.integrity, g?.isParserInserted == true)) { if (!p.isReport) ok = false; tell(p, name, address(u), g?.element) }
        return ok
    }
    fun allowsInline(name: String, e: KiteElement?, text: String, kind: ContentPolicy.Inline, isParserInserted: Boolean = true): Boolean {
        if (all.isEmpty()) return true
        val nonce = e?.let(::nonceOf)
        var ok = true
        for (p in all.toList()) if (!p.allowsInline(name, text, nonce, kind, isParserInserted)) { if (!p.isReport) ok = false; tell(p, name, "inline", e, text.take(40).takeIf { p.quotes(name) }) }
        return ok
    }
    fun allowsEval(code: String): Boolean {
        var ok = true
        for (p in all.toList()) if (!p.allowsEval) { if (!p.isReport) ok = false; tell(p, "script-src", "eval", null, code.take(40).takeIf { p.quotes("script-src") }) }
        return ok
    }

    /** What the host checks redirects with. */
    fun rules(name: String, g: Guard?): String = if (all.isEmpty()) "" else (if (name == "frame-src" && upgrades) "U\n" else "") + all.withIndex().mapNotNull { (i, p) -> p.hop(name, g?.nonce, g?.integrity, g?.isParserInserted == true)?.let { "$i $it" } }.joinToString("\n")
    /** The host found that a redirect broke the policies with these numbers. */
    fun broken(numbers: String, name: String, url: String, g: Guard?) { val u = KiteUrl.parse(url) ?: return; for (n in numbers.split(',')) all.getOrNull(n.toIntOrNull() ?: continue)?.let { tell(it, name, address(u), g?.element) } }

    private fun address(u: KiteUrl): String = when (u.scheme) { "http", "https", "app" -> u.href(true); "ws" -> "http" + u.href(true).substring(2); "wss" -> "https" + u.href(true).substring(3); else -> u.scheme }

    /** A worker found that something breaks a policy of this window. */
    fun toldBy(text: String) { val (n, name, url) = text.split('\n', limit = 3).also { if (it.size < 3) return }; all.getOrNull(n.toIntOrNull() ?: return)?.let { tell(it, name, url, null) } }

    private fun tell(p: ContentPolicy, name: String, blocked: String, e: KiteElement?, sample: String? = null) {
        if (isOfOwner) { page.workers.toOwner("csp", "${all.indexOf(p)}\n$name\n$blocked"); return }
        val place = if (page.entry != null && window.realm >= 0) (window.call("place") as? String)?.split('\n').orEmpty() else emptyList()
        val line = place.getOrNull(1)?.toIntOrNull() ?: 0; val column = place.getOrNull(2)?.toIntOrNull() ?: 0
        val file = place.getOrNull(0)?.takeIf { it.isNotEmpty() }?.let { KiteUrl.parse(it) }?.let(::address).orEmpty()
        val own = address(window.url); val mode = if (p.isReport) "report" else "enforce"; val from = window.referrer
        val isScript = name.startsWith("script") || name.startsWith("style")
        page.console(window, if (p.isReport) "warn" else "error", "The content security policy of the page ${if (p.isReport) "would refuse" else "refuses"} ${if (blocked == "inline") "a piece of ${if (isScript && name[1] == 't') "style" else "script"} in the page" else blocked} by its directive $name: ${p.text}")
        page.loop.post {
            if (window.isClosed) return@post
            val target: Any = if (window.workerKind.isNotEmpty()) window else if (e != null && e.isConnected && e.ownerDocument === window.document) e else window.document
            window.fire(target, "securitypolicyviolation", "SecurityPolicyViolationEvent",
                "{\"bubbles\":true,\"composed\":true,\"documentURI\":${json(own)},\"referrer\":${json(from)},\"blockedURI\":${json(blocked)},\"violatedDirective\":\"$name\",\"effectiveDirective\":\"$name\",\"originalPolicy\":${json(p.text)},\"sourceFile\":${json(file)},\"sample\":${json(sample.orEmpty())},\"disposition\":\"$mode\",\"statusCode\":$status,\"lineNumber\":$line,\"columnNumber\":$column}")
            val common = "\"documentURL\":${json(own)},\"referrer\":${json(from)},\"blockedURL\":${json(blocked)},\"effectiveDirective\":\"$name\",\"originalPolicy\":${json(p.text)},\"sourceFile\":${if (file.isEmpty()) "null" else json(file)},\"sample\":${json(sample.orEmpty())},\"disposition\":\"$mode\",\"statusCode\":$status,\"lineNumber\":${if (file.isEmpty()) "null" else line},\"columnNumber\":${if (file.isEmpty()) "null" else column}"
            if (window.realm >= 0) window.call("reported", "csp-violation", own, ScriptJson("{$common}"))
            val to = p.directives["report-to"]?.firstOrNull()?.let { endpoints[it] }
            if (to != null) { send(to, "application/reports+json", "[{\"type\":\"csp-violation\",\"age\":0,\"url\":${json(own)},\"user_agent\":${json(page.options.userAgent)},\"body\":{$common}}]"); return@post }
            for (x in p.directives["report-uri"].orEmpty()) KiteUrl.parse(x, page.baseOf(window.document))?.let { send(it.href(), "application/csp-report",
                "{\"csp-report\":{\"document-uri\":${json(own)},\"referrer\":${json(from)},\"violated-directive\":\"$name\",\"effective-directive\":\"$name\",\"original-policy\":${json(p.text)},\"disposition\":\"$mode\",\"blocked-uri\":${json(blocked)},\"line-number\":$line,\"column-number\":$column,\"source-file\":${json(file)},\"status-code\":$status,\"script-sample\":${json(sample.orEmpty())}}}") }
        }
    }
    private fun send(url: String, type: String, body: String) { page.loads.request(url, "report", object : Loads.Listener { override fun end(error: String?) {} }, "POST", listOf("Content-Type" to type), WebEncoding.utf8Encode(body), "no-cors", "same-origin", window = window) }

    companion object {
        /** The nonce of an element, unless markup that somebody smuggled in may have swallowed it. */
        fun nonceOf(e: KiteElement): String? {
            val n = e.moreOrNull?.nonce ?: e.attribute("nonce") ?: return null
            return n.takeIf { e.attributes.none { a -> listOf(a.localName, a.value).any { it.contains("<script", true) || it.contains("<style", true) || it.contains("<link", true) } } }
        }
        /** The directive that rules over what a request is for. */
        fun directive(destination: String): String? = when (destination) {
            "", "json" -> "connect-src"; "script" -> "script-src-elem"; "style" -> "style-src-elem"; "image" -> "img-src"; "font" -> "font-src"; "video", "audio", "track" -> "media-src"; "object", "embed" -> "object-src"; "manifest" -> "manifest-src"; else -> null
        }
    }
}
