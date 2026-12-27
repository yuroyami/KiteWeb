package io.github.yuroyami.kiteweb.dom

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** A place in the tree: before the child [offset] of an element, or before the letter [offset] of a text. */
@InternalKiteWebApi
public class TreePoint(public val node: KiteNode, public val offset: Int) {
    /** Less than zero when this stands before [other], more when after. Both must be in one tree. */
    public operator fun compareTo(other: TreePoint): Int {
        if (node === other.node) return offset.compareTo(other.offset)
        val position = node.compareDocumentPosition(other.node)
        if (position and 1 != 0) return -1 // In two trees nothing comes first.
        if (position and 2 != 0) return -other.compareTo(this) // The other node comes first.
        if (position and 16 != 0) { // The other node is inside of this one.
            var child = other.node
            while (child.parent !== node) child = child.parent!!
            return if (child.index < offset) 1 else -1
        }
        return -1
    }

    override fun equals(other: Any?): Boolean = other is TreePoint && node === other.node && offset == other.offset
    override fun hashCode(): Int = offset
}

/** The ranges of a document. They move with each change of the tree, by the DOM standard. */
@InternalKiteWebApi
public class RangeSet(private val document: KiteDocument) : TreeListener {
    private val ranges = ArrayList<KiteRange>()

    /** A new range at the start of the document. Call [KiteRange.detach] when nobody needs it, or the set keeps it. */
    public fun create(): KiteRange = KiteRange(this, TreePoint(document, 0)).also { ranges.add(it) }

    internal fun drop(range: KiteRange) { ranges.remove(range) }

    private inline fun move(change: (TreePoint) -> TreePoint) {
        for (r in ranges) r.setRaw(change(r.start), change(r.end))
    }

    override fun removing(node: KiteNode, parent: KiteNode) {
        if (ranges.isEmpty()) return
        val index = node.index
        move { p ->
            if (node.contains(p.node)) TreePoint(parent, index)
            else if (p.node === parent && p.offset > index) TreePoint(parent, p.offset - 1)
            else p
        }
    }

    override fun childrenChanged(parent: KiteNode, added: List<KiteNode>, removed: List<KiteNode>, previous: KiteNode?, next: KiteNode?) {
        if (ranges.isEmpty() || added.isEmpty() || next == null) return
        val index = next.index - added.size
        move { p -> if (p.node === parent && p.offset > index) TreePoint(parent, p.offset + added.size) else p }
    }

    override fun textChanged(node: KiteCharacterData, old: String, offset: Int, removed: Int, added: Int): Unit = move { p ->
        when {
            p.node !== node || p.offset <= offset -> p
            p.offset <= offset + removed -> TreePoint(node, offset)
            else -> TreePoint(node, p.offset + added - removed)
        }
    }

    override fun textSplit(node: KiteText, rest: KiteText, offset: Int) {
        val parent = node.parent
        val index = if (parent == null) -1 else node.index
        move { p ->
            if (p.node === node && p.offset > offset) TreePoint(rest, p.offset - offset)
            else if (parent != null && p.node === parent && p.offset == index + 1) TreePoint(parent, p.offset + 1)
            else p
        }
    }

    override fun textsJoining(into: KiteText, from: KiteText, offset: Int) {
        val index = if (from.parent == null) -1 else from.index
        move { p ->
            if (p.node === from) TreePoint(into, offset + p.offset)
            else if (p.node === from.parent && p.offset == index) TreePoint(into, offset)
            else p
        }
    }
}

/** A stretch of the page between two points. */
@InternalKiteWebApi
public class KiteRange internal constructor(private val set: RangeSet, at: TreePoint) {
    public var start: TreePoint = at
        private set
    public var end: TreePoint = at
        private set

    public val isCollapsed: Boolean get() = start == end

    internal fun setRaw(start: TreePoint, end: TreePoint) {
        this.start = start
        this.end = end
    }

    private fun check(node: KiteNode, offset: Int) {
        if (node is KiteDoctype) throw KiteDomException("InvalidNodeTypeError", "The node provided is of type 'doctype'.")
        if (offset < 0 || offset > lengthOf(node)) throw KiteDomException("IndexSizeError", "The offset $offset is larger than the node's length (${lengthOf(node)}).")
    }

    public fun setStart(node: KiteNode, offset: Int) {
        check(node, offset)
        val point = TreePoint(node, offset)
        if (node.root !== end.node.root || point > end) end = point
        start = point
    }

    public fun setEnd(node: KiteNode, offset: Int) {
        check(node, offset)
        val point = TreePoint(node, offset)
        if (node.root !== start.node.root || point < start) start = point
        end = point
    }

    public fun selectNode(node: KiteNode) {
        val parent = node.parent ?: throw KiteDomException("InvalidNodeTypeError", "The node has no parent.")
        val index = node.index
        setStart(parent, index)
        setEnd(parent, index + 1)
    }

    public fun selectNodeContents(node: KiteNode) {
        check(node, 0)
        start = TreePoint(node, 0)
        end = TreePoint(node, lengthOf(node))
    }

    public fun collapse(toStart: Boolean) { if (toStart) end = start else start = end }
    public fun detach(): Unit = set.drop(this)

    /** The deepest node that holds both ends. */
    public val commonAncestor: KiteNode
        get() {
            var node = start.node
            while (!node.contains(end.node)) node = node.parent!!
            return node
        }

    /** The text of the range, as `toString()` of the DOM standard gives it. */
    public val text: String
        get() {
            val first = start.node
            val last = end.node
            if (first === last && first is KiteText) return first.data.substring(start.offset, end.offset)
            val out = StringBuilder()
            if (first is KiteText) out.append(first.data, start.offset, first.data.length)
            var node: KiteNode? = first.next()
            while (node != null) {
                if (node is KiteText && node !== last && TreePoint(node, 0) >= start) {
                    if (TreePoint(node, node.data.length) > end) break
                    out.append(node.data)
                }
                node = node.next()
            }
            if (last is KiteText) out.append(last.data, 0, end.offset)
            return out.toString()
        }

    private fun isInside(node: KiteNode) = TreePoint(node, 0) > start && TreePoint(node, lengthOf(node)) < end

    /** Takes what the range holds out of the page. */
    public fun deleteContents() {
        if (isCollapsed) return
        val first = start
        val last = end
        if (first.node === last.node && first.node is KiteCharacterData) {
            first.node.replaceData(first.offset, last.offset - first.offset, "")
            return
        }
        val inside = topInside()
        val after = pointAfterRemoval()
        if (first.node is KiteCharacterData) first.node.replaceData(first.offset, first.node.data.length - first.offset, "")
        for (node in inside) node.remove()
        if (last.node is KiteCharacterData) last.node.replaceData(0, last.offset, "")
        start = after
        end = after
    }

    /** The nodes that are whole in the range and whose parents are not. */
    private fun topInside(): List<KiteNode> {
        val out = ArrayList<KiteNode>()
        val top = commonAncestor
        var node = top.next(top)
        while (node != null && TreePoint(node, 0) < end) {
            node = if (isInside(node)) { out.add(node); node.nextSkippingChildren(top) } else node.next(top)
        }
        return out
    }

    private fun pointAfterRemoval(): TreePoint {
        if (start.node.contains(end.node)) return start
        var reference = start.node
        while (reference.parent != null && !reference.parent!!.contains(end.node)) reference = reference.parent!!
        return TreePoint(reference.parent!!, reference.index + 1)
    }

    /** Moves what the range holds into a fragment, or copies it when [copy] is true. */
    public fun extractContents(copy: Boolean = false): KiteFragment {
        val document = start.node.ownerDocument
        val out = document.createFragment()
        if (isCollapsed) return out
        val from = start
        val to = end
        val after = pointAfterRemoval()
        // Each frame copies one element that the range holds only in part.
        class Frame(val start: TreePoint, val end: TreePoint, val into: KiteNode)

        val frames = arrayListOf(Frame(from, to, out))
        while (frames.isNotEmpty()) {
            val f = frames.removeLast()
            val a = f.start.node
            val b = f.end.node
            if (a === b && a is KiteCharacterData) {
                val part = a.shallowCopy(document) as KiteCharacterData
                part.data = a.data.substring(f.start.offset, f.end.offset)
                f.into.appendChild(part)
                if (!copy) a.replaceData(f.start.offset, f.end.offset - f.start.offset, "")
                continue
            }
            var common = a
            while (!common.contains(b)) common = common.parent!!
            fun childOf(node: KiteNode): KiteNode? { var n = node; while (n !== common) { if (n.parent === common) return n; n = n.parent ?: return null }; return null }
            val firstPartial = if (a.contains(b)) null else childOf(a)
            val lastPartial = if (b.contains(a)) null else childOf(b)
            val children = common.children.toList()
            val firstWhole = if (firstPartial != null) children.indexOf(firstPartial) + 1 else f.start.offset
            val endWhole = if (lastPartial != null) children.indexOf(lastPartial) else f.end.offset
            if (firstPartial != null) {
                val piece = firstPartial.shallowCopy(document)
                f.into.appendChild(piece)
                if (firstPartial is KiteCharacterData) {
                    (piece as KiteCharacterData).data = firstPartial.data.substring(f.start.offset)
                    if (!copy) firstPartial.replaceData(f.start.offset, firstPartial.data.length - f.start.offset, "")
                } else frames.add(Frame(f.start, TreePoint(firstPartial, lengthOf(firstPartial)), piece))
            }
            for (i in firstWhole until endWhole) f.into.appendChild(if (copy) children[i].cloneNode(deep = true) else children[i])
            if (lastPartial != null) {
                val piece = lastPartial.shallowCopy(document)
                f.into.appendChild(piece)
                if (lastPartial is KiteCharacterData) {
                    (piece as KiteCharacterData).data = lastPartial.data.substring(0, f.end.offset)
                    if (!copy) lastPartial.replaceData(0, f.end.offset, "")
                } else frames.add(Frame(TreePoint(lastPartial, 0), f.end, piece))
            }
        }
        if (!copy) { start = after; end = after }
        return out
    }

    /** Puts [node] at the start of the range. */
    public fun insertNode(node: KiteNode) {
        val at = start
        if (at.node is KiteComment || at.node is KiteProcessingInstruction || at.node is KiteText && at.node.parent == null || at.node === node) {
            throw KiteDomException("HierarchyRequestError", "The range cannot take a node here.")
        }
        var reference: KiteNode? = if (at.node is KiteText) at.node else at.node.children.drop(at.offset).firstOrNull()
        val parent = if (reference == null) at.node else reference.parent!!
        TreeRules.checkInsert(node, parent, reference, null)
        if (at.node is KiteText) reference = at.node.splitText(at.offset)
        if (node === reference) reference = reference.nextSibling
        node.remove()
        var offset = reference?.index ?: lengthOf(parent)
        offset += if (node is KiteFragment) lengthOf(node) else 1
        val collapsed = isCollapsed
        parent.insertBefore(node, reference)
        if (collapsed) end = TreePoint(parent, offset)
    }

    /** Puts what the range holds into [parent], and [parent] in its place. */
    public fun surroundContents(parent: KiteNode) {
        fun outer(n: KiteNode) = if (n is KiteText) n.parent else n
        if (outer(start.node) !== outer(end.node)) throw KiteDomException("InvalidStateError", "The Range has partially selected a non-Text node.")
        if (parent is KiteDocument || parent is KiteDoctype || parent is KiteFragment) throw KiteDomException("InvalidNodeTypeError", "The node provided cannot surround anything.")
        val fragment = extractContents()
        parent.replaceAll(null)
        insertNode(parent)
        parent.appendChild(fragment)
        selectNode(parent)
    }

    internal companion object {
        fun lengthOf(node: KiteNode): Int = when (node) {
            is KiteDoctype -> 0
            is KiteCharacterData -> node.data.length
            else -> { var n = 0; var c = node.firstChild; while (c != null) { n++; c = c.nextSibling }; n }
        }
    }
}
