package io.github.yuroyami.kiteweb.layout

/** The classes of UAX #14. */
internal enum class Lb { XX, AI, AK, AL, AP, AS, B2, BA, BB, BK, CB, CJ, CL, CM, CP, CR, EB, EM, EX, GL, H2, H3, HH, HL, HY, ID, IN, IS, JL, JT, JV, LF, NL, NS, NU, OP, PO, PR, QU, RI, SA, SG, SP, SY, VF, VI, WJ, ZW, ZWJ }
/** The classes of UAX #29, for clusters and for words in one list. */
internal enum class Gb { XX, CR, LF, NL, CN, EX, ZWJ, RI, PP, SM, L, V, T, LV, LVT, FO, KA, HL, LE, SQ, DQ, MB, ML, MN, NU, EN, WS }

/** What Unicode says about each character. The table is `embed/characters.txt`. */
internal object Characters {
    const val EAST_ASIAN = 1
    const val WIDE = 2
    const val PICTURE = 4
    const val OPENING = 8
    const val CLOSING = 16
    const val UNASSIGNED = 32
    const val MARK = 64
    const val UPRIGHT = 128
    const val TURNED = 256
    const val IGNORABLE = 512
    const val CONSONANT = 1024
    const val LINKER = 2048
    const val EXTENDER = 4096

    private class Table(val starts: IntArray, val values: IntArray, val low: IntArray)
    private val table: Table by lazy {
        val starts = ArrayList<Int>(8000); val values = ArrayList<Int>(8000)
        val lines = Lb.entries.associate { it.name to it.ordinal }
        val breaks = Gb.entries.associate { it.name to it.ordinal }
        for (l in Embedded.charactersTxt().lineSequence()) {
            if (l.isEmpty() || l[0] == '#') continue
            val p = l.split(' ')
            var flags = 0
            for (c in p[4]) flags = flags or when (c) {
                'e' -> EAST_ASIAN; 'w' -> WIDE; 'p' -> PICTURE; 'i' -> OPENING; 'f' -> CLOSING; 'n' -> UNASSIGNED; 'm' -> MARK; 'u' -> UPRIGHT
                't' -> TURNED; 'd' -> IGNORABLE; 'c' -> CONSONANT; 'l' -> LINKER; 'x' -> EXTENDER; else -> 0
            }
            starts.add(p[0].toInt(16))
            values.add(lines.getValue(p[1]) or (breaks.getValue(p[2]) shl 6) or (breaks.getValue(p[3]) shl 11) or (flags shl 16))
        }
        val s = starts.toIntArray(); val v = values.toIntArray()
        Table(s, v, IntArray(0x300) { search(s, v, it) })
    }
    private fun search(s: IntArray, v: IntArray, c: Int): Int { var lo = 0; var hi = s.size - 1; while (lo < hi) { val m = (lo + hi + 1) ushr 1; if (s[m] <= c) lo = m else hi = m - 1 }; return v[lo] }

    fun of(c: Int): Int { val t = table; return if (c < 0x300) t.low[c] else search(t.starts, t.values, c) }
    fun flags(c: Int): Int = of(c) ushr 16
    fun has(c: Int, flag: Int) = flags(c) and flag != 0
    fun line(c: Int): Lb = LB[of(c) and 63]
    fun cluster(v: Int): Gb = GB[v shr 6 and 31]
    fun word(v: Int): Gb = GB[v shr 11 and 31]
    private val LB = Lb.entries.toTypedArray()
    private val GB = Gb.entries.toTypedArray()

    // ---- Clusters (UAX #29) ----

    /** The end of the grapheme cluster that starts at [from] in [t]. */
    fun clusterEnd(t: CharSequence, from: Int, end: Int = t.length): Int {
        if (from >= end) return end
        var i = from
        var c = codePoint(t, i, end)
        i += size(c)
        // Two Latin letters are the common case.
        if (c in 0x20..0x7E && i < end && t[i].code < 0x300) return i
        var v = of(c); var prev = cluster(v)
        var indians = if (prev == Gb.RI) 1 else 0
        var picture = v ushr 16 and PICTURE != 0
        var consonant = v ushr 16 and CONSONANT != 0; var linker = false
        while (i < end) {
            c = codePoint(t, i, end); v = of(c)
            val next = cluster(v); val f = v ushr 16
            val joins = when {
                prev == Gb.CR -> next == Gb.LF
                prev == Gb.LF || prev == Gb.CN || next == Gb.CR || next == Gb.LF || next == Gb.CN -> false
                prev == Gb.L && (next == Gb.L || next == Gb.V || next == Gb.LV || next == Gb.LVT) -> true
                (prev == Gb.LV || prev == Gb.V) && (next == Gb.V || next == Gb.T) -> true
                (prev == Gb.LVT || prev == Gb.T) && next == Gb.T -> true
                next == Gb.EX || next == Gb.ZWJ || next == Gb.SM -> true
                prev == Gb.PP -> true
                consonant && linker && f and CONSONANT != 0 -> true
                prev == Gb.ZWJ && picture && f and PICTURE != 0 -> true
                prev == Gb.RI && next == Gb.RI -> indians % 2 == 1
                else -> false
            }
            if (!joins) return i
            if (next == Gb.RI) indians++
            if (f and CONSONANT != 0) { consonant = true; linker = false } else if (f and LINKER != 0) linker = true else if (f and EXTENDER == 0) consonant = false
            if (f and PICTURE != 0) picture = true else if (next != Gb.EX && next != Gb.ZWJ) picture = false
            prev = next
            i += size(c)
        }
        return end
    }

    fun codePoint(t: CharSequence, i: Int, end: Int = t.length): Int {
        val a = t[i]
        if (a.isHighSurrogate() && i + 1 < end && t[i + 1].isLowSurrogate()) return 0x10000 + ((a.code - 0xD800) shl 10) + (t[i + 1].code - 0xDC00)
        return a.code
    }
    fun size(c: Int) = if (c >= 0x10000) 2 else 1

    // ---- Words (UAX #29), for selections ----

    /** The end of the word that starts at [from]. */
    fun wordEnd(t: CharSequence, from: Int): Int {
        val end = t.length
        if (from >= end) return end
        var c = codePoint(t, from)
        var i = from + size(c)
        var last = word(of(c)); var before = Gb.XX
        var indians = if (last == Gb.RI) 1 else 0
        var raw = last
        fun letter(g: Gb) = g == Gb.LE || g == Gb.HL
        fun skips(g: Gb) = g == Gb.EX || g == Gb.FO || g == Gb.ZWJ
        fun after(k: Int): Gb { var j = k; while (j < end) { val x = codePoint(t, j); val g = word(of(x)); if (!skips(g)) return g; j += size(x) }; return Gb.XX }
        while (i < end) {
            c = codePoint(t, i); val v = of(c); val g = word(v)
            val hard = { x: Gb -> x == Gb.CR || x == Gb.LF || x == Gb.NL }
            val joins = when {
                raw == Gb.CR && g == Gb.LF -> true
                hard(raw) || hard(g) -> false
                raw == Gb.ZWJ && v ushr 16 and PICTURE != 0 -> true
                raw == Gb.WS && g == Gb.WS -> true
                skips(g) -> true
                letter(last) && letter(g) -> true
                letter(last) && (g == Gb.ML || g == Gb.MB || g == Gb.SQ) && letter(after(i + size(c))) -> true
                letter(before) && (last == Gb.ML || last == Gb.MB || last == Gb.SQ) && letter(g) -> true
                last == Gb.HL && g == Gb.SQ -> true
                last == Gb.HL && g == Gb.DQ && after(i + size(c)) == Gb.HL -> true
                before == Gb.HL && last == Gb.DQ && g == Gb.HL -> true
                last == Gb.NU && g == Gb.NU || letter(last) && g == Gb.NU || last == Gb.NU && letter(g) -> true
                before == Gb.NU && (last == Gb.MN || last == Gb.MB || last == Gb.SQ) && g == Gb.NU -> true
                last == Gb.NU && (g == Gb.MN || g == Gb.MB || g == Gb.SQ) && after(i + size(c)) == Gb.NU -> true
                last == Gb.KA && g == Gb.KA -> true
                (letter(last) || last == Gb.NU || last == Gb.KA || last == Gb.EN) && g == Gb.EN -> true
                last == Gb.EN && (letter(g) || g == Gb.NU || g == Gb.KA) -> true
                last == Gb.RI && g == Gb.RI -> indians % 2 == 1
                else -> false
            }
            if (!joins) return i
            if (g == Gb.RI) indians++
            if (!skips(g)) { before = last; last = g }
            raw = g
            i += size(c)
        }
        return end
    }
}
