package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.script.*

/** Finds the scripts of a page and runs them in their order. */
@OptIn(InternalKiteWebApi::class)
internal class Scripts(private val page: Page) {
    /** A script that is on its way. */
    class Pending(val window: Window, val element: KiteElement, val type: Type, val address: String) {
        var isReady = false
        var text: String? = null
        var module: Module? = null
        var isInline = false
    }

    enum class Type { CLASSIC, MODULE, IMPORT_MAP, NONE }

    /** The scripts of one window that wait. */
    class Waiting {
        var parserBlocking: Pending? = null
        val deferred = ArrayDeque<Pending>()
        val inOrder = ArrayDeque<Pending>()
    }

    fun typeOf(e: KiteElement): Type {
        val type = e.attribute("type")
        val language = e.attribute("language")
        val name = when {
            type != null && type.isEmpty() || type == null && language.isNullOrEmpty() -> "text/javascript"
            type != null -> type.trim()
            else -> "text/$language"
        }.lowercaseAscii()
        return when {
            name in JAVASCRIPT -> Type.CLASSIC
            name == "module" -> Type.MODULE
            name == "importmap" -> Type.IMPORT_MAP
            else -> Type.NONE
        }
    }

    private fun windowOf(e: KiteNode): Window? = page.windows.firstOrNull { it.document === e.ownerDocument }

    /** The parser has read a script element to its end. True makes the parser wait. */
    fun fromParser(window: Window, e: KiteElement): Boolean {
        e.isParserInserted = false
        prepare(e, byParser = true)
        return window.waiting.parserBlocking != null
    }

    fun inserted(node: KiteNode) {
        if (node is KiteElement && node.firstChild == null) { if (node.localName == "script" && !node.isParserInserted) prepare(node, false) else if (node.isFrame) page.frames.added(node); return }
        if (node.firstChild == null) return
        val found = ArrayList<KiteElement>()
        forEachShadowIncluding(node) { if (it is KiteElement && it.localName == "script" && (it.isHtml || it.isSvg) && !it.isParserInserted || it is KiteElement && it.isFrame) found.add(it) }
        for (e in found) if (e.isFrame) page.frames.added(e) else prepare(e, false)
    }

    fun childrenChanged(e: KiteElement) { if (e.isConnected && !e.isParserInserted) prepare(e, false) }
    fun attributeChanged(e: KiteElement, name: String, old: String?, new: String?) {
        if (name == "src" && old == null && new != null && e.isHtml("script") && e.isConnected && !e.isParserInserted) prepare(e, false)
    }

    private fun prepare(e: KiteElement, byParser: Boolean) {
        if (e.isAlreadyStarted || !e.isConnected) return
        val window = windowOf(e) ?: return
        val src = e.attribute("src") ?: if (e.isSvg) e.attribute("href") ?: e.getAttributeNS(Namespaces.XLINK, "href") else null
        val text = childText(e)
        if (src == null && text.isEmpty()) return
        val type = typeOf(e)
        if (type == Type.NONE) return
        if (!page.scriptsAllowed || !window.runsScripts) return
        e.isAlreadyStarted = true
        if (type == Type.CLASSIC && e.attribute("nomodule") != null) return
        if (src == null && !inlineAllowed(window, e, text)) return
        if (type == Type.IMPORT_MAP) { if (src == null) importMap(window, text); return }
        // Scripts that a script made count as async until it says `async = false`.
        val isAsync = e.attribute("async") != null || !byParser && e.more.value != "in-order"
        val isDeferred = e.attribute("defer") != null

        if (src == null) {
            val p = Pending(window, e, type, window.document.url).also { it.isInline = true }
            if (type == Type.CLASSIC) { p.text = text; if (byParser && window.styles.blocking > 0) { p.isReady = true; window.waiting.parserBlocking = p } else run(p); return }
            queue(p, isAsync, true, byParser)
            loadInline(p, text)
            return
        }
        val address = src.takeIf { it.isNotEmpty() }?.let { page.resolve(e.ownerDocument, it) }
        if (address == null) { page.loop.post { window.fire(e, "error") }; return }
        val p = Pending(window, e, type, address)
        queue(p, isAsync, isDeferred || type == Type.MODULE, byParser)
        if (type == Type.MODULE) {
            graph(window, address, e.attribute("crossorigin")) { m -> p.module = m; ready(p) }
        } else {
            val cors = e.attribute("crossorigin")
            page.loads.whole(window, address, "script", mode = if (cors != null) "cors" else "no-cors", credentials = if (cors == null || cors == "use-credentials") "include" else "same-origin") { a ->
                if (a.ok) p.text = decodeScript(a, e.attribute("charset") ?: window.document.encoding)
                ready(p)
            }
        }
    }

    fun decodeScript(a: Answered, fallback: String): String = WebEncoding.decode(a.body, a.mime?.parameters?.get("charset")?.let { WebEncoding.forLabel(it) } ?: WebEncoding.forLabel(fallback) ?: "UTF-8")

    fun inlineAllowed(window: Window, e: KiteElement?, text: String): Boolean = page.scriptsAllowed && window.policy.allowsInline(e, text)

    private fun queue(p: Pending, isAsync: Boolean, isDeferred: Boolean, byParser: Boolean) {
        val q = p.window.waiting
        when {
            isAsync -> Unit
            !byParser -> q.inOrder.addLast(p)
            isDeferred -> q.deferred.addLast(p)
            else -> q.parserBlocking = p
        }
    }

    private fun ready(p: Pending) {
        p.isReady = true
        val q = p.window.waiting
        when {
            p === q.parserBlocking -> p.window.pump()
            p in q.deferred -> if (p.window.parser == null) afterParsing(p.window)
            p in q.inOrder -> while (q.inOrder.firstOrNull()?.isReady == true) run(q.inOrder.removeFirst())
            else -> run(p)
        }
    }

    /** Runs the script that the parser waits for. False when it is still on its way. */
    fun runBlocking(window: Window): Boolean {
        val p = window.waiting.parserBlocking ?: return true
        if (!p.isReady || window.styles.blocking > 0) return false
        window.waiting.parserBlocking = null
        run(p)
        return true
    }

    /** The last sheet that a script waited for is here. */
    fun stylesArrived(window: Window) { if (window.styles.blocking > 0 || window.isClosed) return; if (window.waiting.parserBlocking?.isReady == true) window.pump() else if (window.parser == null && window.readyState != "loading") afterParsing(window) }

    fun afterParsing(window: Window) {
        val deferred = window.waiting.deferred
        while (deferred.isNotEmpty()) {
            if (!deferred.first().isReady || window.styles.blocking > 0) return
            run(deferred.removeFirst())
        }
        window.contentIsLoaded()
    }

    private fun run(p: Pending) {
        val w = p.window
        if (w.isClosed || p.element.ownerDocument !== w.document) return
        if (p.type == Type.CLASSIC) {
            val text = p.text
            if (text == null) { w.fire(p.element, "error"); return }
            val before = w.currentScript
            w.currentScript = p.element.takeIf { it.root !is KiteShadowRoot }
            val line = if (p.isInline) 1 else 1
            page.script(w) { e -> e.drop(e.evaluate(w.realm, text, p.address, line)) }
            w.currentScript = before
        } else {
            val m = p.module
            if (m == null || m.failed) { m?.error?.let { w.report(it) }; w.fire(p.element, "error"); return }
            page.script(w) { e -> w.callInside("moduleRan", runModule(e, m)) }
        }
        if (!p.isInline || p.type == Type.MODULE) w.fire(p.element, "load")
    }

    // ---- Modules ----

    /** One module of a window. */
    class Module(val window: Window, val address: String) {
        var handle: ScriptHandle? = null
        var imports: List<Module> = emptyList()
        var error: Any? = null
        var failed = false
        var isLoaded = false
        val waiting = ArrayList<() -> Unit>()
        var result: Any? = null
        var hasRun = false
    }

    private val maps = HashMap<Pair<Window, String>, Module>()
    private var imports = HashMap<Window, ImportMap>()

    private fun importMap(window: Window, text: String) {
        val w = window
        val map = imports.getOrPut(w) { ImportMap() }
        val parsed = w.call("parseImportMap", text)
        // Pairs of scope, name and address.
        if (parsed is String) {
            val lines = parsed.split('\n').filter { it.isNotEmpty() }
            for (line in lines) {
                val (scope, name, target) = line.split('\t')
                val base = page.baseOf(w.document)
                val scopeAddress = if (scope.isEmpty()) "" else KiteUrl.parse(scope, base)?.href() ?: continue
                map.add(scopeAddress, addressLike(name, base) ?: name, addressLike(target, base) ?: continue)
            }
        }
    }

    private class ImportMap {
        private val scopes = HashMap<String, HashMap<String, String>>()
        fun add(scope: String, name: String, target: String) { scopes.getOrPut(scope) { HashMap() }.getOrPut(name) { target } }
        fun find(base: String, name: String): String? {
            for (scope in scopes.keys.filter { it.isNotEmpty() && (it == base || it.endsWith("/") && base.startsWith(it)) }.sortedByDescending { it.length } + "") {
                val map = scopes[scope] ?: continue
                map[name]?.let { return it }
                val prefix = map.keys.filter { it.endsWith("/") && name.startsWith(it) }.maxByOrNull { it.length } ?: continue
                return KiteUrl.parse(name.substring(prefix.length), map.getValue(prefix))?.href()
            }
            return null
        }
    }

    private fun addressLike(name: String, base: String): String? =
        if (name.startsWith("/") || name.startsWith("./") || name.startsWith("../")) KiteUrl.parse(name, base)?.href() else KiteUrl.parse(name)?.href()

    fun resolveModule(realm: Int, base: String, specifier: String): String {
        val w = page.windows.firstOrNull { it.realm == realm } ?: page.top!!
        val from = if (KiteUrl.parse(base) != null) base else page.baseOf(w.document)
        val address = addressLike(specifier, from)
        return imports[w]?.find(from, address ?: specifier) ?: address
            ?: throw ScriptError("TypeError", "Failed to resolve module specifier \"$specifier\". Relative references must start with either \"/\", \"./\", or \"../\".")
    }

    private var inlineCount = 0

    private fun loadInline(p: Pending, text: String) {
        // Two inline modules of one page need different names.
        val m = Module(p.window, p.address + if (inlineCount++ == 0) "" else "#module$inlineCount")
        page.loads.let { }
        compile(m, text)
        page.loop.post { whenLoaded(m, HashSet()) { p.module = m; ready(p) } }
    }

    private fun compile(m: Module, text: String) {
        val e = page.engine ?: return
        try {
            val c = e.compileModule(m.window.realm, text, m.address)
            m.handle = c.handle
            (e.moduleMeta(m.window.realm, c.handle) as? ScriptHandle)?.let { e.call(m.window.realm, m.window.function("meta"), Undefined, it, m.address.substringBefore("#module")); e.drop(it) }
            m.imports = c.imports.map { (name, type) ->
                val address = try { resolveModule(m.window.realm, m.address, name) } catch (t: ScriptError) {
                    m.failed = true
                    m.error = e.call(m.window.realm, m.window.function("importFailed"), Undefined, 0.0, t.message, false)
                    return@map Module(m.window, name).also { it.isLoaded = true; it.failed = true }
                }
                fetch(m.window, address, type)
            }
        } catch (t: ScriptThrow) { m.failed = true; m.error = t.value } catch (t: CageEnded) { m.failed = true }
        m.isLoaded = true
        val list = m.waiting.toList()
        m.waiting.clear()
        list.forEach { it() }
    }

    private fun fetch(window: Window, address: String, type: String?): Module = maps.getOrPut(window to address + "|" + type.orEmpty()) {
        Module(window, address).also { m ->
            page.loads.whole(window, address, if (type == "json") "json" else "script", blocks = false, mode = "cors", credentials = "same-origin") { a ->
                if (!a.ok) { m.failed = true; m.isLoaded = true; val list = m.waiting.toList(); m.waiting.clear(); list.forEach { it() } }
                else {
                    val text = WebEncoding.decode(a.body, "UTF-8")
                    compile(m, if (type == "json") "export default JSON.parse(${json(text)});" else text)
                }
            }
        }
    }

    /** Calls [done] when [m] and all that it imports are there. */
    private fun whenLoaded(m: Module, seen: HashSet<Module>, done: () -> Unit) {
        if (!seen.add(m)) { done(); return }
        if (!m.isLoaded) { m.waiting.add { seen.remove(m); whenLoaded(m, seen, done) }; return }
        var open = m.imports.size
        if (open == 0) { done(); return }
        for (i in m.imports) whenLoaded(i, seen) { if (--open == 0) { m.imports.firstOrNull { it.failed }?.let { m.failed = true; if (m.error == null) m.error = it.error }; done() } }
    }

    private fun graph(window: Window, address: String, @Suppress("UNUSED_PARAMETER") cors: String?, done: (Module?) -> Unit) {
        run {
            window.blockLoad++
            val release = { window.blockLoad-- }
            val m = fetch(window, address, null)
            whenLoaded(m, HashSet()) { release(); done(m); window.checkLoaded() }
        }
    }

    /** Runs the module that a worker begins with. */
    fun worker(window: Window, address: String, source: String?, done: (Boolean) -> Unit) {
        fun run(m: Module?) {
            if (m == null || m.failed) { m?.error?.let { page.console(window, "error", page.engine?.string(window.realm, it).orEmpty()) }; done(false); return }
            page.script(window) { e -> window.callInside("moduleRan", runModule(e, m)) }; done(true)
        }
        if (source == null) { graph(window, address, null, ::run); return }
        val m = Module(window, address); compile(m, source)
        page.loop.post { whenLoaded(m, HashSet()) { run(m) } }
    }

    private fun runModule(e: ScriptEngine, m: Module): Any? {
        if (m.hasRun) return m.result
        m.hasRun = true
        m.result = e.runModule(m.window.realm, m.handle!!)
        return m.result
    }

    fun dynamicImport(realm: Int, token: Int, base: String, specifier: String, attributes: ScriptHandle) {
        val w = page.windows.firstOrNull { it.realm == realm } ?: page.top!!
        val e = page.engine!!
        val type = try { (e.get(realm, attributes, "type") as? String) } catch (_: ScriptThrow) { null }
        e.drop(attributes)
        val address = try { resolveModule(realm, base, specifier) } catch (error: ScriptError) {
            page.loop.post { page.script(w) { w.callInside("importFailed", token.toDouble(), error.message, false).let { f -> e.finishImport(realm, token, f, true); e.drop(f) } } }
            return
        }
        val m = fetch(w, address, type)
        page.loop.post {
            whenLoaded(m, HashSet()) {
                page.script(w) {
                    if (m.failed) {
                        val f = m.error ?: w.callInside("importFailed", token.toDouble(), "Failed to fetch dynamically imported module: $address", true)
                        e.finishImport(realm, token, f, true)
                    } else {
                        val promise = runModule(e, m)
                        val space = e.moduleNamespace(realm, m.handle!!)
                        e.finishImport(realm, token, w.callInside("importAfter", promise, space), false)
                        e.drop(space)
                    }
                }
            }
        }
    }

    // ---- Promises that nobody handled ----

    private class Rejection(val realm: Int, val promise: ScriptHandle, val reason: ScriptHandle)
    private val rejections = ArrayList<Rejection>()

    fun rejection(realm: Int, promise: ScriptHandle, reason: ScriptHandle, handled: Boolean) {
        val e = page.engine!!
        if (!handled) { rejections.add(Rejection(realm, promise, reason)); return }
        // The two handles are of the same promise when the script says so, and the list is short.
        val w = page.windows.firstOrNull { it.realm == realm } ?: page.top!!
        val at = rejections.indexOfFirst { w.callInside("same", it.promise, promise) == true }
        if (at >= 0) rejections.removeAt(at).let { e.drop(it.promise); e.drop(it.reason) }
        else page.loop.post { w.call("rejection", "rejectionhandled", promise, reason); e.drop(promise); e.drop(reason) }
    }

    fun reportRejections() {
        if (rejections.isEmpty()) return
        val list = rejections.toList()
        rejections.clear()
        page.loop.post {
            for (r in list) {
                val w = page.windows.firstOrNull { it.realm == r.realm } ?: continue
                w.call("rejection", "unhandledrejection", r.promise, r.reason)
                page.engine?.let { it.drop(r.promise); it.drop(r.reason) }
            }
        }
    }

    companion object {
        val JAVASCRIPT = ("application/ecmascript application/javascript application/x-ecmascript application/x-javascript text/ecmascript text/javascript text/javascript1.0 text/javascript1.1 " +
            "text/javascript1.2 text/javascript1.3 text/javascript1.4 text/javascript1.5 text/jscript text/livescript text/x-ecmascript text/x-javascript").split(' ').toSet()

        fun childText(e: KiteElement): String = e.children.filterIsInstance<KiteText>().joinToString("") { it.data }
    }
}

/** What the content security policy of a document lets scripts do. */
@OptIn(InternalKiteWebApi::class)
internal class Policy {
    private val scripts = ArrayList<List<String>>()
    private val styles = ArrayList<List<String>>()
    private val images = ArrayList<List<String>>()
    private val fonts = ArrayList<List<String>>()
    private val media = ArrayList<List<String>>()
    private val workers = ArrayList<List<String>>()

    /** Adds the policy of a header or a `<meta>`. */
    fun add(text: String) {
        for (policy in text.split(',')) {
            val directives = policy.split(';').map { it.trim().split(Regex("\\s+")) }.filter { it[0].isNotEmpty() }.associate { it[0].lowercase() to it.drop(1) }
            (directives["script-src"] ?: directives["default-src"])?.let { scripts.add(it) }
            (directives["style-src"] ?: directives["default-src"])?.let { styles.add(it) }
            (directives["img-src"] ?: directives["default-src"])?.let { images.add(it) }
            (directives["worker-src"] ?: directives["child-src"] ?: directives["script-src"] ?: directives["default-src"])?.let { workers.add(it) }
            (directives["media-src"] ?: directives["default-src"])?.let { media.add(it) }
            (directives["font-src"] ?: directives["default-src"])?.let { fonts.add(it) }
        }
    }

    fun allowsImage(window: Window, url: String): Boolean = images.all { from(window, it, url) }
    fun allowsWorker(window: Window, url: String): Boolean = workers.all { from(window, it, url) }
    fun allowsScript(window: Window, url: String): Boolean = scripts.all { from(window, it, url) }
    fun allowsMedia(window: Window, url: String): Boolean = media.all { from(window, it, url) }
    fun allowsFont(window: Window, url: String): Boolean = fonts.all { from(window, it, url) }

    /** Whether one of the sources in [list] covers [url]. */
    private fun from(window: Window, list: List<String>, url: String): Boolean {
        val u = KiteUrl.parse(url) ?: return false
        val own = KiteUrl.parse(window.document.url)
        fun scheme(a: String?, b: String) = a == null || a == b || a == "http" && b == "https"
        return list.any { s ->
            val t = s.lowercase()
            when {
                t == "'none'" -> false
                t == "'self'" -> KiteOrigin.of(u).toString() == window.origin.toString()
                t == "*" -> u.scheme in setOf("http", "https", "ws", "wss") || u.scheme == own?.scheme
                t.startsWith("'") -> false
                t.endsWith(":") -> scheme(t.dropLast(1), u.scheme)
                else -> {
                    val name = t.substringBefore("://", "").ifEmpty { null }
                    val rest = t.substringAfter("://")
                    val place = rest.substringBefore('/'); val path = rest.substring(place.length)
                    val host = place.substringBefore(':'); val port = place.substringAfter(':', "")
                    val at = u.hostname.lowercase()
                    scheme(name ?: own?.scheme, u.scheme) && (if (host.startsWith("*.")) at.endsWith(host.substring(1)) else at == host) &&
                        (port == "*" || port == u.portString || port.isEmpty() && u.portString.isEmpty()) &&
                        (path.isEmpty() || path == "/" || if (path.endsWith("/")) u.pathname.startsWith(path) else u.pathname == path)
                }
            }
        }
    }

    fun allowsInlineStyle(e: KiteElement?, text: String): Boolean = allows(styles, e, text)
    fun allowsInline(e: KiteElement?, text: String): Boolean = allows(scripts, e, text)
    private fun allows(all: List<List<String>>, e: KiteElement?, @Suppress("UNUSED_PARAMETER") text: String): Boolean = all.all { list ->
        val nonce = e?.attribute("nonce")
        val strict = list.any { it.startsWith("'nonce-") || it.startsWith("'sha") }
        if (nonce != null && "'nonce-$nonce'" in list) true else "'unsafe-inline'" in list && !strict
    }

    val allowsEval: Boolean get() = scripts.all { "'unsafe-eval'" in it }
}

/** Whether an element holds a page of its own. */
@OptIn(InternalKiteWebApi::class)
internal val KiteElement.isFrame: Boolean get() = isHtml && (localName == "iframe" || localName == "frame")
