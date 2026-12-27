@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.protocol.*
import io.github.yuroyami.kiteweb.script.*

internal class Implementation(override val owner: KiteDocument) : WebObject("DOMImplementation")
/** `window.visualViewport`. */
internal class VisualView(val window: Window) : WebObject("VisualViewport") { override val owner: KiteNode get() = window.document }
internal class Plain(iface: String, override val owner: KiteNode? = null) : WebObject(iface)
internal class LocationObject(val window: Window) : WebObject("Location") { override val owner: KiteNode get() = window.document }
internal class HistoryObject(val window: Window) : WebObject("History") { override val owner: KiteNode get() = window.document }

private fun Window.windowFor(d: KiteDocument): Window? = page.windows.firstOrNull { it.document === d }

internal fun Behaviours.documents() {
    add("Document.new") { _, _ -> KiteDocument.empty(html = false).also { page.adoptDocument(it) } }
    get<KiteDocument>("Document.implementation") { d -> page.elements.single(d, "implementation") { Implementation(d) } }
    get<KiteDocument>("Document.URL") { it.url }
    get<KiteDocument>("Document.documentURI") { it.url }
    get<KiteDocument>("Document.compatMode") { if (it.quirksMode == QuirksMode.QUIRKS) "BackCompat" else "CSS1Compat" }
    for (n in listOf("characterSet", "charset", "inputEncoding")) get<KiteDocument>("Document.$n") { it.encoding }
    get<KiteDocument>("Document.contentType") { d -> d.contentType }
    get<KiteDocument>("Document.doctype") { it.doctype }
    get<KiteDocument>("Document.documentElement") { it.documentElement }
    get<KiteDocument>("Document.scrollingElement") { d -> if (d.quirksMode == QuirksMode.QUIRKS) d.body else d.documentElement }
    get<KiteDocument>("Document.location") { d -> windowFor(d)?.let { w -> w.singles.getOrPut("location") { LocationObject(w) } } }
    set<KiteDocument>("Document.location") { d, c -> windowFor(d)?.navigate(page.engine!!.string(c.realm, c.any(0))) }
    get<KiteDocument>("Document.domain") { d -> windowFor(d)?.origin?.host ?: "" }
    set<KiteDocument>("Document.domain") { _, _ -> throw ScriptError("SecurityError", "Assignment is forbidden for this page.") }
    get<KiteDocument>("Document.referrer") { d -> windowFor(d)?.referrer ?: "" }
    get<KiteDocument>("Document.cookie") { d -> if (windowFor(d) == null || origin.isOpaque) "" else (page.host.ask(Question.Cookie(d.url)) as? Answer.Text)?.text ?: "" }
    set<KiteDocument>("Document.cookie") { d, c -> if (windowFor(d) != null && !origin.isOpaque) page.host.send(FromPage.CookieWrite(d.url, c.text(0))) }
    get<KiteDocument>("Document.lastModified") { it.lastModified.ifEmpty { "01/01/1970 00:00:00" } }
    get<KiteDocument>("Document.readyState") { d -> windowFor(d)?.readyState ?: "complete" }
    get<KiteDocument>("Document.title") { it.title }
    set<KiteDocument>("Document.title") { d, c ->
        val e = d.querySelectorAllFast("title").firstOrNull() ?: d.head?.let { h -> d.createElement("title").also { h.appendChild(it) } }
        e?.textContent = c.text(0)
    }
    get<KiteDocument>("Document.dir") { d -> d.documentElement?.attribute("dir")?.lowercaseAscii()?.takeIf { it == "ltr" || it == "rtl" || it == "auto" } ?: "" }
    set<KiteDocument>("Document.dir") { d, c -> d.documentElement?.setAttribute("dir", c.text(0)) }
    get<KiteDocument>("Document.body") { it.body }
    set<KiteDocument>("Document.body") { d, c ->
        val e = nodeOrNull(c, 0) as KiteElement?
        if (e == null || !e.isHtml("body") && !e.isHtml("frameset")) throw ScriptError("HierarchyRequestError", "The new body element is of the wrong type.")
        val old = d.body
        val top = d.documentElement ?: throw ScriptError("HierarchyRequestError", "No document element exists.")
        if (old !== e) { if (old != null) old.parent!!.replaceChild(e, old) else top.appendChild(e) }
    }
    get<KiteDocument>("Document.head") { it.head }
    fun list(name: String, test: (KiteElement) -> Boolean) = get<KiteDocument>("Document.$name") { d -> page.elements.single(d, name) { ElementList(d, true, test = test) } }
    list("images") { it.isHtml("img") }; list("embeds") { it.isHtml("embed") }; list("plugins") { it.isHtml("embed") }; list("forms") { it.isHtml("form") }; list("scripts") { it.isHtml("script") }
    list("links") { (it.isHtml("a") || it.isHtml("area")) && it.attribute("href") != null }; list("anchors") { it.isHtml("a") && it.attribute("name") != null }; list("applets") { false }
    get<KiteDocument>("Document.currentScript") { d -> windowFor(d)?.currentScript }
    get<KiteDocument>("Document.defaultView") { d -> windowFor(d) }
    get<KiteDocument>("Document.designMode") { "off" }
    get<KiteDocument>("Document.hidden") { d -> windowFor(d)?.let { !it.isVisible } ?: true }
    get<KiteDocument>("Document.visibilityState") { d -> if (windowFor(d)?.isVisible == true) "visible" else "hidden" }
    get<KiteDocument>("Document.wasDiscarded") { false }
    get<KiteDocument>("Document.fullscreenEnabled") { false }
    on<KiteDocument>("Document.createElement") { d, c ->
        val name = c.text(0)
        if (d.isHtml) d.createElement(name).let { e -> isOption(c)?.let { e.more.builtIn = it }; page.elements.created(this, e) }
        else d.createElementNS(if (d.contentType == "application/xhtml+xml") Namespaces.HTML else null, name)
    }
    on<KiteDocument>("Document.createElementNS") { d, c -> d.createElementNS(c.textOrNull(0), c.text(1)).let { e -> isOption(c, 2)?.let { e.more.builtIn = it }; page.elements.created(this, e) } }
    on<KiteDocument>("Document.createDocumentFragment") { d, _ -> d.createFragment() }
    on<KiteDocument>("Document.createTextNode") { d, c -> d.createText(c.text(0)) }
    on<KiteDocument>("Document.createCDATASection") { d, c ->
        if (d.isHtml) throw ScriptError("NotSupportedError", "This operation is not supported for HTML documents.")
        if ("]]>" in c.text(0)) throw ScriptError("InvalidCharacterError", "String cannot contain ']]>' since that is the end delimiter of a CData section.")
        d.createCData(c.text(0))
    }
    on<KiteDocument>("Document.createComment") { d, c -> d.createComment(c.text(0)) }
    on<KiteDocument>("Document.createProcessingInstruction") { d, c ->
        if (!isXmlName(c.text(0)) || "?>" in c.text(1)) throw ScriptError("InvalidCharacterError", "The target provided ('${c.text(0)}') is not a valid name.")
        d.createProcessingInstruction(c.text(0), c.text(1))
    }
    on<KiteDocument>("Document.importNode") { d, c ->
        val a = page.objectAt(c.host(0))
        if (a is AttrObject) AttrObject(null, null, d, a.namespace, a.prefix, a.localName, a.value) else {
            val n = a as KiteNode
            if (n is KiteDocument || n is KiteShadowRoot) throw ScriptError("NotSupportedError", "The node provided is a document or shadow root, which may not be imported.")
            n.cloneNode(c.flag(1), d).also { copy -> if (page.elements.definitions.isNotEmpty()) forEachShadowIncluding(copy) { if (it is KiteElement) page.elements.tryUpgrade(it) } }
        }
    }
    on<KiteDocument>("Document.adoptNode") { d, c -> val a = page.objectAt(c.host(0)); if (a is AttrObject) { a.element?.removeAttributeNS(a.namespace, a.localName); a } else d.adopt(a as KiteNode) }
    on<KiteDocument>("Document.createAttribute") { d, c ->
        val n = c.text(0)
        if (!isAttributeName(n)) throw ScriptError("InvalidCharacterError", "The localName provided ('$n') contains an invalid character.")
        AttrObject(null, null, d, null, null, if (d.isHtml) n.lowercaseAscii() else n, "")
    }
    on<KiteDocument>("Document.createAttributeNS") { d, c -> val e = d.createElement("p"); e.setAttributeNS(c.textOrNull(0), c.text(1), ""); e.attributes[0].let { AttrObject(null, null, d, it.namespace, it.prefix, it.localName, "") } }
    on<KiteDocument>("Document.createRange") { d, _ -> page.account.charge(RangeObject.SIZE); RangeObject(rangeSet(d).create()) }
    on<KiteDocument>("Document.getElementById") { d, c -> d.getElementById(c.text(0)) }
    on<KiteFragment>("DocumentFragment.getElementById") { f, c -> val id = c.text(0); var n = f.next(f); while (n != null && (n !is KiteElement || n.id != id)) n = n.next(f); n }
    on<KiteDocument>("Document.getElementsByName") { d, c -> val n = c.text(0); page.elements.single(d, "name $n") { ElementList(d, true, "NodeList") { it.isHtml && it.attribute("name") == n } } }
    on<KiteDocument>("Document.name-get") { d, c -> namedInDocument(d, c.text(0)) ?: Undefined }
    on<KiteDocument>("Document.hasFocus") { d, _ -> windowFor(d)?.isFocused ?: false }
    for (n in listOf("clear", "captureEvents", "releaseEvents")) on<KiteDocument>("Document.$n") { _, _ -> Undefined }
    fun write(name: String, end: String) = on<KiteDocument>("Document.$name") { d, c ->
        val text = (0 until c.size).joinToString("") { c.text(it) } + end
        if (!d.isHtml) throw ScriptError("InvalidStateError", "Only HTML documents support write().")
        val w = windowFor(d) ?: return@on Undefined
        val p = w.parser
        if (p != null && w.currentScript != null || p != null && w.isOpened) { if (w.isOpened) p.write(text) else p.documentWrite(text) } else if (p == null) { w.reopen(); w.parser!!.write(text) }
        Undefined
    }
    write("write", ""); write("writeln", "\n")
    on<KiteDocument>("Document.open") { d, _ -> windowFor(d)?.let { if (it.parser == null) it.reopen() }; d }
    on<KiteDocument>("Document.close") { d, _ -> windowFor(d)?.let { if (it.isOpened) { it.isOpened = false; it.finish() } }; Undefined }

    on<Implementation>("DOMImplementation.createDocumentType") { i, c -> if (c.text(0).any { it in " \t\n\r\u000C>\u0000" }) throw ScriptError("InvalidCharacterError", "The qualified name provided is not valid."); i.owner.createDoctype(c.text(0), c.text(1), c.text(2)) }
    on<Implementation>("DOMImplementation.createDocument") { _, c ->
        val d = KiteDocument.empty(html = false)
        page.adoptDocument(d)
        d.contentType = when (c.textOrNull(0)) { Namespaces.HTML -> "application/xhtml+xml"; Namespaces.SVG -> "image/svg+xml"; else -> "application/xml" }
        val e = if (c.text(1).isEmpty()) null else d.createElementNS(c.textOrNull(0), c.text(1))
        nodeOrNull(c, 2)?.let { d.appendChild(it) }
        if (e != null) d.appendChild(e)
        d
    }
    on<Implementation>("DOMImplementation.createHTMLDocument") { _, c ->
        val d = KiteDocument.empty()
        page.adoptDocument(d)
        d.appendChild(d.createDoctype("html"))
        val html = d.createElement("html"); d.appendChild(html)
        val head = d.createElement("head"); html.appendChild(head)
        if (c.has(0)) { val t = d.createElement("title"); head.appendChild(t); t.appendChild(d.createText(c.text(0))) }
        html.appendChild(d.createElement("body"))
        d
    }
    on<Implementation>("DOMImplementation.hasFeature") { _, _ -> true }
    add("DOMParser.new") { _, _ -> Plain("DOMParser") }
    on<WebObject>("DOMParser.parseFromString") { _, c -> parseDocument(c.text(0), c.text(1)) }
    add("XMLSerializer.new") { _, _ -> Plain("XMLSerializer") }
    on<WebObject>("XMLSerializer.serializeToString") { _, c -> XmlSerializer.write(node(c, 0)) }
}

/** The document of a text, whose scripts never run. */
internal fun Window.parseDocument(text: String, type: String): KiteDocument {
    val d = if (type == "text/html") KiteDocument.parse(text) else if (type in listOf("text/xml", "application/xml", "application/xhtml+xml", "image/svg+xml")) parseXml(text)
    else throw ScriptError("TypeError", "Failed to execute 'parseFromString' on 'DOMParser': The provided value '$type' is not a valid enum value of type SupportedType.")
    d.contentType = type
    d.url = document.url
    page.adoptDocument(d)
    return d
}

private fun Window.isOption(c: CallFrame, i: Int = 1): String? = c.handle(i)?.let { page.engine!!.get(c.realm, it, "is") as? String }
private fun isAttributeName(n: String) = n.isNotEmpty() && n.none { it in " \t\n\r\u000C\u0000/=>" }
private fun isXmlName(n: String): Boolean {
    fun start(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c == ':' || c == '_' || c in '\u00C0'..'\u02FF' && c != '\u00D7' && c != '\u00F7' || c in '\u0370'..'\u1FFF' && c != '\u037E' ||
        c in '\u200C'..'\u200D' || c in '\u2070'..'\u218F' || c in '\u2C00'..'\u2FEF' || c in '\u3001'..'\uDFFF' || c in '\uF900'..'\uFDCF' || c in '\uFDF0'..'\uFFFD'
    return n.isNotEmpty() && start(n[0]) && n.all { start(it) || it in '0'..'9' || it == '-' || it == '.' || it == '\u00B7' || it in '\u0300'..'\u036F' || it in '\u203F'..'\u2040' }
}

/** `document.name`: forms, images and frames by their name. */
private fun Window.namedInDocument(d: KiteDocument, name: String): Any? {
    val list = named(d)
    if (name !in list) return null
    val found = d.descendants.filter { it is KiteElement && it.isHtml && (it.localName in NAMED && it.attribute("name") == name || it.localName == "object" && it.id == name || it.localName == "img" && it.id == name && !it.attribute("name").isNullOrEmpty()) }.toList()
    return if (found.size == 1) found[0] else if (found.isEmpty()) null else page.elements.single(d, "named $name") { ElementList(d, true) { it.isHtml && it.localName in NAMED && it.attribute("name") == name } }
}

private val NAMED = setOf("embed", "form", "iframe", "img", "object")

/** All names and ids in a page, kept until it changes. Looking for one must be fast, because each unknown global asks. */
internal fun Window.named(d: KiteDocument): Set<String> {
    if (namesVersion == d.version && namesOf === d) return names
    val out = HashSet<String>()
    var n = d.next(d)
    while (n != null) { if (n is KiteElement) { n.id?.let { out.add(it) }; n.attribute("name")?.let { out.add(it) } }; n = n.next(d) }
    names = out; namesVersion = d.version; namesOf = d
    return out
}

internal fun Behaviours.windows() {
    for (n in listOf("HTMLIFrameElement", "HTMLFrameElement")) {
        get<KiteElement>("$n.contentWindow") { page.frames.windowOf(it) }
        get<KiteElement>("$n.contentDocument") { e -> page.frames.windowOf(e)?.takeIf { it.origin == origin }?.document }
    }
    add("EventTarget.new") { _, _ -> Plain("EventTarget") }
    on<NamedWindow>("WindowProperties.name-get") { w, c ->
        val name = c.text(0)
        val d = w.window.document
        if (name.isNotEmpty() && name[0] in '0'..'9') return@on w.window.children.getOrNull(name.toIntOrNull() ?: -1) ?: Undefined
        w.window.children.firstOrNull { it.name == name && name.isNotEmpty() }?.let { return@on it }
        if (name.isEmpty() || name !in w.window.named(d)) Undefined
        else d.descendants.filter { it is KiteElement && it.isHtml && it.localName in NAMED && it.attribute("name") == name || it is KiteElement && it.id == name }.toList().let { l ->
            if (l.isEmpty()) Undefined else if (l.size == 1) l[0] else page.elements.single(d, "window $name") { ElementList(d, true) { it.id == name || it.isHtml && it.localName in NAMED && it.attribute("name") == name } }
        }
    }
    for (n in listOf("window", "self", "frames")) get<Window>("Window.$n") { it }
    get<Window>("Window.top") { it.page.top }
    get<Window>("Window.parent") { it.parent ?: it }
    get<Window>("Window.document") { it.document }
    get<Window>("Window.opener") { null }
    set<Window>("Window.opener") { _, _ -> }
    get<Window>("Window.frameElement") { it.frame }
    get<Window>("Window.length") { it.children.size }
    get<Window>("Window.closed") { it.isClosed }
    get<Window>("Window.name") { it.name }
    set<Window>("Window.name") { w, c -> w.name = c.text(0) }
    get<Window>("Window.status") { "" }
    set<Window>("Window.status") { _, _ -> }
    get<Window>("Window.location") { w -> w.singles.getOrPut("location") { LocationObject(w) } }
    set<Window>("Window.location") { w, c -> w.navigate(page.engine!!.string(c.realm, c.any(0))) }
    get<Window>("Window.history") { w -> w.singles.getOrPut("history") { HistoryObject(w) } }
    get<Window>("Window.navigator") { w -> w.singles.getOrPut("navigator") { Plain("Navigator", w.document) } }
    get<Window>("Window.clientInformation") { w -> w.singles.getOrPut("navigator") { Plain("Navigator", w.document) } }
    get<Window>("Window.visualViewport") { w -> if (w.isClosed) null else w.singles.getOrPut("visualViewport") { VisualView(w) } }
    get<Window>("Window.screen") { w -> w.singles.getOrPut("screen") { Plain("Screen", w.document) } }
    get<Window>("Window.origin") { it.origin.toString() }
    get<Window>("Window.isSecureContext") { it.origin.isTrustworthy }
    get<Window>("Window.crossOriginIsolated") { false }
    get<Window>("Window.originAgentCluster") { false }
    get<Window>("Window.outerWidth") { page.viewport.width.toInt() }
    get<Window>("Window.outerHeight") { page.viewport.height.toInt() }
    get<Window>("Window.devicePixelRatio") { page.viewport.density.toDouble() }
    for (n in listOf("screenX", "screenLeft", "screenY", "screenTop")) get<Window>("Window.$n") { 0 }
    for ((n, area) in listOf("localStorage" to 0, "sessionStorage" to 1)) get<Window>("Window.$n") { w ->
        if (w.origin.isOpaque) throw ScriptError("SecurityError", "Access is denied for this document.")
        w.page.storage(area, w.origin.toString())
    }
    on<Window>("Window.close") { w, _ -> w.page.host.send(FromPage.CloseWindow()) }
    on<Window>("Window.stop") { w, _ -> w.parser?.abort() }
    for (n in listOf("focus", "blur", "print", "moveTo", "moveBy", "resizeTo", "resizeBy", "captureEvents", "releaseEvents")) on<Window>("Window.$n") { _, _ -> Undefined }
    on<Window>("Window.open") { w, c ->
        val address = if (c.has(0)) c.text(0) else ""
        w.page.host.send(FromPage.OpenWindow(if (address.isEmpty()) "about:blank" else w.page.resolve(w.document, address) ?: throw ScriptError("SyntaxError", "Unable to open a window with invalid URL '$address'."), if (c.has(1)) c.text(1) else "_blank", if (c.has(2)) c.text(2) else "")); null
    }
    on<Window>("Window.alert") { w, c -> w.page.host.ask(Question.Dialog("alert", if (c.has(0)) c.text(0) else "", "")); Undefined }
    on<Window>("Window.confirm") { w, c -> (w.page.host.ask(Question.Dialog("confirm", if (c.has(0)) c.text(0) else "", "")) as? Answer.Text)?.text != null }
    on<Window>("Window.prompt") { w, c -> (w.page.host.ask(Question.Dialog("prompt", if (c.has(0)) c.text(0) else "", if (c.has(1)) c.text(1) else "")) as? Answer.Text)?.text }
    on<Window>("Window.btoa") { _, c -> WebEncoding.btoa(c.text(0)) ?: throw ScriptError("InvalidCharacterError", "The string to be encoded contains characters outside of the Latin1 range.") }
    on<Window>("Window.atob") { _, c -> WebEncoding.atob(c.text(0)) ?: throw ScriptError("InvalidCharacterError", "The string to be decoded is not correctly encoded.") }

    // Location
    get<LocationObject>("Location.href") { it.window.url.href() }
    set<LocationObject>("Location.href") { l, c -> l.window.navigate(c.text(0)) }
    get<LocationObject>("Location.origin") { it.window.origin.toString() }
    fun part(name: String, read: (KiteUrl) -> String) {
        get<LocationObject>("Location.$name") { read(it.window.url) }
        set<LocationObject>("Location.$name") { l, c ->
            val u = KiteUrl.parse(l.window.url.href())!!
            if (name == "hash") u.setLocationHash(c.text(0)) else u.set(name, c.text(0))
            l.window.navigate(u.href())
        }
    }
    part("protocol") { it.protocol }; part("host") { it.hostWithPort }; part("hostname") { it.hostname }; part("port") { it.portString }; part("pathname") { it.pathname }; part("search") { it.search }; part("hash") { it.hash }
    on<LocationObject>("Location.assign") { l, c -> l.window.navigate(c.text(0)) }
    on<LocationObject>("Location.replace") { l, c -> l.window.navigate(c.text(0), replace = true) }
    on<LocationObject>("Location.reload") { l, _ -> l.window.reload() }

    get<HistoryObject>("History.length") { it.window.historyLength }
    get<HistoryObject>("History.scrollRestoration") { it.window.scrollRestoration }
    set<HistoryObject>("History.scrollRestoration") { h, c -> if (c.text(0) == "auto" || c.text(0) == "manual") h.window.scrollRestoration = c.text(0) }
    on<HistoryObject>("History.go") { h, c -> h.window.go(if (c.has(0)) c.int(0) else 0) }
    on<HistoryObject>("History.back") { h, _ -> h.window.go(-1) }
    on<HistoryObject>("History.forward") { h, _ -> h.window.go(1) }

    get<WebObject>("Navigator.userAgent") { page.options.userAgent }
    get<WebObject>("Navigator.appVersion") { page.options.userAgent.removePrefix("Mozilla/") }
    get<WebObject>("Navigator.appName") { "Netscape" }
    get<WebObject>("Navigator.appCodeName") { "Mozilla" }
    get<WebObject>("Navigator.product") { "Gecko" }
    get<WebObject>("Navigator.productSub") { "20030107" }
    get<WebObject>("Navigator.vendor") { "" }
    get<WebObject>("Navigator.vendorSub") { "" }
    get<WebObject>("Navigator.platform") { "Linux armv81" }
    get<WebObject>("Navigator.language") { page.options.languages.first() }
    get<WebObject>("Navigator.onLine") { true }
    get<WebObject>("Navigator.cookieEnabled") { !origin.isOpaque }
    get<WebObject>("Navigator.hardwareConcurrency") { 4 }
    get<WebObject>("Navigator.maxTouchPoints") { 5 }
    get<WebObject>("Navigator.pdfViewerEnabled") { false }
    on<WebObject>("Navigator.javaEnabled") { _, _ -> false }

    for (n in listOf("offsetLeft", "offsetTop", "pageLeft", "pageTop", "width", "height", "scale")) get<VisualView>("VisualViewport.$n") { v ->
        val w = v.window; val s = page.visual?.takeIf { w.parent == null }
        when (n) {
            "offsetLeft" -> s?.x?.toDouble() ?: 0.0; "offsetTop" -> s?.y?.toDouble() ?: 0.0
            "pageLeft" -> (s?.x ?: 0f) + w.geometry.ready().scrolled(null).first; "pageTop" -> (s?.y ?: 0f) + w.geometry.ready().scrolled(null).second
            "width" -> s?.width?.toDouble() ?: w.size.first; "height" -> s?.height?.toDouble() ?: w.size.second
            else -> s?.scale?.toDouble() ?: 1.0
        }
    }
    for (n in listOf("width", "availWidth")) get<WebObject>("Screen.$n") { page.viewport.screenWidth.toInt() }
    for (n in listOf("height", "availHeight")) get<WebObject>("Screen.$n") { page.viewport.screenHeight.toInt() }
    for (n in listOf("colorDepth", "pixelDepth")) get<WebObject>("Screen.$n") { 24 }

    get<StorageArea>("Storage.length") { it.map.size }
    on<StorageArea>("Storage.key") { s, c -> s.map.keys.elementAtOrNull(offset(c, 0)) }
    on<StorageArea>("Storage.name-get") { s, c -> s.map[c.text(0)] ?: Undefined }
    on<StorageArea>("Storage.getItem") { s, c -> s.map[c.text(0)] }
    for (n in listOf("name-set", "setItem")) on<StorageArea>("Storage.$n") { s, c -> s.set(c.text(0), c.text(1)) }
    for (n in listOf("name-delete", "removeItem")) on<StorageArea>("Storage.$n") { s, c -> s.remove(c.text(0)) }
    on<StorageArea>("Storage.clear") { s, _ -> s.clear() }
    on<StorageArea>("Storage.name-list") { s, _ -> s.map.keys.toList() }
}

internal fun parseXml(text: String): KiteDocument = try { KiteDocument.parseXml(text) } catch (e: KiteXmlException) {
    KiteDocument.empty(html = false).also { d ->
        val error = d.createElementNS("http://www.mozilla.org/newlayout/xml/parsererror.xml", "parsererror")
        error.appendChild(d.createText(e.message.orEmpty()))
        d.appendChild(error)
    }
}
