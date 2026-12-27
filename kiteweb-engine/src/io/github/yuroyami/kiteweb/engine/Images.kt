@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.imagekodec.ImageInfo
import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.layout.*
import io.github.yuroyami.kiteweb.script.*

/** One picture file: its bytes and what its head says. The painter turns it into pixels when it is seen. */
internal class Picture(val url: String) {
    var isReady = false
    var hasFailed = false
    /** From another site that did not allow scripts to read it. */
    var isForeign = false
    var bytes: ByteArray? = null
    var info: ImageInfo? = null
    /** The text of an SVG file. */
    var svg: KiteDocument? = null
    var size: NaturalSize? = null
    var isEmpty = false
    val waiting = ArrayList<() -> Unit>()
    /** What the painter draws, by density. */
    val drawn = HashMap<Double, io.github.yuroyami.kiteweb.paint.Picture>()
}

/** The pictures of a page: one for each address, and the choice between several files for one element. */
internal class Images(private val page: Page) {
    private val all = HashMap<String, Picture>()
    private val cache = PixelCache()
    fun pixels(p: Picture, width: Int, height: Int) = cache.get(p, width, height)
    /** Grows when a picture arrives. */
    var arrivals = 0L; private set
    private class Choice(var url: String?, var picture: Picture?, var density: Double, var generation: Int)

    private fun choice(e: KiteElement): Choice? = e.moreOrNull?.image as Choice?
    fun of(e: KiteElement): Picture? = choice(e)?.picture
    fun densityOf(e: KiteElement): Double = choice(e)?.density ?: 1.0
    fun currentUrl(e: KiteElement): String = choice(e)?.url.orEmpty()
    fun isComplete(e: KiteElement): Boolean { val c = choice(e) ?: return true; return c.picture == null || c.picture!!.let { it.isReady || it.hasFailed } && !isBusy(e) }
    /** Whether [e] waits for another picture than the one that it shows. */
    fun isWaiting(e: KiteElement) = e.moreOrNull?.let { it.imageIsBusy || it.imageIsQueued } == true
    private fun isBusy(e: KiteElement) = e.moreOrNull?.imageIsBusy == true

    /** The size of the picture on the page, in CSS pixels. */
    fun natural(p: Picture, density: Double): NaturalSize? {
        if (!p.isReady) return null
        val s = p.size ?: return null
        return if (density == 1.0) s else NaturalSize(s.width?.div(density), s.height?.div(density), s.ratio)
    }

    /** The picture at [url], which starts to load when nobody asked for it before. */
    fun load(window: Window, url: String, cors: String? = null, blocks: Boolean = true, guard: Guard? = null, done: (() -> Unit)? = null): Picture? {
        val key = if (cors == null) url else "$cors $url"
        val known = all[key]
        if (known != null) { if (done != null) { if (known.isReady || known.hasFailed) done() else known.waiting.add(done) }; return known }
        val p = Picture(url)
        p.isForeign = cors == null && KiteUrl.parse(url).let { it == null || it.scheme != "data" && KiteOrigin.of(it) != window.origin }
        all[key] = p
        // An element asked its policies already, a style sheet has not.
        if (guard == null && !window.policy.allows("img-src", url)) { p.hasFailed = true; done?.invoke(); return p }
        if (done != null) p.waiting.add(done)
        page.loads.whole(window, url, "image", blocks, if (cors == null) "no-cors" else "cors", if (cors == "use-credentials" || cors == null) "include" else "same-origin", guard = guard) { a ->
            if (a.kind == "opaque" || cors == null && a.url.isNotEmpty() && KiteUrl.parse(a.url).let { it == null || it.scheme != "data" && KiteOrigin.of(it) != window.origin }) p.isForeign = true
            if (a.error != null) p.hasFailed = true else read(p, a.body, a.header("content-type").orEmpty())
            arrivals++
            val list = p.waiting.toList(); p.waiting.clear()
            for (f in list) f()
            for (w in page.windows) w.geometry.layout.pictureArrived()
            page.loop.wantFrame()
        }
        return p
    }

    // ---- What changes in the tree ----

    private fun windowOf(e: KiteElement): Window? = page.windows.firstOrNull { it.document === e.ownerDocument }
    private fun shows(e: KiteElement) = e.isHtml && (e.localName == "img" || e.localName == "input" && e.attribute("type")?.lowercaseAscii() == "image")
    fun concerns(e: KiteElement, name: String) = e.isHtml && when (e.localName) { "img" -> name in NAMES; "input" -> name == "src" || name == "type"; "source" -> name in NAMES || name == "media" || name == "type"; else -> false }

    /** Loads again after the script that runs now, so that several changes count as one. */
    fun changed(e: KiteElement) {
        if (e.localName == "source") { (e.parent as? KiteElement)?.takeIf { it.isHtml("picture") }?.let { sourcesChanged(it) }; return }
        val w = windowOf(e) ?: return
        if (!shows(e)) return
        val m = e.more
        if (m.imageIsQueued) return
        m.imageIsQueued = true
        if (!m.imageHolds) { m.imageHolds = true; w.blockLoad++ }
        m.imageIsBusy = e.attribute("src") != null || e.attribute("srcset") != null
        page.soon { m.imageIsQueued = false; if (!w.isClosed) update(w, e) }
    }
    fun inserted(node: KiteNode) = forEachShadowIncluding(node) { if (it is KiteElement && shows(it) && it.moreOrNull?.image == null && it.moreOrNull?.imageIsQueued != true) { if (it.attributes.isNotEmpty() || (it.parent as? KiteElement)?.isHtml("picture") == true) changed(it) } }
    fun sourcesChanged(picture: KiteElement) { for (c in picture.children) if (c is KiteElement && c.isHtml("img")) changed(c) }
    fun densityChanged() { for (w in page.windows) forEachInclusive(w.document) { if (it is KiteElement && shows(it) && (it.attribute("srcset") != null || (it.parent as? KiteElement)?.isHtml("picture") == true)) changed(it) } }

    private fun read(p: Picture, bytes: ByteArray, type: String) {
        val head = bytes.copyOf(minOf(bytes.size, 512)).decodeToString()
        if (type.startsWith("image/svg") || "<svg" in head && ImageKodec.probeOrNull(bytes) == null) {
            val d = runCatching { KiteDocument.parseXml(bytes.decodeToString()) }.getOrNull()
            val root = d?.documentElement
            if (root == null || !root.isSvg || root.localName != "svg") { p.hasFailed = true; return }
            fun side(n: String): Double? = root.attribute(n)?.trim()?.let { v -> if (v.endsWith("%")) null else v.toDoubleOrNull() ?: page.top?.styles?.tree?.length(v) }
            val w = side("width"); val h = side("height")
            // `picture.svg#name` shows the part that a `view` element names.
            val name = p.url.substringAfter('#', "")
            if (name.isNotEmpty()) (d.descendants.firstOrNull { it is KiteElement && it.isSvg && it.localName == "view" && it.attribute("id") == name } as? KiteElement)?.let { v ->
                for (a in listOf("viewBox", "preserveAspectRatio")) v.attribute(a)?.let { root.setAttribute(a, it) }
            }
            val box = root.attribute("viewBox")?.trim()?.split(Regex("[\\s,]+"))?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 4 && it[2] >= 0 && it[3] >= 0 }
            // A view box without an area hides the picture.
            p.isEmpty = box != null && (box[2] == 0.0 || box[3] == 0.0)
            p.svg = d; p.bytes = bytes
            p.size = NaturalSize(w, h, if (w != null && h != null && w > 0 && h > 0) w / h else box?.takeIf { !p.isEmpty }?.let { it[2] / it[3] })
        } else {
            val info = ImageKodec.probeOrNull(bytes)
            if (info == null || info.width <= 0 || info.height <= 0) { p.hasFailed = true; return }
            p.info = info; p.bytes = bytes
            p.size = NaturalSize(info.displayWidth.toDouble(), info.displayHeight.toDouble())
        }
        page.account.charge(bytes.size.toLong())
        p.isReady = true
    }

    /** Looks at the attributes of [e] again and loads what they name. */
    fun update(window: Window, e: KiteElement) {
        val m = e.more
        val c = (m.image as Choice?) ?: Choice(null, null, 1.0, 0).also { m.image = it }
        val generation = ++c.generation
        val (address, density) = pick(window, e)
        val url = address?.let { page.resolve(e.ownerDocument, it) }
        val hasSource = e.attribute("src") != null || e.attribute("srcset") != null || e.localName != "img" || address != null
        if (address == null || url == null) {
            c.url = address; c.picture = null; m.imageIsBusy = false
            letGo(window, e)
            if (hasSource) page.loop.post { if (c.generation == generation) { c.picture = null; window.fire(e, "error") } }
            window.geometry.layout.kindChanged(e)
            return
        }
        m.imageIsBusy = true
        val cors = e.attribute("crossorigin")?.let { if (it.lowercaseAscii() == "use-credentials") "use-credentials" else "anonymous" }
        val before = c.picture
        var isNow = true
        if (!window.policy.allows("img-src", url, Guard(e))) { m.imageIsBusy = false; letGo(window, e); page.loop.post { window.fire(e, "error") }; return }
        if (!m.imageHolds) { m.imageHolds = true; window.blockLoad++ }
        val p = load(window, url, cors, guard = Guard(e)) {
            val finish = {
                if (c.generation == generation) {
                    if (m.imageHolds) { m.imageHolds = false; window.blockLoad-- }
                    m.imageIsBusy = false
                    window.geometry.layout.kindChanged(e)
                    window.fire(e, if (c.picture?.isReady == true) "load" else "error")
                }
                window.checkLoaded()
            }
            if (isNow) page.loop.post { finish() } else finish()
        }
        isNow = false
        c.url = url; c.picture = p; c.density = density
        if (before !== p) window.geometry.layout.kindChanged(e)
    }

    private fun letGo(window: Window, e: KiteElement) { val m = e.more; if (m.imageHolds) { m.imageHolds = false; page.loop.post { window.blockLoad--; window.checkLoaded() } } }

    /** The address and the density by `srcset`, `sizes` and the `source` elements of a `picture`. */
    private fun pick(window: Window, e: KiteElement): Pair<String?, Double> {
        if (e.localName == "input") return e.attribute("src") to 1.0
        if (e.localName == "object") return e.attribute("data") to 1.0
        val parent = e.parent as? KiteElement
        if (parent != null && parent.isHtml("picture")) for (s in parent.children) {
            if (s === e) break
            if (s !is KiteElement || !s.isHtml("source")) continue
            val set = s.attribute("srcset") ?: continue
            val media = s.attribute("media")
            if (media != null && !MediaList.parse(media).matches(window.styles.tree.environment)) continue
            val type = s.attribute("type")?.substringBefore(';')?.trim()?.lowercaseAscii()
            if (!type.isNullOrEmpty() && type !in TYPES) continue
            best(window, set, s.attribute("sizes") ?: e.attribute("sizes"), null)?.let { return it }
        }
        return best(window, e.attribute("srcset"), e.attribute("sizes"), e.attribute("src")) ?: (null to 1.0)
    }
    private class Candidate(val url: String, val width: Int?, var density: Double)
    private fun best(window: Window, set: String?, sizes: String?, src: String?): Pair<String, Double>? {
        val list = ArrayList<Candidate>()
        if (set != null) list.addAll(parseSet(set))
        if (list.any { it.width != null }) { val w = slotWidth(window, sizes); for (c in list) if (c.width != null) c.density = if (w > 0) c.width / w else Double.MAX_VALUE }
        if (!src.isNullOrEmpty() && list.none { it.density == 1.0 || it.width != null }) list.add(Candidate(src, null, 1.0))
        if (list.isEmpty()) return null
        val want = page.viewport.density.toDouble()
        val sorted = list.sortedBy { it.density }
        val c = sorted.firstOrNull { it.density >= want } ?: sorted.last()
        val same = list.first { it.density == c.density }
        return same.url to same.density
    }
    private fun slotWidth(window: Window, sizes: String?): Double {
        val env = window.styles.tree.environment
        if (sizes != null) for (part in splitCommas(sizes)) {
            val t = part.trim()
            if (t.isEmpty() || t.lowercaseAscii() == "auto") continue
            // The size stands last. Before it is a condition.
            var cut = t.length
            if (t.endsWith(")")) { var depth = 0; for (i in t.indices.reversed()) { if (t[i] == ')') depth++; if (t[i] == '(' && --depth == 0) { cut = i; break } }; while (cut > 0 && (t[cut - 1].isLetterOrDigit() || t[cut - 1] == '-')) cut-- } else cut = t.indexOfLast { it == ' ' || it == '\n' || it == '\t' } + 1
            val media = t.substring(0, cut).trim(); val size = t.substring(cut)
            if (media.isNotEmpty() && !MediaList.parse(media).matches(env)) continue
            window.styles.tree.length(size)?.let { if (it >= 0) return it }
        }
        return env.width
    }

    companion object {
        private val NAMES = setOf("src", "srcset", "sizes", "crossorigin")
        private val TYPES = setOf("image/png", "image/apng", "image/jpeg", "image/jpg", "image/gif", "image/webp", "image/avif", "image/bmp", "image/x-icon", "image/vnd.microsoft.icon", "image/svg+xml", "image/jxl", "image/tiff")
        fun nonNegative(t: String): Int? { val s = t.trimStart(' ', '\t', '\n', '\r', '\u000C').removePrefix("+"); val n = s.takeWhile { it in '0'..'9' }; return if (n.isEmpty()) null else n.toIntOrNull() }

        private fun parseSet(t: String): List<Candidate> {
            val out = ArrayList<Candidate>()
            var i = 0
            fun isSpace(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C'
            while (i < t.length) {
                while (i < t.length && (isSpace(t[i]) || t[i] == ',')) i++
                if (i >= t.length) break
                val s = i
                while (i < t.length && !isSpace(t[i])) i++
                var url = t.substring(s, i)
                val words = ArrayList<String>()
                if (url.endsWith(",")) url = url.trimEnd(',') else {
                    var depth = 0; val w = StringBuilder()
                    while (i < t.length) { val c = t[i++]; if (c == '(') depth++; if (c == ')') depth--; if (c == ',' && depth <= 0) break; if (isSpace(c) && depth <= 0) { if (w.isNotEmpty()) words.add(w.toString()); w.clear() } else w.append(c) }
                    if (w.isNotEmpty()) words.add(w.toString())
                }
                var width: Int? = null; var density: Double? = null; var ok = true
                for (w in words) when {
                    w.endsWith("w") -> { val n = w.dropLast(1).toIntOrNull(); if (n == null || n <= 0 || width != null || density != null) ok = false else width = n }
                    w.endsWith("x") -> { val n = w.dropLast(1).toDoubleOrNull(); if (n == null || n < 0 || width != null || density != null) ok = false else density = n }
                    w.endsWith("h") -> Unit
                    else -> ok = false
                }
                if (ok && url.isNotEmpty() && out.none { it.width != null && it.width == width || width == null && it.width == null && it.density == (density ?: 1.0) }) out.add(Candidate(url, width, density ?: 1.0))
            }
            return out
        }
    }
}

internal fun Behaviours.images() {
    val i = "HTMLImageElement"
    fun KiteElement.natural(page: Page) = page.images.of(this)?.let { page.images.natural(it, page.images.densityOf(this)) }
    get<KiteElement>("$i.naturalWidth") { e -> e.natural(page)?.let { s -> s.width ?: s.height?.let { h -> s.ratio?.times(h) } ?: 300.0 }?.toInt() ?: 0 }
    get<KiteElement>("$i.naturalHeight") { e -> e.natural(page)?.let { s -> s.height ?: s.width?.let { w -> s.ratio?.let { r -> w / r } } ?: 150.0 }?.toInt() ?: 0 }
    get<KiteElement>("$i.complete") { e -> page.images.isComplete(e) }
    get<KiteElement>("$i.currentSrc") { e -> page.images.currentUrl(e) }
    for ((k, n) in listOf("width", "height").withIndex()) get<KiteElement>("$i.$n") { e ->
        val g = page.windows.firstOrNull { it.document === e.ownerDocument }?.geometry
        val l = g?.ready()
        if (l != null && l.hasBox(e)) l.contentBox(e)?.let { b -> (if (k == 0) b.width else b.height).let { kotlin.math.round(it).toInt() } } ?: 0
        else e.attribute(n)?.let { Images.nonNegative(it) } ?: e.natural(page)?.let { if (k == 0) it.width else it.height }?.toInt() ?: 0
    }
    get<KiteElement>("$i.x") { e -> page.windows.firstOrNull { it.document === e.ownerDocument }?.geometry?.ready()?.offsetPlace(e)?.first ?: 0 }
    get<KiteElement>("$i.y") { e -> page.windows.firstOrNull { it.document === e.ownerDocument }?.geometry?.ready()?.offsetPlace(e)?.second ?: 0 }
    on<Internals>("KiteInternals.imageState") { _, c -> val e = page.objectAt(c.host(0)) as KiteElement; val p = page.images.of(e); if (page.images.isWaiting(e)) 0 else if (p == null || p.hasFailed) 2 else if (p.isReady) 1 else 0 }
}
