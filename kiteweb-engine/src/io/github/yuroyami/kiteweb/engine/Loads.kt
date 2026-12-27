package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.protocol.*
import io.github.yuroyami.kiteweb.script.*

/** An answer of the network. */
@OptIn(InternalKiteWebApi::class)
internal class Answered(val url: String, val status: Int, val statusText: String, val headers: List<Pair<String, String>>, val kind: String, val body: ByteArray, val error: String?) {
    val ok: Boolean get() = error == null && (status in 200..299 || status == 0)
    fun header(name: String): String? = headers.filter { it.first.equals(name, ignoreCase = true) }.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.second }
    val mime: MimeType? get() = header("content-type")?.let { MimeType.parse(it) }
}

/** What a page asks of the network. */
@OptIn(InternalKiteWebApi::class)
internal class Loads(private val page: Page) {
    /** Listens to one request. */
    interface Listener {
        fun start(m: ToPage.ResponseStart) {}
        fun data(bytes: ByteArray) {}
        fun end(error: String?)
    }

    private val open = HashMap<Int, Listener>()
    /** Hears which policies a redirect broke. */
    private val judged = HashMap<Int, (String) -> Unit>()
    private var lastId = 0

    fun request(url: String, destination: String, listener: Listener, method: String = "GET", headers: List<Pair<String, String>> = emptyList(), body: ByteArray? = null,
                mode: String = "no-cors", credentials: String = "include", cache: String = "default", redirect: String = "follow", window: Window = page.top!!, guard: Guard? = null, isXhr: Boolean = false): Int {
        val id = ++lastId
        open[id] = timed(url, destination, listener, window, guard, isXhr)
        val target = KiteUrl.parse(url)
        // The modules that a worker begins with count for the page that started it.
        val owner = window.ownerPolicy
        val policy = owner ?: window.policy
        val directive = if (owner != null && (destination == "script" || destination == "json" || destination == "worker")) "worker-src" else Policies.directive(destination)
        // Pictures, fonts and films were asked for before they came here.
        if (directive != null && destination !in ASKED && !(destination == "worker") && !policy.allows(directive, url, guard)) { page.loop.post { open.remove(id)?.end("!The content security policy does not allow $url.") }; return id }
        if (policy.upgrades && target?.scheme == "http" && destination != "document" && destination != "report") target.scheme = "https"
        if (target?.scheme == "data") { page.loop.post { data(id, url) }; return id }
        if (target?.scheme == "blob") {
            page.loop.post {
                val l = open.remove(id) ?: return@post
                val b = page.blobs[target.href(true)]
                if (b == null) { l.end("The blob is gone."); return@post }
                l.start(ToPage.ResponseStart(id, url, 200, "OK", listOf("Content-Type" to b.first, "Content-Length" to b.second.size.toString()), "basic")); l.data(b.second); l.end(null)
            }
            return id
        }
        var rules = if (directive == null) "" else policy.rules(directive, guard)
        if (destination == "document") window.parent?.let { rules = it.policy.rules("frame-src", null) }
        if (policy.upgrades && destination != "document" && destination != "report") rules = "U" + if (rules.isEmpty()) "" else "\n$rules"
        guard?.integrity?.takeIf { it.isNotBlank() }?.let { rules += (if (rules.isEmpty()) "" else "\n") + "I " + it.replace('\n', ' ') }
        if (rules.isNotEmpty()) judged[id] = { numbers -> if (directive != null) policy.broken(numbers, directive, url, guard) else window.parent?.policy?.broken(numbers, "frame-src", url, Guard(window.frame)) }
        page.host.send(FromPage.Request(id, method, target?.href() ?: url, headers, body, destination, mode, credentials, cache, redirect, window.url.href(true), window.origin.toString(), rules))
        return id
    }

    /** Notes for `performance` how long a request took. */
    private fun timed(url: String, destination: String, listener: Listener, window: Window, guard: Guard?, isXhr: Boolean): Listener {
        if (window.realm < 0 || destination == "report" || !url.startsWith("http")) return listener
        val start = page.now(); var first = 0.0; var size = 0L; var head: ToPage.ResponseStart? = null
        val name = KiteUrl.parse(url)?.href(true) ?: return listener
        return object : Listener {
            override fun start(m: ToPage.ResponseStart) { first = page.now(); head = m; listener.start(if (m.headers.none { it.first.startsWith(":") }) m else ToPage.ResponseStart(m.id, m.url, m.status, m.statusText, m.headers.filter { !it.first.startsWith(":") }, m.kind)) }
            override fun data(bytes: ByteArray) { size += bytes.size; listener.data(bytes) }
            override fun end(error: String?) {
                val h = head; val now = page.now()
                if (error == null || !error.startsWith("!")) {
                    fun header(n: String) = h?.headers?.firstOrNull { it.first.equals(n, true) }?.second
                    val isOwn = h != null && KiteUrl.parse(h.url)?.let { KiteOrigin.of(it) } == window.origin && KiteUrl.parse(name)?.let { KiteOrigin.of(it) } == window.origin
                    val flags = (if (h != null && (isOwn || destination == "document" || header(":timing") != null)) 1 else 0) + (if (h != null && (isOwn || h.kind == "cors")) 2 else 0) + if (guard?.isParserInserted == true && guard.element?.attribute("async") == null && guard.element?.attribute("defer") == null || destination == "style") 4 else 0
                    val by = when (destination) { "" -> if (isXhr) "xmlhttprequest" else "fetch"; "document" -> "navigation"; "style" -> "link"; "image" -> guard?.element?.localName ?: "img"; "font" -> "css"; else -> guard?.element?.localName ?: destination }
                    val type = header("content-type")?.let { MimeType.parse(it)?.essence }.orEmpty()
                    val entry = "[${json(name)},${json(if (guard?.element?.isHtml("link") == true) "link" else by)},$start,${if (first == 0.0) now else first},$now,$size,${h?.status ?: 0},${json(type)},0,$flags,${json(header("server-timing").orEmpty())}]"
                    if (destination == "document") { window.times[6] = first; window.times[7] = now; window.documentTiming = entry.replaceFirst(",$start,", ",0,"); window.parent?.let { p -> p.loaded(entry.replaceFirst("\"navigation\"", "\"iframe\"")) } } else window.loaded(entry)
                }
                listener.end(error)
            }
        }
    }

    fun cancel(id: Int) { if (open.remove(id) != null) page.host.send(FromPage.Cancel(id)) }

    private fun data(id: Int, url: String) {
        val l = open.remove(id) ?: return
        val parsed = dataUrl(url)
        if (parsed == null) { l.end("The data URL is broken."); return }
        l.start(ToPage.ResponseStart(id, url, 200, "OK", listOf("Content-Type" to parsed.first), "basic"))
        l.data(parsed.second)
        l.end(null)
    }

    fun receive(m: ToPage) {
        when (m) {
            is ToPage.ResponseStart -> page.loop.post {
                val b = if (m.id in judged) m.headers.firstOrNull { it.first == ":csp" } else null
                if (b != null) judged[m.id]?.invoke(b.second)
                open[m.id]?.start(if (b == null) m else ToPage.ResponseStart(m.id, m.url, m.status, m.statusText, m.headers - b, m.kind))
            }
            is ToPage.ResponseData -> page.loop.post { open[m.id]?.data(m.bytes) }
            is ToPage.ResponseEnd -> page.loop.post {
                val j = judged.remove(m.id); val e = m.error
                if (e != null && e.startsWith("!#")) j?.invoke(e.substring(2))
                open.remove(m.id)?.end(if (e != null && e.startsWith("!#")) "!The content security policy does not allow the redirect." else e)
            }
            else -> Unit
        }
    }

    /** Loads the whole of something. [window]'s `load` event waits for it when [blocks]. */
    fun whole(window: Window, url: String, destination: String, blocks: Boolean = true, mode: String = "no-cors", credentials: String = "include", headers: List<Pair<String, String>> = emptyList(), guard: Guard? = null, done: (Answered) -> Unit): Int {
        if (blocks) window.blockLoad++
        return request(url, destination, object : Listener {
            private var head: ToPage.ResponseStart? = null
            private val parts = ArrayList<ByteArray>()
            private var size = 0
            override fun start(m: ToPage.ResponseStart) { head = m }
            override fun data(bytes: ByteArray) { parts.add(bytes); size += bytes.size }
            override fun end(error: String?) {
                val all = ByteArray(size)
                var at = 0
                for (p in parts) { p.copyInto(all, at); at += p.size }
                val h = head
                try {
                    done(Answered(h?.url ?: url, h?.status ?: 0, h?.statusText.orEmpty(), h?.headers.orEmpty(), h?.kind.orEmpty(), all, error ?: if (h == null) "No answer." else null))
                } finally {
                    if (blocks) { window.blockLoad--; window.checkLoaded() }
                }
            }
        }, mode = mode, credentials = credentials, headers = headers, window = window, guard = guard)
    }

    /** Loads the document of a window and gives it to the parser as it comes. */
    fun document(window: Window, url: String, method: String = "GET", body: ByteArray? = null, mime: String = "") {
        request(url, "document", object : Listener {
            private var decoder: WebDecoder? = null
            private var charset: String? = null
            private var waiting = ByteArray(0)
            private var type = "text/html"

            override fun start(m: ToPage.ResponseStart) {
                window.redirected(m.url)
                window.policy.status = m.status; window.policy.headers(m.headers, m.url)
                val mime = m.headers.firstOrNull { it.first.equals("content-type", true) }?.let { MimeType.parse(it.second) }
                charset = mime?.parameters?.get("charset")
                type = mime?.essence ?: "text/html"
                window.contentType = type
                window.document.lastModified = m.headers.firstOrNull { it.first.equals("last-modified", true) }?.second.orEmpty()
            }

            override fun data(bytes: ByteArray) {
                if (decoder == null) {
                    waiting += bytes
                    if (waiting.size < 1024) return
                    decide()
                } else feed(bytes, false)
            }

            private fun decide() {
                val found = EncodingSniffer.sniff(waiting, charset)
                window.document.encoding = found.encoding
                decoder = WebDecoder(found.encoding, fatal = false, ignoreBom = false)
                val first = waiting
                waiting = ByteArray(0)
                if (type != "text/html" && !type.endsWith("xml")) window.feed("<!DOCTYPE html><html><head><meta name=\"color-scheme\" content=\"light dark\"></head><body><pre style=\"word-wrap: break-word; white-space: pre-wrap;\">")
                feed(first, false)
            }

            private fun feed(bytes: ByteArray, last: Boolean) {
                val text = decoder!!.decode(bytes, flush = last).orEmpty()
                if (text.isEmpty()) return
                window.feed(if (type == "text/html" || type.endsWith("xml")) text else text.replace("&", "&amp;").replace("<", "&lt;"))
            }

            override fun end(error: String?) {
                // The server sent the frame on to a stranger.
                if (error != null && error.startsWith("!>")) { page.frames.strange(window, error.substring(2)); return }
                if (error != null && decoder == null && waiting.isEmpty()) {
                    page.console(window, "error", "Failed to load $url: $error")
                    window.feed("")
                } else {
                    if (decoder == null) decide()
                    feed(ByteArray(0), true)
                }
                window.finish()
            }
        }, mode = "navigate", window = window, method = method, body = body, headers = if (body != null) listOf("Content-Type" to mime) else emptyList())
    }

    companion object {
        private val ASKED = setOf("image", "font", "video", "audio")
        /** The type and the bytes of a `data:` address, or null. */
        fun dataUrl(url: String): Pair<String, ByteArray>? {
            val text = url.substringBefore('#').removePrefix("data:")
            val comma = text.indexOf(',')
            if (comma < 0) return null
            var type = text.substring(0, comma).trim()
            var bytes = KiteUrl.percentDecode(text.substring(comma + 1))
            val m = Regex(";\\s*base64$", RegexOption.IGNORE_CASE).find(type)
            if (m != null) {
                type = type.substring(0, m.range.first)
                val plain = WebEncoding.atob(CharArray(bytes.size) { (bytes[it].toInt() and 255).toChar() }.concatToString()) ?: return null
                bytes = ByteArray(plain.length) { plain[it].code.toByte() }
            }
            if (type.startsWith(";")) type = "text/plain$type"
            return (MimeType.parse(type)?.serialize() ?: "text/plain;charset=US-ASCII") to bytes
        }
    }
}
