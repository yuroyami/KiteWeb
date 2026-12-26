package io.github.yuroyami.kiteweb.dom

/** A start or end tag. */
internal class TagToken(var name: String, val isEnd: Boolean) {
    var selfClosing = false
    val names = ArrayList<String>(4)
    val values = ArrayList<String>(4)

    fun value(name: String): String? {
        val i = names.indexOf(name)
        return if (i < 0) null else values[i]
    }
}

internal class DoctypeToken {
    var name: String? = null
    var publicId: String? = null
    var systemId: String? = null
    var forceQuirks = false
}

/** What takes the tokens. */
internal interface TokenSink {
    fun characters(text: String)
    fun tag(token: TagToken)
    fun comment(data: String)
    fun doctype(token: DoctypeToken)
    fun instruction(target: String, data: String)
    fun end()

    /** Whether `<![CDATA[` starts a section here: the current node is SVG or MathML. */
    val allowsCData: Boolean
}

/**
 * The tokenizer of the HTML standard. It takes the text in pieces of any size, and it can stop between two tokens,
 * because a script runs before the parser may go on.
 */
internal class HtmlTokenizer(private val sink: TokenSink) {
    enum class State {
        DATA, RCDATA, RAWTEXT, SCRIPT_DATA, PLAINTEXT, TAG_OPEN, END_TAG_OPEN, TAG_NAME,
        RCDATA_LESS, RCDATA_END_OPEN, RCDATA_END_NAME, RAWTEXT_LESS, RAWTEXT_END_OPEN, RAWTEXT_END_NAME,
        SCRIPT_LESS, SCRIPT_END_OPEN, SCRIPT_END_NAME, SCRIPT_ESCAPE_START, SCRIPT_ESCAPE_START_DASH, SCRIPT_ESCAPED,
        SCRIPT_ESCAPED_DASH, SCRIPT_ESCAPED_DASH_DASH, SCRIPT_ESCAPED_LESS, SCRIPT_ESCAPED_END_OPEN, SCRIPT_ESCAPED_END_NAME,
        SCRIPT_DOUBLE_START, SCRIPT_DOUBLE, SCRIPT_DOUBLE_DASH, SCRIPT_DOUBLE_DASH_DASH, SCRIPT_DOUBLE_LESS, SCRIPT_DOUBLE_END,
        BEFORE_ATTRIBUTE_NAME, ATTRIBUTE_NAME, AFTER_ATTRIBUTE_NAME, BEFORE_ATTRIBUTE_VALUE, VALUE_DOUBLE, VALUE_SINGLE,
        VALUE_UNQUOTED, AFTER_VALUE, SELF_CLOSING, BOGUS_COMMENT, MARKUP_DECLARATION, COMMENT_START, COMMENT_START_DASH,
        COMMENT, COMMENT_LESS, COMMENT_LESS_BANG, COMMENT_LESS_BANG_DASH, COMMENT_LESS_BANG_DASH_DASH, COMMENT_END_DASH,
        COMMENT_END, COMMENT_END_BANG, DOCTYPE, BEFORE_DOCTYPE_NAME, DOCTYPE_NAME, AFTER_DOCTYPE_NAME, AFTER_PUBLIC_KEYWORD,
        BEFORE_PUBLIC_ID, PUBLIC_ID_DOUBLE, PUBLIC_ID_SINGLE, AFTER_PUBLIC_ID, BETWEEN_IDS, AFTER_SYSTEM_KEYWORD,
        BEFORE_SYSTEM_ID, SYSTEM_ID_DOUBLE, SYSTEM_ID_SINGLE, AFTER_SYSTEM_ID, BOGUS_DOCTYPE, CDATA, CDATA_BRACKET, CDATA_END,
        PI_OPEN, PI_TARGET, AFTER_PI_TARGET, PI_DATA, PI_QUESTION,
    }

    var state: State = State.DATA

    /** The name of the last start tag. Only its end tag ends a `<title>` or a `<script>`. */
    var lastStartTag: String = ""

    private var buffer = CharArray(4096)
    private var pos = 0
    private var end = 0
    private var closed = false
    private var finished = false
    private var lastWasReturn = false

    private val text = StringBuilder()
    private val temp = StringBuilder()
    private val attributeName = StringBuilder()
    private val attributeValue = StringBuilder()
    private var hasAttribute = false
    private var tag = TagToken("", false)
    private val tagName = StringBuilder()
    private val comment = StringBuilder()
    private var doctype = DoctypeToken()
    private val doctypeText = StringBuilder()
    private var target = ""

    /** Set by the sink to stop after the present token. */
    var paused = false

    /** How many characters wait between the place of the parser and the insertion point of `document.write`. */
    var writeOffset = 0

    /** Adds [more] to the end of the page. */
    fun append(more: CharSequence) = insert(more, end)

    /** Adds [more] at the insertion point, as `document.write` does. */
    fun write(more: CharSequence) {
        val before = end
        insert(more, pos + writeOffset)
        writeOffset += end - before
    }

    private fun insert(more: CharSequence, at: Int) {
        val need = end - pos + more.length
        var place = at
        if (end + more.length > buffer.size) {
            val target = if (need * 2 > buffer.size) CharArray(maxOf(need * 2, buffer.size * 2)) else buffer
            buffer.copyInto(target, 0, pos, end)
            buffer = target
            place -= pos
            end -= pos
            pos = 0
        }
        val atEnd = place == end
        val chars = CharArray(more.length)
        var n = 0
        var previousReturn = atEnd && lastWasReturn
        for (c in more) {
            if (c == '\r') chars[n++] = '\n' else if (c != '\n' || !previousReturn) chars[n++] = c
            previousReturn = c == '\r'
        }
        if (atEnd && more.isNotEmpty()) lastWasReturn = previousReturn
        if (!atEnd) buffer.copyInto(buffer, place + n, place, end)
        chars.copyInto(buffer, place, 0, n)
        end += n
    }

    /** The page has no more text. */
    fun close() {
        closed = true
    }

    val isFinished: Boolean get() = finished

    /** The text that waits, for the scanner that runs ahead. */
    fun waiting(limit: Int): String = buffer.concatToString(pos, minOf(end, pos + limit))

    /** Drops the text that waits. */
    fun abandon() {
        pos = end
        writeOffset = 0
    }

    /** Reads tokens until the text ends, or the sink pauses. With [stopAt] it stops at the insertion point. */
    fun run(stopAtInsertionPoint: Boolean = false) {
        while (!finished && !paused) {
            if (stopAtInsertionPoint && writeOffset <= 0) break
            val before = pos
            if (!step()) break
            if (stopAtInsertionPoint) writeOffset -= pos - before
        }
        flush()
    }

    private fun flush() {
        if (text.isEmpty()) return
        val out = text.toString()
        text.setLength(0)
        sink.characters(out)
    }

    /** Whether [length] more characters are there, or the page is closed. */
    private fun has(length: Int) = end - pos >= length || closed

    private fun emitTag() {
        finishAttribute()
        flush()
        tag.name = tagName.toString()
        if (tag.isEnd) { tag.names.clear(); tag.values.clear() } else lastStartTag = tag.name
        state = State.DATA
        sink.tag(tag)
    }

    private fun startTag(isEnd: Boolean) {
        tag = TagToken("", isEnd)
        tagName.setLength(0)
        hasAttribute = false
    }

    private fun startAttribute() {
        finishAttribute()
        hasAttribute = true
        attributeName.setLength(0)
        attributeValue.setLength(0)
    }

    private fun finishAttribute() {
        if (!hasAttribute) return
        hasAttribute = false
        val name = attributeName.toString()
        // The first one of a name counts.
        if (name in tag.names) return
        tag.names.add(name)
        tag.values.add(attributeValue.toString())
    }

    private fun emitComment() {
        flush()
        state = State.DATA
        sink.comment(comment.toString())
    }

    private fun emitDoctype() {
        flush()
        state = State.DATA
        sink.doctype(doctype)
    }

    private fun emitEnd() {
        flush()
        finished = true
        sink.end()
    }

    private fun isAlpha(c: Int) = c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code
    private fun isDigit(c: Int) = c in '0'.code..'9'.code
    private fun isSpace(c: Int) = c == ' '.code || c == '\n'.code || c == '\t'.code || c == 0x0C
    private fun lower(c: Int): Char = if (c in 'A'.code..'Z'.code) (c + 32).toChar() else if (c == 0) '\uFFFD' else c.toChar()

    /** Reads one character, or a few that belong together. False when more text has to come first. */
    private fun step(): Boolean {
        val c: Int
        if (pos < end) c = buffer[pos].code else {
            if (!closed) return false
            c = EOF
        }
        when (state) {
            State.DATA -> when (c) {
                '&'.code -> return reference(inAttribute = false)
                '<'.code -> { pos++; state = State.TAG_OPEN }
                EOF -> emitEnd()
                else -> plainRun(false)
            }
            State.RCDATA -> when (c) {
                '&'.code -> return reference(inAttribute = false)
                '<'.code -> { pos++; state = State.RCDATA_LESS }
                EOF -> emitEnd()
                0 -> { pos++; text.append('\uFFFD') }
                else -> plainRun(true)
            }
            State.RAWTEXT, State.SCRIPT_DATA -> when (c) {
                '<'.code -> { pos++; state = if (state == State.RAWTEXT) State.RAWTEXT_LESS else State.SCRIPT_LESS }
                EOF -> emitEnd()
                0 -> { pos++; text.append('\uFFFD') }
                else -> { pos++; text.append(c.toChar()); while (pos < end && buffer[pos] != '<' && buffer[pos] != '\u0000') text.append(buffer[pos++]) }
            }
            State.PLAINTEXT -> when (c) {
                EOF -> emitEnd()
                0 -> { pos++; text.append('\uFFFD') }
                else -> { pos++; text.append(c.toChar()) }
            }
            State.TAG_OPEN -> when {
                c == '!'.code -> { pos++; state = State.MARKUP_DECLARATION }
                c == '/'.code -> { pos++; state = State.END_TAG_OPEN }
                isAlpha(c) -> { startTag(false); state = State.TAG_NAME }
                c == '?'.code -> { pos++; temp.setLength(0); state = State.PI_OPEN }
                else -> { text.append('<'); state = State.DATA }
            }
            State.END_TAG_OPEN -> when {
                isAlpha(c) -> { startTag(true); state = State.TAG_NAME }
                c == '>'.code -> { pos++; state = State.DATA }
                c == EOF -> { text.append("</"); emitEnd() }
                else -> { comment.setLength(0); state = State.BOGUS_COMMENT }
            }
            State.TAG_NAME -> {
                var at = c
                while (true) {
                    when {
                        isSpace(at) -> { pos++; state = State.BEFORE_ATTRIBUTE_NAME; return true }
                        at == '/'.code -> { pos++; state = State.SELF_CLOSING; return true }
                        at == '>'.code -> { pos++; emitTag(); return true }
                        at == EOF -> { emitEnd(); return true }
                    }
                    pos++
                    tagName.append(lower(at))
                    if (pos >= end) return true
                    at = buffer[pos].code
                }
            }
            State.RCDATA_LESS -> endOpen(c, State.RCDATA_END_OPEN, State.RCDATA)
            State.RCDATA_END_OPEN -> endName(c, State.RCDATA_END_NAME, State.RCDATA)
            State.RCDATA_END_NAME -> rawEnd(c, State.RCDATA)
            State.RAWTEXT_LESS -> endOpen(c, State.RAWTEXT_END_OPEN, State.RAWTEXT)
            State.RAWTEXT_END_OPEN -> endName(c, State.RAWTEXT_END_NAME, State.RAWTEXT)
            State.RAWTEXT_END_NAME -> rawEnd(c, State.RAWTEXT)
            State.SCRIPT_LESS -> if (c == '!'.code) { pos++; text.append("<!"); state = State.SCRIPT_ESCAPE_START } else endOpen(c, State.SCRIPT_END_OPEN, State.SCRIPT_DATA)
            State.SCRIPT_END_OPEN -> endName(c, State.SCRIPT_END_NAME, State.SCRIPT_DATA)
            State.SCRIPT_END_NAME -> rawEnd(c, State.SCRIPT_DATA)
            State.SCRIPT_ESCAPE_START -> if (c == '-'.code) { pos++; text.append('-'); state = State.SCRIPT_ESCAPE_START_DASH } else state = State.SCRIPT_DATA
            State.SCRIPT_ESCAPE_START_DASH -> if (c == '-'.code) { pos++; text.append('-'); state = State.SCRIPT_ESCAPED_DASH_DASH } else state = State.SCRIPT_DATA
            State.SCRIPT_ESCAPED, State.SCRIPT_ESCAPED_DASH, State.SCRIPT_ESCAPED_DASH_DASH -> when (c) {
                '-'.code -> { pos++; text.append('-'); state = if (state == State.SCRIPT_ESCAPED) State.SCRIPT_ESCAPED_DASH else State.SCRIPT_ESCAPED_DASH_DASH }
                '<'.code -> { pos++; state = State.SCRIPT_ESCAPED_LESS }
                EOF -> emitEnd()
                '>'.code -> { pos++; text.append('>'); state = if (state == State.SCRIPT_ESCAPED_DASH_DASH) State.SCRIPT_DATA else State.SCRIPT_ESCAPED }
                else -> { pos++; text.append(if (c == 0) '\uFFFD' else c.toChar()); state = State.SCRIPT_ESCAPED }
            }
            State.SCRIPT_ESCAPED_LESS -> when {
                isAlpha(c) -> { temp.setLength(0); text.append('<'); state = State.SCRIPT_DOUBLE_START }
                else -> endOpen(c, State.SCRIPT_ESCAPED_END_OPEN, State.SCRIPT_ESCAPED)
            }
            State.SCRIPT_ESCAPED_END_OPEN -> endName(c, State.SCRIPT_ESCAPED_END_NAME, State.SCRIPT_ESCAPED)
            State.SCRIPT_ESCAPED_END_NAME -> rawEnd(c, State.SCRIPT_ESCAPED)
            State.SCRIPT_DOUBLE_START, State.SCRIPT_DOUBLE_END -> {
                val starts = state == State.SCRIPT_DOUBLE_START
                when {
                    isSpace(c) || c == '/'.code || c == '>'.code -> {
                        pos++
                        text.append(c.toChar())
                        state = if ((temp.toString() == "script") == starts) State.SCRIPT_DOUBLE else State.SCRIPT_ESCAPED
                    }
                    isAlpha(c) -> { pos++; temp.append(lower(c)); text.append(c.toChar()) }
                    else -> state = if (starts) State.SCRIPT_ESCAPED else State.SCRIPT_DOUBLE
                }
            }
            State.SCRIPT_DOUBLE, State.SCRIPT_DOUBLE_DASH, State.SCRIPT_DOUBLE_DASH_DASH -> when (c) {
                '-'.code -> { pos++; text.append('-'); state = if (state == State.SCRIPT_DOUBLE) State.SCRIPT_DOUBLE_DASH else State.SCRIPT_DOUBLE_DASH_DASH }
                '<'.code -> { pos++; text.append('<'); state = State.SCRIPT_DOUBLE_LESS }
                EOF -> emitEnd()
                '>'.code -> { pos++; text.append('>'); state = if (state == State.SCRIPT_DOUBLE_DASH_DASH) State.SCRIPT_DATA else State.SCRIPT_DOUBLE }
                else -> { pos++; text.append(if (c == 0) '\uFFFD' else c.toChar()); state = State.SCRIPT_DOUBLE }
            }
            State.SCRIPT_DOUBLE_LESS -> if (c == '/'.code) { pos++; temp.setLength(0); text.append('/'); state = State.SCRIPT_DOUBLE_END } else state = State.SCRIPT_DOUBLE
            State.BEFORE_ATTRIBUTE_NAME -> when {
                isSpace(c) -> pos++
                c == '/'.code || c == '>'.code || c == EOF -> state = State.AFTER_ATTRIBUTE_NAME
                else -> {
                    startAttribute()
                    if (c == '='.code) { pos++; attributeName.append('=') }
                    state = State.ATTRIBUTE_NAME
                }
            }
            State.ATTRIBUTE_NAME -> when {
                isSpace(c) || c == '/'.code || c == '>'.code || c == EOF -> state = State.AFTER_ATTRIBUTE_NAME
                c == '='.code -> { pos++; state = State.BEFORE_ATTRIBUTE_VALUE }
                else -> { pos++; attributeName.append(lower(c)) }
            }
            State.AFTER_ATTRIBUTE_NAME -> when {
                isSpace(c) -> pos++
                c == '/'.code -> { pos++; state = State.SELF_CLOSING }
                c == '='.code -> { pos++; state = State.BEFORE_ATTRIBUTE_VALUE }
                c == '>'.code -> { pos++; emitTag() }
                c == EOF -> emitEnd()
                else -> { startAttribute(); state = State.ATTRIBUTE_NAME }
            }
            State.BEFORE_ATTRIBUTE_VALUE -> when {
                isSpace(c) -> pos++
                c == '"'.code -> { pos++; state = State.VALUE_DOUBLE }
                c == '\''.code -> { pos++; state = State.VALUE_SINGLE }
                c == '>'.code -> { pos++; emitTag() }
                else -> state = State.VALUE_UNQUOTED
            }
            State.VALUE_DOUBLE, State.VALUE_SINGLE -> {
                val quote = if (state == State.VALUE_DOUBLE) '"' else '\''
                when (c) {
                    quote.code -> { pos++; state = State.AFTER_VALUE }
                    '&'.code -> return reference(inAttribute = true)
                    EOF -> emitEnd()
                    0 -> { pos++; attributeValue.append('\uFFFD') }
                    else -> {
                        while (pos < end) {
                            val x = buffer[pos]
                            if (x == quote || x == '&' || x == '\u0000') break
                            attributeValue.append(x)
                            pos++
                        }
                    }
                }
            }
            State.VALUE_UNQUOTED -> when {
                isSpace(c) -> { pos++; state = State.BEFORE_ATTRIBUTE_NAME }
                c == '&'.code -> return reference(inAttribute = true)
                c == '>'.code -> { pos++; emitTag() }
                c == EOF -> emitEnd()
                else -> { pos++; attributeValue.append(if (c == 0) '\uFFFD' else c.toChar()) }
            }
            State.AFTER_VALUE -> when {
                isSpace(c) -> { pos++; state = State.BEFORE_ATTRIBUTE_NAME }
                c == '/'.code -> { pos++; state = State.SELF_CLOSING }
                c == '>'.code -> { pos++; emitTag() }
                c == EOF -> emitEnd()
                else -> state = State.BEFORE_ATTRIBUTE_NAME
            }
            State.SELF_CLOSING -> when (c) {
                '>'.code -> { pos++; tag.selfClosing = true; emitTag() }
                EOF -> emitEnd()
                else -> state = State.BEFORE_ATTRIBUTE_NAME
            }
            State.BOGUS_COMMENT -> when (c) {
                '>'.code -> { pos++; emitComment() }
                EOF -> { emitComment(); emitEnd() }
                else -> { pos++; comment.append(if (c == 0) '\uFFFD' else c.toChar()) }
            }
            State.MARKUP_DECLARATION -> {
                // Up to seven characters decide.
                when {
                    c == '-'.code -> {
                        if (!has(2)) return false
                        comment.setLength(0)
                        if (pos + 1 < end && buffer[pos + 1] == '-') { pos += 2; state = State.COMMENT_START } else state = State.BOGUS_COMMENT
                    }
                    c == 'd'.code || c == 'D'.code -> {
                        if (!has(7)) return false
                        if (ahead("doctype", ignoreCase = true)) { pos += 7; state = State.DOCTYPE } else { comment.setLength(0); state = State.BOGUS_COMMENT }
                    }
                    c == '['.code -> {
                        if (!has(7)) return false
                        comment.setLength(0)
                        if (ahead("[CDATA[", ignoreCase = false)) {
                            pos += 7
                            // The tree decides, so it has to see the text before.
                            flush()
                            if (sink.allowsCData) state = State.CDATA else { comment.append("[CDATA["); state = State.BOGUS_COMMENT }
                        } else state = State.BOGUS_COMMENT
                    }
                    else -> { comment.setLength(0); state = State.BOGUS_COMMENT }
                }
            }
            State.COMMENT_START -> when (c) {
                '-'.code -> { pos++; state = State.COMMENT_START_DASH }
                '>'.code -> { pos++; emitComment() }
                else -> state = State.COMMENT
            }
            State.COMMENT_START_DASH -> when (c) {
                '-'.code -> { pos++; state = State.COMMENT_END }
                '>'.code -> { pos++; emitComment() }
                EOF -> { emitComment(); emitEnd() }
                else -> { comment.append('-'); state = State.COMMENT }
            }
            State.COMMENT -> when (c) {
                '<'.code -> { pos++; comment.append('<'); state = State.COMMENT_LESS }
                '-'.code -> { pos++; state = State.COMMENT_END_DASH }
                EOF -> { emitComment(); emitEnd() }
                else -> { pos++; comment.append(if (c == 0) '\uFFFD' else c.toChar()) }
            }
            State.COMMENT_LESS -> when (c) {
                '!'.code -> { pos++; comment.append('!'); state = State.COMMENT_LESS_BANG }
                '<'.code -> { pos++; comment.append('<') }
                else -> state = State.COMMENT
            }
            State.COMMENT_LESS_BANG -> if (c == '-'.code) { pos++; state = State.COMMENT_LESS_BANG_DASH } else state = State.COMMENT
            State.COMMENT_LESS_BANG_DASH -> if (c == '-'.code) { pos++; state = State.COMMENT_LESS_BANG_DASH_DASH } else state = State.COMMENT_END_DASH
            State.COMMENT_LESS_BANG_DASH_DASH -> state = State.COMMENT_END
            State.COMMENT_END_DASH -> when (c) {
                '-'.code -> { pos++; state = State.COMMENT_END }
                EOF -> { emitComment(); emitEnd() }
                else -> { comment.append('-'); state = State.COMMENT }
            }
            State.COMMENT_END -> when (c) {
                '>'.code -> { pos++; emitComment() }
                '!'.code -> { pos++; state = State.COMMENT_END_BANG }
                '-'.code -> { pos++; comment.append('-') }
                EOF -> { emitComment(); emitEnd() }
                else -> { comment.append("--"); state = State.COMMENT }
            }
            State.COMMENT_END_BANG -> when (c) {
                '-'.code -> { pos++; comment.append("--!"); state = State.COMMENT_END_DASH }
                '>'.code -> { pos++; emitComment() }
                EOF -> { emitComment(); emitEnd() }
                else -> { comment.append("--!"); state = State.COMMENT }
            }
            else -> return declaration(c)
        }
        return true
    }

    /** The states of a doctype, a CDATA section and a processing instruction. */
    private fun declaration(c: Int): Boolean {
        when (state) {
            State.DOCTYPE -> {
                doctype = DoctypeToken()
                when {
                    isSpace(c) -> { pos++; state = State.BEFORE_DOCTYPE_NAME }
                    c == EOF -> { doctype.forceQuirks = true; emitDoctype(); emitEnd() }
                    else -> state = State.BEFORE_DOCTYPE_NAME
                }
            }
            State.BEFORE_DOCTYPE_NAME -> when {
                isSpace(c) -> pos++
                c == '>'.code -> { pos++; doctype.forceQuirks = true; emitDoctype() }
                c == EOF -> { doctype.forceQuirks = true; emitDoctype(); emitEnd() }
                else -> { pos++; doctypeText.setLength(0); doctypeText.append(lower(c)); state = State.DOCTYPE_NAME }
            }
            State.DOCTYPE_NAME -> when {
                isSpace(c) -> { pos++; doctype.name = doctypeText.toString(); state = State.AFTER_DOCTYPE_NAME }
                c == '>'.code -> { pos++; doctype.name = doctypeText.toString(); emitDoctype() }
                c == EOF -> { doctype.name = doctypeText.toString(); doctype.forceQuirks = true; emitDoctype(); emitEnd() }
                else -> { pos++; doctypeText.append(lower(c)) }
            }
            State.AFTER_DOCTYPE_NAME -> when {
                isSpace(c) -> pos++
                c == '>'.code -> { pos++; emitDoctype() }
                c == EOF -> { doctype.forceQuirks = true; emitDoctype(); emitEnd() }
                else -> {
                    if (!has(6)) return false
                    when {
                        ahead("public", ignoreCase = true) -> { pos += 6; state = State.AFTER_PUBLIC_KEYWORD }
                        ahead("system", ignoreCase = true) -> { pos += 6; state = State.AFTER_SYSTEM_KEYWORD }
                        else -> { doctype.forceQuirks = true; state = State.BOGUS_DOCTYPE }
                    }
                }
            }
            State.AFTER_PUBLIC_KEYWORD, State.BEFORE_PUBLIC_ID -> when {
                isSpace(c) -> { pos++; state = State.BEFORE_PUBLIC_ID }
                c == '"'.code -> { pos++; doctypeText.setLength(0); state = State.PUBLIC_ID_DOUBLE }
                c == '\''.code -> { pos++; doctypeText.setLength(0); state = State.PUBLIC_ID_SINGLE }
                c == '>'.code -> { pos++; doctype.forceQuirks = true; emitDoctype() }
                c == EOF -> { doctype.forceQuirks = true; emitDoctype(); emitEnd() }
                else -> { doctype.forceQuirks = true; state = State.BOGUS_DOCTYPE }
            }
            State.PUBLIC_ID_DOUBLE, State.PUBLIC_ID_SINGLE, State.SYSTEM_ID_DOUBLE, State.SYSTEM_ID_SINGLE -> {
                val public = state == State.PUBLIC_ID_DOUBLE || state == State.PUBLIC_ID_SINGLE
                val quote = if (state == State.PUBLIC_ID_DOUBLE || state == State.SYSTEM_ID_DOUBLE) '"'.code else '\''.code
                fun store() { if (public) doctype.publicId = doctypeText.toString() else doctype.systemId = doctypeText.toString() }
                when (c) {
                    quote -> { pos++; store(); state = if (public) State.AFTER_PUBLIC_ID else State.AFTER_SYSTEM_ID }
                    '>'.code -> { pos++; store(); doctype.forceQuirks = true; emitDoctype() }
                    EOF -> { store(); doctype.forceQuirks = true; emitDoctype(); emitEnd() }
                    else -> { pos++; doctypeText.append(if (c == 0) '\uFFFD' else c.toChar()) }
                }
            }
            State.AFTER_PUBLIC_ID, State.BETWEEN_IDS -> when {
                isSpace(c) -> { pos++; state = State.BETWEEN_IDS }
                c == '>'.code -> { pos++; emitDoctype() }
                c == '"'.code -> { pos++; doctypeText.setLength(0); state = State.SYSTEM_ID_DOUBLE }
                c == '\''.code -> { pos++; doctypeText.setLength(0); state = State.SYSTEM_ID_SINGLE }
                c == EOF -> { doctype.forceQuirks = true; emitDoctype(); emitEnd() }
                else -> { doctype.forceQuirks = true; state = State.BOGUS_DOCTYPE }
            }
            State.AFTER_SYSTEM_KEYWORD, State.BEFORE_SYSTEM_ID -> when {
                isSpace(c) -> { pos++; state = State.BEFORE_SYSTEM_ID }
                c == '"'.code -> { pos++; doctypeText.setLength(0); state = State.SYSTEM_ID_DOUBLE }
                c == '\''.code -> { pos++; doctypeText.setLength(0); state = State.SYSTEM_ID_SINGLE }
                c == '>'.code -> { pos++; doctype.forceQuirks = true; emitDoctype() }
                c == EOF -> { doctype.forceQuirks = true; emitDoctype(); emitEnd() }
                else -> { doctype.forceQuirks = true; state = State.BOGUS_DOCTYPE }
            }
            State.AFTER_SYSTEM_ID -> when {
                isSpace(c) -> pos++
                c == '>'.code -> { pos++; emitDoctype() }
                c == EOF -> { doctype.forceQuirks = true; emitDoctype(); emitEnd() }
                else -> state = State.BOGUS_DOCTYPE
            }
            State.BOGUS_DOCTYPE -> when (c) {
                '>'.code -> { pos++; emitDoctype() }
                EOF -> { emitDoctype(); emitEnd() }
                else -> pos++
            }
            State.CDATA -> when (c) {
                ']'.code -> { pos++; state = State.CDATA_BRACKET }
                EOF -> emitEnd()
                else -> { pos++; text.append(c.toChar()) }
            }
            State.CDATA_BRACKET -> if (c == ']'.code) { pos++; state = State.CDATA_END } else { text.append(']'); state = State.CDATA }
            State.CDATA_END -> when (c) {
                ']'.code -> { pos++; text.append(']') }
                '>'.code -> { pos++; state = State.DATA }
                else -> { text.append("]]"); state = State.CDATA }
            }
            State.PI_OPEN -> when {
                isAlpha(c) || c == '_'.code -> state = State.PI_TARGET
                c == EOF -> emitEnd()
                else -> { comment.setLength(0); comment.append('?'); state = State.BOGUS_COMMENT }
            }
            State.PI_TARGET -> when {
                isSpace(c) || c == '?'.code || c == '>'.code -> {
                    target = temp.toString()
                    if (target.equalsIgnoreAsciiCase("xml") || target.equalsIgnoreAsciiCase("xml-stylesheet")) {
                        comment.setLength(0)
                        comment.append('?').append(target)
                        state = State.BOGUS_COMMENT
                    } else {
                        temp.setLength(0)
                        state = State.AFTER_PI_TARGET
                    }
                }
                isAlpha(c) || isDigit(c) || c == '-'.code || c == '_'.code -> { pos++; temp.append(c.toChar()) }
                c == EOF -> emitEnd()
                else -> { comment.setLength(0); comment.append('?').append(temp); state = State.BOGUS_COMMENT }
            }
            State.AFTER_PI_TARGET -> if (isSpace(c)) pos++ else state = State.PI_DATA
            State.PI_DATA, State.PI_QUESTION -> when (c) {
                '>'.code -> { pos++; flush(); state = State.DATA; sink.instruction(target, temp.toString()) }
                EOF -> emitEnd()
                else -> if (state == State.PI_QUESTION) { temp.append('?'); state = State.PI_DATA }
                else { pos++; if (c == '?'.code) state = State.PI_QUESTION else temp.append(c.toChar()) }
            }
            else -> error("no state $state")
        }
        return true
    }

    /** A run of plain text of the data states. */
    private fun plainRun(rcdata: Boolean) {
        val from = pos
        while (pos < end) {
            val c = buffer[pos]
            if (c == '<' || c == '&' || rcdata && c == '\u0000') break
            pos++
        }
        text.appendRange(buffer, from, pos)
    }

    private fun ahead(word: String, ignoreCase: Boolean): Boolean {
        if (end - pos < word.length) return false
        for (i in word.indices) {
            val c = buffer[pos + i]
            if (c != word[i] && !(ignoreCase && c in 'A'..'Z' && c + 32 == word[i])) return false
        }
        return true
    }

    private fun endOpen(c: Int, next: State, back: State) {
        if (c == '/'.code) { pos++; temp.setLength(0); state = next } else { text.append('<'); state = back }
    }

    private fun endName(c: Int, next: State, back: State) {
        if (isAlpha(c)) { startTag(true); temp.setLength(0); state = next } else { text.append("</"); state = back }
    }

    private fun rawEnd(c: Int, back: State) {
        val fits = tagName.length == lastStartTag.length && tagName.toString() == lastStartTag
        when {
            isAlpha(c) -> { pos++; tagName.append(lower(c)); temp.append(c.toChar()) }
            fits && isSpace(c) -> { pos++; state = State.BEFORE_ATTRIBUTE_NAME }
            fits && c == '/'.code -> { pos++; state = State.SELF_CLOSING }
            fits && c == '>'.code -> { pos++; emitTag() }
            else -> { text.append("</").append(temp); state = back }
        }
    }

    /** Reads a character reference as a whole. False when its end has not arrived. */
    private fun reference(inAttribute: Boolean): Boolean {
        val out = if (inAttribute) attributeValue else text
        var i = pos + 1
        if (i >= end) {
            if (!closed) return false
            pos++
            out.append('&')
            return true
        }
        val first = buffer[i].code
        if (first == '#'.code) {
            i++
            if (i >= end && !closed) return false
            val hex = i < end && (buffer[i] == 'x' || buffer[i] == 'X')
            if (hex) i++
            val digits = i
            var value = 0
            while (i < end) {
                val d = buffer[i].digitToIntOrNull(if (hex) 16 else 10)?.takeIf { buffer[i].code < 0x80 } ?: break
                value = if (value > 0x10FFFF) value else value * (if (hex) 16 else 10) + d
                i++
            }
            if (i >= end && !closed) return false
            if (i == digits) {
                out.append('&')
                pos++
                return true
            }
            if (i < end && buffer[i] == ';') i++
            pos = i
            appendCodePoint(out, numeric(value))
            return true
        }
        if (!isAlpha(first) && !isDigit(first)) {
            pos++
            out.append('&')
            return true
        }
        while (i < end && i - pos <= HtmlEntities.LONGEST + 1 && (isAlpha(buffer[i].code) || isDigit(buffer[i].code))) i++
        if (i >= end && !closed && i - pos <= HtmlEntities.LONGEST + 1) return false
        val name = buffer.concatToString(pos + 1, i)
        if (i < end && buffer[i] == ';') {
            val found = HtmlEntities.lookup(name)
            if (found != null) {
                pos = i + 1
                out.append(found)
                return true
            }
        }
        val bare = HtmlEntities.longestBare(name)
        if (bare == null) {
            pos++
            out.append('&')
            return true
        }
        val after = pos + 1 + bare.length
        val next = if (after < end) buffer[after].code else EOF
        if (inAttribute && (next == '='.code || isAlpha(next) || isDigit(next))) {
            pos++
            out.append('&')
            return true
        }
        pos = after
        out.append(HtmlEntities.lookup(bare))
        return true
    }

    private fun numeric(value: Int): Int = when {
        value == 0 || value > 0x10FFFF || value in 0xD800..0xDFFF -> 0xFFFD
        value in 0x80..0x9F -> WINDOWS_1252[value - 0x80].code.let { if (it == 0) value else it }
        else -> value
    }

    private fun appendCodePoint(out: StringBuilder, cp: Int) {
        if (cp < 0x10000) out.append(cp.toChar()) else {
            out.append((0xD7C0 + (cp shr 10)).toChar())
            out.append((0xDC00 + (cp and 0x3FF)).toChar())
        }
    }

    private companion object {
        const val EOF = -1
        const val WINDOWS_1252 =
            "\u20AC\u0000\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0160\u2039\u0152\u0000\u017D\u0000" +
                "\u0000\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u02DC\u2122\u0161\u203A\u0153\u0000\u017E\u0178"
    }
}
