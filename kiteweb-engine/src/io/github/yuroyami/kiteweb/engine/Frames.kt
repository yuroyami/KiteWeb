package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.protocol.*
import io.github.yuroyami.kiteweb.script.*

/**
 * The frames of a page. A frame of the same origin is a window of this page and shares its script engine. A frame of another
 * origin never gets into this page: it stays an empty window with an origin of its own, and the host half may show a page
 * of its own in its place.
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
        if (page.scriptsAllowed && page.requireEngine().memoryUsed > page.options.scriptMemory / 16 * 10) return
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
                val r = page.script(w) { it.evaluate(w.realm, KiteUrl.utf8Decode(KiteUrl.percentDecode(address.removePrefix("javascript:"))), w.document.url) }
                if (r is String) fresh(w, "about:blank").load("about:blank", r) else w.release()
                return@post
            }
            val isLocal = target.scheme == "about" || target.scheme == "data" || target.scheme == "blob"
            val stranger = target.scheme == "data" || !isLocal && KiteOrigin.of(target) != parent.origin || w.origin.isOpaque
            if (stranger) {
                // Code of strangers never runs beside this page.
                page.host.send(FromPage.Feature("frame ${target.href()}"))
                w.origin = KiteOrigin.opaque()
                w.release()
                parent.fire(e, "load")
                return@post
            }
            val next = fresh(w, target.href())
            if (html != null || target.scheme == "about") next.load(target.href(), html ?: "") else page.loads.document(next, target.href(), method, body, mime)
        }
    }

    /** The first document of a frame keeps the window. Later ones get a new one. */
    private fun fresh(w: Window, address: String): Window {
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
        return next
    }

    /** Ends a window with all windows in it. */
    private fun close(w: Window) {
        for (c in w.children.toList()) { close(c); c.frame?.let { windows.remove(it) } }
        if (w.isClosed) return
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
        "_parent" -> from.parent ?: from
        "_top" -> page.top
        "_blank" -> null
        else -> page.windows.firstOrNull { it.name == target }
    }
}
