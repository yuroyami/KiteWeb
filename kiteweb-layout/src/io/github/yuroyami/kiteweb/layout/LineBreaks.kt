package io.github.yuroyami.kiteweb.layout

/** Where a line may end: UAX #14, with the choices that CSS leaves to the page. */
internal object LineBreaks {
    /** How the letters of a range break. */
    class Rule(/** `line-break`: 0 loose, 1 normal, 2 strict, 3 anywhere. */ val strictness: Int, val breakAll: Boolean, val keepAll: Boolean, val isCjk: Boolean) {
        override fun equals(other: Any?) = other is Rule && other.strictness == strictness && other.breakAll == breakAll && other.keepAll == keepAll && other.isCjk == isCjk
        override fun hashCode() = strictness * 8 + (if (breakAll) 4 else 0) + (if (keepAll) 2 else 0) + if (isCjk) 1 else 0
        companion object { val DEFAULT = Rule(1, false, false, false) }
    }

    /**
     * The places in [t] where a line may end, as a set of offsets: `result[i]` says whether a line may end before the character [i].
     * Forced breaks are not told apart. [rules] gives the rule at an offset.
     */
    fun find(t: CharSequence, rules: (Int) -> Rule = { Rule.DEFAULT }, isWeb: Boolean = true): BooleanArray {
        val n = t.length
        val out = BooleanArray(n + 1)
        if (n == 0) return out
        // The characters without marks: a mark takes the class of the character before it (LB 9).
        val at = IntArray(n); val cls = arrayOfNulls<Lb>(n); val code = IntArray(n)
        // Whether the character before is a join mark, which holds the next one (LB 8a).
        val held = BooleanArray(n)
        var m = 0
        var i = 0
        var joined = false
        while (i < n) {
            val c = Characters.codePoint(t, i)
            val v = Characters.of(c)
            var l = Characters.line(c)
            val r = if (isWeb) rules(i) else Rule.DEFAULT
            when (l) {
                Lb.AI, Lb.SG, Lb.XX -> l = if (l == Lb.AI && r.isCjk && (v ushr 16) and Characters.EAST_ASIAN != 0) Lb.ID else Lb.AL
                Lb.SA -> l = if ((v ushr 16) and Characters.MARK != 0) Lb.CM else Lb.AL
                Lb.CJ -> l = if (isWeb && r.strictness < 2) Lb.ID else Lb.NS
                else -> Unit
            }
            if (isWeb) l = tailor(l, c, r)
            val size = Characters.size(c)
            if (l == Lb.CM || l == Lb.ZWJ) {
                val p = if (m > 0) cls[m - 1] else null
                if (p != null && p != Lb.BK && p != Lb.CR && p != Lb.LF && p != Lb.NL && p != Lb.SP && p != Lb.ZW) { i += size; joined = l == Lb.ZWJ; continue }
                at[m] = i; cls[m] = Lb.AL; code[m] = 'A'.code; m++
                i += size
                joined = l == Lb.ZWJ
                continue
            }
            if (joined) { joined = false; held[m] = true }
            at[m] = i; cls[m] = l; code[m] = c; m++
            i += size
        }
        var indians = 0
        // Whether a number goes on: NU (SY | IS)*, and the same with one closing bracket.
        var number = false; var closedNumber = false
        for (k in 0 until m) {
            val b = cls[k]!!
            if (k > 0) {
                val a = cls[k - 1]!!
                out[at[k]] = !held[k] && breaks(cls, code, k, m, a, b, indians, number, closedNumber, if (isWeb) rules(at[k]) else null, if (isWeb) rules(at[k - 1]) else null)
                if (isWeb && code[k - 1] < 128 && b != Lb.SP && a != Lb.SP && code[k] < 128 && at[k] == at[k - 1] + 1 && !rules(at[k]).breakAll && !held[k]) out[at[k]] = ascii(code[k - 1], code[k], if (k > 1) code[k - 2] else 32, out[at[k]])
            }
            indians = if (b == Lb.RI) indians + 1 else 0
            when (b) { Lb.NU -> { number = true; closedNumber = false }; Lb.SY, Lb.IS -> closedNumber = false; Lb.CL, Lb.CP -> { closedNumber = number; number = false }; else -> { number = false; closedNumber = false } }
        }
        out[n] = true
        return out
    }

    /**
     * Between two characters of ASCII browsers keep to an older table than UAX #14, and pages count on it: addresses and code
     * do not break at a slash or after a bracket. Recorded from Chrome 159.
     */
    private fun ascii(a: Int, c: Int, before: Int, usual: Boolean): Boolean {
        val n = c.toChar()
        return when (a.toChar()) {
            '!', '|', '}' -> n in "(<[{"
            '/' -> false
            '"', '#', '&', '*', '=', '>', '~' -> usual || n in "(<[{"
            '$' -> usual && n !in "$%(+[\\{"
            '%', ')', '+', ',', '.', ':', ';', '\\', ']' -> n == '<' || usual && n !in "$%+\\"
            // A hyphen before a digit is a minus sign, unless a letter or a digit is before it.
            '-' -> if (n in '0'..'9') before.toChar().let { it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' } else n != '$' && (usual || n in "\"'-|")
            '?' -> usual || n in "-|"
            else -> usual
        }
    }

    private fun east(c: Int) = Characters.has(c, Characters.EAST_ASIAN)

    private fun breaks(cls: Array<Lb?>, code: IntArray, k: Int, m: Int, a: Lb, b: Lb, indians: Int, number: Boolean, closedNumber: Boolean, rule: Rule?, before: Rule?): Boolean {
        fun at(i: Int): Lb? = if (i in 0 until m) cls[i] else null
        if (a == Lb.BK || a == Lb.LF || a == Lb.NL) return true
        if (a == Lb.CR) return b != Lb.LF
        if (b == Lb.BK || b == Lb.CR || b == Lb.LF || b == Lb.NL) return false
        if (b == Lb.SP || b == Lb.ZW) return false
        // The last character that is no space.
        var s = k - 1
        while (s >= 0 && cls[s] == Lb.SP) s--
        val x = at(s)
        if (x == Lb.ZW) return true
        if (b == Lb.WJ || a == Lb.WJ || a == Lb.GL) return false
        if (b == Lb.GL && a != Lb.SP && a != Lb.HY && a != Lb.HH && a != Lb.BA) return false
        if (b == Lb.CL || b == Lb.CP || b == Lb.EX || b == Lb.SY) return false
        if (x == Lb.OP) return false
        if (x == Lb.QU && Characters.has(code[s], Characters.OPENING)) when (at(s - 1)) { null, Lb.BK, Lb.CR, Lb.LF, Lb.NL, Lb.OP, Lb.QU, Lb.GL, Lb.SP, Lb.ZW -> return false; else -> Unit }
        if (b == Lb.QU && Characters.has(code[k], Characters.CLOSING)) when (at(k + 1)) { null, Lb.SP, Lb.GL, Lb.WJ, Lb.CL, Lb.QU, Lb.CP, Lb.EX, Lb.IS, Lb.SY, Lb.BK, Lb.CR, Lb.LF, Lb.NL, Lb.ZW -> return false; else -> Unit }
        if (a == Lb.SP && b == Lb.IS && at(k + 1) == Lb.NU) return true
        if (b == Lb.IS) return false
        if ((x == Lb.CL || x == Lb.CP) && b == Lb.NS) return false
        if (x == Lb.B2 && b == Lb.B2) return false
        if (a == Lb.SP) return true
        if (b == Lb.QU && !Characters.has(code[k], Characters.OPENING)) return false
        if (a == Lb.QU && !Characters.has(code[k - 1], Characters.CLOSING)) return false
        if (b == Lb.QU && (!east(code[k - 1]) || k + 1 >= m || !east(code[k + 1]))) return false
        if (a == Lb.QU && (!east(code[k]) || k < 2 || !east(code[k - 2]))) return false
        if (a == Lb.CB || b == Lb.CB) return true
        if ((a == Lb.HY || a == Lb.HH) && (b == Lb.AL || b == Lb.HL)) when (at(k - 2)) { null, Lb.BK, Lb.CR, Lb.LF, Lb.NL, Lb.SP, Lb.ZW, Lb.CB, Lb.GL -> return false; else -> Unit }
        if (b == Lb.BA || b == Lb.HH || b == Lb.HY || b == Lb.NS || a == Lb.BB) return false
        if ((a == Lb.HY || a == Lb.HH) && at(k - 2) == Lb.HL && b != Lb.HL) return false
        if (a == Lb.SY && b == Lb.HL) return false
        if (b == Lb.IN) return false
        val breakAll = rule != null && rule.breakAll && before!!.breakAll
        fun letter(c: Lb) = c == Lb.AL || c == Lb.HL
        fun syllable(c: Lb) = c == Lb.JL || c == Lb.JV || c == Lb.JT || c == Lb.H2 || c == Lb.H3
        fun picture(c: Lb) = c == Lb.ID || c == Lb.EB || c == Lb.EM
        if (breakAll) { if ((letter(a) || a == Lb.NU || picture(a) || syllable(a)) && (letter(b) || b == Lb.NU || picture(b) || syllable(b)) && !(a == Lb.EB && b == Lb.EM) && !(syllable(a) && syllable(b) && tied(a, b))) return true }
        if (rule != null && rule.keepAll) {
            fun word(c: Lb) = letter(c) || c == Lb.NU || picture(c) || syllable(c) || c == Lb.AK || c == Lb.AS
            if (word(a) && word(b)) return false
        }
        if (letter(a) && b == Lb.NU || a == Lb.NU && letter(b)) return false
        if (a == Lb.PR && picture(b) || picture(a) && b == Lb.PO) return false
        if ((a == Lb.PR || a == Lb.PO) && letter(b) || letter(a) && (b == Lb.PR || b == Lb.PO)) return false
        if ((b == Lb.PO || b == Lb.PR) && (closedNumber || number)) return false
        if ((a == Lb.PO || a == Lb.PR) && (b == Lb.NU || b == Lb.OP && (at(k + 1) == Lb.NU || at(k + 1) == Lb.IS && at(k + 2) == Lb.NU))) return false
        if (b == Lb.NU && (a == Lb.HY || a == Lb.IS || number)) return false
        if (syllable(a) && syllable(b) && tied(a, b)) return false
        if (syllable(a) && b == Lb.PO || a == Lb.PR && syllable(b)) return false
        if (letter(a) && letter(b)) return false
        fun aksara(i: Int) = i in 0 until m && (cls[i] == Lb.AK || cls[i] == Lb.AS || code[i] == 0x25CC)
        if (a == Lb.AP && aksara(k)) return false
        if (aksara(k - 1) && (b == Lb.VF || b == Lb.VI)) return false
        if (a == Lb.VI && aksara(k - 2) && (b == Lb.AK || code[k] == 0x25CC)) return false
        if (aksara(k - 1) && aksara(k) && at(k + 1) == Lb.VF) return false
        if (a == Lb.IS && letter(b)) return false
        if ((letter(a) || a == Lb.NU) && b == Lb.OP && !east(code[k])) return false
        if (a == Lb.CP && !east(code[k - 1]) && (letter(b) || b == Lb.NU)) return false
        if (a == Lb.RI && b == Lb.RI) return indians % 2 == 0
        if (b == Lb.EM && (a == Lb.EB || Characters.flags(code[k - 1]).let { it and Characters.PICTURE != 0 && it and Characters.UNASSIGNED != 0 })) return false
        return true
    }
    private fun tied(a: Lb, b: Lb) = when (a) { Lb.JL -> b != Lb.JT; Lb.JV, Lb.H2 -> b == Lb.JV || b == Lb.JT; else -> b == Lb.JT }

    /** What `line-break` changes (CSS Text 3, 5.3). */
    private fun tailor(l: Lb, c: Int, r: Rule): Lb = when {
        // The CJK hyphens.
        c == 0x301C || c == 0x30A0 -> if (r.strictness == 0 || r.strictness == 1 && r.isCjk) Lb.ID else Lb.NS
        r.strictness == 0 && (c == 0x3005 || c == 0x303B || c == 0x309D || c == 0x309E || c == 0x30FD || c == 0x30FE) -> Lb.ID
        r.strictness == 0 && (c == 0x2025 || c == 0x2026) -> Lb.ID
        r.strictness == 0 && r.isCjk && (c == 0x30FB || c == 0xFF1A || c == 0xFF1B || c == 0xFF65 || c == 0x203C || c in 0x2047..0x2049 || c == 0xFF01 || c == 0xFF1F) -> Lb.ID
        r.strictness == 0 && r.isCjk && (l == Lb.PO || l == Lb.PR) && Characters.has(c, Characters.EAST_ASIAN) -> Lb.ID
        r.strictness == 0 && (c == 0x2010 || c == 0x2013) -> if (r.isCjk) Lb.ID else l
        else -> l
    }
}
