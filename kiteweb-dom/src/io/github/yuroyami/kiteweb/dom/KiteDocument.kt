package io.github.yuroyami.kiteweb.dom

import io.github.yuroyami.kiteweb.base.EncodingSniffer
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.base.MemoryAccount
import io.github.yuroyami.kiteweb.base.WebEncoding

/** How a page without a modern doctype is read, by the Quirks Mode Standard. */
public enum class QuirksMode {
    /** The rules of today. */
    NONE,

    /** The rules of today, but for the height of a table cell with only a picture in it. */
    LIMITED,

    /** The rules of browsers from around 2000. */
    QUIRKS,
}

/**
 * A page tree. It works alone, without a view and without scripts:
 *
 * ```kotlin
 * KiteDocument.parse(html).querySelector("h1")?.textContent
 * ```
 */
public class KiteDocument internal constructor(
    /** Whether this is an HTML page and not an XML one. In HTML the case of names does not count. */
    public val isHtml: Boolean,
) : KiteNode(null) {
    override val nodeName: String get() = "#document"
    override val nodeType: Int get() = 9

    /** How the page is read. */
    public var quirksMode: QuirksMode = QuirksMode.NONE
        internal set

    /** The address of the page, or `about:blank`. */
    public var url: String = "about:blank"

    /** The encoding that the page was read with, by its name in the Encoding Standard. */
    public var encoding: String = "UTF-8"

    /** Something that no node holds has changed, such as the value of a field. What was read from the page has to be read again. */
    @InternalKiteWebApi
    public fun changed() { version++ }

    /** The type of the page, such as `text/html`. */
    @InternalKiteWebApi
    public var contentType: String = if (isHtml) "text/html" else "application/xml"

    /** When the page changed last, as its server said it. */
    @InternalKiteWebApi
    public var lastModified: String = ""

    /** Who watches this tree. */
    @InternalKiteWebApi
    public var listeners: List<TreeListener> = emptyList()
        set(value) { field = value; if (hasTemplateDocument && !isTemplateDocument) templateDocument.listeners = value }
    private var hasTemplateDocument = false

    /** Answers for `:hover` and what else only the engine knows. */
    @InternalKiteWebApi
    public var states: ElementStates? = null

    internal val selectorCache = HashMap<String, SelectorList>()

    /** Counts the bytes that the tree takes, or null when nobody asks. */
    @InternalKiteWebApi
    public var account: MemoryAccount? = null

    /** Grows with each change of the tree, so what was computed from it can tell that it is old. */
    @InternalKiteWebApi
    public var version: Int = 0
        internal set

    init {
        isConnected = true
    }

    override var textContent: String?
        get() = null
        set(_) = Unit

    /** The top element, `<html>` in an HTML page. */
    public val documentElement: KiteElement? get() = childElements.firstOrNull()
    public val doctype: KiteDoctype? get() = children.filterIsInstance<KiteDoctype>().firstOrNull()

    /** The `<head>`, or null. */
    public val head: KiteElement? get() = documentElement?.takeIf { it.isHtml("html") }?.childElements?.firstOrNull { it.isHtml("head") }

    /** The `<body>`, or the `<frameset>` of an old page, or null. */
    public val body: KiteElement? get() = documentElement?.takeIf { it.isHtml("html") }?.childElements?.firstOrNull { it.isHtml("body") || it.isHtml("frameset") }

    /** The text of the first `<title>`, its white space folded. */
    public val title: String
        get() {
            val top = documentElement
            val element = if (top != null && top.isSvg) top.childElements.firstOrNull { it.isSvg && it.localName == "title" }
            else descendants.firstOrNull { it is KiteElement && it.isHtml("title") }
            return element?.children?.filterIsInstance<KiteText>()?.joinToString("") { it.data }?.let { foldSpaces(it) }.orEmpty()
        }

    /** The document that owns what `<template>` elements hold. Its nodes load nothing and run nothing. */
    internal val templateDocument: KiteDocument by lazy {
        if (isTemplateDocument) this else KiteDocument(isHtml).also { it.isTemplateDocument = true; it.account = account; it.listeners = listeners; hasTemplateDocument = true }
    }
    private var isTemplateDocument = false

    // The index of ids.

    private val ids = HashMap<String, ArrayList<KiteElement>>()

    internal fun addId(id: String, element: KiteElement) {
        ids.getOrPut(id) { ArrayList(1) }.add(element)
    }

    internal fun removeId(id: String, element: KiteElement) {
        val list = ids[id] ?: return
        list.remove(element)
        if (list.isEmpty()) ids.remove(id)
    }

    /** The first element with the `id` [id], or null. */
    public fun getElementById(id: String): KiteElement? {
        val list = ids[id] ?: return null
        if (list.size == 1) return list[0]
        return list.reduce { a, b -> if (a.compareDocumentPosition(b) and 2 != 0) b else a }
    }

    private val names = HashMap<String, String>()

    /** One object for each name, so that equal names share their memory. */
    internal fun intern(name: String): String = names.getOrPut(name) { name }

    /** A new element [name] in HTML. */
    public fun createElement(name: String): KiteElement {
        if (!isValidElementName(name)) throw KiteDomException("InvalidCharacterError", "The tag name provided ('$name') is not a valid name.")
        return newElement(if (isHtml) name.lowercaseAscii() else name, Namespaces.HTML, null)
    }

    /** A new element [qualifiedName] of [namespace]. */
    public fun createElementNS(namespace: String?, qualifiedName: String): KiteElement {
        val (ns, prefix, local) = splitQualifiedName(namespace, qualifiedName, attribute = false)
        return newElement(local, ns, prefix)
    }

    internal fun newElement(localName: String, namespace: String?, prefix: String?): KiteElement {
        account?.charge(KiteElement.NODE_BYTES)
        return KiteElement(this, intern(localName), namespace, prefix)
    }

    public fun createText(data: String): KiteText {
        account?.charge(TEXT_BYTES + 2L * data.length)
        return KiteText(this, data)
    }

    public fun createComment(data: String): KiteComment {
        account?.charge(TEXT_BYTES + 2L * data.length)
        return KiteComment(this, data)
    }

    public fun createCData(data: String): KiteCData = KiteCData(this, data)
    public fun createProcessingInstruction(target: String, data: String): KiteProcessingInstruction = KiteProcessingInstruction(this, target, data)
    public fun createDoctype(name: String, publicId: String = "", systemId: String = ""): KiteDoctype = KiteDoctype(this, name, publicId, systemId)
    public fun createFragment(): KiteFragment = KiteFragment(this)

    /** Takes [node] and everything below it out of its tree and makes this its document. */
    public fun adopt(node: KiteNode): KiteNode {
        if (node is KiteDocument) throw KiteDomException("NotSupportedError", "The node provided is of type '#document', which may not be adopted.")
        if (node is KiteShadowRoot) throw KiteDomException("HierarchyRequestError", "The node provided is a shadow root, which may not be adopted.")
        node.remove()
        TreeChanges.changeDocument(node, this)
        return node
    }

    override fun shallowCopy(document: KiteDocument): KiteNode = KiteDocument(isHtml).also {
        it.quirksMode = quirksMode; it.url = url; it.encoding = encoding; it.contentType = contentType
    }

    /** The markup of the page. */
    public fun toHtml(): String = HtmlSerializer.inner(this)

    public companion object {
        private const val TEXT_BYTES = 96L

        /** Reads the HTML page [html]. Any text is a page: the HTML standard says what each mistake means. */
        public fun parse(html: String, url: String = "about:blank"): KiteDocument {
            val document = KiteDocument(isHtml = true)
            document.url = url
            HtmlParser(document).apply { write(html); end() }
            return document
        }

        /**
         * Reads the HTML page in [bytes]. Its encoding comes from a byte order mark, from [charset], the one of the
         * `Content-Type` header, from the page itself, or from a guess.
         */
        public fun parse(bytes: ByteArray, charset: String? = null, url: String = "about:blank"): KiteDocument {
            val encoding = EncodingSniffer.sniff(bytes, charset).encoding
            return parse(WebEncoding.decode(bytes, encoding), url).also { it.encoding = encoding }
        }

        /** Reads the XML page [xml], such as XHTML or SVG. Throws [KiteXmlException] when it is not well formed. */
        public fun parseXml(xml: String, url: String = "about:blank"): KiteDocument = XmlParser(xml).parse().also { it.url = url }

        /** A new empty page. */
        public fun empty(html: Boolean = true): KiteDocument = KiteDocument(html)

        /** Reads [html] as `innerHTML` of [context] does. */
        public fun parseFragment(html: String, context: KiteElement, scripting: Boolean = true, shadowRoots: Boolean = false): KiteFragment {
            val document = context.ownerDocument
            if (!document.isHtml) return XmlParser(html).parseFragment(context)
            val scratch = KiteDocument(isHtml = true)
            scratch.account = document.account
            scratch.quirksMode = document.quirksMode
            val parser = HtmlParser(scratch, context, scripting)
            parser.allowShadowRoots = shadowRoots
            parser.write(html)
            parser.end()
            val fragment = (if (context.templateContents != null) context.templateContents!!.ownerDocument else document).createFragment()
            val root = scratch.documentElement!!
            while (true) {
                val child = root.firstChild ?: break
                TreeChanges.moveParsed(child, fragment)
            }
            return fragment
        }
    }
}
