package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssTokenType
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** How shorthands give their parts away, and how parts become a shorthand again. */
@InternalKiteWebApi
public object Shorthands {
    private fun initial(id: Int) = Properties[id].initial
    private fun keyword(v: CssValue?, name: String) = v != null && v.isKeyword(name)

    /** One value for each longhand, or null. */
    internal fun parse(p: Property, m: Matcher): List<CssValue>? {
        val ids = p.longhands
        val first = Properties[ids[0]]
        fun one(i: Int, at: Int): Pair<Int, CssValue>? {
            val q = Properties[ids[i]]
            m.quirkLengths = q.quirkLengths && m.context.quirks
            m.quirkColors = q.quirkColors && m.context.quirks
            var r = m.prefix(q.grammar, at)
            if (r == null && m.quirkColors) r = m.tokens.getOrNull(at)?.let { t -> Types.quirkColor(t)?.let { at + 1 to it } }
            return r?.let { it.first to Normal.of(q.name, it.second) }
        }
        val n = m.tokens.size
        return when (p.kind) {
            "sides" -> { val v = sequence(4, n) { one(0, it) } ?: return null; List(4) { v[side(it, v.size)] } }
            "pair" -> { val v = sequence(2, n) { one(0, it) } ?: return null; listOf(v[0], v.last()) }
            "same" -> { val v = one(0, 0)?.takeIf { it.first == n } ?: return null; ids.map { v.second } }
            "place" -> {
                val a = one(0, 0) ?: return null
                if (a.first == n) {
                    // A baseline has no meaning for justify-content, so it becomes start there.
                    val second = if (p.name == "place-content" && a.second.toString().endsWith("baseline")) Keyword.of("start") else if (one(1, 0)?.first == n) a.second else return null
                    listOf(a.second, second)
                } else { val b = one(1, a.first) ?: return null; if (b.first == n) listOf(a.second, b.second) else null }
            }
            "any" -> any(ids, m)
            "border" -> {
                val k = ids.size.let { if (it == 17) 4 else 2 }
                val v = any(intArrayOf(ids[0], ids[k], ids[2 * k]), m) ?: return null
                List(ids.size) { if (it < 3 * k) v[it / k] else initial(ids[it]) }
            }
            "radius" -> {
                val v = m.whole(Properties.rule("border-radius"))?.spaceItems ?: return null
                val slash = v.indexOf(Slash)
                val a = if (slash < 0) v else v.subList(0, slash)
                val b = if (slash < 0) v else v.subList(slash + 1, v.size)
                List(4) { val x = a[side(it, a.size)]; val y = b[side(it, b.size)]; if (x == y) x else ListValue(listOf(x, y), ' ') }
            }
            "border-image" -> borderImage(ids, m)
            "background-position" -> {
                val v = m.whole(BG_POSITIONS) ?: return null
                val xy = v.commaItems.map { axes(it) }
                listOf(ListValue.commas(xy.map { it.first }), ListValue.commas(xy.map { it.second }))
            }
            "background", "mask" -> layers(p, m)
            "animation" -> animation(p, m)
            "list-style" -> listStyle(ids, m)
            "white-space" -> when (m.tokens.singleOrNull()?.takeIf { it.type == CssTokenType.IDENT }?.text?.lowercase()) {
                "normal" -> listOf(Keyword.of("collapse"), Keyword.of("wrap"))
                "pre" -> listOf(Keyword.of("preserve"), Keyword.of("nowrap"))
                "pre-wrap", "-moz-pre-wrap" -> listOf(Keyword.of("preserve"), Keyword.of("wrap"))
                "pre-line" -> listOf(Keyword.of("preserve-breaks"), Keyword.of("wrap"))
                else -> any(ids, m)
            }
            "text-box" -> if (n == 1 && m.tokens[0].isIdent("normal")) listOf(Keyword.NONE, Keyword.AUTO) else {
                val v = any(ids, m) ?: return null
                // An edge alone trims both sides.
                if (n > 0 && any(intArrayOf(ids[1]), m) != null && v[0].isKeyword("none") && !m.tokens.any { it.isIdent("none") }) listOf(Keyword.of("trim-both"), v[1]) else v
            }
            "flex" -> flex(m)
            "grid-lines" -> gridLines(ids, m)
            "grid-template" -> gridTemplate(m)
            "grid" -> grid(m)
            "container" -> {
                val a = one(0, 0) ?: return null
                if (a.first == n) listOf(a.second, Keyword.NORMAL)
                else { if (!m.tokens[a.first].isDelim('/')) return null; val b = one(1, a.first + 1) ?: return null; if (b.first == n) listOf(a.second, b.second) else null }
            }
            "font-synthesis" -> {
                if (n == 1 && m.tokens[0].isIdent("none")) return List(3) { Keyword.NONE }
                val v = m.whole(SYNTHESIS)?.spaceItems ?: return null
                SYNTHESIS_WORDS.map { w -> if (v.any { it.isKeyword(w) }) Keyword.AUTO else Keyword.NONE }
            }
            "font-variant" -> fontVariant(ids, m)
            "font" -> font(p, m)
            "offset" -> offset(ids, m)
            else -> { check(first.id >= 0); null }
        }
    }

    private fun side(i: Int, size: Int) = when (size) { 1 -> 0; 2 -> i % 2; 3 -> if (i == 3) 1 else i; else -> i }
    private inline fun sequence(max: Int, n: Int, one: (Int) -> Pair<Int, CssValue>?): List<CssValue>? {
        val out = ArrayList<CssValue>()
        var at = 0
        while (at < n) { if (out.size == max) return null; val r = one(at) ?: return null; out.add(r.second); at = r.first }
        return out
    }

    /** Longhands in any order, each at most once. The earlier one in the table takes what fits several. */
    private fun any(ids: IntArray, m: Matcher, from: Int = 0, to: Int = m.tokens.size, item: Boolean = false, all: Boolean = true): List<CssValue>? {
        val found = arrayOfNulls<CssValue>(ids.size)
        var at = from
        while (at < to) {
            var hit = false
            for (i in ids.indices) if (found[i] == null) {
                val q = Properties[ids[i]]
                m.quirkLengths = q.quirkLengths && m.context.quirks; m.quirkColors = q.quirkColors && m.context.quirks
                val r = m.prefix(if (item) q.item else q.grammar, at) ?: (if (m.quirkColors) Types.quirkColor(m.tokens[at])?.let { at + 1 to it } else null) ?: continue
                if (r.first > to) continue
                found[i] = Normal.of(q.name, r.second); at = r.first; hit = true
                break
            }
            if (!hit) return null
        }
        if (all && at == from) return null
        return ids.indices.map { found[it] ?: single(initial(ids[it])) }
    }
    private fun single(v: CssValue) = v.commaItems[0]

    private fun borderImage(ids: IntArray, m: Matcher): List<CssValue>? {
        val v = arrayOfNulls<CssValue>(5)
        var at = 0
        val n = m.tokens.size
        if (n == 0) return null
        while (at < n) {
            val source = if (v[0] == null) m.prefix(Properties[ids[0]].grammar, at) else null
            if (source != null) { v[0] = source.second; at = source.first; continue }
            val slice = if (v[1] == null) m.prefix(Properties[ids[1]].grammar, at) else null
            if (slice != null) {
                v[1] = Normal.of("border-image-slice", slice.second); at = slice.first
                if (at < n && m.tokens[at].isDelim('/')) {
                    val width = m.prefix(Properties[ids[2]].grammar, ++at)
                    if (width != null) { v[2] = Normal.of("border-image-width", width.second); at = width.first }
                    if (at < n && m.tokens[at].isDelim('/')) { val o = m.prefix(Properties[ids[3]].grammar, ++at) ?: return null; v[3] = Normal.of("border-image-outset", o.second); at = o.first } else if (width == null) return null
                }
                continue
            }
            val repeat = (if (v[4] == null) m.prefix(Properties[ids[4]].grammar, at) else null) ?: return null
            v[4] = Normal.of("border-image-repeat", repeat.second); at = repeat.first
        }
        return List(5) { v[it] ?: initial(ids[it]) }
    }

    private val BG_POSITIONS by lazy { Properties.grammar("<bg-position>#") }
    private val BG_POSITION by lazy { Properties.rule("bg-position") }
    private val CENTER = Keyword.of("center")

    /** Splits a position into its horizontal and its vertical part. */
    private fun axes(v: CssValue): Pair<CssValue, CssValue> {
        val all = v.spaceItems
        if (all.size == 1) return if (all[0].isKeyword("top") || all[0].isKeyword("bottom")) CENTER to all[0] else all[0] to CENTER
        if (all.size == 2 && !(all[1].isKeyword("top") || all[1].isKeyword("bottom")) && (all[0].isKeyword("left") || all[0].isKeyword("right")) && !all[1].isKeyword("center")) return all[0] to all[1]
        if (all.size == 2) return all[0] to all[1]
        val y = all.indexOfFirst { it.isKeyword("top") || it.isKeyword("bottom") }.let { if (it >= 0) it else if (all[0].isKeyword("center")) 1 else all.indexOfLast { x -> x.isKeyword("center") } }
        return ListValue.spaces(all.subList(0, y)) to ListValue.spaces(all.subList(y, all.size))
    }

    /** `background` and `mask`: a list of layers. */
    private fun layers(p: Property, m: Matcher): List<CssValue>? {
        val isMask = p.name == "mask"
        val ids = p.longhands
        val columns = List(ids.size) { ArrayList<CssValue>() }
        fun at(name: String) = ids.indexOfFirst { Properties[it].name == name }
        val prefix = p.name
        val size = at("$prefix-size"); val repeat = at("$prefix-repeat"); val origin = at("$prefix-origin"); val clip = at("$prefix-clip")
        var from = 0
        val t = m.tokens
        var color: CssValue? = null
        while (true) {
            val end = (from until t.size).firstOrNull { t[it].type == CssTokenType.COMMA } ?: t.size
            if (from == end) return null
            val v = arrayOfNulls<CssValue>(ids.size)
            var i = from
            var boxes = 0
            while (i < end) {
                var r = if (v[0] == null) m.prefix(Properties[ids[0]].item, i) else null
                if (r != null) { v[0] = r.second; i = r.first; continue }
                if (v[1] == null) {
                    r = m.prefix(if (isMask) Properties[ids[1]].item else BG_POSITION, i)
                    if (r != null) {
                        if (isMask) v[1] = Normal.of("mask-position", r.second) else { val (x, y) = axes(r.second); v[1] = x; v[2] = y }
                        i = r.first
                        if (i < end && t[i].isDelim('/')) { val s = m.prefix(Properties[ids[size]].item, i + 1) ?: return null; v[size] = Normal.of("background-size", s.second); i = s.first }
                        continue
                    }
                }
                if (v[repeat] == null) { r = m.prefix(Properties[ids[repeat]].item, i); if (r != null) { v[repeat] = Normal.of("background-repeat", r.second); i = r.first; continue } }
                var hit = false
                for (k in ids.indices) if (k > 1 && k != size && k != repeat && k != origin && k != clip && v[k] == null && Properties[ids[k]].name != "background-color" && !(k == 2 && !isMask)) {
                    r = m.prefix(Properties[ids[k]].item, i)
                    if (r != null) { v[k] = r.second; i = r.first; hit = true; break }
                }
                if (hit) continue
                r = m.prefix(Properties[ids[clip]].item, i)
                if (r != null && boxes < 2) {
                    // One box is for both, the second one is for the clip.
                    val isOrigin = m.prefix(Properties[ids[origin]].item, i) != null
                    if (boxes == 0) { if (isOrigin) v[origin] = r.second; v[clip] = r.second } else if (v[origin] == null) { if (!isOrigin) return null; v[origin] = r.second } else v[clip] = r.second
                    boxes++; i = r.first; continue
                }
                if (!isMask && end == t.size && color == null) {
                    m.quirkColors = false
                    r = m.prefix(COLOR, i)
                    if (r != null) { color = r.second; i = r.first; continue }
                }
                return null
            }
            for (k in ids.indices) if (Properties[ids[k]].name != "background-color") columns[k].add(v[k] ?: single(initial(ids[k])))
            if (end == t.size) break
            from = end + 1
        }
        return ids.indices.map { if (Properties[ids[it]].name == "background-color") color ?: initial(ids[it]) else ListValue.commas(columns[it]) }
    }
    private val COLOR by lazy { Properties.grammar("<color>") }

    private fun animation(p: Property, m: Matcher): List<CssValue>? {
        val ids = p.longhands
        val columns = List(ids.size) { ArrayList<CssValue>() }
        // A name fits almost every word, so it is tried last.
        val first = if (p.name == "transition") 1 else 0
        val order = IntArray(ids.size) { ids[(it + first) % ids.size] }
        var from = 0
        while (true) {
            val end = (from until m.tokens.size).firstOrNull { m.tokens[it].type == CssTokenType.COMMA } ?: m.tokens.size
            val part = any(order, m, from, end, item = true) ?: return null
            part.forEachIndexed { i, v -> columns[(i + first) % ids.size].add(v) }
            if (end == m.tokens.size) break
            from = end + 1
        }
        // `none` is no property among others.
        if (p.name == "transition" && columns[0].size > 1 && columns[0].any { it.isKeyword("none") }) return null
        return columns.map { ListValue.commas(it) }
    }

    /** `none` may mean the image, the type, or both. */
    private fun listStyle(ids: IntArray, m: Matcher): List<CssValue>? {
        val nones = m.tokens.count { it.isIdent("none") }
        if (nones == 0) return any(ids, m)
        if (nones > 2) return null
        val rest = m.tokens.filter { !it.isIdent("none") }
        val v = if (rest.isEmpty()) ids.map { initial(it) } else any(ids, Matcher(rest, m.context)) ?: return null
        val image = v[1] != initial(ids[1]); val type = rest.isNotEmpty() && any(intArrayOf(ids[0], ids[1]), Matcher(rest, m.context)) == null
        if (image && type || nones == 2 && (image || type)) return null
        return listOf(v[0], v[1], if (type) v[2] else Keyword.NONE)
    }

    private fun flex(m: Matcher): List<CssValue>? {
        val t = m.tokens
        if (t.size == 1 && t[0].isIdent("none")) return listOf(NumberValue.ZERO, NumberValue.ZERO, Keyword.AUTO)
        if (t.size > 3) return null
        val number = Properties["flex-grow"]!!.grammar
        val width = Properties["flex-basis"]!!.grammar
        var grow: CssValue? = null; var shrink: CssValue? = null; var basis: CssValue? = null
        var at = 0
        while (at < t.size) {
            val a = m.prefix(number, at)
            if (a != null && grow == null) {
                grow = a.second; at = a.first
                val b = m.prefix(number, at)
                if (b != null) { shrink = b.second; at = b.first }
                continue
            }
            val w = m.prefix(width, at)
            if (w == null || basis != null) return null
            basis = w.second; at = w.first
        }
        return listOf(grow ?: NumberValue.ONE, shrink ?: NumberValue.ONE, basis ?: if (grow != null) Percentage(0.0) else Keyword.AUTO)
    }

    private fun gridLines(ids: IntArray, m: Matcher): List<CssValue>? {
        val line = Properties[ids[0]].grammar
        val v = ArrayList<CssValue>()
        var at = 0
        while (true) {
            val r = m.prefix(line, at) ?: return null
            v.add(Normal.of("grid-row-start", r.second)); at = r.first
            if (at == m.tokens.size) break
            if (!m.tokens[at].isDelim('/') || v.size == ids.size) return null
            at++
        }
        // A name goes on to the lines that are not given.
        fun copy(from: CssValue) = if (from is Ident) from else Keyword.AUTO
        if (ids.size == 2) return listOf(v[0], v.getOrNull(1) ?: copy(v[0]))
        val column = v.getOrNull(1) ?: copy(v[0])
        return listOf(v[0], column, v.getOrNull(2) ?: copy(v[0]), v.getOrNull(3) ?: copy(column))
    }

    private val TRACK by lazy { Properties.rule("track-size") }
    private val NAMES by lazy { Properties.rule("line-names") }
    private val EXPLICIT by lazy { Properties.rule("explicit-track-list") }

    private fun gridTemplate(m: Matcher): List<CssValue>? {
        val t = m.tokens
        val n = t.size
        if (n == 1 && t[0].isIdent("none")) return List(3) { Keyword.NONE }
        val rowsGrammar = Properties["grid-template-rows"]!!.grammar
        if (t.none { it.type == CssTokenType.STRING }) {
            val a = m.prefix(rowsGrammar, 0) ?: return null
            if (a.first >= n || !t[a.first].isDelim('/')) return null
            val b = m.prefix(rowsGrammar, a.first + 1) ?: return null
            return if (b.first == n) listOf(a.second, b.second, Keyword.NONE) else null
        }
        val rows = ArrayList<CssValue>()
        val areas = ArrayList<CssValue>()
        var names = ArrayList<String>()
        fun lines(at: Int): Int { val r = m.prefix(NAMES, at) ?: return at; names.addAll((r.second as LineNames).names); return r.first }
        fun flush() { if (names.isNotEmpty()) { rows.add(LineNames(names)); names = ArrayList() } }
        var at = 0
        while (at < n && !t[at].isDelim('/')) {
            at = lines(at)
            if (at >= n || t[at].type != CssTokenType.STRING) return null
            flush()
            areas.add(StringValue(t[at++].text))
            val size = if (at < n) m.prefix(TRACK, at) else null
            rows.add(size?.second ?: Keyword.AUTO)
            if (size != null) at = size.first
            if (at < n) at = lines(at)
        }
        flush()
        val area = areas(ListValue.spaces(areas)) ?: return null
        val columns = if (at < n) { val r = m.prefix(EXPLICIT, at + 1) ?: return null; if (r.first != n) return null; r.second } else Keyword.NONE
        return listOf(ListValue.spaces(rows), columns, area)
    }

    /** Checks that the names in the strings form rectangles, and writes them with single spaces. */
    internal fun areas(v: CssValue): CssValue? {
        if (v is Keyword) return v
        val rows = v.spaceItems.map { r -> cells((r as StringValue).text) ?: return null }
        if (rows.any { it.size != rows[0].size || it.isEmpty() }) return null
        val done = HashSet<String>()
        for (y in rows.indices) for (x in rows[y].indices) {
            val name = rows[y][x]
            if (name == "." || !done.add(name)) continue
            var right = x; while (right + 1 < rows[y].size && rows[y][right + 1] == name) right++
            var bottom = y; while (bottom + 1 < rows.size && rows[bottom + 1][x] == name) bottom++
            for (y2 in rows.indices) for (x2 in rows[y2].indices) if ((rows[y2][x2] == name) != (y2 in y..bottom && x2 in x..right)) return null
        }
        return ListValue.spaces(rows.map { StringValue(it.joinToString(" ")) })
    }
    private fun cells(text: String): List<String>? {
        val out = ArrayList<String>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == ' ' || c == '\t' || c == '\n' -> i++
                c == '.' -> { while (i < text.length && text[i] == '.') i++; out.add(".") }
                c.isLetterOrDigit() || c == '-' || c == '_' || c.code >= 128 -> { val from = i; while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '-' || text[i] == '_' || text[i].code >= 128)) i++; out.add(text.substring(from, i)) }
                else -> return null
            }
        }
        return out
    }

    private fun grid(m: Matcher): List<CssValue>? {
        val initial = listOf(Keyword.of("row"), Keyword.AUTO, Keyword.AUTO)
        val t = m.tokens
        if (t.none { it.isIdent("auto-flow") }) return gridTemplate(m)?.plus(initial)
        val slash = t.indexOfFirst { it.isDelim('/') }
        if (slash < 0) return null
        val rows = Properties["grid-template-rows"]!!.grammar
        val auto = Properties["grid-auto-rows"]!!.grammar
        fun flow(from: Int, to: Int): Pair<Boolean, CssValue>? {
            var i = from; var dense = false; var seen = false
            while (i < to) { if (t[i].isIdent("dense") && !dense) dense = true else if (t[i].isIdent("auto-flow") && !seen) seen = true else break; i++ }
            if (!seen) return null
            if (i == to) return dense to Keyword.AUTO
            val r = m.prefix(auto, i) ?: return null
            return if (r.first == to) dense to r.second else null
        }
        fun direction(name: String, dense: Boolean): CssValue = if (!dense) Keyword.of(name) else if (name == "row") Keyword.of("dense") else ListValue(listOf(Keyword.of(name), Keyword.of("dense")), ' ')
        val left = flow(0, slash)
        if (left != null) {
            val c = m.prefix(rows, slash + 1)?.takeIf { it.first == t.size } ?: return null
            return listOf(Keyword.NONE, c.second, Keyword.NONE, direction("row", left.first), left.second, Keyword.AUTO)
        }
        val r = m.prefix(rows, 0)?.takeIf { it.first == slash } ?: return null
        val right = flow(slash + 1, t.size) ?: return null
        return listOf(r.second, Keyword.NONE, Keyword.NONE, direction("column", right.first), Keyword.AUTO, right.second)
    }

    private val SYNTHESIS by lazy { Properties.grammar("weight || style || small-caps") }
    private val SYNTHESIS_WORDS = listOf("weight", "style", "small-caps")

    private fun fontVariant(ids: IntArray, m: Matcher): List<CssValue>? {
        if (m.tokens.size == 1 && m.tokens[0].isIdent("normal")) return ids.map { initial(it) }
        if (m.tokens.size == 1 && m.tokens[0].isIdent("none")) return listOf(Keyword.NONE) + ids.drop(1).map { initial(it) }
        if (m.tokens.any { it.isIdent("normal") || it.isIdent("none") }) return null
        // The words of one longhand may stand apart, so each is sorted to its longhand first.
        val sorted = List(ids.size) { ArrayList<io.github.yuroyami.kiteweb.base.CssToken>() }
        for (t in m.tokens) sorted[ids.indices.firstOrNull { Matcher(listOf(t), m.context).whole(Properties[ids[it]].grammar) != null } ?: return null].add(t)
        return ids.indices.map { i -> if (sorted[i].isEmpty()) initial(ids[i]) else Matcher(sorted[i], m.context).whole(Properties[ids[i]].grammar) ?: return null }
    }

    private val STRETCH = setOf("ultra-condensed", "extra-condensed", "condensed", "semi-condensed", "semi-expanded", "expanded", "extra-expanded", "ultra-expanded")
    private val SYSTEM_FONTS = setOf("caption", "icon", "menu", "message-box", "small-caption", "status-bar")
    private fun font(p: Property, m: Matcher): List<CssValue>? {
        val ids = p.longhands
        val v = HashMap<String, CssValue>()
        val t = m.tokens
        fun result() = ids.map { v[Properties[it].name] ?: initial(it) }
        if (t.size == 1 && t[0].type == CssTokenType.IDENT && t[0].text.lowercase() in SYSTEM_FONTS) {
            v["font-size"] = Dimension.px(if (t[0].text.lowercase() == "small-caption") 11.0 else 13.333333333333334); v["font-family"] = Keyword.of("system-ui")
            return result()
        }
        var at = 0
        var normals = 0
        while (at < t.size && at < 5) {
            if (t[at].isIdent("normal")) { if (++normals > 4) return null; at++; continue }
            if (t[at].isIdent("small-caps") && "font-variant-caps" !in v) { v["font-variant-caps"] = Keyword.of("small-caps"); at++; continue }
            if (t[at].type == CssTokenType.IDENT && t[at].text.lowercase() in STRETCH && "font-stretch" !in v) { v["font-stretch"] = Keyword.of(t[at].text.lowercase()); at++; continue }
            var hit = false
            for (name in listOf("font-style", "font-weight")) if (name !in v) {
                val r = m.prefix(Properties[name]!!.grammar, at) ?: continue
                v[name] = Normal.of(name, r.second); at = r.first; hit = true; break
            }
            if (!hit) break
        }
        if (normals + v.size > 4) return null
        // The quirk of lengths without a unit does not reach into this shorthand.
        m.quirkLengths = false
        val size = m.prefix(Properties["font-size"]!!.grammar, at) ?: return null
        v["font-size"] = size.second; at = size.first
        if (at < t.size && t[at].isDelim('/')) { val h = m.prefix(Properties["line-height"]!!.grammar, at + 1) ?: return null; v["line-height"] = h.second; at = h.first }
        val family = (if (at < t.size) m.prefix(Properties["font-family"]!!.grammar, at) else null) ?: return null
        if (family.first != t.size) return null
        v["font-family"] = family.second
        return result()
    }

    private fun offset(ids: IntArray, m: Matcher): List<CssValue>? {
        val t = m.tokens
        val slash = t.indexOfFirst { it.isDelim('/') }
        val end = if (slash < 0) t.size else slash
        val v = Array(5) { initial(ids[it]) }
        var at = 0
        m.prefix(Properties[ids[0]].grammar, 0)?.takeIf { it.first <= end }?.let { v[0] = Normal.of("offset-position", it.second); at = it.first }
        if (at < end) {
            val path = m.prefix(Properties[ids[1]].grammar, at) ?: return null
            v[1] = path.second; at = path.first
            if (at < end) { val rest = any(intArrayOf(ids[2], ids[3]), m, at, end) ?: return null; v[2] = rest[0]; v[3] = rest[1] }
        }
        if (end == 0) return null
        if (slash >= 0) { val a = m.prefix(Properties[ids[4]].grammar, slash + 1)?.takeIf { it.first == t.size } ?: return null; v[4] = Normal.of("offset-anchor", a.second) }
        return v.toList()
    }

    // ---- Writing ----

    /** The text of the shorthand [p] when its longhands have [values], or an empty text when no short form can say it. */
    public fun write(p: Property, values: List<CssValue>): String {
        val ids = p.longhands
        values.firstOrNull { it is TokenValue && it.shorthand >= 0 }?.let { v ->
            v as TokenValue
            return if (v.shorthand == p.id && values.all { it === v || it == v }) v.text else ""
        }
        if (values.any { it is TokenValue }) return ""
        if (values.any { it is WideKeyword }) return if (values.all { it == values[0] }) values[0].toString() else ""
        fun isInitial(i: Int) = values[i] == initial(ids[i])
        fun text(vararg v: CssValue) = v.joinToString(" ")
        return when (p.kind) {
            "all" -> ""
            "sides" -> Normal.collapse(ListValue(values, ' ')).toString()
            "pair", "place" -> if (values[0] == values[1]) values[0].toString() else text(values[0], values[1])
            "same" -> if (values.all { it == values[0] }) values[0].toString() else ""
            "any" -> writeAny(p, ids, values)
            "border" -> {
                val k = if (ids.size == 17) 4 else 2
                for (part in 0..2) for (i in 1 until k) if (values[part * k + i] != values[part * k]) return ""
                for (i in 3 * k until ids.size) if (!isInitial(i)) return ""
                writeAny(p, intArrayOf(ids[0], ids[k], ids[2 * k]), listOf(values[0], values[k], values[2 * k]))
            }
            "radius" -> {
                val a = values.map { it.spaceItems[0] }; val b = values.map { it.spaceItems.last() }
                val x = Normal.collapse(ListValue(a, ' ')).toString()
                if (a == b) x else x + " / " + Normal.collapse(ListValue(b, ' '))
            }
            "border-image" -> {
                val out = ArrayList<String>()
                if (!isInitial(0)) out.add(values[0].toString())
                if (!isInitial(1) || !isInitial(2) || !isInitial(3)) out.add(values[1].toString() + (if (!isInitial(2) || !isInitial(3)) (if (isInitial(2)) " /" else " / " + values[2]) else "") + (if (!isInitial(3)) " / " + values[3] else ""))
                if (!isInitial(4)) out.add(values[4].toString())
                if (out.isEmpty()) "none" else out.joinToString(" ")
            }
            "background-position" -> {
                val x = values[0].commaItems; val y = values[1].commaItems
                if (x.size != y.size) "" else x.indices.joinToString(", ") { positionText(x[it], y[it]) }
            }
            "background", "mask" -> writeLayers(p, values)
            "animation" -> {
                val columns = values.map { it.commaItems }
                val n = columns[0].size
                if (columns.any { it.size != n }) return ""
                (0 until n).joinToString(", ") { i ->
                    val part = columns.map { it[i] }
                    val shown = part.indices.filter { part[it] != single(initial(ids[it])) || p.name == "animation" && it == 0 && part[2] != single(initial(ids[2])) || p.name == "transition" && it == 1 && part[3] != single(initial(ids[3])) }
                    if (shown.isEmpty()) (if (p.name == "animation") "none" else "all") else shown.joinToString(" ") { part[it].toString() }
                }
            }
            "list-style" -> {
                val shown = values.indices.filter { !isInitial(it) }
                if (shown.isEmpty()) values[0].toString() else shown.joinToString(" ") { values[it].toString() }
            }
            "white-space" -> when (text(values[0], values[1])) {
                "collapse wrap" -> "normal"; "preserve nowrap" -> "pre"; "preserve wrap" -> "pre-wrap"; "preserve-breaks wrap" -> "pre-line"
                else -> if (isInitial(0)) values[1].toString() else if (isInitial(1)) values[0].toString() else text(values[0], values[1])
            }
            "text-box" -> if (keyword(values[0], "none") && keyword(values[1], "auto")) "normal" else if (keyword(values[1], "auto")) values[0].toString() else if (keyword(values[0], "trim-both")) values[1].toString() else text(values[0], values[1])
            "flex" -> text(*values.toTypedArray())
            "grid-lines" -> writeLines(values)
            "grid-template" -> writeTemplate(values)
            "grid" -> {
                val flow = values[3].toString()
                if (flow == "row" && keyword(values[4], "auto") && keyword(values[5], "auto")) return writeTemplate(values)
                if (!keyword(values[2], "none")) return ""
                val dense = if ("dense" in flow) " dense" else ""
                if (flow.startsWith("column")) { if (keyword(values[1], "none") && keyword(values[4], "auto")) values[0].toString() + " / auto-flow" + dense + (if (keyword(values[5], "auto")) "" else " " + values[5]) else "" }
                else if (keyword(values[0], "none") && keyword(values[5], "auto")) "auto-flow" + dense + (if (keyword(values[4], "auto")) "" else " " + values[4]) + " / " + values[1] else ""
            }
            "container" -> if (keyword(values[1], "normal")) values[0].toString() else text(values[0], Slash, values[1])
            "font-synthesis" -> SYNTHESIS_WORDS.filterIndexed { i, _ -> keyword(values[i], "auto") }.joinToString(" ").ifEmpty { "none" }
            "font-variant" -> {
                val shown = values.indices.filter { !isInitial(it) }
                if (shown.isEmpty()) "normal" else if (keyword(values[0], "none")) (if (shown.size == 1) "none" else "") else shown.joinToString(" ") { values[it].toString() }
            }
            "font" -> writeFont(p, values)
            "offset" -> {
                val out = StringBuilder()
                if (!isInitial(0)) out.append(values[0])
                if (!isInitial(1) || !isInitial(2) || !isInitial(3) || out.isEmpty()) {
                    if (out.isNotEmpty()) out.append(' ')
                    out.append(values[1])
                    if (!isInitial(2)) out.append(' ').append(values[2])
                    if (!isInitial(3)) out.append(' ').append(values[3])
                }
                if (!isInitial(4)) out.append(" / ").append(values[4])
                out.toString()
            }
            else -> ""
        }
    }

    private fun positionText(x: CssValue, y: CssValue): String {
        // Three values are no longer allowed, so a side with an offset needs its partner in the same form.
        val a = x.spaceItems; val b = y.spaceItems
        if (a.size == 2 && b.size == 1 && (b[0].isKeyword("top") || b[0].isKeyword("bottom"))) return "$x $y 0%"
        return "$x $y"
    }

    private fun writeAny(p: Property, ids: IntArray, values: List<CssValue>): String {
        val shown = values.indices.filter { values[it] != initial(ids[it]) }
        return if (shown.isEmpty()) values[if (p.name == "outline") 1 else 0].toString() else shown.joinToString(" ") { values[it].toString() }
    }

    private fun writeLines(v: List<CssValue>): String {
        fun implied(from: CssValue) = if (from is Ident) from else Keyword.AUTO
        if (v.size == 2) return if (v[1] == implied(v[0])) v[0].toString() else "${v[0]} / ${v[1]}"
        val n = if (v[3] != implied(v[1])) 4 else if (v[2] != implied(v[0])) 3 else if (v[1] != implied(v[0])) 2 else 1
        return v.take(n).joinToString(" / ")
    }

    private fun writeTemplate(v: List<CssValue>): String {
        val (rows, columns, areas) = v
        if (areas.isKeyword("none")) return if (rows.isKeyword("none") && columns.isKeyword("none")) "none" else "$rows / $columns"
        val out = StringBuilder()
        val strings = areas.spaceItems
        var i = 0
        for (r in rows.spaceItems) {
            if (r is FunctionValue && r.name == "repeat" || r.isKeyword("subgrid") || r.isKeyword("none")) return ""
            if (out.isNotEmpty()) out.append(' ')
            if (r is LineNames) { out.append(r); continue }
            if (i >= strings.size) return ""
            out.append(strings[i++])
            if (!r.isKeyword("auto")) out.append(' ').append(r)
        }
        if (i != strings.size) return ""
        if (!columns.isKeyword("none")) { if (columns.spaceItems.any { it is FunctionValue && it.name == "repeat" || it.isKeyword("subgrid") }) return ""; out.append(" / ").append(columns) }
        return out.toString()
    }

    private fun writeLayers(p: Property, values: List<CssValue>): String {
        val ids = p.longhands
        val names = ids.map { Properties[it].name.removePrefix(p.name + "-") }
        val columns = values.map { it.commaItems }
        val n = columns[0].size
        if (columns.indices.any { names[it] != "color" && columns[it].size != n }) return ""
        val out = StringBuilder()
        for (l in 0 until n) {
            if (l > 0) out.append(", ")
            fun v(name: String) = columns[names.indexOf(name)][l]
            fun isInitial(name: String) = v(name) == single(initial(ids[names.indexOf(name)]))
            val parts = ArrayList<String>()
            if (!isInitial("image")) parts.add(v("image").toString())
            val placed = if (p.name == "mask") !isInitial("position") else !isInitial("position-x") || !isInitial("position-y")
            if (placed || !isInitial("size")) {
                parts.add(if (p.name == "mask") v("position").toString() else positionText(v("position-x"), v("position-y")))
                if (!isInitial("size")) parts.add("/ " + v("size"))
            }
            for (name in listOf("repeat", "attachment")) if (name in names && !isInitial(name)) parts.add(v(name).toString())
            val origin = v("origin"); val clip = v("clip")
            if (origin == clip) { if (!(isInitial("origin") && p.name == "mask")) parts.add(origin.toString()) } else if (!isInitial("origin") || !isInitial("clip")) { if (clip.isKeyword("text") || clip.isKeyword("no-clip") || clip.isKeyword("border-area")) { if (!isInitial("origin")) parts.add(origin.toString()); parts.add(clip.toString()) } else { parts.add(origin.toString()); parts.add(clip.toString()) } }
            for (name in listOf("composite", "mode")) if (name in names && !isInitial(name)) parts.add(v(name).toString())
            if ("color" in names && l == n - 1) { val c = values[names.indexOf("color")]; if (c != initial(ids[names.indexOf("color")]) || parts.isEmpty() && false) parts.add(c.toString()) }
            out.append(if (parts.isEmpty()) "none" else parts.joinToString(" "))
        }
        return out.toString()
    }

    private fun writeFont(p: Property, values: List<CssValue>): String {
        val v = p.longhands.indices.associate { Properties[p.longhands[it]].name to it }
        fun value(name: String) = values[v.getValue(name)]
        fun plain(name: String) = value(name) == initial(p.longhands[v.getValue(name)])
        val shown = setOf("font-style", "font-variant-caps", "font-weight", "font-stretch", "font-size", "line-height", "font-family")
        for (name in v.keys) if (name !in shown && !plain(name)) return ""
        val out = ArrayList<String>()
        if (!plain("font-style")) out.add(value("font-style").toString())
        if (!plain("font-variant-caps")) { if (!value("font-variant-caps").isKeyword("small-caps")) return ""; out.add("small-caps") }
        if (!plain("font-weight") && value("font-weight") != NumberValue(400.0)) out.add(value("font-weight").toString())
        if (!plain("font-stretch")) { val s = value("font-stretch"); if (s is Percentage) { val name = STRETCHES[s.value] ?: return ""; if (name != "normal") out.add(name) } else out.add(s.toString()) }
        out.add(value("font-size").toString() + if (plain("line-height")) "" else " / " + value("line-height"))
        out.add(value("font-family").toString())
        return out.joinToString(" ")
    }
    internal val STRETCHES = mapOf(50.0 to "ultra-condensed", 62.5 to "extra-condensed", 75.0 to "condensed", 87.5 to "semi-condensed", 100.0 to "normal", 112.5 to "semi-expanded", 125.0 to "expanded", 150.0 to "extra-expanded", 200.0 to "ultra-expanded")
}
