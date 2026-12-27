package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.protocol.*
import io.github.yuroyami.kiteweb.script.*

/**
 * The frames of a page. A frame of the same origin is a window of this page and shares its script engine. A frame of another
 * origin never gets into this page: the host half opens a page of its own for it, with its own script engine, and the view
 * shows that page in the place of the frame. Here stays an empty window, and scripts get an object for it that can only
 * send messages.
 */
@OptIn(InternalKiteWebApi::class)
internal class Frames(private val page: Page) {
    private val windows = HashMap<KiteElement, Window>()

    fun windowOf(e: KiteElement): Window? = windows[e]
    val isEmpty: Boolean get() = windows.isEmpty()

    /** An iframe came into the page. Its window exists at once, and with an address it loads from there. */
    fun added(e: KiteElement) {
        if (!e.isConnected || e in windows) return
        val parent = page.windows.firstOrNull { it.document === e.ownerDocument } ?: return
        var depth = 0
        var up: Window? = parent
        while (up != null) { depth++; up = up.parent }
        if (depth > 10 || windows.size >= 200) return
        // Every frame has all of the web platform in it, about a megabyte. When there is no room for that, the element stays empty.
        if (page.scriptsAllowed) {
            val engine = page.requireEngine()
            val most = page.options.scriptMemory / 16 * 10
            if (engine.memoryUsed > most && page.deadWindows > 0) { page.letGoOfWindows(); engine.collect() }
            if (engine.memoryUsed > most) { page.console(parent, "error", "There is no memory left for one more frame."); return }
        }
        val w = blank(e, parent)
        windows[e] = w
        parent.children.add(w)
        load(e, w, isFirst = true)
    }

    private fun blank(e: KiteElement, parent: Window): Window {
        val w = Window(page, KiteDocument.parse("").also { it.url = "about:blank" }, e.attribute("name").orEmpty(), parent.url.href(true))
        w.parent = parent
        w.frame = e
        w.origin = parent.origin
        val sandbox = e.attribute("sandbox")?.lowercaseAscii()?.split(' ', '\t', '\n')
        if (sandbox != null) {
            if ("allow-same-origin" !in sandbox) w.origin = KiteOrigin.opaque()
            if ("allow-scripts" !in sandbox) w.runsScripts = false
        }
        w.isInitial = true
        w.readyState = "complete"
        page.windows.add(w)
        w.start()
        w.policy.inherit(parent.policy)
        return w
    }

    private fun load(e: KiteElement, w: Window, isFirst: Boolean) {
        val parent = w.parent!!
        val srcdoc = e.attribute("srcdoc")
        val address = if (srcdoc != null) "about:srcdoc" else e.attribute("src")?.takeIf { it.isNotBlank() }?.let { page.resolve(e.ownerDocument, it) } ?: "about:blank"
        if (address == "about:blank" && isFirst) { if (loop.depth > 0 || true) parent.fire(e, "load"); return }
        go(w, address, srcdoc)
    }

    private val loop get() = page.loop

    /** Shows [address] in the frame of [w]. */
    fun go(w: Window, address: String, html: String? = null, method: String = "GET", body: ByteArray? = null, mime: String = "") {
        val e = w.frame ?: return
        val parent = w.parent ?: return
        val target = KiteUrl.parse(address) ?: return
        var up: Window? = parent
        var same = 0
        while (up != null) { if (up.url.href(true) == target.href(true) && target.scheme != "about") same++; up = up.parent }
        if (same > 1) return
        val generation = ++w.navigation
        if (!w.isWaited) { w.isWaited = true; parent.blockLoad++ }
        loop.post {
            if (w.isClosed || w.navigation != generation) return@post
            if (target.scheme == "javascript") {
                if (!w.mayRun(target)) { w.release(); return@post }
                val r = page.script(w) { it.evaluate(w.realm, KiteUrl.utf8Decode(KiteUrl.percentDecode(address.removePrefix("javascript:"))), w.document.url) }
                if (r is String) fresh(w, "about:blank").load("about:blank", r) else w.release()
                return@post
            }
            if (target.scheme != "about" && !parent.policy.allows("frame-src", target.href(), Guard(e))) { strange(w, "about:blank"); return@post }
            if (parent.policy.upgrades && target.scheme == "http") target.scheme = "https"
            val isLocal = target.scheme == "about" || target.scheme == "data" || target.scheme == "blob"
            val stranger = target.scheme == "data" || !isLocal && KiteOrigin.of(target) != parent.origin || w.origin.isOpaque
            if (stranger) { strange(w, target.href(), html, method, body, mime); return@post }
            val next = fresh(w, target.href())
            if (html != null || target.scheme == "about") next.load(target.href(), html ?: "") else page.loads.document(next, target.href(), method, body, mime)
        }
    }

    /** Whether the page of [e] is in the host half. */
    fun isStrange(e: KiteElement): Boolean = strangers != 0 && (windows[e]?.link ?: 0) > 0
    /** The links of the frames that the view fills. */
    fun strange(): List<Pair<KiteElement, Int>> = if (strangers == 0) emptyList() else windows.entries.filter { it.value.link > 0 && it.key.isConnected }.map { it.key to it.value.link }
    private var strangers = 0

    /** Code of strangers never runs beside this page, so the host half opens [address] as a page of its own. */
    fun strange(w0: Window, address: String, html: String? = null, method: String = "GET", body: ByteArray? = null, mime: String = "") {
        val e = w0.frame ?: return; val parent = w0.parent ?: return
        if (!page.hasFrames) { page.host.send(FromPage.Feature("frame $address")); w0.origin = KiteOrigin.opaque(); w0.release(); parent.fire(e, "load"); return }
        val w = if (w0.isInitial) w0 else fresh(w0, "about:blank").also { it.isInitial = true; it.readyState = "complete" }
        w.origin = KiteOrigin.opaque()
        if (w.link == 0) {
            w.link = page.workers.newLink(parent); strangers++
            if (parent.realm >= 0) w.alias = parent.call("remoteFrame", w.link) as? ScriptHandle
            parent.geometry.layout.kindChanged(e); page.slots.again()
        }
        w.askedFor = address.substringBefore('#'); w.askedAt = page.now()
        val sandbox = e.attribute("sandbox")
        val words = listOf("url" to address, "html" to html, "name" to w.name, "sandbox" to sandbox, "base" to html?.let { page.baseOf(parent.document) }, "policy" to parent.policy.takeIf { !it.isEmpty && (html != null || !address.startsWith("http")) }?.toString(), "rules" to parent.policy.rules("frame-src", null).ifEmpty { null }, "method" to method, "mime" to mime, "size" to "${w.size.first} ${w.size.second}")
        page.host.send(FromPage.Worker(w.link, "frame", words.filter { it.second != null }.joinToString(",", "{", "}") { (k, v) -> "\"$k\":${json(v!!)}" }, body))
    }
    /** What the host says about the frame of [link]. False when it is no frame. */
    fun heard(link: Int, kind: String): Boolean {
        if (strangers == 0 || kind != "loaded" && kind != "closed") return false
        val w = windows.values.firstOrNull { it.link == link } ?: return false
        val e = w.frame ?: return true
        if (kind == "loaded" && w.askedFor.startsWith("http")) { w.parent?.loaded("[${json(w.askedFor)},\"iframe\",${w.askedAt},0,${page.now()},0,0,\"\",0,0,\"\"]"); w.askedFor = "" }
        if (w.isWaited || kind == "loaded") { w.release(); w.parent?.fire(e, "load") }
        return true
    }
    fun sized(w: Window) { if (w.link > 0) page.host.send(FromPage.Worker(w.link, "size", "${w.size.first} ${w.size.second}", null)) }
    /** The page in the host half ends. */
    private fun forsake(w: Window) {
        if (w.link == 0) return
        page.workers.send(w.link, "stop", "", null); w.link = 0; strangers--
        w.alias?.let { a -> w.alias = null; page.engine?.drop(a) }
        page.slots.again()
    }

    /** The first document of a frame keeps the window. Later ones get a new one. */
    private fun fresh(w: Window, address: String): Window {
        if (w.link > 0) { forsake(w); w.origin = w.parent!!.origin; w.frame?.let { w.parent!!.geometry.layout.kindChanged(it) } }
        val d = KiteDocument.empty().also { it.url = address }
        val next = if (w.isInitial) w else Window(page, d, w.name, w.parent!!.url.href(true)).also { n ->
            n.parent = w.parent; n.frame = w.frame; n.origin = w.parent!!.origin; n.runsScripts = w.runsScripts; n.isWaited = w.isWaited; n.navigation = w.navigation
            w.isWaited = false
            val at = w.parent!!.children.indexOf(w)
            close(w)
            w.parent!!.children.add(at.coerceIn(0, w.parent!!.children.size), n)
            windows[w.frame!!] = n
            page.windows.add(n)
        }
        if (next === w) w.replaceDocument(d) else next.start()
        next.isInitial = false
        next.restart()
        next.policy.clear(); if (address.startsWith("about:") || address.startsWith("blob:")) next.policy.inherit(next.parent!!.policy)
        return next
    }

    /** Ends a window with all windows in it. */
    private fun close(w: Window) {
        for (c in w.children.toList()) { close(c); c.frame?.let { windows.remove(it) } }
        if (w.isClosed) return
        forsake(w)
        w.fire(w, "pagehide", "PageTransitionEvent", "{\"persisted\":false}")
        w.fire(w, "unload")
        w.isClosed = true
        page.medias.closed(w)
        w.parser?.abort()
        w.release()
        loop.stop(w)
        page.workers.stop(w)
        w.parent?.children?.remove(w)
        page.windows.remove(w)
        if (w.realm >= 0) { page.deadWindows++; page.closed.add(w); page.loop.post { page.letGoOfWindows() } }
    }

    fun removed(node: KiteNode) {
        if (windows.isEmpty()) return
        forEachShadowIncluding(node) { if (it is KiteElement) windows.remove(it)?.let { w -> close(w) } }
    }

    fun attributeChanged(e: KiteElement, name: String, new: String?) {
        val w = windows[e] ?: return
        when (name) {
            "src" -> if (e.attribute("srcdoc") == null && new != null) load(e, w, isFirst = false)
            "srcdoc" -> load(e, w, isFirst = false)
            "name" -> w.name = new.orEmpty()
        }
    }

    /** The window that a `target` names, or null for one that only the host can open. */
    fun named(from: Window, target: String): Window? = when (target.lowercaseAscii()) {
        "", "_self" -> from
        "_parent" -> from.parent ?: from.takeIf { !page.isFramed }
        "_top" -> page.top.takeIf { !page.isFramed }
        "_blank" -> null
        else -> page.windows.firstOrNull { it.name == target }
    }
}
