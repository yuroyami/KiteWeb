package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kitefont.Bidi
import io.github.yuroyami.kiteweb.css.*

/** One thing in the lines of a block: a run of text, an end of an inline box, or a box that stands in the line. */
internal class InlineItem(val kind: Kind, val box: LayoutBox, val start: Int, val end: Int) {
    enum class Kind { TEXT, TAB, OPEN, CLOSE, ATOMIC, FLOAT, ABSOLUTE, BREAK, OPPORTUNITY, BLOCK, CONTROL }
    var level = 0
    var pick: FontPick? = null
    var orientation = Orientation.HORIZONTAL
    /** The box that holds this item: an inline box or the block. */
    var parent: LayoutBox = box
    /** The glyphs of the whole run, in the size of the font. */
    var shape: Shape? = null
    var letterSpace = 0.0
    var wordSpace = 0.0
    val isRtl get() = level and 1 == 1
    override fun toString() = "$kind $start-$end L$level"
}

/** The text of a block after white space is collapsed, and its items. It stays as long as nothing inside of the block changes. */
internal class InlineContent(val text: String, val items: List<InlineItem>, /** Where lines may end. */ val breaks: BooleanArray, val isRtlOrMixed: Boolean, val maps: Map<LayoutBox, TextMap>, val fontVersion: Int, /** Breaks inside of words that show a hyphen. */ val hyphens: Set<Int>) {
    /** Where the characters of a text box are in [text]: `offsets[i]` is the place in the page of the character at `start + i`. */
    class TextMap(val start: Int, val end: Int, val offsets: IntArray?, val firstOffset: Int, val sourceLength: Int) {
        fun sourceOf(i: Int): Int = if (offsets == null) i - start + firstOffset else if (i - start < offsets.size) offsets[i - start] else sourceLength
        fun contentOf(source: Int): Int {
            if (offsets == null) return (start + source - firstOffset).coerceIn(start, end)
            var lo = 0; var hi = offsets.size
            while (lo < hi) { val m = (lo + hi) ushr 1; if (offsets[m] < source) lo = m + 1 else hi = m }
            return start + lo
        }
    }
    /** Whether a line would come out: text, a box, or an inline box with an edge. */
    val hasLines: Boolean = items.any { i -> when (i.kind) {
        InlineItem.Kind.TEXT, InlineItem.Kind.TAB, InlineItem.Kind.BREAK, InlineItem.Kind.ATOMIC -> true
        InlineItem.Kind.OPEN, InlineItem.Kind.CLOSE -> hasEdge(i)
        else -> false
    } }
    companion object {
        fun hasEdge(i: InlineItem): Boolean { val d = i.box.direction; val st = i.box.style; val open = i.kind == InlineItem.Kind.OPEN; val side = if (open) d.inlineStart else d.inlineEnd; return st.borderWidth(side) != 0 || st.hasPadding(side) || !st.margin(side).isZero }
    }
}

internal class InlineBuilder(private val engine: Engine, private val block: LayoutBox) {
    private val text = StringBuilder()
    private val items = ArrayList<InlineItem>()
    private val maps = HashMap<LayoutBox, InlineContent.TextMap>()
    /** Whether the last character is a space that swallows the next one. */
    private var afterSpace = true
    private var hasRtl = block.direction.isRtl
    private val base = block.css.word(P.UNICODE_BIDI)

    suspend fun build(): InlineContent {
        for (c in block.children) add(c, block)
        val t = text.toString()
        levels(t)
        val breaks = breaks(t)
        val split = split(t)
        return InlineContent(t, split, breaks, hasRtl, maps, engine.book.version, hyphens)
    }

    private fun item(kind: InlineItem.Kind, box: LayoutBox, parent: LayoutBox, from: Int = text.length): InlineItem = InlineItem(kind, box, from, text.length).also { it.parent = parent; items.add(it) }

    private suspend fun add(b: LayoutBox, parent: LayoutBox) {
        when {
            b.isText -> addText(b, parent)
            b.kind == BoxKind.BREAK -> { dropSpace(); val at = text.length; text.append('\n'); item(InlineItem.Kind.BREAK, b, parent, at); afterSpace = true }
            b.kind == BoxKind.WORD_BREAK -> { val at = text.length; text.append('\u200B'); item(InlineItem.Kind.OPPORTUNITY, b, parent, at) }
            b.style.isOutOfFlow -> item(InlineItem.Kind.ABSOLUTE, b, parent)
            b.style.isFloat -> item(InlineItem.Kind.FLOAT, b, parent)
            b.isAtomic -> { val at = text.length; text.append('\uFFFC'); item(InlineItem.Kind.ATOMIC, b, parent, at); afterSpace = false }
            b.kind == BoxKind.INLINE -> {
                item(InlineItem.Kind.OPEN, b, parent)
                val (start, end) = marks(b)
                control(start, b)
                engine.loop.nest { for (c in b.children) add(c, b) }
                control(end, b)
                item(InlineItem.Kind.CLOSE, b, parent)
            }
            else -> { dropSpace(); val at = text.length; text.append('\u2029'); item(InlineItem.Kind.BLOCK, b, parent, at); afterSpace = true }
        }
    }
    private fun control(c: String, b: LayoutBox) { if (c.isEmpty()) return; hasRtl = true; val at = text.length; text.append(c); item(InlineItem.Kind.CONTROL, b, b, at) }
    private fun marks(b: LayoutBox): Pair<String, String> { val rtl = b.direction.isRtl; return when (b.css.word(P.UNICODE_BIDI)) {
        "embed" -> (if (rtl) "\u202B" else "\u202A") to "\u202C"
        "bidi-override" -> (if (rtl) "\u202E" else "\u202D") to "\u202C"
        "isolate" -> (if (rtl) "\u2067" else "\u2066") to "\u2069"
        "plaintext" -> "\u2068" to "\u2069"
        "isolate-override" -> "\u2068" + (if (rtl) "\u202E" else "\u202D") to "\u202C\u2069"
        else -> "" to ""
    } }

    /** Takes back a space that collapses at the end of a line. */
    private fun dropSpace() {
        if (!afterSpace || text.isEmpty() || text.last() != ' ') return
        var i = items.size - 1
        while (i >= 0 && items[i].kind.let { it == InlineItem.Kind.OPEN || it == InlineItem.Kind.CLOSE || it == InlineItem.Kind.FLOAT || it == InlineItem.Kind.ABSOLUTE }) i--
        if (i < 0) return
        val last = items[i]
        if (last.kind != InlineItem.Kind.TEXT || last.end != text.length || last.parent.style.keepsSpaces) return
        text.setLength(text.length - 1)
        val shorter = if (last.end - 1 > last.start) InlineItem(last.kind, last.box, last.start, last.end - 1).also { it.parent = last.parent } else null
        maps[last.box]?.let { m -> maps[last.box] = InlineContent.TextMap(m.start, minOf(m.end, text.length), m.offsets, m.firstOffset, m.sourceLength) }
        val tail = items.subList(i + 1, items.size).map { x -> InlineItem(x.kind, x.box, text.length, text.length).also { it.parent = x.parent } }
        while (items.size > i) items.removeAt(items.size - 1)
        if (shorter != null) items.add(shorter)
        items.addAll(tail)
    }

    private fun addText(b: LayoutBox, parent: LayoutBox) {
        val st = b.style
        val source = b.text
        val (data, moved) = transform(source, b)
        val start = text.length
        val offsets = IntArray(data.length + 1)
        var n = 0
        var from = start
        fun put(c: Char, at: Int) { offsets[n++] = (if (moved != null) moved[at] else at) + b.textStart; text.append(c) }
        fun flush() { if (text.length > from) { item(InlineItem.Kind.TEXT, b, parent, from) }; from = text.length }
        var i = 0
        val keepsSpaces = st.keepsSpaces; val keepsLines = st.keepsLines
        while (i < data.length) {
            val c = data[i]
            if (c == '\n' || c == ' ' || c == '\t' || c == '\r' || c == '\u000C') {
                if (keepsSpaces && c != '\n') {
                    if (c == '\t') { flush(); put('\t', i); item(InlineItem.Kind.TAB, b, parent, from); from = text.length }
                    else put(if (c == ' ') ' ' else '\u200B', i)
                    afterSpace = false
                    i++; continue
                }
                if (c == '\n' && keepsLines) {
                    if (!keepsSpaces) { if (text.length > from && text.last() == ' ') { text.setLength(text.length - 1); n-- } else { flush(); dropSpaceBefore(); from = text.length } }
                    flush(); put('\n', i); item(InlineItem.Kind.BREAK, b, parent, from); from = text.length
                    afterSpace = true; i++
                    if (!keepsSpaces) while (i < data.length && (data[i] == ' ' || data[i] == '\t' || data[i] == '\r')) i++
                    continue
                }
                // A run of white space becomes one space, or nothing after another space or between two wide letters.
                val first = i
                var hasLine = false
                while (i < data.length) { val x = data[i]; if (x == '\n') { if (keepsLines) break; hasLine = true } else if (x != ' ' && x != '\t' && x != '\r' && x != '\u000C') break; i++ }
                if (i < data.length && data[i] == '\n' && keepsLines) continue
                if (hasLine && text.isNotEmpty() && i < data.length && isWide(text.last()) && isWide(data[i])) continue
                if (!afterSpace) { put(' ', first); afterSpace = true }
                continue
            }
            if (c.code >= 0x590 && !hasRtl && (FontBook.isRtlLetter(c.code) || c.code in 0xD802..0xD83B || c.code in 0x200E..0x200F || c.code in 0x202A..0x202E || c.code in 0x2066..0x2069)) hasRtl = true
            put(c, i)
            afterSpace = false
            i++
        }
        flush()
        val plain = moved == null && n == source.length
        maps[b] = InlineContent.TextMap(start, text.length, if (plain) null else offsets.copyOf(n), b.textStart, b.textStart + source.length)
    }
    private fun dropSpaceBefore() { dropSpace() }
    private fun isWide(c: Char) = c.code >= 0x1100 && !c.isSurrogate() && Characters.has(c.code, Characters.WIDE) && c.code !in 0x1100..0x11FF && c.code !in 0xAC00..0xD7FF && c.code !in 0x3130..0x318F

    /** `text-transform`, with the place that each letter came from when letters moved. */
    private fun transform(t: String, b: LayoutBox): Pair<String, IntArray?> {
        val security = b.css.word(P.WEBKIT_TEXT_SECURITY)
        if (security != "none") { val c = when (security) { "disc" -> '\u2022'; "circle" -> '\u25E6'; else -> '\u25A0' }; val out = StringBuilder(); val at = ArrayList<Int>(); var i = 0; while (i < t.length) { out.append(c); at.add(i); i = Characters.clusterEnd(t, i) }; at.add(t.length); return out.toString() to at.toIntArray() }
        val words = b.css[P.TEXT_TRANSFORM].spaceItems.mapNotNull { (it as? Keyword)?.name }
        if (words.isEmpty() || words[0] == "none") return t to null
        val language = engine.language(b)?.substringBefore('-')?.lowercase()
        val out = StringBuilder(t.length); val at = IntArray(t.length * 3 + 1)
        var starts = text.isEmpty() || text.last().let { !it.isLetterOrDigit() && it != '\'' && it != '\u2019' }
        val turkish = language == "tr" || language == "az"
        var i = 0
        while (i < t.length) {
            val c = t[i]
            var s = c.toString()
            for (w in words) s = when (w) {
                "uppercase" -> if (turkish && c == 'i') "\u0130" else if (language == "el") greek(t, i) else s.uppercase()
                "lowercase" -> if (turkish && c == 'I') "\u0131" else if (turkish && c == '\u0130') "i" else if (c == '\u03A3') (if (i > 0 && t[i - 1].isLetter() && (i + 1 >= t.length || !t[i + 1].isLetter())) "\u03C2" else "\u03C3") else s.lowercase()
                "capitalize" -> if (starts && c.isLetterOrDigit()) (if (turkish && c == 'i') "\u0130" else c.titlecase()) else s
                "full-width" -> when (c) { in '!'..'~' -> (c.code + 0xFEE0).toChar().toString(); ' ' -> "\u3000"; else -> s }
                "full-size-kana" -> SMALL_KANA.indexOf(c).let { if (it >= 0) LARGE_KANA[it].toString() else s }
                else -> s
            }
            starts = if (c.isLetterOrDigit()) false else if (c == '\'' || c == '\u2019' || c.category == CharCategory.NON_SPACING_MARK) starts else !c.isSurrogate()
            for (x in s) { at[out.length] = i; out.append(x) }
            i++
        }
        at[out.length] = t.length
        val r = out.toString()
        return if (r.length == t.length) r to null else r to at.copyOf(r.length + 1)
    }
    /** Greek capitals lose their accents. */
    private fun greek(t: String, i: Int): String = when (t[i]) {
        'ά', 'Ά' -> "Α"; 'έ', 'Έ' -> "Ε"; 'ή', 'Ή' -> if ((i == 0 || !t[i - 1].isLetter()) && (i + 1 >= t.length || !t[i + 1].isLetter())) "Ή" else "Η"
        'ί', 'Ί' -> "Ι"; 'ό', 'Ό' -> "Ο"; 'ύ', 'Ύ' -> "Υ"; 'ώ', 'Ώ' -> "Ω"; 'ΐ' -> "Ϊ"; 'ΰ' -> "Ϋ"
        'ι' -> if (i > 0 && t[i - 1] in "άέόύ") "Ϊ" else "Ι"; 'υ' -> if (i > 0 && t[i - 1] in "άέόή") "Ϋ" else "Υ"
        else -> t[i].uppercase()
    }

    // ---- Directions ----

    private var levelOf: ByteArray? = null
    private fun levels(t: String) {
        if (base == "bidi-override" || base == "isolate-override") hasRtl = true
        if (!hasRtl) return
        val out = ByteArray(t.length + 1)
        var from = 0
        while (from <= t.length) {
            var end = from
            while (end < t.length && t[end] != '\n' && t[end] != '\u2029') end++
            if (end > from) {
                val override = base == "bidi-override" || base == "isolate-override"
                val part = if (override) (if (block.direction.isRtl) "\u202E" else "\u202D") + t.substring(from, end) else t.substring(from, end)
                val cps = IntArray(part.length); val at = IntArray(part.length + 1); var n = 0; var i = 0
                while (i < part.length) { val c = Characters.codePoint(part, i); cps[n] = c; at[n++] = i; i += Characters.size(c) }
                at[n] = part.length
                val points = cps.copyOf(n)
                val para = if (base == "plaintext") Bidi.baseLevel(points) else if (block.direction.isRtl) 1 else 0
                val l = Bidi.resolveLevels(points, para)
                val shift = if (override) 1 else 0
                for (k in 0 until n) for (j in at[k] until at[k + 1]) if (j >= shift) out[from + j - shift] = l[k].toByte()
            }
            if (end < t.length) out[end] = if (block.direction.isRtl) 1 else 0
            from = end + 1
        }
        out[t.length] = if (block.direction.isRtl) 1 else 0
        levelOf = out
    }

    // ---- Breaks ----

    private fun breaks(t: String): BooleanArray {
        if (t.isEmpty()) return BooleanArray(1) { true }
        // The rule of each run of text, by its place.
        val starts = ArrayList<Int>(); val rules = ArrayList<LineBreaks.Rule>(); val boxes = ArrayList<LayoutBox>()
        for (i in items) if (i.end > i.start) { val b = if (i.kind == InlineItem.Kind.TEXT || i.kind == InlineItem.Kind.TAB) i.box else i.parent; starts.add(i.start); rules.add(rule(b)); boxes.add(b) }
        if (starts.isEmpty()) return BooleanArray(t.length + 1)
        var hint = 0
        fun index(at: Int): Int { if (starts[hint] > at) hint = 0; while (hint + 1 < starts.size && starts[hint + 1] <= at) hint++; return hint }
        val out = LineBreaks.find(t, { rules[index(it)] })
        // `white-space: nowrap` and `line-break: anywhere` belong to the box around both sides.
        for (i in 1 until t.length) {
            val b = boxes[index(i)]; val a = boxes[index(i - 1)]
            val r = rules[index(i - 1)]
            val wraps = if (a === b) a.style.wraps else if (t[i - 1] == ' ') a.style.wraps else a.style.wraps && b.style.wraps || common(a, b).style.wraps
            if (!wraps) { if (!(t[i - 1] == '\n')) out[i] = false; continue }
            if (r.strictness == 3 && rules[index(i)].strictness == 3 && !out[i]) out[i] = !(t[i - 1].isHighSurrogate()) && isCluster(t, i)
            if (a.style.collapse == "break-spaces" && t[i - 1] == ' ' && !out[i]) out[i] = true
            if (t[i - 1] == '\t') out[i] = true
            if (out[i] && t[i - 1] == '\u00AD' && a.css.word(P.HYPHENS) == "none") out[i] = false
        }
        // Words that the page lets be cut.
        for (i in items) if (i.kind == InlineItem.Kind.TEXT && i.box.css.word(P.HYPHENS) == "auto") hyphenate(t, i, out)
        return out
    }
    private fun isCluster(t: String, i: Int): Boolean { val c = Characters.of(Characters.codePoint(t, i)); val g = Characters.cluster(c); return !(g == Gb.EX || g == Gb.ZWJ || g == Gb.SM) && Characters.clusterEnd(t, i - if (i > 1 && t[i - 1].isLowSurrogate()) 2 else 1) == i }
    private fun common(a: LayoutBox, b: LayoutBox): LayoutBox {
        val up = HashSet<LayoutBox>(); var x: LayoutBox? = a.parent
        while (x != null) { up.add(x); if (x === block) break; x = x.parent }
        x = b.parent
        while (x != null) { if (x in up) return x; if (x === block) break; x = x.parent }
        return block
    }
    private fun rule(b: LayoutBox): LineBreaks.Rule {
        val s = b.css
        val language = engine.language(b)
        val cjk = language != null && (language.startsWith("ja") || language.startsWith("zh"))
        val strict = when (s.word(P.LINE_BREAK)) { "loose" -> 0; "strict" -> 2; "anywhere" -> 3; else -> 1 }
        val word = s.word(P.WORD_BREAK)
        return if (strict == 1 && !cjk && word == "normal") LineBreaks.Rule.DEFAULT else LineBreaks.Rule(strict, word == "break-all", word == "keep-all", cjk)
    }
    /** Marks of the places where [Hyphenator] cuts a word. They are kept apart from the usual breaks, because a hyphen shows there. */
    private fun hyphenate(t: String, i: InlineItem, out: BooleanArray) {
        val h = engine.hyphenator ?: return
        val language = engine.language(i.box) ?: return
        val limits = i.box.css[P.HYPHENATE_LIMIT_CHARS].spaceItems.map { (it as? NumberValue)?.value?.toInt() }
        val word = limits.getOrNull(0) ?: 5; val before = limits.getOrNull(1) ?: 2; val after = limits.getOrNull(2) ?: before
        var at = i.start
        while (at < i.end) {
            if (!t[at].isLetter()) { at++; continue }
            var end = at
            while (end < i.end && (t[end].isLetter() || t[end].category == CharCategory.NON_SPACING_MARK)) end++
            if (end - at >= word) for (p in h.points(t.substring(at, end), language)) if (p >= before && end - at - p >= after) { out[at + p] = true; hyphens.add(at + p) }
            at = end
        }
    }
    private val hyphens = HashSet<Int>()

    // ---- Runs of one font ----

    private fun split(t: String): List<InlineItem> {
        val out = ArrayList<InlineItem>(items.size)
        val levels = levelOf
        for (i in items) {
            if (i.kind != InlineItem.Kind.TEXT) {
                i.level = levels?.get(minOf(i.start, t.length))?.toInt() ?: 0
                if (i.kind == InlineItem.Kind.TAB) { i.pick = engine.book.font(i.box.css, engine.language(i.box)).let { f -> f.primary?.let { f.pick(it) } } }
                out.add(i); continue
            }
            val css = i.box.css
            val font = engine.book.font(css, engine.language(i.box))
            val letter = css[P.LETTER_SPACING].let { if (it == Keyword.NORMAL) 0.0 else Length.of(it).orZero(css.fontSize.units()).px }
            val word = css[P.WORD_SPACING].let { if (it == Keyword.NORMAL) 0.0 else Length.of(it).orZero(font.spaceWidth.units()).px }
            val vertical = i.parent.direction.mode
            val textOrientation = css.word(P.TEXT_ORIENTATION)
            val caps = css.word(P.FONT_VARIANT_CAPS)
            var at = i.start
            var from = at
            var pick: FontPick? = null; var level = -1; var turn = Orientation.HORIZONTAL
            fun flush(end: Int) {
                if (end <= from) return
                val r = InlineItem(InlineItem.Kind.TEXT, i.box, from, end)
                r.parent = i.parent; r.pick = pick; r.level = level; r.orientation = turn; r.letterSpace = letter; r.wordSpace = word
                val p = pick
                if (p != null) r.shape = font.shape(p, t.substring(from, end), r.isRtl, letter == 0.0 && css.word(P.FONT_VARIANT_LIGATURES) != "none")
                out.add(r)
                from = end
            }
            while (at < i.end) {
                val next = Characters.clusterEnd(t, at, i.end)
                val c = Characters.codePoint(t, at, i.end)
                val l = levels?.get(at)?.toInt() ?: 0
                var p = if (c == 0x200B || Characters.has(c, Characters.IGNORABLE)) pick ?: font.pick(' '.code) else if (pick != null && !pick.isHidden && (c == ' '.code || c == 0xA0) && pick.face.has(c) && font.quick(c)) pick else font.pick(c)
                if (p != null && next - at > Characters.size(c)) {
                    // All parts of a cluster come from one font when there is one.
                    var k = at + Characters.size(c); var fits = true
                    while (k < next) { val x = Characters.codePoint(t, k, next); if (!Characters.has(x, Characters.IGNORABLE) && !p!!.face.has(x)) fits = false; if (x == 0xFE0F) { engine.book.fallback(c, "emoji", 400, false)?.let { p = font.pick(it) } }; k += Characters.size(x) }
                    if (!fits) { k = at + Characters.size(c); val x = Characters.codePoint(t, k, next); font.pick(x)?.let { if (it.face.has(c) && it.face.has(x)) p = it } }
                }
                val o = if (!vertical.isVertical) Orientation.HORIZONTAL else if (vertical == WritingMode.SIDEWAYS_LR) Orientation.TURNED_LEFT else if (vertical == WritingMode.SIDEWAYS_RL || textOrientation == "sideways") Orientation.TURNED else if (textOrientation == "upright" || Characters.has(c, Characters.UPRIGHT)) Orientation.UPRIGHT else if (at > from && Characters.has(c, Characters.MARK)) turn else Orientation.TURNED
                if (p !== pick || l != level || o != turn) { flush(at); pick = p; level = l; turn = o }
                at = next
            }
            flush(i.end)
        }
        return out
    }

    private companion object {
        const val SMALL_KANA = "ぁぃぅぇぉゕゖっゃゅょゎァィゥェォヵヶッャュョヮ"
        const val LARGE_KANA = "あいうえおかけつやゆよわアイウエオカケツヤユヨワ"
    }
}

/** The width of the characters from [a] to [b] of a run, in pixels. The offsets count from the start of the run. */
internal fun InlineItem.advance(a: Int, b: Int): Double {
    val s = shape ?: return 0.0
    val p = pick!!
    var w = if (orientation == Orientation.UPRIGHT) upright(s, a, b) * p.size else (s.before[b] - s.before[a]) * p.size
    if (letterSpace != 0.0 || wordSpace != 0.0) for (i in a until b) if (s.isStart[i]) { val c = s.text[i]; if (c != '\u200B' && c != '\u00AD') w += letterSpace; if (wordSpace != 0.0 && (c == ' ' || c == '\u00A0')) w += wordSpace }
    return w
}
private fun upright(s: Shape, a: Int, b: Int): Double { var w = 0.0; for (i in s.starts.indices) if (s.starts[i] in a until b && s.advances[i] > 0) w += s.face.verticalAdvance(s.glyphs[i]); return w }
