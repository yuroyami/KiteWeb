@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.lowercaseAscii
import io.github.yuroyami.kiteweb.layout.*
import io.github.yuroyami.kiteweb.script.*

/** One font of the page for scripts: from a rule `@font-face` or from `new FontFace()`. */
internal class PageFont(val number: Int, val descriptors: HashMap<String, String>, val rule: DescriptorRule?) {
    var status = "unloaded"
    var bytes: ByteArray? = null
    var web: WebFont? = null
    var isInSet = rule != null
    var error: String? = null
}

/** The fonts of one document: finds the rules, loads the files when a text needs them, and keeps what scripts add. */
internal class Fonts(private val window: Window, private val styles: Styles) {
    private val page get() = window.page
    val book = FontBook(page.options.fonts).also { it.textScale = page.textScale }
    private var rules: List<DescriptorRule> = emptyList()
    private var ofRules: List<PageFont> = emptyList()
    val made = HashMap<Int, PageFont>()
    private var last = 0
    private var isStale = false
    private var loading = 0

    /** All fonts in the set of the document, those of rules first. */
    fun all(): List<PageFont> { styles.ready().update(); update(); return ofRules + made.values.filter { it.isInSet }.sortedBy { it.number } }

    /** Reads the rules again after a change of the style sheets. */
    fun update() {
        val now = styles.tree.fontFaces()
        if (now.size == rules.size && now.indices.all { now[it] === rules[it] } && !isStale) return
        isStale = false
        val old = ofRules.associateBy { it.rule }
        rules = now.toList()
        ofRules = now.map { r -> old[r] ?: PageFont(++last, HashMap<String, String>().also { m -> for (k in r.descriptors.keys) r.descriptor(k)?.let { m[k] = it } }, r).also { made[it.number] = it } }
        for (f in old.values) if (f !in ofRules) { made.remove(f.number); f.isInSet = false }
        install()
    }
    private fun install() { book.setWebFonts((ofRules + made.values.filter { it.isInSet && it.rule == null }.sortedBy { it.number }).mapNotNull { f -> f.web ?: webOf(f)?.also { f.web = it } }) }

    private fun webOf(f: PageFont): WebFont? {
        val d = f.descriptors
        val family = d["font-family"]?.trim()?.let { t -> if (t.startsWith('"') || t.startsWith('\'')) unquoted(t) else t } ?: return null
        val weights = (d["font-weight"] ?: "400").trim().split(' ').filter { it.isNotEmpty() }.map { when (it) { "normal", "auto" -> 400; "bold" -> 700; else -> it.toDoubleOrNull()?.toInt() ?: 400 } }
        val slant = (d["font-style"] ?: "normal").trim().let { if (it.startsWith("italic")) 1 else if (it.startsWith("oblique")) 2 else 0 }
        val widths = (d["font-stretch"] ?: d["font-width"] ?: "100%").trim().split(' ').filter { it.isNotEmpty() }.map { WIDTHS[it] ?: it.removeSuffix("%").toDoubleOrNull() ?: 100.0 }
        val w = WebFont(family, weights.min()..weights.max(), slant, widths.min()..widths.max(), d["unicode-range"]?.let { ranges(it) }, { load(f) })
        w.hidesText = d["font-display"]?.trim().let { it != "swap" && it != "fallback" && it != "optional" }
        return w
    }
    private fun percent(t: String?): Double? = t?.trim()?.takeIf { it.endsWith("%") }?.removeSuffix("%")?.toDoubleOrNull()?.let { it / 100 }
    private fun ranges(t: String): List<IntRange>? = t.split(',').mapNotNull { r ->
        val x = r.trim().uppercase().removePrefix("U+")
        val a = x.substringBefore('-'); val b = x.substringAfter('-', a).removePrefix("U+")
        val from = a.replace('?', '0').toIntOrNull(16) ?: return@mapNotNull null
        from..(b.replace('?', 'F').toIntOrNull(16) ?: return@mapNotNull null)
    }.ifEmpty { null }

    /** Loads a font: the first entry of `src` that works. */
    fun load(f: PageFont) {
        if (f.status != "unloaded") return
        f.status = "loading"
        if (loading++ == 0 && f.isInSet) page.loop.post { window.call("fontsLoading") }
        f.bytes?.let { b -> page.loop.post { done(f, b) }; return }
        next(f, entries(f), 0)
    }
    private class Entry(val url: String?, val local: String?)
    private fun entries(f: PageFont): List<Entry> {
        val src = f.descriptors["src"] ?: return emptyList()
        val base = f.rule?.let { r -> r.sheet?.href } ?: page.baseOf(window.document)
        val out = ArrayList<Entry>()
        for (part in splitCommas(src)) {
            val t = part.trim()
            if (t.startsWith("local(")) { out.add(Entry(null, t.removePrefix("local(").substringBeforeLast(')').trim().trim('"', '\''))); continue }
            val format = Regex("format\\(\\s*[\"']?([\\w-]+)").find(t)?.groupValues?.get(1)?.lowercaseAscii()
            if (format != null && format !in FORMATS) continue
            val url = urlOf(t) ?: continue
            out.add(Entry(KiteUrl.parse(url, base)?.href() ?: continue, null))
        }
        return out
    }
    private fun next(f: PageFont, list: List<Entry>, i: Int) {
        val x = list.getOrNull(i) ?: return failed(f)
        if (x.local != null) { val face = page.options.fonts.local(x.local); if (face != null) page.loop.post { finish(f, face) } else next(f, list, i + 1); return }
        if (!window.policy.allows("font-src", x.url!!)) return next(f, list, i + 1)
        page.loads.whole(window, x.url, "font", blocks = true, mode = "cors", credentials = "same-origin") { a ->
            if (!a.ok || !done(f, a.body, i + 1 >= list.size)) { if (f.status == "loading") next(f, list, i + 1) }
        }
    }
    private fun done(f: PageFont, bytes: ByteArray, isLast: Boolean = true): Boolean {
        val font = FontFace.parse(bytes)
        if (font == null) { if (isLast) failed(f); return false }
        page.account.charge(bytes.size.toLong())
        val w = f.web ?: webOf(f)?.also { f.web = it }
        val d = f.descriptors
        finish(f, FontFace(font, w?.weights ?: 400..400, w?.slant ?: 0, w?.stretch ?: 100.0..100.0, w?.ranges, w?.family.orEmpty(), percent(d["ascent-override"]), percent(d["descent-override"]), percent(d["line-gap-override"]), percent(d["size-adjust"]) ?: 1.0))
        return true
    }
    private fun finish(f: PageFont, face: FontFace) {
        f.status = "loaded"; f.web?.face = face
        if (f.isInSet) { book.changed(); page.loop.wantFrame() }
        settled(f)
    }
    private fun failed(f: PageFont) { f.status = "error"; f.error = if (f.bytes != null) "SyntaxError" else "NetworkError"; f.web?.hasFailed = true; if (f.isInSet) { book.changed(); page.loop.wantFrame() }; settled(f) }
    private fun settled(f: PageFont) { loading--; page.loop.post { window.call("fontSettled", f.number, f.status, loading) } }

    private var isTold = false
    fun tellReady() { if (!isTold && loading == 0 && window.readyState != "loading") { isTold = true; window.call("fontsReady") } }

    fun make(descriptors: HashMap<String, String>, bytes: ByteArray?): PageFont { val f = PageFont(++last, descriptors, null); f.bytes = bytes; made[f.number] = f; return f }
    fun put(f: PageFont, isIn: Boolean) { if (f.rule != null || f.isInSet == isIn) return; f.isInSet = isIn; isStale = true; install(); page.loop.wantFrame() }
    fun changed(f: PageFont) { f.web = webOf(f)?.also { it.face = f.web?.face }; install() }

    /** The fonts that a text in the font [shorthand] asks for, or null when it is no font. */
    fun matching(shorthand: String, text: String): List<PageFont>? {
        val block = DeclarationBlock.parse("font: $shorthand")
        val family = block.getValue("font-family")
        if (family.isEmpty() || shorthand.trim().lowercaseAscii() in WIDE) return null
        val names = splitCommas(family).map { it.trim().let { t -> if (t.startsWith('"')) unquoted(t) else t }.lowercaseAscii() }
        return all().filter { f -> val w = f.web ?: webOf(f) ?: return@filter false; f.web = w; w.family.lowercaseAscii() in names && (w.ranges == null || text.any { c -> w.ranges!!.any { c.code in it } }) }
    }

    companion object {
        private val WIDTHS = mapOf("ultra-condensed" to 50.0, "extra-condensed" to 62.5, "condensed" to 75.0, "semi-condensed" to 87.5, "normal" to 100.0, "semi-expanded" to 112.5, "expanded" to 125.0, "extra-expanded" to 150.0, "ultra-expanded" to 200.0)
        private val FORMATS = setOf("woff", "woff2", "truetype", "opentype", "collection", "truetype-variations", "opentype-variations", "woff-variations", "woff2-variations")
        private val WIDE = setOf("inherit", "initial", "unset", "revert", "revert-layer")
    }
}

internal fun Behaviours.fonts() {
    // A value of a descriptor of `@font-face` in its usual form, or null when it is wrong.
    on<Internals>("KiteInternals.cssFont") { _, c -> val v = c.text(1); if (v.any { it == ';' || it == '{' || it == '}' }) null else (StyleSheet.parse("@font-face{${c.text(0)}:$v}").rules.firstOrNull() as? DescriptorRule)?.descriptor(c.text(0)) }
    fun font(w: Window, c: CallFrame, i: Int = 0) = w.geometry.fonts.made[c.int(i)]
    // The state of the set: the numbers of the fonts.
    on<Internals>("KiteInternals.fonts") { _, _ -> geometry.fonts.all().map { it.number } }
    on<Internals>("KiteInternals.fontMake") { _, c -> val d = c.text(0).split('\u0000'); geometry.fonts.make(HashMap<String, String>().also { m -> for (i in 0 until d.size - 1 step 2) m[d[i]] = d[i + 1] }, c.bytes(1)).number }
    on<Internals>("KiteInternals.fontPut") { _, c -> font(this, c)?.let { geometry.fonts.put(it, c.flag(1)) }; Undefined }
    on<Internals>("KiteInternals.fontLoad") { _, c -> font(this, c)?.let { geometry.fonts.load(it) }; Undefined }
    on<Internals>("KiteInternals.fontState") { _, c -> font(this, c)?.let { listOf(it.status, it.error, it.rule != null) } ?: listOf("error", "NetworkError", false) }
    on<Internals>("KiteInternals.fontRead") { _, c -> font(this, c)?.descriptors?.get(c.text(1)) }
    on<Internals>("KiteInternals.fontWrite") { _, c -> font(this, c)?.let { it.descriptors[c.text(1)] = c.text(2); geometry.fonts.changed(it) }; Undefined }
    on<Internals>("KiteInternals.fontMatch") { _, c -> geometry.fonts.matching(c.text(0), c.text(1))?.map { it.number } }
}

internal fun unquoted(t: String): String = CssTokenizer.tokenize(t).firstOrNull()?.text ?: t
/** The parts of a CSS text between the commas outside of brackets. */
internal fun splitCommas(t: String): List<String> {
    val out = ArrayList<String>(); var from = 0
    for (x in CssTokenizer.tokenize(t)) if (x.type == CssTokenType.COMMA) { out.add(t.substring(from, x.start)); from = x.end }
    out.add(t.substring(from)); return out
}
private fun urlOf(t: String): String? = CssTokenizer.tokenize(t).firstOrNull { it.type == CssTokenType.URL || it.isFunction("url") || it.type == CssTokenType.STRING }?.let { if (it.type == CssTokenType.FUNCTION) it.children.firstOrNull { c -> c.type == CssTokenType.STRING }?.text else it.text }
