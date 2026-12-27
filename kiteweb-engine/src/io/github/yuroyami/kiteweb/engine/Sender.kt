@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.P
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.paint.*
import io.github.yuroyami.kiteweb.protocol.*
import kotlin.math.*

private val ROLLS = setOf("auto", "scroll")

/** Sends what the view shows after each frame in which something changed. */
internal class Sender(private val page: Page) {
    /** Grows when a script scrolls, so that the view goes there too. */
    var scrolls = 0
    private var last: PaintFrame? = null
    /** The last picture, which is another one after each change that can be seen. */
    val shown: Any? get() = last
    private var hasPainted = false
    private var from = 0.0; private var to = 0.0
    private var toldScrolls = -1
    private var size = -1.0 to -1.0

    /** The elements with listeners that can stop the finger or the wheel. */
    val blocking = HashSet<KiteNode>()

    /** Sends everything once more, for a view that has nothing yet. */
    fun again() { last = null; size = -1.0 to -1.0; page.scenes.forget(); page.loop.wantFrame() }

    fun send() {
        val w = page.top ?: return
        if (w.isClosed) return
        if (!page.paints) { page.input.lookAgain(); return }
        page.goTo?.let { g -> val r = w.geometry.ready().scrollRange(null); if (r.bottom / 64.0 >= g.y && r.right / 64.0 >= g.x || w.readyState == "complete") { page.goTo = null; w.geometry.scroll(null, g.x.toDouble(), g.y.toDouble()) } }
        page.input.lookAgain()
        val f = w.painting.frame()
        val l = w.geometry.ready()
        if (f.pageWidth to f.pageHeight != size) { size = f.pageWidth to f.pageHeight; page.host.send(FromPage.ContentSize(f.pageWidth.toFloat(), f.pageHeight.toFloat())) }
        val y = l.scrolled(null).second; val h = max(f.height, 1.0)
        // Where the page can go with a scroll.
        val top = l.scrollRange(null).let { it.y / 64.0 }; val bottom = max(f.pageHeight, f.height)
        val fits = from <= max(top, y - h) + 1 && to >= (if (page.showsWholeHeight) bottom else min(bottom, y + 2 * h)) - 1
        if (f !== last || !fits || toldScrolls != scrolls || f.needsRepaintOnScroll) {
            last = f; toldScrolls = scrolls
            from = max(top, y - 2 * h); to = if (page.showsWholeHeight) bottom else min(bottom, y + 3 * h)
            if (!hasPainted && w.document.body?.firstChild != null) { hasPainted = true; w.call("painted", page.now()) }
            page.host.send(FromPage.Paint(page.scenes.frame(f, scrolls, from, to) { space -> regions(w, f, space) }))
        }
        page.editor.tell()
    }

    /** What fingers cannot do on [e], in the bits of [SceneRegion]. [known] remembers the elements around it. */
    fun fingers(w: Window, e: KiteElement, known: HashMap<KiteElement, Int> = HashMap()): Int {
        known[e]?.let { return it }
        val tree = w.styles.tree
        // From the outside in, without a call for each level.
        val path = ArrayList<KiteElement>(); var x: KiteElement? = e
        while (x != null && x !in known) { path.add(x); x = tree.flatParent(x) }
        var n = x?.let { known.getValue(it) } ?: if (w.document in blocking) 1 else 0
        for (p in path.asReversed()) {
            val s = tree.shown(p)
            // What is around a box that scrolls says nothing about scrolling in it.
            if (s != null && (s.word(P.OVERFLOW_X) in ROLLS || s.word(P.OVERFLOW_Y) in ROLLS)) n = n and (2 or 4 or 16 or 32 or 64 or 128).inv()
            // Lines and rows of tables have no say.
            val a = if (s == null || s.word(P.DISPLAY).let { it == "inline" && !w.geometry.isReplaced(p) || it.startsWith("table-row") || it.startsWith("table-column") }) "auto" else s.word(P.TOUCH_ACTION)
            if (a != "auto" && a != "manipulation") {
                if (a == "none") n = n or 14 else {
                    if ("pan-x" !in a) { if ("pan-left" !in a) n = n or 16; if ("pan-right" !in a) n = n or 32 }
                    if ("pan-y" !in a) { if ("pan-up" !in a) n = n or 64; if ("pan-down" !in a) n = n or 128 }
                    if (n and 48 == 48) n = n or 2
                    if (n and 192 == 192) n = n or 4
                    if ("pinch-zoom" !in a) n = n or 8
                }
            }
            // A slider keeps the fingers that go along it.
            if (p.isHtml("input") && typeOfInput(p) == "range") n = n or if (s?.word(P.WRITING_MODE)?.startsWith("horizontal") != false) 2 else 4
            if (p in blocking) n = n or 1
            known[p] = n
        }
        return n
    }

    /** Where fingers can do something else than scroll. */
    private fun regions(w: Window, f: PaintFrame, space: (SpaceNode?) -> Int): List<SceneRegion> {
        val known = HashMap<KiteElement, Int>()
        fun flags(e: KiteElement) = fingers(w, e, known)
        val out = ArrayList<SceneRegion>()
        for (h in f.hits) {
            // A box that scrolls is known to the view even when nothing is drawn in it.
            val at = space(h.space)
            val e = h.node as? KiteElement ?: h.node.parent as? KiteElement ?: continue
            // A window in the page decides for itself, so the script is asked.
            val n = flags(e) or (if (e.isHtml("iframe") && w.children.any { it.frame === e && it.document.let { d -> blocking.any { b -> b.ownerDocument === d } } }) 1 else 0)
            if (n != 0) out.add(SceneRegion(at, SceneShape.Box(h.figure.left.toFloat(), h.figure.top.toFloat(), h.figure.right.toFloat(), h.figure.bottom.toFloat()), n))
            if (out.size > 5000) break
        }
        return out
    }
}
