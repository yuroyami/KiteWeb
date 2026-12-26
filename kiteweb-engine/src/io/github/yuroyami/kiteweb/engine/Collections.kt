@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.script.*

/** A list of nodes that a script walks by index. */
internal open class NodeListObject(override val owner: KiteNode?, iface: String = "NodeList", private val read: () -> List<KiteNode>) : WebObject(iface) {
    private var version = -1L
    private var cache: List<KiteNode> = emptyList()

    /** The nodes now. A list of a tree is read again only after a change. */
    open fun nodes(): List<KiteNode> {
        val o = owner ?: return if (version == 0L) cache else read().also { cache = it; version = 0 }
        val now = o.ownerDocument.version.toLong()
        if (now != version) { cache = read(); version = now }
        return cache
    }
}

/** `childNodes`. It remembers where it was, because scripts walk it step by step while they change the tree. */
internal class ChildNodes(override val owner: KiteNode) : NodeListObject(owner, "NodeList", { owner.children.toList() })

/** A live list of elements. */
internal class ElementList(owner: KiteNode, private val deep: Boolean, iface: String = "HTMLCollection", private val test: (KiteElement) -> Boolean) : NodeListObject(owner, iface, {
    val out = ArrayList<KiteNode>()
    var n = if (deep) owner.next(owner) else owner.firstChild
    while (n != null) { if (n is KiteElement && test(n)) out.add(n); n = if (deep) n.next(owner) else n.nextSibling }
    out
})

/** The words of an attribute, such as `classList`. */
internal class Tokens(override val owner: KiteElement, val attribute: String, val supported: Set<String>? = null) : WebObject("DOMTokenList") {
    var words: List<String>
        get() = splitWords(owner.attribute(attribute))
        set(v) { if (v.isEmpty() && owner.attribute(attribute) == null) return; owner.setAttributeNS(null, attribute, v.joinToString(" ")) }
}

internal class AttributeMap(override val owner: KiteElement) : WebObject("NamedNodeMap")
internal class DataMap(override val owner: KiteElement) : WebObject("DOMStringMap")

private fun token(text: String): String {
    if (text.isEmpty()) throw ScriptError("SyntaxError", "The token provided must not be empty.")
    if (text.any { it in " \t\n\r\u000C" }) throw ScriptError("InvalidCharacterError", "The token provided ('$text') contains HTML space characters, which are not valid in tokens.")
    return text
}

private fun dataName(property: String): String {
    val out = StringBuilder("data-")
    for (i in property.indices) {
        val c = property[i]
        if (c == '-' && i + 1 < property.length && property[i + 1] in 'a'..'z') throw ScriptError("SyntaxError", "'$property' is not a valid property name.")
        if (c in 'A'..'Z') out.append('-').append(c + 32) else out.append(c)
    }
    return out.toString()
}

private fun propertyOf(attribute: String): String? {
    if (!attribute.startsWith("data-") || attribute.any { it in 'A'..'Z' }) return null
    val out = StringBuilder()
    var i = 5
    while (i < attribute.length) {
        if (attribute[i] == '-' && i + 1 < attribute.length && attribute[i + 1] in 'a'..'z') { out.append(attribute[i + 1] - 32); i += 2 } else out.append(attribute[i++])
    }
    return out.toString()
}

private fun named(list: List<KiteNode>, name: String): KiteNode? {
    if (name.isEmpty()) return null
    return list.firstOrNull { it is KiteElement && (it.id == name || it.isHtml && it.attribute("name") == name) }
}

internal fun Behaviours.collections() {
    for (i in listOf("NodeList", "HTMLCollection")) {
        get<NodeListObject>("$i.length") { it.nodes().size }
        on<NodeListObject>("$i.index-get") { l, c -> l.nodes().getOrNull(offset(c, 0)) ?: Undefined }
        on<NodeListObject>("$i.item") { l, c -> l.nodes().getOrNull(offset(c, 0)) }
    }
    on<NodeListObject>("HTMLCollection.name-get") { l, c -> named(l.nodes(), c.text(0)) ?: Undefined }
    on<NodeListObject>("HTMLCollection.namedItem") { l, c -> named(l.nodes(), c.text(0)) }
    on<NodeListObject>("HTMLCollection.name-list") { l, _ -> val out = LinkedHashSet<String>(); for (n in l.nodes()) if (n is KiteElement) { n.id?.let { out.add(it) }; if (n.isHtml) n.attribute("name")?.takeIf { it.isNotEmpty() }?.let { out.add(it) } }; out.toList() }

    // document.all
    get<KiteDocument>("Document.all") { d -> page.elements.single(d, "all") { ElementList(d, true, "HTMLAllCollection") { true } } }
    get<NodeListObject>("HTMLAllCollection.length") { it.nodes().size }
    on<NodeListObject>("HTMLAllCollection.index-get") { l, c -> l.nodes().getOrNull(offset(c, 0)) ?: Undefined }
    val names = setOf("a", "button", "embed", "form", "frame", "frameset", "iframe", "img", "input", "map", "meta", "object", "select", "textarea")
    fun Window.of(l: NodeListObject, name: String): Any? {
        fun fits(e: KiteElement) = e.id == name || e.isHtml && e.localName in names && e.attribute("name") == name
        if (name.isEmpty()) return null
        val found = l.nodes().filter { fits(it as KiteElement) }
        return if (found.size < 2) found.firstOrNull() else page.elements.single(l.owner!!, "all $name") { ElementList(l.owner!!, true) { fits(it) } }
    }
    on<NodeListObject>("HTMLAllCollection.name-get") { l, c -> of(l, c.text(0)) ?: Undefined }
    on<NodeListObject>("HTMLAllCollection.namedItem") { l, c -> of(l, c.text(0)) }
    on<NodeListObject>("HTMLAllCollection.item") { l, c -> if (!c.has(0)) null else c.text(0).let { t -> val i = t.toIntOrNull()?.takeIf { it >= 0 && it.toString() == t }; if (i != null) l.nodes().getOrNull(i) else of(l, t) } }

    get<Tokens>("DOMTokenList.length") { it.words.size }
    get<Tokens>("DOMTokenList.value") { it.owner.attribute(it.attribute) ?: "" }
    set<Tokens>("DOMTokenList.value") { t, c -> t.owner.setAttributeNS(null, t.attribute, c.text(0)) }
    on<Tokens>("DOMTokenList.index-get") { t, c -> t.words.getOrNull(offset(c, 0)) ?: Undefined }
    on<Tokens>("DOMTokenList.item") { t, c -> t.words.getOrNull(offset(c, 0)) }
    on<Tokens>("DOMTokenList.contains") { t, c -> c.text(0) in t.words }
    on<Tokens>("DOMTokenList.add") { t, c -> val add = List(c.size) { token(c.text(it)) }; t.words = (t.words + add).distinct(); Undefined }
    on<Tokens>("DOMTokenList.remove") { t, c -> val drop = List(c.size) { token(c.text(it)) }; t.words = t.words.filter { it !in drop }; Undefined }
    on<Tokens>("DOMTokenList.toggle") { t, c ->
        val word = token(c.text(0))
        val words = t.words
        if (word in words) { if (c.has(1) && c.flag(1)) true else { t.words = words - word; false } } else if (!c.has(1) || c.flag(1)) { t.words = words + word; true } else false
    }
    on<Tokens>("DOMTokenList.replace") { t, c ->
        val old = c.text(0); val new = c.text(1)
        if (old.isEmpty() || new.isEmpty()) throw ScriptError("SyntaxError", "The token provided must not be empty.")
        token(old); token(new)
        val words = t.words
        if (old !in words) false else { t.words = words.map { if (it == old) new else it }.distinct(); true }
    }
    on<Tokens>("DOMTokenList.supports") { t, c -> (t.supported ?: throw ScriptError("TypeError", "DOMTokenList has no supported tokens.")).contains(c.text(0).lowercaseAscii()) }

    get<AttributeMap>("NamedNodeMap.length") { it.owner.attributes.size }
    on<AttributeMap>("NamedNodeMap.index-get") { m, c -> m.owner.attributes.getOrNull(offset(c, 0))?.let { page.elements.attr(m.owner, it) } ?: Undefined }
    on<AttributeMap>("NamedNodeMap.item") { m, c -> m.owner.attributes.getOrNull(offset(c, 0))?.let { page.elements.attr(m.owner, it) } }
    fun find(m: AttributeMap, name: String) = name.let { if (m.owner.isHtml && m.owner.ownerDocument.isHtml) it.lowercaseAscii() else it }.let { n -> m.owner.attributes.firstOrNull { it.name == n } }
    on<AttributeMap>("NamedNodeMap.name-get") { m, c -> find(m, c.text(0))?.let { page.elements.attr(m.owner, it) } ?: Undefined }
    on<AttributeMap>("NamedNodeMap.name-list") { m, _ -> m.owner.attributes.map { it.name }.distinct() }
    on<AttributeMap>("NamedNodeMap.getNamedItem") { m, c -> find(m, c.text(0))?.let { page.elements.attr(m.owner, it) } }
    on<AttributeMap>("NamedNodeMap.getNamedItemNS") { m, c -> val ns = c.textOrNull(0)?.ifEmpty { null }; val n = c.text(1); m.owner.attributes.firstOrNull { it.namespace == ns && it.localName == n }?.let { page.elements.attr(m.owner, it) } }
    for (n in listOf("setNamedItem", "setNamedItemNS")) on<AttributeMap>("NamedNodeMap.$n") { m, c -> setAttributeNode(m.owner, page.objectAt(c.host(0)) as AttrObject) }
    on<AttributeMap>("NamedNodeMap.removeNamedItem") { m, c -> val a = find(m, c.text(0)) ?: throw ScriptError("NotFoundError", "No item with name '${c.text(0)}' was found."); page.elements.attr(m.owner, a).also { m.owner.removeAttributeNS(a.namespace, a.localName) } }
    on<AttributeMap>("NamedNodeMap.removeNamedItemNS") { m, c ->
        val ns = c.textOrNull(0)?.ifEmpty { null }; val n = c.text(1)
        val a = m.owner.attributes.firstOrNull { it.namespace == ns && it.localName == n } ?: throw ScriptError("NotFoundError", "No item with name '$n' was found.")
        page.elements.attr(m.owner, a).also { m.owner.removeAttributeNS(a.namespace, a.localName) }
    }

    on<DataMap>("DOMStringMap.name-get") { m, c -> val name = c.text(0); (if (name.contains(Regex("-[a-z]"))) null else m.owner.attribute(dataName(name))) ?: Undefined }
    on<DataMap>("DOMStringMap.name-set") { m, c -> m.owner.setAttribute(dataName(c.text(0)), c.text(1)); Undefined }
    on<DataMap>("DOMStringMap.name-delete") { m, c -> val name = c.text(0); if (!name.contains(Regex("-[a-z]"))) m.owner.removeAttribute(dataName(name)); Undefined }
    on<DataMap>("DOMStringMap.name-list") { m, _ -> m.owner.attributes.mapNotNull { propertyOf(it.localName) } }
}

/** Puts an attribute node on an element and returns the one it replaced. */
internal fun Window.setAttributeNode(e: KiteElement, a: AttrObject): AttrObject? {
    if (a.element != null && a.element !== e) throw ScriptError("InUseAttributeError", "The node provided is an attribute node that is already an attribute of another Element; attribute nodes must be explicitly cloned.")
    val present = e.attributes.firstOrNull { it.namespace == a.namespace && it.localName == a.localName }
    val old = present?.let { page.elements.attr(e, it) }
    if (old === a) return a
    val value = a.value
    if (old != null) { val v = old.value; e.moreOrNull?.attributes?.remove(present); old.detach(v) }
    if (a.namespace == null) e.setAttributeNS(null, a.localName, value) else e.setAttributeNS(a.namespace, a.name, value)
    val now = e.attributes.first { it.namespace == a.namespace && it.localName == a.localName }
    a.element = e
    a.attribute = now
    e.more.let { it.attributes ?: HashMap<KiteAttribute, AttrObject>().also { m -> it.attributes = m } }[now] = a
    if (a.number != 0 && e.scriptHandle != 0) page.engine?.joinTrees(-a.number, -e.scriptHandle)
    return old
}
