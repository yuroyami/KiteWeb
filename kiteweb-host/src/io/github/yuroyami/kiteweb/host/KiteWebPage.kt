package io.github.yuroyami.kiteweb.host

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import kotlin.concurrent.Volatile

/** What draws a page and brings what the person does. */
@InternalKiteWebApi
public interface PageView {
    /** A message for the view. It comes on a thread of the engine, in the order in which the page sent it. */
    public fun receive(message: FromPage)
    /** A new page comes, so all pictures and letters of the old one are over. */
    public fun reset()
}

/** What an app gives to the pages of one address, and what it can ask them. It does nothing on any other page. */
public class PageRights internal constructor(internal val page: KiteWebPage, internal val address: Address) {
    @PublishedApi internal val json: Json = Json { ignoreUnknownKeys = true }

    /**
     * Gives the page the function `kite.[name]()`, which returns a promise. Its one argument is read as [In], and what
     * [answer] returns is written as [Out], both with `kotlinx.serialization`. An exception reaches the script as an `Error`.
     */
    public inline fun <reified In, reified Out> expose(name: String, noinline answer: suspend (In) -> Out) {
        exposeJson(name) { text -> val r = answer(json.decodeFromString<In>(text)); if (r is Unit) "null" else json.encodeToString<Out>(r) }
    }
    /** The same with JSON as text on both sides. */
    public fun exposeJson(name: String, answer: suspend (json: String) -> String) {
        require(name.isNotEmpty() && (name[0].isLetter() || name[0] == '_' || name[0] == '$') && name.all { it.isLetterOrDigit() || it == '_' || it == '$' }) { "'$name' is no name for a function." }
        page.expose(address, name, answer)
    }
    /** Runs [code] in the page and reads what it gives as [T]. A promise is waited for. Fails when another page is open. */
    public suspend inline fun <reified T> evaluate(code: String): T {
        val r = evaluateJson(code)
        if (T::class == Unit::class) return Unit as T
        return json.decodeFromString<T>(r ?: "null")
    }
    /** The same with JSON as the result, or null for `undefined`. */
    public suspend fun evaluateJson(code: String): String? = page.evaluate(address, code)
    /** Gets what the page gives to `kite.postMessage()`, as JSON. */
    public fun onMessage(take: (json: String) -> Unit) { page.listeners.add(address to take) }
    /** Sends [json] to the page, which gets it as a `message` event of the window. */
    public fun postMessage(json: String) { Json.parseToJsonElement(json); page.post(address, json) }
}

/** An exception for `evaluate`. */
public class KiteWebScriptException(message: String) : Exception(message)

/**
 * One tab: a page, the pages before and after it, and what the app gives them. It belongs to its [KiteWebEngine] and
 * lives until [close]. A view shows it. Without one it runs all the same.
 */
public class KiteWebPage internal constructor(public val engine: KiteWebEngine) : AutoCloseable {
    private class Entry(val url: String, var document: Int, var inner: Int, /** The page went on from here by itself, before anybody touched it. A way back passes it. */ var isSkipped: Boolean = false) { var x = 0f; var y = 0f; var title = ""; var html: String? = null }

    private val lane get() = engine.scope
    private val config get() = engine.config
    private val mutable = MutableStateFlow(PageState())
    /** The address, the title and the rest. */
    public val state: StateFlow<PageState> = mutable.asStateFlow()
    private val asked = MutableStateFlow<List<KiteWebQuestion>>(emptyList())
    /** What waits for an answer of the person, the oldest first. */
    public val questions: StateFlow<List<KiteWebQuestion>> = asked.asStateFlow()
    private val refused = MutableSharedFlow<Refusal>(extraBufferCapacity = 64)
    /** What was not allowed. */
    public val refusals: SharedFlow<Refusal> = refused.asSharedFlow()
    private val lines = MutableSharedFlow<String>(extraBufferCapacity = 256)
    /** What the page writes to its console, errors included. */
    public val console: SharedFlow<String> = lines.asSharedFlow()
    private val opened = MutableStateFlow<List<KiteWebPage>>(emptyList())
    /**
     * Windows that this page opened after a tap, for a payment or a sign-in, as pages of their own. A view shows them. Close
     * one to end it. While nobody collects this, such a link opens in the page itself.
     */
    public val windows: StateFlow<List<KiteWebPage>> = opened.asStateFlow()

    /** Decides about each address that the page or the app wants to open. It runs on a thread of the engine. */
    public var onNavigate: (NavigationRequest) -> Navigation = { Navigation.Default }
    /** Opens an address outside of KiteWeb. A view sets it. */
    public var openOutside: ((url: String) -> Unit)? = null
    /** How a view opens an address with the system, and whether in the sheet of the system. */
    @InternalKiteWebApi
    public var viewOpens: ((url: String, isSheet: Boolean) -> Unit)? = null
    private fun openAway(url: String, isSheet: Boolean = false) {
        (root.openOutside ?: root.viewOpens?.let { w -> { u: String -> w(u, isSheet) } } ?: { config.log("Nothing opens $it, because the page has no view.") })(url)
    }
    /** The app runs on an iPhone, was built for debugging and has not said who shows the pages of strangers there. */
    @InternalKiteWebApi
    public val namesAppleRule: Boolean get() = isIos && isDebug && config.foreignOnIos == null

    private val gifts = ArrayList<Triple<Address, String, suspend (String) -> String>>()
    internal val listeners = ArrayList<Pair<Address, (String) -> Unit>>()

    // Only the lane of the host changes what follows.
    private var runner: Runner? = null
    private var document = 0
    private var documentUrl: KiteUrl = KiteUrl.parse("about:blank")!!
    private var origin = KiteOrigin.opaque()
    private var store: SiteStore? = null
    private var site = "null"
    private var isForeign = false
    private var scriptsRun = false
    private val history = ArrayList<Entry>()
    private var at = -1
    private var navigation: Job? = null
    /** What a page half has open: the page itself, or one of its workers. */
    internal class Part { var runner: Runner? = null; var databases: Databases<Part>? = null; val loads = HashMap<Int, Job>(); val sockets = HashMap<Int, Channel<suspend (LoadSocket) -> Unit>>(); var frame: Job? = null
        fun drop() { runner?.close(); runner = null; databases?.gone(this); databases = null; frame?.cancel(); for (j in loads.values.toList()) j.cancel(); loads.clear(); for (s in sockets.values) s.close(); sockets.clear() } }
    private var main = Part()
    private var media: MediaHub? = null
    private val players = MutableStateFlow<Map<Int, KiteWebMediaSession>>(emptyMap())
    /** The players of the page that is open, by their numbers. */
    @InternalKiteWebApi
    public val mediaSessions: StateFlow<Map<Int, KiteWebMediaSession>> get() = players
    private var workers: WorkerHub<Part>? = null
    /** The body of the document, which the page half asks for first. */
    private var waiting: Waiting? = null
    private val session = HashMap<String, LinkedHashMap<String, String>>()
    private val evaluations = HashMap<Int, CompletableDeferred<String?>>()
    private var evaluated = 0
    private var touchedAt = Long.MIN_VALUE / 2
    private var isClosed = false
    /** Whether somebody has touched the document that is open now. */
    private var isUsed = false
    private var loadedStage = -1
    private val stages = MutableStateFlow(0 to -1)
    private var viewport = ToPage.Viewport(412f, 915f, 1f, 412f, 915f, "{}")
    private var view: PageView? = null
    private var slow: KiteWebQuestion.TooSlow? = null
    private var hasFocus = false
    private var frameJob: Job? = null
    private var opener: KiteWebPage? = null
    /** The number of this window in the document [openerDocument] of its opener. 0 when the two cannot talk. */
    private var openerLink = 0; private var openerDocument = 0
    /** The windows that the present document opened and talks to. */
    private val ties = HashMap<Int, KiteWebPage>()
    private var openerPolicy = ""
    /** The page that shows this one in a frame. */
    private var container: KiteWebPage? = null
    /** What the `sandbox` attribute of the frame allows, or null without one. */
    private var frameSandbox: Set<String>? = null
    /** What the `sandbox` directive of the page itself allows. */
    private var ownSandbox: Set<String>? = null
    private val sandbox: Set<String>? get() { val a = frameSandbox; val b = ownSandbox; return if (a == null) b else if (b == null) a else a intersect b }
    /** The policies that a frame has from the page around it, and those that rule over where it goes. */
    private var inherited = ""; private var frameRules = ""
    private val root: KiteWebPage get() { var p = this; while (true) p = p.container ?: return p }
    /** The origins of the pages around this one. */
    private fun around(): List<KiteOrigin> = generateSequence(container) { it.container }.map { it.origin }.toList()
    private val inside = MutableStateFlow<Map<Int, KiteWebPage>>(emptyMap())
    /** The pages in the frames of this one that belong to other origins, by the numbers that the picture has for them. */
    @InternalKiteWebApi
    public val frames: StateFlow<Map<Int, KiteWebPage>> get() = inside
    /** Pages that this one heard from without being next to them, by numbers below -1. */
    private val peers = HashMap<Int, KiteWebPage>(); private var lastPeer = -1
    private val tie: KiteWebPage? get() = (container ?: opener)?.takeIf { openerLink > 0 && it.document == openerDocument && it.ties[openerLink] === this }

    internal val isLive: Boolean get() = runner != null
    internal val hasScripts: Boolean get() = scriptsRun
    @Volatile internal var isShown = false
    internal var shownAt = 0L
    internal var wasTyped = false
    /** A page that is pinned stays when there are too many pages with scripts. */
    public var isPinned: Boolean = false

    private var windowName = ""

    private class Waiting(val head: Head) { val parts = Channel<ByteArray>(Channel.UNLIMITED); var error: String? = null; var job: Job? = null }

    // ---- What the app can do ----

    /** The rights of the pages at [address], such as `app://shop` or `https://help.example.com/chat`. The app has to name the address in the engine first. */
    public fun on(address: String): PageRights = rights(address)
    /** The same with a block, for a set of calls. */
    public fun on(address: String, give: PageRights.() -> Unit) { rights(address).give() }
    private fun rights(address: String): PageRights {
        val a = Address.of(address)
        require(engine.isOwn(KiteUrl.parse(address)!!)) { "$address is not a page of the app. Name it in the engine with site(\"$address\", scripts = true) or app(...)." }
        return PageRights(this, a)
    }

    /** Opens [url]. It returns at once, and [state] tells the rest. */
    public fun load(url: String) {
        val u = KiteUrl.parse(url) ?: KiteUrl.parse("https://$url")
        require(u != null) { "'$url' is not an address." }
        require(u.scheme != "javascript") { "load() opens addresses. Use on(address).evaluate() for code." }
        lane.launch { go(u, Way.NEW, null, byPerson = true) }
    }
    /** Shows a document that the app has, such as a mail. It runs no scripts and has an origin of its own. Relative addresses in it start from [baseUrl]. */
    public fun loadHtml(html: String, baseUrl: String = "about:blank") { val u = requireNotNull(KiteUrl.parse(baseUrl)) { "'$baseUrl' is not an address." }; lane.launch { if (isClosed) return@launch; navigation?.cancel(); commitHtml(u, html, Way.NEW) } }
    public fun reload() { lane.launch { val e = history.getOrNull(at) ?: return@launch; restart(e, Way.STAY, "no-cache") } }
    /** Stops what loads. */
    public fun stop() { lane.launch { navigation?.cancel(); for (j in main.loads.values.toList()) j.cancel(); mutable.update { it.copy(isLoading = false) } } }
    /** Goes to the page before. It passes over entries that a script made without a tap. False when there is none. */
    public fun back(): Boolean { if (!state.value.canGoBack) return false; lane.launch { backTarget()?.let { traverse(it) } }; return true }
    public fun forward(): Boolean { if (!state.value.canGoForward) return false; lane.launch { if (at + 1 < history.size) traverse(at + 1) }; return true }
    /** Waits until everything of the page has loaded. Throws a [LoadException] when it does not come. */
    public suspend fun awaitLoaded() {
        yield()
        withContext(engine.lane) { }
        state.first { !it.isLoading }
        state.value.error?.let { throw LoadException(it.message, it.reason) }
    }
    override fun close() { lane.launch { end() } }

    // ---- For views ----

    @InternalKiteWebApi
    public fun attach(v: PageView) { lane.launch { view = v; isShown = true; shownAt = engine.now(); v.reset(); frameJob?.cancel(); frameJob = null; val e = history.getOrNull(at); if (runner == null && e != null && !isClosed) restart(e, Way.STAY, "default") else { runner?.pause = 0; runner?.send(ToPage.Visible(true)); if (runner != null) again() } } }
    @InternalKiteWebApi
    public fun detach(v: PageView) { lane.launch { if (view !== v) return@launch; view = null; isShown = false; runner?.send(ToPage.Visible(false)); runner?.pause = 200 } }
    /** Asks the page for all it has drawn once more, for a view that comes to a running page. */
    private fun again() { runner?.send(viewport); runner?.send(ToPage.Edit("repaint", "")); runner?.let { it.send(ToPage.Frame(it.clock())) } }
    @InternalKiteWebApi
    public fun send(m: ToPage) {
        when (m) {
            is ToPage.Viewport -> lane.launch { viewport = m; runner?.send(m) }
            is ToPage.Scroll -> { runner?.send(m); if (m.node == 0) lane.launch { history.getOrNull(at)?.let { it.x = m.x; it.y = m.y } } }
            is ToPage.Focus -> { hasFocus = m.isFocused; runner?.send(m) }
            else -> {
                if (m is ToPage.Pointer && (m.kind == "up" || m.kind == "down" && m.device != "touch") || m is ToPage.Key && m.isDown || m is ToPage.Text) { touchedAt = engine.now(); val typed = m is ToPage.Text || m is ToPage.Key; lane.launch { isUsed = true; for (e in history) if (e.document == document) e.isSkipped = false; if (typed) wasTyped = true; tellHistory() } }
                runner?.send(m)
            }
        }
    }
    /** A picture is due. */
    @InternalKiteWebApi
    public fun frame() { runner?.let { it.send(ToPage.Frame(it.clock())) } }

    // ---- Navigation ----

    private enum class Way { NEW, REPLACE, STAY }
    private fun isActive() = engine.now() - touchedAt < 5000

    private fun refuse(url: String, why: String, setting: String?) {
        if (container != null) { root.refuse(url, why, setting); return }
        refused.tryEmit(Refusal(url, why, setting))
        config.log("$why ($url)" + (setting?.let { " Change it with $it." } ?: ""))
    }
    private fun ask(q: KiteWebQuestion) { q.whenOver { x -> asked.update { it - x } }; asked.update { it + q } }

    private fun asker(target: KiteUrl?): Asker {
        // A tap on a link comes from the page. An address of the app comes from nobody.
        val s = store ?: engine.sites.of(site)
        return Asker(origin, documentUrl.href(true), root.documentUrl, isForeign, s, listOf(origin) + around(), site)
    }

    /** Opens an address for the app, for a link or for a script. */
    private fun go(url: KiteUrl, way: Way, from: FromPage.Navigate?, byPerson: Boolean, isSecondWindow: Boolean = false, cache: String = "default", restores: Entry? = null, asks: KiteWebPage = this) {
        if (isClosed) return
        if (container != null) { goInFrame(url, from, asks, cache); return }
        val target = url.href(); val foreign = !engine.isOwn(url) && url.scheme != "about"
        val w = if (restores != null) Navigation.Default else onNavigate(NavigationRequest(target, if (from != null) documentUrl.href() else null, byPerson, isSecondWindow, foreign))
        if (w == Navigation.Refuse) return
        if (w == Navigation.Browser) { openAway(target); return }
        if (foreign && restores == null && (url.scheme == "http" || url.scheme == "https")) {
            if (config.loader?.isInBrowser == true) { openAway(target); return }
            if (isIos && config.foreignOnIos == ForeignOnIos.SystemSheet) { openAway(target, true); return }
        }
        when (url.scheme) {
            "http", "https", "app" -> {}
            "about" -> { if (from == null || url.pathname == "blank") commitHtml(url, "", way); return }
            "data", "blob", "file", "javascript", "filesystem", "view-source" -> { refuse(target, "A page cannot open an address with ${url.scheme}:.", null); return }
            else -> {
                // Another app. A page of the app may call and write mail after a tap. A stranger has to ask.
                if (from != null && !byPerson && !isActive()) { refuse(target, "A page wanted to open another app without a tap.", null); return }
                if (from == null || !isForeign && url.scheme in setOf("tel", "mailto", "sms")) openAway(target)
                else ask(KiteWebQuestion.OtherApp(documentUrl.hostname, target) { if (it) openAway(target) })
                return
            }
        }
        if (url.scheme == "app" && from != null && asks.isForeign) { refuse(target, "A foreign page cannot open pages of the app.", null); return }
        navigation?.cancel()
        mutable.update { it.copy(isLoading = true, error = null) }
        val sender = if (from != null) asks.asker(url) else Asker(KiteOrigin.of(url), "", null, false, engine.sites.of(siteOf(url)), emptyList(), siteOf(url))
        navigation = lane.launch { fetchDocument(url, way, from, sender, byPerson, cache, restores) }
    }

    /** Opens an address in this frame. The history of the page knows nothing of it. */
    private fun goInFrame(url: KiteUrl, from: FromPage.Navigate?, asks: KiteWebPage, cache: String, html: String? = null) {
        val c = container ?: return
        navigation?.cancel()
        val target = url.href()
        fun shows(text: String, u: KiteUrl = KiteUrl.parse("about:blank")!!) = commitHtml(u, text, Way.REPLACE)
        when (url.scheme) {
            "about" -> shows(html.orEmpty(), url)
            "data" -> { val m = Regex("data:([^,]*),([\\s\\S]*)").matchEntire(target); val b = m?.let { dataBytes(it.groupValues[1], it.groupValues[2]) }
                if (b == null) shows("") else shows(if (MimeType.parse(m.groupValues[1].substringBefore(";base64"))?.essence.let { it == "text/html" || it == "application/xhtml+xml" || it == "image/svg+xml" }) b.decodeToString() else "<pre>" + b.decodeToString().replace("&", "&amp;").replace("<", "&lt;") + "</pre>", url) }
            "http", "https", "app" -> {
                if (url.scheme == "app" && (asks.isForeign || c.isForeign)) { refuse(target, "A foreign page cannot open pages of the app.", null); shows(""); return }
                mutable.update { it.copy(isLoading = true, error = null) }
                navigation = lane.launch { fetchDocument(url, Way.REPLACE, from, asks.asker(url), false, cache, null) }
            }
            "tel", "mailto", "sms" -> if (isActive()) { if (root.isForeign || isForeign) ask(KiteWebQuestion.OtherApp(documentUrl.hostname, target) { if (it) openAway(target) }) else openAway(target) }
            else -> { refuse(target, "A frame cannot open an address with ${url.scheme}:.", null); shows("") }
        }
    }
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    private fun dataBytes(kind: String, text: String): ByteArray? { val b = KiteUrl.percentDecode(text); return if (!kind.trim().endsWith("base64", true)) b else try { kotlin.io.encoding.Base64.withPadding(kotlin.io.encoding.Base64.PaddingOption.PRESENT_OPTIONAL).decode(b.decodeToString().filter { !it.isWhitespace() }) } catch (_: IllegalArgumentException) { null } }

    /** A frame of this page goes to another origin. It becomes a page of its own. */
    private fun frame(m: FromPage.Worker) {
        val o = try { Json.parseToJsonElement(m.text).jsonObject.mapValues { it.value.jsonPrimitive.content } } catch (e: IllegalArgumentException) { throw ProtocolException("a frame that is none") }
        val u = KiteUrl.parse(o["url"].orEmpty()) ?: return
        val p = ties[m.id] ?: run {
            if (root.count() >= FRAMES || around().size > 8) { refuse(u.href(), "The page has too many frames.", null); runner?.send(ToPage.Worker(m.id, "loaded", "", null)); return }
            KiteWebPage(engine).also { p -> p.container = this; p.openerLink = m.id; p.openerDocument = document; ties[m.id] = p; engine.pages.add(p); inside.update { it + (m.id to p) } }
        }
        val outer = sandbox
        p.inherited = o["policy"].orEmpty(); p.frameRules = o["rules"].orEmpty()
        p.frameSandbox = o["sandbox"]?.lowercase()?.split(' ', '\t', '\n', '\r', '\u000C')?.filter { it.isNotEmpty() }?.toSet()?.let { s -> if (outer != null) s intersect outer else s } ?: outer
        p.windowName = o["name"].orEmpty(); p.baseUrl = o["base"].orEmpty()
        o["size"]?.let { p.sized(it) }
        val method = o["method"] ?: "GET"
        p.goInFrame(u, FromPage.Navigate(u.href(), "", method, m.bytes, o["mime"].orEmpty(), true, false, documentUrl.href(true)), this, "default", o["html"])
    }
    private var baseUrl = ""
    private fun within(): Sequence<KiteWebPage> = sequence { yield(this@KiteWebPage); for (f in inside.value.values) yieldAll(f.within()) }
    /** Whether another page shows this one in a frame. */
    @InternalKiteWebApi
    public val isFramed: Boolean get() = container != null
    private fun count(): Int = inside.value.values.sumOf { 1 + it.count() }
    /** The size of the frame in the page around it. A view that shows the frame knows it better. */
    private fun sized(text: String) {
        val (w, h) = text.split(' ').map { it.toFloatOrNull() ?: 0f }.takeIf { it.size == 2 } ?: return
        if (view != null) return
        val v = container!!.viewport; viewport = ToPage.Viewport(w, h, v.density, v.screenWidth, v.screenHeight, v.settings); runner?.send(viewport)
    }
    /** Whether the pages around allow the answer to stand in them. */
    private fun mayStand(h: Head, all: List<KiteOrigin> = around()): Boolean {
        ContentPolicy.ancestors(ContentPolicy.of(h.headers, h.url.href()), all.map { it.toString() })?.let { return it }
        val own = KiteOrigin.of(h.url)
        val x = h.headers.filter { it.first.equals("x-frame-options", true) }.flatMap { it.second.split(',') }.map { it.trim().lowercase() }.toSet()
        return if ("deny" in x || x.size > 1 && x.any { it == "sameorigin" || it == "allowall" }) false else if (x == setOf("sameorigin")) all.all { it == own } else true
    }
    /** The frame shows its document, or that there is none. */
    private fun tellAround() { if (container != null) tie?.main?.runner?.send(ToPage.Worker(openerLink, "loaded", "", null)) }

    private suspend fun fetchDocument(url: KiteUrl, way: Way, from: FromPage.Navigate?, by: Asker, byPerson: Boolean, cache: String, restores: Entry?) {
        val me = currentCoroutineContext()[Job]!!
        val method = from?.method?.ifEmpty { "GET" } ?: "GET"
        var w: Waiting? = null
        val headers = if (from != null && from.contentType.isNotEmpty()) listOf("Content-Type" to from.contentType) else emptyList()
        // The cookies and the cache are those of the site that opens, not of the one that asked.
        val into = if (container != null) by else Asker(by.origin, by.referrer, by.topUrl, by.isForeign, engine.sites.of(siteOf(url)), by.chain, siteOf(url))
        val body = CompletableDeferred<Head?>()
        val load = lane.launch {
            try {
                engine.network.fetch(Fetch(url, method, headers, from?.body, if (container != null) "iframe" else "document", "navigate", "include", cache, "follow", isNavigation = true, byPerson = byPerson, rules = frameRules), into,
                    head = { h -> w = Waiting(h); body.complete(h) }, data = { w!!.parts.send(it) })
                body.complete(null)
            } catch (e: CancellationException) { w?.error = "The load was stopped."; throw e }
            catch (e: FetchError) { if (!body.completeExceptionally(e)) w?.error = e.message }
            catch (e: Exception) { val f = FetchError(e.message ?: "Nothing answered."); if (!body.completeExceptionally(f)) w?.error = f.message }
            finally { w?.parts?.close() }
        }
        val head = try { body.await() } catch (e: FetchError) {
            if (container == null && e.isHttpsFailure && e.url != null && e.reason != LoadException.Reason.CERTIFICATE) {
                // The person decides whether a page may come without encryption.
                val yes = CompletableDeferred<Boolean>()
                val q = KiteWebQuestion.NoEncryption(url.hostname, url.href()) { yes.complete(it) }
                ask(q)
                if (try { yes.await() } finally { q.refuse() }) { engine.allowHttp(url); fetchDocument(url, way, from, by, byPerson, cache, restores); return }
            }
            if (e.reason == LoadException.Reason.PRIVATE || e.setting != null) refuse(e.url?.href() ?: url.href(), e.message!!, e.setting)
            mutable.update { it.copy(isLoading = false, error = PageError(url.href(), e.message!!, e.reason)) }
            stages.value = document to 2
            if (container != null) commitHtml(KiteUrl.parse("about:blank")!!, "<body style='font: 14px sans-serif; color: gray'>", Way.REPLACE)
            return
        } catch (e: CancellationException) { load.cancel(); throw e }
        if (!me.isActive) { load.cancel(); return }
        val got = w
        if (head == null || got == null || head.status == 204 || head.status == 205) { load.cancel(); mutable.update { it.copy(isLoading = false) }; tellAround(); return }
        got.job = load
        if (container != null && !mayStand(head)) { load.cancel(); refuse(head.url.href(), "${head.url.hostname} does not want to stand in a frame of this page.", null); commitHtml(KiteUrl.parse("about:blank")!!, "", Way.REPLACE); return }
        val type = head.header("content-type")?.let { MimeType.parse(it)?.essence } ?: "text/html"
        val disposition = head.header("content-disposition").orEmpty()
        if (disposition.trim().startsWith("attachment", true) || !isShown(type)) {
            mutable.update { it.copy(isLoading = false) }; tellAround()
            if (sandbox?.contains("allow-downloads") == false) { load.cancel(); return }
            offer(head.url, nameOf(head.url, disposition, null), head.header("content-length")?.toLongOrNull(), type, got)
            return
        }
        ownSandbox = ContentPolicy.sandbox(ContentPolicy.of(head.headers, head.url.href()))
        commit(head.url, got, null, way, restores, from?.referrer.orEmpty().let { r -> KiteUrl.parse(r)?.let { if (KiteOrigin.of(it) == KiteOrigin.of(head.url)) r else KiteOrigin.of(it).toString() + "/" } ?: "" }, from != null && !isUsed)
    }
    private fun isShown(type: String) = type.startsWith("text/") && type != "text/calendar" && type != "text/csv" && type != "text/vcard" || type.endsWith("+xml") || type.endsWith("/xml") || type.endsWith("json") || type.startsWith("image/") || type == "application/javascript"

    private fun commitHtml(url: KiteUrl, html: String, way: Way, restores: Entry? = null) { mutable.update { it.copy(isLoading = true, error = null) }; ownSandbox = null; commit(url, null, html, way, restores) }

    /** The old page ends and the new one begins. */
    private fun commit(url: KiteUrl, body: Waiting?, html: String?, way: Way, restores: Entry?, referrer: String = "", goesOn: Boolean = false) {
        drop()
        document++
        documentUrl = url; isUsed = false
        for (n in ties.keys.toList()) untie(n)
        peers.clear(); lastPeer = -1
        val around = container; val known = html == null && engine.isOwn(url)
        // What the app gives to its pages stays out of frames.
        val own = known && around == null
        isForeign = if (html == null) !known else around?.isForeign == true
        origin = if (html == null && sandbox?.contains("allow-same-origin") != false) KiteOrigin.of(url) else KiteOrigin.opaque()
        site = around?.root?.site ?: if (html == null) siteOf(url) else "null"
        // A page can say that it wants to know nothing of the other window.
        openerPolicy = body?.head?.header("cross-origin-opener-policy").orEmpty().substringBefore(';').trim()
        if (around == null) tie?.let { o -> if (html == null && o.origin != origin && (openerPolicy == "same-origin" || openerPolicy == "noopener-allow-popups" || o.openerPolicy == "same-origin")) leave() }
        store = if (around != null) around.root.store else if (html == null) engine.sites.of(site).also { engine.sites.visit(it, isForeign) } else SiteStore("null", engine::now)
        scriptsRun = (if (html == null) engine.runsScripts(url) else around?.scriptsRun == true) && sandbox?.contains("allow-scripts") != false
        waiting = body
        loadedStage = -1; stages.value = document to -1
        wasTyped = false
        // The entry of the history.
        val e = if (way == Way.STAY && restores != null) restores.also { it.document = document; it.inner = 0 } else Entry(url.href(), document, 0)
        e.html = html
        when {
            way == Way.STAY && restores != null -> {}
            way == Way.REPLACE && at >= 0 -> history[at] = e
            else -> { if (goesOn) history.getOrNull(at)?.isSkipped = true; while (history.size > at + 1) history.removeAt(history.size - 1); history.add(e); at = history.size - 1; if (history.size > 50) { history.removeAt(0); at-- } }
        }
        val maker = config.maker ?: throw IllegalStateException("The engine has nothing that shows pages. Make it with KiteWebEngine(...) of the module kiteweb.")
        if (scriptsRun) engine.makeRoom(this)
        val number = document
        val part = Part(); main = part
        workers = if (scriptsRun) hub(maker, number) else null
        val r = Runner(maker, PageSettings(engine.userAgent(url), config.languages, scriptsRun, config.scriptMemory, scriptStack, config.pageMemory), Host(number, part)) { failure -> lane.launch { ended(number, failure) } }
        runner = r; part.runner = r
        view?.reset()
        r.send(viewport)
        if (scriptsRun && !origin.isOpaque) {
            showStorage()
            session["$site $origin"]?.let { m -> r.send(ToPage.Storage(1, origin.toString(), m.entries.map { it.key to it.value })) }
        }
        if (known && !root.isForeign) config.media?.let { p -> media = MediaHub(p, MediaLoads(engine.network, engine.lane, engine.scope) { asker(null) }, { x -> r.send(x) }, players) }
        val options = buildJsonObject { put("paints", true); put("app", own); if (around != null) { put("framed", if (around.container != null) 2 else 1); if (html != null && baseUrl.isNotEmpty()) put("base", baseUrl); if (html != null && inherited.isNotEmpty()) put("policy", inherited) } else if (tie != null) put("opener", true); if (origin.isOpaque) put("opaque", true); put("frames", true); if (config.windowsNeedNoTap) put("windows", true); media?.let { put("media", it.options) }; engine.siteCss(url)?.let { put("css", it) } }.toString()
        r.send(ToPage.Open(url.href(), html, referrer, windowName, scriptsRun, options))
        if (own) for ((a, n, _) in gifts) if (a.covers(url)) r.send(ToPage.Expose(n))
        if (own) tellElements(r)
        if (restores != null && (restores.x != 0f || restores.y != 0f)) r.send(ToPage.GoTo(restores.x, restores.y))
        r.send(ToPage.Visible(isShown || view == null)); if (hasFocus) r.send(ToPage.Focus(true))
        mutable.update { PageState(url.href(), "", null, true, false, false, isForeign, url.hostname, body?.head?.isEncrypted ?: (url.scheme == "app"), scriptsRun) }
        tellHistory()
        watch(r)
    }

    /** The workers of the document [number]. Each has a script engine and a thread of its own. */
    private fun hub(maker: PageHalfMaker, number: Int): WorkerHub<Part> {
        val rights = PageSettings(engine.userAgent(documentUrl), config.languages, true, minOf(config.scriptMemory, WORKER_MEMORY), scriptStack, config.pageMemory)
        return WorkerHub(WORKERS, make = { _, open -> Part().also { p -> p.runner = Runner(maker, rights, Host(number, p)) { failure -> if (failure != null) lane.launch { config.log("A worker of ${documentUrl.href()} ended with an error: ${failure.stackTraceToString()}"); workers?.take(p, FromPage.Worker(0, "closed", "", null), "", "") } }.also { it.send(open) } } }, send = { to, m -> to.runner?.send(m) }, end = { it.drop() })
    }

    private fun restart(e: Entry, way: Way, cache: String) { val h = e.html; if (h != null) commitHtml(KiteUrl.parse(e.url)!!, h, way, e) else go(KiteUrl.parse(e.url)!!, way, null, false, cache = cache, restores = e) }
    private fun traverse(to: Int) {
        val e = history.getOrNull(to) ?: return
        at = to
        if (e.document == document && runner != null) { runner?.send(ToPage.Traverse(e.inner)); tellHistory() } else restart(e, Way.STAY, "force-cache")
    }
    /** Entries that a script made while nobody touched the page are no place to go back to. */
    private fun backTarget(): Int? { var i = at - 1; while (i >= 0 && history[i].isSkipped) i--; return i.takeIf { it >= 0 } }
    private fun tellHistory() { mutable.update { it.copy(canGoBack = backTarget() != null, canGoForward = at < history.size - 1) } }

    private fun drop() {
        for (f in inside.value.values) f.end()
        media?.close(); media = null
        runner = null; workers?.workers?.toList()?.forEach { it.drop() }; workers = null; main.drop()
        waiting?.job?.cancel(); waiting = null
        frameJob?.cancel(); frameJob = null
        for (e in evaluations.values) e.completeExceptionally(KiteWebScriptException("The page is gone.")); evaluations.clear(); for (p in pictures.values) p.complete(null); pictures.clear()
        for (q in asked.value) if (q !is KiteWebQuestion.Download) q.refuse()
    }
    /** Tells the page half what its site stores now. */
    internal fun showStorage() { val m = store?.local?.get(origin.toString()).orEmpty(); main.runner?.send(ToPage.Storage(0, origin.toString(), m.entries.map { it.key to it.value })) }
    /** Ends the page but keeps its address, so that it can come back. */
    internal fun sleep() { drop(); mutable.update { it.copy(isLoading = false) } }
    internal fun end() {
        if (isClosed) return
        isClosed = true; navigation?.cancel(); leave(); drop(); opener?.root?.opened?.update { it - this }; container?.inside?.update { m -> m.filterValues { it !== this } }; for (w in opened.value) w.end(); for (q in asked.value) q.refuse(); engine.pages.remove(this)
    }
    private fun ended(number: Int, failure: Throwable?) {
        if (number != document || failure == null) return
        config.log("The page ${documentUrl.href()} ended with an error: ${failure.stackTraceToString()}")
        media?.close(); media = null
        runner = null; workers?.workers?.toList()?.forEach { it.drop() }; workers = null; main.databases?.gone(main); main.databases = null
        mutable.update { it.copy(isLoading = false, hasCrashed = true) }; stages.value = document to 2
    }
    /** Looks whether the page still pauses now and then. */
    private fun watch(r: Runner) {
        lane.launch {
            while (runner === r) {
                delay(1000)
                val b = r.busySince
                val isStuck = b >= 0 && r.clock() - b > 5000
                if (isStuck && slow == null && runner === r) {
                    if (!isShown && view == null && opener == null && shownAt > 0) { refuse(documentUrl.href(), "The scripts of a hidden page did not end, so they were stopped.", null); r.stopScripts(); continue }
                    var until = 0L
                    val q = KiteWebQuestion.TooSlow(documentUrl.hostname, stop = { r.stopScripts() }, wait = { until = 1 })
                    slow = q; ask(q)
                    while (runner === r && !q.isOver) { delay(500); if (r.busySince.let { it < 0 || r.clock() - it < 1000 }) q.gone() }
                    slow = null
                    if (until > 0) delay(10_000)
                }
            }
        }
    }

    // ---- Downloads ----

    private fun nameOf(url: KiteUrl, disposition: String, wish: String?): String {
        val star = Regex("filename\\*\\s*=\\s*(?:UTF-8|utf-8)''([^;]+)").find(disposition)?.groupValues?.get(1)?.let { KiteUrl.utf8Decode(KiteUrl.percentDecode(it)) }
        val plain = Regex("filename\\s*=\\s*(?:\"((?:[^\"\\\\]|\\\\.)*)\"|([^;]+))").find(disposition)?.let { m -> m.groupValues[1].replace(Regex("\\\\(.)"), "$1").ifEmpty { m.groupValues[2].trim() } }
        val n = star ?: plain ?: wish?.ifEmpty { null } ?: KiteUrl.utf8Decode(KiteUrl.percentDecode(url.path.lastOrNull().orEmpty()))
        // Only a name, never a way through folders.
        return n.substringAfterLast('/').substringAfterLast('\\').filter { it >= ' ' && it !in "<>:\"|?*\u202E\u202D" }.trim().trimStart('.').take(200).ifEmpty { "download" }
    }
    private fun offer(url: KiteUrl, name: String, size: Long?, type: String, w: Waiting) {
        ask(KiteWebQuestion.Download(url.hostname.ifEmpty { documentUrl.hostname }, url.href(), name, size, type, take = { save ->
            lane.launch {
                try { save { w.parts.receiveCatching().getOrNull() ?: w.error?.let { throw LoadException(it) } } } catch (e: LoadException) { config.log("The file $name did not come whole: ${e.message}") } finally { w.job?.cancel() }
            }
        }, no = { w.job?.cancel() }))
    }

    // ---- Answers to the page half ----

    /** Takes the messages of one page half. Nothing it says is believed. */
    private inner class Host(private val number: Int, private val part: Part) : PageHost {
        private val queue = Channel<FromPage>(Channel.UNLIMITED)
        init { lane.launch { for (m in queue) { if (number != document) break; try { if (part === main) receive(m) else fromWorker(m, part) } catch (e: ProtocolException) { refuse(documentUrl.href(), "A page sent a wrong message: ${e.message}", null) } } } }
        override fun send(message: FromPage) { queue.trySend(message) }
        override fun ask(question: Question): Answer = try {
            block { withContext(if (isPageAlone) currentCoroutineContext() else engine.lane) { answer(question) } }
        } catch (e: IllegalStateException) { if (question is Question.Fetch) Answer.Response(question.url, 0, "", emptyList(), ByteArray(0), "The page cannot wait here.") else Answer.Text(null) }
        private suspend fun answer(q: Question): Answer {
            if (number != document || part !== main && q !is Question.Fetch) return Answer.Text(null)
            return when (q) {
                is Question.Cookie -> Answer.Text(own(q.url)?.let { store!!.cookies.header(it, forScript = true, isCrossSite = isOutsider()) } ?: "")
                is Question.Dialog -> {
                    val done = CompletableDeferred<String?>()
                    val kind = when (q.kind) { "alert" -> KiteWebQuestion.Dialog.Kind.Alert; "confirm" -> KiteWebQuestion.Dialog.Kind.Confirm; else -> KiteWebQuestion.Dialog.Kind.Prompt }
                    if (view == null) { root.lines.tryEmit("${q.kind}: ${q.text}") }
                    val d = KiteWebQuestion.Dialog(documentUrl.hostname, kind, q.text.take(10_000), q.value.take(10_000)) { done.complete(it) }
                    this@KiteWebPage.ask(d); Answer.Text(done.await())
                }
                is Question.Fetch -> {
                    val u = KiteUrl.parse(q.url) ?: return Answer.Response(q.url, 0, "", emptyList(), ByteArray(0), "No address.")
                    var head: Head? = null; val parts = ArrayList<ByteArray>()
                    try { engine.network.fetch(Fetch(u, q.method, q.headers, q.body, q.destination, if (q.mode == "no-cors") "no-cors" else "cors", rules = q.rules), asker(u), { head = it }, { parts.add(it) }) } catch (e: FetchError) { return Answer.Response(q.url, 0, "", emptyList(), ByteArray(0), if (e.policies != null) "!#" + e.policies else e.message) }
                    val all = ByteArray(parts.sumOf { it.size }); var i = 0; for (p in parts) { p.copyInto(all, i); i += p.size }
                    head!!.let { Answer.Response(it.url.href(), it.status, it.statusText, it.headers.filter { h -> !h.first.startsWith(":") }, all, null) }
                }
            }
        }
    }
    /** Whether another site stands around this frame. */
    private fun isOutsider() = around().any { !it.isSameSite(origin) }
    /** An address of the origin of this page, or null. */
    private fun own(url: String): KiteUrl? = KiteUrl.parse(url)?.takeIf { !origin.isOpaque && KiteOrigin.of(it) == origin }

    /** A worker loads and talks, but has nothing to show. */
    private fun fromWorker(m: FromPage, part: Part) {
        when (m) {
            is FromPage.Request -> if (m.destination != "document") request(m, part)
            is FromPage.WantFrame -> part.frame = lane.launch { delay(16); part.runner?.let { it.send(ToPage.Frame(it.clock())) } }
            is FromPage.ScriptsEnded -> { refuse(documentUrl.href(), "The scripts of a worker ended: ${m.reason}", null); workers?.take(part, FromPage.Worker(0, "closed", "", null), "", "") }
            is FromPage.Cancel, is FromPage.Console, is FromPage.Uncaught, is FromPage.SocketConnect, is FromPage.SocketSend, is FromPage.SocketClose, is FromPage.Worker, is FromPage.Broadcast, is FromPage.Database, is FromPage.Feature -> receive(m, part)
            else -> {}
        }
    }
    /** Tells the other pages and workers of the origin, as far as they share their storage. */
    private fun broadcast(m: FromPage.Broadcast, from: Part) {
        if (origin.isOpaque || m.origin != origin.toString()) return
        val all = ToPage.Broadcast(m.origin, m.name, m.text, m.bytes)
        for (p in engine.pages) if (p.store === store && p.origin == origin) for (x in listOf(p.main) + p.workers?.workers.orEmpty()) if (x !== from) x.runner?.send(all)
    }

    private fun receive(m: FromPage, part: Part = main) {
        val loads = part.loads; val sockets = part.sockets
        when (m) {
            is FromPage.Request -> request(m, part)
            is FromPage.Cancel -> loads.remove(m.id)?.cancel()
            is FromPage.Worker -> if (part === main && (m.id <= 0 || m.id in ties || m.kind == "frame")) across(m) else workers?.take(part, m, "", documentUrl.href(true))
            is FromPage.Broadcast -> broadcast(m, part)
            is FromPage.Database -> if (!origin.isOpaque) store!!.databases(origin.toString()).let { part.databases = it; it.take(part, m) }
            is FromPage.Media -> media?.take(m)
            is FromPage.Title -> { val t = m.text.take(1000); history.getOrNull(at)?.title = t; mutable.update { it.copy(title = t) } }
            is FromPage.Icon -> mutable.update { it.copy(icon = m.url) }
            is FromPage.Address -> address(m)
            is FromPage.Loading -> { if (m.state > loadedStage) loadedStage = m.state; stages.value = document to loadedStage; if (m.state == 2) { mutable.update { it.copy(isLoading = navigation?.isActive == true) }; tellAround() } }
            is FromPage.Navigate -> KiteUrl.parse(m.url)?.let { u -> if (m.target.lowercase() in NEAR && container != null) goAround(u, m, m.target.lowercase() == "_top") else if (m.target == "_self" || m.target.isEmpty() || m.target == "_top" || m.target == "_parent") go(u, if (m.isReplacing) Way.REPLACE else Way.NEW, m, isActive()) else window(u, m) }
            is FromPage.OpenWindow -> KiteUrl.parse(m.url)?.let { window(it, FromPage.Navigate(m.url, m.name, "GET", null, "", false, true, if ("noreferrer" in m.features) "" else documentUrl.href(true)), m.link) }
            is FromPage.Traverse -> if (container != null && at + m.delta !in history.indices) root.let { r -> if (isActive()) r.traverse((r.at + m.delta).coerceIn(0, maxOf(0, r.history.size - 1))) } else traverse((at + m.delta).coerceIn(0, maxOf(0, history.size - 1)))
            is FromPage.CloseWindow -> if (opener != null) end()
            is FromPage.Console -> root.lines.tryEmit("${m.level}: ${m.text}")
            is FromPage.Uncaught -> root.lines.tryEmit("error: ${m.message}" + if (m.url.isNotEmpty()) " (${m.url}:${m.line})" else "")
            is FromPage.Evaluated -> evaluations.remove(m.id)?.let { d -> if (m.error != null) d.completeExceptionally(KiteWebScriptException(m.error!!)) else d.complete(m.json) }
            is FromPage.Call -> call(m)
            is FromPage.Post -> if (!isForeign) for ((a, f) in listeners.toList()) if (a.covers(documentUrl)) f(m.json)
            is FromPage.StorageWrite -> storage(m)
            is FromPage.CookieWrite -> own(m.url)?.let { store!!.cookies.set(it, m.text, fromScript = true, isCrossSite = isOutsider()) }
            is FromPage.SocketConnect -> connect(m, part)
            is FromPage.SocketSend -> sockets[m.id]?.trySend { s -> m.text?.let { s.send(it) }; m.bytes?.let { s.send(it) } }
            is FromPage.SocketClose -> sockets[m.id]?.trySend { s -> s.close(m.code, m.reason) }
            is FromPage.Picker -> pick(m)
            is FromPage.Download -> KiteUrl.parse(m.url)?.let { download(it, m) }
            is FromPage.WantFrame -> { val v = view; if (v != null) v.receive(m) else frameJob = lane.launch { delay(16); frame() } }
            is FromPage.ScriptsEnded -> { scriptsRun = false; refuse(documentUrl.href(), "The scripts of the page ended: ${m.reason}", null); mutable.update { it.copy(runsScripts = false) }; if (loadedStage < 2) mutable.update { it.copy(isLoading = false) } }
            is FromPage.Feature -> config.log("${documentUrl.href()} asked for ${m.name}, which KiteWeb does not have.")
            is FromPage.Snapshot -> pictures.remove(m.id)?.complete(if (m.png.isEmpty()) null else KiteWebPicture(m.png, m.width, m.height))
            is FromPage.Fullscreen, is FromPage.Wake -> view?.receive(m)
            is FromPage.Clipboard -> if (isActive()) view?.receive(m) else refuse(documentUrl.href(), "A page wanted to write to the clipboard without a tap.", null)
            else -> view?.receive(m)
        }
    }

    private fun request(m: FromPage.Request, part: Part) {
        val r = part.runner ?: return; val loads = part.loads
        val url = KiteUrl.parse(m.url)
        if (url == null) { r.send(ToPage.ResponseEnd(m.id, "'${m.url}' is not an address.")); return }
        // The document that this page was made for has already begun to come.
        val w = waiting
        if (m.destination == "document" && w != null && url.href(true) == documentUrl.href(true)) {
            waiting = null
            loads[m.id] = lane.launch {
                r.send(ToPage.ResponseStart(m.id, w.head.url.href(), w.head.status, w.head.statusText, w.head.headers.filter { !it.first.equals("set-cookie", true) }, "basic"))
                try { for (b in w.parts) pieces(b) { r.send(ToPage.ResponseData(m.id, it)) }; r.send(ToPage.ResponseEnd(m.id, w.error)) } finally { w.job?.cancel(); loads.remove(m.id) }
            }
            return
        }
        if (loads.size > 2000) { r.send(ToPage.ResponseEnd(m.id, "The page has too many requests at once.")); return }
        val integrity = m.rules.substringAfterLast('\n').takeIf { it.startsWith("I ") }?.substring(2).orEmpty(); val rules = if (integrity.isEmpty()) m.rules else m.rules.substringBeforeLast('\n', "")
        val whole = if (integrity.isEmpty()) null else ArrayList<ByteArray>(); var start: ToPage.ResponseStart? = null
        loads[m.id] = lane.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                engine.network.fetch(Fetch(url, m.method, m.headers, m.body, m.destination, if (m.destination == "document") "same-origin" else m.mode, m.credentials, m.cache, m.redirect, rules = rules), asker(url),
                    head = { h ->
                        // A page that does not want to stand here, or that has no origin, becomes a page of its own.
                        if (m.destination == "document" && (!mayStand(h, listOf(origin) + around()) || ContentPolicy.sandbox(ContentPolicy.of(h.headers, h.url.href()))?.contains("allow-same-origin") == false)) throw FetchError("The frame is a page of its own.", stranger = h.url)
                        if (whole != null && h.kind == "opaque") throw FetchError("The page has a hash for the answer, which it may not read.")
                        val s = ToPage.ResponseStart(m.id, h.url.href(), h.status, h.statusText, h.headers, h.kind); if (whole == null) r.send(s) else start = s
                    }, data = { b -> if (whole != null) whole.add(b) else pieces(b) { r.send(ToPage.ResponseData(m.id, it)) } })
                if (whole != null) {
                    val all = ByteArray(whole.sumOf { it.size }); var i = 0; for (b in whole) { b.copyInto(all, i); i += b.size }
                    if (!ContentPolicy.isWhole(integrity, all)) throw FetchError("The answer is not the one that the page has a hash for.")
                    start?.let { r.send(it) }; pieces(all) { r.send(ToPage.ResponseData(m.id, it)) }
                }
                r.send(ToPage.ResponseEnd(m.id, null))
            } catch (e: FetchError) {
                if (e.reason == LoadException.Reason.PRIVATE || e.setting != null) refuse(m.url, e.message!!, e.setting)
                val on = e.stranger
                r.send(ToPage.ResponseEnd(m.id, if (on != null) "!>" + on.href() else if (e.policies != null) "!#" + e.policies else if (e.isFinal) "!" + e.message else e.message))
            } catch (e: CancellationException) { throw e } catch (e: Exception) { r.send(ToPage.ResponseEnd(m.id, e.message ?: "Nothing answered.")) }
            finally { loads.remove(m.id) }
        }
    }
    private inline fun pieces(b: ByteArray, use: (ByteArray) -> Unit) { if (b.size <= 65536) use(b) else for (i in b.indices step 65536) use(b.copyOfRange(i, minOf(b.size, i + 65536))) }

    /** The page changed its own address. It can do that only inside of its origin. */
    private fun address(m: FromPage.Address) {
        val u = KiteUrl.parse(m.url) ?: return
        if (KiteOrigin.of(u) != origin && u.href(true) != documentUrl.href(true)) { refuse(m.url, "A page claimed an address that is not its own.", null); return }
        documentUrl = u
        val old = history.getOrNull(at) ?: return
        if (m.isNew) {
            while (history.size > at + 1) history.removeAt(history.size - 1)
            if (!isUsed) old.isSkipped = true
            history.add(Entry(m.url, document, m.index).also { it.html = old.html; it.title = old.title }); at = history.size - 1
            if (history.size > 50) { history.removeAt(0); at-- }
        } else {
            val i = history.indices.firstOrNull { history[it].document == document && history[it].inner == m.index } ?: at
            at = i; val e = history[i]
            if (e.url != m.url) history[i] = Entry(m.url, document, m.index, e.isSkipped).also { it.x = e.x; it.y = e.y; it.html = e.html }
        }
        mutable.update { it.copy(url = m.url) }; tellHistory()
    }

    /** Something for a window that this page opened, or for the page that opened this one. The page half names itself, and that is not believed. */
    private fun across(m: FromPage.Worker) {
        if (m.kind == "frame") { frame(m); return }
        val to = (when { m.id == 0 -> tie; m.id > 0 -> ties[m.id]; m.id == -1 -> root.takeIf { it !== container && it !== this }; else -> peers[m.id] })?.takeIf { !it.isClosed } ?: return
        val id = if (m.id == 0) openerLink else if (m.id > 0) 0 else if (to.container?.container != null && to.root === this) -1 else to.peers.entries.firstOrNull { it.value === this }?.key ?: (--to.lastPeer).also { to.peers[it] = this }
        when (m.kind) {
            "post" -> {
                val (target, from, data) = m.text.split('\n', limit = 3).takeIf { it.size == 3 } ?: return
                if (from == origin.toString() && (target == "*" || target == to.origin.toString())) to.main.runner?.send(ToPage.Worker(id, "post", "$from\n$data", m.bytes))
            }
            "port", "shut" -> to.main.runner?.send(ToPage.Worker(id, m.kind, m.text, m.bytes))
            "size" -> to.sized(m.text)
            "go" -> KiteUrl.parse(m.text)?.let { u ->
                if (m.id <= 0 && container != null) { if (m.id == -1 || m.id == 0) goAround(u, FromPage.Navigate(m.text, "", "GET", null, "", false, false, documentUrl.href(true)), m.id == -1); return }
                if (u.scheme == "app" && isForeign) refuse(m.text, "A foreign page cannot open pages of the app.", null)
                else to.go(u, Way.NEW, FromPage.Navigate(m.text, "", "GET", null, "", false, false, documentUrl.href(true)), false)
            }
            "end" -> if (m.id != 0) to.end()
            "stop" -> untie(m.id)
        }
    }
    private fun untie(id: Int) { ties.remove(id)?.let { if (it.container != null) { it.end(); return }; it.main.runner?.send(ToPage.Worker(0, "closed", "", null)); it.openerLink = 0 } }
    /** This window does not belong to its opener any more. */
    private fun leave() { val o = tie; if (o != null) { o.ties.remove(openerLink); o.main.runner?.send(ToPage.Worker(openerLink, "closed", "", null)) }; openerLink = 0 }

    /** A frame sends the page around it to another address. */
    private fun goAround(u: KiteUrl, m: FromPage.Navigate, isTop: Boolean) {
        val c = container ?: return; val to = if (isTop) root else c
        val s = sandbox
        val may = to.origin == origin && !origin.isOpaque || (if (to === root) (s == null || "allow-top-navigation" in s || "allow-top-navigation-by-user-activation" in s) && isActive() else false)
        if (!may) { refuse(u.href(), "A frame wanted to open another address in the page around it.", null); return }
        to.go(u, Way.NEW, m, isActive(), asks = this)
    }
    private fun window(u: KiteUrl, m: FromPage.Navigate, link: Int = 0) {
        val name = m.target.lowercase()
        if (container != null && name in NEAR) { goAround(u, m, name == "_top"); return }
        // A window of that name can be open already, in a frame of another origin.
        if (name.isNotEmpty() && !name.startsWith("_")) root.within().firstOrNull { it.windowName == m.target && it.container != null }?.let { it.goInFrame(u, m, this, "default"); return }
        if (sandbox?.contains("allow-popups") == false) { refuse(u.href(), "A frame that may not open windows wanted to open one.", null); return }
        if (!config.windowsNeedNoTap && !isActive()) { refuse(u.href(), "A page wanted to open a window without a tap.", null); return }
        touchedAt = Long.MIN_VALUE / 2
        if (u.scheme != "http" && u.scheme != "https" && u.scheme != "app" && u.scheme != "about") { go(u, Way.NEW, m, true, true); return }
        val w = onNavigate(NavigationRequest(u.href(), documentUrl.href(), true, true, !engine.isOwn(u)))
        if (w == Navigation.Refuse) return
        if (w == Navigation.Browser) { openAway(u.href()); return }
        if (root.opened.subscriptionCount.value == 0) { root.go(u, Way.NEW, m, true, asks = this); return }
        if (u.scheme == "app" && isForeign) { refuse(u.href(), "A foreign page cannot open pages of the app.", null); return }
        val p = engine.newPage(); p.opener = this; p.onNavigate = root.onNavigate; p.openOutside = root.openOutside; p.viewOpens = root.viewOpens; p.viewport = root.viewport; if (sandbox?.contains("allow-popups-to-escape-sandbox") == false) p.frameSandbox = sandbox; p.windowName = m.target.takeIf { !it.startsWith("_") }.orEmpty()
        if (link > 0) { ties[link] = p; p.openerLink = link; p.openerDocument = document }
        if (u.scheme == "about") p.commitHtml(u, "", Way.NEW) else { val by = asker(u); p.mutable.update { it.copy(isLoading = true) }; p.navigation = lane.launch { p.fetchDocument(u, Way.NEW, m, by, true, "default", null) } }
        root.opened.update { it + p }
    }

    private fun download(u: KiteUrl, m: FromPage.Download) {
        if (!isActive()) { refuse(m.url, "A page wanted to give a file without a tap.", null); return }
        val by = asker(u); val bytes = m.bytes
        lane.launch {
            if (bytes != null) { val w = Waiting(Head(u, 200, "", emptyList(), "basic", true)); w.parts.send(bytes); w.parts.close(); offer(u, nameOf(u, "", m.name), bytes.size.toLong(), "", w); return@launch }
            var w: Waiting? = null
            val j = lane.launch {
                try { engine.network.fetch(Fetch(u, isNavigation = true, credentials = "include", mode = "navigate", destination = "document"), by, { h -> w = Waiting(h).also { it.job = coroutineContext[Job] }; val x = w!!; offer(h.url, nameOf(h.url, h.header("content-disposition").orEmpty(), m.name), h.header("content-length")?.toLongOrNull(), h.header("content-type").orEmpty(), x) }, { w!!.parts.send(it) }) }
                catch (e: FetchError) { if (w == null) refuse(m.url, e.message!!, e.setting) else w!!.error = e.message } finally { w?.parts?.close() }
            }
            j.join()
        }
    }

    private fun pick(m: FromPage.Picker) {
        val r = runner ?: return
        if (view == null) return
        val host = documentUrl.hostname
        if (m.kind == "file") {
            ask(KiteWebQuestion.Files(host, m.accept.split(',').map { it.trim() }.filter { it.isNotEmpty() }, m.isMultiple) { files ->
                if (files == null) r.send(ToPage.Edit("pick", "${m.id}")) else { for (f in files) r.send(ToPage.Bytes(m.id, f.name, f.type, f.bytes)); r.send(ToPage.Ended(m.id)) }
            }); return
        }
        val list = try { Json.parseToJsonElement(m.options).jsonArray.map { it.jsonObject.let { o -> KiteWebQuestion.Pick.Entry(o.getValue("index").jsonPrimitive.int, o.getValue("text").jsonPrimitive.content, o["group"]?.jsonPrimitive?.contentOrNull, o.getValue("isDisabled").jsonPrimitive.boolean, o.getValue("isSelected").jsonPrimitive.boolean) } } } catch (e: IllegalArgumentException) { throw ProtocolException("a list that is none") } catch (e: NoSuchElementException) { throw ProtocolException("a list that is none") }
        ask(KiteWebQuestion.Pick(host, m.kind, m.value, list) { v -> r.send(ToPage.Edit("pick", if (v == null) "${m.id}" else "${m.id} $v")) })
    }

    private fun storage(m: FromPage.StorageWrite) {
        if (origin.isOpaque || m.origin != origin.toString()) return
        val map = if (m.area == 0) store!!.local.getOrPut(m.origin) { LinkedHashMap() } else session.getOrPut("$site ${m.origin}") { LinkedHashMap() }
        val k = m.key; val v = m.value
        if (k == null) map.clear() else if (v == null) map.remove(k) else { if (map.entries.sumOf { it.key.length + it.value.length } + k.length + v.length > LOCAL_LIMIT) return; map[k] = v }
        if (m.area == 0) {
            engine.sites.changed(store!!)
            for (p in engine.pages) if (p !== this && p.store === store && p.origin == origin) p.runner?.send(ToPage.StorageChanged(m.origin, k, v, documentUrl.href()))
        }
    }

    private fun connect(m: FromPage.SocketConnect, part: Part) {
        val r = part.runner ?: return; val sockets = part.sockets
        fun failed() = r.send(ToPage.SocketClosed(m.id, 1006, "", false))
        val u = KiteUrl.parse(m.url)
        if (u == null || u.scheme != "ws" && u.scheme != "wss" || sockets.size >= 255) { failed(); return }
        val loader = config.loader
        val target = KiteOrigin.of(u)
        if (u.scheme == "ws" && documentUrl.scheme != "http" && !target.isTrustworthy && !config.isInsecure(u)) { refuse(m.url, "A page with HTTPS cannot open a socket without it.", null); failed(); return }
        if (isForeign && isPrivateAddress(u.hostname) && !config.isAllowedPrivate(u)) { refuse(m.url, "A foreign page wanted to reach the private address ${u.hostname}.", "insecure(\"$target\")"); failed(); return }
        if (loader == null || config.requestFilter?.invoke(PageRequest(m.url, "GET", "websocket", site, isForeign)) == false) { refuse(m.url, "The socket to ${u.hostname} was refused.", if (loader == null) "loader(...)" else "requests"); failed(); return }
        val out = Channel<suspend (LoadSocket) -> Unit>(Channel.UNLIMITED); sockets[m.id] = out
        // Cookies of a socket are those of the same host with https.
        val twin = KiteUrl.parse(u.href())!!.also { it.scheme = if (u.scheme == "wss") "https" else "http" }
        val cross = !KiteOrigin.of(twin).isSameSite(origin)
        val headers = arrayListOf("User-Agent" to engine.userAgent(twin), "Origin" to origin.toString())
        store!!.cookies.header(twin, isCrossSite = cross).let { if (it.isNotEmpty()) headers.add("Cookie" to headerBytes(it)) }
        val j = lane.launch {
            var isTold = false
            try {
                loader.connect(LoadRequest(u.href(true), headers = headers, refusesPrivateAddresses = isForeign && !config.isAllowedPrivate(u)), m.protocols.split(',').map { it.trim() }.filter { it.isNotEmpty() }) { s ->
                    if (m.protocols.isNotEmpty() && s.protocol !in m.protocols.split(',').map { it.trim() } || m.protocols.isEmpty() && s.protocol.isNotEmpty()) throw LoadException("The server chose a protocol that the page did not offer.")
                    for ((n, v) in s.headers) if (n.equals("set-cookie", true)) store!!.cookies.set(twin, headerText(v), false, cross)
                    r.send(ToPage.SocketOpen(m.id, s.protocol, ""))
                    coroutineScope {
                        val sends = launch { for (f in out) f(s) }
                        while (true) when (val x = s.receive()) { null -> break; is String -> r.send(ToPage.SocketMessage(m.id, x, null)); is ByteArray -> r.send(ToPage.SocketMessage(m.id, null, x)) }
                        sends.cancel()
                    }
                    isTold = true; r.send(ToPage.SocketClosed(m.id, s.closeCode, s.closeReason, true))
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { config.log("The socket to ${m.url} ended: ${e.message}") }
            finally { sockets.remove(m.id); if (!isTold) failed() }
        }
        out.invokeOnClose { j.cancel() }
    }

    // ---- The bridge ----

    private var elements = emptyList<Pair<Address, String>>()
    private fun tellElements(r: Runner) { if (elements.isNotEmpty()) r.send(ToPage.Elements(elements.map { (a, s) -> if (!isForeign && a.covers(documentUrl)) s else "" })) }
    /** The app fills the places of the elements that match a selector of this list, on the pages of its address. The view tells the numbers of the selectors. */
    @InternalKiteWebApi
    public fun fill(list: List<Pair<String, String>>) {
        val all = list.map { (a, s) -> require(engine.isOwn(requireNotNull(KiteUrl.parse(a)) { "'$a' is not an address." })) { "$a is not a page of the app, so it cannot have composables." }; Address.of(a) to s }
        lane.launch { val had = elements.isNotEmpty(); elements = all; runner?.let { r -> if (all.isEmpty() && had) r.send(ToPage.Elements(emptyList())) else tellElements(r) } }
    }
    internal fun expose(a: Address, name: String, answer: suspend (String) -> String) {
        lane.launch { gifts.removeAll { it.first.toString() == a.toString() && it.second == name }; gifts.add(Triple(a, name, answer)); if (!isForeign && runner != null && a.covers(documentUrl)) runner?.send(ToPage.Expose(name)) }
    }
    private fun call(m: FromPage.Call) {
        val r = runner ?: return
        val g = if (isForeign) null else gifts.lastOrNull { it.second == m.name && it.first.covers(documentUrl) }
        if (g == null) { r.send(ToPage.ExposedResult(m.id, null, "The app gives this page no function ${m.name}.")); refuse(documentUrl.href(), "A page called ${m.name}, which it has no right to.", null); return }
        engine.scope.launch(Dispatchers.Default) {
            try { r.send(ToPage.ExposedResult(m.id, g.third(m.json), null)) } catch (e: CancellationException) { throw e } catch (e: Exception) { r.send(ToPage.ExposedResult(m.id, null, e.message ?: "The app could not answer.")) }
        }
    }
    private val pictures = HashMap<Int, CompletableDeferred<KiteWebPicture?>>()
    /**
     * Draws the page as it is now, without a window and the same on every platform. The page is laid out for a window of [width]
     * CSS pixels, and its scripts do not hear of that. [height] cuts the picture there, and without it the picture holds the whole
     * page, but at least what a window shows. A [width] of 0 is the width that the page has. [scale] is the number of pixels for each CSS pixel.
     *
     * Videos and frames of other origins stay empty. The picture of a page of a stranger may show what only the person should
     * see, so think before you send it anywhere.
     */
    public suspend fun snapshot(width: Int = 0, height: Int = 0, scale: Float = 1f): KiteWebPicture {
        require(width in 0..16384 && height in 0..65536 && scale > 0f && scale <= 8f) { "A picture of $width by $height with scale $scale is not possible." }
        val d = CompletableDeferred<KiteWebPicture?>()
        withContext(engine.lane) {
            val r = checkNotNull(runner) { "The page shows nothing. Load an address first." }
            val id = ++evaluated; pictures[id] = d
            r.send(ToPage.Snapshot(id, width.toFloat(), height.toFloat(), scale))
        }
        return checkNotNull(d.await()) { "The page closed before its picture was done." }
    }
    internal suspend fun evaluate(a: Address, code: String): String? {
        val d = CompletableDeferred<String?>()
        withContext(engine.lane) {
            val r = runner
            if (r == null || isForeign || !a.covers(documentUrl)) throw KiteWebScriptException("evaluate() is for $a, but the page is ${documentUrl.href()}.")
            if (!scriptsRun) throw KiteWebScriptException("The page ${documentUrl.href()} runs no scripts. Allow them with site(address, scripts = true) and scripts(...).")
            val id = ++evaluated; evaluations[id] = d
            r.send(ToPage.Evaluate(id, code, a.origin.toString()))
        }
        return d.await()
    }
    internal fun post(a: Address, json: String) { lane.launch { if (!isForeign && a.covers(documentUrl)) runner?.send(ToPage.Post(json, "app://")) } }
}

/** How many workers a document can have at once, and the memory of the script engine of each. */
private const val WORKERS = 16
private const val WORKER_MEMORY = 64 shl 20

/** On one thread a question is answered where it stands. */
internal expect val isPageAlone: Boolean

/** A picture of a page, from [KiteWebPage.snapshot]. [png] holds [width] by [height] pixels as a file, which every platform can read. */
public class KiteWebPicture internal constructor(public val png: ByteArray, public val width: Int, public val height: Int)
