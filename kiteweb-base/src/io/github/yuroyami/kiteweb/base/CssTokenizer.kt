package io.github.yuroyami.kiteweb.base

/** The kinds of [CssToken], by the CSS Syntax standard. A block or a function holds the tokens inside it. */
@InternalKiteWebApi
public enum class CssTokenType {
    IDENT, FUNCTION, AT_KEYWORD, HASH, STRING, BAD_STRING, URL, BAD_URL, DELIM, NUMBER, PERCENTAGE, DIMENSION, SPACE,
    CDO, CDC, COLON, SEMICOLON, COMMA, SQUARE, ROUND, CURLY, CLOSE,
}

/**
 * One token of CSS, or a block with everything in it.
 */
@InternalKiteWebApi
public class CssToken(
    public val type: CssTokenType,
    /** The name, the text of a string, the address of a `url()`, the unit of a dimension, or the character of a delimiter. */
    public val text: String = "",
    public val number: Double = 0.0,
    /** Whether a number was written without a dot and an exponent, or a hash can be an id. */
    public val flag: Boolean = false,
    /** Whether a number was written with a sign. */
    public val signed: Boolean = false,
    /** What stands inside a block or a function. */
    public val children: List<CssToken> = emptyList(),
    /** Where it starts and ends in the source. */
    public val start: Int = 0,
    public val end: Int = 0,
) {
    public fun isIdent(name: String): Boolean = type == CssTokenType.IDENT && equalsAscii(text, name)
    public fun isFunction(name: String): Boolean = type == CssTokenType.FUNCTION && equalsAscii(text, name)
    public fun isDelim(c: Char): Boolean = type == CssTokenType.DELIM && text[0] == c

    /** The token as CSS text. */
    public fun write(out: StringBuilder) {
        when (type) {
            CssTokenType.IDENT -> writeIdent(out, text)
            CssTokenType.FUNCTION -> { writeIdent(out, text); out.append('('); writeAll(out, children); out.append(')') }
            CssTokenType.AT_KEYWORD -> { out.append('@'); writeIdent(out, text) }
            CssTokenType.HASH -> { out.append('#'); if (flag) writeIdent(out, text) else writeName(out, text) }
            CssTokenType.STRING -> writeString(out, text)
            CssTokenType.URL -> { out.append("url("); writeString(out, text); out.append(')') }
            CssTokenType.DELIM -> out.append(text)
            CssTokenType.NUMBER -> writeNumber(out)
            CssTokenType.PERCENTAGE -> { writeNumber(out); out.append('%') }
            CssTokenType.DIMENSION -> { writeNumber(out); writeIdent(out, text) }
            CssTokenType.SPACE -> out.append(' ')
            CssTokenType.CDO -> out.append("<!--")
            CssTokenType.CDC -> out.append("-->")
            CssTokenType.COLON -> out.append(':')
            CssTokenType.SEMICOLON -> out.append(';')
            CssTokenType.COMMA -> out.append(',')
            CssTokenType.SQUARE -> { out.append('['); writeAll(out, children); out.append(']') }
            CssTokenType.ROUND -> { out.append('('); writeAll(out, children); out.append(')') }
            CssTokenType.CURLY -> { out.append('{'); writeAll(out, children); out.append('}') }
            CssTokenType.CLOSE -> out.append(text)
            CssTokenType.BAD_STRING, CssTokenType.BAD_URL -> Unit
        }
    }

    private fun writeNumber(out: StringBuilder) {
        if (signed && number >= 0) out.append('+')
        out.append(formatNumber(number))
    }

    override fun toString(): String = StringBuilder().also { write(it) }.toString()

    public companion object {
        public fun writeAll(out: StringBuilder, tokens: List<CssToken>) {
            for (i in tokens.indices) {
                val t = tokens[i]
                if (i > 0 && needsComment(tokens[i - 1], t)) out.append("/**/")
                t.write(out)
            }
        }

        public fun text(tokens: List<CssToken>): String = StringBuilder().also { writeAll(it, tokens) }.toString()

        private fun wordLike(t: CssToken) = when (t.type) {
            CssTokenType.IDENT, CssTokenType.FUNCTION, CssTokenType.URL, CssTokenType.NUMBER, CssTokenType.PERCENTAGE, CssTokenType.DIMENSION -> true
            else -> false
        }

        private fun needsComment(a: CssToken, b: CssToken): Boolean = when (a.type) {
            CssTokenType.IDENT, CssTokenType.AT_KEYWORD, CssTokenType.HASH, CssTokenType.DIMENSION -> wordLike(b) || b.isDelim('-') || a.type == CssTokenType.IDENT && b.type == CssTokenType.ROUND
            CssTokenType.NUMBER -> wordLike(b) || b.isDelim('%')
            CssTokenType.DELIM -> when (a.text[0]) {
                '#', '-' -> wordLike(b) || b.isDelim('-')
                '@' -> b.type == CssTokenType.IDENT || b.type == CssTokenType.FUNCTION || b.isDelim('-')
                '.', '+' -> b.type == CssTokenType.NUMBER || b.type == CssTokenType.PERCENTAGE || b.type == CssTokenType.DIMENSION
                '/' -> b.isDelim('*')
                else -> false
            }
            else -> false
        }

        /** Writes [name] so that it reads back as an identifier. */
        /** A name as it has to stand in a style sheet, for `CSS.escape()`. */
        public fun escape(name: String): String = StringBuilder().also { writeIdent(it, name) }.toString()

        public fun writeIdent(out: StringBuilder, name: String) {
            for (i in name.indices) {
                val c = name[i]
                when {
                    c == '\u0000' -> out.append('\uFFFD')
                    c.code in 1..0x1F || c.code == 0x7F || c in '0'..'9' && (i == 0 || i == 1 && name[0] == '-') -> out.append('\\').append(c.code.toString(16)).append(' ')
                    i == 0 && c == '-' && name.length == 1 -> out.append("\\-")
                    isNameChar(c.code) -> out.append(c)
                    else -> out.append('\\').append(c)
                }
            }
        }

        private fun writeName(out: StringBuilder, name: String) {
            for (c in name) if (isNameChar(c.code)) out.append(c) else out.append('\\').append(c)
        }

        public fun writeString(out: StringBuilder, text: String) {
            out.append('"')
            for (c in text) when {
                c == '\u0000' -> out.append('\uFFFD')
                c.code in 1..0x1F || c.code == 0x7F -> out.append('\\').append(c.code.toString(16)).append(' ')
                c == '"' || c == '\\' -> out.append('\\').append(c)
                else -> out.append(c)
            }
            out.append('"')
        }

        /** A number as CSS writes it: at most six digits after the dot and no exponent. */
        public fun formatNumber(value: Double): String {
            if (value.isNaN()) return "NaN"
            if (value == Double.POSITIVE_INFINITY) return "infinity"
            if (value == Double.NEGATIVE_INFINITY) return "-infinity"
            val negative = value < 0
            val v = if (negative) -value else value
            if (v >= 1e15) {
                val digits = StringBuilder()
                var x = v
                val parts = ArrayList<Int>()
                while (x >= 1.0 && parts.size < 400) { parts.add((x % 10.0).toInt()); x = kotlin.math.floor(x / 10.0) }
                for (i in parts.indices.reversed()) digits.append(parts[i])
                return if (negative) "-$digits" else digits.toString()
            }
            var scaled = kotlin.math.floor(v * 1_000_000.0 + 0.5)
            if (v >= 1e9) scaled = kotlin.math.floor(v) * 1_000_000.0
            val whole = kotlin.math.floor(scaled / 1_000_000.0).toLong()
            var rest = (scaled - whole * 1_000_000.0).toLong()
            // A float value has six digits that count.
            val out = StringBuilder()
            if (negative && scaled != 0.0) out.append('-')
            out.append(whole)
            if (rest > 0) {
                val text = rest.toString().padStart(6, '0').trimEnd('0')
                rest = 0
                out.append('.').append(text)
            }
            return out.toString()
        }

        internal fun isNameStart(c: Int): Boolean = c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c == '_'.code || c >= 0x80 || c == 0
        internal fun isNameChar(c: Int): Boolean = isNameStart(c) || c in '0'.code..'9'.code || c == '-'.code

        public fun equalsAscii(a: String, b: String): Boolean {
            if (a.length != b.length) return false
            for (i in a.indices) {
                val x = a[i]
                val y = b[i]
                if (x != y && (if (x in 'A'..'Z') x + 32 else x) != (if (y in 'A'..'Z') y + 32 else y)) return false
            }
            return true
        }
    }
}

/** Reads CSS text into tokens, with the tokens of each block inside it, by the CSS Syntax standard. */
@InternalKiteWebApi
public class CssTokenizer(private val source: String) {
    private var pos = 0

    private fun at(offset: Int = 0): Int {
        val i = pos + offset
        if (i >= source.length) return -1
        val c = source[i].code
        return if (c == 0x0C || c == '\r'.code) '\n'.code else c
    }

    /** All tokens. */
    public fun readAll(): List<CssToken> {
        class Frame(val type: CssTokenType, val text: String, val start: Int, val close: Char, val items: ArrayList<CssToken>)

        val stack = ArrayList<Frame>()
        var items = ArrayList<CssToken>()
        fun close(end: Int) {
            val frame = stack.removeLast()
            val block = CssToken(frame.type, frame.text, children = items, start = frame.start, end = end)
            items = frame.items
            items.add(block)
        }
        while (true) {
            val start = pos
            val token = next() ?: break
            val opens = when {
                token.type == CssTokenType.FUNCTION || token.type == CssTokenType.ROUND -> ')'
                token.type == CssTokenType.SQUARE -> ']'
                token.type == CssTokenType.CURLY -> '}'
                else -> null
            }
            when {
                // What reads the blocks goes down by recursion, so a page cannot nest them without end.
                opens != null && stack.size >= MAX_NESTING -> items.add(CssToken(CssTokenType.BAD_STRING, start = start, end = pos))
                opens != null -> { stack.add(Frame(token.type, token.text, start, opens, items)); items = ArrayList() }
                token.type == CssTokenType.CLOSE -> if (stack.isNotEmpty() && stack.last().close == token.text[0]) close(pos) else items.add(token)
                else -> items.add(token)
            }
        }
        while (stack.isNotEmpty()) close(source.length)
        return items
    }

    private fun isSpace(c: Int) = c == ' '.code || c == '\n'.code || c == '\t'.code
    private fun isDigit(c: Int) = c in '0'.code..'9'.code
    private fun validEscape(a: Int, b: Int) = a == '\\'.code && b != '\n'.code && b != -1
    private fun startsIdent(a: Int, b: Int, c: Int): Boolean = when {
        a == '-'.code -> b == '-'.code || b != -1 && CssToken.isNameStart(b) || validEscape(b, c)
        a == -1 -> false
        CssToken.isNameStart(a) -> true
        else -> validEscape(a, b)
    }

    private fun startsNumber(a: Int, b: Int, c: Int): Boolean = when {
        a == '+'.code || a == '-'.code -> isDigit(b) || b == '.'.code && isDigit(c)
        a == '.'.code -> isDigit(b)
        else -> isDigit(a)
    }

    private fun skipComments() {
        while (at() == '/'.code && at(1) == '*'.code) {
            val close = source.indexOf("*/", pos + 2)
            pos = if (close < 0) source.length else close + 2
        }
    }

    private fun simple(type: CssTokenType, start: Int, length: Int, text: String = ""): CssToken {
        pos += length
        return CssToken(type, text, start = start, end = pos)
    }

    /** The next token, flat, or null at the end. */
    private fun next(): CssToken? {
        skipComments()
        val start = pos
        val c = at()
        if (c == -1) return null
        if (isSpace(c)) {
            while (true) {
                while (isSpace(at())) pos++
                break
            }
            return CssToken(CssTokenType.SPACE, " ", start = start, end = pos)
        }
        when (c.toChar()) {
            '"', '\'' -> return string(c, start)
            '#' -> if (at(1) != -1 && CssToken.isNameChar(at(1)) || validEscape(at(1), at(2))) {
                pos++
                val id = startsIdent(at(), at(1), at(2))
                val name = name()
                return CssToken(CssTokenType.HASH, name, flag = id, start = start, end = pos)
            }
            '(' -> return simple(CssTokenType.ROUND, start, 1)
            '[' -> return simple(CssTokenType.SQUARE, start, 1)
            '{' -> return simple(CssTokenType.CURLY, start, 1)
            ')', ']', '}' -> return simple(CssTokenType.CLOSE, start, 1, c.toChar().toString())
            ',' -> return simple(CssTokenType.COMMA, start, 1)
            ':' -> return simple(CssTokenType.COLON, start, 1)
            ';' -> return simple(CssTokenType.SEMICOLON, start, 1)
            '+', '.' -> if (startsNumber(c, at(1), at(2))) return numeric(start)
            '-' -> {
                if (startsNumber(c, at(1), at(2))) return numeric(start)
                if (at(1) == '-'.code && at(2) == '>'.code) return simple(CssTokenType.CDC, start, 3)
                if (startsIdent(c, at(1), at(2))) return identLike(start)
            }
            '<' -> if (at(1) == '!'.code && at(2) == '-'.code && at(3) == '-'.code) return simple(CssTokenType.CDO, start, 4)
            '@' -> if (startsIdent(at(1), at(2), at(3))) {
                pos++
                val name = name()
                return CssToken(CssTokenType.AT_KEYWORD, name, start = start, end = pos)
            }
            '\\' -> if (validEscape(c, at(1))) return identLike(start)
        }
        if (isDigit(c)) return numeric(start)
        if (CssToken.isNameStart(c)) return identLike(start)
        if (c in 0xD800..0xDBFF && pos + 1 < source.length) return simple(CssTokenType.DELIM, start, 2, source.substring(pos, pos + 2))
        return simple(CssTokenType.DELIM, start, 1, c.toChar().toString())
    }

    private fun string(quote: Int, start: Int): CssToken {
        pos++
        val out = StringBuilder()
        while (true) {
            val c = at()
            when {
                c == -1 -> break
                c == quote -> { pos++; break }
                c == '\n'.code -> return CssToken(CssTokenType.BAD_STRING, start = start, end = pos)
                c == '\\'.code -> when (at(1)) {
                    -1 -> pos++
                    '\n'.code -> pos += if (source[pos + 1] == '\r' && pos + 2 < source.length && source[pos + 2] == '\n') 3 else 2
                    else -> escape(out)
                }
                else -> { out.append(if (c == 0) '\uFFFD' else source[pos]); pos++ }
            }
        }
        return CssToken(CssTokenType.STRING, out.toString(), start = start, end = pos)
    }

    /** Reads the escape at the present backslash. */
    private fun escape(out: StringBuilder) {
        pos++
        var value = 0
        var digits = 0
        while (digits < 6) {
            val d = at().let { if (it in 0..0x7F) it.toChar().digitToIntOrNull(16) else null } ?: break
            value = value * 16 + d
            digits++
            pos++
        }
        if (digits == 0) {
            val c = source[pos]
            out.append(if (c == '\u0000') '\uFFFD' else c)
            pos++
            return
        }
        if (isSpace(at())) pos += if (source[pos] == '\r' && pos + 1 < source.length && source[pos + 1] == '\n') 2 else 1
        appendCodePoint(out, if (value == 0 || value > 0x10FFFF || value in 0xD800..0xDFFF) 0xFFFD else value)
    }

    private fun name(): String {
        val from = pos
        while (at() != -1 && CssToken.isNameChar(at()) && at() != 0) pos++
        if (at() != 0 && !validEscape(at(), at(1))) return source.substring(from, pos)
        val out = StringBuilder(source.substring(from, pos))
        while (true) {
            val c = at()
            when {
                c != -1 && CssToken.isNameChar(c) -> { out.append(if (c == 0) '\uFFFD' else source[pos]); pos++ }
                validEscape(c, at(1)) -> escape(out)
                else -> return out.toString()
            }
        }
    }

    private fun numeric(start: Int): CssToken {
        val signed = at() == '+'.code || at() == '-'.code
        if (signed) pos++
        while (isDigit(at())) pos++
        var integer = true
        if (at() == '.'.code && isDigit(at(1))) {
            integer = false
            pos++
            while (isDigit(at())) pos++
        }
        if ((at() == 'e'.code || at() == 'E'.code) && (isDigit(at(1)) || (at(1) == '+'.code || at(1) == '-'.code) && isDigit(at(2)))) {
            integer = false
            pos += 2
            while (isDigit(at())) pos++
        }
        val value = source.substring(start, pos).removePrefix("+").toDouble()
        if (startsIdent(at(), at(1), at(2))) {
            val unit = name()
            return CssToken(CssTokenType.DIMENSION, unit, value, integer, signed, start = start, end = pos)
        }
        if (at() == '%'.code) {
            pos++
            return CssToken(CssTokenType.PERCENTAGE, "", value, integer, signed, start = start, end = pos)
        }
        return CssToken(CssTokenType.NUMBER, "", value, integer, signed, start = start, end = pos)
    }

    private fun identLike(start: Int): CssToken {
        val name = name()
        if (at() != '('.code) return CssToken(CssTokenType.IDENT, name, start = start, end = pos)
        pos++
        if (CssToken.equalsAscii(name, "url")) {
            var i = 0
            while (isSpace(at(i))) i++
            if (at(i) != '"'.code && at(i) != '\''.code) return url(start)
        }
        return CssToken(CssTokenType.FUNCTION, name, start = start, end = pos)
    }

    private fun url(start: Int): CssToken {
        while (isSpace(at())) pos++
        val out = StringBuilder()
        while (true) {
            val c = at()
            when {
                c == -1 -> break
                c == ')'.code -> { pos++; break }
                isSpace(c) -> {
                    while (isSpace(at())) pos++
                    if (at() == ')'.code) { pos++; break }
                    if (at() == -1) break
                    return badUrl(start)
                }
                c == '"'.code || c == '\''.code || c == '('.code || c in 1..8 || c == 0x0B || c in 0x0E..0x1F || c == 0x7F -> return badUrl(start)
                c == '\\'.code -> if (validEscape(c, at(1))) escape(out) else return badUrl(start)
                else -> { out.append(if (c == 0) '\uFFFD' else source[pos]); pos++ }
            }
        }
        return CssToken(CssTokenType.URL, out.toString(), start = start, end = pos)
    }

    private fun badUrl(start: Int): CssToken {
        while (at() != -1) {
            if (at() == ')'.code) { pos++; break }
            if (validEscape(at(), at(1))) pos += 2 else pos++
        }
        return CssToken(CssTokenType.BAD_URL, start = start, end = pos)
    }

    public companion object {
        private const val MAX_NESTING = 256
        public fun tokenize(source: String): List<CssToken> = CssTokenizer(source).readAll()
    }
}
