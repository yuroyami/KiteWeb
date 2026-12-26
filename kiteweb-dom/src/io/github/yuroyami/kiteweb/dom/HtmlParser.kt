package io.github.yuroyami.kiteweb.dom

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/**
 * The parser of the HTML standard. It takes a page in pieces, and it stops at the end of each script, because the
 * script may write more of the page and must run before the parser goes on.
 *
 * ```kotlin
 * val parser = HtmlParser(document)
 * parser.write(piece)      // as often as pieces come
 * parser.end()
 * ```
 */
@InternalKiteWebApi
public class HtmlParser(
    /** The page that the parser fills. */
    public val document: KiteDocument,
    private val context: KiteElement? = null,
    private val scripting: Boolean = true,
) {
    private enum class Mode {
        INITIAL, BEFORE_HTML, BEFORE_HEAD, IN_HEAD, IN_HEAD_NOSCRIPT, AFTER_HEAD, IN_BODY, TEXT, IN_TABLE, IN_TABLE_TEXT,
        IN_CAPTION, IN_COLUMN_GROUP, IN_TABLE_BODY, IN_ROW, IN_CELL, IN_TEMPLATE, AFTER_BODY, IN_FRAMESET, AFTER_FRAMESET,
        AFTER_AFTER_BODY, AFTER_AFTER_FRAMESET,
    }

    private val tokenizer = HtmlTokenizer(object : TokenSink {
        override fun characters(text: String) = this@HtmlParser.characters(text)
        override fun tag(token: TagToken) = this@HtmlParser.tag(token)
        override fun comment(data: String) = this@HtmlParser.comment(data)
        override fun doctype(token: DoctypeToken) = this@HtmlParser.doctype(token)
        override fun instruction(target: String, data: String) = this@HtmlParser.instruction(target, data)
        override fun end() = endOfPage()
        override val allowsCData: Boolean get() = open.isNotEmpty() && !adjustedCurrent.isHtml
    })
    private var mode = Mode.INITIAL
    private var originalMode = Mode.INITIAL
    private val templateModes = ArrayList<Mode>()
    private val open = OpenElements()

    /** The list of active formatting elements. Null is a marker. */
    private val formatting = ArrayList<KiteElement?>()
    private var head: KiteElement? = null
    private var form: KiteElement? = null
    private var framesetOk = true
    private var fosterParenting = false
    private var skipNewline = false
    private val tableText = StringBuilder()
    private var tableTextHasInk = false

    /** Whether `<template shadowrootmode>` makes shadow trees. */
    public var allowShadowRoots: Boolean = context == null

    /** Whether the doctype of the page counts. A frame made from `srcdoc` is never in quirks mode. */
    public var isSrcdoc: Boolean = false

    /**
     * Called at the end tag of a script. The parser waits until [resume] when it returns true. Without it, scripts
     * stay in the tree and nothing runs.
     */
    public var onScript: ((KiteElement) -> Boolean)? = null

    /** Called when a `<meta>` names an encoding. */
    public var onEncoding: ((String) -> Unit)? = null

    /** Whether the parser waits for a script. */
    public val isPaused: Boolean get() = tokenizer.paused

    /** Whether the parser has read the end of the page. */
    public val isFinished: Boolean get() = tokenizer.isFinished

    init {
        if (context != null) {
            tokenizer.state = when {
                !context.isHtml -> HtmlTokenizer.State.DATA
                else -> when (context.localName) {
                    "title", "textarea" -> HtmlTokenizer.State.RCDATA
                    "style", "xmp", "iframe", "noembed", "noframes" -> HtmlTokenizer.State.RAWTEXT
                    "script" -> HtmlTokenizer.State.SCRIPT_DATA
                    "noscript" -> if (scripting) HtmlTokenizer.State.RAWTEXT else HtmlTokenizer.State.DATA
                    "plaintext" -> HtmlTokenizer.State.PLAINTEXT
                    else -> HtmlTokenizer.State.DATA
                }
            }
            val root = document.newElement("html", Namespaces.HTML, null)
            document.appendChild(root)
            open.add(root)
            if (context.isHtml("template")) templateModes.add(Mode.IN_TEMPLATE)
            resetMode()
            var up: KiteElement? = context
            while (up != null) {
                if (up.isHtml("form")) { form = up; break }
                up = up.parentElement
            }
        }
    }

    /** Adds the next piece of the page and reads as far as it goes. */
    public fun write(html: CharSequence) {
        tokenizer.append(html)
        if (!isPaused) tokenizer.run()
    }

    /** The page has no more pieces. */
    public fun end() {
        tokenizer.close()
        if (!isPaused) tokenizer.run()
    }

    /** Goes on after a script. */
    public fun resume() {
        tokenizer.paused = false
        tokenizer.writeOffset = 0
        tokenizer.run()
    }

    /**
     * Adds [html] at the place of the running script, as `document.write` does, and reads it. Returns when the
     * written text is read or another script waits.
     */
    public fun documentWrite(html: CharSequence) {
        tokenizer.write(html)
        val wasPaused = tokenizer.paused
        if (pendingScript) return
        tokenizer.paused = false
        tokenizer.run(stopAtInsertionPoint = true)
        if (!tokenizer.paused) tokenizer.paused = wasPaused else pendingScript = true
    }

    /** Whether a script that `document.write` wrote waits for its file. */
    public var pendingScript: Boolean = false

    /** Ends the parser here and drops the rest of the page. */
    public fun abort() {
        tokenizer.abandon()
        tokenizer.close()
        tokenizer.paused = false
        tokenizer.run()
    }

    /** Text that has arrived and was not read, at most [limit] characters. The scanner ahead of the parser reads it. */
    public fun lookahead(limit: Int = 200_000): String = tokenizer.waiting(limit)

    // The stack of open elements.

    private val current: KiteElement get() = open.last()
    private val adjustedCurrent: KiteElement get() = if (open.size == 1 && context != null) context else open.last()


    private fun isCurrent(name: String) = current.isHtml(name)

    private fun pop(): KiteElement {
        val element = open.removeLast()
        popped(element)
        return element
    }

    private fun popped(element: KiteElement) {
        element.isParserInserted = false
        val all = document.listeners
        for (i in all.indices) all[i].parserFinished(element)
        if (element.isHtml("option")) SelectedContent.optionFinished(element)
    }

    private fun popUntil(name: String) {
        while (true) if (pop().isHtml(name)) return
    }

    private fun popUntil(element: KiteElement) {
        while (true) if (pop() === element) return
    }

    private inline fun popUntilOneOf(test: (KiteElement) -> Boolean) {
        while (true) if (test(pop())) return
    }

    private fun isScopeEnd(e: KiteElement): Boolean = when (e.namespace) {
        Namespaces.HTML -> when (e.localName) {
            "applet", "caption", "html", "table", "td", "th", "marquee", "object", "select", "template" -> true
            else -> false
        }
        Namespaces.MATHML -> e.localName in MATHML_TEXT || e.localName == "annotation-xml"
        Namespaces.SVG -> e.localName == "foreignObject" || e.localName == "desc" || e.localName == "title"
        else -> false
    }

    private inline fun inScope(match: (KiteElement) -> Boolean, ends: (KiteElement) -> Boolean): Boolean {
        for (i in open.indices.reversed()) {
            val e = open[i]
            if (match(e)) return true
            if (ends(e)) return false
        }
        return false
    }

    private fun inScope(name: String) = open.has(name) && inScope({ it.isHtml(name) }, { isScopeEnd(it) })
    private fun inScope(element: KiteElement) = inScope({ it === element }, { isScopeEnd(it) })
    private fun inButtonScope(name: String) = open.has(name) && inScope({ it.isHtml(name) }, { isScopeEnd(it) || it.isHtml("button") })
    private fun inListScope(name: String) = open.has(name) && inScope({ it.isHtml(name) }, { isScopeEnd(it) || it.isHtml("ol") || it.isHtml("ul") })
    private fun isTableScopeEnd(e: KiteElement) = e.isHtml && (e.localName == "html" || e.localName == "table" || e.localName == "template")
    private fun inTableScope(name: String) = open.has(name) && inScope({ it.isHtml(name) }, { isTableScopeEnd(it) })
    private fun hasOpen(name: String) = open.has(name)

    /** Whether the parser reads what a `<template>` holds. */
    private val inTemplate: Boolean get() = context?.isHtml("template") == true || hasOpen("template")

    private fun impliedEnd(except: String? = null) {
        while (current.isHtml && current.localName in IMPLIED_END && current.localName != except) pop()
    }

    private fun impliedEndThorough() {
        while (current.isHtml && (current.localName in IMPLIED_END || current.localName in IMPLIED_END_TABLE)) pop()
    }

    private fun closeP() {
        impliedEnd("p")
        popUntil("p")
    }

    private fun closePInButtonScope() {
        if (inButtonScope("p")) closeP()
    }

    // Insertion.

    /** Where the next node goes: its parent, and the node after it. */
    private var placeParent: KiteNode = document
    private var placeBefore: KiteNode? = null

    private fun findPlace(override: KiteElement? = null) {
        var target = override ?: current
        placeBefore = null
        if (fosterParenting && target.isHtml && target.localName in TABLE_PARTS) {
            val table = open.indexOfLast { it.isHtml("table") }
            val template = open.indexOfLast { it.isHtml("template") }
            if (template >= 0 && (table < 0 || template > table)) {
                placeParent = open[template].templateContents!!
                return
            }
            if (table < 0) { placeParent = open[0]; return }
            val parent = open[table].parent
            if (parent != null) {
                placeParent = parent
                placeBefore = open[table]
                return
            }
            target = open[table - 1]
        } else if (override == null && open.size > MAX_DEPTH) {
            // Deeper elements become siblings, as in Chromium.
            target = open[MAX_DEPTH - 1]
        }
        placeParent = target.templateContents ?: target
    }

    private fun insertAtPlace(node: KiteNode) {
        val before = placeBefore
        val parent = placeParent
        if (parent is KiteDocument && node !is KiteElement && node is KiteText) return
        try {
            TreeRules.checkInsert(node, parent, before, null)
        } catch (_: KiteDomException) {
            return
        }
        TreeChanges.insert(node, parent, before)
    }

    private fun insertText(text: String) {
        if (text.isEmpty()) return
        findPlace()
        val parent = placeParent
        if (parent is KiteDocument) return
        val before = placeBefore
        val previous = if (before == null) parent.lastChild else before.previousSibling
        if (previous is KiteText && previous !is KiteCData) previous.append(text)
        else TreeChanges.insert(parent.ownerDocument.createText(text), parent, before)
    }

    private fun insertComment(data: String, parent: KiteNode? = null) {
        if (parent != null) { placeParent = parent; placeBefore = null } else findPlace()
        insertAtPlace(placeParent.ownerDocument.createComment(data))
    }

    private fun createElement(token: TagToken, namespace: String, parent: KiteNode): KiteElement {
        val document = parent.ownerDocument
        val element = document.newElement(token.name, namespace, null)
        for (i in token.names.indices) {
            val name = token.names[i]
            val foreign = if (namespace == Namespaces.HTML) null else FOREIGN_ATTRIBUTES[name]
            element.addParsed(
                if (foreign != null) KiteAttribute(foreign.second, foreign.third, foreign.first, token.values[i])
                else KiteAttribute(document.intern(name), null, null, token.values[i]),
            )
        }
        element.isParserInserted = true
        return element
    }

    private fun insertElement(token: TagToken, namespace: String = Namespaces.HTML): KiteElement {
        findPlace()
        val element = createElement(token, namespace, placeParent)
        if (namespace == Namespaces.HTML && token.name in FORM_ELEMENTS && form != null && !inTemplate && element.attribute("form") == null &&
            (context == null || form !== context) && placeParent.root === form!!.root
        ) parserForms[element] = form!!
        insertAtPlace(element)
        open.add(element)
        return element
    }

    /** The form of each field that stands outside its form in the tree, because the table around it moved it. */
    public val parserForms: HashMap<KiteElement, KiteElement> = HashMap()

    private fun insertNamed(name: String): KiteElement = insertElement(TagToken(name, false))

    private fun insertVoid(token: TagToken): KiteElement = insertElement(token).also { pop() }

    // Active formatting elements.

    private fun pushFormatting(element: KiteElement) {
        var same = 0
        var i = formatting.size - 1
        while (i >= 0) {
            val e = formatting[i] ?: break
            if (e.localName == element.localName && e.namespace == element.namespace && sameAttributes(e, element) && ++same == 3) {
                formatting.removeAt(i)
                break
            }
            i--
        }
        formatting.add(element)
    }

    private fun sameAttributes(a: KiteElement, b: KiteElement): Boolean =
        a.attributes.size == b.attributes.size && a.attributes.all { x -> b.attributes.any { it.name == x.name && it.namespace == x.namespace && it.value == x.value } }

    private fun reconstruct() {
        var i = formatting.size - 1
        if (i < 0) return
        val last = formatting[i]
        if (last == null || last in open) return
        while (i > 0) {
            val e = formatting[i - 1]
            if (e == null || e in open) break
            i--
        }
        while (i < formatting.size) {
            formatting[i] = insertCopy(formatting[i]!!)
            i++
        }
    }

    private fun tokenOf(element: KiteElement): TagToken = TagToken(element.localName, false).also {
        for (a in element.attributes) { it.names.add(a.name); it.values.add(a.value) }
    }

    private fun insertCopy(element: KiteElement): KiteElement = insertElement(tokenOf(element))

    private fun clearFormattingToMarker() {
        while (formatting.isNotEmpty()) if (formatting.removeLast() == null) return
    }

    private fun adoptionAgency(name: String) {
        if (isCurrent(name) && current !in formatting) { pop(); return }
        for (outer in 0 until 8) {
            var at = formatting.size - 1
            while (at >= 0 && formatting[at] != null && !formatting[at]!!.isHtml(name)) at--
            val element = if (at < 0) null else formatting[at]
            if (element == null) { anyOtherEndTag(name); return }
            val stackAt = open.lastIndexOf(element)
            if (stackAt < 0) { formatting.removeAt(at); return }
            if (!inScope(element)) return
            var furthestAt = -1
            for (i in stackAt + 1 until open.size) if (isSpecial(open[i])) { furthestAt = i; break }
            if (furthestAt < 0) {
                popUntil(element)
                formatting.remove(element)
                return
            }
            val furthest = open[furthestAt]
            val ancestor = open[stackAt - 1]
            var bookmark = at
            var last: KiteElement = furthest
            var nodeAt = furthestAt
            var inner = 0
            while (true) {
                inner++
                nodeAt--
                var node = open[nodeAt]
                if (node === element) break
                var inList = formatting.lastIndexOf(node)
                if (inner > 3 && inList >= 0) {
                    formatting.removeAt(inList)
                    if (inList < bookmark) bookmark--
                    inList = -1
                }
                if (inList < 0) { open.removeAt(nodeAt); continue }
                val copy = createElement(tokenOf(node), Namespaces.HTML, ancestor.templateContents ?: ancestor)
                formatting[inList] = copy
                open[nodeAt] = copy
                node = copy
                if (last === furthest) bookmark = inList + 1
                last.remove()
                TreeChanges.insert(last, node, null)
                last = node
            }
            last.remove()
            findPlace(ancestor)
            insertAtPlace(last)
            val copy = createElement(tokenOf(element), Namespaces.HTML, furthest)
            while (true) {
                val child = furthest.firstChild ?: break
                TreeChanges.insert(child, copy, null)
            }
            TreeChanges.insert(copy, furthest, null)
            val old = formatting.lastIndexOf(element)
            formatting.removeAt(old)
            if (old < bookmark) bookmark--
            formatting.add(bookmark, copy)
            open.remove(element)
            open.add(open.lastIndexOf(furthest) + 1, copy)
        }
    }

    private fun anyOtherEndTag(name: String) {
        for (i in open.indices.reversed()) {
            val node = open[i]
            if (node.isHtml(name)) {
                impliedEnd(name)
                while (open.size > i) pop()
                return
            }
            if (isSpecial(node)) return
        }
    }

    private fun isSpecial(e: KiteElement): Boolean = when (e.namespace) {
        Namespaces.HTML -> e.localName in SPECIAL
        Namespaces.MATHML -> e.localName in MATHML_TEXT || e.localName == "annotation-xml"
        Namespaces.SVG -> e.localName == "foreignObject" || e.localName == "desc" || e.localName == "title"
        else -> false
    }

    private fun resetMode() {
        for (i in open.indices.reversed()) {
            val last = i == 0
            val node = if (last && context != null) context else open[i]
            if (!node.isHtml) { if (last) { mode = Mode.IN_BODY; return }; continue }
            when (node.localName) {
                "td", "th" -> if (!last) { mode = Mode.IN_CELL; return }
                "tr" -> { mode = Mode.IN_ROW; return }
                "tbody", "thead", "tfoot" -> { mode = Mode.IN_TABLE_BODY; return }
                "caption" -> { mode = Mode.IN_CAPTION; return }
                "colgroup" -> { mode = Mode.IN_COLUMN_GROUP; return }
                "table" -> { mode = Mode.IN_TABLE; return }
                "template" -> { mode = templateModes.last(); return }
                "head" -> if (!last) { mode = Mode.IN_HEAD; return }
                "body" -> { mode = Mode.IN_BODY; return }
                "frameset" -> { mode = Mode.IN_FRAMESET; return }
                "html" -> { mode = if (head == null) Mode.BEFORE_HEAD else Mode.AFTER_HEAD; return }
            }
            if (last) { mode = Mode.IN_BODY; return }
        }
    }

    // Tokens.

    private fun characters(text: String) {
        var at = 0
        if (skipNewline) {
            skipNewline = false
            if (text[0] == '\n') at = 1
        }
        if (at >= text.length) return
        if (open.isNotEmpty() && !adjustedCurrent.isHtml && !isTextPoint(adjustedCurrent)) {
            foreignText(if (at == 0) text else text.substring(at))
            return
        }
        while (at < text.length) {
            // The rules differ for white space, so each run of it is a token of its own.
            when (mode) {
                Mode.TEXT -> { insertText(text.substring(at)); return }
                Mode.IN_BODY, Mode.IN_CELL, Mode.IN_CAPTION, Mode.IN_TEMPLATE -> { bodyText(text.substring(at)); return }
                else -> Unit
            }
            val space = isAsciiSpace(text[at])
            var end = at
            while (end < text.length && isAsciiSpace(text[end]) == space) end++
            val run = text.substring(at, end)
            if (space) spaces(run) else {
                // The mode can change with the first letter, and the rest then goes by the new mode.
                val before = mode
                ink(run)
                if (mode != before && mode == Mode.IN_BODY) {
                    if (end < text.length) characters(text.substring(end))
                    return
                }
            }
            at = end
        }
    }

    private fun foreignText(text: String) {
        val clean = text.replace('\u0000', '\uFFFD')
        insertText(clean)
        if (text.any { !isAsciiSpace(it) && it != '\u0000' }) framesetOk = false
    }

    private fun bodyText(text: String) {
        val clean = if ('\u0000' in text) text.replace("\u0000", "") else text
        if (clean.isEmpty()) return
        reconstruct()
        insertText(clean)
        if (framesetOk && clean.any { !isAsciiSpace(it) }) framesetOk = false
    }

    private fun spaces(text: String) {
        when (mode) {
            Mode.INITIAL, Mode.BEFORE_HTML, Mode.BEFORE_HEAD -> Unit
            Mode.IN_HEAD, Mode.IN_HEAD_NOSCRIPT, Mode.AFTER_HEAD, Mode.IN_COLUMN_GROUP, Mode.IN_FRAMESET, Mode.AFTER_FRAMESET -> insertText(text)
            Mode.IN_TABLE, Mode.IN_TABLE_BODY, Mode.IN_ROW -> startTableText(text)
            Mode.IN_TABLE_TEXT -> tableText.append(text)
            else -> bodyText(text)
        }
    }

    private fun ink(text: String) {
        while (true) when (mode) {
            Mode.INITIAL -> { noDoctype(); mode = Mode.BEFORE_HTML }
            Mode.BEFORE_HTML -> beforeHtmlElse()
            Mode.BEFORE_HEAD -> beforeHeadElse()
            Mode.IN_HEAD -> { pop(); mode = Mode.AFTER_HEAD }
            Mode.IN_HEAD_NOSCRIPT -> { pop(); mode = Mode.IN_HEAD }
            Mode.AFTER_HEAD -> afterHeadElse()
            Mode.IN_TABLE, Mode.IN_TABLE_BODY, Mode.IN_ROW -> { startTableText(text); return }
            Mode.IN_TABLE_TEXT -> {
                val clean = text.replace("\u0000", "")
                tableText.append(clean)
                if (clean.isNotEmpty()) tableTextHasInk = true
                return
            }
            Mode.IN_COLUMN_GROUP -> {
                if (text.all { it == '\u0000' }) return
                if (!isCurrent("colgroup")) return
                pop()
                mode = Mode.IN_TABLE
            }
            Mode.IN_FRAMESET, Mode.AFTER_FRAMESET, Mode.AFTER_AFTER_FRAMESET -> return
            Mode.AFTER_BODY, Mode.AFTER_AFTER_BODY -> mode = Mode.IN_BODY
            else -> { bodyText(text); return }
        }
    }

    private fun startTableText(text: String) {
        if (current.isHtml && (current.localName in TABLE_PARTS || current.localName == "template")) {
            tableText.setLength(0)
            tableTextHasInk = false
            originalMode = mode
            mode = Mode.IN_TABLE_TEXT
            if (isAsciiSpace(text[0])) spaces(text) else ink(text)
        } else {
            fosterParenting = true
            bodyText(text)
            fosterParenting = false
        }
    }

    private fun endTableText() {
        if (mode != Mode.IN_TABLE_TEXT) return
        mode = originalMode
        if (tableText.isEmpty()) return
        val text = tableText.toString()
        tableText.setLength(0)
        if (tableTextHasInk) {
            fosterParenting = true
            bodyText(text)
            fosterParenting = false
        } else {
            insertText(text)
        }
    }

    private fun comment(data: String) {
        skipNewline = false
        endTableText()
        when (mode) {
            Mode.INITIAL, Mode.BEFORE_HTML, Mode.AFTER_AFTER_BODY, Mode.AFTER_AFTER_FRAMESET -> insertComment(data, document)
            Mode.AFTER_BODY -> insertComment(data, open[0])
            else -> insertComment(data)
        }
    }

    private fun instruction(target: String, data: String) {
        skipNewline = false
        endTableText()
        when (mode) {
            Mode.INITIAL, Mode.BEFORE_HTML, Mode.AFTER_AFTER_BODY, Mode.AFTER_AFTER_FRAMESET -> { placeParent = document; placeBefore = null }
            Mode.AFTER_BODY -> { placeParent = open[0]; placeBefore = null }
            else -> findPlace()
        }
        insertAtPlace(placeParent.ownerDocument.createProcessingInstruction(target, data))
    }

    private fun doctype(token: DoctypeToken) {
        skipNewline = false
        endTableText()
        if (mode != Mode.INITIAL) return
        document.appendChild(document.createDoctype(token.name.orEmpty(), token.publicId.orEmpty(), token.systemId.orEmpty()))
        if (!isSrcdoc) document.quirksMode = Doctypes.modeOf(token)
        mode = Mode.BEFORE_HTML
    }

    private fun noDoctype() {
        if (!isSrcdoc) document.quirksMode = QuirksMode.QUIRKS
    }

    private fun tag(token: TagToken) {
        skipNewline = false
        endTableText()
        if (isForeign(token)) { foreignTag(token); return }
        process(token)
    }

    private fun isForeign(token: TagToken): Boolean {
        if (open.isEmpty()) return false
        val at = adjustedCurrent
        if (at.isHtml) return false
        if (!token.isEnd) {
            if (at.namespace == Namespaces.MATHML && at.localName in MATHML_TEXT && token.name != "mglyph" && token.name != "malignmark") return false
            if (at.namespace == Namespaces.MATHML && at.localName == "annotation-xml" && token.name == "svg") return false
            if (isHtmlPoint(at)) return false
        }
        return true
    }

    private fun isTextPoint(e: KiteElement) = e.namespace == Namespaces.MATHML && e.localName in MATHML_TEXT || isHtmlPoint(e)

    private fun isHtmlPoint(e: KiteElement): Boolean =
        e.namespace == Namespaces.SVG && (e.localName == "foreignObject" || e.localName == "desc" || e.localName == "title") ||
            e.namespace == Namespaces.MATHML && e.localName == "annotation-xml" &&
            e.attribute("encoding")?.lowercaseAscii().let { it == "text/html" || it == "application/xhtml+xml" }

    private fun foreignTag(token: TagToken) {
        val name = token.name
        if (!token.isEnd) {
            if (name in BREAKOUT || name == "font" && token.names.any { it == "color" || it == "face" || it == "size" }) {
                while (!current.isHtml && !isTextPoint(current)) pop()
                process(token)
                return
            }
            val at = adjustedCurrent
            insertForeign(token, at.namespace!!)
            return
        }
        if (name == "br" || name == "p") {
            while (!current.isHtml && !isTextPoint(current)) pop()
            process(token)
            return
        }
        if (name == "script" && current.isSvg && current.localName == "script") {
            endScript()
            return
        }
        var i = open.size - 1
        while (i > 0) {
            val node = open[i]
            if (node.localName.lowercaseAscii() == name) {
                while (open.size > i) pop()
                return
            }
            i--
            if (open[i].isHtml) { process(token); return }
        }
    }

    private fun insertForeign(token: TagToken, namespace: String) {
        if (namespace == Namespaces.SVG) {
            SVG_TAGS[token.name]?.let { token.name = it }
            for (i in token.names.indices) SVG_ATTRIBUTES[token.names[i]]?.let { token.names[i] = it }
        } else if (namespace == Namespaces.MATHML) {
            for (i in token.names.indices) if (token.names[i] == "definitionurl") token.names[i] = "definitionURL"
        }
        val element = insertElement(token, namespace)
        if (token.selfClosing) {
            if (element.isSvg && element.localName == "script") endScript() else pop()
        }
    }

    private fun process(token: TagToken) {
        while (true) {
            val again = when (mode) {
                Mode.INITIAL -> { noDoctype(); mode = Mode.BEFORE_HTML; true }
                Mode.BEFORE_HTML -> beforeHtml(token)
                Mode.BEFORE_HEAD -> beforeHead(token)
                Mode.IN_HEAD -> inHead(token)
                Mode.IN_HEAD_NOSCRIPT -> inHeadNoscript(token)
                Mode.AFTER_HEAD -> afterHead(token)
                Mode.IN_BODY -> inBody(token)
                Mode.TEXT -> { inText(token); false }
                Mode.IN_TABLE -> inTable(token)
                Mode.IN_TABLE_TEXT -> { endTableText(); true }
                Mode.IN_CAPTION -> inCaption(token)
                Mode.IN_COLUMN_GROUP -> inColumnGroup(token)
                Mode.IN_TABLE_BODY -> inTableBody(token)
                Mode.IN_ROW -> inRow(token)
                Mode.IN_CELL -> inCell(token)
                Mode.IN_TEMPLATE -> inTemplate(token)
                Mode.AFTER_BODY -> afterBody(token)
                Mode.IN_FRAMESET -> inFrameset(token)
                Mode.AFTER_FRAMESET -> afterFrameset(token)
                Mode.AFTER_AFTER_BODY -> if (!token.isEnd && token.name == "html") inBody(token) else { mode = Mode.IN_BODY; true }
                Mode.AFTER_AFTER_FRAMESET -> when {
                    !token.isEnd && token.name == "html" -> inBody(token)
                    !token.isEnd && token.name == "noframes" -> inHead(token)
                    else -> false
                }
            }
            if (!again) return
        }
    }

    // Each of these returns true when the token has to go through the new mode again.

    private fun beforeHtmlElse() {
        val html = document.newElement("html", Namespaces.HTML, null)
        placeParent = document
        placeBefore = null
        insertAtPlace(html)
        open.add(html)
        mode = Mode.BEFORE_HEAD
    }

    private fun beforeHtml(token: TagToken): Boolean {
        if (!token.isEnd && token.name == "html") {
            val html = createElement(token, Namespaces.HTML, document)
            placeParent = document
            placeBefore = null
            insertAtPlace(html)
            open.add(html)
            mode = Mode.BEFORE_HEAD
            return false
        }
        if (token.isEnd && token.name !in HEAD_ENDS) return false
        beforeHtmlElse()
        return true
    }

    private fun beforeHeadElse() {
        head = insertNamed("head")
        mode = Mode.IN_HEAD
    }

    private fun beforeHead(token: TagToken): Boolean {
        if (!token.isEnd) {
            if (token.name == "html") return inBody(token)
            if (token.name == "head") {
                head = insertElement(token)
                mode = Mode.IN_HEAD
                return false
            }
        } else if (token.name !in HEAD_ENDS) return false
        beforeHeadElse()
        return true
    }

    private fun rawText(token: TagToken, state: HtmlTokenizer.State) {
        insertElement(token)
        tokenizer.state = state
        originalMode = mode
        mode = Mode.TEXT
    }

    private fun inHead(token: TagToken): Boolean {
        val name = token.name
        if (token.isEnd) {
            when (name) {
                "head" -> { pop(); mode = Mode.AFTER_HEAD; return false }
                "template" -> { endTemplate(); return false }
                "body", "html", "br" -> Unit
                else -> return false
            }
        } else when (name) {
            "html" -> return inBody(token)
            "base", "basefont", "bgsound", "link" -> { insertVoid(token); return false }
            "meta" -> {
                val element = insertVoid(token)
                val charset = element.attribute("charset")?.let { io.github.yuroyami.kiteweb.base.WebEncoding.forLabel(it) }
                    ?: if (element.attribute("http-equiv")?.equalsIgnoreAsciiCase("content-type") == true) {
                        element.attribute("content")?.let { io.github.yuroyami.kiteweb.base.EncodingSniffer.charsetFromContent(it) }
                    } else null
                if (charset != null) onEncoding?.invoke(charset)
                return false
            }
            "title" -> { rawText(token, HtmlTokenizer.State.RCDATA); return false }
            "noscript" -> {
                if (scripting) rawText(token, HtmlTokenizer.State.RAWTEXT) else { insertElement(token); mode = Mode.IN_HEAD_NOSCRIPT }
                return false
            }
            "noframes", "style" -> { rawText(token, HtmlTokenizer.State.RAWTEXT); return false }
            "script" -> {
                rawText(token, HtmlTokenizer.State.SCRIPT_DATA)
                if (context != null) current.isAlreadyStarted = true
                return false
            }
            "template" -> { startTemplate(token); return false }
            "head" -> return false
        }
        pop()
        mode = Mode.AFTER_HEAD
        return true
    }

    private fun startTemplate(token: TagToken) {
        formatting.add(null)
        framesetOk = false
        mode = Mode.IN_TEMPLATE
        templateModes.add(Mode.IN_TEMPLATE)
        val shadowMode = token.value("shadowrootmode")?.lowercaseAscii()
        val host = current
        if (allowShadowRoots && (shadowMode == "open" || shadowMode == "closed") && host !== open[0] && host.shadowRoot == null) {
            try {
                val shadow = host.attachShadow(
                    shadowMode == "open",
                    delegatesFocus = "shadowrootdelegatesfocus" in token.names,
                    clonable = "shadowrootclonable" in token.names,
                    serializable = "shadowrootserializable" in token.names,
                )
                shadow.isDeclarative = true
                // The template never enters the tree. What it holds goes into the shadow tree.
                val template = document.newElement("template", Namespaces.HTML, null)
                shadowTemplates[template] = shadow
                open.add(template)
                return
            } catch (_: KiteDomException) {
                // An element that cannot have a shadow tree keeps the template.
            }
        }
        insertElement(token)
    }

    private val shadowTemplates = HashMap<KiteElement, KiteShadowRoot>()

    private fun endTemplate() {
        if (!hasOpen("template")) return
        impliedEndThorough()
        while (true) {
            val element = pop()
            if (element.isHtml("template")) {
                shadowTemplates.remove(element)?.let { shadow ->
                    while (true) TreeChanges.insert(element.templateContents!!.firstChild ?: break, shadow, null)
                }
                break
            }
        }
        clearFormattingToMarker()
        templateModes.removeLast()
        resetMode()
    }

    private fun inHeadNoscript(token: TagToken): Boolean {
        if (token.isEnd) {
            if (token.name == "noscript") { pop(); mode = Mode.IN_HEAD; return false }
            if (token.name != "br") return false
        } else when (token.name) {
            "html" -> return inBody(token)
            "basefont", "bgsound", "link", "meta", "noframes", "style" -> return inHead(token)
            "head", "noscript" -> return false
        }
        pop()
        mode = Mode.IN_HEAD
        return true
    }

    private fun afterHeadElse() {
        framesetOk = true
        insertNamed("body")
        mode = Mode.IN_BODY
    }

    private fun afterHead(token: TagToken): Boolean {
        if (token.isEnd) {
            if (token.name == "template") return inHead(token)
            if (token.name !in setOf("body", "html", "br")) return false
        } else when (token.name) {
            "html" -> return inBody(token)
            "body" -> { insertElement(token); framesetOk = false; mode = Mode.IN_BODY; return false }
            "frameset" -> { insertElement(token); mode = Mode.IN_FRAMESET; return false }
            "base", "basefont", "bgsound", "link", "meta", "noframes", "script", "style", "template", "title" -> {
                val head = head!!
                open.add(head)
                inHead(token)
                open.remove(head)
                return false
            }
            "head" -> return false
        }
        afterHeadElse()
        return true
    }

    private fun inText(token: TagToken) {
        if (token.isEnd && token.name == "script") { endScript(); return }
        pop()
        mode = originalMode
    }

    private fun endScript() {
        val script = current
        if (mode == Mode.TEXT) mode = originalMode
        pop()
        if (onScript?.invoke(script) == true) tokenizer.paused = true
    }

    private fun inBody(token: TagToken): Boolean = if (token.isEnd) endInBody(token) else startInBody(token)

    private fun startInBody(token: TagToken): Boolean {
        when (val name = token.name) {
            "html" -> if (!hasOpen("template")) addMissing(open[0], token)
            "base", "basefont", "bgsound", "link", "meta", "noframes", "script", "style", "template", "title" -> return inHead(token)
            "body" -> {
                if (open.size < 2 || !open[1].isHtml("body") || hasOpen("template")) return false
                framesetOk = false
                addMissing(open[1], token)
            }
            "frameset" -> {
                if (open.size < 2 || !open[1].isHtml("body") || !framesetOk) return false
                open[1].remove()
                while (open.size > 1) pop()
                insertElement(token)
                mode = Mode.IN_FRAMESET
            }
            "address", "article", "aside", "blockquote", "center", "details", "dialog", "dir", "div", "dl", "fieldset", "figcaption",
            "figure", "footer", "header", "hgroup", "main", "menu", "nav", "ol", "p", "search", "section", "summary", "ul",
            -> { closePInButtonScope(); insertElement(token) }
            "h1", "h2", "h3", "h4", "h5", "h6" -> {
                closePInButtonScope()
                if (current.isHtml && current.localName in HEADINGS) pop()
                insertElement(token)
            }
            "pre", "listing" -> { closePInButtonScope(); insertElement(token); skipNewline = true; framesetOk = false }
            "form" -> {
                if (form != null && !inTemplate) return false
                closePInButtonScope()
                val element = insertElement(token)
                if (!inTemplate) form = element
            }
            "li" -> {
                framesetOk = false
                for (i in open.indices.reversed()) {
                    val node = open[i]
                    if (node.isHtml("li")) { impliedEnd("li"); popUntil("li"); break }
                    if (isSpecial(node) && !node.isHtml("address") && !node.isHtml("div") && !node.isHtml("p")) break
                }
                closePInButtonScope()
                insertElement(token)
            }
            "dd", "dt" -> {
                framesetOk = false
                for (i in open.indices.reversed()) {
                    val node = open[i]
                    if (node.isHtml("dd") || node.isHtml("dt")) { impliedEnd(node.localName); popUntil(node.localName); break }
                    if (isSpecial(node) && !node.isHtml("address") && !node.isHtml("div") && !node.isHtml("p")) break
                }
                closePInButtonScope()
                insertElement(token)
            }
            "plaintext" -> { closePInButtonScope(); insertElement(token); tokenizer.state = HtmlTokenizer.State.PLAINTEXT }
            "button" -> {
                if (inScope("button")) { impliedEnd(); popUntil("button") }
                reconstruct()
                insertElement(token)
                framesetOk = false
            }
            "a" -> {
                var i = formatting.size - 1
                while (i >= 0 && formatting[i] != null) {
                    val existing = formatting[i]!!
                    if (existing.isHtml("a")) {
                        adoptionAgency("a")
                        formatting.remove(existing)
                        open.remove(existing)
                        break
                    }
                    i--
                }
                reconstruct()
                pushFormatting(insertElement(token))
            }
            "b", "big", "code", "em", "font", "i", "s", "small", "strike", "strong", "tt", "u" -> { reconstruct(); pushFormatting(insertElement(token)) }
            "nobr" -> {
                reconstruct()
                if (inScope("nobr")) { adoptionAgency("nobr"); reconstruct() }
                pushFormatting(insertElement(token))
            }
            "applet", "marquee", "object" -> { reconstruct(); insertElement(token); formatting.add(null); framesetOk = false }
            "table" -> {
                if (document.quirksMode != QuirksMode.QUIRKS) closePInButtonScope()
                insertElement(token)
                framesetOk = false
                mode = Mode.IN_TABLE
            }
            "area", "br", "embed", "img", "keygen", "wbr" -> { reconstruct(); insertVoid(token); framesetOk = false }
            "input" -> {
                if (context?.isHtml("select") == true) return false
                if (inScope("select")) popUntil("select")
                reconstruct()
                insertVoid(token)
                if (token.value("type")?.equalsIgnoreAsciiCase("hidden") != true) framesetOk = false
            }
            "param", "source", "track" -> insertVoid(token)
            "hr" -> {
                closePInButtonScope()
                if (inScope("select")) impliedEnd()
                insertVoid(token)
                framesetOk = false
            }
            "image" -> { token.name = "img"; return true }
            "textarea" -> { rawText(token, HtmlTokenizer.State.RCDATA); skipNewline = true; framesetOk = false }
            "xmp" -> { closePInButtonScope(); reconstruct(); framesetOk = false; rawText(token, HtmlTokenizer.State.RAWTEXT) }
            "iframe" -> { framesetOk = false; rawText(token, HtmlTokenizer.State.RAWTEXT) }
            "noembed" -> rawText(token, HtmlTokenizer.State.RAWTEXT)
            "select" -> {
                if (context?.isHtml("select") == true) return false
                if (inScope("select")) { popUntil("select"); return false }
                reconstruct()
                insertElement(token)
                framesetOk = false
            }
            "option" -> {
                if (inScope("select")) impliedEnd("optgroup") else if (isCurrent("option")) pop()
                reconstruct()
                insertElement(token)
            }
            "optgroup" -> {
                if (inScope("select")) impliedEnd() else if (isCurrent("option")) pop()
                reconstruct()
                insertElement(token)
            }
            "rb", "rtc" -> { if (inScope("ruby")) impliedEnd(); insertElement(token) }
            "rp", "rt" -> { if (inScope("ruby")) impliedEnd("rtc"); insertElement(token) }
            "math" -> { reconstruct(); insertForeign(token, Namespaces.MATHML) }
            "svg" -> { reconstruct(); insertForeign(token, Namespaces.SVG) }
            "caption", "col", "colgroup", "frame", "head", "tbody", "td", "tfoot", "th", "thead", "tr" -> Unit
            else -> if (name == "noscript" && scripting) rawText(token, HtmlTokenizer.State.RAWTEXT) else { reconstruct(); insertElement(token) }
        }
        return false
    }

    private fun addMissing(element: KiteElement, token: TagToken) {
        for (i in token.names.indices) if (!element.hasAttribute(token.names[i])) {
            if (isValidAttributeName(token.names[i])) element.setAttribute(token.names[i], token.values[i])
        }
    }

    private fun endInBody(token: TagToken): Boolean {
        when (val name = token.name) {
            "template" -> endTemplate()
            "body" -> if (inScope("body")) mode = Mode.AFTER_BODY
            "html" -> if (inScope("body")) { mode = Mode.AFTER_BODY; return true }
            "address", "article", "aside", "blockquote", "button", "center", "details", "dialog", "dir", "div", "dl", "fieldset",
            "figcaption", "figure", "footer", "header", "hgroup", "listing", "main", "menu", "nav", "ol", "pre", "search", "section",
            "select", "summary", "ul",
            -> if (inScope(name)) { impliedEnd(); popUntil(name) }
            "form" -> if (!inTemplate) {
                val node = form
                form = null
                if (node == null || !inScope(node)) return false
                impliedEnd()
                open.remove(node)
                popped(node)
            } else if (inScope("form")) { impliedEnd(); popUntil("form") }
            "p" -> { if (!inButtonScope("p")) insertNamed("p"); closeP() }
            "li" -> if (inListScope("li")) { impliedEnd("li"); popUntil("li") }
            "dd", "dt" -> if (inScope(name)) { impliedEnd(name); popUntil(name) }
            "h1", "h2", "h3", "h4", "h5", "h6" -> if (inScope({ it.isHtml && it.localName in HEADINGS }, { isScopeEnd(it) })) {
                impliedEnd()
                popUntilOneOf { it.isHtml && it.localName in HEADINGS }
            }
            "a", "b", "big", "code", "em", "font", "i", "nobr", "s", "small", "strike", "strong", "tt", "u" -> adoptionAgency(name)
            "applet", "marquee", "object" -> if (inScope(name)) { impliedEnd(); popUntil(name); clearFormattingToMarker() }
            "br" -> { reconstruct(); insertNamed("br"); pop(); framesetOk = false }
            else -> anyOtherEndTag(name)
        }
        return false
    }

    private fun clearToTable() {
        while (!(current.isHtml && (current.localName == "table" || current.localName == "template" || current.localName == "html"))) pop()
    }

    private fun clearToTableBody() {
        while (!(current.isHtml && current.localName in setOf("tbody", "tfoot", "thead", "template", "html"))) pop()
    }

    private fun clearToRow() {
        while (!(current.isHtml && (current.localName == "tr" || current.localName == "template" || current.localName == "html"))) pop()
    }

    private fun inTable(token: TagToken): Boolean {
        val name = token.name
        if (token.isEnd) when (name) {
            "table" -> { if (inTableScope("table")) { popUntil("table"); resetMode() }; return false }
            "body", "caption", "col", "colgroup", "html", "tbody", "td", "tfoot", "th", "thead", "tr" -> return false
            "template" -> return inHead(token)
        } else when (name) {
            "caption" -> { clearToTable(); formatting.add(null); insertElement(token); mode = Mode.IN_CAPTION; return false }
            "colgroup" -> { clearToTable(); insertElement(token); mode = Mode.IN_COLUMN_GROUP; return false }
            "col" -> { clearToTable(); insertNamed("colgroup"); mode = Mode.IN_COLUMN_GROUP; return true }
            "tbody", "tfoot", "thead" -> { clearToTable(); insertElement(token); mode = Mode.IN_TABLE_BODY; return false }
            "td", "th", "tr" -> { clearToTable(); insertNamed("tbody"); mode = Mode.IN_TABLE_BODY; return true }
            "table" -> {
                if (!inTableScope("table")) return false
                popUntil("table")
                resetMode()
                return true
            }
            "style", "script", "template" -> return inHead(token)
            "input" -> if (token.value("type")?.equalsIgnoreAsciiCase("hidden") == true) { insertVoid(token); return false }
            "form" -> {
                if (form == null || inTemplate) {
                    val element = insertElement(token)
                    if (!inTemplate) form = element
                    open.removeLast()
                }
                return false
            }
        }
        fosterParenting = true
        val before = mode
        val again = inBody(token)
        if (again && mode == before) inBody(token)
        fosterParenting = false
        return again && mode != before
    }

    private fun closeCaption(): Boolean {
        if (!inTableScope("caption")) return false
        impliedEnd()
        popUntil("caption")
        clearFormattingToMarker()
        mode = Mode.IN_TABLE
        return true
    }

    private fun inCaption(token: TagToken): Boolean {
        if (token.isEnd) when (token.name) {
            "caption" -> { closeCaption(); return false }
            "table" -> return closeCaption()
            "body", "col", "colgroup", "html", "tbody", "td", "tfoot", "th", "thead", "tr" -> return false
        } else if (token.name in TABLE_STARTS) return closeCaption()
        return inBody(token)
    }

    private fun inColumnGroup(token: TagToken): Boolean {
        if (token.isEnd) when (token.name) {
            "colgroup" -> { if (isCurrent("colgroup")) { pop(); mode = Mode.IN_TABLE }; return false }
            "col" -> return false
            "template" -> return inHead(token)
        } else when (token.name) {
            "html" -> return inBody(token)
            "col" -> { insertVoid(token); return false }
            "template" -> return inHead(token)
        }
        if (!isCurrent("colgroup")) return false
        pop()
        mode = Mode.IN_TABLE
        return true
    }

    private fun inTableBody(token: TagToken): Boolean {
        val name = token.name
        fun leave(): Boolean {
            if (!inTableScope("tbody") && !inTableScope("thead") && !inTableScope("tfoot")) return false
            clearToTableBody()
            pop()
            mode = Mode.IN_TABLE
            return true
        }
        if (token.isEnd) when (name) {
            "tbody", "tfoot", "thead" -> { if (inTableScope(name)) { clearToTableBody(); pop(); mode = Mode.IN_TABLE }; return false }
            "table" -> return leave()
            "body", "caption", "col", "colgroup", "html", "td", "th", "tr" -> return false
        } else when (name) {
            "tr" -> { clearToTableBody(); insertElement(token); mode = Mode.IN_ROW; return false }
            "th", "td" -> { clearToTableBody(); insertNamed("tr"); mode = Mode.IN_ROW; return true }
            "caption", "col", "colgroup", "tbody", "tfoot", "thead" -> return leave()
        }
        return inTable(token)
    }

    private fun inRow(token: TagToken): Boolean {
        val name = token.name
        fun leave(): Boolean {
            if (!inTableScope("tr")) return false
            clearToRow()
            pop()
            mode = Mode.IN_TABLE_BODY
            return true
        }
        if (token.isEnd) when (name) {
            "tr" -> { leave(); return false }
            "table" -> return leave()
            "tbody", "tfoot", "thead" -> return inTableScope(name) && leave()
            "body", "caption", "col", "colgroup", "html", "td", "th" -> return false
        } else when (name) {
            "th", "td" -> { clearToRow(); insertElement(token); mode = Mode.IN_CELL; formatting.add(null); return false }
            "caption", "col", "colgroup", "tbody", "tfoot", "thead", "tr" -> return leave()
        }
        return inTable(token)
    }

    private fun closeCell() {
        impliedEnd()
        popUntilOneOf { it.isHtml && (it.localName == "td" || it.localName == "th") }
        clearFormattingToMarker()
        mode = Mode.IN_ROW
    }

    private fun inCell(token: TagToken): Boolean {
        val name = token.name
        if (token.isEnd) when (name) {
            "td", "th" -> {
                if (!inTableScope(name)) return false
                impliedEnd()
                popUntil(name)
                clearFormattingToMarker()
                mode = Mode.IN_ROW
                return false
            }
            "body", "caption", "col", "colgroup", "html" -> return false
            "table", "tbody", "tfoot", "thead", "tr" -> { if (!inTableScope(name)) return false; closeCell(); return true }
        } else if (name in TABLE_STARTS) {
            if (!inTableScope("td") && !inTableScope("th")) return false
            closeCell()
            return true
        }
        return inBody(token)
    }

    private fun inTemplate(token: TagToken): Boolean {
        if (token.isEnd) {
            if (token.name == "template") endTemplate()
            return false
        }
        val next = when (token.name) {
            "base", "basefont", "bgsound", "link", "meta", "noframes", "script", "style", "template", "title" -> return inHead(token)
            "caption", "colgroup", "tbody", "tfoot", "thead" -> Mode.IN_TABLE
            "col" -> Mode.IN_COLUMN_GROUP
            "tr" -> Mode.IN_TABLE_BODY
            "td", "th" -> Mode.IN_ROW
            else -> Mode.IN_BODY
        }
        templateModes[templateModes.size - 1] = next
        mode = next
        return true
    }

    private fun afterBody(token: TagToken): Boolean {
        if (!token.isEnd && token.name == "html") return inBody(token)
        if (token.isEnd && token.name == "html") {
            if (context == null) mode = Mode.AFTER_AFTER_BODY
            return false
        }
        mode = Mode.IN_BODY
        return true
    }

    private fun inFrameset(token: TagToken): Boolean {
        if (token.isEnd) {
            if (token.name == "frameset" && !(open.size == 1)) {
                pop()
                if (context == null && !isCurrent("frameset")) mode = Mode.AFTER_FRAMESET
            }
            return false
        }
        when (token.name) {
            "html" -> return inBody(token)
            "frameset" -> insertElement(token)
            "frame" -> insertVoid(token)
            "noframes" -> return inHead(token)
        }
        return false
    }

    private fun afterFrameset(token: TagToken): Boolean {
        if (token.isEnd) {
            if (token.name == "html") mode = Mode.AFTER_AFTER_FRAMESET
            return false
        }
        when (token.name) {
            "html" -> return inBody(token)
            "noframes" -> return inHead(token)
        }
        return false
    }

    private fun endOfPage() {
        skipNewline = false
        endTableText()
        while (true) when (mode) {
            Mode.INITIAL -> { noDoctype(); mode = Mode.BEFORE_HTML }
            Mode.BEFORE_HTML -> beforeHtmlElse()
            Mode.BEFORE_HEAD -> beforeHeadElse()
            Mode.IN_HEAD -> { pop(); mode = Mode.AFTER_HEAD }
            Mode.IN_HEAD_NOSCRIPT -> { pop(); mode = Mode.IN_HEAD }
            Mode.AFTER_HEAD -> afterHeadElse()
            Mode.TEXT -> {
                if (current.localName == "script") current.isAlreadyStarted = true
                pop()
                mode = originalMode
            }
            else -> {
                if (templateModes.isNotEmpty() && hasOpen("template")) { endTemplate(); continue }
                while (open.isNotEmpty()) pop()
                return
            }
        }
    }

    private companion object {
        const val MAX_DEPTH = 512
        val MATHML_TEXT = setOf("mi", "mo", "mn", "ms", "mtext")
        val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
        val IMPLIED_END = setOf("dd", "dt", "li", "optgroup", "option", "p", "rb", "rp", "rt", "rtc")
        val IMPLIED_END_TABLE = setOf("caption", "colgroup", "tbody", "td", "tfoot", "th", "thead", "tr")
        val TABLE_PARTS = setOf("table", "tbody", "tfoot", "thead", "tr")
        val TABLE_STARTS = setOf("caption", "col", "colgroup", "tbody", "td", "tfoot", "th", "thead", "tr")
        val HEAD_ENDS = setOf("head", "body", "html", "br")
        val FORM_ELEMENTS = setOf("button", "fieldset", "input", "object", "output", "select", "textarea", "img")
        val SPECIAL = (
            "address applet area article aside base basefont bgsound blockquote body br button caption center col colgroup dd details dir " +
                "div dl dt embed fieldset figcaption figure footer form frame frameset h1 h2 h3 h4 h5 h6 head header hgroup hr html iframe img " +
                "input keygen li link listing main marquee menu meta nav noembed noframes noscript object ol p param plaintext pre script " +
                "search section select source style summary table tbody td template textarea tfoot th thead title tr track ul wbr xmp"
            ).split(' ').toSet()
        val BREAKOUT = (
            "b big blockquote body br center code dd div dl dt em embed h1 h2 h3 h4 h5 h6 head hr i img li listing menu meta nobr ol p pre ruby " +
                "s small span strong strike sub sup table tt u ul var"
            ).split(' ').toSet()
        val SVG_TAGS = (
            "altGlyph altGlyphDef altGlyphItem animateColor animateMotion animateTransform clipPath feBlend feColorMatrix feComponentTransfer " +
                "feComposite feConvolveMatrix feDiffuseLighting feDisplacementMap feDistantLight feDropShadow feFlood feFuncA feFuncB feFuncG feFuncR " +
                "feGaussianBlur feImage feMerge feMergeNode feMorphology feOffset fePointLight feSpecularLighting feSpotLight feTile feTurbulence " +
                "foreignObject glyphRef linearGradient radialGradient textPath"
            ).split(' ').associateBy { it.lowercase() }
        val SVG_ATTRIBUTES = (
            "attributeName attributeType baseFrequency baseProfile calcMode clipPathUnits diffuseConstant edgeMode filterUnits glyphRef " +
                "gradientTransform gradientUnits kernelMatrix kernelUnitLength keyPoints keySplines keyTimes lengthAdjust limitingConeAngle " +
                "markerHeight markerUnits markerWidth maskContentUnits maskUnits numOctaves pathLength patternContentUnits patternTransform " +
                "patternUnits pointsAtX pointsAtY pointsAtZ preserveAlpha preserveAspectRatio primitiveUnits refX refY repeatCount repeatDur " +
                "requiredExtensions requiredFeatures specularConstant specularExponent spreadMethod startOffset stdDeviation stitchTiles surfaceScale " +
                "systemLanguage tableValues targetX targetY textLength viewBox viewTarget xChannelSelector yChannelSelector zoomAndPan"
            ).split(' ').associateBy { it.lowercase() }
        val FOREIGN_ATTRIBUTES: Map<String, Triple<String?, String, String>> = HashMap<String, Triple<String?, String, String>>().also { map ->
            for (n in listOf("actuate", "arcrole", "href", "role", "show", "title", "type")) map["xlink:$n"] = Triple("xlink", n, Namespaces.XLINK)
            for (n in listOf("lang", "space")) map["xml:$n"] = Triple("xml", n, Namespaces.XML)
            map["xmlns"] = Triple(null, "xmlns", Namespaces.XMLNS)
            map["xmlns:xlink"] = Triple("xmlns", "xlink", Namespaces.XMLNS)
        }
    }
}

/** Which doctype puts a page in which mode. */
internal object Doctypes {
    fun modeOf(token: DoctypeToken): QuirksMode {
        val public = token.publicId?.lowercaseAscii()
        val system = token.systemId?.lowercaseAscii()
        if (token.forceQuirks || token.name != "html" || public in EXACT || system == "http://www.ibm.com/data/dtd/v11/ibmxhtml1-transitional.dtd") return QuirksMode.QUIRKS
        if (public != null) {
            if (OLD.any { public.startsWith(it) }) return QuirksMode.QUIRKS
            val html401 = public.startsWith("-//w3c//dtd html 4.01 frameset//") || public.startsWith("-//w3c//dtd html 4.01 transitional//")
            if (html401) return if (system == null) QuirksMode.QUIRKS else QuirksMode.LIMITED
            if (public.startsWith("-//w3c//dtd xhtml 1.0 frameset//") || public.startsWith("-//w3c//dtd xhtml 1.0 transitional//")) return QuirksMode.LIMITED
        }
        return QuirksMode.NONE
    }

    private val EXACT = setOf("-//w3o//dtd w3 html strict 3.0//en//", "-/w3c/dtd html 4.0 transitional/en", "html")
    private val OLD = listOf(
        "+//silmaril//dtd html pro v0r11 19970101//", "-//as//dtd html 3.0 aswedit + extensions//", "-//advasoft ltd//dtd html 3.0 aswedit + extensions//",
        "-//ietf//dtd html 2.0 level 1//", "-//ietf//dtd html 2.0 level 2//", "-//ietf//dtd html 2.0 strict level 1//",
        "-//ietf//dtd html 2.0 strict level 2//", "-//ietf//dtd html 2.0 strict//", "-//ietf//dtd html 2.0//", "-//ietf//dtd html 2.1e//",
        "-//ietf//dtd html 3.0//", "-//ietf//dtd html 3.2 final//", "-//ietf//dtd html 3.2//", "-//ietf//dtd html 3//", "-//ietf//dtd html level 0//",
        "-//ietf//dtd html level 1//", "-//ietf//dtd html level 2//", "-//ietf//dtd html level 3//", "-//ietf//dtd html strict level 0//",
        "-//ietf//dtd html strict level 1//", "-//ietf//dtd html strict level 2//", "-//ietf//dtd html strict level 3//", "-//ietf//dtd html strict//",
        "-//ietf//dtd html//", "-//metrius//dtd metrius presentational//", "-//microsoft//dtd internet explorer 2.0 html strict//",
        "-//microsoft//dtd internet explorer 2.0 html//", "-//microsoft//dtd internet explorer 2.0 tables//",
        "-//microsoft//dtd internet explorer 3.0 html strict//", "-//microsoft//dtd internet explorer 3.0 html//",
        "-//microsoft//dtd internet explorer 3.0 tables//", "-//netscape comm. corp.//dtd html//", "-//netscape comm. corp.//dtd strict html//",
        "-//o'reilly and associates//dtd html 2.0//", "-//o'reilly and associates//dtd html extended 1.0//",
        "-//o'reilly and associates//dtd html extended relaxed 1.0//", "-//sq//dtd html 2.0 hotmetal + extensions//",
        "-//softquad software//dtd hotmetal pro 6.0::19990601::extensions to html 4.0//", "-//softquad//dtd hotmetal pro 4.0::19971010::extensions to html 4.0//",
        "-//spyglass//dtd html 2.0 extended//", "-//sun microsystems corp.//dtd hotjava html//", "-//sun microsystems corp.//dtd hotjava strict html//",
        "-//w3c//dtd html 3 1995-03-24//", "-//w3c//dtd html 3.2 draft//", "-//w3c//dtd html 3.2 final//", "-//w3c//dtd html 3.2//",
        "-//w3c//dtd html 3.2s draft//", "-//w3c//dtd html 4.0 frameset//", "-//w3c//dtd html 4.0 transitional//",
        "-//w3c//dtd html experimental 19960712//", "-//w3c//dtd html experimental 970421//", "-//w3c//dtd w3 html//", "-//w3o//dtd w3 html 3.0//",
        "-//webtechs//dtd mozilla html 2.0//", "-//webtechs//dtd mozilla html//",
    )
}
