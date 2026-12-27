package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.protocol.*
import io.github.yuroyami.kiteweb.script.*

/** A window: a document with its global object, its address and its history. */
@OptIn(InternalKiteWebApi::class)
internal class Window(val page: Page, document: KiteDocument, var name: String, val referrer: String, val workerKind: String = "") : WebObject(if (workerKind.isEmpty()) "Window" else if (workerKind.startsWith("shared")) "SharedWorkerGlobalScope" else "DedicatedWorkerGlobalScope") {
    var document: KiteDocument = document
        private set
    var realm = -1
        private set
    private var out: ScriptHandle? = null
    private val functions = HashMap<String, ScriptHandle>()
    var url: KiteUrl = KiteUrl.parse(document.url) ?: KiteUrl.parse("about:blank")!!
    var origin: KiteOrigin = KiteOrigin.of(url)
    var isFocused = false
    var focused: KiteElement? = null
    var isVisible = true
    var readyState = "loading"
    var currentScript: KiteElement? = null
    var parser: HtmlParser? = null
    var isClosed = false
    /** How many calls into the scripts of the window are open. */
    var running = 0
    val singles = HashMap<String, WebObject>()
    val ranges = HashMap<KiteDocument, RangeSet>()
    val observers = Observers(this)
    val policy = Policies(this)
    /** What was loaded, as JSON, until `performance` asks for it. */
    val timings = ArrayList<String>()
    var documentTiming: String? = null
    var hearsResources = false
    /** When the document was interactive, DOMContentLoaded began and ended, it was complete, `load` began and ended, the first and the last byte came, and how the page came here. */
    val times = DoubleArray(9)
    fun loaded(entry: String) { if (realm < 0 || isClosed) return; if (timings.size < 1000) timings.add(entry); if (hearsResources) call("resourcesCame") }
    /** What rules over the script of a worker and its static imports: the policies of the page that started it. */
    var ownerPolicy: Policies? = null
    val waiting = Scripts.Waiting()

    // Frames.
    var parent: Window? = null
    var frame: KiteElement? = null
    val children = ArrayList<Window>()

    /** The number of the page in the host half that this frame shows, or 0. */
    var link = 0
    /** What that page was asked to show, and when. */
    var askedFor = ""; var askedAt = 0.0
    /** What scripts get for the window of such a page. */
    var alias: ScriptHandle? = null

    /** The empty document that a frame has before it loads. */
    var isInitial = false
    var runsScripts = true

    /** Counts the addresses that the frame went to. */
    var navigation = 0

    /** Whether the `load` event of the window around it waits for this one. */
    var isWaited = false

    /** How many loads the `load` event waits for. */
    var blockLoad = 0

    fun release() { if (isWaited) { isWaited = false; parent?.let { it.blockLoad--; it.checkLoaded() } } }

    /** Tells the host something that only counts for the page itself. */
    private fun tell(message: FromPage) { if (parent == null) page.host.send(message) }

    /** The states of the history of this document: the address and the state as JSON. */
    private class Entry(val url: String, val state: String?)
    private val history = arrayListOf(Entry(document.url, null)).also { page.account.charge(entrySize(document.url, null)) }
    var historyIndex = 0
        private set
    val historyLength: Int get() = history.size
    val historyState: String? get() = history[historyIndex].state

    /** Makes the script side of the window. A page without scripts has none. */
    fun start() {
        take(document)
        if (!page.scriptsAllowed) return
        val e = page.requireEngine()
        page.number(this)
        realm = e.newRealm(number, page.bindings.numbers.getValue(iface))
        e.drop(e.handle(realm, page.value(document, realm)))
        // The document lives as long as the window, and so does all that hangs in it.
        e.pin(document.scriptHandle, true)
        if (workerKind.isEmpty()) e.chain(realm, page.bindings.numbers.getValue("Window"), page.value(singles.getOrPut("names") { NamedWindow(this) }, realm) as HostObject)
        // Reading the source takes longer than all else, so the first page of the app does it for all, before any foreign script runs.
        val prelude = compiledPrelude ?: run {
            val source = "(function(H,T,DATA){" + Embedded.preludeJs() + "\n" + Embedded.streamsJs() + "\n" + Embedded.webJs() + "\n" + Embedded.graphicsJs() + "\n" + Embedded.workersJs() + "\n" + Embedded.databaseJs() + "\n" + Embedded.mediaJs() + "\nreturn out;})"
            e.compile(realm, source, "kiteweb:prelude").also { compiledPrelude = it }
        }
        val main = e.run(realm, prelude) as ScriptHandle
        val tools = e.tools(realm)
        out = try {
            e.call(realm, main, Undefined, page.value(singles.getOrPut("internals") { Internals() }, realm), tools, page.bindings.events.toString()) as ScriptHandle
        } catch (t: ScriptThrow) {
            error("the prelude failed: " + e.string(realm, t.value) + "\n" + (t.value as? ScriptHandle)?.let { e.get(realm, it, "stack") })
        }
        e.drop(main); e.drop(tools)
    }

    /** The window is closed and no script of Kotlin runs in it. Its global object lives until nothing reaches it. */
    fun letGo() {
        val e = page.engine?.takeIf { it.ended == null } ?: return
        if (realm < 0) return
        val n = realm
        call("keep", document)
        for (f in functions.values) e.drop(f)
        functions.clear()
        out?.let { e.drop(it) }
        out = null
        page.scripts.forget(this)
        if (document.scriptHandle != 0) e.pin(document.scriptHandle, false)
        realm = -1
        e.endRealm(n)
    }
    override fun released(page: Page) { page.deadWindows-- }

    /** The sheets and the styles of the present document. */
    lateinit var styles: Styles
        private set

    /** The boxes of the present document. */
    lateinit var geometry: Geometry
        private set
    lateinit var layers: Layers
        private set
    lateinit var animations: Animations
        private set
    val painting: Painting by lazy { Painting(this) }
    /** Sets the text of canvases. */
    val canvasText by lazy { CanvasText(this) }

    /** The size of the window in CSS pixels. */
    var size: Pair<Double, Double> = 300.0 to 150.0
        get() = if (parent == null) page.viewport.width.toDouble() to page.viewport.height.toDouble() else field
    val isShown: Boolean get() = !isClosed

    private fun take(d: KiteDocument) {
        page.adoptDocument(d)
        d.listeners += observers
        document = d
        styles = Styles(this)
        geometry = Geometry(this, styles); layers = Layers(this)
        animations = Animations(this)
        styles.tree.animator = animations
        styles.added(d)
    }

    fun replaceDocument(d: KiteDocument) {
        val e = page.engine?.takeIf { it.ended == null }
        if (e != null && realm >= 0 && document.scriptHandle != 0) e.pin(document.scriptHandle, false)
        take(d)
        url = KiteUrl.parse(d.url) ?: url
        page.account.charge(entrySize(d.url, null)); history[historyIndex].let { page.account.charge(-(entrySize(it.url, it.state))) }
        history[historyIndex] = Entry(d.url, null)
        if (e != null && realm >= 0) {
            e.drop(e.handle(realm, page.value(d, realm)))
            e.pin(d.scriptHandle, true)
        }
    }

    /** Makes the window ready for new text. */
    fun restart() { inputEnded = false; contentLoaded = false; loaded = false; readyState = "loading" }

    /** Calls a function of the prelude. */
    fun call(name: String, vararg arguments: Any?): Any? {
        val e = page.engine ?: return Undefined
        val all = out ?: return Undefined
        return page.script(this) { e.call(realm, functions.getOrPut(name) { e.get(realm, all, name) as? ScriptHandle ?: error("the prelude has no $name") }, Undefined, *Array(arguments.size) { page.value(arguments[it], realm) }) }
    }

    fun function(name: String): ScriptHandle = if (out == null) page.top!!.function(name) else functions.getOrPut(name) { page.engine!!.get(realm, out!!, name) as ScriptHandle }

    /** The same inside of a behaviour, where errors go to the caller. */
    fun callInside(name: String, vararg arguments: Any?): Any? {
        val e = page.engine!!
        if (out == null && this !== page.top) return page.top!!.callInside(name, *arguments)
        running++
        try { return e.call(realm, function(name), Undefined, *Array(arguments.size) { page.value(arguments[it], realm) }) } finally { running-- }
    }

    /** Fires an event. [init] is JSON. False when a listener said no. */
    fun fire(target: Any, name: String, kind: String = "Event", init: String? = null, bubbles: Boolean = false, cancelable: Boolean = false): Boolean {
        if (realm < 0 || !page.loop.let { true }) return true
        if (name !in heard && "on$name" !in heard && !mayHaveHandler(name)) return true
        val json = init ?: "{\"bubbles\":$bubbles,\"cancelable\":$cancelable}"
        return call("fire", target, name, kind, ScriptJson(json)) != false
    }

    /** The names of events that somebody listens to. An event that nobody hears needs no script. */
    val heard = HashSet<String>()
    private var handlerVersion = -1
    private val handlerNames = HashSet<String>()

    fun hears(name: String) = name in heard || "on$name" in heard || mayHaveHandler(name)
    private fun mayHaveHandler(name: String): Boolean {
        val version = document.version
        if (handlerVersion != version) {
            handlerVersion = version
            handlerNames.clear()
            forEachInclusive(document) { n -> if (n is KiteElement) for (a in n.attributes) if (a.localName.startsWith("on")) handlerNames.add(a.localName) }
        }
        return "on$name" in handlerNames
    }

    fun report(value: Any?) {
        if (reporting) return
        reporting = true
        try { call("report", value) } finally { reporting = false }
    }

    private var reporting = false

    fun expose(name: String) { if (realm >= 0) call("expose", name) }

    // ---- Loading ----

    fun load(address: String, html: String?) {
        tell(FromPage.Loading(0))
        when {
            html != null -> page.loop.post { feed(html); finish() }
            address.startsWith("about:") -> page.loop.post { feed(""); finish() }
            else -> page.loads.document(this, address)
        }
    }

    fun begin(): HtmlParser = HtmlParser(document).also { p ->
        parser = p
        p.onScript = { page.scripts.fromParser(this, it) }
    }

    var contentType = "text/html"

    /** Whether `document.open` made the parser, so that only `document.close` ends it. */
    var isOpened = false
    var scrollRestoration = "auto"

    // What `named` keeps.
    var names: Set<String> = emptySet()
    var namesVersion = -1
    var namesOf: KiteDocument? = null

    /** `document.open`: throws the page away and waits for new text. */
    fun reopen() {
        document.replaceAll(null)
        contentType = "text/html"
        begin()
        isOpened = true
        restart()
    }

    fun feed(html: String) {
        if (contentType.endsWith("xml")) { xml.append(html); return }
        val p = parser ?: begin()
        page.guard(this) { p.write(html) }
        pump()
    }

    private var inputEnded = false
    private val xml = StringBuilder()
    private val xmlScripts = ArrayDeque<KiteElement>()

    fun finish() {
        inputEnded = true
        if (contentType.endsWith("xml") && !isOpened) {
            val d = parseXml(xml.toString())
            xml.clear()
            d.url = document.url
            d.contentType = contentType
            forEachInclusive(d) { if (it is KiteElement) it.isParserInserted = false; if (it is KiteElement && it.localName == "script") { it.isParserInserted = true; it.isAlreadyStarted = false; xmlScripts.add(it) } }
            replaceDocument(d)
            styles.added(d)
            // The tree was made before the page knew it, so nothing told of its pictures.
            page.images.inserted(d)
            page.medias.inserted(d)
            pumpXml()
            forEachInclusive(d) { if (it is KiteElement && it.isFrame) page.frames.added(it) }
        } else pump()
    }

    private fun pumpXml() {
        while (true) {
            if (waiting.parserBlocking != null && !page.scripts.runBlocking(this)) return
            page.scripts.fromParser(this, xmlScripts.removeFirstOrNull() ?: break)
        }
        ending()
    }

    /** Lets the parser go on after a script, and ends the page when all is read. */
    fun pump() {
        val p = parser ?: run { if (waiting.parserBlocking != null) pumpXml(); return }
        while (p.isPaused) {
            val script = waiting.parserBlocking
            if (script != null) {
                if (!page.scripts.runBlocking(this)) return
            } else page.guard(this) { p.resume() }
        }
        if (inputEnded && !p.isFinished) { page.guard(this) { p.end() }; if (p.isPaused) { pump(); return } }
        if (p.isFinished) { parser = null; ending() }
    }

    private fun ending() {
        times[0] = page.now(); setReady("interactive")
        page.scripts.afterParsing(this)
    }

    fun setReady(state: String) {
        if (readyState == state) return
        readyState = state
        fire(document, "readystatechange")
    }

    private var contentLoaded = false
    private var loaded = false

    /** All deferred scripts ran. */
    fun contentIsLoaded() {
        if (contentLoaded) return
        contentLoaded = true
        times[1] = page.now(); fire(document, "DOMContentLoaded", bubbles = true); times[2] = page.now()
        tell(FromPage.Loading(1))
        checkLoaded()
    }

    /** Fires `load` when nothing is missing any more. */
    fun checkLoaded() {
        if (!contentLoaded || loaded || blockLoad > 0) return
        loaded = true
        page.loop.post {
            if (isShown) checkTarget()
            times[3] = page.now(); setReady("complete")
            times[4] = page.now(); fire(this, "load"); times[5] = page.now()
            fire(this, "pageshow", "PageTransitionEvent", "{\"persisted\":false}")
            page.tellName()
            tell(FromPage.Loading(2))
            page.loop.wantFrame()
            frame?.let { f -> parent?.takeIf { !isClosed }?.fire(f, "load") }
            release()
        }
    }

    var hasAutofocused = false
    /** Whether the fragment of the address led to an element. */
    var hasTarget = false; private set
    val waitsForStyles: Boolean get() = styles.blocking > 0
    fun autofocus() { if (isShown) { checkTarget(); layers.autofocus() } }
    private fun checkTarget() { if (targetWaits && contentLoaded) { targetWaits = false; if (!geometry.wasMoved) showTarget() else hasTarget = target() != null } }
    /** Scrolls to what the fragment of the address names, and opens what hides it. */
    fun showTarget() {
        hasTarget = false
        val f = url.fragment ?: return
        val e = target()
        if (e == null) { if (f.isEmpty() || f.equalsIgnoreAsciiCase("top")) geometry.scroll(null, 0.0, 0.0, "auto"); return }
        hasTarget = true
        open(e)
        layers.start = e
        geometry.reveal(e, "start", "nearest")
        if (isFocusable(e)) focus(e)
    }
    /** Opens each `details` around [e], and each element that is hidden until somebody finds it. */
    fun open(e: KiteElement) {
        var x: KiteElement? = e; var below: KiteElement? = null
        while (x != null) {
            if (below != null && x.isHtml("details") && x.attribute("open") == null && x.children.firstOrNull { it is KiteElement && it.isHtml("summary") } !== below) x.setAttribute("open", "")
            if (x.isHtml && x.attribute("hidden")?.equalsIgnoreAsciiCase("until-found") == true) { fire(x, "beforematch", bubbles = true); x.removeAttribute("hidden") }
            below = x; x = styles.tree.flatParent(x)
        }
    }
    private var targetWaits = true
    fun render() { if (isShown) { checkTarget(); layers.settle() }; observers.beforeRender(); geometry.afterFrame() }

    /** The element that the fragment of the address names. */
    fun target(): KiteElement? {
        val f = url.fragment?.takeIf { it.isNotEmpty() } ?: return null
        return document.getElementById(f) ?: document.getElementById(KiteUrl.utf8Decode(KiteUrl.percentDecode(f)))
    }
    /** The box of [e] for a computed style. */
    fun resolvedBox(e: KiteElement, pseudo: String?): io.github.yuroyami.kiteweb.css.ResolvedBox? = geometry.ready().resolved(e, pseudo)

    // ---- Address and history ----

    fun navigate(address: String, replace: Boolean = false, byPerson: Boolean = false) {
        val target = KiteUrl.parse(address, page.baseOf(document)) ?: throw ScriptError("SyntaxError", "'$address' is not a valid URL.")
        if (target.scheme == "javascript") {
            val code = KiteUrl.utf8Decode(KiteUrl.percentDecode(target.href().removePrefix("javascript:")))
            page.loop.post { if (mayRun(target)) page.script(this) { e -> e.drop(e.evaluate(realm, code, document.url)) } }
            return
        }
        if (target.fragment != null && target.href(true) == url.href(true)) {
            val old = url.href()
            val new = target.href()
            if (old == new) { showTarget(); return }
            setAddress(new, null, replace)
            showTarget()
            page.loop.post {
                fire(this, "hashchange", "HashChangeEvent", "{\"oldURL\":${json(old)},\"newURL\":${json(new)}}")
            }
            return
        }
        send(target.href(), "GET", null, "", replace, byPerson)
    }

    /** Whether the policies let the code of a `javascript:` address run. */
    fun mayRun(target: KiteUrl): Boolean = policy.allowsInline("script-src-elem", null, target.href(), ContentPolicy.Inline.ADDRESS)
    /** Goes to another address, in this window. */
    fun send(address: String, method: String, body: ByteArray?, mime: String, replace: Boolean, byPerson: Boolean) {
        if (parent != null) page.frames.go(this, address, null, method, body, mime)
        else page.host.send(FromPage.Navigate(address, "_self", method, body, mime, replace, byPerson, url.href(true)))
    }

    /** The same for the window that [target] names. */
    fun sendTo(target: String, address: String, method: String, body: ByteArray?, mime: String, byPerson: Boolean) {
        val w = page.frames.named(this, target)
        if (w == null) page.host.send(FromPage.Navigate(address, target, method, body, mime, false, byPerson, url.href(true)))
        else if (method == "GET") w.navigate(address, byPerson = byPerson) else w.send(address, method, body, mime, false, byPerson)
    }

    private fun entrySize(address: String, state: String?) = 100L + address.length * 2L + (state?.length ?: 0) * 2L
    private fun drop(index: Int) { history.removeAt(index).let { page.account.charge(-(entrySize(it.url, it.state))) } }

    private fun setAddress(address: String, state: String?, replace: Boolean) {
        url = KiteUrl.parse(address)!!
        document.url = address
        page.account.charge(entrySize(address, state))
        if (replace) { history[historyIndex].let { page.account.charge(-(entrySize(it.url, it.state))) }; history[historyIndex] = Entry(address, state) } else {
            while (history.size > historyIndex + 1) drop(history.size - 1)
            history.add(Entry(address, state))
            historyIndex++
            // Like other browsers, KiteWeb forgets the oldest entry after fifty.
            if (history.size > 50) { drop(0); historyIndex-- }
        }
        tell(FromPage.Address(address, historyIndex, history.size, !replace))
    }

    fun pushState(state: String?, address: String?, replace: Boolean) {
        val target = if (address == null) url else KiteUrl.parse(address, page.baseOf(document)) ?: throw ScriptError("SecurityError", "'$address' is not a valid URL.")
        val same = KiteOrigin.of(target) == origin && target.username == url.username && target.password == url.password
        if (!same && target.href() != url.href()) throw ScriptError("SecurityError", "A history state object with URL '${target.href()}' cannot be created in a document with origin '$origin' and URL '${url.href()}'.")
        setAddress(target.href(), state, replace)
    }

    fun go(delta: Int) {
        if (delta == 0) { reload(); return }
        val to = historyIndex + delta
        if (to in history.indices) page.loop.post { traverse(to) } else page.host.send(FromPage.Traverse(delta))
    }

    fun traverse(index: Int) {
        if (index !in history.indices || index == historyIndex) return
        val old = url.href()
        historyIndex = index
        val e = history[index]
        url = KiteUrl.parse(e.url)!!
        document.url = e.url
        tell(FromPage.Address(e.url, index, history.size, false))
        call("popState", e.state)
        val new = url.href()
        if (old != new && url.href(true) == KiteUrl.parse(old)!!.href(true)) fire(this, "hashchange", "HashChangeEvent", "{\"oldURL\":${json(old)},\"newURL\":${json(new)}}")
    }

    fun reload() { if (parent != null) page.frames.go(this, url.href(), frame?.attribute("srcdoc")) else page.host.send(FromPage.Navigate(url.href(), "_self", "GET", null, "", true, false, referrer)) }

    fun storageChanged(m: ToPage.StorageChanged) {
        if (m.origin != origin.toString()) return
        val area = page.storage(0, m.origin)
        val old = m.key?.let { area.map[it] }
        when { m.key == null -> area.map.clear(); m.value == null -> area.map.remove(m.key!!); else -> area.map[m.key!!] = m.value!! }
        call("storageEvent", m.key, old, m.value, m.url)
    }

    fun rangeSet(d: KiteDocument): RangeSet = ranges.getOrPut(d) { RangeSet(d).also { d.listeners += it } }
}

/** A text as JSON writes it. */
internal fun json(text: String): String = buildString {
    append('"')
    for (c in text) when {
        c == '"' -> append("\\\"")
        c == '\\' -> append("\\\\")
        c.code < 32 || c.code in 0xD800..0xDFFF -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
        else -> append(c)
    }
    append('"')
}

/** The object behind `window` that finds elements by their id or name. */
@OptIn(InternalKiteWebApi::class)
internal class NamedWindow(val window: Window) : WebObject("WindowProperties")

@OptIn(InternalKiteWebApi::class)
internal class Internals : WebObject("KiteInternals")

/** `localStorage` or `sessionStorage` of one origin. */
@OptIn(InternalKiteWebApi::class)
internal class StorageArea(private val page: Page, val area: Int, val origin: String) : WebObject("Storage") {
    val map = LinkedHashMap<String, String>()
    private var bytes = 0L

    fun load(entries: List<Pair<String, String>>) { map.clear(); entries.forEach { map[it.first] = it.second } }

    fun set(key: String, value: String) {
        val old = map[key]
        if (old == value) return
        val grown = bytes + value.length - (old?.length ?: -key.length)
        if (grown > 5L shl 20) throw ScriptError("QuotaExceededError", "Setting the value of '$key' exceeded the quota.")
        bytes = grown
        map[key] = value
        page.host.send(FromPage.StorageWrite(area, origin, key, value))
    }

    fun remove(key: String) {
        val old = map.remove(key) ?: return
        bytes -= old.length + key.length
        page.host.send(FromPage.StorageWrite(area, origin, key, null))
    }

    fun clear() { if (map.isEmpty()) return; map.clear(); bytes = 0; page.host.send(FromPage.StorageWrite(area, origin, null, null)) }
}

/** The address after the network followed redirects. */
@OptIn(InternalKiteWebApi::class)
internal fun Window.redirected(to: String) {
    val u = KiteUrl.parse(to) ?: return
    if (u.fragment == null) u.fragment = url.fragment
    url = u
    document.url = u.href()
    origin = KiteOrigin.of(u)
    if (parent == null) page.host.send(FromPage.Address(document.url, 0, 1, false))
}

@kotlin.concurrent.Volatile private var compiledPrelude: ByteArray? = null
