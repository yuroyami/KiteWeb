@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.script.*

/** An attribute that takes one of a few words. [missing] is its value when it is not there, [invalid] when it is something else. */
internal fun Behaviours.words(member: String, attribute: String, words: String, missing: String?, invalid: String? = missing) {
    val known = words.split(' ').toSet()
    get<KiteElement>(member) { e -> e.attribute(attribute).let { v -> if (v == null) missing else v.lowercaseAscii().takeIf { it in known } ?: invalid } }
    set<KiteElement>(member) { e, c -> if (c.isNull(0)) e.removeAttribute(attribute) else e.setAttribute(attribute, c.text(0)) }
}

private fun Behaviours.tokens(member: String, attribute: String, supported: String? = null) {
    val known = supported?.split(' ')?.toSet()
    get<KiteElement>(member) { e -> page.elements.single(e, member.substringAfter('.')) { Tokens(e, attribute, known) } }
    set<KiteElement>(member) { e, c -> e.setAttribute(attribute, page.engine!!.string(c.realm, c.any(0))) }
}

/** An address in an attribute, and its parts. */
private fun Behaviours.addressParts(i: String) {
    fun url(w: Window, e: KiteElement): KiteUrl? = e.attribute("href")?.let { KiteUrl.parse(it, w.page.baseOf(e.ownerDocument)) }
    get<KiteElement>("$i.href") { e -> e.attribute("href")?.let { url(this, e)?.href() ?: it } ?: "" }
    get<KiteElement>("$i.origin") { e -> url(this, e)?.origin() ?: "" }
    fun part(name: String, read: (KiteUrl) -> String) {
        get<KiteElement>("$i.$name") { e -> url(this, e)?.let(read) ?: if (name == "protocol") ":" else "" }
        set<KiteElement>("$i.$name") { e, c -> url(this, e)?.let { u -> u.set(name, c.text(0)); e.setAttribute("href", u.href()) } }
    }
    part("protocol") { it.protocol }; part("username") { it.username }; part("password") { it.password }; part("host") { it.hostWithPort }; part("hostname") { it.hostname }
    part("port") { it.portString }; part("pathname") { it.pathname }; part("search") { it.search }; part("hash") { it.hash }
}

private const val REFERRER = "no-referrer no-referrer-when-downgrade same-origin origin strict-origin origin-when-cross-origin strict-origin-when-cross-origin unsafe-url"

/** Elements by a name. HTML elements of an HTML page do not count the case. */
internal fun byTagName(root: KiteNode, name: String): ElementList {
    if (name == "*") return ElementList(root, true) { true }
    val lower = name.lowercaseAscii()
    return ElementList(root, true) { e -> e.qualifiedName == if (e.isHtml && e.ownerDocument.isHtml) lower else name }
}

internal fun byTagNameNS(root: KiteNode, namespace: String?, name: String): ElementList {
    val ns = namespace?.ifEmpty { null }
    return ElementList(root, true) { e -> (ns == "*" || e.namespace == ns) && (name == "*" || e.localName == name) }
}

internal fun byClassName(root: KiteNode, names: String): ElementList {
    val wanted = splitWords(names)
    return ElementList(root, true) { e -> wanted.isNotEmpty() && if (e.ownerDocument.quirksMode == QuirksMode.QUIRKS) wanted.all { w -> e.classes.any { it.equalsIgnoreAsciiCase(w) } } else e.classes.containsAll(wanted) }
}

internal fun Behaviours.elements() {
    get<KiteElement>("Element.namespaceURI") { it.namespace }
    get<KiteElement>("Element.prefix") { it.prefix }
    get<KiteElement>("Element.localName") { it.localName }
    get<KiteElement>("Element.tagName") { it.nodeName }
    fun plain(member: String, attribute: String) { get<KiteElement>(member) { it.attribute(attribute) ?: "" }; set<KiteElement>(member) { e, c -> e.setAttributeNS(null, attribute, c.text(0)) } }
    plain("Element.id", "id"); plain("Element.className", "class"); plain("Element.slot", "slot")
    tokens("Element.classList", "class")
    get<KiteElement>("Element.attributes") { e -> page.elements.single(e, "attributes") { AttributeMap(e) } }
    get<KiteElement>("Element.shadowRoot") { e -> e.shadowRoot?.takeIf { it.isOpen } }
    get<KiteElement>("Element.innerHTML") { it.innerHtml }
    set<KiteElement>("Element.innerHTML") { e, c -> e.innerHtml = c.text(0) }
    get<KiteElement>("Element.outerHTML") { it.outerHtml }
    set<KiteElement>("Element.outerHTML") { e, c ->
        val p = e.parent
        if (p is KiteDocument) throw ScriptError("NoModificationAllowedError", "This element's parent is of type '#document', which is not an element node.")
        if (p != null) p.replaceChild(KiteDocument.parseFragment(c.text(0), p as? KiteElement ?: e.ownerDocument.createElement("body")), e)
    }
    on<KiteElement>("Element.hasAttributes") { e, _ -> e.attributes.isNotEmpty() }
    on<KiteElement>("Element.getAttributeNames") { e, _ -> e.attributes.map { it.name } }
    on<KiteElement>("Element.getAttribute") { e, c -> e.getAttribute(c.text(0)) }
    on<KiteElement>("Element.getAttributeNS") { e, c -> e.getAttributeNS(c.textOrNull(0), c.text(1)) }
    on<KiteElement>("Element.setAttribute") { e, c -> e.setAttribute(c.text(0), c.text(1)) }
    on<KiteElement>("Element.setAttributeNS") { e, c -> e.setAttributeNS(c.textOrNull(0), c.text(1), c.text(2)) }
    on<KiteElement>("Element.removeAttribute") { e, c -> e.removeAttribute(c.text(0)); Undefined }
    on<KiteElement>("Element.removeAttributeNS") { e, c -> e.removeAttributeNS(c.textOrNull(0), c.text(1)); Undefined }
    on<KiteElement>("Element.toggleAttribute") { e, c ->
        val name = c.text(0)
        if (e.hasAttribute(name)) { if (c.has(1) && c.flag(1)) true else { e.removeAttribute(name); false } }
        else if (!c.has(1) || c.flag(1)) { e.setAttribute(name, ""); true } else { if (name.isEmpty()) e.setAttribute(name, ""); false }
    }
    on<KiteElement>("Element.hasAttribute") { e, c -> e.hasAttribute(c.text(0)) }
    on<KiteElement>("Element.hasAttributeNS") { e, c -> e.getAttributeNS(c.textOrNull(0), c.text(1)) != null }
    on<KiteElement>("Element.getAttributeNode") { e, c -> val n = c.text(0).let { if (e.isHtml && e.ownerDocument.isHtml) it.lowercaseAscii() else it }; e.attributes.firstOrNull { it.name == n }?.let { page.elements.attr(e, it) } }
    on<KiteElement>("Element.getAttributeNodeNS") { e, c -> val ns = c.textOrNull(0)?.ifEmpty { null }; val n = c.text(1); e.attributes.firstOrNull { it.namespace == ns && it.localName == n }?.let { page.elements.attr(e, it) } }
    for (n in listOf("setAttributeNode", "setAttributeNodeNS")) on<KiteElement>("Element.$n") { e, c -> setAttributeNode(e, page.objectAt(c.host(0)) as AttrObject) }
    on<KiteElement>("Element.removeAttributeNode") { e, c ->
        val a = page.objectAt(c.host(0)) as AttrObject
        if (a.element !== e) throw ScriptError("NotFoundError", "The node provided is owned by another element.")
        e.removeAttributeNS(a.namespace, a.localName); a
    }
    on<KiteElement>("Element.attachShadow") { e, c ->
        val h = c.handle(0) ?: throw ScriptError("TypeError", "Failed to execute 'attachShadow' on 'Element': parameter 1 is not of type 'ShadowRootInit'.")
        val s = page.engine!!
        fun read(name: String) = s.get(c.realm, h, name)
        val mode = read("mode")
        if (mode != "open" && mode != "closed") throw ScriptError("TypeError", "Failed to execute 'attachShadow' on 'Element': The provided value '$mode' is not a valid enum value of type ShadowRootMode.")
        e.attachShadow(mode == "open", read("delegatesFocus") == true, read("slotAssignment") == "manual", read("clonable") == true, read("serializable") == true)
    }
    on<KiteElement>("Element.closest") { e, c -> e.closest(c.text(0)) }
    on<KiteElement>("Element.matches") { e, c -> e.matches(c.text(0)) }
    on<KiteElement>("Element.webkitMatchesSelector") { e, c -> e.matches(c.text(0)) }
    for (i in listOf("Element", "Document")) {
        on<KiteNode>("$i.getElementsByTagName") { e, c -> val n = c.text(0); page.elements.single(e, "tag $n") { byTagName(e, n) } }
        on<KiteNode>("$i.getElementsByTagNameNS") { e, c -> val ns = c.textOrNull(0); val n = c.text(1); page.elements.single(e, "tag $ns $n") { byTagNameNS(e, ns, n) } }
        on<KiteNode>("$i.getElementsByClassName") { e, c -> val n = c.text(0); page.elements.single(e, "class $n") { byClassName(e, n) } }
    }
    fun place(where: String, e: KiteElement): Pair<KiteNode?, KiteNode?> = when (where.lowercaseAscii()) {
        "beforebegin" -> e.parent to e
        "afterbegin" -> e to e.firstChild
        "beforeend" -> e to null
        "afterend" -> e.parent to e.nextSibling
        else -> throw ScriptError("SyntaxError", "The value provided ('$where') is not one of 'beforeBegin', 'afterBegin', 'beforeEnd', or 'afterEnd'.")
    }
    on<KiteElement>("Element.insertAdjacentElement") { e, c -> val (p, before) = place(c.text(0), e); p?.insertBefore(node(c, 1), before) }
    on<KiteElement>("Element.insertAdjacentText") { e, c -> val (p, before) = place(c.text(0), e); p?.insertBefore(e.ownerDocument.createText(c.text(1)), before); Undefined }
    on<KiteElement>("Element.insertAdjacentHTML") { e, c ->
        val (p, before) = place(c.text(0), e)
        if (p == null || p is KiteDocument) throw ScriptError("NoModificationAllowedError", "The element has no parent.")
        val context = (p as? KiteElement)?.takeIf { !it.isHtml("html") } ?: e.ownerDocument.createElement("body")
        p.insertBefore(KiteDocument.parseFragment(c.text(1), context), before); Undefined
    }
    on<KiteElement>("Element.setHTMLUnsafe") { e, c -> e.innerHtml = c.text(0) }
    on<KiteElement>("Element.getHTML") { e, _ -> e.innerHtml }
    get<KiteElement>("Element.assignedSlot") { e -> slotOf(e)?.takeIf { (it.root as? KiteShadowRoot)?.isOpen == true } }
    get<KiteText>("Text.assignedSlot") { t -> slotOf(t)?.takeIf { (it.root as? KiteShadowRoot)?.isOpen == true } }

    get<KiteShadowRoot>("ShadowRoot.mode") { if (it.isOpen) "open" else "closed" }
    get<KiteShadowRoot>("ShadowRoot.delegatesFocus") { it.delegatesFocus }
    get<KiteShadowRoot>("ShadowRoot.serializable") { it.isSerializable }
    get<KiteShadowRoot>("ShadowRoot.clonable") { it.isClonable }
    get<KiteShadowRoot>("ShadowRoot.slotAssignment") { if (it.isManualSlotAssignment) "manual" else "named" }
    get<KiteShadowRoot>("ShadowRoot.host") { it.host }
    get<KiteShadowRoot>("ShadowRoot.innerHTML") { r -> HtmlSerializer.inner(r) }
    set<KiteShadowRoot>("ShadowRoot.innerHTML") { r, c -> r.replaceAll(KiteDocument.parseFragment(c.text(0), r.host)) }

    // Every HTML element
    get<KiteElement>("HTMLElement.hidden") { it.attribute("hidden").let { v -> if (v == null) false else if (v.equalsIgnoreAsciiCase("until-found")) "until-found" else true } }
    set<KiteElement>("HTMLElement.hidden") { e, c ->
        val v = c.any(0)
        if (v is String && v.equalsIgnoreAsciiCase("until-found")) e.setAttribute("hidden", "until-found")
        else if (v == null || v == Undefined || v == false || v == 0 || v == "" || v is Double && (v.isNaN() || v == 0.0)) e.removeAttribute("hidden") else e.setAttribute("hidden", "")
    }
    words("HTMLElement.dir", "dir", "ltr rtl auto", "")
    get<KiteElement>("HTMLElement.translate") { e -> var x: KiteElement? = e; var r = true; while (x != null) { val v = x.attribute("translate")?.lowercaseAscii(); if (v == "yes" || v == "") break; if (v == "no") { r = false; break }; x = x.parentElement }; r }
    set<KiteElement>("HTMLElement.translate") { e, c -> e.setAttribute("translate", if (c.flag(0)) "yes" else "no") }
    get<KiteElement>("HTMLElement.draggable") { e -> when (e.attribute("draggable")?.lowercaseAscii()) { "true" -> true; "false" -> false; else -> e.isHtml("img") || e.isHtml("a") && e.attribute("href") != null } }
    set<KiteElement>("HTMLElement.draggable") { e, c -> e.setAttribute("draggable", c.flag(0).toString()) }
    get<KiteElement>("HTMLElement.spellcheck") { e -> var x: KiteElement? = e; var r = true; while (x != null) { val v = x.attribute("spellcheck")?.lowercaseAscii(); if (v == "true" || v == "") break; if (v == "false") { r = false; break }; x = x.parentElement }; r }
    set<KiteElement>("HTMLElement.spellcheck") { e, c -> e.setAttribute("spellcheck", c.flag(0).toString()) }
    words("HTMLElement.enterKeyHint", "enterkeyhint", "enter done go next previous search send", "")
    words("HTMLElement.inputMode", "inputmode", "none text tel url email numeric decimal search", "")
    words("HTMLElement.popover", "popover", "auto manual hint", null, "manual")
    get<KiteElement>("HTMLElement.contentEditable") { e -> when (e.attribute("contenteditable")?.lowercaseAscii()) { "", "true" -> "true"; "false" -> "false"; "plaintext-only" -> "plaintext-only"; else -> "inherit" } }
    set<KiteElement>("HTMLElement.contentEditable") { e, c ->
        when (val v = c.text(0).lowercaseAscii()) { "inherit" -> e.removeAttribute("contenteditable"); "true", "false", "plaintext-only" -> e.setAttribute("contenteditable", v)
            else -> throw ScriptError("SyntaxError", "The value provided ('${c.text(0)}') is not one of 'true', 'false', 'plaintext-only', or 'inherit'.") }
    }
    get<KiteElement>("HTMLElement.isContentEditable") { isEditable(it) }
    for (i in listOf("HTMLElement", "SVGElement")) {
        get<KiteElement>("$i.dataset") { e -> page.elements.single(e, "dataset") { DataMap(e) } }
        get<KiteElement>("$i.nonce") { it.moreOrNull?.nonce ?: it.attribute("nonce") ?: "" }
        set<KiteElement>("$i.nonce") { e, c -> e.more.nonce = c.text(0) }
        get<KiteElement>("$i.tabIndex") { e -> parseInteger(e.attribute("tabindex"))?.toInt() ?: if (isFocusableByNature(e) || e.isHtml && e.localName in TABS || e.isHtml("summary") && (e.parentElement?.isHtml("details") == true)) 0 else -1 }
    }
    on<KiteElement>("HTMLElement.click") { e, _ -> if (!isDisabled(e)) callInside("click", e); Undefined }

    addressParts("HTMLAnchorElement"); addressParts("HTMLAreaElement")
    get<KiteElement>("HTMLAnchorElement.text") { it.textContent }
    set<KiteElement>("HTMLAnchorElement.text") { e, c -> e.textContent = c.text(0) }
    tokens("HTMLAnchorElement.relList", "rel", "noreferrer noopener opener"); tokens("HTMLAreaElement.relList", "rel", "noreferrer noopener opener"); tokens("HTMLFormElement.relList", "rel", "noreferrer noopener opener")
    tokens("HTMLLinkElement.relList", "rel", "stylesheet icon preload modulepreload preconnect dns-prefetch prefetch alternate manifest"); tokens("HTMLLinkElement.sizes", "sizes"); tokens("HTMLOutputElement.htmlFor", "for")
    tokens("HTMLIFrameElement.sandbox", "sandbox", "allow-forms allow-modals allow-popups allow-popups-to-escape-sandbox allow-same-origin allow-scripts allow-top-navigation")
    for (i in listOf("Anchor", "Area", "Link", "IFrame", "Image", "Script")) words("HTML${i}Element.referrerPolicy", "referrerpolicy", REFERRER, "")
    for (i in listOf("Link", "Image", "Script", "Media")) words("HTML${i}Element.crossOrigin", "crossorigin", "anonymous use-credentials", null, "anonymous")
    for (i in listOf("Link", "Image", "Script")) words("HTML${i}Element.fetchPriority", "fetchpriority", "high low auto", "auto")
    for (i in listOf("Image", "IFrame")) words("HTML${i}Element.loading", "loading", "lazy eager", "eager")
    words("HTMLImageElement.decoding", "decoding", "sync async auto", "auto")

    // Scripts and templates
    get<KiteElement>("HTMLScriptElement.src") { e -> e.attribute("src")?.let { page.resolve(e.ownerDocument, it) ?: it } ?: "" }
    set<KiteElement>("HTMLScriptElement.src") { e, c -> e.setAttribute("src", c.text(0)) }
    get<KiteElement>("HTMLScriptElement.async") { e -> e.attribute("async") != null || e.moreOrNull?.value != "in-order" && !e.isParserInserted && !e.isAlreadyStarted }
    set<KiteElement>("HTMLScriptElement.async") { e, c -> e.more.value = "in-order"; if (c.flag(0)) e.setAttribute("async", "") else e.removeAttribute("async") }
    get<KiteElement>("HTMLScriptElement.text") { Scripts.childText(it) }
    set<KiteElement>("HTMLScriptElement.text") { e, c -> e.textContent = c.text(0) }
    add("HTMLScriptElement.supports") { _, c -> c.text(0) in listOf("classic", "module", "importmap") }
    get<KiteElement>("HTMLTemplateElement.content") { it.templateContents }
    words("HTMLTemplateElement.shadowRootMode", "shadowrootmode", "open closed", "")
    get<KiteElement>("HTMLTitleElement.text") { Scripts.childText(it) }
    set<KiteElement>("HTMLTitleElement.text") { e, c -> e.textContent = c.text(0) }
    on<KiteElement>("HTMLSlotElement.assignedNodes") { e, c -> assigned(e, isFlat(c)) }
    on<KiteElement>("HTMLSlotElement.assignedElements") { e, c -> assigned(e, isFlat(c)).filter { it is KiteElement } }

    // Tables
    fun section(t: KiteElement, name: String) = t.children.firstOrNull { it is KiteElement && it.isHtml(name) } as KiteElement?
    fun rowsOf(t: KiteElement): List<KiteNode> {
        val kids = t.children.filterIsInstance<KiteElement>().toList()
        fun rows(s: KiteElement) = s.children.filter { it is KiteElement && it.isHtml("tr") }.toList()
        return kids.filter { it.isHtml("thead") }.flatMap(::rows) + kids.flatMap { if (it.isHtml("tr")) listOf(it) else if (it.isHtml("tbody")) rows(it) else emptyList() } + kids.filter { it.isHtml("tfoot") }.flatMap(::rows)
    }
    for ((p, name) in listOf("caption" to "caption", "tHead" to "thead", "tFoot" to "tfoot")) {
        fun put(t: KiteElement, e: KiteElement) {
            when (name) {
                "caption" -> t.insertBefore(e, t.firstChild)
                "thead" -> t.insertBefore(e, t.children.firstOrNull { it is KiteElement && !it.isHtml("caption") && !it.isHtml("colgroup") })
                else -> t.appendChild(e)
            }
        }
        get<KiteElement>("HTMLTableElement.$p") { section(it, name) }
        set<KiteElement>("HTMLTableElement.$p") { t, c ->
            val e = nodeOrNull(c, 0) as KiteElement?
            if (e != null && !e.isHtml(name)) throw ScriptError("HierarchyRequestError", "Not a $name element.")
            section(t, name)?.remove(); if (e != null) put(t, e)
        }
        val title = p.replaceFirstChar { it.uppercase() }
        on<KiteElement>("HTMLTableElement.create$title") { t, _ -> section(t, name) ?: t.ownerDocument.createElement(name).also { put(t, it) } }
        on<KiteElement>("HTMLTableElement.delete$title") { t, _ -> section(t, name)?.remove(); Undefined }
    }
    on<KiteElement>("HTMLTableElement.createTBody") { t, _ -> t.ownerDocument.createElement("tbody").also { b -> t.insertBefore(b, (t.children.lastOrNull { it is KiteElement && it.isHtml("tbody") })?.nextSibling) } }
    get<KiteElement>("HTMLTableElement.tBodies") { t -> page.elements.single(t, "tBodies") { ElementList(t, false) { it.isHtml("tbody") } } }
    get<KiteElement>("HTMLTableElement.rows") { t -> page.elements.single(t, "rows") { NodeListObject(t, "HTMLCollection") { rowsOf(t) } } }
    get<KiteElement>("HTMLTableSectionElement.rows") { t -> page.elements.single(t, "rows") { ElementList(t, false) { it.isHtml("tr") } } }
    get<KiteElement>("HTMLTableRowElement.cells") { t -> page.elements.single(t, "cells") { ElementList(t, false) { it.isHtml("td") || it.isHtml("th") } } }
    fun position(c: CallFrame, size: Int): Int { val i = if (c.has(0)) c.int(0) else -1; if (i < -1 || i > size) throw ScriptError("IndexSizeError", "The index provided ($i) is outside the range [-1, $size]."); return if (i == -1) size else i }
    on<KiteElement>("HTMLTableElement.insertRow") { t, c ->
        val rows = rowsOf(t); val i = position(c, rows.size); val row = t.ownerDocument.createElement("tr")
        when {
            rows.isEmpty() -> (t.children.lastOrNull { it is KiteElement && it.isHtml("tbody") } ?: t.ownerDocument.createElement("tbody").also { t.appendChild(it) }).appendChild(row)
            i == rows.size -> rows.last().parent!!.appendChild(row)
            else -> rows[i].parent!!.insertBefore(row, rows[i])
        }
        row
    }
    fun removal(c: CallFrame, rows: List<KiteNode>) { val i = c.int(0); if (i < -1 || i >= rows.size) throw ScriptError("IndexSizeError", "The index provided ($i) is outside the range."); if (i == -1) rows.lastOrNull()?.remove() else rows[i].remove() }
    on<KiteElement>("HTMLTableElement.deleteRow") { t, c -> removal(c, rowsOf(t)) }
    fun kids(t: KiteElement, vararg names: String) = t.children.filter { it is KiteElement && names.any { n -> it.isHtml(n) } }.toList()
    on<KiteElement>("HTMLTableSectionElement.insertRow") { t, c -> val r = kids(t, "tr"); val i = position(c, r.size); t.ownerDocument.createElement("tr").also { t.insertBefore(it, r.getOrNull(i)) } }
    on<KiteElement>("HTMLTableSectionElement.deleteRow") { t, c -> removal(c, kids(t, "tr")) }
    on<KiteElement>("HTMLTableRowElement.insertCell") { t, c -> val r = kids(t, "td", "th"); val i = position(c, r.size); t.ownerDocument.createElement("td").also { t.insertBefore(it, r.getOrNull(i)) } }
    on<KiteElement>("HTMLTableRowElement.deleteCell") { t, c -> removal(c, kids(t, "td", "th")) }
    get<KiteElement>("HTMLTableRowElement.rowIndex") { r -> var t = r.parentElement; if (t != null && !t.isHtml("table")) t = t.parentElement; if (t == null || !t.isHtml("table")) -1 else rowsOf(t).indexOf(r) }
    get<KiteElement>("HTMLTableRowElement.sectionRowIndex") { r -> r.parentElement?.let { p -> kids(p, "tr").indexOf(r) } ?: -1 }
}

private fun Window.isFlat(c: CallFrame) = c.handle(0)?.let { page.engine!!.get(c.realm, it, "flatten") == true } ?: false

/** The slot that shows [node], or null. */
internal fun slotOf(node: KiteNode): KiteElement? {
    val root = (node.parent as? KiteElement)?.shadowRoot ?: return null
    if (root.isManualSlotAssignment) return root.querySelectorAllFast("slot").firstOrNull { s -> s.moreOrNull?.slotted?.contains(node) == true }
    val name = (node as? KiteElement)?.attribute("slot") ?: ""
    return root.querySelectorAllFast("slot").firstOrNull { (it.attribute("name") ?: "") == name }
}

/** The nodes that [slot] shows. When there are none and [flat] is set, its own children. */
internal fun assigned(slot: KiteElement, flat: Boolean): List<KiteNode> {
    val root = slot.root as? KiteShadowRoot ?: return emptyList()
    val own = root.host.children.filter { (it is KiteElement || it is KiteText) && slotOf(it) === slot }.toList()
    if (!flat) return own
    val from = own.ifEmpty { slot.children.filter { it is KiteElement || it is KiteText }.toList() }
    return from.flatMap { if (it is KiteElement && it.isHtml("slot") && it.root is KiteShadowRoot) assigned(it, true) else listOf(it) }
}

internal fun isEditable(e: KiteElement): Boolean {
    var x: KiteElement? = e
    while (x != null) { when (x.attribute("contenteditable")?.lowercaseAscii()) { "", "true", "plaintext-only" -> return true; "false" -> return false }; x = x.parentElement }
    return false
}

private val FIELDS = setOf("button", "input", "select", "textarea")

internal fun isDisabled(e: KiteElement): Boolean {
    if (!e.isHtml || e.localName !in FIELDS && e.localName != "option" && e.localName != "optgroup" && e.localName != "fieldset") return false
    if (e.attribute("disabled") != null) return true
    if (e.localName == "option") return e.parentElement?.let { it.isHtml("optgroup") && it.attribute("disabled") != null } ?: false
    var x = e.parentElement
    var below: KiteElement = e
    while (x != null) {
        if (x.isHtml("fieldset") && x.attribute("disabled") != null && x.children.firstOrNull { it is KiteElement && it.isHtml("legend") }.let { it !== below || it == null }) return true
        below = x
        x = x.parentElement
    }
    return false
}

internal fun isFocusableByNature(e: KiteElement): Boolean = when {
    !e.isHtml -> e.isSvg && e.localName == "a" && (e.attribute("href") != null || e.getAttributeNS(Namespaces.XLINK, "href") != null)
    e.localName in FIELDS -> !(e.localName == "input" && e.attribute("type")?.lowercaseAscii() == "hidden")
    e.localName == "a" || e.localName == "area" -> e.attribute("href") != null
    e.localName == "iframe" -> true
    e.localName == "summary" -> e.parentElement?.let { p -> p.isHtml("details") && p.children.first { it is KiteElement && it.isHtml("summary") } === e } ?: false
    e.localName == "audio" || e.localName == "video" -> e.attribute("controls") != null
    else -> isEditable(e) && e.parentElement?.let { isEditable(it) } != true
}

/** Elements that say 0 without `tabindex`, whether they can get the focus or not. */
private val TABS = setOf("a", "area", "button", "frame", "iframe", "input", "object", "select", "textarea")
