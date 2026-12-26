package io.github.yuroyami.kiteweb.dom

import io.github.yuroyami.kiteweb.base.appendCodePoint

/** An XML page that is not well formed, and where. */
public class KiteXmlException(public val problem: String, public val line: Int, public val column: Int) : RuntimeException("$problem (line $line, column $column)")

/**
 * Reads XML 1.0 with namespaces. It reads the entities that a page declares itself, but never loads another file, and
 * what entities unfold to has a limit.
 */
internal class XmlParser(source: String) {
    private class Input(val text: String, var pos: Int, val entity: String?)
    private class Open(val element: KiteElement, val name: String, val outerPrefixes: Map<String, String>, val depth: Int)

    private val main = source.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
    private val inputs = arrayListOf(Input(main, 0, null))
    private var input = inputs[0]
    private val entities = HashMap<String, String>()
    private val defaults = HashMap<String, ArrayList<Pair<String, String>>>()
    private var unfolded = 0L
    private var prefixes: Map<String, String> = mapOf("xml" to Namespaces.XML)
    private var hasExternalDtd = false

    private fun fail(message: String): Nothing {
        val at = inputs[0].pos.coerceAtMost(main.length)
        val before = main.lastIndexOf('\n', at - 1)
        throw KiteXmlException(message, main.substring(0, at).count { it == '\n' } + 1, at - before)
    }

    private fun peek(offset: Int = 0): Char = input.text.getOrElse(input.pos + offset) { END }
    private fun looking(at: String) = input.text.startsWith(at, input.pos)
    private fun skipSpace(): Boolean {
        val from = input.pos
        while (peek().let { it == ' ' || it == '\n' || it == '\t' || it == '\r' }) input.pos++
        return input.pos > from
    }

    private fun expect(text: String) {
        if (!looking(text)) fail("Expected '$text'")
        input.pos += text.length
    }

    private fun until(end: String, what: String): String {
        val close = input.text.indexOf(end, input.pos)
        if (close < 0) fail("The $what does not end")
        val out = input.text.substring(input.pos, close)
        input.pos = close + end.length
        checkCharacters(out)
        return out
    }

    private fun checkCharacters(text: String) {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c < ' ' && c != '\n' && c != '\t' && c != '\r' || c == '\uFFFE' || c == '\uFFFF') fail("The character U+${c.code.toString(16)} is not allowed")
            if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) i++ else if (c.isSurrogate()) fail("Half of a surrogate pair")
            i++
        }
    }

    private fun nameStart(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c == '_' || c == ':' || c.code >= 0xC0 && c != '\u00D7' && c != '\u00F7' && c !in '\u2000'..'\u200B' && c !in '\u2010'..'\u206F' && c != '\u037E' && c < '\uFFFE'
    private fun nameChar(c: Char) = nameStart(c) || c in '0'..'9' || c == '-' || c == '.' || c == '\u00B7' || c == '\u203F' || c == '\u2040'

    private fun name(): String {
        if (!nameStart(peek())) fail("Expected a name")
        val from = input.pos
        while (peek() != END && nameChar(peek())) input.pos++
        return input.text.substring(from, input.pos)
    }

    fun parse(): KiteDocument {
        val document = KiteDocument(isHtml = false)
        if (looking("<?xml") && isAsciiSpace(peek(5))) until("?>", "XML declaration").let { if ("version" !in it) fail("The XML declaration names no version") }
        content(document, document)
        if (document.documentElement == null) fail("The page has no element")
        TreeChanges.connectParsed(document)
        return document
    }

    fun parseFragment(context: KiteElement): KiteFragment {
        val scope = HashMap<String, String>()
        generateSequence(context) { it.parentElement }.forEach { e ->
            scope.getOrPut(e.prefix ?: "") { e.namespace.orEmpty() }
            for (a in e.attributes) if (a.namespace == Namespaces.XMLNS) scope.getOrPut(if (a.prefix == null) "" else a.localName) { a.value }
        }
        scope["xml"] = Namespaces.XML
        prefixes = scope
        val out = context.ownerDocument.createFragment()
        content(out, context.ownerDocument)
        return out
    }

    private fun content(top: KiteNode, document: KiteDocument) {
        val stack = ArrayList<Open>()
        var parent: KiteNode = top
        val atTop = top is KiteDocument
        val text = StringBuilder()
        fun flush() {
            if (text.isEmpty()) return
            if (parent === top && atTop) {
                if (text.any { !isAsciiSpace(it) }) fail("Text outside of the top element")
            } else TreeChanges.appendFresh(document.createText(text.toString()), parent)
            text.clear()
        }
        while (true) {
            val c = peek()
            if (c == END && input.pos >= input.text.length) {
                if (inputs.size > 1) {
                    if (stack.isNotEmpty() && stack.last().depth >= inputs.size) fail("An element that starts in an entity must end in it")
                    leave()
                    continue
                }
                break
            }
            when {
                c == '&' -> {
                    if (parent === top && atTop) fail("A reference outside of the top element")
                    reference(text)
                }
                c != '<' -> {
                    if (looking("]]>")) fail("']]>' is not allowed in text")
                    val from = input.pos
                    while (input.pos < input.text.length && peek() != '<' && peek() != '&' && !(peek() == ']' && looking("]]>"))) input.pos++
                    val run = input.text.substring(from, input.pos)
                    checkCharacters(run)
                    text.append(run)
                }
                looking("<!--") -> {
                    flush()
                    input.pos += 4
                    val data = until("-->", "comment")
                    if ("--" in data || data.endsWith("-")) fail("'--' is not allowed in a comment")
                    TreeChanges.appendFresh(document.createComment(data), parent)
                }
                looking("<![CDATA[") -> {
                    flush()
                    if (parent === top && atTop) fail("A CDATA section outside of the top element")
                    input.pos += 9
                    TreeChanges.appendFresh(document.createCData(until("]]>", "CDATA section")), parent)
                }
                looking("<?") -> {
                    flush()
                    input.pos += 2
                    val target = name()
                    if (target.lowercaseAscii() == "xml") fail("An XML declaration may stand only at the start")
                    if (!skipSpace() && !looking("?>")) fail("Expected a space")
                    TreeChanges.appendFresh(document.createProcessingInstruction(target, until("?>", "processing instruction")), parent)
                }
                looking("<!DOCTYPE") -> {
                    flush()
                    if (!atTop || parent !== top || (top as KiteDocument).documentElement != null || top.doctype != null) fail("A doctype may stand only before the top element")
                    TreeChanges.appendFresh(doctype(document), parent)
                }
                looking("</") -> {
                    flush()
                    input.pos += 2
                    val name = name()
                    skipSpace()
                    expect(">")
                    val open = stack.removeLastOrNull() ?: fail("'</$name>' ends nothing")
                    if (open.name != name) fail("'</$name>' stands where '</${open.name}>' belongs")
                    if (open.depth != inputs.size) fail("An element must end in the entity in which it starts")
                    prefixes = open.outerPrefixes
                    document.listeners.forEach { it.parserFinished(open.element) }
                    parent = stack.lastOrNull()?.let { it.element.templateContents ?: it.element } ?: top
                }
                else -> {
                    flush()
                    if (parent === top && atTop && (top as KiteDocument).documentElement != null) fail("A page has only one top element")
                    input.pos++
                    val outer = prefixes
                    val name = name()
                    val (element, closed) = startTag(document, name)
                    TreeChanges.appendFresh(element, parent)
                    if (closed) {
                        prefixes = outer
                        document.listeners.forEach { it.parserFinished(element) }
                    } else {
                        stack.add(Open(element, name, outer, inputs.size))
                        if (stack.size > MAX_DEPTH) fail("The elements are nested too deep")
                        parent = element.templateContents ?: element
                    }
                }
            }
        }
        flush()
        if (stack.isNotEmpty()) fail("'<${stack.last().name}>' does not end")
    }

    private fun startTag(document: KiteDocument, name: String): Pair<KiteElement, Boolean> {
        val given = ArrayList<Pair<String, String>>()
        val closed: Boolean
        while (true) {
            val space = skipSpace()
            if (peek() == '>') { input.pos++; closed = false; break }
            if (looking("/>")) { input.pos += 2; closed = true; break }
            if (!space) fail("Expected a space before an attribute")
            val attribute = name()
            skipSpace()
            expect("=")
            skipSpace()
            if (given.any { it.first == attribute }) fail("The attribute '$attribute' stands twice")
            given.add(attribute to attributeValue())
        }
        defaults[name]?.forEach { d -> if (given.none { it.first == d.first }) given.add(d) }
        var scope: HashMap<String, String>? = null
        for ((a, value) in given) {
            val prefix = if (a == "xmlns") "" else if (a.startsWith("xmlns:")) a.substring(6) else continue
            if (a != "xmlns" && value.isEmpty() || prefix == "xmlns" || (prefix == "xml") != (value == Namespaces.XML) || value == Namespaces.XMLNS) fail("The namespace of '$a' is not allowed")
            (scope ?: HashMap(prefixes).also { scope = it })[prefix] = value
        }
        scope?.let { prefixes = it }
        val (prefix, local) = split(name)
        val namespace = prefixes[prefix ?: ""] ?: if (prefix == null) null else fail("The prefix '$prefix' has no namespace")
        val element = document.newElement(local, namespace?.ifEmpty { null }, prefix)
        for ((a, value) in given) {
            val (p, l) = split(a)
            val ns = when {
                a == "xmlns" || p == "xmlns" -> Namespaces.XMLNS
                p == null -> null
                else -> prefixes[p] ?: fail("The prefix '$p' has no namespace")
            }
            if (element.attributes.any { it.localName == l && it.namespace == ns }) fail("The attribute '$a' stands twice")
            element.addParsed(KiteAttribute(l, ns, p, value))
        }
        element.isParserInserted = true
        return element to closed
    }

    private fun split(name: String): Pair<String?, String> {
        val colon = name.indexOf(':')
        if (colon < 0) return null to name
        if (colon == 0 || colon == name.length - 1 || name.indexOf(':', colon + 1) >= 0 || !nameStart(name[colon + 1])) fail("'$name' is not a valid name")
        return name.substring(0, colon) to name.substring(colon + 1)
    }

    private fun quoted(): String {
        val quote = peek()
        if (quote != '"' && quote != '\'') fail("Expected a quote")
        input.pos++
        return until(quote.toString(), "quoted text")
    }

    private fun attributeValue(): String {
        val raw = quoted()
        val out = StringBuilder(raw.length)
        unfoldAttribute(raw, out, 0)
        return out.toString()
    }

    private fun unfoldAttribute(raw: String, out: StringBuilder, depth: Int) {
        if (depth > MAX_ENTITY_DEPTH) fail("An entity holds itself")
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when (c) {
                '<' -> fail("'<' is not allowed in an attribute")
                '\n', '\t', '\r' -> { out.append(' '); i++ }
                '&' -> {
                    val end = raw.indexOf(';', i)
                    if (end < 0) fail("'&' starts no reference")
                    val name = raw.substring(i + 1, end)
                    i = end + 1
                    if (name.startsWith("#")) characterReference(name, out)
                    else BUILT_IN[name]?.let { out.append(it) } ?: run {
                        val value = entity(name)
                        count(value)
                        if (value != null) unfoldAttribute(value, out, depth + 1)
                    }
                }
                else -> { out.append(c); i++ }
            }
        }
    }

    private fun count(value: String?) {
        unfolded += (value?.length ?: 0) + 1
        if (unfolded > MAX_UNFOLDED) fail("The entities unfold to too much text")
    }

    private fun entity(name: String): String? {
        entities[name]?.let { return it }
        // The doctypes of XHTML declare the names of HTML.
        if (hasExternalDtd) HtmlEntities.lookup(name)?.let { return it.replace("&", "&#38;").replace("<", "&#60;") }
        fail("The entity '$name' is not declared")
    }

    private fun characterReference(name: String, out: StringBuilder) {
        val hex = name.startsWith("#x")
        val digits = name.substring(if (hex) 2 else 1)
        val value = if (digits.isEmpty() || digits.any { it.digitToIntOrNull(if (hex) 16 else 10) == null }) null else digits.toIntOrNull(if (hex) 16 else 10)
        if (value == null || value > 0x10FFFF || value in 0xD800..0xDFFF || value < 0x20 && value != 9 && value != 10 && value != 13 || value == 0xFFFE || value == 0xFFFF) fail("'&$name;' is no character")
        appendCodePoint(out, value)
    }

    private fun reference(out: StringBuilder) {
        input.pos++
        val end = input.text.indexOf(';', input.pos)
        if (end < 0) fail("'&' starts no reference")
        val name = input.text.substring(input.pos, end)
        if (!name.startsWith("#") && (name.isEmpty() || !nameStart(name[0]) || !name.all { nameChar(it) })) fail("'&' starts no reference")
        input.pos = end + 1
        if (name.startsWith("#")) return characterReference(name, out)
        BUILT_IN[name]?.let { out.append(it); return }
        val value = entity(name) ?: return
        count(value)
        if (inputs.any { it.entity == name }) fail("The entity '$name' holds itself")
        if (inputs.size > MAX_ENTITY_DEPTH) fail("The entities are nested too deep")
        input = Input(value, 0, name).also { inputs.add(it) }
    }

    private fun leave() {
        inputs.removeAt(inputs.size - 1)
        input = inputs.last()
    }

    private fun doctype(document: KiteDocument): KiteDoctype {
        input.pos += 9
        if (!skipSpace()) fail("Expected a space")
        val name = name()
        skipSpace()
        var publicId = ""
        var systemId = ""
        if (looking("PUBLIC")) {
            input.pos += 6
            skipSpace()
            publicId = quoted()
            skipSpace()
            systemId = quoted()
            hasExternalDtd = publicId in XHTML_DOCTYPES
        } else if (looking("SYSTEM")) {
            input.pos += 6
            skipSpace()
            systemId = quoted()
        }
        skipSpace()
        if (peek() == '[') { input.pos++; internalSubset(); skipSpace() }
        expect(">")
        return document.createDoctype(name, publicId, systemId)
    }

    private fun internalSubset() {
        while (true) {
            skipSpace()
            when {
                peek() == ']' -> { input.pos++; return }
                looking("<!--") -> { input.pos += 4; until("-->", "comment") }
                looking("<?") -> { input.pos += 2; until("?>", "processing instruction") }
                looking("<!ENTITY") -> entityDeclaration()
                looking("<!ATTLIST") -> attributeDeclaration()
                looking("<!ELEMENT") || looking("<!NOTATION") -> skipDeclaration()
                peek() == '%' -> { input.pos++; name(); expect(";") }
                else -> fail("The doctype holds something unknown")
            }
        }
    }

    private fun skipDeclaration() {
        while (peek() != '>') {
            if (input.pos >= input.text.length) fail("A declaration does not end")
            if (peek() == '"' || peek() == '\'') quoted() else input.pos++
        }
        input.pos++
    }

    private fun entityDeclaration() {
        input.pos += 8
        if (!skipSpace()) fail("Expected a space")
        val parameter = peek() == '%'
        if (parameter) { input.pos++; skipSpace() }
        val name = name()
        skipSpace()
        if (peek() == '"' || peek() == '\'') {
            val raw = quoted()
            val out = StringBuilder()
            var i = 0
            while (i < raw.length) {
                if (raw.startsWith("&#", i)) {
                    val end = raw.indexOf(';', i)
                    if (end < 0) fail("'&' starts no reference")
                    characterReference(raw.substring(i + 1, end), out)
                    i = end + 1
                } else out.append(raw[i++])
            }
            if (!parameter && name !in entities) entities[name] = out.toString()
        } else if (!parameter && name !in entities) entities[name] = "" // It names another file, which is never loaded.
        skipDeclaration()
    }

    private fun attributeDeclaration() {
        input.pos += 9
        skipSpace()
        val element = name()
        while (true) {
            skipSpace()
            if (peek() == '>') { input.pos++; return }
            val attribute = name()
            skipSpace()
            if (peek() == '(') until(")", "list of values") else {
                val type = name()
                skipSpace()
                if (type == "NOTATION" && peek() == '(') until(")", "list of values")
            }
            skipSpace()
            if (looking("#REQUIRED")) { input.pos += 9; continue }
            if (looking("#IMPLIED")) { input.pos += 8; continue }
            if (looking("#FIXED")) { input.pos += 6; skipSpace() }
            val list = defaults.getOrPut(element) { ArrayList() }
            val value = attributeValue()
            if (list.none { it.first == attribute }) list.add(attribute to value)
        }
    }

    private companion object {
        const val END = '\u0000'
        const val MAX_DEPTH = 5_000
        const val MAX_ENTITY_DEPTH = 40
        const val MAX_UNFOLDED = 4_000_000L
        val BUILT_IN = mapOf("lt" to "<", "gt" to ">", "amp" to "&", "quot" to "\"", "apos" to "'")
        val XHTML_DOCTYPES = setOf(
            "-//W3C//DTD XHTML 1.0 Transitional//EN", "-//W3C//DTD XHTML 1.1//EN", "-//W3C//DTD XHTML 1.0 Strict//EN", "-//W3C//DTD XHTML 1.0 Frameset//EN",
            "-//W3C//DTD XHTML Basic 1.0//EN", "-//W3C//DTD XHTML 1.1 plus MathML 2.0//EN", "-//W3C//DTD XHTML 1.1 plus MathML 2.0 plus SVG 1.1//EN",
            "-//W3C//DTD MathML 2.0//EN", "-//WAPFORUM//DTD XHTML Mobile 1.0//EN",
        )
    }
}
