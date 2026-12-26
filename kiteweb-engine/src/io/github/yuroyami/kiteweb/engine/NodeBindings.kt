@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.script.*

/** The node that is the argument [i]. An attribute is a node that belongs into no tree. */
internal fun Window.node(c: CallFrame, i: Int): KiteNode {
    val o = page.objectAt(c.host(i))
    return o as? KiteNode ?: throw ScriptError("HierarchyRequestError", "Nodes of type 'Attr' may not be inserted inside nodes of this type.")
}
internal fun Window.nodeOrNull(c: CallFrame, i: Int): KiteNode? = page.objectAt(c.host(i)) as? KiteNode
internal fun Window.element(c: CallFrame, i: Int): KiteElement = page.objectAt(c.host(i)) as KiteElement

/** Nodes and texts from argument [from] on, as one node. */
private fun Window.together(document: KiteDocument, c: CallFrame, from: Int = 0): KiteNode {
    if (c.size - from == 1) return if (c.host(from) != 0) node(c, from) else document.createText(c.text(from))
    val f = document.createFragment()
    for (i in from until c.size) f.appendChild(if (c.host(i) != 0) node(c, i) else document.createText(c.text(i)))
    return f
}

private fun CallFrame.nodesIn(w: Window): Set<KiteNode> = (0 until size).mapNotNullTo(HashSet()) { w.nodeOrNull(this, it) }

/** The prefix or the namespace that a node knows for a name. */
private fun lookupNamespace(node: KiteNode?, prefix: String?): String? {
    var e = when (node) { is KiteElement -> node; is KiteDocument -> node.documentElement; is KiteDoctype, is KiteFragment, null -> null; else -> node.parentElement }
    while (e != null) {
        if (prefix == "xml") return Namespaces.XML
        if (prefix == "xmlns") return Namespaces.XMLNS
        if (e.namespace != null && e.prefix == prefix) return e.namespace
        for (a in e.attributes) if (a.namespace == Namespaces.XMLNS && (a.prefix == "xmlns" && a.localName == prefix || a.prefix == null && a.localName == "xmlns" && prefix == null)) return a.value.ifEmpty { null }
        e = e.parentElement
    }
    return null
}

private fun lookupPrefix(node: KiteNode?, namespace: String?): String? {
    if (namespace.isNullOrEmpty()) return null
    var e = when (node) { is KiteElement -> node; is KiteDocument -> node.documentElement; is KiteDoctype, is KiteFragment, null -> null; else -> node.parentElement }
    while (e != null) {
        if (e.namespace == namespace && e.prefix != null) return e.prefix
        for (a in e.attributes) if (a.prefix == "xmlns" && a.value == namespace) return a.localName
        e = e.parentElement
    }
    return null
}

private fun sameNode(a: KiteNode, b: KiteNode): Boolean {
    if (a::class != b::class) return false
    return when (a) {
        is KiteElement -> { b as KiteElement; a.localName == b.localName && a.namespace == b.namespace && a.prefix == b.prefix && a.attributes.size == b.attributes.size && a.attributes.all { b.getAttributeNS(it.namespace, it.localName) == it.value } }
        is KiteDoctype -> { b as KiteDoctype; a.name == b.name && a.publicId == b.publicId && a.systemId == b.systemId }
        is KiteProcessingInstruction -> a.target == (b as KiteProcessingInstruction).target && a.data == b.data
        is KiteCharacterData -> a.data == (b as KiteCharacterData).data
        else -> true
    }
}

private fun isEqual(a: KiteNode, b: KiteNode): Boolean {
    var x: KiteNode? = a
    var y: KiteNode? = b
    while (x != null && y != null) {
        if (!sameNode(x, y) || (x.firstChild == null) != (y.firstChild == null) || x !== a && (x.nextSibling == null) != (y.nextSibling == null)) return false
        x = x.next(a); y = y.next(b)
    }
    return x == null && y == null
}

/** Registers for nodes, and with [attr] for attributes. */
private inline fun Behaviours.node(name: String, crossinline attr: Window.(AttrObject, CallFrame) -> Any?, crossinline run: Window.(KiteNode, CallFrame) -> Any?) =
    add(name) { self, c -> if (self is AttrObject) attr(self, c) else run(self as KiteNode, c) }

internal fun Behaviours.nodes() {
    node("Node.nodeType", { _, _ -> 2 }) { n, _ -> n.nodeType }
    node("Node.nodeName", { a, _ -> a.name }) { n, _ -> n.nodeName }
    node("Node.baseURI", { a, _ -> page.baseOf(a.document) }) { n, _ -> page.baseOf(n.ownerDocument) }
    node("Node.isConnected", { _, _ -> false }) { n, _ -> n.isConnected }
    node("Node.ownerDocument", { a, _ -> a.document }) { n, _ -> if (n is KiteDocument) null else n.ownerDocument }
    node("Node.parentNode", { _, _ -> null }) { n, _ -> n.parent }
    node("Node.parentElement", { _, _ -> null }) { n, _ -> n.parentElement }
    node("Node.childNodes", { _, _ -> NodeListObject(null) { emptyList() } }) { n, _ -> page.elements.single(n, "childNodes") { ChildNodes(n) } }
    node("Node.firstChild", { _, _ -> null }) { n, _ -> n.firstChild }
    node("Node.lastChild", { _, _ -> null }) { n, _ -> n.lastChild }
    node("Node.previousSibling", { _, _ -> null }) { n, _ -> n.previousSibling }
    node("Node.nextSibling", { _, _ -> null }) { n, _ -> n.nextSibling }
    node("Node.nodeValue", { a, _ -> a.value }) { n, _ -> (n as? KiteCharacterData)?.data }
    node("set Node.nodeValue", { a, c -> a.value = c.textOrNull(0).orEmpty(); Undefined }) { n, c -> (n as? KiteCharacterData)?.data = c.textOrNull(0).orEmpty(); Undefined }
    node("Node.textContent", { a, _ -> a.value }) { n, _ -> n.textContent }
    node("set Node.textContent", { a, c -> a.value = c.textOrNull(0).orEmpty(); Undefined }) { n, c -> n.textContent = c.textOrNull(0); Undefined }
    node("Node.getRootNode", { a, _ -> a }) { n, c ->
        val h = c.handle(0)
        if (h != null && page.engine!!.get(c.realm, h, "composed") == true) n.composedRoot else n.root
    }
    node("Node.hasChildNodes", { _, _ -> false }) { n, _ -> n.firstChild != null }
    node("Node.normalize", { _, _ -> Undefined }) { n, _ -> n.normalize() }
    node("Node.cloneNode", { a, _ -> AttrObject(null, null, a.document, a.namespace, a.prefix, a.localName, a.value) }) { n, c ->
        if (n is KiteShadowRoot) throw ScriptError("NotSupportedError", "ShadowRoot nodes are not clonable.")
        n.cloneNode(c.flag(0)).also { copy -> if (copy is KiteDocument) page.adoptDocument(copy); if (page.elements.definitions.isNotEmpty()) forEachShadowIncluding(copy) { if (it is KiteElement) page.elements.tryUpgrade(it) } }
    }
    node("Node.isEqualNode", { a, c -> (page.objectAt(c.host(0)) as? AttrObject)?.let { it.name == a.name && it.namespace == a.namespace && it.value == a.value } ?: false }) { n, c -> nodeOrNull(c, 0)?.let { isEqual(n, it) } ?: false }
    node("Node.isSameNode", { a, c -> page.objectAt(c.host(0)) === a }) { n, c -> page.objectAt(c.host(0)) === n }
    node("Node.compareDocumentPosition", { a, c -> if (page.objectAt(c.host(0)) === a) 0 else 1 or 32 or 2 }) { n, c -> nodeOrNull(c, 0)?.let { n.compareDocumentPosition(it) } ?: (1 or 32 or 2) }
    node("Node.contains", { a, c -> page.objectAt(c.host(0)) === a }) { n, c -> nodeOrNull(c, 0)?.let { n.contains(it) } ?: false }
    node("Node.lookupPrefix", { a, c -> lookupPrefix(a.element, c.textOrNull(0)) }) { n, c -> lookupPrefix(n, c.textOrNull(0)) }
    node("Node.lookupNamespaceURI", { a, c -> lookupNamespace(a.element, c.textOrNull(0)?.ifEmpty { null }) }) { n, c -> lookupNamespace(n, c.textOrNull(0)?.ifEmpty { null }) }
    node("Node.isDefaultNamespace", { a, c -> lookupNamespace(a.element, null) == c.textOrNull(0)?.ifEmpty { null } }) { n, c -> lookupNamespace(n, null) == c.textOrNull(0)?.ifEmpty { null } }
    val no: Window.(AttrObject, CallFrame) -> Any? = { _, _ -> throw ScriptError("HierarchyRequestError", "This node type does not support this method.") }
    node("Node.insertBefore", no) { n, c ->
        // A reference that is an attribute is no child.
        if (c.host(1) != 0 && nodeOrNull(c, 1) == null) throw ScriptError("NotFoundError", "The node before which the new node is to be inserted is not a child of this node.")
        n.insertBefore(node(c, 0), nodeOrNull(c, 1))
    }
    node("Node.appendChild", no) { n, c -> n.appendChild(node(c, 0)) }
    node("Node.replaceChild", no) { n, c -> n.replaceChild(node(c, 0), nodeOrNull(c, 1) ?: throw ScriptError("NotFoundError", "The node to be replaced is not a child of this node.")) }
    node("Node.removeChild", { _, _ -> throw ScriptError("NotFoundError", "The node to be removed is not a child of this node.") }) { n, c -> n.removeChild(nodeOrNull(c, 0) ?: throw ScriptError("NotFoundError", "The node to be removed is not a child of this node.")) }

    get<AttrObject>("Attr.namespaceURI") { it.namespace }
    get<AttrObject>("Attr.prefix") { it.prefix }
    get<AttrObject>("Attr.localName") { it.localName }
    get<AttrObject>("Attr.name") { it.name }
    get<AttrObject>("Attr.value") { it.value }
    set<AttrObject>("Attr.value") { a, c -> a.value = c.text(0) }
    get<AttrObject>("Attr.ownerElement") { it.element }
    get<AttrObject>("Attr.specified") { true }

    get<KiteCharacterData>("CharacterData.data") { it.data }
    set<KiteCharacterData>("CharacterData.data") { n, c -> n.data = c.text(0) }
    get<KiteCharacterData>("CharacterData.length") { it.data.length }
    on<KiteCharacterData>("CharacterData.substringData") { n, c ->
        val at = unsigned(c, 0); val count = unsigned(c, 1)
        if (at > n.data.length) throw ScriptError("IndexSizeError", "The offset $at is greater than the node's length (${n.data.length}).")
        n.data.substring(at.toInt(), minOf(at + count, n.data.length.toLong()).toInt())
    }
    on<KiteCharacterData>("CharacterData.appendData") { n, c -> n.replaceData(n.data.length, 0, c.text(0)) }
    on<KiteCharacterData>("CharacterData.insertData") { n, c -> n.replaceData(offset(c, 0), 0, c.text(1)) }
    on<KiteCharacterData>("CharacterData.deleteData") { n, c -> n.replaceData(offset(c, 0), offset(c, 1), "") }
    on<KiteCharacterData>("CharacterData.replaceData") { n, c -> n.replaceData(offset(c, 0), offset(c, 1), c.text(2)) }
    get<KiteText>("Text.wholeText") { n ->
        var first: KiteNode = n
        while (first.previousSibling is KiteText) first = first.previousSibling!!
        val out = StringBuilder()
        var at: KiteNode? = first
        while (at is KiteText) { out.append(at.data); at = at.nextSibling }
        out.toString()
    }
    on<KiteText>("Text.splitText") { n, c -> n.splitText(offset(c, 0)) }
    add("Text.new") { _, c -> document.createText(if (c.has(0)) c.text(0) else "") }
    add("Comment.new") { _, c -> document.createComment(if (c.has(0)) c.text(0) else "") }
    get<KiteProcessingInstruction>("ProcessingInstruction.target") { it.target }
    get<KiteDoctype>("DocumentType.name") { it.name }
    get<KiteDoctype>("DocumentType.publicId") { it.publicId }
    get<KiteDoctype>("DocumentType.systemId") { it.systemId }
    add("DocumentFragment.new") { _, _ -> document.createFragment() }

    for (i in listOf("Element", "CharacterData", "DocumentType")) {
        on<KiteNode>("$i.before") { n, c ->
            val parent = n.parent
            if (parent != null) {
                val given = c.nodesIn(this)
                var previous = n.previousSibling
                while (previous != null && previous in given) previous = previous.previousSibling
                val node = together(n.ownerDocument, c)
                parent.insertBefore(node, if (previous == null) parent.firstChild else previous.nextSibling)
            }
            Undefined
        }
        on<KiteNode>("$i.after") { n, c ->
            val parent = n.parent
            if (parent != null) {
                val given = c.nodesIn(this)
                var next = n.nextSibling
                while (next != null && next in given) next = next.nextSibling
                parent.insertBefore(together(n.ownerDocument, c), next)
            }
            Undefined
        }
        on<KiteNode>("$i.replaceWith") { n, c ->
            val parent = n.parent
            if (parent != null) {
                val given = c.nodesIn(this)
                var next = n.nextSibling
                while (next != null && next in given) next = next.nextSibling
                val node = together(n.ownerDocument, c)
                if (n.parent === parent) parent.replaceChild(node, n) else parent.insertBefore(node, next)
            }
            Undefined
        }
        on<KiteNode>("$i.remove") { n, _ -> n.remove() }
    }
    for (i in listOf("Element", "CharacterData")) {
        get<KiteNode>("$i.previousElementSibling") { n -> var x = n.previousSibling; while (x != null && x !is KiteElement) x = x.previousSibling; x }
        get<KiteNode>("$i.nextElementSibling") { n -> var x = n.nextSibling; while (x != null && x !is KiteElement) x = x.nextSibling; x }
    }
    for (i in listOf("Element", "Document", "DocumentFragment")) {
        get<KiteNode>("$i.children") { n -> page.elements.single(n, "children") { ElementList(n, deep = false) { true } } }
        get<KiteNode>("$i.firstElementChild") { n -> var x = n.firstChild; while (x != null && x !is KiteElement) x = x.nextSibling; x }
        get<KiteNode>("$i.lastElementChild") { n -> var x = n.lastChild; while (x != null && x !is KiteElement) x = x.previousSibling; x }
        get<KiteNode>("$i.childElementCount") { n -> n.children.count { it is KiteElement } }
        on<KiteNode>("$i.append") { n, c -> n.appendChild(together(n.ownerDocument, c)); Undefined }
        on<KiteNode>("$i.prepend") { n, c -> val node = together(n.ownerDocument, c); n.insertBefore(node, n.firstChild); Undefined }
        on<KiteNode>("$i.replaceChildren") { n, c ->
            val node = together(n.ownerDocument, c)
            // The rules come before the children leave.
            if (node.contains(n)) throw ScriptError("HierarchyRequestError", "The new child element contains the parent.")
            n.replaceAll(null); n.appendChild(node); Undefined
        }
        on<KiteNode>("$i.querySelector") { n, c -> n.querySelector(c.text(0)) }
        on<KiteNode>("$i.querySelectorAll") { n, c -> val list = n.querySelectorAll(c.text(0)); NodeListObject(null) { list } }
    }

    // Ranges
    add("Range.new") { _, _ -> page.account.charge(RangeObject.SIZE); RangeObject(rangeSet(document).create()) }
    get<RangeObject>("NodeRange.startContainer") { it.range.start.node }
    get<RangeObject>("NodeRange.endContainer") { it.range.end.node }
    get<RangeObject>("AbstractRange.startOffset") { it.range.start.offset }
    get<RangeObject>("AbstractRange.endOffset") { it.range.end.offset }
    get<RangeObject>("AbstractRange.collapsed") { it.range.isCollapsed }
    get<RangeObject>("Range.commonAncestorContainer") { it.range.commonAncestor }
    on<RangeObject>("Range.toString") { r, _ -> r.range.text }
    on<RangeObject>("Range.setStart") { r, c -> r.range.setStart(node(c, 0), offset(c, 1)) }
    on<RangeObject>("Range.setEnd") { r, c -> r.range.setEnd(node(c, 0), offset(c, 1)) }
    fun around(name: String, isStart: Boolean, after: Int) = on<RangeObject>("Range.$name") { r, c ->
        val n = node(c, 0)
        val p = n.parent ?: throw ScriptError("InvalidNodeTypeError", "the given Node has no parent.")
        if (isStart) r.range.setStart(p, n.index + after) else r.range.setEnd(p, n.index + after)
    }
    around("setStartBefore", true, 0); around("setStartAfter", true, 1); around("setEndBefore", false, 0); around("setEndAfter", false, 1)
    on<RangeObject>("Range.collapse") { r, c -> r.range.collapse(c.flag(0)) }
    on<RangeObject>("Range.selectNode") { r, c -> r.range.selectNode(node(c, 0)) }
    on<RangeObject>("Range.selectNodeContents") { r, c -> r.range.selectNodeContents(node(c, 0)) }
    on<RangeObject>("Range.compareBoundaryPoints") { r, c ->
        val how = c.int(0)
        if (how !in 0..3) throw ScriptError("NotSupportedError", "The comparison method provided must be one of 'START_TO_START', 'START_TO_END', 'END_TO_END', or 'END_TO_START'.")
        val o = (page.objectAt(c.host(1)) as RangeObject).range
        if (r.range.start.node.root !== o.start.node.root) throw ScriptError("WrongDocumentError", "The two Ranges are not in the same tree.")
        val a = if (how == 0 || how == 3) r.range.start else r.range.end
        val b = if (how == 0 || how == 1) o.start else o.end
        a.compareTo(b).coerceIn(-1, 1)
    }
    on<RangeObject>("Range.deleteContents") { r, _ -> r.range.deleteContents() }
    on<RangeObject>("Range.extractContents") { r, _ -> r.range.extractContents() }
    on<RangeObject>("Range.cloneContents") { r, _ -> r.range.extractContents(copy = true) }
    on<RangeObject>("Range.insertNode") { r, c -> r.range.insertNode(node(c, 0)) }
    on<RangeObject>("Range.surroundContents") { r, c -> r.range.surroundContents(node(c, 0)) }
    on<RangeObject>("Range.cloneRange") { r, _ -> page.account.charge(RangeObject.SIZE); RangeObject(rangeSet(r.range.start.node.ownerDocument).create().also { it.setStart(r.range.start.node, r.range.start.offset); it.setEnd(r.range.end.node, r.range.end.offset) }) }
    on<RangeObject>("Range.detach") { _, _ -> Undefined }
    on<RangeObject>("Range.comparePoint") { r, c ->
        val n = node(c, 0)
        if (n.root !== r.range.start.node.root) throw ScriptError("WrongDocumentError", "The node provided is not in the same tree as the Range.")
        val p = point(n, offset(c, 1))
        if (p < r.range.start) -1 else if (p > r.range.end) 1 else 0
    }
    on<RangeObject>("Range.isPointInRange") { r, c ->
        val n = node(c, 0)
        if (n.root !== r.range.start.node.root) false else point(n, offset(c, 1)).let { !(it < r.range.start) && !(it > r.range.end) }
    }
    on<RangeObject>("Range.intersectsNode") { r, c ->
        val n = node(c, 0)
        val p = n.parent
        if (n.root !== r.range.start.node.root) false else if (p == null) true else TreePoint(p, n.index) < r.range.end && TreePoint(p, n.index + 1) > r.range.start
    }
    on<RangeObject>("Range.createContextualFragment") { r, c ->
        val at = r.range.start.node.let { it as? KiteElement ?: it.parentElement }
        val context = if (at == null || at.isHtml("html")) r.range.start.node.ownerDocument.createElement("body") else at
        KiteDocument.parseFragment(c.text(0), context).also { f -> f.querySelectorAllFast("script").forEach { it.isAlreadyStarted = false; it.isParserInserted = false } }
    }
}

internal fun point(n: KiteNode, offset: Int): TreePoint {
    if (n is KiteDoctype) throw ScriptError("InvalidNodeTypeError", "The node provided is of type 'DocumentType'.")
    val length = if (n is KiteCharacterData) n.data.length else n.children.count()
    if (offset < 0 || offset > length) throw ScriptError("IndexSizeError", "The offset $offset is larger than the node's length ($length).")
    return TreePoint(n, offset)
}

internal fun unsigned(c: CallFrame, i: Int): Long = c.number(i).toLong() and 0xffffffffL

/** An unsigned number for a place in a text or list. What is too large for any of them becomes the largest. */
internal fun offset(c: CallFrame, i: Int): Int = unsigned(c, i).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

internal class RangeObject(val range: KiteRange) : WebObject("Range") {
    override fun released(page: Page) { range.detach(); page.account.charge(-(SIZE)) }
    companion object { const val SIZE = 200L }
}
