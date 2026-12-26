package io.github.yuroyami.kiteweb.dom

/** The stack of open elements. It counts the names in it, so most questions about it need no walk. */
internal class OpenElements : AbstractMutableList<KiteElement>() {
    private val list = ArrayList<KiteElement>()
    private val counts = HashMap<String, Int>()

    override val size: Int get() = list.size
    override fun get(index: Int): KiteElement = list[index]

    override fun add(index: Int, element: KiteElement) {
        list.add(index, element)
        count(element, 1)
    }

    override fun removeAt(index: Int): KiteElement = list.removeAt(index).also { count(it, -1) }

    override fun set(index: Int, element: KiteElement): KiteElement {
        val old = list.set(index, element)
        count(old, -1)
        count(element, 1)
        return old
    }

    private fun count(element: KiteElement, by: Int) {
        if (element.isHtml) counts[element.localName] = (counts[element.localName] ?: 0) + by
    }

    /** Whether an HTML element [name] is open. */
    fun has(name: String): Boolean = (counts[name] ?: 0) > 0
}
