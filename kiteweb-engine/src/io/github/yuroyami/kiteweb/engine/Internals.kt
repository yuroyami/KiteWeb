@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.protocol.*
import io.github.yuroyami.kiteweb.script.*
import kotlin.random.Random

/** The mutation observers and node iterators of a window. */
internal class Observers(private val window: Window) : TreeListener {
    class Registration(val observer: Int, val node: KiteNode, val flags: Int, val filter: Set<String>?, val isTransient: Boolean = false)
    class Iterator(val root: KiteNode, var node: KiteNode, var isBefore: Boolean)

    var lastId = 0
    private val registrations = LinkedHashMap<KiteNode, ArrayList<Registration>>()
    private val records = LinkedHashMap<Int, ArrayList<Any?>>()
    private val slots = LinkedHashSet<KiteElement>()
    val iterators = ArrayList<Iterator?>()
    private var isTold = false

    fun observe(id: Int, node: KiteNode, flags: Int, filter: Set<String>?) {
        val list = registrations.getOrPut(node) { ArrayList() }
        list.removeAll { it.observer == id }
        list.add(Registration(id, node, flags, filter))
        if (this !in node.ownerDocument.listeners) node.ownerDocument.listeners += this
    }

    fun disconnect(id: Int) { registrations.values.removeAll { l -> l.removeAll { it.observer == id }; l.isEmpty() }; records.remove(id) }
    fun take(id: Int): List<Any?> = records.remove(id) ?: emptyList()
    fun waiting(): List<Int> {
        isTold = false
        if (hasTransient) { hasTransient = false; registrations.values.removeAll { l -> l.removeAll { it.isTransient }; l.isEmpty() } }
        return records.keys.sorted()
    }
    private var hasTransient = false
    fun changedSlots(): List<KiteElement> = slots.toList().also { slots.clear() }

    private fun tell() { if (isTold || window.realm < 0) return; isTold = true; window.call("notifyObservers") }

    /** Gives a record to each observer that wants it: once, with the old value when one of its registrations asks for it. */
    private fun queue(kind: Int, target: KiteNode, name: String?, namespace: String?, old: String?, added: List<KiteNode>?, removed: List<KiteNode>?, previous: KiteNode?, next: KiteNode?) {
        if (registrations.isEmpty()) return
        val wanted = LinkedHashMap<Int, Boolean>()
        var at: KiteNode? = target
        while (at != null) {
            registrations[at]?.forEach { r ->
                if ((at === target || r.flags and 8 != 0) && r.flags and kind != 0 && !(kind == 2 && r.filter != null && (namespace != null || name !in r.filter)))
                    wanted[r.observer] = (wanted[r.observer] ?: false) || r.flags and (if (kind == 2) 16 else 32) != 0
            }
            at = at.parent
        }
        for ((id, withOld) in wanted) {
            records.getOrPut(id) { ArrayList() }.addAll(listOf(TYPES[kind], target, if (kind == 1) NodeListObject(null) { added!! }.also { it.nodes() } else null, if (kind == 1) NodeListObject(null) { removed!! }.also { it.nodes() } else null, previous, next, name, namespace, if (withOld) old else null))
        }
        if (wanted.isNotEmpty()) tell()
    }

    override fun removing(node: KiteNode, parent: KiteNode) {
        for (i in iterators) {
            if (i == null || !node.contains(i.node) || node.contains(i.root)) continue
            if (i.isBefore) {
                var next: KiteNode? = node
                while (next != null && next !== i.root && next.nextSibling == null) next = next.parent
                val n = if (next == null || next === i.root) null else next.nextSibling
                if (n != null) { i.node = n; continue }
                i.isBefore = false
            }
            var p = node.previousSibling
            if (p == null) i.node = parent else { while (p!!.lastChild != null) p = p.lastChild; i.node = p }
        }
        // Observers that watch the subtree go on watching what leaves it, until the next notification.
        if (registrations.isEmpty()) return
        var at: KiteNode? = parent
        while (at != null) {
            registrations[at]?.toList()?.forEach { r ->
                if (r.flags and 8 != 0) { registrations.getOrPut(node) { ArrayList() }.add(Registration(r.observer, node, r.flags, r.filter, true)); hasTransient = true; tell() }
            }
            at = at.parent
        }
    }

    override fun childrenChanged(parent: KiteNode, added: List<KiteNode>, removed: List<KiteNode>, previous: KiteNode?, next: KiteNode?) {
        queue(1, parent, null, null, null, added, removed, previous, next)
        val shadow = (parent as? KiteElement)?.shadowRoot
        if (shadow != null) { for (n in added) slotOf(n)?.let { slots.add(it) }; for (n in removed) shadow.querySelectorAllFast("slot").firstOrNull { (it.attribute("name") ?: "") == ((n as? KiteElement)?.attribute("slot") ?: "") }?.let { slots.add(it) }; if (slots.isNotEmpty()) tell() }
    }

    override fun attributeChanged(element: KiteElement, attribute: KiteAttribute, old: String?, new: String?) {
        if (attribute.namespace == null && attribute.localName == "slot" && element.parent != null) { slotOf(element)?.let { slots.add(it); tell() } }
        queue(2, element, attribute.localName, attribute.namespace, old, null, null, null, null)
    }

    override fun adopted(node: KiteNode, from: KiteDocument) { if (this !in node.ownerDocument.listeners) node.ownerDocument.listeners += this }

    override fun textChanged(node: KiteCharacterData, old: String, offset: Int, removed: Int, added: Int) = queue(4, node, null, null, old, null, null, null, null)

    fun beforeRender() {}

    private companion object { val TYPES = mapOf(1 to "childList", 2 to "attributes", 4 to "characterData") }
}

/** The path of an event as the prelude reads it: node, target for listeners there, related target, flags. Null when the event must not run. */
private fun Window.path(target: KiteNode, composed: Boolean, related: Any?, isLoad: Boolean): List<Any?>? {
    val out = ArrayList<Any?>()
    val relatedNode = related as? KiteNode
    fun retarget(a: Any?, b: KiteNode?): Any? {
        var x = a as? KiteNode ?: return a
        while (true) {
            val r = x.root as? KiteShadowRoot ?: return x
            if (b != null) { var s: KiteNode? = b; while (s != null) { if (s === r) return x; s = s.parent ?: (s as? KiteShadowRoot)?.host } }
            x = r.host
        }
    }
    val first = retarget(related, target)
    if (first === target && relatedNode != null && relatedNode !== target) return null
    if (relatedNode === target && relatedNode != null) return null
    val targetRoot = target.root
    val clears = targetRoot is KiteShadowRoot || (relatedNode?.root is KiteShadowRoot)
    // The root and the related target change only where the path crosses into another tree.
    var inShadow = targetRoot is KiteShadowRoot
    var relatedHere = retarget(related, target)
    fun flags(n: KiteNode): Int {
        var f = if (inShadow) 16 else 0
        if (n is KiteElement && (n.moreOrNull?.handlers != null || n.attributes.any { it.localName.startsWith("on") })) f = f or 4
        if (clears) f = f or 8
        return f
    }
    var at: KiteNode? = target
    var shown: KiteNode = target
    var isTarget = true
    while (at != null) {
        out.add(at); out.add(if (isTarget) shown else null); out.add(relatedHere); out.add(flags(at))
        isTarget = false
        val slot = if (at.parent is KiteElement) slotOf(at) else null
        val next: KiteNode?
        if (slot != null) { next = slot; inShadow = true }
        else if (at is KiteShadowRoot) {
            if (!composed && at === targetRoot) break
            next = at.host
            inShadow = next.root is KiteShadowRoot
        } else next = at.parent
        if (at is KiteDocument) break
        // Outside of the tree of the target, its host stands for it.
        if (next != null && at is KiteShadowRoot && !next.root.let { r -> generateSequence<KiteNode>(shown) { it.parent ?: (it as? KiteShadowRoot)?.host }.any { it === r } && shown.root === r }) { shown = next; isTarget = true }
        if (next != null && (slot != null || at is KiteShadowRoot)) relatedHere = retarget(related, next)
        at = next
        if (at != null && isTarget && retarget(related, at) === at && relatedNode != null) break
    }
    if (at is KiteDocument && !isLoad) page.windows.firstOrNull { it.document === at }?.let { w -> out.add(w); out.add(null); out.add(retarget(related, at)); out.add(4 or if (clears) 8 else 0) }
    return out
}

private val ACTIVATES = setOf("a", "area", "button", "input", "label", "summary", "option")
private val WINDOW_EVENTS = ("onblur onerror onfocus onload onresize onscroll onafterprint onbeforeprint onbeforeunload onhashchange onlanguagechange onmessage onmessageerror onoffline ononline onpagehide " +
    "onpageshow onpopstate onrejectionhandled onstorage onunhandledrejection onunload").split(' ').toSet()

internal class Decoder(val decoder: WebDecoder)

internal fun Behaviours.internals() {
    fun h(name: String, run: Window.(CallFrame) -> Any?) = on<Internals>("KiteInternals.$name") { _, c -> run(c) }
    h("resources") { timings.takeIf { it.isNotEmpty() }?.let { l -> l.joinToString(",", "[", "]").also { l.clear() } } }
    h("navigationEntry") { documentTiming ?: "[${json(url.href(true))},\"navigation\",0,0,0,0,0,\"\",0,1,\"\"]" }
    h("pageTimes") { times.toList() }
    h("hearResources") { c -> hearsResources = c.flag(0); Undefined }
    h("now") { page.now() }
    h("listening") { c -> heard.add(c.text(0)); Undefined }
    h("isTop") { c -> page.objectAt(c.host(0)).let { it is Window || it is KiteDocument && it === document || it is KiteElement && (it === document.documentElement || it === document.body) } }
    h("isWindow") { true }
    h("path") { c -> path(node(c, 0), c.flag(1), page.objectAt(c.host(2)), c.flag(3)) }
    h("composedPath") { c ->
        val full = path(node(c, 0), c.flag(2), null, c.flag(3)) ?: return@h emptyList<Any>()
        val at = page.objectAt(c.host(1))
        if (full.none { it is KiteShadowRoot }) return@h full.filterIndexed { i, _ -> i % 4 == 0 }
        val home = (at as? KiteNode)?.root
        full.filterIndexed { i, n -> i % 4 == 0 && run {
            // A closed tree is hidden from listeners outside of it.
            var r = (n as? KiteNode)?.root
            var visible = true
            while (r is KiteShadowRoot && r !== home && !(home != null && generateSequence<KiteNode>(home) { (it as? KiteShadowRoot)?.host?.root }.any { it === r })) { if (!r.isOpen) visible = false; r = r.host.root }
            visible
        } }
    }
    h("activationTarget") { c -> activationTarget(node(c, 0), c.flag(1)) }
    h("blocks") { c -> page.painter.blocking.add(when (val o = page.objectAt(c.host(0))) { is Window -> o.document; is KiteNode -> o; else -> return@h Undefined }); Undefined }
    h("isTouch") { page.isTouch }
    h("preActivate") { c -> preActivate(element(c, 0)) }
    h("activate") { c -> activate(element(c, 0), c.int(1), c.flag(2)); Undefined }
    h("checkpoint") { page.checkpointInside(); Undefined }
    h("handlers") { c ->
        val o = page.objectAt(c.host(0))
        val e = if (o is Window) o.document.body else o as? KiteElement
        if (e == null) return@h null
        val told = e.more.let { s -> s.handlers ?: HashMap<String, String>().also { s.handlers = it } }
        val isBody = e.isHtml("body") || e.isHtml("frameset")
        fun mine(n: String) = !isBody || (n in WINDOW_EVENTS) == (o is Window)
        var out: ArrayList<Any?>? = null
        for (a in e.attributes) if (a.namespace == null && a.localName.startsWith("on") && mine(a.localName) && told[a.localName] != a.value) {
            told[a.localName] = a.value
            (out ?: ArrayList<Any?>().also { out = it }).run { add(a.localName); add(a.value.takeIf { page.scripts.handlerAllowed(page.windows.firstOrNull { w -> w.document === e.ownerDocument } ?: page.top!!, e, a.localName, a.value) }) }
        }
        for (n in told.keys.toList()) if (mine(n) && e.attribute(n) == null) { told.remove(n); (out ?: ArrayList<Any?>().also { out = it }).run { add(n); add(null) } }
        out
    }
    h("allowsInline") { page.scriptsAllowed }
    h("allowsEval") { it -> page.scriptsAllowed && policy.allowsEval(it.text(0)) }
    h("belongsToWindow") { c -> c.text(0) in WINDOW_EVENTS }
    h("uncaught") { c -> page.host.send(FromPage.Uncaught(c.text(0), c.text(1), c.int(2), c.text(3))); Undefined }
    h("scriptAddress") { document.url }
    h("shared") { c -> val e = page.engine!!; page.sharedMap ?: (e.evaluate(c.realm, "new Map()", "kiteweb:shared") as ScriptHandle).also { page.sharedMap = it } }
    h("startTimer") { c -> page.loop.startTimer(this, c.int(0), c.flag(1)) }
    h("stopTimer") { c -> page.loop.stopTimer(c.int(0)); Undefined }
    h("adopt") { c ->
        val n = page.objectAt(c.host(0)) as KiteNode
        val e = page.engine!!
        val list = c.handle(1)!!
        val sheets = (0 until (e.get(c.realm, list, "length") as Number).toInt()).map { i ->
            val s = (e.get(c.realm, list, "$i") as? HostObject)?.let { page.objectAt(it.id) } as? SheetObject ?: throw ScriptError("TypeError", "Failed to convert value to 'CSSStyleSheet'.")
            if (!s.sheet.isConstructed) throw ScriptError("NotAllowedError", "Can't adopt non-constructed stylesheets.")
            if (s.sheet.owner !== n.ownerDocument) throw ScriptError("NotAllowedError", "Sharing constructed stylesheets in multiple documents is not allowed.")
            s.sheet
        }
        page.windows.firstOrNull { it.document === n.ownerDocument }?.styles?.adopt(n, sheets)
        Undefined
    }
    h("wantFrame") { page.loop.wantFrame(); Undefined }
    h("wantIdle") { c -> page.loop.wantIdle(this, c.int(0), c.number(1)); Undefined }
    h("nodeList") { c -> val l = List(c.size) { page.objectAt(c.host(it)) as KiteNode }; NodeListObject(null) { l } }
    h("newObserver") { ++observers.lastId }
    h("observe") { c ->
        val filter = c.handle(3)?.let { f -> val e = page.engine!!; List(e.get(c.realm, f, "length") as Int) { e.get(c.realm, f, it) as String }.toSet() }
        observers.observe(c.int(0), node(c, 1), c.int(2), filter); Undefined
    }
    h("disconnect") { c -> observers.disconnect(c.int(0)); Undefined }
    h("takeRecords") { c -> observers.take(c.int(0)) }
    h("observersWithRecords") { observers.waiting() }
    h("changedSlots") { observers.changedSlots() }
    h("newIterator") { c -> val n = node(c, 0); if (observers !in n.ownerDocument.listeners) n.ownerDocument.listeners += observers; if (observers.iterators.size > 5000) observers.iterators[observers.iterators.size - 5000] = null; observers.iterators.add(Observers.Iterator(n, n, true)); observers.iterators.size - 1 }
    h("iteratorNode") { c -> observers.iterators[c.int(0)]?.node }
    h("iteratorBefore") { c -> observers.iterators[c.int(0)]?.isBefore ?: true }
    h("setIterator") { c -> observers.iterators[c.int(0)]?.let { it.node = node(c, 1); it.isBefore = c.flag(2) }; Undefined }
    h("after") { c -> node(c, 0).next(node(c, 1)) }
    h("before") { c -> val n = node(c, 0); if (n === node(c, 1)) null else { var p = n.previousSibling; if (p == null) n.parent else { while (p!!.lastChild != null) p = p.lastChild; p } } }
    // Where a point of the window is in an element: from its padding edge, or from the nearest box around it that has a place of its own.
    h("offsetIn") { c ->
        val e = node(c, 0) as KiteElement; val x = c.number(1); val y = c.number(2)
        val w = page.windows.firstOrNull { it.document === e.ownerDocument && !it.isClosed }
        val l = w?.geometry?.ready()
        if (l == null) listOf(x, y, null, null) else {
            val p = l.inside(e, x, y) ?: (x to y)
            var n: KiteElement? = e
            while (n != null) { val s = w.styles.tree.shown(n); if (s != null && !l.isWindow(n) && (s.word(io.github.yuroyami.kiteweb.css.P.POSITION) != "static" || s[io.github.yuroyami.kiteweb.css.P.TRANSFORM].toString() != "none")) break; n = w.styles.tree.flatParent(n) }
            val b = n?.let { l.rects(it).firstOrNull() }
            listOf(p.first, p.second, b?.let { x - it.x }, b?.let { y - it.y })
        }
    }
    h("console") { c -> page.console(this, c.text(0), c.text(1)); Undefined }
    h("define") { c -> page.elements.define(Definition(c.int(0), c.text(1), c.textOrNull(2), splitWords(c.text(3)).toSet(), c.int(4))); page.elements.runReactions(); Undefined }
    h("definition") { c -> page.elements.definitions[c.text(0)]?.number ?: 0 }
    h("upgrade") { c -> forEachShadowIncluding(node(c, 0)) { if (it is KiteElement) page.elements.tryUpgrade(it) }; page.elements.runReactions(); Undefined }
    h("isCustomName") { c -> isCustomElementName(c.text(0)) }

    // Addresses. A URL object of the prelude keeps its address as a text.
    fun parts(u: KiteUrl) = listOf(u.href(), u.origin(), u.protocol, u.username, u.password, u.hostWithPort, u.hostname, u.portString, u.pathname, u.search, u.hash)
    h("url") { c -> val base = c.textOrNull(1); if (base != null && KiteUrl.parse(base) == null) null else KiteUrl.parse(c.text(0), base)?.let(::parts) }
    h("urlSet") { c -> KiteUrl.parse(c.text(0))!!.let { it.set(c.text(1), c.text(2)); parts(it) } }
    h("canParse") { c -> val base = c.textOrNull(1); (base == null || KiteUrl.parse(base) != null) && KiteUrl.parse(c.text(0), base) != null }
    h("formParse") { c -> KiteUrl.parseForm(c.text(0)).flatMap { listOf(it.first, it.second) } }
    h("formWrite") { c -> KiteUrl.serializeForm(jsonList(c.text(0)).chunked(2) { it[0] to it[1] }) }
    h("encode") { c -> ScriptBytes(WebEncoding.utf8Encode(c.text(0))) }
    h("encodeInto") { c -> WebEncoding.utf8EncodeInto(c.text(0), c.int(1)).let { listOf(it.first, ScriptBytes(it.second)) } }
    h("newDecoder") { c ->
        val name = WebEncoding.forLabel(c.text(0)) ?: throw ScriptError("RangeError", "The encoding label provided ('${c.text(0)}') is invalid.")
        page.decoders.add(WebDecoder(name, c.flag(1), c.flag(2))); if (page.decoders.size > 20_000) throw ScriptError("RangeError", "Too many decoders"); listOf(page.decoders.size - 1, name.lowercase())
    }
    h("decode") { c -> page.decoders[c.int(0)].decode(c.bytes(1) ?: ByteArray(0), flush = c.flag(2)) }
    h("random") { c -> ScriptBytes(Random.nextBytes(c.int(0).coerceIn(0, 65536))) }
    h("digest") { c -> ScriptBytes(digest(c.text(0), c.bytes(1) ?: ByteArray(0)) ?: throw ScriptError("NotSupportedError", "Algorithm: Unrecognized name")) }

    // The network
    h("base") { page.baseOf(document) }
    h("origin") { origin.toString() }
    h("request") { c ->
        val o = jsonList(c.text(4))
        val w = this
        var id = 0
        id = page.loads.request(c.text(1), c.text(5), object : Loads.Listener {
            override fun start(m: ToPage.ResponseStart) { w.call("responseStart", id, m.url, m.status, m.statusText, m.headers.flatMap { listOf(it.first, it.second) }, m.kind) }
            override fun data(bytes: ByteArray) { w.call("responseData", id, ScriptBytes(bytes)) }
            override fun end(error: String?) { w.call("responseEnd", id, error) }
        }, method = c.text(0), headers = jsonList(c.text(2)).chunked(2) { it[0] to it[1] }, body = c.bytes(3), mode = o[0], credentials = o[1], cache = o[2], redirect = o[3], window = w, guard = o.getOrNull(4)?.takeIf { it.isNotEmpty() }?.let { Guard(integrity = it) }, isXhr = o.size > 5)
        id
    }
    h("cancel") { c -> page.loads.cancel(c.int(0)); Undefined }
    h("syncRequest") { c ->
        if (!policy.allows("connect-src", c.text(1))) return@h null
        val r = page.host.ask(Question.Fetch(c.text(0), c.text(1), jsonList(c.text(2)).chunked(2) { it[0] to it[1] }, c.bytes(3), "cors", "", origin.toString(), policy.rules("connect-src", null))) as? Answer.Response
        r?.error?.let { if (it.startsWith("!#")) policy.broken(it.substring(2), "connect-src", c.text(1), null) }
        if (r == null || r.error != null) null else listOf(r.url, r.status, r.statusText, r.headers.flatMap { listOf(it.first, it.second) }, ScriptBytes(r.body))
    }
    h("parse") { c -> parseDocument(c.text(0), c.text(1)) }
    h("mayConnect") { c -> policy.allows("connect-src", c.text(0)) }
    h("socket") { c -> page.sockets++; page.host.send(FromPage.SocketConnect(page.sockets, c.text(0).let { if (policy.upgrades && it.startsWith("ws:")) "wss" + it.substring(2) else it }, c.text(1), origin.toString())); page.sockets }
    h("socketSend") { c -> page.host.send(if (c.isText(1)) FromPage.SocketSend(c.int(0), c.text(1), null) else FromPage.SocketSend(c.int(0), null, c.bytes(1))); Undefined }
    h("socketClose") { c -> page.host.send(FromPage.SocketClose(c.int(0), c.int(1), c.text(2))); Undefined }

    // The app
    h("post") { c -> page.host.send(FromPage.Post(c.text(0))); Undefined }
    h("exposed") { c -> page.calls++; page.host.send(FromPage.Call(page.calls, c.text(0), c.text(1))); page.calls }
    h("feature") { c -> page.host.send(FromPage.Feature(c.text(0))); Undefined }
    h("resolveModule") { c -> page.scripts.resolveModule(realm, c.text(0), c.text(1)) }
    h("task") { page.loop.startTask(this) }
    h("source") { page.entry ?: this }
    h("goFull") { c -> layers.enterFull(node(c, 0) as KiteElement, c.int(1)) }
    h("leaveFull") { c -> layers.leaveFull(c.int(0)); Undefined }
    h("activation") { c -> if (c.flag(0)) page.wasTapped else page.input.isActive }
    h("find") { c -> page.editor.find(this, c.text(0), c.flag(1), c.flag(2), c.flag(3)) }
    h("watchClose") { c -> layers.watches(c.int(0)); Undefined }
    h("unwatchClose") { c -> layers.forgets(c.int(0)); Undefined }
    h("languages") { page.options.languages }
    h("navigate") { c -> sendTo(c.text(1), c.text(0), "POST", c.bytes(2), c.text(3), false); Undefined }
    h("evaluated") { c -> page.host.send(FromPage.Evaluated(c.int(0), c.textOrNull(1), c.textOrNull(2))); Undefined }
    h("history") { c -> pushState(c.textOrNull(0), c.textOrNull(1), c.flag(2)); Undefined }
    h("historyState") { historyState }
    h("blob") { c ->
        val bytes = c.bytes(2) ?: ByteArray(0)
        page.account.charge(bytes.size + 200L)
        page.blobs[c.text(0)] = c.text(1) to bytes
        Undefined
    }
    h("dropBlob") { c -> page.blobs.remove(c.text(0))?.let { page.account.charge(-(it.second.size + 200L)) }; Undefined }
}

/** A list of texts that the prelude wrote with JSON.stringify. */
internal fun jsonList(text: String): List<String> {
    val out = ArrayList<String>()
    var i = 1
    while (i < text.length) {
        if (text[i] != '"') { i++; continue }
        val s = StringBuilder()
        i++
        while (text[i] != '"') {
            if (text[i] != '\\') { s.append(text[i++]); continue }
            when (val c = text[i + 1]) {
                'n' -> s.append('\n'); 't' -> s.append('\t'); 'r' -> s.append('\r'); 'b' -> s.append('\b'); 'f' -> s.append('\u000C')
                'u' -> { s.append(text.substring(i + 2, i + 6).toInt(16).toChar()); i += 4 }
                else -> s.append(c)
            }
            i += 2
        }
        i++
        out.add(s.toString())
    }
    return out
}

// ---- What a click does ----

/** The element whose click does something, at or around [from]. */
internal fun Window.activationTarget(from: KiteNode, bubbles: Boolean): KiteElement? {
    var n: KiteNode? = from; var passed = false
    page.activatedFrom = from
    while (n != null) {
        if (n is KiteElement) {
            val name = n.localName
            if (n.isHtml && name in ACTIVATES && (name != "a" && name != "area" || n.attribute("href") != null) && !(name == "label" && labeled(n) == null) || n.isSvg && name == "a" && isFocusableByNature(n)) return if (passed && (name == "summary" || name == "label")) null else n
            // What does something of its own keeps a press from what is around it.
            if (n.isHtml && (name in INTERACTIVE || (name == "audio" || name == "video") && n.attribute("controls") != null)) passed = true
        }
        if (!bubbles) return null
        n = n.parent ?: (n as? KiteShadowRoot)?.host
    }
    return null
}
private val INTERACTIVE = setOf("select", "textarea", "iframe", "embed")

internal fun Window.preActivate(e: KiteElement): Int {
    if (!e.isHtml("input")) return 0
    when (typeOfInput(e)) {
        "checkbox" -> { val before = (if (isChecked(e)) 1 else 0) or (if (e.more.indeterminate) 2 else 0); e.more.checked = !isChecked(e); e.more.indeterminate = false; e.ownerDocument.changed(); return before }
        "radio" -> {
            val before = radioGroup(e).firstOrNull { isChecked(it) }
            e.more.resource = before
            setChecked(e, true)
            return if (before === e) 1 else 0
        }
    }
    return 0
}

internal fun Window.activate(e: KiteElement, before: Int, isCanceled: Boolean) {
    val type = if (e.isHtml("input")) typeOfInput(e) else ""
    if (isCanceled) {
        if (type == "checkbox") { e.more.checked = before and 1 != 0; e.more.indeterminate = before and 2 != 0; e.ownerDocument.changed() }
        if (type == "radio") { val old = e.more.resource as? KiteElement; if (old != null) setChecked(old, true) else e.more.checked = false; e.ownerDocument.changed() }
        return
    }
    if (isDisabled(e)) return
    // In a form, buttons that send it or empty it do only that.
    val hasForm = (e.localName == "button" && e.attribute("type")?.lowercaseAscii() != "button" || type == "submit" || type == "image" || type == "reset") && formOf(e) != null
    if ((e.localName == "button" || type in setOf("button", "submit", "image", "reset")) && !hasForm) { layers.command(e, page.activatedFrom); return }
    when (e.localName) {
        "a", "area" -> followLink(e)
        "input" -> when (type) {
            "checkbox", "radio" -> if (e.isConnected && !(type == "radio" && before == 1)) { fire(e, "input", bubbles = true); fire(e, "change", bubbles = true) }
            "submit", "image" -> formOf(e)?.let { submit(it, e) }
            "reset" -> formOf(e)?.let { reset(it) }
        }
        "button" -> when (e.attribute("type")?.lowercaseAscii()) { "reset" -> formOf(e)?.let { reset(it) }; "button" -> Unit; else -> formOf(e)?.let { submit(it, e) } }
        "label" -> labeled(e)?.let { if (!isDisabled(it)) callInside("click", it) }
        "summary" -> e.parentElement?.let { d -> if (isFocusableByNature(e)) { if (d.attribute("open") != null) d.removeAttribute("open") else d.setAttribute("open", "") } }
    }
}

private fun Window.followLink(e: KiteElement) {
    val address = page.resolve(e.ownerDocument, e.attribute("href") ?: e.getAttributeNS("http://www.w3.org/1999/xlink", "href").orEmpty()) ?: return
    if (e.attribute("download") != null) { page.host.send(FromPage.Download(address, e.attribute("download").orEmpty(), null)); return }
    val target = e.attribute("target").orEmpty()
    val w = page.frames.named(this, target)
    if (w != null && page.clickModifiers and (2 or 8) == 0) w.navigate(address, byPerson = page.isPerson) else page.host.send(FromPage.OpenWindow(address, e.attribute("target").orEmpty(), "", 0))
}
