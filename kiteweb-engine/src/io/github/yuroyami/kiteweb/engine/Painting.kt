@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.kitecanvas.pixels.AlphaKind
import io.github.yuroyami.kitecanvas.pixels.PixelBuffer
import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.layout.PageLayout
import io.github.yuroyami.kiteweb.paint.*
import io.github.yuroyami.kiteweb.script.*
import io.github.yuroyami.kiteweb.paint.Picture as Drawn

/** Draws one document and finds what stands under a place of it. */
internal class Painting(private val window: Window) : PaintSource {
    private val page get() = window.page
    private var frame: PaintFrame? = null
    private var version = -1L
    private var hits: HitTest? = null

    /** Something changed that the layout does not see, such as a checked box. */
    fun forget() { frame = null; hits = null }

    fun frame(): PaintFrame {
        val l = window.geometry.ready()
        val now = stamp(l)
        frame?.let { if (now == version) return it }
        val f = Painter(l, this, page.viewport.density.toDouble()).paint()
        // Drawing can ask for pictures, which come later.
        frame = f; version = now; hits = null
        return f
    }
    private fun stamp(l: PageLayout): Long { var n = l.version.toLong() * 31 + page.images.arrivals + page.drawings; n = n * 31 + window.document.version; for (w in window.children) if (!w.isClosed) n = n * 31 + w.painting.stampNow(); return n }
    private fun stampNow() = stamp(window.geometry.ready())

    fun hitTest(): HitTest { val f = frame(); return hits ?: HitTest(f, Spaces { s -> placeOf(s) }).also { hits = it } }
    /** Scrolling alone changes where things are, but not the frame. */
    fun moved() { hits = null; var w = window.parent; while (w != null) { w.painting.hits = null; w = w.parent } }
    private fun placeOf(s: SpaceNode.Scroll): Pair<Double, Double> = window.geometry.layout.scrolled(s.element)
    /** Whether letters are under a point of the window. */
    fun isOverText(x: Double, y: Double): Boolean { var is_ = false; hitTest().at(x, y) { h -> is_ = h.node is KiteText; true }; return is_ }

    /** The element in front at a place, among those that a person can reach. */
    fun element(x: Double, y: Double): KiteElement? { var e: KiteElement? = null; hitTest().at(x, y) { h -> e = (h.node as? KiteElement ?: h.node.parent as? KiteElement)?.let { areaOf(it, x, y) }?.takeIf { !window.layers.isInert(it) }; e != null }; return e }

    /** The part of the image map that [e] shows at a place of the window, or [e]. */
    private fun areaOf(e: KiteElement, x: Double, y: Double): KiteElement {
        if (!e.isHtml("img") && !e.isHtml("object")) return e
        val name = e.attribute("usemap")?.substringAfter('#', "")?.ifEmpty { null } ?: return e
        val map = e.root.descendants.firstOrNull { it is KiteElement && it.isHtml("map") && (it.attribute("name") == name || it.attribute("id") == name) } ?: return e
        val l = window.geometry.ready(); val (px, py) = l.inside(e, x, y, content = true) ?: return e
        val size = l.contentBox(e) ?: return e
        for (a in map.descendants) if (a is KiteElement && a.isHtml("area") && AreaShape.of(a, size.width, size.height)?.has(px, py) == true) return a
        return e
    }

    /** The elements at a place of the window, from the front to the back, as `elementsFromPoint` gives them for [scope]. */
    fun at(x: Double, y: Double, scope: KiteNode, all: Boolean): List<KiteElement> {
        val size = window.size
        if (!(x >= 0 && y >= 0 && x <= size.first && y <= size.second)) return emptyList()
        val out = LinkedHashSet<KiteElement>()
        hitTest().at(x, y) { h ->
            val e = (h.node as? KiteElement ?: window.styles.tree.flatParent(h.node))?.let { areaOf(it, x, y) }
            if (e != null && !window.layers.isInert(e)) retarget(e, scope)?.let { out.add(it) }
            !all && out.isNotEmpty()
        }
        window.document.documentElement?.let { if (scope is KiteDocument && (all || out.isEmpty()) && !window.layers.isInert(it)) out.add(it) }
        return out.toList()
    }
    /** The element that stands for [e] in the tree of [scope]. */
    private fun retarget(e: KiteElement, scope: KiteNode): KiteElement? {
        var x = e
        while (true) { val r = x.root; if (r === scope) return x; if (r is KiteShadowRoot) { x = r.host; continue }; return null }
    }

    // ---- What the painter asks ----

    override fun picture(e: KiteElement): Drawn? {
        if (e.isHtml("video")) return page.medias.posterOf(e)?.let { drawn(it, 1.0) }
        if (e.isHtml("canvas")) return e.moreOrNull?.canvas?.drawn()
        if (e.isSvg) {
            val h = e.attribute("href") ?: e.getAttributeNS("http://www.w3.org/1999/xlink", "href") ?: return null
            return page.images.load(window, page.resolve(e.ownerDocument, h) ?: return null)?.let { drawn(it, 1.0) }
        }
        return page.images.of(e)?.let { drawn(it, page.images.densityOf(e)) }
    }
    override fun picture(value: CssValue): Drawn? {
        if (value is UrlValue) { if (value.text.startsWith("#")) return null; return page.images.load(window, value.href(window))?.let { drawn(it, 1.0) } }
        val f = value as? FunctionValue ?: return null
        if (f.name == "image-set" || f.name == "-webkit-image-set") {
            // The first picture that is dense enough, or the densest.
            class Option(val v: CssValue, val density: Double)
            val list = f.arguments.mapNotNull { a ->
                val i = a.spaceItems; val type = i.firstNotNullOfOrNull { (it as? FunctionValue)?.takeIf { t -> t.name == "type" } }
                if (type != null && (type.argument as? StringValue)?.text.let { it == null || !it.startsWith("image/") }) return@mapNotNull null
                val v = i[0].let { if (it is StringValue) UrlValue(it.text) else it }
                Option(v, i.firstNotNullOfOrNull { (it as? Dimension)?.takeIf { d -> d.value > 0 }?.value } ?: 1.0)
            }.sortedBy { it.density }
            val o = list.firstOrNull { it.density >= page.viewport.density } ?: list.lastOrNull() ?: return null
            if (o.v is UrlValue) return page.images.load(window, o.v.href(window))?.let { drawn(it, o.density) }
        }
        return null
    }
    override fun isBroken(e: KiteElement): Boolean = page.images.of(e)?.hasFailed == true

    private fun drawn(p: Picture, density: Double): Drawn? {
        if (!p.isReady || p.isEmpty) return null
        return p.drawn.getOrPut(density) {
            val d = p.svg
            if (d != null) {
                val tree = StyleTree(d, window.styles.tree.environment)
                tree.pageUrl = p.url
                tree.setSheets(d, d.descendants.filter { it is KiteElement && it.isSvg && it.localName == "style" }.map { StyleSheet.parse(it.textContent.orEmpty(), p.url) }.toList())
                tree.update()
                val s = page.images.natural(p, density)
                val inner = object : PaintSource {
                    // A picture can show only what it carries in itself.
                    override fun picture(e: KiteElement): Drawn? { val h = e.attribute("href") ?: e.getAttributeNS("http://www.w3.org/1999/xlink", "href") ?: return null; return if (h.startsWith("data:")) page.images.load(window, h)?.let { drawn(it, 1.0) } else null }
                }
                FreePicture(s?.width ?: 0.0, s?.height ?: 0.0, s?.ratio) { w, h -> drawSvg(tree, window.geometry.fonts.book, w, h, page.viewport.density.toDouble(), inner) }
            } else {
                val i = p.info ?: return null
                val s = page.images.natural(p, density) ?: return null
                BitmapPicture(p, i.displayWidth, i.displayHeight, s.width!!, s.height!!) { w, h -> page.images.pixels(p, w, h) }
            }
        }
    }

    override val isFramed: Boolean get() = page.isFramed && window === page.top
    override fun isSlot(e: KiteElement): Boolean = page.slots.isFilled(e)
    override fun frame(e: KiteElement, width: Double, height: Double): PaintFrame? = window.children.firstOrNull { it.frame === e && !it.isClosed }?.painting?.frame()
    override fun selection(node: KiteText): IntRange? {
        val r = window.selection.shown ?: return null
        return if (r.isCollapsed) null else page.editor.part(node, r)
    }
    override fun selection(control: KiteElement): IntRange? {
        if (window.focused !== control || Input.field(control) == null || valueOf(control).isEmpty()) return null
        val s = control.moreOrNull ?: return null
        return if (s.selectionEnd > s.selectionStart) s.selectionStart..s.selectionEnd else null
    }
    override fun isChecked(e: KiteElement): Boolean = io.github.yuroyami.kiteweb.engine.isChecked(e)
    override fun isSelected(e: KiteElement): Boolean = io.github.yuroyami.kiteweb.engine.isSelected(e)
    override fun isIndeterminate(e: KiteElement): Boolean = e.moreOrNull?.indeterminate == true
    override fun progress(e: KiteElement): Double {
        fun n(a: String) = e.attribute(a)?.trim()?.toDoubleOrNull()
        return when (e.localName) {
            "progress" -> n("value")?.let { (it / (n("max")?.takeIf { m -> m > 0 } ?: 1.0)).coerceIn(0.0, 1.0) } ?: -1.0
            "meter" -> { val lo = n("min") ?: 0.0; val hi = maxOf(lo, n("max") ?: 1.0); if (hi > lo) (((n("value") ?: 0.0).coerceIn(lo, hi)) - lo) / (hi - lo) else 0.0 }
            else -> { val lo = n("min") ?: 0.0; val hi = n("max") ?: 100.0; val v = valueOf(e).toDoubleOrNull() ?: ((lo + hi) / 2); if (hi > lo) ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0) else 0.0 }
        }
    }
}

/** The pixels of pictures that were drawn lately. */
internal class PixelCache(private val limit: Long = 64L shl 20) {
    private val all = LinkedHashMap<Picture, PixelBuffer>()
    private var size = 0L
    fun get(p: Picture, width: Int, height: Int): PixelBuffer? {
        val i = p.info ?: return null; val bytes = p.bytes ?: return null
        val known = all.remove(p)
        if (known != null) { if (known.width >= minOf(width, i.displayWidth) && known.height >= minOf(height, i.displayHeight)) { all[p] = known; return known }; size -= known.width * known.height * 4L }
        val b = try {
            // Much smaller than the file: the decoder can leave out most of the work.
            if (width * 2 <= i.displayWidth && height * 2 <= i.displayHeight) ImageKodec.decodeDownscaledTo(bytes, minOf(width * 2, i.displayWidth), minOf(height * 2, i.displayHeight), applyOrientation = true) else ImageKodec.decode(bytes, applyOrientation = true)
        } catch (e: Exception) { return null }
        val a = b.argb
        for (k in a.indices) { val v = a[k]; val q = v ushr 24; if (q != 255) a[k] = if (q == 0) 0 else q shl 24 or (((v shr 16 and 255) * q + 127) / 255 shl 16) or (((v shr 8 and 255) * q + 127) / 255 shl 8) or ((v and 255) * q + 127) / 255 }
        val out = PixelBuffer.ofInts(a, b.width, b.height, AlphaKind.Premultiplied)
        all[p] = out; size += a.size * 4L
        while (size > limit && all.size > 1) { val first = all.entries.first(); all.remove(first.key); size -= first.value.width * first.value.height * 4L }
        return out
    }
}

internal fun Behaviours.painting() {
    fun windowOf(n: KiteNode, page: Page) = page.windows.firstOrNull { it.document === (n as? KiteDocument ?: n.ownerDocument) }
    for (i in listOf("Document", "ShadowRoot")) {
        on<KiteNode>("$i.elementFromPoint") { n, c -> windowOf(n, page)?.painting?.at(c.number(0), c.number(1), n, false)?.firstOrNull() }
        on<KiteNode>("$i.elementsFromPoint") { n, c -> windowOf(n, page)?.painting?.at(c.number(0), c.number(1), n, true) ?: emptyList<KiteElement>() }
    }
}
