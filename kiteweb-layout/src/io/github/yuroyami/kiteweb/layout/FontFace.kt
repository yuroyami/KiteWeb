package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kitefont.KiteFont
import io.github.yuroyami.kitefont.KiteShaper
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** One face of a family of fonts: a font file with what style sheets match it by. Threads can share it. */
@InternalKiteWebApi
public class FontFace(
    public val font: KiteFont,
    /** The weights that the face has: one, or a range for a variable font. */
    public val weights: IntRange = 400..400,
    /** 0 upright, 1 italic, 2 oblique. */
    public val slant: Int = 0,
    /** The widths in percent of the normal one. */
    public val stretch: ClosedFloatingPointRange<Double> = 100.0..100.0,
    /** The characters that the face may draw, or null for all. */
    public val ranges: List<IntRange>? = null,
    /** The name for tests and tools. */
    public val name: String = "",
    ascentOverride: Double? = null,
    descentOverride: Double? = null,
    lineGapOverride: Double? = null,
    /** The factor of `size-adjust`. */
    public val sizeAdjust: Double = 1.0,
) {
    internal val shaper = KiteShaper(font)
    private val em = font.unitsPerEm.toDouble()
    private val os2: ByteArray? = font.table("OS/2")
    private val hhea: ByteArray? = font.table("hhea")
    private val post: ByteArray? = font.table("post")
    private fun ByteArray.short(at: Int): Int = if (at + 1 < size) (this[at].toInt() shl 8) or (this[at + 1].toInt() and 255) else 0
    private fun ByteArray.word(at: Int): Int = short(at) and 0xFFFF

    // All of these are parts of the font size.
    public val ascent: Double
    public val descent: Double
    public val lineGap: Double
    /** The height of `x`, of `H`, and the width of `0`. */
    public val xHeight: Double
    public val capHeight: Double
    public val zeroWidth: Double
    public val underlinePosition: Double
    public val underlineThickness: Double
    public val strikePosition: Double
    public val strikeThickness: Double
    public val subscript: Double
    public val superscript: Double
    /** The usual width of a letter, and that of the widest glyph, for the size of text fields. */
    public val averageWidth: Double
    public val widest: Double

    init {
        var a = 0; var d = 0; var g = 0
        if (os2 != null && os2.size >= 78 && os2.word(62) and 128 != 0) { a = os2.short(68); d = -os2.short(70); g = os2.short(72) }
        else {
            if (hhea != null) { a = hhea.short(4); d = -hhea.short(6); g = hhea.short(8) }
            if (a == 0 && d == 0 && os2 != null && os2.size >= 78) {
                a = os2.short(68); d = -os2.short(70); g = os2.short(72)
                if (a == 0 && d == 0) { a = os2.word(74); d = os2.word(76) }
            }
        }
        ascent = ascentOverride ?: (a / em)
        descent = descentOverride ?: (d / em)
        lineGap = lineGapOverride ?: (g / em)
        fun top(c: Char): Double? = font.glyphId(c.code).takeIf { it != 0 }?.let { font.outline(it) }?.bounds()?.let { it.maxY / em }
        val version = os2?.word(0) ?: 0
        xHeight = (if (version >= 2 && os2!!.size >= 90) os2.short(86).takeIf { it > 0 }?.let { it / em } else null) ?: top('x') ?: (ascent * 0.56)
        capHeight = (if (version >= 2 && os2!!.size >= 90) os2.short(88).takeIf { it > 0 }?.let { it / em } else null) ?: top('H') ?: ascent
        zeroWidth = font.glyphId('0'.code).let { if (it != 0) font.advance(it) / em else 0.5 }
        underlinePosition = if (post != null && post.size >= 12) -post.short(8) / em else 0.1
        underlineThickness = if (post != null && post.size >= 12 && post.short(10) > 0) post.short(10) / em else 0.05
        strikeThickness = if (os2 != null && os2.size >= 30 && os2.short(26) > 0) os2.short(26) / em else underlineThickness
        strikePosition = if (os2 != null && os2.size >= 30 && os2.short(28) > 0) os2.short(28) / em else xHeight / 2
        subscript = 0.2
        superscript = 1.0 / 3
        averageWidth = (if (os2 != null && os2.short(2) > 0) os2.short(2) / em else null) ?: font.glyphId('x'.code).let { if (it != 0) font.advance(it) / em else 0.5 }
        val head = font.table("head")
        widest = if (head != null && head.size >= 54) (head.short(40) - head.short(36)) / em else 0.0
    }

    internal fun has(c: Int): Boolean = (ranges == null || ranges.any { c in it }) && font.glyphId(c) != 0
    internal fun allows(c: Int): Boolean = ranges == null || ranges.any { c in it }

    /** The advance from top to bottom of glyph [gid] in vertical text. */
    internal fun verticalAdvance(gid: Int): Double {
        val v = vmtx ?: return if (ascent + descent > 0) 1.0 else 0.0
        val n = longVertical
        if (n == 0) return 1.0
        return v.word(minOf(gid, n - 1) * 4) / em
    }
    private val vmtx: ByteArray? by lazy { font.table("vmtx") }
    private val longVertical: Int by lazy { font.table("vhea")?.let { if (it.size >= 36) it.word(34) else 0 } ?: 0 }

    override fun toString(): String = name

    public companion object {
        /** The font in [bytes], which can be TrueType, OpenType, WOFF or WOFF2, or null when it is damaged. */
        public fun decode(bytes: ByteArray): ByteArray? = when {
            Woff.isWoff(bytes) -> try { Woff.toSfnt(bytes) } catch (e: Exception) { null }
            Woff2.isWoff2(bytes) -> Woff2.toSfnt(bytes)
            else -> bytes
        }
        public fun parse(bytes: ByteArray, index: Int = 0): KiteFont? = try { decode(bytes)?.let { KiteFont.parseOrNull(it, index) } } catch (e: Exception) { null }
    }
}

/** Glyphs of a text in one font, with all numbers as parts of the font size. */
@InternalKiteWebApi
public class Shape internal constructor(
    public val face: FontFace, public val text: String, public val isRtl: Boolean,
    /** The glyphs from the left. */
    public val glyphs: IntArray,
    /** The place of each glyph without the distance between letters. */
    public val x: FloatArray, public val y: FloatArray, public val advances: FloatArray,
    /** The first character that a glyph stands for, and -1 for a glyph that stands for none. */
    public val starts: IntArray,
    /** The width of the text before each character. */
    internal val before: DoubleArray,
    /** Whether a cluster of letters starts at a character. */
    internal val isStart: BooleanArray,
) {
    public val width: Double get() = before[text.length]
    internal val clusters: Int = isStart.count { it }
}
