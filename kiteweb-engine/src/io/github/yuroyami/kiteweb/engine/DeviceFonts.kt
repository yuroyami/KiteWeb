package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kitefont.KiteFont
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.layout.*
import kotlin.math.abs

/** A file that can be read in parts. */
internal interface FontFile { fun read(at: Long, size: Int): ByteArray?; fun close() }
internal expect fun openFontFile(path: String): FontFile?
/** The files in the folders of [roots] and below them. */
internal expect fun listFontFiles(roots: List<String>): List<String>
internal expect val fontFolders: List<String>
internal expect class FontLock() { fun <T> use(run: () -> T): T }

/**
 * The fonts of the device. The index reads only the heads of the files, and a font is loaded when a page needs it. The
 * object can be shared by all pages of all engines.
 */
@InternalKiteWebApi
public object DeviceFonts : FontSource {
    private class Entry(val path: String, val index: Int, val families: Set<String>, val names: Set<String>, val family: String, val weight: Int, val slant: Int, val width: Double, val cmap: Pair<Long, Int>) {
        var ranges: List<IntRange>? = null
        var isRead = false; var face: FontFace? = null
    }
    private val lock = FontLock()
    private var index: List<Entry>? = null
    private val all: List<Entry> get() = index ?: listFontFiles(fontFolders).flatMap { read(it) }.sortedWith(compareBy({ rank(it.family) }, { it.path })).also { index = it }

    // ---- The heads of the files ----

    private fun ByteArray.s(i: Int): Int = if (i + 1 < size && i >= 0) (this[i].toInt() and 255 shl 8) or (this[i + 1].toInt() and 255) else 0
    private fun ByteArray.i(i: Int): Int = (s(i) shl 16) or s(i + 2)

    private fun read(path: String): List<Entry> {
        val f = openFontFile(path) ?: return emptyList()
        try {
            val head = f.read(0, 12) ?: return emptyList()
            val starts = if (head.i(0) == 0x74746366) { val n = head.i(8).coerceIn(0, 64); val l = f.read(12, n * 4) ?: return emptyList(); List(n) { l.i(it * 4).toLong() and 0xFFFFFFFFL } } else listOf(0L)
            return starts.mapIndexedNotNull { n, at -> face(f, path, n, at) }
        } finally { f.close() }
    }
    private fun face(f: FontFile, path: String, index: Int, at: Long): Entry? {
        val h = f.read(at, 12) ?: return null
        if (h.i(0) != 0x00010000 && h.i(0) != 0x4F54544F && h.i(0) != 0x74727565) return null
        val count = h.s(4).coerceAtMost(200); val dir = f.read(at + 12, count * 16) ?: return null
        val tables = HashMap<String, Pair<Long, Int>>()
        for (k in 0 until count) tables[CharArray(4) { (dir[k * 16 + it].toInt() and 255).toChar() }.concatToString()] = (dir.i(k * 16 + 8).toLong() and 0xFFFFFFFFL) to dir.i(k * 16 + 12)
        // A font of pictures only, such as most fonts with emoji, has no outlines to draw.
        if ("glyf" !in tables && "CFF " !in tables) return null
        val cmap = tables["cmap"] ?: return null
        val (na, ns) = tables["name"] ?: return null
        val name = f.read(na, ns.coerceIn(0, 1 shl 20)) ?: return null
        val families = LinkedHashSet<String>(); val names = LinkedHashSet<String>(); var family = ""; var typographic = ""
        val storage = name.s(4)
        for (k in 0 until name.s(2)) {
            val r = 6 + k * 12; val platform = name.s(r); val id = name.s(r + 6)
            if (id != 1 && id != 4 && id != 6 && id != 16) continue
            val from = storage + name.s(r + 10); val to = (from + name.s(r + 8)).coerceAtMost(name.size); if (from >= to) continue
            val text = if (platform == 1) CharArray(to - from) { (name[from + it].toInt() and 127).toChar() }.concatToString() else CharArray((to - from) / 2) { name.s(from + it * 2).toChar() }.concatToString()
            val isEnglish = platform == 1 || name.s(r + 4) == 0x409
            when (id) { 1 -> { families.add(text.lowercase()); if (isEnglish || family.isEmpty()) family = text }; 16 -> { families.add(text.lowercase()); if (isEnglish || typographic.isEmpty()) typographic = text }; else -> names.add(text.lowercase()) }
        }
        if (families.isEmpty()) return null
        val os2 = tables["OS/2"]?.let { f.read(it.first, minOf(it.second, 78)) }
        val weight = os2?.s(4)?.let { if (it in 1..9) it * 100 else it }?.coerceIn(1, 1000) ?: 400
        val style = os2?.s(62) ?: 0
        val width = when (os2?.s(6)) { 1 -> 50.0; 2 -> 62.5; 3 -> 75.0; 4 -> 87.5; 6 -> 112.5; 7 -> 125.0; 8 -> 150.0; 9 -> 200.0; else -> 100.0 }
        return Entry(path, index, families, names, typographic.ifEmpty { family }, if (weight == 0) 400 else weight, if (style and 1 != 0) 1 else if (style and 0x200 != 0) 2 else 0, width, cmap)
    }

    private fun load(e: Entry): FontFace? {
        if (e.isRead) return e.face
        e.isRead = true
        val f = openFontFile(e.path) ?: return null
        val parts = ArrayList<ByteArray>(); var at = 0L
        try { while (at < LARGEST) { val p = f.read(at, 1 shl 20) ?: break; parts.add(p); at += p.size; if (p.size < 1 shl 20) break } } finally { f.close() }
        val bytes = ByteArray(at.toInt()); var i = 0; for (p in parts) { p.copyInto(bytes, i); i += p.size }
        e.face = KiteFont.parseOrNull(bytes, e.index)?.let { FontFace(it, e.weight..e.weight, e.slant, e.width..e.width, null, e.names.firstOrNull() ?: e.family) }
        return e.face
    }

    /** The characters of a font, from its table alone. */
    private fun ranges(e: Entry): List<IntRange> = e.ranges ?: run {
        val out = ArrayList<IntRange>()
        val c = openFontFile(e.path)?.let { f -> try { f.read(e.cmap.first, e.cmap.second.coerceIn(0, 8 shl 20)) } finally { f.close() } }
        if (c != null) {
            var best = -1; var score = -1
            for (k in 0 until c.s(2)) { val r = 4 + k * 8; val at = c.i(r + 4); val p = c.s(r); val x = c.s(r + 2); val v = when (c.s(at)) { 12 -> if (p == 3 && x == 10 || p == 0) 3 else 0; 4 -> if (p == 3 && x == 1 || p == 0) 2 else 0; else -> -1 }; if (at in 0 until c.size && v > score && v > 0) { best = at; score = v } }
            if (best >= 0) {
                if (c.s(best) == 12) for (g in 0 until c.i(best + 12).coerceIn(0, 200_000)) { val r = best + 16 + g * 12; val a = c.i(r); val b = c.i(r + 4); if (a in 0..b && b <= 0x10FFFF) out.add(a..b) }
                else { val n = c.s(best + 6) / 2; for (g in 0 until n) { val b = c.s(best + 14 + g * 2); val a = c.s(best + 16 + n * 2 + g * 2); if (a <= b && a != 0xFFFF) out.add(a..b) } }
            }
        }
        out.also { e.ranges = it }
    }
    private fun has(e: Entry, c: Int): Boolean { val l = ranges(e); var lo = 0; var hi = l.size - 1; while (lo <= hi) { val m = (lo + hi) ushr 1; if (c < l[m].first) hi = m - 1 else if (c > l[m].last) lo = m + 1 else return true }; return false }

    // ---- What pages ask for ----

    private val families = HashMap<String, List<FontFace>>()
    private fun find(name: String): List<FontFace> = families.getOrPut(name.lowercase()) {
        val n = name.lowercase()
        // The same face can be in several files.
        fun of(x: String) = all.filter { x in it.families }.distinctBy { listOf(it.weight, it.slant, it.width, it.family) }.mapNotNull { load(it) }
        of(n).ifEmpty { TWINS[n]?.firstNotNullOfOrNull { t -> of(t).takeIf { it.isNotEmpty() } } ?: emptyList() }
    }
    override fun family(name: String): List<FontFace> = lock.use { find(name) }

    override fun generic(word: String, language: String?): List<String> = lock.use {
        val wish = when (word) { "serif", "ui-serif", "-webkit-standard", "math", "fangsong" -> SERIF; "monospace", "ui-monospace" -> MONO; "cursive" -> CURSIVE; "fantasy" -> FANTASY; "system-ui", "ui-sans-serif", "ui-rounded" -> SYSTEM + SANS; else -> SANS }
        val there = wish.filter { w -> all.any { w in it.families } }
        there.take(2).ifEmpty { listOfNotNull((all.firstOrNull { it.weight == 400 && it.slant == 0 } ?: all.firstOrNull())?.family) }
    }

    private val fallbacks = HashMap<String, List<Entry>>()
    override fun fallback(codePoint: Int, language: String?, weight: Int, isItalic: Boolean): FontFace? = lock.use {
        val l = fallbacks.getOrPut(if (codePoint in 0x3000..0x9FFF) "$codePoint $language" else "$codePoint") {
            if (fallbacks.size > 20_000) fallbacks.clear()
            val east = when (language?.substringBefore('-')) { "ja" -> "jp"; "ko" -> "kr"; "zh" -> if (language.contains("TW", true) || language.contains("Hant", true) || language.contains("HK", true)) "tc" else "sc"; else -> null }
            val first = (if (east != null) all.firstOrNull { e -> east in e.family.lowercase().split(' ', '-') && rank(e.family) < 1000 && has(e, codePoint) } else null) ?: all.firstOrNull { has(it, codePoint) }
            if (first == null) emptyList() else all.filter { it.family == first.family && has(it, codePoint) }
        }
        l.minByOrNull { abs(it.weight - weight) + (if ((it.slant > 0) != isItalic) 1000 else 0) + abs(it.width - 100).toInt() * 10 }?.let { load(it) }
    }
    override fun local(name: String): FontFace? = lock.use { val n = name.lowercase(); all.firstOrNull { n in it.names }?.let { load(it) } }

    /** The order in which families help out. The usual ones of a system come first, and a font of last resort last. */
    private fun rank(family: String): Int { val f = family.lowercase(); val i = (SANS + SERIF).indexOf(f); return if (i >= 0) i else if ("unifont" in f || "last resort" in f || "symbol" in f || "bitmap" in f) 1000 else if (f.startsWith("noto sans") || f.startsWith("pingfang") || f.startsWith("hiragino")) 100 else 200 }

    private const val LARGEST = 128L shl 20
    private val SYSTEM = listOf("sf pro", "sf pro text", ".sf ns", ".sf ui", "system font", "roboto", "segoe ui", "ubuntu", "cantarell", "noto sans")
    private val SANS = listOf("arial", "helvetica", "roboto", "liberation sans", "arimo", "dejavu sans", "noto sans", "ubuntu")
    private val SERIF = listOf("times new roman", "times", "liberation serif", "noto serif", "tinos", "dejavu serif", "georgia")
    private val MONO = listOf("menlo", "consolas", "courier new", "liberation mono", "dejavu sans mono", "droid sans mono", "roboto mono", "cousine", "noto sans mono", "courier")
    private val CURSIVE = listOf("comic sans ms", "apple chancery", "dancing script", "snell roundhand", "comic neue") + SANS
    private val FANTASY = listOf("impact", "papyrus", "coming soon") + SANS
    /** Families with the same widths, where the first is missing. */
    private val TWINS = mapOf(
        "arial" to listOf("liberation sans", "arimo", "helvetica"), "helvetica" to listOf("arial", "liberation sans", "arimo"), "times new roman" to listOf("liberation serif", "tinos", "times"),
        "times" to listOf("times new roman", "liberation serif", "tinos"), "courier new" to listOf("liberation mono", "cousine", "courier"), "courier" to listOf("courier new", "liberation mono", "cousine"),
        "calibri" to listOf("carlito"), "cambria" to listOf("caladea"), "georgia" to listOf("gelasio"),
    )
}
