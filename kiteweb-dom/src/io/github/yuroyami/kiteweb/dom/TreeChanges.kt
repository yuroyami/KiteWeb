package io.github.yuroyami.kiteweb.dom

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** Hears every change of a tree, after it happened if not said otherwise. */
@InternalKiteWebApi
public interface TreeListener {
    /** [node] and everything below it is about to leave [parent]. */
    public fun removing(node: KiteNode, parent: KiteNode) {}

    /** Children of [parent] came or went. [previous] and [next] stand around the place. */
    public fun childrenChanged(parent: KiteNode, added: List<KiteNode>, removed: List<KiteNode>, previous: KiteNode?, next: KiteNode?) {}

    /** The [attribute] of [element] changed from [old] to [new]. Null means that it is not there. */
    public fun attributeChanged(element: KiteElement, attribute: KiteAttribute, old: String?, new: String?) {}

    /** [removed] characters at [offset] of [node] gave way to [added] new ones. [old] is the text before. */
    public fun textChanged(node: KiteCharacterData, old: String, offset: Int, removed: Int, added: Int) {}

    /** [node] was cut at [offset] and [rest] holds what stood after it. */
    public fun textSplit(node: KiteText, rest: KiteText, offset: Int) {}

    /** The text of [from] is about to join [into] at [offset], and [from] leaves. */
    public fun textsJoining(into: KiteText, from: KiteText, offset: Int) {}
    public fun shadowAttached(host: KiteElement) {}

    /** [node] and everything below it moved from the page [from] to its present one. */
    public fun adopted(node: KiteNode, from: KiteDocument) {}
    public fun elementCloned(from: KiteElement, copy: KiteElement) {}

    /** The parser has read the end tag of [element], or the end of the page. */
    public fun parserFinished(element: KiteElement) {}
}

/** The one place through which every change of a tree goes. */
internal object TreeChanges {
    /** Puts [node], or the children of a fragment, before [reference]. The rules were checked. */
    fun insert(node: KiteNode, parent: KiteNode, reference: KiteNode?) {
        val document = parent.ownerDocument
        val previous = if (reference == null) parent.lastChild else reference.previousSibling
        val added: List<KiteNode>
        if (node is KiteFragment) {
            added = node.children.toList()
            if (added.isEmpty()) return
            for (child in added) detach(child)
            notify(node.ownerDocument) { it.childrenChanged(node, emptyList(), added, null, null) }
        } else {
            if (node.parent != null) remove(node)
            added = listOf(node)
        }
        // What listens to the removal can have changed the tree.
        val before = reference?.takeIf { it.parent === parent }
        for (child in added) {
            if (child.ownerDocument !== document) changeDocument(child, document)
            link(child, parent, before)
            if (parent.isConnected) connect(child, true)
        }
        document.version++
        notify(document) { it.childrenChanged(parent, added, emptyList(), if (previous === node) node.previousSibling else previous, before) }
    }

    /** Adds a node that nobody knows yet as the last child. The tree of [parent] is not connected. */
    fun appendFresh(node: KiteNode, parent: KiteNode) = link(node, parent, null)

    /** Connects a whole document that was built with [appendFresh]. */
    fun connectParsed(document: KiteDocument) { for (child in document.children) connect(child, true) }

    /** Moves a node from the scratch page of a fragment parser. */
    fun moveParsed(node: KiteNode, to: KiteFragment) {
        val from = node.parent!!
        if (from.isConnected) connect(node, false)
        detach(node)
        changeDocument(node, to.ownerDocument)
        link(node, to, null)
    }

    fun remove(node: KiteNode) {
        val parent = node.parent ?: return
        val document = parent.ownerDocument
        notify(document) { it.removing(node, parent) }
        if (node.parent !== parent) return
        val previous = node.previousSibling
        val next = node.nextSibling
        detach(node)
        if (parent.isConnected) connect(node, false)
        document.version++
        notify(document) { it.childrenChanged(parent, emptyList(), listOf(node), previous, next) }
    }

    fun replaceAll(parent: KiteNode, node: KiteNode?) {
        val document = parent.ownerDocument
        val removed = parent.children.toList()
        for (child in removed) {
            notify(document) { it.removing(child, parent) }
            if (child.parent !== parent) continue
            detach(child)
            if (parent.isConnected) connect(child, false)
        }
        val added = when {
            node == null -> emptyList()
            node is KiteFragment -> node.children.toList().onEach { detach(it) }
            else -> { node.remove(); listOf(node) }
        }
        for (child in added) {
            if (child.ownerDocument !== document) changeDocument(child, document)
            link(child, parent, null)
            if (parent.isConnected) connect(child, true)
        }
        if (added.isEmpty() && removed.isEmpty()) return
        document.version++
        notify(document) { it.childrenChanged(parent, added, removed, null, null) }
    }

    fun attributeChanged(element: KiteElement, attribute: KiteAttribute, old: String?, new: String?) {
        element.attributeWasChanged(attribute)
        val document = element.ownerDocument
        if (element.isConnected && attribute.namespace == null && attribute.localName == "id" && element.root === document) {
            if (!old.isNullOrEmpty()) document.removeId(old, element)
            if (!new.isNullOrEmpty()) document.addId(new, element)
        }
        document.version++
        notify(document) { it.attributeChanged(element, attribute, old, new) }
    }

    private fun link(node: KiteNode, parent: KiteNode, before: KiteNode?) {
        node.parent = parent
        if (before == null) {
            val last = parent.lastChild
            node.previousSibling = last
            node.nextSibling = null
            if (last == null) parent.firstChild = node else last.nextSibling = node
            parent.lastChild = node
        } else {
            val previous = before.previousSibling
            node.previousSibling = previous
            node.nextSibling = before
            before.previousSibling = node
            if (previous == null) parent.firstChild = node else previous.nextSibling = node
        }
    }

    private fun detach(node: KiteNode) {
        val parent = node.parent ?: return
        val previous = node.previousSibling
        val next = node.nextSibling
        if (previous == null) parent.firstChild = next else previous.nextSibling = next
        if (next == null) parent.lastChild = previous else next.previousSibling = previous
        node.parent = null
        node.previousSibling = null
        node.nextSibling = null
    }

    /** Tells a subtree, shadow trees included, that it is or is no more in a document, and keeps the index of ids. */
    private fun connect(top: KiteNode, connected: Boolean) {
        val document = top.ownerDocument
        val shadows = ArrayList<KiteShadowRoot>(0)
        // Looked up only when an id asks for it, because the way to the top can be long. Null is not known yet.
        var inDocumentTree: Boolean? = if (connected) null else true
        var tree: KiteNode = top
        while (true) {
            var node: KiteNode? = tree
            while (node != null) {
                val was = node.isConnected
                node.isConnected = connected
                if (node is KiteElement) {
                    if (inDocumentTree != false && was != connected) {
                        val id = node.attribute("id")
                        if (!id.isNullOrEmpty()) {
                            if (inDocumentTree == null) inDocumentTree = top.root !is KiteShadowRoot
                            if (inDocumentTree) if (connected) document.addId(id, node) else document.removeId(id, node)
                        }
                    }
                    node.shadowRoot?.let { shadows.add(it) }
                }
                node = node.next(tree)
            }
            tree = shadows.removeLastOrNull() ?: return
            inDocumentTree = false
        }
    }

    fun changeDocument(top: KiteNode, document: KiteDocument) {
        val from = top.ownerDocument
        if (from === document) return
        val more = ArrayList<KiteNode>(0)
        var tree = top
        while (true) {
            var node: KiteNode? = tree
            while (node != null) {
                node.moveTo(if (tree.isInTemplate) document.templateDocument else document)
                if (node is KiteElement) {
                    node.shadowRoot?.let { more.add(it) }
                    node.templateContents?.let { more.add(it) }
                }
                node = node.next(tree)
            }
            tree = more.removeLastOrNull() ?: break
        }
        notify(from) { it.adopted(top, from) }
        if (document.listeners !== from.listeners) notify(document) { it.adopted(top, from) }
    }

    private val KiteNode.isInTemplate: Boolean get() = this is KiteFragment && templateHost != null

    private inline fun notify(document: KiteDocument, call: (TreeListener) -> Unit) {
        val all = document.listeners
        for (i in all.indices) call(all[i])
    }
}

/** What the DOM standard checks before a node goes into a tree. */
internal object TreeRules {
    private fun fail(message: String): Nothing = throw KiteDomException("HierarchyRequestError", message)

    fun checkInsert(node: KiteNode, parent: KiteNode, child: KiteNode?, replacing: KiteNode?) {
        if (parent !is KiteDocument && parent !is KiteFragment && parent !is KiteElement) fail("This node type does not support this method.")
        if (node.firstChild != null || node === parent || node is KiteElement && (node.shadowRoot != null || node.templateContents != null)) {
            var up: KiteNode? = parent
            while (up != null) {
                if (up === node) fail("The new child element contains the parent.")
                up = up.parent ?: (up as? KiteShadowRoot)?.host ?: (up as? KiteFragment)?.templateHost
            }
        }
        if (child != null && child.parent !== parent) {
            throw KiteDomException("NotFoundError", "The node before which the new node is to be inserted is not a child of this node.")
        }
        if (node is KiteDocument || node is KiteShadowRoot) fail("Nodes of type '${node.nodeName}' may not be inserted here.")
        if (node is KiteText && parent is KiteDocument) fail("Nodes of type '#text' may not be inserted inside nodes of type '#document'.")
        if (node is KiteDoctype && parent !is KiteDocument) fail("Nodes of type 'doctype' may not be inserted here.")
        if (parent !is KiteDocument) return
        val others = parent.children.filter { it !== replacing }
        fun doctypeFollows(): Boolean {
            var at = if (replacing != null) replacing.nextSibling else child
            while (at != null) { if (at is KiteDoctype) return true; at = at.nextSibling }
            return false
        }
        fun elementGoesIn() {
            if (others.any { it is KiteElement }) fail("Only one element on document allowed.")
            if (doctypeFollows()) fail("Cannot insert an element before a doctype.")
        }
        when (node) {
            is KiteFragment -> {
                val elements = node.childElements.count()
                if (elements > 1 || node.children.any { it is KiteText }) fail("Only one element on document allowed.")
                if (elements == 1) elementGoesIn()
            }
            is KiteElement -> elementGoesIn()
            is KiteDoctype -> {
                if (others.any { it is KiteDoctype }) fail("Only one doctype on document allowed.")
                var at = child?.previousSibling ?: if (child == null) parent.lastChild else null
                while (at != null) {
                    if (at is KiteElement && at !== replacing) fail("Cannot insert a doctype after an element.")
                    at = at.previousSibling
                }
            }
            else -> Unit
        }
    }
}
