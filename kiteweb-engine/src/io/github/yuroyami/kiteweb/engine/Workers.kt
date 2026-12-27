package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.protocol.*
import io.github.yuroyami.kiteweb.script.*

/**
 * The workers of a page. Each one is a [Page] of its own with its own script engine, so it runs beside this one, and the host
 * carries the messages. The same class serves inside of a worker, where the number 0 stands for the page that made it.
 */
@OptIn(InternalKiteWebApi::class)
internal class Workers(private val page: Page) {
    private val owners = HashMap<Int, Window>()
    private var lastId = 0

    /** What came before the script of this worker had run. */
    private var held: ArrayList<ToPage.Worker>? = null
    private var self: Window? = null

    /** The worker has called `close`. */
    var isOver = false; private set

    fun newLink(window: Window): Int = (++lastId).also { owners[it] = window }
    fun send(id: Int, kind: String, text: String, bytes: ByteArray?) { if (id <= 0 || id in owners) page.host.send(FromPage.Worker(id, kind, text, bytes)); if (kind == "stop") owners.remove(id) }

    fun start(window: Window, id: Int, url0: String, name: String, type: String) {
        val target = KiteUrl.parse(url0)!!
        if (window.policy.upgrades && target.scheme == "http") target.scheme = "https"
        val url = target.href()
        fun failed() = page.loop.post { window.call("link", id, "failed", "", null) }
        if (!window.policy.allows("worker-src", url)) { page.console(window, "error", "The content security policy does not allow the worker $url."); failed(); return }
        val source = when (target.scheme) {
            "blob" -> page.blobs[target.href(true)]?.second ?: run { failed(); return }
            "data" -> Loads.dataUrl(url)?.second ?: run { failed(); return }
            else -> { if (KiteOrigin.of(target).toString() != window.origin.toString()) { failed(); return }; null }
        }
        page.host.send(FromPage.Worker(id, "start", "$type\n$url\n${window.policy}\n$name", source))
    }

    /** The window [window] is gone, and its workers with it. */
    fun stop(window: Window) {
        for (t in transactions.filterValues { it === window }.keys) page.host.send(FromPage.Database(0, "abort", listOf(t), null))
        for (c in connections.filterValues { it === window }.keys) page.host.send(FromPage.Database(0, "close", listOf(c), null))
        transactions.values.removeAll { it === window }; connections.values.removeAll { it === window }
        for (id in owners.filterValues { it === window }.keys.toList()) send(id, "stop", "", null)
    }

    fun receive(m: ToPage.Worker) {
        page.loop.post {
            if (m.kind == "canvas") { canvas(m); return@post }
            if (m.id > 0 && page.frames.heard(m.id, m.kind)) return@post
            if (m.kind == "csp") { if (m.id > 0) owners[m.id]?.policy?.toldBy(m.text); return@post }
            val h = held
            if (h != null) { h.add(m); return@post }
            val w = (if (m.id <= 0) self ?: page.top else owners[m.id])?.takeIf { !it.isClosed } ?: return@post
            if (m.kind == "connect") w.call("connect", m.id, m.text, m.bytes?.let { ScriptBytes(it) })
            else w.call("link", m.id, m.kind, m.text, m.bytes?.let { ScriptBytes(it) })
        }
    }

    /** Tells those that wait for this worker to begin. */
    fun toOwner(kind: String, text: String) { if (self?.workerKind?.startsWith("shared") == true) for (m in held.orEmpty()) send(m.id, kind, text, null) else send(0, kind, text, null) }

    /** Runs the script of this worker. [source] is there when the page had it already. */
    fun run(window: Window, source: String?, owner: String? = null) {
        self = window; held = ArrayList()
        val url = window.document.url
        if (source == null) window.ownerPolicy = owner?.let { o -> Policies(window, isOfOwner = true).also { it.inherit(o) } }
        fun failed() { if (window.workerKind.startsWith("shared")) for (m in held.orEmpty()) send(m.id, "failed", "", null) else send(0, "failed", "", null); isOver = true; tellEnd() }
        fun begun() { val all = held.orEmpty(); held = null; all.forEach(::receive); page.loop.post {} }
        if (window.workerKind.endsWith("module")) { page.scripts.worker(window, url, source) { if (it) begun() else failed() }; return }
        fun evaluate(text: String) {
            window.ownerPolicy = null
            var isBroken = false
            page.script(window) { e ->
                try { e.drop(e.evaluate(window.realm, text, url)) } catch (t: ScriptThrow) {
                    // Text that is no script never ran, and the page only hears that there was an error.
                    val v = t.value as? ScriptHandle ?: throw t
                    val stack = e.get(window.realm, v, "stack") as? String ?: ""
                    if (e.get(window.realm, v, "name") != "SyntaxError" || "<eval>" in stack || "(native)" in stack || url !in stack) throw t
                    page.console(window, "error", e.string(window.realm, v)); e.drop(v); isBroken = true
                }
            }
            if (isBroken) failed() else begun()
        }
        if (source != null) { page.loop.post { evaluate(source) }; return }
        page.loads.whole(window, url, "worker", blocks = false, mode = "same-origin", credentials = "same-origin") { a ->
            window.policy.status = a.status; window.policy.headers(a.headers, a.url)
            if (!a.ok || a.mime?.essence !in Scripts.JAVASCRIPT) { page.console(window, "error", "The worker $url did not load: ${a.error ?: "${a.status} ${a.mime?.essence}"}"); failed() }
            else evaluate(WebEncoding.decode(a.body, "UTF-8"))
        }
    }

    /** Loads a script while the worker waits, and runs it. False when it does not come. */
    fun import(window: Window, url: String): Boolean {
        val target = KiteUrl.parse(url) ?: return false
        if (!window.policy.allows("script-src-elem", url)) return false
        val text = when (target.scheme) {
            "blob" -> page.blobs[target.href(true)]?.let { (type, b) -> if (MimeType.parse(type)?.essence in Scripts.JAVASCRIPT) WebEncoding.decode(b, "UTF-8") else null }
            "data" -> Loads.dataUrl(url)?.let { (type, b) -> if (MimeType.parse(type)?.essence in Scripts.JAVASCRIPT) WebEncoding.decode(b, "UTF-8") else null }
            else -> (page.host.ask(Question.Fetch("GET", url, emptyList(), null, "no-cors", "script", window.origin.toString(), window.policy.rules("script-src-elem", null))) as? Answer.Response)?.let { r ->
                val mime = r.headers.lastOrNull { it.first.equals("content-type", true) }?.let { MimeType.parse(it.second) }
                if (r.error != null || r.status !in 200..299 && r.status != 0 || mime != null && mime.essence !in Scripts.JAVASCRIPT) null else WebEncoding.decode(r.body, "UTF-8")
            }
        } ?: return false
        val e = page.engine!!
        e.drop(e.evaluate(window.realm, text, url))
        return true
    }

    /** `close()`: the script that runs goes on to its end, and nothing comes after it. */
    fun close() { if (isOver) return; isOver = true; page.loop.post {} }
    private var isTold = false
    fun tellEnd() { if (isTold) return; isTold = true; page.host.send(FromPage.Worker(0, "closed", "", null)) }

    // ---- Channels between pages ----

    fun broadcast(window: Window, name: String, text: String, bytes: ByteArray?) {
        if (window.origin.isOpaque) return
        val m = ToPage.Broadcast(window.origin.toString(), name, text, bytes)
        if (page.windows.size > 1) page.loop.post { heard(m, window) }
        page.host.send(FromPage.Broadcast(m.origin, name, text, bytes))
    }
    fun heard(m: ToPage.Broadcast, from: Window?) {
        for (w in page.windows.toList()) if (w !== from && !w.isClosed && w.origin.toString() == m.origin) w.call("broadcast", m.name, m.text, m.bytes?.let { ScriptBytes(it) })
    }

    // ---- Databases ----

    private val callers = HashMap<Int, Window>()
    private val connections = HashMap<String, Window>()
    private val transactions = HashMap<String, Window>()
    private var lastCall = 0
    fun databaseCall(window: Window): Int = (++lastCall).also { callers[it] = window }
    fun ask(window: Window, id: Int, kind: String, words: List<String>, bytes: ByteArray?) {
        if (kind == "begin") { callers.remove(words[1].toInt()); transactions[words[1]] = window }
        page.host.send(FromPage.Database(id, kind, words, bytes))
    }
    fun answered(m: ToPage.Database) {
        when (m.kind) { "upgrade" -> { connections[m.words[0]] = callers[m.id] ?: return; transactions[m.words[1]] = callers[m.id]!! }; "opened" -> callers[m.id]?.let { connections[m.words[0]] = it } }
        page.loop.post {
            val w = if (m.id != 0) (if (m.kind == "blocked" || m.kind == "upgrade") callers[m.id] else callers.remove(m.id)) else if (m.kind == "versionchange") connections[m.words[0]] else transactions.remove(m.words[0])
            if (w == null || w.isClosed) { if (m.kind == "opened") page.host.send(FromPage.Database(0, "close", listOf(m.words[0]), null)); return@post }
            w.call("database", m.id, m.kind, m.words, m.bytes?.let { ScriptBytes(it) })
        }
    }

    // ---- Canvases that a worker draws ----

    private val given = HashMap<Int, CanvasBits>()
    private val drawn = LinkedHashMap<Int, CanvasBits>()
    private var lastCanvas = 0
    fun give(bits: CanvasBits): Int { given[++lastCanvas] = bits; return lastCanvas }
    /** A canvas of the other side has new pixels. */
    fun changed(id: Int, bits: CanvasBits) { drawn[id] = bits; page.loop.wantFrame() }
    fun sendCanvases() {
        for ((id, b) in drawn) send(0, "canvas", "$id ${b.columns} ${b.rows} ${if (b.isTainted) 1 else 0}", b.surface?.asPixelBuffer()?.ints?.let { bytesOf(it) })
        drawn.clear()
    }
    private fun canvas(m: ToPage.Worker) {
        val (id, w, h, foreign) = m.text.split(' ').map { it.toInt() }
        given[id]?.show(w, h, m.bytes?.let { intsOf(it, w * h) }, foreign == 1)
    }

    companion object {
        fun bytesOf(p: IntArray): ByteArray { val b = ByteArray(p.size * 4); var at = 0; for (x in p) { b[at++] = x.toByte(); b[at++] = (x shr 8).toByte(); b[at++] = (x shr 16).toByte(); b[at++] = (x shr 24).toByte() }; return b }
        fun intsOf(b: ByteArray, count: Int): IntArray = IntArray(count) { i -> val k = i * 4; if (k + 3 >= b.size) 0 else (b[k].toInt() and 255) or (b[k + 1].toInt() and 255 shl 8) or (b[k + 2].toInt() and 255 shl 16) or (b[k + 3].toInt() shl 24) }
    }
}

/** What a worker and the page that made it tell each other. */
@OptIn(InternalKiteWebApi::class)
internal fun Behaviours.workers() {
    fun h(name: String, run: Window.(CallFrame) -> Any?) = add("KiteInternals.$name") { _, c -> run(c) }
    h("link") { c -> page.workers.send(c.int(0), c.text(1), c.text(2), c.bytes(3)); Undefined }
    h("newLink") { page.workers.newLink(this) }
    h("hasOpener") { page.hasOpener && this === page.top }
    h("isFramed") { if (page.isFramed && this === page.top) if (page.isDeepFrame) 2 else 1 else 0 }
    h("setOuter") { c -> page.outer = c.handle(0)?.let { page.engine!!.keep(it) }; page.outermost = c.handle(1)?.let { page.engine!!.keep(it) }; Undefined }
    h("mayOpen") { page.opensFreely || page.input.isActive }
    h("frameNamed") { c -> page.frames.named(this, c.text(0)) }
    h("openWindow") { c -> page.host.send(FromPage.OpenWindow(c.text(0), c.text(1), c.text(2), c.int(3))); page.input.use(); Undefined }
    h("workerStart") { c -> page.workers.start(this, c.int(0), c.text(1), c.text(2), c.text(3)); Undefined }
    h("isWorker") { workerKind }
    h("address") { document.url }
    h("workerName") { this.name }
    h("isSecure") { origin.isTrustworthy }
    h("importScript") { c -> page.workers.import(this, c.text(0)) }
    h("workerClose") { page.workers.close(); Undefined }
    h("database") { c -> page.workers.ask(this, c.int(0), c.text(1), jsonList(c.text(2)), c.bytes(3)); Undefined }
    h("databaseCall") { page.workers.databaseCall(this) }
    h("turn") { page.loop.turn }
    h("hidden") { if (workerKind.isEmpty()) page.bindings.onlyInWorkers else page.bindings.onlyInWindows }
    h("broadcast") { c -> page.workers.broadcast(this, c.text(0), c.text(1), c.bytes(2)); Undefined }
    h("bitmapOut") { c -> val b = page.objectAt(c.host(0)) as BitmapObject; val p = b.pixels ?: throw ScriptError("DataCloneError", "The ImageBitmap is closed."); listOf(b.columns, b.rows, b.isTainted, ScriptBytes(Workers.bytesOf(p))) }
    h("bitmapIn") { c -> val w = c.int(0); val hh = c.int(1); BitmapObject(Workers.intsOf(c.bytes(3) ?: ByteArray(0), w * hh), w, hh, c.flag(2)) }
    h("canvasOut") { c -> val o = page.objectAt(c.host(0)) as OffscreenObject; val b = o.bits; o.isGone = true; o.bits = CanvasBits(this, null, 0, 0); listOf(b.columns, b.rows, if (b.element != null) page.workers.give(b) else b.remote) }
    h("canvasIn") { c -> OffscreenObject(CanvasBits(this, null, c.int(0), c.int(1)).also { it.remote = c.int(2) }) }
    // Both kinds of worker know the browser as a page does.
    for ((k, v) in all.toList()) if (k.startsWith("Navigator.") && k.substringAfter('.') in listOf("userAgent", "appVersion", "appName", "appCodeName", "product", "productSub", "vendor", "vendorSub", "platform", "language", "onLine", "hardwareConcurrency")) add("Worker$k", v)
    get<Window>("WorkerGlobalScope.navigator") { w -> w.singles.getOrPut("navigator") { Plain("WorkerNavigator", w.document) } }
}
