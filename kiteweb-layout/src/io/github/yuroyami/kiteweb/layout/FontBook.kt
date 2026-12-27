package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.css.*
import kotlin.math.abs
import kotlin.math.floor

/** The fonts of the device. The app side gives the bytes; the names and the order are data. */
@InternalKiteWebApi
public interface FontSource {
    /** The faces of the family [name], which has no fixed case, or an empty list. */
    public fun family(name: String): List<FontFace>
    /** The families for a word such as `serif` or `system-ui` in [language], first choice first. */
    public fun generic(word: String, language: String?): List<String>
    /** A face that has [codePoint], for text that no family of the page can show. */
    public fun fallback(codePoint: Int, language: String?, weight: Int, isItalic: Boolean): FontFace?
    /** A face by its full or PostScript name, for `src: local()`. */
    public fun local(name: String): FontFace? = null

    public object None : FontSource {
        override fun family(name: String): List<FontFace> = emptyList()
        override fun generic(word: String, language: String?): List<String> = emptyList()
        override fun fallback(codePoint: Int, language: String?, weight: Int, isItalic: Boolean): FontFace? = null
    }
}

/** A font of the page: a rule `@font-face` or an object of a script. */
@InternalKiteWebApi
public class WebFont(
    public val family: String, public val weights: IntRange, public val slant: Int, public val stretch: ClosedFloatingPointRange<Double>, public val ranges: List<IntRange>?,
    /** What to do with it when its bytes are needed: the engine starts to load it. */
    public val onNeeded: (WebFont) -> Unit = {},
) {
    public var face: FontFace? = null
    public var hasFailed: Boolean = false
    public var isAsked: Boolean = false; private set
    /** Whether text waits for the font without being seen, or shows in another font meanwhile. */
    public var hidesText: Boolean = false
    internal fun need() { if (!isAsked) { isAsked = true; onNeeded(this) } }
    internal fun allows(c: Int) = ranges == null || ranges.any { c in it }
}

/** Finds the fonts for styles, shapes texts, and remembers both. */
@InternalKiteWebApi
public class FontBook(private val source: FontSource) : FontMeasures {
    /** Changes when a font arrives, so that what was found before is out of date. */
    public var version: Int = 0; private set
    /** How much larger the phone wants all text. Style sheets do not see it, and neither do drawings. */
    public var textScale: Double = 1.0
        set(v) { if (field != v) { field = v; changed() } }
    private val web = LinkedHashMap<String, ArrayList<WebFont>>()
    private val fonts = HashMap<Key, TextFont>()
    private val shapes = HashMap<ShapeKey, Shape>()
    private var shapedLetters = 0

    private data class Key(val family: CssValue, val weight: Int, val slant: Int, val stretch: Double, val size: Double, val adjust: CssValue, val language: String?, val caps: String, val synthesis: Int)
    private data class ShapeKey(val face: FontFace, val text: String, val flags: Int, val language: String?)

    /** A piece of a text in one font. */
    public class Run internal constructor(public val shape: Shape, public val pick: FontPick) { public val width: Double get() = shape.width * pick.size }
    /** The glyphs of [text] in [style], for text that does not stand in a line: marks, and text in drawings, which keeps its size. */
    public fun runs(style: ComputedStyle, text: String, isRtl: Boolean = false, language: String? = null, isDrawing: Boolean = false): List<Run> {
        val f = if (isDrawing && textScale != 1.0) make(style, language, style.fontSize) else font(style, language)
        val out = ArrayList<Run>()
        var i = 0; var from = 0; var now: FontPick? = null
        while (i < text.length) {
            val c = if (text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 0x10000 + ((text[i].code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00) else text[i].code
            val p = if (now != null && (now.face.has(c) || Characters.has(c, Characters.MARK or Characters.IGNORABLE))) now else f.pick(c)
            if (p != null && p !== now) { if (now != null && i > from) out.add(Run(shape(now.face, text.substring(from, i), isRtl, true, language), now)); if (now != null) from = i; now = p }
            i += if (c > 0xFFFF) 2 else 1
        }
        if (now != null && from < text.length) out.add(Run(shape(now.face, text.substring(from), isRtl, true, language), now))
        return if (isRtl) out.asReversed() else out
    }

    /** Sets the fonts of the page, in the order of the style sheets. A later one wins. */
    public fun setWebFonts(list: List<WebFont>) {
        web.clear()
        for (f in list) web.getOrPut(f.family.lowercase()) { ArrayList() }.add(f)
        changed()
    }
    public fun changed() { version++; fonts.clear() }

    /** The font of [style] for text in [language]. */
    /** The first font of [style] that is there. */
    public fun primaryFace(style: ComputedStyle): FontFace? = font(style).primary
    internal fun font(style: ComputedStyle, language: String? = null): TextFont {
        val known = LayoutStyle.of(style)
        known.font?.let { if (it.version == version && it.language == language) return it }
        return make(style, language, style.fontSize * textScale).also { known.font = it }
    }
    private fun make(style: ComputedStyle, language: String?, size: Double): TextFont {
        val slantText = style[P.FONT_STYLE].spaceItems.firstOrNull().toString()
        val slant = when { slantText.startsWith("italic") -> 1; slantText.startsWith("oblique") -> 2; else -> 0 }
        val synthesis = (if (style.word(P.FONT_SYNTHESIS_WEIGHT) == "none") 0 else 1) + (if (style.word(P.FONT_SYNTHESIS_STYLE) == "none") 0 else 2)
        val key = Key(style[P.FONT_FAMILY], weight(style), slant, stretch(style[P.FONT_STRETCH]), size, style[P.FONT_SIZE_ADJUST], language, style.word(P.FONT_VARIANT_CAPS), synthesis)
        return fonts.getOrPut(key) { TextFont(this, key.family, key.weight, slant, key.stretch, key.size, key.adjust, language, synthesis) }
    }
    private fun weight(s: ComputedStyle): Int = when (val v = s[P.FONT_WEIGHT]) { is NumberValue -> v.value.toInt().coerceIn(1, 1000); is Keyword -> if (v.name == "bold") 700 else 400; else -> 400 }

    // ---- Matching (CSS Fonts 4, 5.2) ----

    internal class Match(val face: FontFace, val web: WebFont?)

    /** The faces of the family [name] that fit best, first choice first: a family of the page can have one for each range of characters. */
    internal fun faces(name: String, weight: Int, slant: Int, stretch: Double, need: Boolean): List<Candidate> {
        val own = web[name.lowercase()]
        if (own != null) return choose(own.map { Candidate(it.face, it, it.weights, it.slant, it.stretch) }, weight, slant, stretch)
        return choose(source.family(name).map { Candidate(it, null, it.weights, it.slant, it.stretch) }, weight, slant, stretch).take(1)
    }
    internal class Candidate(val face: FontFace?, val web: WebFont?, val weights: IntRange, val slant: Int, val stretch: ClosedFloatingPointRange<Double>) {
        fun allows(c: Int) = web?.allows(c) ?: true
        val usable: FontFace? get() = web?.face ?: face
    }
    internal fun generic(word: String, language: String?) = source.generic(word, language)
    internal fun fallback(c: Int, language: String?, weight: Int, isItalic: Boolean) = source.fallback(c, language, weight, isItalic)

    private fun choose(all: List<Candidate>, weight: Int, slant: Int, stretch: Double): List<Candidate> {
        if (all.size < 2) return all
        fun away(v: Double, r: ClosedFloatingPointRange<Double>) = if (v in r) 0.0 else if (v < r.start) r.start - v else v - r.endInclusive
        fun width(c: Candidate): Double { val d = away(stretch, c.stretch); if (d == 0.0) return 0.0; val isNarrower = c.stretch.endInclusive < stretch; return if (stretch <= 100 == isNarrower) d else d + 1000 }
        val w = all.minOf { width(it) }
        val a = all.filter { width(it) == w }
        val order = when (slant) { 1 -> intArrayOf(1, 2, 0); 2 -> intArrayOf(2, 1, 0); else -> intArrayOf(0, 2, 1) }
        val s = a.minOf { order.indexOf(it.slant) }
        val b = a.filter { order.indexOf(it.slant) == s }
        fun heavy(c: Candidate): Double {
            val r = c.weights
            if (weight in r) return 0.0
            val near = if (r.last < weight) r.last else r.first
            return when {
                weight in 400..500 -> if (near in weight..500) (near - weight).toDouble() else if (near < weight) 1000.0 + weight - near else 2000.0 + near - weight
                weight < 400 -> if (near < weight) (weight - near).toDouble() else 1000.0 + near - weight
                else -> if (near > weight) (near - weight).toDouble() else 1000.0 + weight - near
            }
        }
        val h = b.minOf { heavy(it) }
        // The rule that comes last wins.
        return b.filter { heavy(it) == h }.asReversed()
    }

    // ---- Shaping ----

    /** The glyphs of [text], which has one direction. */
    internal fun shape(face: FontFace, text: String, isRtl: Boolean, ligatures: Boolean, language: String?): Shape {
        val key = ShapeKey(face, text, (if (isRtl) 1 else 0) + (if (ligatures) 2 else 0), language)
        shapes[key]?.let { return it }
        val s = makeShape(face, text, isRtl, ligatures, language)
        shapedLetters += text.length + 16
        if (shapedLetters > MOST_LETTERS) { shapes.clear(); shapedLetters = text.length }
        shapes[key] = s
        return s
    }
    private fun makeShape(face: FontFace, text: String, isRtl: Boolean, ligatures: Boolean, language: String?): Shape {
        // Marks that force the direction, for text that stands against its own direction. They draw nothing.
        val prefix = if (needsForce(text, isRtl)) (if (isRtl) "\u202E" else "\u202D") else ""
        val line = face.shaper.shape(prefix + text, 1.0) { rightToLeft = isRtl; this.language = language; this.ligatures = ligatures }
        val n = line.glyphs.size
        val glyphs = IntArray(n); val x = FloatArray(n); val y = FloatArray(n); val adv = FloatArray(n); val starts = IntArray(n)
        val before = DoubleArray(text.length + 1)
        val isStart = BooleanArray(text.length + 1)
        val shift = prefix.length
        for (i in 0 until n) {
            val g = line.glyphs[i]
            glyphs[i] = g.gid; x[i] = g.x.toFloat(); y[i] = g.y.toFloat(); adv[i] = g.advance.toFloat()
            val from = maxOf(0, g.textStart - shift)
            starts[i] = if (g.textEnd > g.textStart) from else -1
        }
        // The width of each cluster of glyphs goes to the letters that it stands for, in even parts.
        val width = DoubleArray(text.length + 1)
        var owner = -1
        if (isRtl) { for (i in n - 1 downTo 0) { if (starts[i] >= 0) owner = starts[i]; if (owner >= 0) width[owner] += line.glyphs[i].advance } }
        else for (i in 0 until n) { if (starts[i] >= 0) owner = starts[i]; if (owner >= 0) width[owner] += line.glyphs[i].advance else width[0] += line.glyphs[i].advance }
        val marks = IntArray(text.length + 1) { 0 }
        for (s in starts) if (s >= 0) marks[s] = 1
        var i = 0
        var sum = 0.0
        while (i < text.length) {
            // From here to the next character with glyphs of its own.
            var end = i + 1
            while (end < text.length && marks[end] == 0) end++
            var parts = 0; var k = i
            while (k < end) { k = Characters.clusterEnd(text, k, end); parts++ }
            k = i; var at = 0
            while (k < end) {
                val next = Characters.clusterEnd(text, k, end)
                isStart[k] = true
                for (j in k until next) before[j] = sum + width[i] * at / parts
                k = next; at++
            }
            sum += width[i]
            i = end
        }
        before[text.length] = sum
        return Shape(face, text, isRtl, glyphs, x, y, adv, starts, before, isStart)
    }
    private fun needsForce(t: String, isRtl: Boolean): Boolean {
        for (c in t) { if (c.code < 0x590) { if (isRtl && c.isLetterOrDigit()) return true } else if (!isRtl && isRtlLetter(c.code)) return true }
        return false
    }

    // ---- Measures for the units of the style sheets ----

    override fun measure(style: ComputedStyle, unit: String): Double? {
        val f = font(style)
        return when (unit) {
            "ex" -> f.primary?.let { it.xHeight * f.sizeOf(it) }
            "ch" -> f.primary?.let { it.zeroWidth * f.sizeOf(it) }
            "cap" -> f.primary?.let { it.capHeight * f.sizeOf(it) }
            "ic" -> f.pick(0x6C34)?.let { p -> p.face.font.advance(p.face.font.glyphId(0x6C34)) * p.size / p.face.font.unitsPerEm }
            else -> null
        }
    }
    override fun normalLineHeight(style: ComputedStyle): Double? = font(style).let { if (it.primary == null) null else it.lineHeight.toDouble() }

    internal companion object {
        /** About 8 MB of shapes. */
        const val MOST_LETTERS = 200_000
        fun isRtlLetter(c: Int) = c in 0x590..0x8FF || c in 0xFB1D..0xFDFF || c in 0xFE70..0xFEFC || c in 0x10800..0x10FFF || c in 0x1E800..0x1EFFF
        fun stretch(v: CssValue): Double = when (v) {
            is Percentage -> v.value
            is Keyword -> when (v.name) { "ultra-condensed" -> 50.0; "extra-condensed" -> 62.5; "condensed" -> 75.0; "semi-condensed" -> 87.5; "semi-expanded" -> 112.5; "expanded" -> 125.0; "extra-expanded" -> 150.0; "ultra-expanded" -> 200.0; else -> 100.0 }
            else -> 100.0
        }
    }
}

/** A face at a size, with what has to be faked because the face lacks it. */
@InternalKiteWebApi
public class FontPick internal constructor(public val face: FontFace, public val size: Double, public val isFakeBold: Boolean, public val isFakeItalic: Boolean, /** Whether the text waits for its font and is not drawn. */ public val isHidden: Boolean = false)

/** The fonts of one style: a list of families at one size. */
internal class TextFont(private val book: FontBook, family: CssValue, private val weight: Int, private val slant: Int, private val stretch: Double, val size: Double, private val adjust: CssValue, val language: String?, private val synthesis: Int) {
    val version = book.version
    private val names: List<CssValue> = family.commaItems
    private val lists = ArrayList<List<FontBook.Candidate>>()
    private var asked = 0
    private val picks = HashMap<FontFace, FontPick>()

    /** The faces of the next family of the list. */
    private fun list(i: Int): List<FontBook.Candidate>? {
        while (lists.size <= i) {
            if (asked > names.size) return null
            if (asked == names.size) { asked++; book.generic("", language).firstOrNull()?.let { lists.add(book.faces(it, weight, slant, stretch, false)) }; continue }
            when (val n = names[asked++]) {
                is Keyword -> for (f in book.generic(n.name, language)) { val c = book.faces(f, weight, slant, stretch, false); if (c.isNotEmpty()) { lists.add(c); break } }
                is StringValue -> add(n.text)
                is Ident -> add(n.name)
                else -> add(n.toString())
            }
        }
        return lists[i]
    }
    private fun add(name: String) { val c = book.faces(name, weight, slant, stretch, false); if (c.isNotEmpty()) lists.add(c) }

    /** The first font that is there and has a space, which gives the height of the lines. */
    val primary: FontFace? by lazy(LazyThreadSafetyMode.NONE) {
        var i = 0
        var found: FontFace? = null
        while (found == null) {
            val l = list(i++) ?: break
            for (c in l) if (c.allows(' '.code)) { c.web?.need(); val f = c.usable; if (f != null) { found = f; break } }
        }
        found ?: book.fallback(' '.code, language, weight, slant != 0)
    }
    private val primaryPick: FontPick? by lazy(LazyThreadSafetyMode.NONE) { primary?.let { pick(it) } }

    fun sizeOf(f: FontFace): Double {
        val v = adjust
        if (v == Keyword.NONE || size == 0.0) return size * f.sizeAdjust
        val items = v.spaceItems
        val metric = (items[0] as? Keyword)?.name?.takeIf { it != "from-font" } ?: "ex-height"
        fun of(x: FontFace) = when (metric) { "cap-height" -> x.capHeight; "ch-width" -> x.zeroWidth; "ic-width", "ic-height" -> 1.0; else -> x.xHeight }
        val want = (items.last() as? NumberValue)?.value ?: primary?.let { of(it) } ?: return size
        val have = of(f)
        return if (have > 0) size * want / have else size
    }
    fun pick(f: FontFace, isHidden: Boolean = false): FontPick = if (isHidden) FontPick(f, sizeOf(f), false, false, true) else picks.getOrPut(f) {
        FontPick(f, sizeOf(f), synthesis and 1 != 0 && weight >= 600 && f.weights.last < 600, synthesis and 2 != 0 && slant != 0 && f.slant == 0)
    }

    /** The font for the character [c]. */
    fun pick(c: Int): FontPick? {
        var i = 0
        var isHidden = false
        while (true) {
            val l = list(i++) ?: break
            for (x in l) if (x.allows(c)) {
                x.web?.need()
                val f = x.usable
                if (f == null) { if (x.web?.hidesText == true && !x.web.hasFailed) isHidden = true; continue }
                if (f.has(c)) return pick(f, isHidden)
            }
        }
        val f = book.fallback(c, language, weight, slant != 0) ?: return primaryPick
        return pick(f, isHidden)
    }

    // Browsers round the parts of the height to whole pixels, so that the lines of a text stand at even distances.
    val ascent: Int = primary?.let { round(it.ascent * sizeOf(it)) } ?: round(size * 0.8)
    val descent: Int = primary?.let { round(it.descent * sizeOf(it)) } ?: round(size * 0.2)
    val lineHeight: Int = ascent + descent + (primary?.let { round(it.lineGap * sizeOf(it)) } ?: 0)
    val xHeight: Double = primary?.let { it.xHeight * sizeOf(it) } ?: (size / 2)
    private fun round(v: Double) = floor(v + 0.5).toInt()

    /** Whether the first family alone can show [c]. */
    fun quick(c: Int): Boolean = primary?.has(c) == true && lists.isNotEmpty() && lists[0].size == 1 && lists[0][0].usable === primary
    val spaceWidth: Double by lazy(LazyThreadSafetyMode.NONE) { primaryPick?.let { p -> p.face.font.advance(p.face.font.glyphId(' '.code)) * p.size / p.face.font.unitsPerEm } ?: (size / 4) }

    fun shape(p: FontPick, text: String, isRtl: Boolean, ligatures: Boolean) = book.shape(p.face, text, isRtl, ligatures, language)
}
