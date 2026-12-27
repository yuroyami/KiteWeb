package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.layout.FontSource
import io.github.yuroyami.kiteweb.protocol.*
import io.github.yuroyami.kiteweb.script.*

/** What an app decides for a page. */
@InternalKiteWebApi
public class PageOptions(
    /** The size of the script engine's block in bytes, a power of two. */
    public val scriptMemory: Int = 256 shl 20,
    /** How much of the thread's stack the script engine may use. */
    public val scriptStack: Int = 6 shl 20,
    /** How many bytes the trees, styles and lists of the page may take. */
    public val memory: Long = 512L shl 20,
    /** How long one script may run, in milliseconds. */
    public val scriptTime: Double = 10_000.0,
    public val userAgent: String = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) KiteWeb/0.1 Mobile Safari/537.36",
    /** The fonts of the device. */
    public val fonts: FontSource = FontSource.None,
    /** Finds where words may be cut, for `hyphens: auto`. */
    public val hyphenator: io.github.yuroyami.kiteweb.layout.Hyphenator? = null,
    public val languages: List<String> = listOf("en-US", "en"),
)

/**
 * One page: its document, its scripts and all that belongs to it. One thread uses a page. The host sends it messages with
 * [receive] and gives it time with [run], and the page answers through [host].
 *
 * [clock] tells milliseconds that only go up.
 */
@InternalKiteWebApi
public class Page(internal val host: PageHost, private val clock: () -> Double, public val options: PageOptions = PageOptions()) : ScriptHost, PageHalf {
    internal val bindings = Bindings.shared
    internal val start = clock()
    internal val account = MemoryAccount(options.memory)
    internal var scriptsAllowed = true
    internal val loop = EventLoop(this)
    internal val elements = Elements(this)
    internal val images = Images(this)
    internal val scripts = Scripts(this)
    internal val loads = Loads(this)
    internal val frames = Frames(this)
    internal val workers = Workers(this)
    internal val slots = Slots(this)

    /** The window whose script runs at the bottom of the stack. */
    internal var entry: Window? = null

    /** The engine starts with the first script. */
    internal var engine: ScriptEngine? = null
        private set
    internal val windows = ArrayList<Window>()

    /** The window of the page itself. */
    internal var top: Window? = null

    public val document: KiteDocument? get() = top?.document
    internal var viewport: ToPage.Viewport = ToPage.Viewport(1280f, 720f, 1f, 1280f, 720f, "{}")

    /** The view is as high as the page. */
    internal var showsWholeHeight = false; private set

    internal val input = Input(this)
    internal val editor = Editor(this)
    internal val scenes = Scenes(this)
    internal val painter = Sender(this)
    internal val reading = Reading(this)
    /** The view shows the page, so frames go to the host. */
    internal var paints = false
    /** Whether a page opened this one and may talk to it. */
    internal var hasOpener = false; private set
    /** Windows open without a tap, which only tests want. */
    internal var opensFreely = false; private set
    /** The host half opens the frames of other origins. */
    internal var hasFrames = false; private set
    /** This page is a frame itself. The windows around it are objects that only send messages. */
    internal var isFramed = false; private set
    internal var isDeepFrame = false; private set
    internal var outer: ScriptHandle? = null
    internal var outermost: ScriptHandle? = null
    private var base = ""
    /** A person did what happens now, and held these keys. */
    internal var isPerson = false
    internal var clickModifiers = 0
    internal var isDark = false
    internal var isTouch = false
    internal var reducesMotion = false

    /** Shared by the windows of the page: who reports errors for which window. */
    internal var sharedMap: ScriptHandle? = null
    internal val decoders = ArrayList<WebDecoder>()
    internal var sockets = 0
    internal var calls = 0

    /** What `URL.createObjectURL` holds: the type and the bytes. */
    /** Grows when a canvas in the page gets other pixels. */
    internal var drawings = 0L
    internal val canvasRaster by lazy { io.github.yuroyami.kiteweb.paint.Raster() }
    internal val medias = Medias(this)
    /** Whether a person ever touched the page. Sound may begin only then. */
    internal val fulls = Fulls(this)
    /** The element that a press began at, while it does what it does. */
    internal var activatedFrom: KiteNode? = null
    internal var wasTapped = false
    internal val blobs = HashMap<String, Pair<String, ByteArray>>()

    internal fun now(): Double = clock() - start

    // ---- Objects ----

    private val objects = ArrayList<Any?>().apply { add(null) }
    private val free = ArrayList<Int>()
    private val freed = ArrayList<Int>()
    private var freeTrees = ArrayList<Int>()
    private val freedTrees = ArrayList<Int>()
    private var trees = 1

    /** How many objects the scripts can reach now. */
    public val objectCount: Int get() = objects.size - 1 - free.size - freed.size

    private fun number(o: Any): Int {
        val n = if (free.isEmpty()) { objects.add(null); objects.size - 1 } else free.removeAt(free.size - 1)
        objects[n] = o
        return n
    }

    internal fun number(o: WebObject): Int { if (o.number == 0) o.number = number(o as Any); return o.number }
    internal fun objectAt(number: Int): Any? = objects.getOrNull(number)

    /** The number of a new tree. */
    private fun newTree(): Int = if (freeTrees.isEmpty()) trees++ else freeTrees.removeAt(freeTrees.size - 1)

    override fun finalized(id: Int) {
        when (val o = objects.getOrNull(id)) {
            is KiteNode -> { o.scriptHandle = 0; if (o !is KiteElement) elements.forget(o) }
            is WebObject -> { o.number = 0; o.released(this) }
            else -> return
        }
        objects[id] = null
        freed.add(id)
    }

    override fun treeGone(tree: Int) { if (tree != 0) freedTrees.add(tree) }

    /** Numbers that went away can serve again when no script runs. */
    internal fun recycle() {
        free.addAll(freed); freed.clear()
        freeTrees.addAll(freedTrees); freedTrees.clear()
    }

    /** The top of the tree that decides how long the script object of [node] lives. */
    private fun topOf(node: KiteNode): KiteNode {
        if (node.isConnected) return node.ownerDocument
        var at = node
        while (true) {
            at = at.parent ?: (at as? KiteShadowRoot)?.host ?: (at as? KiteFragment)?.templateHost ?: return at
            if (at.scriptHandle != 0) return at
        }
    }

    internal fun windowOf(node: KiteNode): Window = windows.firstOrNull { it.document === node.ownerDocument } ?: top!!

    /** The object for scripts. In a tree where one node has a script object, the top has one too. */
    internal fun wrap(node: KiteNode): HostObject {
        val known = node.scriptHandle
        if (known != 0) return HostObject(known, 0)
        val top = topOf(node)
        val realm = windowOf(node).realm
        val iface = bindings.numbers.getValue(elements.interfaceOf(node))
        val tree = if (top === node) newTree() else { if (top.scriptHandle == 0) materialize(top); -top.scriptHandle }
        val n = number(node as Any)
        node.scriptHandle = n
        return HostObject(n, iface, realm, tree)
    }

    /** Makes the script object of a node now. */
    private fun materialize(node: KiteNode) {
        val e = engine!!
        val h = wrap(node)
        e.drop(e.handle(h.realm, h))
    }

    internal fun wrap(o: WebObject): HostObject {
        if (o.number != 0) return HostObject(o.number, 0)
        val owner = o.owner
        if (owner != null && owner.scriptHandle == 0) materialize(owner)
        return HostObject(number(o), bindings.numbers.getValue(o.iface), if (owner != null) windowOf(owner).realm else -1, if (owner != null) -owner.scriptHandle else 0)
    }

    /** Any value of the page as the engine takes it. */
    internal fun value(v: Any?, realm: Int): Any? = when (v) {
        is KiteNode -> wrap(v)
        is Window -> v.alias ?: wrap(v).let { if (it.realm == -1) HostObject(it.id, it.iface, realm, it.tree) else it }
        is WebObject -> wrap(v).let { if (it.realm == -1) HostObject(it.id, it.iface, realm, it.tree) else it }
        is List<*> -> v.map { value(it, realm) }
        else -> v
    }

    /** Closed windows whose global objects may still be in the memory of the engine. */
    internal var deadWindows = 0
    internal val closed = ArrayList<Window>()
    internal fun letGoOfWindows() {
        for (w in closed.filter { it.running == 0 }) { closed.remove(w); w.letGo() }
    }

    /** Keeps the lives of script objects in step with the trees. */
    internal val watcher = object : TreeListener {
        override fun childrenChanged(parent: KiteNode, added: List<KiteNode>, removed: List<KiteNode>, previous: KiteNode?, next: KiteNode?) {
            val e = engine ?: return
            if (e.ended != null) return
            for (node in removed) if (node.parent == null) split(e, node)
            for (node in added) if (node.scriptHandle != 0) {
                val top = topOf(parent)
                if (top.scriptHandle == 0) materialize(top)
                e.joinTrees(-node.scriptHandle, -top.scriptHandle)
            }
        }

        private fun split(e: ScriptEngine, node: KiteNode) {
            val ids = ArrayList<Int>()
            forEachInclusive(node) { if (it.scriptHandle != 0) ids.add(it.scriptHandle); elements.objectsOf(it) { o -> if (o.number != 0) ids.add(o.number) } }
            if (ids.isEmpty()) return
            e.splitTree(newTree(), ids.toIntArray())
            if (node.scriptHandle == 0) {
                val h = HostObject(number(node as Any), bindings.numbers.getValue(elements.interfaceOf(node)), windowOf(node).realm, -ids[0])
                node.scriptHandle = h.id
                e.drop(e.handle(h.realm, h))
            }
        }
    }

    // ---- The engine ----

    internal fun requireEngine(): ScriptEngine = engine ?: ScriptEngine(bindings.bytes, this, options.scriptMemory, options.scriptStack).also { engine = it }

    /** Bytes that the scripts use, or 0 before the first one. */
    public val scriptMemoryUsed: Int get() = engine?.takeIf { it.ended == null }?.memoryUsed ?: 0

    /** Why the scripts of the page have ended, or null. */
    public val scriptsEnded: String? get() = engine?.ended

    /** Frees what no script can reach. */
    public fun collect() { engine?.takeIf { it.ended == null }?.collect(); recycle() }

    override fun member(number: Int, call: CallFrame) {
        val run = bindings.behaviours[number] ?: error("member $number has no behaviour")
        val window = windows.firstOrNull { it.realm == call.realm } ?: top!!
        val self = if (call.self == 0) null else objects.getOrNull(call.self) ?: error("no object ${call.self}")
        try {
            val r = window.run(self, call)
            when {
                r is KiteNode -> if (r.scriptHandle != 0) call.returnHost(r.scriptHandle, 0, 0, 0) else wrap(r).let { call.returnHost(it.id, it.iface, it.realm, it.tree) }
                r is WebObject || r is List<*> -> call.result = value(r, call.realm)
                r === DONE -> Unit
                else -> call.result = r
            }
        } catch (e: KiteDomException) {
            throw ScriptError(e.name, e.message.orEmpty())
        } catch (e: KiteMemoryLimitException) {
            throw ScriptError("RangeError", "Out of memory")
        } finally {
            if (bindings.reacts[number]) elements.runReactions()
        }
    }

    private var scriptEnd = Double.MAX_VALUE

    /** Runs something of a script with its limit of time. Errors go to `window.onerror`. */
    internal fun <T> script(window: Window, run: (ScriptEngine) -> T): T? {
        val e = engine ?: return null
        if (e.ended != null || window.realm < 0) return null
        if (isStopped) { engineEnded("They were stopped."); return null }
        val outer = scriptEnd
        if (outer == Double.MAX_VALUE) scriptEnd = clock() + options.scriptTime
        if (loop.depth == 0) entry = window
        loop.depth++
        window.running++
        try {
            return run(e)
        } catch (t: ScriptThrow) {
            if (t.isStop) console(window, "error", "A script ran too long and was stopped.") else window.report(t.value)
            e.drop(t.value)
        } catch (t: CageEnded) {
            engineEnded(t.reason)
        } finally {
            loop.depth--
            window.running--
            if (loop.depth == 0) try { checkpoint() } catch (t: CageEnded) { engineEnded(t.reason) }
            scriptEnd = outer
        }
        return null
    }

    private var isInCheckpoint = false

    /** Runs the jobs of promises, and what they start, until none is left. */
    private val soon = ArrayList<() -> Unit>()

    /** Runs [task] when the script that runs now is at its end. */
    internal fun soon(task: () -> Unit) { soon.add(task); if (soon.size == 1) loop.post { runSoon() } }
    private fun runSoon() { while (soon.isNotEmpty()) { val all = soon.toList(); soon.clear(); for (t in all) t() } }

    internal fun checkpoint() {
        val e = engine ?: return
        if (isInCheckpoint || e.ended != null) return
        isInCheckpoint = true
        try {
            runSoon()
            e.runJobs { error -> top?.report(error); e.drop(error) }
            scripts.reportRejections()
        } finally {
            isInCheckpoint = false
        }
    }

    /** After a listener of an event that the engine fired. The stack of scripts is empty but for the prelude. */
    internal fun checkpointInside() { if (loop.depth <= 1) checkpoint() }

    private var toldEnd = false
    private fun engineEnded(reason: String) {
        if (toldEnd) return
        toldEnd = true
        host.send(FromPage.ScriptsEnded(reason))
    }

    /** What went wrong at the border of the engine, for tests. */
    public val scriptFailure: Throwable? get() = engine?.failure

    override fun interrupted(): Boolean = isStopped || clock() > scriptEnd
    @kotlin.concurrent.Volatile private var isStopped = false
    override fun stopScripts() { isStopped = true }
    override fun rejection(realm: Int, promise: ScriptHandle, reason: ScriptHandle, handled: Boolean): Unit = scripts.rejection(realm, promise, reason, handled)
    override fun dynamicImport(realm: Int, token: Int, base: String, specifier: String, attributes: ScriptHandle): Unit = scripts.dynamicImport(realm, token, base, specifier, attributes)
    override fun resolveModule(realm: Int, base: String, specifier: String): String = scripts.resolveModule(realm, base, specifier)
    override fun timeZoneOffset(epochSeconds: Long): Int = 0

    // ---- Documents ----

    internal fun adoptDocument(d: KiteDocument) {
        if (watcher !in d.listeners) d.listeners = listOf(watcher, elements) + d.listeners
        d.account = account
    }

    internal fun resolve(document: KiteDocument, address: String): String? = KiteUrl.parse(address, baseOf(document))?.href()

    /** The address that relative ones start from. */
    internal fun baseOf(document: KiteDocument): String {
        val base = document.querySelectorAllFast("base").firstOrNull { it.attribute("href") != null }?.takeIf { mayRuleBase(document, it) } ?: return document.url.let { u -> if (u.startsWith("about:")) windows.firstOrNull { it.document === document }?.parent?.let { baseOf(it.document) } ?: base.ifEmpty { null } ?: top?.document?.url?.takeIf { it != u } ?: u else u }
        return KiteUrl.parse(base.attribute("href")!!, document.url)?.href() ?: document.url
    }

    private fun mayRuleBase(d: KiteDocument, e: KiteElement): Boolean {
        val w = windows.firstOrNull { it.document === d } ?: return true
        if (w.policy.isEmpty) return true
        val u = KiteUrl.parse(e.attribute("href")!!, d.url)?.href() ?: return true
        val known = e.more.let { m -> m.judged ?: HashMap<String, Pair<String, Boolean>>().also { m.judged = it } }
        known["href"]?.let { if (it.first == u) return it.second }
        return w.policy.allows("base-uri", u).also { known["href"] = u to it }
    }

    internal fun console(window: Window?, level: String, text: String, line: Int = 0) { host.send(FromPage.Console(level, if (text.length > 10_000) text.take(10_000) + "…" else text, window?.document?.url.orEmpty(), line)) }

    // ---- Messages ----

    /** Takes a message of the host. What it starts runs in [run]. */
    override fun receive(message: ToPage) {
        when (message) {
            is ToPage.Open -> open(message)
            is ToPage.Close -> close()
            is ToPage.ResponseStart, is ToPage.ResponseData, is ToPage.ResponseEnd -> loads.receive(message)
            is ToPage.Viewport -> { val density = viewport.density; viewport = message; if (density != message.density) images.densityChanged(); isDark = "\"dark\":true" in message.settings; isTouch = "\"touch\":true" in message.settings; reading.isWanted = "\"reads\":true" in message.settings; reducesMotion = "\"calm\":true" in message.settings; showsWholeHeight = "\"whole\":true" in message.settings; top?.let { w -> w.geometry.layout.showsWholeHeight = showsWholeHeight; if (showsWholeHeight) w.geometry.scroll(null, w.geometry.ready().scrolled(null).first, 0.0) }; safeArea = SAFE.find(message.settings)?.let { m -> List(4) { m.groupValues[it + 1].toDoubleOrNull() ?: 0.0 } } ?: NONE; keyboard = KEYS.find(message.settings)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0; textScale = TEXT.find(message.settings)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it in 0.2..10.0 } ?: 1.0; windows.forEach { it.geometry.fonts.book.textScale = textScale; it.styles.viewportChanged() }; loop.wantFrame() }
            is ToPage.Frame -> loop.frame(message.time)
            is ToPage.Evaluate -> loop.post { evaluate(message) }
            is ToPage.Expose -> top?.expose(message.name)
            is ToPage.ExposedResult -> loop.post { top?.let { w -> w.call("exposedResult", message.id, message.json, message.error) } }
            is ToPage.Post -> loop.post { top?.let { w -> w.call("appMessage", message.json, message.origin) } }
            is ToPage.Storage -> storage(message.area, message.origin).load(message.entries)
            is ToPage.StorageChanged -> loop.post { top?.storageChanged(message) }
            is ToPage.Cookies -> Unit
            is ToPage.SocketOpen -> loop.post { top?.call("socketOpen", message.id, message.protocol, message.extensions) }
            is ToPage.SocketMessage -> loop.post { top?.call("socketMessage", message.id, message.text ?: ScriptBytes(message.bytes ?: ByteArray(0))) }
            is ToPage.SocketClosed -> loop.post { top?.call("socketClosed", message.id, message.code, message.reason, message.wasClean) }
            is ToPage.Traverse -> loop.post { top?.traverse(message.state) }
            is ToPage.Focus -> loop.post { top?.let { it.isFocused = message.isFocused; it.fire(it, if (message.isFocused) "focus" else "blur", "FocusEvent") } }
            is ToPage.Visible -> loop.post { top?.let { it.isVisible = message.isVisible; it.fire(it.document, "visibilitychange", "Event", bubbles = true) } }
            is ToPage.Pointer -> loop.post { input.pointer(message) }
            is ToPage.Wheel -> loop.post { input.wheel(message) }
            is ToPage.Key -> loop.post { input.key(message) }
            is ToPage.Text -> loop.post { editor.text(message) }
            is ToPage.Edit -> loop.post { editor.edit(message) }
            is ToPage.Act -> loop.post { reading.act(message) }
            is ToPage.Bytes -> input.file(message)
            is ToPage.Ended -> loop.post { input.filesEnded(message.id) }
            is ToPage.Scroll -> scrolled(message)
            is ToPage.Visual -> loop.post { look(message) }
            is ToPage.GoTo -> { goTo = message; loop.wantFrame() }
            is ToPage.Slot -> loop.post { slots.sized(message) }
            is ToPage.Elements -> loop.post { slots.choose(message) }
            is ToPage.Snapshot -> loop.post { snapshot(message) }
            is ToPage.Worker -> workers.receive(message)
            is ToPage.Media -> medias.receive(message)
            is ToPage.Database -> workers.answered(message)
            is ToPage.Broadcast -> loop.post { workers.heard(message, null) }
        }
    }
    /** The view has moved a box. */
    private fun scrolled(m: ToPage.Scroll) {
        val w: Window; val e: KiteElement?
        when (val s = if (m.node == 0) null else scenes.scroller(m.node) ?: return) {
            null -> { w = top ?: return; e = null }
            is KiteElement -> { w = windows.firstOrNull { it.document === s.ownerDocument && !it.isClosed } ?: return; e = s }
            else -> { w = windows.firstOrNull { it.geometry.layout === s && !it.isClosed } ?: return; e = null }
        }
        w.geometry.scrolledByView(e, m.x.toDouble(), m.y.toDouble())
    }
    /** What a person sees of the window, or null when that is all of it. */
    internal var visual: ToPage.Visual? = null
    private fun look(m: ToPage.Visual) {
        val old = visual; visual = m
        val w = top?.takeIf { !it.isClosed } ?: return
        val v = w.singles["visualViewport"] ?: return
        if (old?.width != m.width || old.height != m.height || old.scale != m.scale) w.fire(v, "resize")
        if ((old?.x ?: 0f) != m.x || (old?.y ?: 0f) != m.y) w.fire(v, "scroll")
    }
    /** The space that bars or a notch take: top, right, bottom and left. */
    internal var safeArea: List<Double> = NONE
    /** How much of the view the keyboard of the system covers. */
    internal var keyboard = 0.0
    /** How much larger the phone wants all text. */
    internal var textScale = 1.0
    private var viewportTag: String? = null; internal var saidTag = false
    private var title = ""; private var icon: String? = null
    /** Tells the name and the icon of the page when they have changed. */
    internal fun tellName() {
        val d = top?.takeIf { !it.isClosed }?.document ?: return
        val t = d.title
        if (t != title) { title = t; host.send(FromPage.Title(t)) }
        val tag = d.head?.children?.lastOrNull { e -> e is KiteElement && e.isHtml("meta") && e.attribute("name").equals("viewport", ignoreCase = true) && e.attribute("content") != null }?.let { (it as KiteElement).attribute("content") }
        if (!saidTag || tag != viewportTag) { saidTag = true; viewportTag = tag; host.send(FromPage.ViewportTag(tag)) }
        val i = (d.head?.children ?: return).filterIsInstance<KiteElement>().lastOrNull { e -> e.isHtml("link") && e.attribute("href") != null && e.attribute("rel").orEmpty().lowercase().split(' ').let { "icon" in it } }?.let { resolve(d, it.attribute("href")!!) }
        if (i != icon && i != null) { icon = i; host.send(FromPage.Icon(i)) }
    }
    /** Where an earlier visit was, until the page is as large again. */
    internal var goTo: ToPage.GoTo? = null
    /** Lays the page out for the size of [m], draws all of it, and gives the view its own size back. Scripts hear nothing of it. */
    private fun snapshot(m: ToPage.Snapshot) {
        val w = top?.takeIf { !it.isClosed }
        val old = viewport; val wasWhole = showsWholeHeight
        var png = ByteArray(0); var columns = 0; var rows = 0
        fun size(v: ToPage.Viewport, whole: Boolean) { viewport = v; showsWholeHeight = whole; w!!.geometry.layout.showsWholeHeight = whole; for (x in windows) if (!x.isClosed) { x.styles.viewportChanged(); x.document.changed() } }
        try {
            if (w != null) {
                val width = if (m.width > 0) m.width else old.width; val height = if (m.height > 0) m.height else old.height
                val scrolled = w.geometry.ready().scrolled(null)
                try {
                    size(ToPage.Viewport(width, height, m.scale, width, height, old.settings), m.height <= 0)
                    w.geometry.ready().let { l -> if (scrolled != 0.0 to 0.0) w.geometry.scroll(null, 0.0, 0.0, "instant"); l }
                    val f = w.painting.frame()
                    // No picture is larger than what a page may hold in memory.
                    val high = (if (m.height > 0) m.height.toDouble() else kotlin.math.max(f.pageHeight, 1.0)).coerceAtMost(CanvasBits.MOST / (width * m.scale).toDouble() / m.scale)
                    val p = io.github.yuroyami.kiteweb.paint.Raster().draw(f, width.toDouble(), high, m.scale.toDouble())
                    columns = p.width; rows = p.height
                    png = io.github.yuroyami.imagekodec.ImageKodec.encodePng(io.github.yuroyami.imagekodec.KiteBitmap(columns, rows, p.ints.let { i -> IntArray(i.size) { n -> CanvasBits.straight(i[n]) } }))
                } finally {
                    size(old, wasWhole)
                    if (scrolled != 0.0 to 0.0) w.geometry.scroll(null, scrolled.first, scrolled.second, "instant")
                }
            }
        } finally { host.send(FromPage.Snapshot(m.id, png, columns, rows)) }
    }

    private val storages = HashMap<Pair<Int, String>, StorageArea>()
    internal fun storage(area: Int, origin: String): StorageArea = storages.getOrPut(area to origin) { StorageArea(this, area, origin) }

    private fun open(m: ToPage.Open) {
        check(top == null) { "a page opens one address" }
        scriptsAllowed = m.scripts
        paints = "\"paints\":true" in m.options; hasOpener = "\"opener\":true" in m.options; opensFreely = "\"windows\":true" in m.options
        hasFrames = "\"frames\":true" in m.options; isFramed = "\"framed\":" in m.options; isDeepFrame = "\"framed\":2" in m.options
        Regex("\"base\":(\"(?:[^\"\\\\]|\\\\.)*\")").find(m.options)?.let { base = jsonList("[${it.groupValues[1]}]").first() }
        Regex("\"media\":\"([^\"]*)\"").find(m.options)?.let { val (a, b, tap) = it.groupValues[1].split('|'); medias.kinds = MediaKinds(a.split(' ').toSet(), b.split(' ').toSet(), tap == "tap") }
        val worker = Regex("\"worker\":\"([a-z ]+)\"").find(m.options)?.groupValues?.get(1).orEmpty()
        val window = Window(this, KiteDocument.empty().also { it.url = m.url }, m.name, m.referrer, worker)
        top = window
        windows.add(window)
        window.start()
        if ("\"opaque\":true" in m.options) window.origin = KiteOrigin.opaque()
        val rules = Regex("\"policy\":(\"(?:[^\"\\\\]|\\\\.)*\")").find(m.options)?.let { jsonList("[${it.groupValues[1]}]").first() }
        if (!rules.isNullOrEmpty() && (worker.isEmpty() || m.html != null)) window.policy.inherit(rules)
        if (worker.isNotEmpty()) { workers.run(window, m.html, rules?.ifEmpty { null }); return }
        if (scriptsAllowed && "\"app\":true" in m.options) window.call("bridge")
        Regex("\"css\":(\"(?:[^\"\\\\]|\\\\.)*\")").find(m.options)?.let { window.styles.tree.setUserSheets(listOf(io.github.yuroyami.kiteweb.css.StyleSheet.parse(jsonList("[${it.groupValues[1]}]").first()))) }
        window.load(m.url, m.html)
    }

    private fun evaluate(m: ToPage.Evaluate) {
        val window = top
        if (window == null || !scriptsAllowed) { host.send(FromPage.Evaluated(m.id, null, "This page runs no scripts.")); return }
        if (m.address.isNotEmpty() && KiteUrl.parse(m.address)?.let { KiteOrigin.of(it) } != window.origin) { host.send(FromPage.Evaluated(m.id, null, "The page is not at ${m.address}.")); return }
        script(window) { window.call("evaluate", m.id, m.code) }
        engine?.ended?.let { host.send(FromPage.Evaluated(m.id, null, it)) }
    }

    /** Runs what is due, for about [budget] milliseconds, and tells the host when to come back. True when more is due at once. */
    override fun run(budget: Double): Boolean = loop.run(budget)

    /** Ends the page and gives its memory back. */
    override fun close() {
        loop.clear()
        engine?.close()
        account.close()
    }

    internal companion object {
        /** The behaviour has set the result itself. */
        val DONE = Any()
    }
}

/** Calls [action] for [node] and for everything below it, shadow trees and the contents of templates included. */
@OptIn(InternalKiteWebApi::class)
internal inline fun forEachInclusive(node: KiteNode, action: (KiteNode) -> Unit) {
    val roots = ArrayList<KiteNode>()
    roots.add(node)
    while (roots.isNotEmpty()) {
        val root = roots.removeAt(roots.size - 1)
        var at: KiteNode? = root
        while (at != null) {
            action(at)
            if (at is KiteElement) { at.shadowRoot?.let { roots.add(it) }; at.templateContents?.let { roots.add(it) } }
            at = at.next(root)
        }
    }
}

/** The HTML elements with one name, in the order of the page. */
@OptIn(InternalKiteWebApi::class)
internal fun KiteNode.querySelectorAllFast(name: String): Sequence<KiteElement> = sequence {
    var node = next(this@querySelectorAllFast)
    while (node != null) { if (node is KiteElement && node.isHtml(name)) yield(node); node = node.next(this@querySelectorAllFast) }
}

/** Runs something of the parser. A page that is out of memory stops loading and stays as it is. */
@OptIn(InternalKiteWebApi::class)
internal inline fun Page.guard(window: Window, run: () -> Unit) {
    try { run() } catch (e: KiteMemoryLimitException) {
        window.parser?.abort()
        console(window, "error", "The page is too large: ${e.message}")
    }
}

private val NONE = listOf(0.0, 0.0, 0.0, 0.0)
private val KEYS = Regex("\"keys\":([-0-9.eE]+)"); private val TEXT = Regex("\"text\":([-0-9.eE]+)")
private val SAFE = Regex("\"safe\":\\[([-0-9.eE]+),([-0-9.eE]+),([-0-9.eE]+),([-0-9.eE]+)]")
