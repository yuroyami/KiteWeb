package io.github.yuroyami.kiteweb.base

/**
 * Finds the encoding of a page: from a byte order mark, from the header, from the `<meta>` tags at its start, and
 * at last from the bytes themselves.
 */
public object EncodingSniffer {
    /** How sure the answer is. A page that names another encoding later changes only a [GUESSED] or [DEFAULT] one. */
    public enum class Source { BYTE_ORDER_MARK, HEADER, META, GUESSED, DEFAULT }

    /** The [encoding], by its name in the Encoding Standard, and where it comes from. */
    public class Result(public val encoding: String, public val source: Source) {
        override fun toString(): String = "$encoding ($source)"
    }

    /**
     * The encoding of [bytes], the start of a page or all of it. [headerCharset] is the charset of the
     * `Content-Type` header. [topLevelDomain] helps the guess: `de` and `ru` use different single-byte encodings.
     */
    public fun sniff(bytes: ByteArray, headerCharset: String? = null, topLevelDomain: String? = null): Result {
        fromByteOrderMark(bytes)?.let { return Result(it, Source.BYTE_ORDER_MARK) }
        headerCharset?.let { WebEncoding.forLabel(it) }?.let { return Result(it, Source.HEADER) }
        prescan(bytes)?.let { return Result(it, Source.META) }
        return guess(bytes, topLevelDomain)
    }

    /** The encoding that a byte order mark names, or null without one. */
    public fun fromByteOrderMark(bytes: ByteArray): String? {
        fun at(i: Int) = if (i < bytes.size) bytes[i].toInt() and 0xFF else -1
        return when {
            at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF -> "UTF-8"
            at(0) == 0xFE && at(1) == 0xFF -> "UTF-16BE"
            at(0) == 0xFF && at(1) == 0xFE -> "UTF-16LE"
            else -> null
        }
    }

    /** The prescan of the HTML standard: the encoding that a `<meta>` tag in the first 1024 bytes names. */
    public fun prescan(bytes: ByteArray, limit: Int = 1024): String? {
        val end = minOf(bytes.size, limit)
        val text = CharArray(end) { (bytes[it].toInt() and 0xFF).toChar() }.concatToString()
        var i = 0
        while (i < end) {
            if (text[i] != '<') { i++; continue }
            when {
                text.startsWith("<!--", i) -> {
                    val close = text.indexOf("-->", i + 2)
                    if (close < 0) return null
                    i = close + 3
                }
                text.startsWith("<meta", i, ignoreCase = true) && i + 5 < end && (isSpace(text[i + 5]) || text[i + 5] == '/') -> {
                    val reader = AttributeReader(text, i + 5)
                    var pragma = false
                    var needPragma: Boolean? = null
                    var charset: String? = null
                    val seen = HashSet<String>()
                    while (reader.next()) {
                        if (!seen.add(reader.name)) continue
                        when (reader.name) {
                            "http-equiv" -> if (reader.value == "content-type") pragma = true
                            "content" -> if (charset == null) charsetFromContent(reader.value)?.let { charset = it; needPragma = true }
                            "charset" -> { charset = WebEncoding.forLabel(reader.value); needPragma = false }
                        }
                    }
                    i = reader.at
                    val found = charset
                    if (needPragma != null && !(needPragma && !pragma) && found != null) return forMeta(found)
                }
                i + 1 < end && (isLetter(text[i + 1]) || text[i + 1] == '/' && i + 2 < end && isLetter(text[i + 2])) -> {
                    while (i < end && !isSpace(text[i]) && text[i] != '>') i++
                    val reader = AttributeReader(text, i)
                    while (reader.next()) Unit
                    i = reader.at
                }
                i + 1 < end && (text[i + 1] == '!' || text[i + 1] == '/' || text[i + 1] == '?') -> {
                    val close = text.indexOf('>', i)
                    if (close < 0) return null
                    i = close + 1
                }
                else -> i++
            }
        }
        return null
    }

    /** What an encoding that a `<meta>` names stands for: a page that a scanner of bytes can read is not UTF-16. */
    public fun forMeta(encoding: String): String = when (encoding) {
        "UTF-16BE", "UTF-16LE" -> "UTF-8"
        "x-user-defined" -> "windows-1252"
        else -> encoding
    }

    /** The encoding in the `content` of a `<meta http-equiv="Content-Type">`, such as `text/html; charset=utf-8`. */
    public fun charsetFromContent(content: String): String? {
        var i = 0
        while (true) {
            i = content.indexOf("charset", i, ignoreCase = true)
            if (i < 0) return null
            i += 7
            while (i < content.length && isSpace(content[i])) i++
            if (i >= content.length || content[i] != '=') continue
            i++
            while (i < content.length && isSpace(content[i])) i++
            if (i >= content.length) return null
            val c = content[i]
            if (c == '"' || c == '\'') {
                val close = content.indexOf(c, i + 1)
                return if (close < 0) null else WebEncoding.forLabel(content.substring(i + 1, close))
            }
            var end = i
            while (end < content.length && !isSpace(content[end]) && content[end] != ';') end++
            return WebEncoding.forLabel(content.substring(i, end))
        }
    }

    private fun isSpace(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000C'
    private fun isLetter(c: Char) = c in 'a'..'z' || c in 'A'..'Z'

    private class AttributeReader(val text: String, var at: Int) {
        var name = ""
        var value = ""

        fun next(): Boolean {
            while (at < text.length && (isSpace(text[at]) || text[at] == '/')) at++
            if (at >= text.length) return false
            if (text[at] == '>') { at++; return false }
            val from = at
            while (at < text.length && !(text[at] == '=' && at > from) && !isSpace(text[at]) && text[at] != '/' && text[at] != '>') at++
            name = text.substring(from, at).lowercase()
            value = ""
            while (at < text.length && isSpace(text[at])) at++
            if (at >= text.length || text[at] != '=') return true
            at++
            while (at < text.length && isSpace(text[at])) at++
            if (at >= text.length) return true
            val quote = text[at]
            if (quote == '"' || quote == '\'') {
                val close = text.indexOf(quote, at + 1)
                val end = if (close < 0) text.length else close
                value = text.substring(at + 1, end).lowercase()
                at = minOf(end + 1, text.length)
            } else {
                val start = at
                while (at < text.length && !isSpace(text[at]) && text[at] != '>') at++
                value = text.substring(start, at).lowercase()
            }
            return true
        }
    }

    // The guess.

    /** Guesses the encoding of [bytes] when nothing names it. */
    public fun guess(bytes: ByteArray, topLevelDomain: String? = null): Result {
        if (bytes.all { it >= 0 }) {
            if (hasIso2022JpEscape(bytes)) return Result("ISO-2022-JP", Source.GUESSED)
            return Result(fallbackFor(topLevelDomain), Source.DEFAULT)
        }
        if (isUtf8(bytes)) return Result("UTF-8", Source.GUESSED)
        val fallback = fallbackFor(topLevelDomain)
        var best: String? = null
        var bestScore = 0.0
        for (encoding in MULTI_BYTE) {
            var score = multiByteScore(bytes, encoding) ?: continue
            if (encoding == fallback) score += 0.15
            if (score > bestScore) { bestScore = score; best = encoding }
        }
        if (best != null && bestScore >= 0.6) return Result(best, Source.GUESSED)
        if (fallback in MULTI_BYTE) return Result("windows-1252", Source.DEFAULT)
        val cyrillic = cyrillicEncoding(bytes)
        if (cyrillic != null) return Result(cyrillic, Source.GUESSED)
        return Result(fallback, if (fallback == "windows-1252") Source.DEFAULT else Source.GUESSED)
    }

    private val MULTI_BYTE = listOf("Shift_JIS", "EUC-JP", "EUC-KR", "GBK", "Big5")

    private fun fallbackFor(topLevelDomain: String?): String = when (topLevelDomain?.lowercase()) {
        "ru", "su", "by", "bg", "ua", "rs", "mk", "kz" -> "windows-1251"
        "jp" -> "Shift_JIS"
        "kr" -> "EUC-KR"
        "cn" -> "GBK"
        "tw", "hk", "mo" -> "Big5"
        "gr", "cy" -> "ISO-8859-7"
        "tr", "az" -> "windows-1254"
        "il" -> "windows-1255"
        "ir", "eg", "sa", "ae", "ma", "dz", "tn", "iq", "sy", "jo", "lb" -> "windows-1256"
        "lt", "lv", "ee" -> "windows-1257"
        "vn" -> "windows-1258"
        "th" -> "windows-874"
        "pl", "cz", "sk", "hu", "si", "hr", "ro", "ba", "al" -> "windows-1250"
        else -> "windows-1252"
    }

    private fun hasIso2022JpEscape(bytes: ByteArray): Boolean {
        for (i in 0 until bytes.size - 2) {
            if (bytes[i].toInt() == 0x1B && (bytes[i + 1].toInt() == 0x24 && (bytes[i + 2].toInt() == 0x40 || bytes[i + 2].toInt() == 0x42))) return true
        }
        return false
    }

    /** Whether the bytes are UTF-8. A character that the end cuts in two is fine. */
    private fun isUtf8(bytes: ByteArray): Boolean {
        val decoder = WebDecoder("UTF-8", fatal = true, ignoreBom = true)
        return decoder.decode(bytes, flush = false) != null
    }

    /** The share of the characters outside ASCII that are common in [encoding], or null when the bytes are not of it. */
    private fun multiByteScore(bytes: ByteArray, encoding: String): Double? {
        val decoder = WebDecoder(encoding, fatal = false, ignoreBom = true)
        val text = decoder.decode(bytes, flush = false) ?: return null
        var common = 0.0
        var total = 0
        var errors = 0
        for (c in text) {
            val code = c.code
            if (code < 0x80) continue
            total++
            when {
                c == '\uFFFD' || code in 0xE000..0xF8FF -> errors++
                code in 0x3041..0x3096 -> common += if (encoding == "Shift_JIS" || encoding == "EUC-JP") 1.0 else 0.2
                code in 0x30A1..0x30FC -> common += if (encoding == "Shift_JIS" || encoding == "EUC-JP") 0.9 else 0.2
                code in 0xFF61..0xFF9F -> common += 0.1
                code in 0xAC00..0xD7A3 -> common += if (encoding == "EUC-KR") 1.0 else 0.0
                code in 0x3000..0x3002 || code in 0xFF01..0xFF5E -> common += 0.9
                // The first level of each national set, which its plane keeps for the common characters.
                code in 0x4E00..0x9FFF -> common += when (encoding) {
                    "GBK" -> 0.85
                    "Big5" -> 0.86
                    "EUC-KR" -> 0.3
                    else -> 0.7
                }
                else -> common += 0.05
            }
        }
        if (total == 0 || errors * 50 > total) return null
        return common / total
    }

    /** windows-1251 or KOI8-R when nearly every letter outside ASCII would be a Russian one, mostly in lower case. */
    private fun cyrillicEncoding(bytes: ByteArray): String? {
        var high = 0
        var lower1251 = 0
        var lowerKoi = 0
        var runs = 0
        var previousHigh = false
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            if (v < 0x80) { previousHigh = false; continue }
            high++
            if (previousHigh) runs++
            previousHigh = true
            if (v >= 0xE0) lower1251++
            if (v in 0xC0..0xDF) lowerKoi++
        }
        // Words of a Latin script have single letters outside ASCII. A Russian word is a run of them.
        if (high < 8 || runs * 10 < high * 6) return null
        return when {
            lower1251 * 10 >= high * 7 -> "windows-1251"
            lowerKoi * 10 >= high * 7 -> "KOI8-R"
            else -> null
        }
    }
}
