package io.github.yuroyami.kiteweb.dom

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** The namespaces of elements and attributes. */
public object Namespaces {
    public const val HTML: String = "http://www.w3.org/1999/xhtml"
    public const val SVG: String = "http://www.w3.org/2000/svg"
    public const val MATHML: String = "http://www.w3.org/1998/Math/MathML"
    public const val XLINK: String = "http://www.w3.org/1999/xlink"
    public const val XML: String = "http://www.w3.org/XML/1998/namespace"
    public const val XMLNS: String = "http://www.w3.org/2000/xmlns/"
}

/** An error of the DOM standard. [name] is its name there, such as `HierarchyRequestError`. */
public class KiteDomException(public val name: String, message: String) : RuntimeException(message)

/**
 * One node of a page tree. A node has direct links to its parent, its first and last child and its siblings. Every
 * change goes through one place, so what watches the tree sees each of them.
 *
 * A tree is not made for two threads at once.
 */
public sealed class KiteNode(ownerDocument: KiteDocument?) {
    private var owner: KiteDocument? = ownerDocument

    /** The document that made this node or adopted it. A document is its own. */
    public val ownerDocument: KiteDocument get() = owner ?: this as KiteDocument

    /** The parent, or null at the top of a tree. A shadow root has none. */
    public var parent: KiteNode? = null
        internal set
    public var firstChild: KiteNode? = null
        internal set
    public var lastChild: KiteNode? = null
        internal set
    public var previousSibling: KiteNode? = null
        internal set
    public var nextSibling: KiteNode? = null
        internal set

    /** Whether the top of the tree is a document, seen through shadow roots. */
    public var isConnected: Boolean = false
        internal set

    /** A slot for the part of the engine that shows this node to scripts. */
    @InternalKiteWebApi
    public var scriptHandle: Int = 0

    /** A slot for the part of the engine that lays this node out. */
    @InternalKiteWebApi
    public var renderData: Any? = null

    /** The name as the DOM standard writes it: `DIV`, `#text`, `#document`. */
    public abstract val nodeName: String

    /** The number of the node type in the DOM standard. An element is 1, a text is 3. */
    public abstract val nodeType: Int

    /** The parent when it is an element. */
    public val parentElement: KiteElement? get() = parent as? KiteElement

    /** The children in order. The sequence follows the links, so do not change the tree while it runs. */
    public val children: Sequence<KiteNode> get() = generateSequence(firstChild) { it.nextSibling }

    /** The children that are elements. */
    public val childElements: Sequence<KiteElement> get() = children.filterIsInstance<KiteElement>()

    /** The top of the tree of this node. It does not leave a shadow tree. */
    public val root: KiteNode
        get() {
            var node = this
            while (true) node = node.parent ?: return node
        }

    /** The top of the tree, seen through shadow roots. */
    public val composedRoot: KiteNode
        get() {
            var node = root
            while (node is KiteShadowRoot) node = node.host.root
            return node
        }

    /** The node after this one in the order of the page, inside [within]. */
    public fun next(within: KiteNode? = null): KiteNode? = firstChild ?: nextSkippingChildren(within)

    /** The node after this one and everything in it, inside [within]. */
    public fun nextSkippingChildren(within: KiteNode? = null): KiteNode? {
        var node: KiteNode = this
        while (node !== within) {
            node.nextSibling?.let { return it }
            node = node.parent ?: return null
        }
        return null
    }

    /** The node before this one in the order of the page. */
    public fun previous(within: KiteNode? = null): KiteNode? {
        if (this === within) return null
        var node = previousSibling ?: return parent
        while (true) node = node.lastChild ?: return node
    }

    /** Every node below this one, in the order of the page. */
    public val descendants: Sequence<KiteNode> get() = generateSequence(next(this)) { it.next(this) }

    /** Whether [other] is this node or stands below it. */
    public fun contains(other: KiteNode?): Boolean {
        var node = other
        while (node != null) {
            if (node === this) return true
            node = node.parent
        }
        return false
    }

    /** How many siblings stand before this node. */
    public val index: Int
        get() {
            var n = 0
            var node = previousSibling
            while (node != null) { n++; node = node.previousSibling }
            return n
        }

    /** All text below this node, joined. Setting it replaces the children with one text. */
    public open var textContent: String?
        get() {
            val only = firstChild
            if (only is KiteText && only.nextSibling == null) return only.data
            val out = StringBuilder()
            var node = next(this)
            while (node != null) {
                if (node is KiteText) out.append(node.data)
                node = node.next(this)
            }
            return out.toString()
        }
        set(value) = replaceAll(if (value.isNullOrEmpty()) null else ownerDocument.createText(value))

    /** Adds [node] as the last child and returns it. A fragment gives its children. */
    public fun appendChild(node: KiteNode): KiteNode = insertBefore(node, null)

    /**
     * Adds [node] before [reference], or at the end when it is null, and returns it. A node that has a parent
     * leaves it first. Throws [KiteDomException] when the tree would break a rule of the DOM standard.
     */
    public fun insertBefore(node: KiteNode, reference: KiteNode?): KiteNode {
        TreeRules.checkInsert(node, this, reference, replacing = null)
        TreeChanges.insert(node, this, if (reference === node) node.nextSibling else reference)
        return node
    }

    /** Puts [node] in the place of [child] and returns [child]. */
    public fun replaceChild(node: KiteNode, child: KiteNode): KiteNode {
        TreeRules.checkInsert(node, this, child, replacing = child)
        var reference = child.nextSibling
        if (reference === node) reference = node.nextSibling
        if (child.parent != null) TreeChanges.remove(child)
        TreeChanges.insert(node, this, reference)
        return child
    }

    /** Takes [child] out and returns it. */
    public fun removeChild(child: KiteNode): KiteNode {
        if (child.parent !== this) throw KiteDomException("NotFoundError", "The node to be removed is not a child of this node.")
        TreeChanges.remove(child)
        return child
    }

    /** Takes this node out of its parent. */
    public fun remove() {
        if (parent != null) TreeChanges.remove(this)
    }

    /** Replaces all children with [node], or takes them out when it is null. */
    public fun replaceAll(node: KiteNode?) {
        TreeChanges.replaceAll(this, node)
    }

    /** A copy of this node, with everything below it when [deep]. The copy has no parent. */
    public fun cloneNode(deep: Boolean = false, document: KiteDocument = ownerDocument): KiteNode {
        val top = shallowCopy(document)
        if (!deep) return top
        val target = top as? KiteDocument ?: document
        val pending = ArrayDeque<Pair<KiteNode, KiteNode>>()
        pending.addLast(this to top)
        while (pending.isNotEmpty()) {
            val (from, to) = pending.removeLast()
            if (from is KiteElement && to is KiteElement) {
                val contents = from.templateContents
                if (contents != null) pending.addLast(contents to to.templateContents!!)
                val shadow = from.shadowRoot
                if (shadow != null && shadow.isClonable) {
                    val copy = to.attachShadow(shadow.isOpen, shadow.delegatesFocus, shadow.isManualSlotAssignment, clonable = true, serializable = shadow.isSerializable)
                    copy.isDeclarative = shadow.isDeclarative
                    pending.addLast(shadow to copy)
                }
            }
            var child = from.firstChild
            while (child != null) {
                val copy = child.shallowCopy(target)
                TreeChanges.appendFresh(copy, to)
                if (child.firstChild != null || child is KiteElement && (child.shadowRoot != null || child.templateContents != null)) pending.addLast(child to copy)
                child = child.nextSibling
            }
        }
        return top
    }

    internal abstract fun shallowCopy(document: KiteDocument): KiteNode

    internal fun moveTo(document: KiteDocument) {
        if (owner != null) owner = document
    }

    /** Joins neighbouring texts and takes empty ones out, in the whole subtree. */
    public fun normalize() {
        var node = next(this)
        while (node != null) {
            if (node !is KiteText || node is KiteCData) { node = node.next(this); continue }
            if (node.data.isEmpty()) {
                val after = node.next(this)
                node.remove()
                node = after
                continue
            }
            var sibling = node.nextSibling
            if (sibling is KiteText && sibling !is KiteCData) {
                val all = StringBuilder(node.data)
                while (sibling is KiteText && sibling !is KiteCData) {
                    val after = sibling.nextSibling
                    ownerDocument.listeners.forEach { it.textsJoining(node as KiteText, sibling as KiteText, all.length) }
                    all.append(sibling.data)
                    sibling.remove()
                    sibling = after
                }
                node.replaceData(node.data.length, 0, all.substring(node.data.length))
            }
            node = node.next(this)
        }
    }

    /** Where [other] stands, as the bits of `compareDocumentPosition` in the DOM standard. */
    public fun compareDocumentPosition(other: KiteNode): Int {
        if (this === other) return 0
        val a = pathFromRoot(this)
        val b = pathFromRoot(other)
        if (a[0] !== b[0]) return 1 or 32 or 2
        var i = 0
        while (i < a.size && i < b.size && a[i] === b[i]) i++
        if (i == a.size) return 16 or 4
        if (i == b.size) return 8 or 2
        var node: KiteNode? = a[i].nextSibling
        while (node != null) {
            if (node === b[i]) return 4
            node = node.nextSibling
        }
        return 2
    }

    private fun pathFromRoot(node: KiteNode): List<KiteNode> {
        val out = ArrayList<KiteNode>()
        var at: KiteNode? = node
        while (at != null) { out.add(at); at = at.parent }
        out.reverse()
        return out
    }

    /** The first element below this node that matches [selector], or null. Throws [KiteDomException] for a selector that is no CSS. */
    public fun querySelector(selector: String): KiteElement? {
        val parsed = SelectorList.parse(selector, ownerDocument)
        var node = next(this)
        while (node != null) {
            if (node is KiteElement && parsed.matches(node, scope = this)) return node
            node = node.next(this)
        }
        return null
    }

    /** Every element below this node that matches [selector], in the order of the page. */
    public fun querySelectorAll(selector: String): List<KiteElement> {
        val parsed = SelectorList.parse(selector, ownerDocument)
        val out = ArrayList<KiteElement>()
        var node = next(this)
        while (node != null) {
            if (node is KiteElement && parsed.matches(node, scope = this)) out.add(node)
            node = node.next(this)
        }
        return out
    }
}

/** A node that holds text and no children. */
public sealed class KiteCharacterData(document: KiteDocument, data: String) : KiteNode(document) {
    /** The text. */
    public var data: String = data
        set(value) {
            val old = field
            ownerDocument.account?.let { it.charge(2L * (value.length - old.length)) }
            field = value
            ownerDocument.listeners.forEach { it.textChanged(this, old, 0, old.length, value.length) }
        }

    override var textContent: String?
        get() = data
        set(value) { data = value.orEmpty() }

    /** Replaces [count] characters at [offset] with [text]. */
    public fun replaceData(offset: Int, count: Int, text: String) {
        if (offset < 0 || offset > data.length) throw KiteDomException("IndexSizeError", "The offset $offset is larger than the node's length ${data.length}.")
        val end = if (count > data.length - offset || count < 0) data.length else offset + count
        val old = data
        val value = old.substring(0, offset) + text + old.substring(end)
        ownerDocument.account?.charge(2L * (value.length - old.length))
        rawSet(value)
        ownerDocument.listeners.forEach { it.textChanged(this, old, offset, end - offset, text.length) }
    }

    private fun rawSet(value: String) {
        val document = ownerDocument
        val saved = document.listeners
        val account = document.account
        document.listeners = emptyList()
        document.account = null
        data = value
        document.listeners = saved
        document.account = account
    }

    /** Adds [text] at the end, as a parser does. */
    internal fun append(text: String) = replaceData(data.length, 0, text)
}

/** A run of text. */
public open class KiteText internal constructor(document: KiteDocument, data: String) : KiteCharacterData(document, data) {
    override val nodeName: String get() = "#text"
    override val nodeType: Int get() = 3
    override fun shallowCopy(document: KiteDocument): KiteNode = KiteText(document, data)
    override fun toString(): String = "\"$data\""

    /** Cuts this text at [offset]. The part after it becomes a new sibling, which is returned. */
    public fun splitText(offset: Int): KiteText {
        if (offset < 0 || offset > data.length) throw KiteDomException("IndexSizeError", "The offset $offset is larger than the text.")
        val rest = ownerDocument.createText(data.substring(offset))
        val at = parent
        if (at != null) {
            TreeChanges.insert(rest, at, nextSibling)
            ownerDocument.listeners.forEach { it.textSplit(this, rest, offset) }
        }
        replaceData(offset, data.length - offset, "")
        return rest
    }
}

/** A CDATA section of an XML page. */
public class KiteCData internal constructor(document: KiteDocument, data: String) : KiteText(document, data) {
    override val nodeName: String get() = "#cdata-section"
    override val nodeType: Int get() = 4
    override fun shallowCopy(document: KiteDocument): KiteNode = KiteCData(document, data)
}

/** A comment. */
public class KiteComment internal constructor(document: KiteDocument, data: String) : KiteCharacterData(document, data) {
    override val nodeName: String get() = "#comment"
    override val nodeType: Int get() = 8
    override fun shallowCopy(document: KiteDocument): KiteNode = KiteComment(document, data)
    override fun toString(): String = "<!--$data-->"
}

/** A processing instruction, such as `<?name data?>`. */
public class KiteProcessingInstruction internal constructor(document: KiteDocument, public val target: String, data: String) : KiteCharacterData(document, data) {
    override val nodeName: String get() = target
    override val nodeType: Int get() = 7
    override fun shallowCopy(document: KiteDocument): KiteNode = KiteProcessingInstruction(document, target, data)
}

/** The doctype at the start of a page. */
public class KiteDoctype internal constructor(document: KiteDocument, public val name: String, public val publicId: String, public val systemId: String) : KiteNode(document) {
    override val nodeName: String get() = name
    override val nodeType: Int get() = 10
    override var textContent: String?
        get() = null
        set(_) = Unit
    override fun shallowCopy(document: KiteDocument): KiteNode = KiteDoctype(document, name, publicId, systemId)
}

/** A list of nodes without a parent of their own. Inserting it moves its children. */
public open class KiteFragment internal constructor(document: KiteDocument) : KiteNode(document) {
    override val nodeName: String get() = "#document-fragment"
    override val nodeType: Int get() = 11
    override fun shallowCopy(document: KiteDocument): KiteNode = KiteFragment(document)

    /** The template element whose contents this is, or null. */
    public var templateHost: KiteElement? = null
        internal set
}

/** The top of a shadow tree. */
public class KiteShadowRoot internal constructor(
    /** The element that carries this tree. */
    public val host: KiteElement,
    /** Whether scripts of the page can reach it from the element. */
    public val isOpen: Boolean,
    public val delegatesFocus: Boolean,
    public val isManualSlotAssignment: Boolean,
    public val isClonable: Boolean,
    public val isSerializable: Boolean,
) : KiteFragment(host.ownerDocument) {
    /** Whether the parser made it from a `<template shadowrootmode>`. */
    public var isDeclarative: Boolean = false
        internal set
}
