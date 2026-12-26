package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.dom.KiteElement
import io.github.yuroyami.kiteweb.dom.lowercaseAscii

/** What attributes such as `bgcolor` say about the style, by the rendering section of the HTML standard. */
internal class Hints(private val quirks: Boolean, private val base: String?) {
    private val cache = HashMap<String, DeclarationBlock?>()

    fun of(e: KiteElement): DeclarationBlock? {
        if (e.isSvg) return if (e.attributes.isEmpty()) null else svg(e)
        if (!e.isHtml) return if (e.namespace == io.github.yuroyami.kiteweb.dom.Namespaces.MATHML && e.attributes.isNotEmpty()) math(e) else null
        val tag = e.localName
        // Nearly all elements have none of these, so this is the quick way out.
        if (e.attributes.isEmpty() && tag != "td" && tag != "th" && tag != "tr" && tag != "tbody" && tag != "thead" && tag != "tfoot" && tag != "col" && tag != "colgroup") return null
        val out = StringBuilder()
        fun add(name: String, value: String?) { if (value != null) out.append(name).append(':').append(value).append(';') }
        fun a(name: String) = e.attribute(name)
        fun lower(name: String) = a(name)?.lowercaseAscii()?.trim()
        when (tag) {
            "body" -> {
                add("background-color", color(a("bgcolor"))); add("color", color(a("text"))); add("background-image", url(a("background")))
                val h = pixels(a("marginheight")) ?: pixels(a("topmargin")); val w = pixels(a("marginwidth")) ?: pixels(a("leftmargin"))
                add("margin-top", h); add("margin-bottom", pixels(a("marginheight")) ?: pixels(a("bottommargin"))); add("margin-left", w); add("margin-right", pixels(a("marginwidth")) ?: pixels(a("rightmargin")))
            }
            "a", "link", "area" -> if (a("href") != null) { val body = e.ownerDocument.body; if (body != null && body.isHtml("body")) add("color", color(body.attribute("link"))) }
            "font" -> {
                add("color", color(a("color")))
                a("face")?.let { if (it.isNotBlank()) add("font-family", it) }
                fontSize(a("size"))?.let { add("font-size", it) }
            }
            "table" -> {
                add("background-color", color(a("bgcolor"))); add("background-image", url(a("background"))); add("width", dimension(a("width"), noZero = true)); add("height", dimension(a("height")))
                a("cellspacing")?.let { add("border-spacing", pixels(it)) }
                a("bordercolor")?.let { add("border-color", color(it)) }
                when (lower("align")) { "left" -> add("float", "left"); "right" -> add("float", "right"); "center", "middle" -> add("margin-inline", "auto") }
                a("border")?.let { b -> val n = integer(b) ?: 1; if (n > 0) { add("border-width", "${n}px"); if (lower("rules") == null) add("border-style", "outset") else add("border-style", "outset") } }
                when (lower("rules")) { "none", "rows", "cols", "groups", "all" -> { add("border-collapse", "collapse"); if (a("border") == null) add("border-style", "hidden") } }
                when (lower("frame")) {
                    "void" -> add("border-style", "hidden"); "above" -> add("border-style", "outset hidden hidden hidden"); "below" -> add("border-style", "hidden hidden outset hidden"); "hsides" -> add("border-style", "outset hidden")
                    "lhs" -> add("border-style", "hidden hidden hidden outset"); "rhs" -> add("border-style", "hidden outset hidden hidden"); "vsides" -> add("border-style", "hidden outset"); "box", "border" -> add("border-style", "outset")
                }
            }
            "thead", "tbody", "tfoot", "tr", "td", "th", "col", "colgroup" -> {
                if (tag != "col" && tag != "colgroup") { add("background-color", color(a("bgcolor"))); add("background-image", url(a("background"))) }
                if (tag == "tr") add("height", dimension(a("height")))
                if (tag == "col" || tag == "colgroup") add("width", dimension(a("width")))
                cellAlign(out, lower("align"))
                when (val v = lower("valign")) { "top", "middle", "bottom", "baseline" -> add("vertical-align", v) }
                val table = table(e)
                if (tag == "td" || tag == "th") {
                    add("width", dimension(a("width"), noZero = true)); add("height", dimension(a("height"), noZero = true))
                    if (a("nowrap") != null) add("white-space", "nowrap")
                    table?.attribute("cellpadding")?.let { add("padding", pixels(it)) }
                }
                val rules = table?.attribute("rules")?.lowercaseAscii()
                if (tag == "td" || tag == "th") {
                    val border = table?.attribute("border")
                    when (rules) {
                        "none", "groups" -> add("border", "1px none")
                        "rows" -> { add("border-width", "1px"); add("border-style", "solid none") }
                        "cols" -> { add("border-width", "1px"); add("border-style", "none solid") }
                        "all" -> add("border", "1px solid")
                        else -> if (border != null && (integer(border) ?: 1) > 0) { add("border-width", "1px"); add("border-style", "inset") }
                    }
                    if (border != null || rules != null) add("border-color", table.attribute("bordercolor")?.let { color(it) } ?: "inherit")
                } else if (rules == "groups" && (tag == "thead" || tag == "tbody" || tag == "tfoot")) { add("border-block-width", "1px"); add("border-block-style", "solid") }
                else if (rules == "groups" && tag == "colgroup") { add("border-inline-width", "1px"); add("border-inline-style", "solid") }
            }
            "caption" -> when (lower("align")) { "bottom" -> add("caption-side", "bottom"); "left" -> add("text-align", "-webkit-left"); "right" -> add("text-align", "-webkit-right") }
            "img", "embed", "iframe", "object", "video", "canvas", "input", "marquee" -> if (tag != "input" || lower("type") == "image") {
                if (tag != "canvas") { add("width", dimension(a("width"))); add("height", dimension(a("height"))) }
                if (tag == "img" || tag == "video" || tag == "canvas" || tag == "input") { val w = number(a("width")); val h = number(a("height")); if (w != null && h != null) add("aspect-ratio", if (tag == "canvas") "$w / $h" else "auto $w / $h") }
                if (tag != "video" && tag != "canvas") {
                    dimension(a("hspace"))?.let { add("margin-left", it); add("margin-right", it) }; dimension(a("vspace"))?.let { add("margin-top", it); add("margin-bottom", it) }
                    when (lower("align")) { "left" -> { add("float", "left"); add("vertical-align", "top") }; "right" -> { add("float", "right"); add("vertical-align", "top") }; "top" -> add("vertical-align", "top"); "baseline", "bottom" -> add("vertical-align", "baseline"); "texttop" -> add("vertical-align", "text-top"); "absmiddle", "abscenter" -> add("vertical-align", "middle"); "middle", "center" -> add("vertical-align", "-webkit-baseline-middle"); "absbottom" -> add("vertical-align", "bottom") }
                    if (tag == "img" || tag == "object" || tag == "input") a("border")?.let { b -> val n = integer(b) ?: 0; add("border-width", "${n}px"); add("border-style", if (n > 0) "solid" else "none") }
                }
                if (tag == "iframe" && lower("frameborder").let { it == "0" || it == "no" }) add("border-width", "0")
                if (tag == "marquee") add("background-color", color(a("bgcolor")))
            }
            "hr" -> {
                val size = a("size")?.let { integer(it) }
                when (lower("align")) { "left" -> { add("margin-left", "0"); add("margin-right", "auto") }; "right" -> { add("margin-left", "auto"); add("margin-right", "0") }; "center" -> { add("margin-left", "auto"); add("margin-right", "auto") } }
                val c = color(a("color"))
                if (c != null || a("noshade") != null) { add("border-style", "solid"); if (c != null) { add("border-color", c); add("background-color", c) } else { add("border-color", "darkgray"); add("background-color", "darkgray") }; if (size != null) add("border-width", "${size / 2}px") }
                else if (size != null) { if (size <= 1) add("border-bottom-width", "0") else add("height", "${size - 2}px") }
                add("width", dimension(a("width")))
            }
            "br" -> when (lower("clear")) { "left" -> add("clear", "left"); "right" -> add("clear", "right"); "all", "both" -> add("clear", "both") }
            "ol", "ul", "li", "menu", "dir" -> {
                when (a("type")?.trim()) { "1" -> add("list-style-type", "decimal"); "a" -> add("list-style-type", "lower-alpha"); "A" -> add("list-style-type", "upper-alpha"); "i" -> add("list-style-type", "lower-roman"); "I" -> add("list-style-type", "upper-roman")
                    else -> when (lower("type")) { "none", "disc", "circle", "square" -> add("list-style-type", lower("type")) } }
                if (tag == "li") a("value")?.let { v -> integer(v)?.let { add("counter-set", "list-item $it") } }
                if (tag == "ol") {
                    val start = a("start")?.let { integer(it) }
                    if (a("reversed") != null) add("counter-reset", "list-item ${(start ?: e.childElements.count { it.isHtml("li") }) + 1}") else if (start != null) add("counter-reset", "list-item ${start - 1}")
                    if (a("reversed") != null) Unit
                }
            }
            "div", "p", "h1", "h2", "h3", "h4", "h5", "h6" -> when (lower("align")) { "left" -> add("text-align", if (tag == "div") "-webkit-left" else "left"); "right" -> add("text-align", if (tag == "div") "-webkit-right" else "right"); "center", "middle" -> add("text-align", if (tag == "div") "-webkit-center" else "center"); "justify" -> add("text-align", "justify") }
            "legend" -> when (val v = lower("align")) { "left", "right", "center" -> add("justify-self", v) }
            "pre" -> if (a("wrap") != null) add("white-space", "pre-wrap")
            "textarea" -> if (lower("wrap") == "off") add("white-space", "pre")
        }
        if (tag == "li" && e.parentElement?.let { it.isHtml("ol") && it.attribute("reversed") != null } == true && a("value") == null) add("counter-increment", "list-item -1")
        return block(out)
    }

    private fun block(out: StringBuilder): DeclarationBlock? {
        if (out.isEmpty()) return null
        if (cache.size > 10_000) cache.clear()
        return cache.getOrPut(out.toString()) { DeclarationBlock.parse(out.toString(), quirks, base).takeIf { it.size > 0 } }
    }

    private fun table(e: KiteElement): KiteElement? { var p = e.parentElement; var n = 0; while (p != null && n++ < 4) { if (p.isHtml("table")) return p; p = p.parentElement }; return null }
    private fun cellAlign(out: StringBuilder, align: String?) { when (align) { "left" -> out.append("text-align:-webkit-left;"); "right" -> out.append("text-align:-webkit-right;"); "center", "middle" -> out.append("text-align:-webkit-center;"); "justify" -> out.append("text-align:justify;"); "absmiddle" -> out.append("text-align:center;") } }

    private fun svg(e: KiteElement): DeclarationBlock? {
        val out = StringBuilder()
        for (at in e.attributes) {
            if (at.namespace != null) continue
            val n = at.localName
            val fits = when (n) {
                in SVG -> true
                "transform" -> { transform(at.value)?.let { out.append("transform:").append(it).append(';') }; false }
                "width", "height" -> e.localName in SIZED
                "x", "y" -> e.localName in SIZED && !(e.localName == "svg" && e.parentElement?.isSvg != true)
                "cx", "cy" -> e.localName == "circle" || e.localName == "ellipse"
                "r" -> e.localName == "circle"
                "rx", "ry" -> e.localName == "rect" || e.localName == "ellipse"
                "d" -> { if (e.localName == "path") out.append("d:path(").append(StringBuilder().also { CssToken.writeString(it, at.value) }).append(");"); false }
                else -> false
            }
            // Numbers without a unit are pixels here. Nothing of a value may end the declaration.
            if (fits && ';' !in at.value && '{' !in at.value) out.append(n).append(':').append(length(n, at.value)).append(';')
        }
        return block(out)
    }
    private fun length(name: String, v: String): String = if (name in LENGTHS) v.trim().split(Regex("[\\s,]+")).joinToString(" ") { t -> if (t.toDoubleOrNull() != null && t.last().isDigit()) t + "px" else t } else v

    /** The `transform` attribute has its own grammar: numbers without units, and commas are optional. */
    private fun transform(v: String): String? {
        val out = StringBuilder()
        var rest = v.trim()
        while (rest.isNotEmpty()) {
            val open = rest.indexOf('('); val close = rest.indexOf(')')
            if (open < 0 || close < open) return if (out.isEmpty() && v.trim() == "none") "none" else null
            val name = rest.substring(0, open).trim().trimStart(',').trim()
            val n = Regex("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?").findAll(rest.substring(open + 1, close)).map { it.value }.toList()
            when (name) {
                "translate" -> if (n.size in 1..2) out.append("translate(${n[0]}px,${n.getOrElse(1) { "0" }}px) ") else return null
                "scale" -> if (n.size in 1..2) out.append("scale(${n.joinToString(",")}) ") else return null
                "rotate" -> if (n.size == 1) out.append("rotate(${n[0]}deg) ") else if (n.size == 3) out.append("translate(${n[1]}px,${n[2]}px) rotate(${n[0]}deg) translate(${negate(n[1])}px,${negate(n[2])}px) ") else return null
                "skewX", "skewY" -> if (n.size == 1) out.append("$name(${n[0]}deg) ") else return null
                "matrix" -> if (n.size == 6) out.append("matrix(${n.joinToString(",")}) ") else return null
                else -> return null
            }
            rest = rest.substring(close + 1).trim().trimStart(',').trim()
        }
        return out.toString().ifEmpty { "none" }
    }
    private fun negate(n: String) = if (n.startsWith("-")) n.substring(1) else "-" + n.removePrefix("+")

    private fun math(e: KiteElement): DeclarationBlock? {
        val out = StringBuilder()
        e.attribute("mathcolor")?.let { out.append("color:").append(it.takeIf { v -> ';' !in v }).append(';') }
        e.attribute("mathbackground")?.let { out.append("background-color:").append(it.takeIf { v -> ';' !in v }).append(';') }
        e.attribute("mathsize")?.let { out.append("font-size:").append(it.takeIf { v -> ';' !in v }).append(';') }
        when (e.attribute("displaystyle")?.lowercaseAscii()) { "true" -> out.append("math-style:normal;"); "false" -> out.append("math-style:compact;") }
        e.attribute("scriptlevel")?.trim()?.let { v -> v.toIntOrNull()?.let { out.append("math-depth:").append(if (v[0] == '+' || v[0] == '-') "add($it)" else "$it").append(";font-size:math;") } }
        if (e.localName == "mi" && e.attribute("mathvariant")?.lowercaseAscii() == "normal") out.append("text-transform:none;")
        return block(out)
    }

    companion object {
        private val SIZED = setOf("svg", "rect", "image", "foreignObject", "use")
        private val LENGTHS = setOf("width", "height", "x", "y", "cx", "cy", "r", "rx", "ry", "font-size", "letter-spacing", "word-spacing", "stroke-width", "stroke-dasharray", "stroke-dashoffset", "baseline-shift")
        private val SVG = ("alignment-baseline baseline-shift clip-path clip-rule color color-interpolation color-interpolation-filters cursor direction display dominant-baseline fill fill-opacity fill-rule filter flood-color flood-opacity font-family font-size " +
            "font-size-adjust font-stretch font-style font-variant font-weight image-rendering letter-spacing lighting-color marker-end marker-mid marker-start mask mask-type opacity overflow paint-order pointer-events shape-rendering stop-color stop-opacity stroke " +
            "stroke-dasharray stroke-dashoffset stroke-linecap stroke-linejoin stroke-miterlimit stroke-opacity stroke-width text-anchor text-decoration text-overflow text-rendering transform-origin unicode-bidi vector-effect visibility white-space word-spacing writing-mode").split(' ').toSet()

        /** Attributes a change of which can change a hint of the element, and of everything in it. */
        val NAMES = setOf("bgcolor", "text", "background", "marginheight", "marginwidth", "topmargin", "leftmargin", "bottommargin", "rightmargin", "color", "face", "size", "width", "height", "align", "valign", "nowrap", "hspace", "vspace", "noshade", "clear", "type", "value", "start", "frameborder", "wrap", "lang", "bordercolor", "href",
            "transform", "x", "y", "cx", "cy", "r", "rx", "ry", "d", "mathcolor", "mathbackground", "mathsize", "displaystyle", "scriptlevel", "mathvariant") + SVG
        val DEEP = setOf("border", "cellpadding", "cellspacing", "rules", "frame", "link", "reversed", "bordercolor")

        /** The rules for legacy colors of the HTML standard. */
        fun color(v: String?): String? {
            var t = v?.trim(' ', '\n', '\t', '\r', '\u000C') ?: return null
            if (t.isEmpty() || t.equals("transparent", true)) return null
            Colors.named(t.lowercaseAscii())?.let { return it.toString() }
            if (t.length == 4 && t[0] == '#') Colors.hex(t.substring(1))?.let { return it.toString() }
            t = buildString { var i = 0; while (i < t.length) { if (t[i].isHighSurrogate()) { append("00"); i += 2 } else append(t[i++]) } }.take(128).removePrefix("#")
            t = t.map { if (it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F') it else '0' }.joinToString("")
            while (t.isEmpty() || t.length % 3 != 0) t += "0"
            var n = t.length / 3
            var parts = listOf(t.substring(0, n), t.substring(n, 2 * n), t.substring(2 * n))
            if (n > 8) { parts = parts.map { it.substring(n - 8) }; n = 8 }
            while (n > 2 && parts.all { it[0] == '0' }) { parts = parts.map { it.substring(1) }; n-- }
            return "#" + parts.joinToString("") { it.take(2).padStart(2, '0') }
        }
        private fun url(v: String?): String? = v?.trim()?.takeIf { it.isNotEmpty() }?.let { StringBuilder("url(").also { o -> CssToken.writeString(o, it) }.append(')').toString() }
        fun integer(v: String): Int? = Regex("^[ \\t\\n\\r\\u000C]*([+-]?\\d+)").find(v)?.groupValues?.get(1)?.toIntOrNull()
        private fun pixels(v: String?): String? = v?.let { integer(it) }?.takeIf { it >= 0 }?.let { "${it}px" }
        private fun number(v: String?): String? = v?.let { Regex("^[ \\t\\n\\r\\u000C]*(\\d+(\\.\\d+)?)(?!\\S*%)").find(it)?.groupValues?.get(1) }
        private fun dimension(v: String?, noZero: Boolean = false): String? {
            val m = Regex("^[ \\t\\n\\r\\u000C]*\\+?(\\d+(\\.\\d+)?|\\.\\d+)(%?)").find(v ?: return null) ?: return null
            if (noZero && m.groupValues[1].toDouble() == 0.0) return null
            return m.groupValues[1] + m.groupValues[3].ifEmpty { "px" }
        }
        private fun fontSize(v: String?): String? {
            val m = Regex("^[ \\t\\n\\r\\u000C]*([+-]?)(\\d+)").find(v ?: return null) ?: return null
            var n = m.groupValues[2].toIntOrNull() ?: return null
            if (m.groupValues[1] == "+") n += 3 else if (m.groupValues[1] == "-") n = 3 - n
            return listOf("x-small", "small", "medium", "large", "x-large", "xx-large", "xxx-large")[n.coerceIn(1, 7) - 1]
        }
    }
}
