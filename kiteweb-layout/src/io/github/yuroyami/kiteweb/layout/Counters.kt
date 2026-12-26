package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.base.TreeLoop
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*

/** Counts through the page and gives numbers and quotation marks their text (CSS Lists 3, 4). */
internal class Counters(private val styles: StyleTree, private val builder: BoxBuilder) {
    private class Entry(val parent: KiteElement?, val depth: Int, var value: Int)
    private val stacks = HashMap<String, ArrayList<Entry>>()
    private var quotes = 0
    private var usesTexts = false

    fun count(top: KiteElement) {
        stacks.clear(); quotes = 0
        class Open(val element: KiteElement, val children: List<KiteNode>, var at: Int, val names: List<String>)
        val stack = ArrayList<Open>()
        fun enter(e: KiteElement) {
            val css = (e.renderData as? StyleData)?.style ?: return
            if (css.word(P.DISPLAY) == "none") return
            val m = builder.memory(e)
            // Counters that this element makes live as long as its parent is open.
            apply(e, css, stack.lastOrNull()?.element, stack.size, css.word(P.DISPLAY).let { it == "list-item" })
            m.marker?.let { texts(it, css) }
            m.before?.let { pseudo(e, it, stack.size) }
            stack.add(Open(e, styles.flatChildren(e), 0, emptyList()))
        }
        enter(top)
        while (stack.isNotEmpty()) {
            val o = stack.last()
            if (o.at >= o.children.size) {
                builder.memory(o.element).after?.let { pseudo(o.element, it, stack.size - 1) }
                stack.removeAt(stack.size - 1)
                // What children made ends with their parent.
                for (s in stacks.values) while (s.isNotEmpty() && s.last().depth > stack.size) s.removeAt(s.size - 1)
                continue
            }
            val c = o.children[o.at++]
            if (c is KiteElement) enter(c)
        }
    }
    private fun pseudo(e: KiteElement, b: LayoutBox, depth: Int) {
        apply(e, b.css, e, depth + 1, b.style.isListItem)
        b.marker?.let { texts(it, b.css) }
        texts(b, b.css)
        for (s in stacks.values) while (s.isNotEmpty() && s.last().depth > depth + 1) s.removeAt(s.size - 1)
    }

    private fun pairs(v: CssValue, other: Int): List<Pair<String, Int>> {
        if (v == Keyword.NONE) return emptyList()
        val out = ArrayList<Pair<String, Int>>()
        for (x in v.spaceItems) if (x is NumberValue && out.isNotEmpty()) out[out.size - 1] = out.last().first to x.value.toInt() else out.add((if (x is FunctionValue) x.argument.toString() else if (x is Ident) x.name else x.toString()) to other)
        return out
    }
    private fun make(name: String, parent: KiteElement?, depth: Int, value: Int) {
        val s = stacks.getOrPut(name) { ArrayList() }
        // A sibling that made the same counter is over.
        if (s.isNotEmpty() && s.last().depth == depth && s.last().parent === parent) s.removeAt(s.size - 1)
        s.add(Entry(parent, depth, value))
    }
    private fun apply(e: KiteElement, css: ComputedStyle, parent: KiteElement?, depth: Int, isItem: Boolean) {
        for ((n, v) in pairs(css[P.COUNTER_RESET], 0)) make(n, parent, depth, v)
        val steps = pairs(css[P.COUNTER_INCREMENT], 1)
        for ((n, v) in steps) { val s = stacks[n]; if (s.isNullOrEmpty()) make(n, parent, depth, v) else s.last().value += v }
        if (isItem && steps.none { it.first == "list-item" }) { val s = stacks["list-item"]; if (s.isNullOrEmpty()) make("list-item", parent, depth, 1) else s.last().value++ }
        for ((n, v) in pairs(css[P.COUNTER_SET], 0)) { val s = stacks[n]; if (s.isNullOrEmpty()) make(n, parent, depth, v) else s.last().value = v }
    }

    /** Fills the texts below [b] that wait for a number. */
    private fun texts(b: LayoutBox, css: ComputedStyle) {
        for (c in b.children) {
            if (c.isAnonymous && c.pseudo == null) { texts(c, css); continue }
            val w = c.waits ?: continue
            val t = text(w, css, b.pseudo == "marker")
            if (t != c.text) { c.text = t; c.markDirty() }
        }
    }
    private fun text(w: CssValue, css: ComputedStyle, isMarker: Boolean): String {
        if (w is FunctionValue) {
            val a = w.arguments
            val name = a.getOrNull(0)?.let { (it as? Ident)?.name ?: it.toString() } ?: return ""
            val values = stacks[name]?.map { it.value } ?: emptyList()
            return when (w.name) {
                "counter" -> CounterText.of(styles, a.getOrNull(1) ?: DECIMAL, values.lastOrNull() ?: 0)
                "counters" -> (values.ifEmpty { listOf(0) }).joinToString((a.getOrNull(1) as? StringValue)?.text ?: "") { CounterText.of(styles, a.getOrNull(2) ?: DECIMAL, it) }
                "symbols" -> CounterText.marker(styles, w, stacks["list-item"]?.lastOrNull()?.value ?: 0)
                else -> ""
            }
        }
        val k = (w as? Keyword)?.name ?: (w as? Ident)?.name ?: return ""
        when (k) {
            "open-quote" -> return mark(css, quotes++, true)
            "close-quote" -> { if (quotes == 0) return ""; return mark(css, --quotes, false) }
            "no-open-quote" -> { quotes++; return "" }
            "no-close-quote" -> { if (quotes > 0) quotes--; return "" }
        }
        return if (isMarker) CounterText.marker(styles, w, stacks["list-item"]?.lastOrNull()?.value ?: 0) else ""
    }
    private fun mark(css: ComputedStyle, depth: Int, open: Boolean): String {
        val q = css[P.QUOTES]
        if (q == Keyword.NONE) return ""
        val list = if (q == Keyword.AUTO) QUOTES else q.spaceItems.mapNotNull { (it as? StringValue)?.text }
        if (list.size < 2) return ""
        return list[minOf(depth, list.size / 2 - 1) * 2 + if (open) 0 else 1]
    }
    private companion object { val DECIMAL = Keyword.of("decimal"); val QUOTES = listOf("\u201C", "\u201D", "\u2018", "\u2019") }
}

/** Numbers as text (CSS Counter Styles 3). */
internal object CounterText {
    private class Style(val system: String, val symbols: List<String>, val weights: List<Int> = emptyList(), val negative: Pair<String, String> = "-" to "", val prefix: String = "", val suffix: String = ". ", val range: List<IntRange>? = null, val pad: Int = 0, val padWith: String = "", val fallback: String = "decimal", val first: Int = 1)

    fun of(t: StyleTree, style: CssValue, n: Int): String = body(t, style, n)
    /** The text of a marker, with what stands before and after the number. */
    fun marker(t: StyleTree, style: CssValue, n: Int): String {
        val s = find(t, style) ?: DECIMAL
        return s.prefix + body(t, style, n) + s.suffix
    }
    private fun body(t: StyleTree, style: CssValue, n: Int): String {
        var s = find(t, style) ?: DECIMAL
        for (i in 0 until 8) {
            write(s, n)?.let { return it }
            s = find(t, Ident(s.fallback)) ?: DECIMAL
        }
        return n.toString()
    }
    private fun write(s: Style, n: Int): String? {
        val range = s.range ?: when (s.system) { "alphabetic", "symbolic" -> listOf(1..Int.MAX_VALUE); "additive" -> listOf(0..Int.MAX_VALUE); else -> null }
        if (range != null && range.none { n in it }) return null
        val k = s.symbols.size
        if (k == 0) return null
        val usesSign = n < 0 && s.system != "cyclic" && s.system != "fixed"
        var v = if (usesSign) -n.toLong() else n.toLong()
        val out: String = when (s.system) {
            "cyclic" -> s.symbols[(((v - 1) % k + k) % k).toInt()]
            "fixed" -> { val i = v - s.first; if (i < 0 || i >= k) return null; s.symbols[i.toInt()] }
            "symbolic" -> { val times = ((v + k - 1) / k); if (times > 60) return null; s.symbols[((v - 1) % k).toInt()].repeat(times.toInt()) }
            "alphabetic" -> { if (k < 2) return null; val b = ArrayList<String>(); while (v > 0) { v--; b.add(s.symbols[(v % k).toInt()]); v /= k }; b.asReversed().joinToString("") }
            "additive" -> { if (v == 0L) { val z = s.weights.indexOf(0); if (z < 0) return null; s.symbols[z] } else { val b = StringBuilder(); for (i in s.weights.indices) { val w = s.weights[i]; if (w <= 0) continue; val times = v / w; if (times > 200) return null; for (x in 0 until times) b.append(s.symbols[i]); v %= w }; if (v != 0L) return null; b.toString() } }
            "hebrew" -> hebrew(v.toInt())
            "cjk", "cjk-formal" -> cjk(v.toInt(), s)
            "ethiopic" -> ethiopic(v.toInt())
            else -> { if (k < 2) return null; if (v == 0L) s.symbols[0] else { val b = ArrayList<String>(); while (v > 0) { b.add(s.symbols[(v % k).toInt()]); v /= k }; b.asReversed().joinToString("") } }
        }
        val length = out.length + if (usesSign) s.negative.first.length + s.negative.second.length else 0
        val padded = if (length < s.pad) s.padWith.repeat(minOf(s.pad - length, 100)) + out else out
        return if (usesSign) s.negative.first + padded + s.negative.second else padded
    }

    private fun find(t: StyleTree, v: CssValue): Style? {
        if (v is StringValue) return Style("cyclic", listOf(v.text), suffix = "")
        if (v is FunctionValue && v.name == "symbols") { val items = v.argument!!.spaceItems; val system = (items[0] as? Keyword)?.name ?: (items[0] as? Ident)?.name ?: "symbolic"; return Style(system, items.filterIsInstance<StringValue>().map { it.text }, suffix = " ") }
        val name = (v as? Ident)?.name ?: (v as? Keyword)?.name ?: return null
        t.counterStyle(name)?.let { return custom(t, it, 0) }
        return known(name.lowercase())
    }
    private fun custom(t: StyleTree, r: DescriptorRule, depth: Int): Style? {
        fun values(d: String): List<io.github.yuroyami.kiteweb.base.CssToken>? = r.descriptors[d]?.filter { it.type != io.github.yuroyami.kiteweb.base.CssTokenType.SPACE }
        fun word(x: io.github.yuroyami.kiteweb.base.CssToken) = x.text
        val sys = values("system")
        var system = sys?.firstOrNull()?.text?.lowercase() ?: "symbolic"
        var base: Style? = null
        if (system == "extends") { val n = sys!!.getOrNull(1)?.text ?: "decimal"; if (depth > 16) return DECIMAL; base = t.counterStyle(n)?.let { custom(t, it, depth + 1) } ?: known(n.lowercase()) ?: DECIMAL; system = base.system }
        val symbols: List<String>; var weights = emptyList<Int>()
        if (base != null) { symbols = base.symbols; weights = base.weights }
        else if (system == "additive") { val a = values("additive-symbols") ?: return null; val w = a.filter { it.type == io.github.yuroyami.kiteweb.base.CssTokenType.NUMBER }.map { it.number.toInt() }; val s = a.filter { it.type == io.github.yuroyami.kiteweb.base.CssTokenType.STRING || it.type == io.github.yuroyami.kiteweb.base.CssTokenType.IDENT }.map(::word); if (w.size != s.size) return null; symbols = s; weights = w }
        else symbols = values("symbols")?.map(::word) ?: return null
        val neg = values("negative")?.map(::word)
        val range = values("range")?.let { l -> if (l.firstOrNull()?.text == "auto") null else l.filter { it.type != io.github.yuroyami.kiteweb.base.CssTokenType.COMMA }.map { if (it.text == "infinite") null else it.number.toInt() }.chunked(2).filter { it.size == 2 }.map { (it[0] ?: Int.MIN_VALUE)..(it[1] ?: Int.MAX_VALUE) } }
        val pad = values("pad")
        return Style(system, symbols, weights, if (neg != null) neg[0] to (neg.getOrNull(1) ?: "") else base?.negative ?: ("-" to ""), values("prefix")?.firstOrNull()?.text ?: base?.prefix ?: "", values("suffix")?.firstOrNull()?.text ?: base?.suffix ?: ". ",
            range ?: base?.range, pad?.firstOrNull { it.type == io.github.yuroyami.kiteweb.base.CssTokenType.NUMBER }?.number?.toInt() ?: base?.pad ?: 0, pad?.firstOrNull { it.type != io.github.yuroyami.kiteweb.base.CssTokenType.NUMBER }?.text ?: base?.padWith ?: "", values("fallback")?.firstOrNull()?.text ?: base?.fallback ?: "decimal", sys?.getOrNull(1)?.takeIf { it.type == io.github.yuroyami.kiteweb.base.CssTokenType.NUMBER }?.number?.toInt() ?: 1)
    }

    private fun digits(first: Int) = Style("numeric", List(10) { char(first + it) })
    private fun char(c: Int) = if (c < 0x10000) c.toChar().toString() else charArrayOf(((c - 0x10000 shr 10) + 0xD800).toChar(), ((c - 0x10000 and 0x3FF) + 0xDC00).toChar()).concatToString()
    private val DECIMAL = digits('0'.code)
    private fun letters(s: String, suffix: String = ". ") = Style("alphabetic", s.map { it.toString() }, suffix = suffix)
    private fun additive(s: String, range: List<IntRange>) = s.split(' ').map { it.split(':') }.let { l -> Style("additive", l.map { it[1] }, l.map { it[0].toInt() }, range = range) }
    private val cache = lazy { makeAll() }
    private fun known(n: String): Style? = cache.value[n]
    private fun makeAll(): Map<String, Style> {
        val m = HashMap<String, Style>()
        m["decimal"] = DECIMAL
        m["decimal-leading-zero"] = Style("numeric", DECIMAL.symbols, pad = 2, padWith = "0")
        m["disc"] = Style("cyclic", listOf("\u2022"), suffix = " "); m["circle"] = Style("cyclic", listOf("\u25E6"), suffix = " "); m["square"] = Style("cyclic", listOf("\u25AA"), suffix = " ")
        m["disclosure-open"] = Style("cyclic", listOf("\u25BE"), suffix = " "); m["disclosure-closed"] = Style("cyclic", listOf("\u25B8"), suffix = " ")
        m["none"] = Style("cyclic", listOf(""), suffix = "")
        val lower = letters("abcdefghijklmnopqrstuvwxyz"); m["lower-alpha"] = lower; m["lower-latin"] = lower
        val upper = letters("ABCDEFGHIJKLMNOPQRSTUVWXYZ"); m["upper-alpha"] = upper; m["upper-latin"] = upper
        m["lower-greek"] = letters("αβγδεζηθικλμνξοπρστυφχψω")
        m["lower-roman"] = additive("1000:m 900:cm 500:d 400:cd 100:c 90:xc 50:l 40:xl 10:x 9:ix 5:v 4:iv 1:i", listOf(1..3999))
        m["upper-roman"] = additive("1000:M 900:CM 500:D 400:CD 100:C 90:XC 50:L 40:XL 10:X 9:IX 5:V 4:IV 1:I", listOf(1..3999))
        for ((name, first) in listOf("arabic-indic" to 0x660, "bengali" to 0x9E6, "cambodian" to 0x17E0, "khmer" to 0x17E0, "devanagari" to 0x966, "gujarati" to 0xAE6, "gurmukhi" to 0xA66, "kannada" to 0xCE6, "lao" to 0xED0, "malayalam" to 0xD66, "mongolian" to 0x1810, "myanmar" to 0x1040, "oriya" to 0xB66, "persian" to 0x6F0, "tamil" to 0xBE6, "telugu" to 0xC66, "thai" to 0xE50, "tibetan" to 0xF20)) m[name] = digits(first)
        m["cjk-decimal"] = Style("numeric", "〇一二三四五六七八九".map { it.toString() }, suffix = "、", range = listOf(0..Int.MAX_VALUE))
        m["cjk-earthly-branch"] = Style("fixed", "子丑寅卯辰巳午未申酉戌亥".map { it.toString() }, suffix = "、", fallback = "cjk-decimal")
        m["cjk-heavenly-stem"] = Style("fixed", "甲乙丙丁戊己庚辛壬癸".map { it.toString() }, suffix = "、", fallback = "cjk-decimal")
        m["hiragana"] = letters("あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわゐゑをん", "、")
        m["hiragana-iroha"] = letters("いろはにほへとちりぬるをわかよたれそつねならむうゐのおくやまけふこえてあさきゆめみしゑひもせす", "、")
        m["katakana"] = letters("アイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロワヰヱヲン", "、")
        m["katakana-iroha"] = letters("イロハニホヘトチリヌルヲワカヨタレソツネナラムウヰノオクヤマケフコエテアサキユメミシヱヒモセス", "、")
        m["hangul"] = letters("가나다라마바사아자차카타파하"); m["hangul-consonant"] = letters("ㄱㄴㄷㄹㅁㅂㅅㅇㅈㅊㅋㅌㅍㅎ")
        val armenian = "9000:Ք 8000:Փ 7000:Ւ 6000:Ց 5000:Ր 4000:Տ 3000:Վ 2000:Ս 1000:Ռ 900:Ջ 800:Պ 700:Չ 600:Ո 500:Շ 400:Ն 300:Յ 200:Մ 100:Ճ 90:Ղ 80:Ձ 70:Հ 60:Կ 50:Ծ 40:Խ 30:Լ 20:Ի 10:Ժ 9:Թ 8:Ը 7:Է 6:Զ 5:Ե 4:Դ 3:Գ 2:Բ 1:Ա"
        m["armenian"] = additive(armenian, listOf(1..9999)); m["upper-armenian"] = m.getValue("armenian"); m["lower-armenian"] = additive(armenian.lowercase(), listOf(1..9999))
        m["georgian"] = additive("10000:ჵ 9000:ჰ 8000:ჯ 7000:ჴ 6000:ხ 5000:ჭ 4000:წ 3000:ძ 2000:ც 1000:ჩ 900:შ 800:ყ 700:ღ 600:ქ 500:ფ 400:ჳ 300:ტ 200:ს 100:რ 90:ჟ 80:პ 70:ო 60:ჲ 50:ნ 40:მ 30:ლ 20:კ 10:ი 9:თ 8:ჱ 7:ზ 6:ვ 5:ე 4:დ 3:გ 2:ბ 1:ა", listOf(1..19999))
        m["hebrew"] = Style("hebrew", listOf("א"), range = listOf(1..10999))
        m["ethiopic-numeric"] = Style("ethiopic", listOf("፩"), suffix = "/ ", range = listOf(1..Int.MAX_VALUE))
        fun east(d: String, u: String, minus: String, formal: Boolean, korean: Boolean = false) = Style(if (formal) "cjk-formal" else "cjk", (d + u).map { it.toString() }, negative = (if (korean) "$minus " else minus) to "", suffix = if (korean) ", " else "、", range = listOf(-9999..9999), fallback = "cjk-decimal")
        m["simp-chinese-informal"] = east("零一二三四五六七八九", "十百千", "负", false).also { m["cjk-ideographic"] = it }
        m["simp-chinese-formal"] = east("零壹贰叁肆伍陆柒捌玖", "拾佰仟", "负", true)
        m["trad-chinese-informal"] = east("零一二三四五六七八九", "十百千", "負", false).also { m["cjk-ideographic"] = it }
        m["trad-chinese-formal"] = east("零壹貳參肆伍陸柒捌玖", "拾佰仟", "負", true)
        m["japanese-informal"] = Style("cjk", "〇一二三四五六七八九十百千J".map { it.toString() }, negative = "マイナス" to "", suffix = "、", range = listOf(-9999..9999), fallback = "cjk-decimal")
        m["japanese-formal"] = Style("cjk-formal", "零壱弐参四伍六七八九拾百阡J".map { it.toString() }, negative = "マイナス" to "", suffix = "、", range = listOf(-9999..9999), fallback = "cjk-decimal")
        m["korean-hangul-formal"] = Style("cjk-formal", "영일이삼사오육칠팔구십백천J".map { it.toString() }, negative = "마이너스 " to "", suffix = ", ", range = listOf(-9999..9999))
        m["korean-hanja-informal"] = Style("cjk", "零一二三四五六七八九十百千J".map { it.toString() }, negative = "마이너스 " to "", suffix = ", ", range = listOf(-9999..9999))
        m["korean-hanja-formal"] = Style("cjk-formal", "零壹貳參四五六七八九拾百仟J".map { it.toString() }, negative = "마이너스 " to "", suffix = ", ", range = listOf(-9999..9999))
        return m
    }
    private fun cjk(n: Int, s: Style): String {
        if (n == 0) return s.symbols[0]
        // Japanese and Korean leave out the zeros, and all but the formal Chinese ones the one before ten.
        val dropsZero = s.symbols.size > 13
        val formal = s.system == "cjk-formal"
        val out = StringBuilder(); var gap = false
        for (p in 3 downTo 0) {
            val unit = intArrayOf(1, 10, 100, 1000)[p]
            val v = n / unit % 10
            if (v == 0) { if (out.isNotEmpty()) gap = true; continue }
            if (gap && !dropsZero) out.append(s.symbols[0])
            gap = false
            val hidesOne = v == 1 && p > 0 && !formal && (dropsZero || p == 1 && n in 10..19)
            if (!hidesOne) out.append(s.symbols[v])
            if (p > 0) out.append(s.symbols[9 + p])
        }
        return out.toString()
    }
    private fun hebrew(n: Int): String {
        val out = StringBuilder(); var v = n
        if (v >= 1000) { out.append(hebrew(v / 1000)).append('\u05F3'); v %= 1000 }
        while (v >= 400) { out.append('ת'); v -= 400 }
        if (v >= 100) { out.append("קרש"[v / 100 - 1]); v %= 100 }
        if (v == 15) return out.append("טו").toString(); if (v == 16) return out.append("טז").toString()
        if (v >= 10) { out.append("יכלמנסעפצ"[v / 10 - 1]); v %= 10 }
        if (v > 0) out.append("אבגדהוזחט"[v - 1])
        return out.toString()
    }
    private fun ethiopic(n: Int): String {
        if (n == 1) return "\u1369"
        val groups = ArrayList<Int>(); var v = n; while (v > 0) { groups.add(v % 100); v /= 100 }
        val out = StringBuilder()
        for (i in groups.indices.reversed()) {
            val g = groups[i]
            val isTop = i == groups.size - 1
            if (g != 0 && !(g == 1 && (isTop || i % 2 == 1))) { if (g >= 10) out.append((0x1372 + g / 10 - 1).toChar()); if (g % 10 > 0) out.append((0x1369 + g % 10 - 1).toChar()) }
            if (i > 0) if (i % 2 == 1) { if (g != 0) out.append('\u137B') } else out.append('\u137C')
        }
        return out.toString()
    }
}
