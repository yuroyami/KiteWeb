@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.layout.NaturalSize
import io.github.yuroyami.kiteweb.protocol.*

/** The elements whose places the app fills with composables of its own. Only the page itself has them, no frame in it. */
internal class Slots(private val page: Page) : TreeListener {
    private class Slot(val rule: Int) { var size: NaturalSize? = null }
    private var selectors = emptyList<String>()
    private var all = LinkedHashMap<KiteElement, Slot>()
    private var version = -1
    private var told = "[]"

    fun has(e: KiteElement): Boolean = all.isNotEmpty() && e in all
    fun natural(e: KiteElement): NaturalSize? = all[e]?.let { it.size ?: NaturalSize(0.0, 0.0, null) }

    fun choose(m: ToPage.Elements) {
        selectors = m.selectors; version = -1; page.loop.wantFrame()
        page.top?.document?.let { d -> if (selectors.isNotEmpty() && this !in d.listeners) d.listeners += this }
    }
    // A change that moves nothing can still give a place to the app or take one away.
    override fun childrenChanged(parent: KiteNode, added: List<KiteNode>, removed: List<KiteNode>, previous: KiteNode?, next: KiteNode?) { if (selectors.isNotEmpty()) page.loop.wantFrame() }
    override fun attributeChanged(element: KiteElement, attribute: KiteAttribute, old: String?, new: String?) { if (selectors.isNotEmpty() && old != new) page.loop.wantFrame() }

    /** Looks which elements match now. It comes before the layout, which gives those elements no children. */
    fun look() {
        val w = page.top ?: return
        if (version == w.document.version || selectors.isEmpty() && all.isEmpty()) return
        version = w.document.version
        val new = LinkedHashMap<KiteElement, Slot>()
        for ((i, s) in selectors.withIndex()) {
            if (s.isEmpty()) continue
            val found = try { w.document.querySelectorAll(s) } catch (e: Exception) { page.host.send(FromPage.Console("error", "The app fills the place of '$s', which is no selector.", "", 0)); continue }
            // The outer one of two wins, and so does the first selector.
            for (e in found) if (e !in new && generateSequence(e.parent) { it.parent }.none { it in new }) new[e] = all[e]?.takeIf { it.rule == i } ?: Slot(i)
        }
        if (new == all) return
        val changed = (all.keys + new.keys).filter { (it in all) != (it in new) }
        all = new
        for (e in changed) w.geometry.layout.kindChanged(e)
        val text = all.entries.joinToString(",", "[", "]") { "[${page.scenes.numberOf(it.key)},${it.value.rule}]" }
        if (text != told) { told = text; page.host.send(FromPage.Slots(text)) }
    }

    fun sized(m: ToPage.Slot) {
        val (e, s) = all.entries.firstOrNull { page.scenes.numberOf(it.key) == m.id } ?: return
        s.size = NaturalSize(m.width.toDouble(), m.height.toDouble(), null)
        page.top?.geometry?.layout?.contentChanged(e); page.loop.wantFrame()
    }
}
