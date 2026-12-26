package io.github.yuroyami.kiteweb.dom

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** One attribute of an element. */
public class KiteAttribute internal constructor(
    /** The name without a prefix, such as `href`. */
    public val localName: String,
    public val namespace: String?,
    public val prefix: String?,
    value: String,
) {
    public var value: String = value
        internal set

    /** The name with its prefix, such as `xlink:href`. */
    public val name: String = if (prefix == null) localName else "$prefix:$localName"

    override fun toString(): String = "$name=\"$value\""
}

/** An element of a page. */
public class KiteElement internal constructor(
    document: KiteDocument,
    /** The name without a prefix, such as `div`. */
    public val localName: String,
    public val namespace: String?,
    public val prefix: String?,
) : KiteNode(document) {
    /** The name with its prefix. */
    public val qualifiedName: String = if (prefix == null) localName else "$prefix:$localName"
    public val isHtml: Boolean = namespace == Namespaces.HTML
    public val isSvg: Boolean get() = namespace == Namespaces.SVG

    override val nodeName: String get() = if (isHtml && ownerDocument.isHtml) qualifiedName.uppercaseAscii() else qualifiedName
    override val nodeType: Int get() = 1

    private var list: ArrayList<KiteAttribute>? = null

    /** The attributes in their order. */
    public val attributes: List<KiteAttribute> get() = list ?: emptyList()

    /** The value of the `id` attribute, or null. */
    public val id: String? get() = attribute("id")?.takeIf { it.isNotEmpty() }

    private var classCache: List<String>? = null

    /** The words of the `class` attribute, each once. */
    public val classes: List<String> get() = classCache ?: splitWords(attribute("class")).also { classCache = it }

    /** The tree that a `<template>` holds, or null for any other element. */
    public val templateContents: KiteFragment? =
        if (isHtml && localName == "template") KiteFragment(document.templateDocument).also { it.templateHost = this } else null

    /** The shadow tree, or null. */
    public var shadowRoot: KiteShadowRoot? = null
        internal set

    /** The state that the engine keeps for this element: the value of a field, the popup of a select. */
    @InternalKiteWebApi
    public var state: Any? = null

    /** Whether the parser made it and has not seen its end yet. */
    @InternalKiteWebApi
    public var isParserInserted: Boolean = false

    /** For a script: whether it ran, or never may. */
    @InternalKiteWebApi
    public var isAlreadyStarted: Boolean = false

    /** Whether the element has the local name [name] in HTML. */
    public fun isHtml(name: String): Boolean = isHtml && localName == name

    /** The value of the attribute [name], or null when there is none. In an HTML page the case of [name] does not count. */
    public fun getAttribute(name: String): String? = findQualified(name)?.value

    /** The value of the attribute with the local name [name] and without a namespace, or null. */
    public fun attribute(name: String): String? {
        val l = list ?: return null
        for (i in l.indices) {
            val a = l[i]
            if (a.localName == name && a.namespace == null) return a.value
        }
        return null
    }

    public fun getAttributeNS(namespace: String?, localName: String): String? = findNS(namespace, localName)?.value
    public fun hasAttribute(name: String): Boolean = findQualified(name) != null

    /** Sets the attribute [name] to [value]. */
    public fun setAttribute(name: String, value: String) {
        if (!isValidAttributeName(name)) throw KiteDomException("InvalidCharacterError", "'$name' is not a valid attribute name.")
        val lower = if (isHtml && ownerDocument.isHtml) name.lowercaseAscii() else name
        val found = findQualified(lower)
        if (found != null) change(found, value) else add(KiteAttribute(ownerDocument.intern(lower), null, null, value))
    }

    /** Sets the attribute [qualifiedName] of [namespace]. */
    public fun setAttributeNS(namespace: String?, qualifiedName: String, value: String) {
        val (ns, prefix, local) = splitQualifiedName(namespace, qualifiedName, attribute = true)
        val found = findNS(ns, local)
        if (found != null) change(found, value) else add(KiteAttribute(ownerDocument.intern(local), ns, prefix, value))
    }

    /** Takes the attribute [name] out. True when there was one. */
    public fun removeAttribute(name: String): Boolean = drop(findQualified(name))
    public fun removeAttributeNS(namespace: String?, localName: String): Boolean = drop(findNS(namespace, localName))

    private fun drop(attribute: KiteAttribute?): Boolean {
        if (attribute == null) return false
        list!!.remove(attribute)
        ownerDocument.account?.charge(-2L * attribute.value.length)
        TreeChanges.attributeChanged(this, attribute, attribute.value, null)
        return true
    }

    private fun change(attribute: KiteAttribute, value: String) {
        val old = attribute.value
        ownerDocument.account?.charge(2L * (value.length - old.length))
        attribute.value = value
        TreeChanges.attributeChanged(this, attribute, old, value)
    }

    private fun add(attribute: KiteAttribute) {
        ownerDocument.account?.charge(ATTRIBUTE_BYTES + 2L * attribute.value.length)
        (list ?: ArrayList<KiteAttribute>(4).also { list = it }).add(attribute)
        TreeChanges.attributeChanged(this, attribute, null, attribute.value)
    }

    /** Adds an attribute that the parser read. Nothing watches the element yet. */
    internal fun addParsed(attribute: KiteAttribute) {
        ownerDocument.account?.charge(ATTRIBUTE_BYTES + 2L * attribute.value.length)
        (list ?: ArrayList<KiteAttribute>(4).also { list = it }).add(attribute)
        if (attribute.namespace == null && attribute.localName == "class") classCache = null
    }

    internal fun attributeWasChanged(attribute: KiteAttribute) {
        if (attribute.namespace == null && attribute.localName == "class") classCache = null
    }

    internal fun findQualified(name: String): KiteAttribute? {
        val l = list ?: return null
        val wanted = if (isHtml && ownerDocument.isHtml) name.lowercaseAscii() else name
        for (i in l.indices) if (l[i].name == wanted) return l[i]
        return null
    }

    private fun findNS(namespace: String?, localName: String): KiteAttribute? {
        val ns = if (namespace.isNullOrEmpty()) null else namespace
        return list?.firstOrNull { it.localName == localName && it.namespace == ns }
    }

    /** Whether this element matches [selector]. */
    public fun matches(selector: String): Boolean = SelectorList.parse(selector, ownerDocument).matches(this, scope = this)

    /** This element or the nearest one around it that matches [selector], or null. */
    public fun closest(selector: String): KiteElement? {
        val parsed = SelectorList.parse(selector, ownerDocument)
        var element: KiteElement? = this
        while (element != null) {
            if (parsed.matches(element, scope = this)) return element
            element = element.parentElement
        }
        return null
    }

    /** Gives this element a shadow tree. */
    public fun attachShadow(
        open: Boolean,
        delegatesFocus: Boolean = false,
        manualSlots: Boolean = false,
        clonable: Boolean = false,
        serializable: Boolean = false,
    ): KiteShadowRoot {
        if (!isHtml || !(localName in SHADOW_HOSTS || isCustomElementName(localName))) {
            throw KiteDomException("NotSupportedError", "This element does not support attachShadow")
        }
        val present = shadowRoot
        if (present != null) {
            if (!present.isDeclarative || present.isOpen != open) {
                throw KiteDomException("NotSupportedError", "Shadow root cannot be created on a host which already hosts a shadow tree.")
            }
            present.replaceAll(null)
            present.isDeclarative = false
            return present
        }
        val root = KiteShadowRoot(this, open, delegatesFocus, manualSlots, clonable, serializable)
        root.isConnected = isConnected
        shadowRoot = root
        ownerDocument.listeners.forEach { it.shadowAttached(this) }
        return root
    }

    /** The markup of the children. Setting it parses the text and replaces the children. */
    public var innerHtml: String
        get() = HtmlSerializer.inner(this)
        set(value) {
            val fragment = KiteDocument.parseFragment(value, this)
            (templateContents ?: this).replaceAll(fragment)
        }

    /** The markup of this element and everything in it. */
    public val outerHtml: String get() = HtmlSerializer.outer(this)

    override fun shallowCopy(document: KiteDocument): KiteNode {
        val copy = KiteElement(document, localName, namespace, prefix)
        document.account?.charge(NODE_BYTES)
        list?.forEach { copy.addParsed(KiteAttribute(it.localName, it.namespace, it.prefix, it.value)) }
        copy.isAlreadyStarted = isAlreadyStarted
        document.listeners.forEach { it.elementCloned(this, copy) }
        return copy
    }

    override fun toString(): String = "<$qualifiedName" + attributes.joinToString("") { " $it" } + ">"

    internal companion object {
        const val NODE_BYTES = 160L
        const val ATTRIBUTE_BYTES = 64L
        val SHADOW_HOSTS = setOf("article", "aside", "blockquote", "body", "div", "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header", "main", "nav", "p", "section", "span")
    }
}
