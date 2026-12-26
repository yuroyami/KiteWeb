package io.github.yuroyami.kiteweb.dom

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

internal fun isAsciiSpace(c: Char): Boolean = c == ' ' || c == '\n' || c == '\t' || c == '\r' || c == '\u000C'

/** Lower case for the letters A to Z only, as the web compares names. */
@InternalKiteWebApi
public fun String.lowercaseAscii(): String {
    var i = 0
    while (i < length && this[i] !in 'A'..'Z') i++
    if (i == length) return this
    val out = StringBuilder(length)
    for (c in this) out.append(if (c in 'A'..'Z') c + 32 else c)
    return out.toString()
}

@InternalKiteWebApi
public fun String.uppercaseAscii(): String {
    val out = StringBuilder(length)
    for (c in this) out.append(if (c in 'a'..'z') c - 32 else c)
    return out.toString()
}

@InternalKiteWebApi
public fun String.equalsIgnoreAsciiCase(other: String): Boolean {
    if (length != other.length) return false
    for (i in indices) {
        val a = this[i]
        val b = other[i]
        if (a != b && (if (a in 'A'..'Z') a + 32 else a) != (if (b in 'A'..'Z') b + 32 else b)) return false
    }
    return true
}

/** The words of [text] between ASCII white space, each once. */
@InternalKiteWebApi
public fun splitWords(text: String?): List<String> {
    if (text.isNullOrEmpty()) return emptyList()
    var out: ArrayList<String>? = null
    var i = 0
    while (i < text.length) {
        while (i < text.length && isAsciiSpace(text[i])) i++
        val from = i
        while (i < text.length && !isAsciiSpace(text[i])) i++
        if (i > from) {
            val word = text.substring(from, i)
            val list = out ?: ArrayList<String>(2).also { out = it }
            if (word !in list) list.add(word)
        }
    }
    return out ?: emptyList()
}

internal fun foldSpaces(text: String): String {
    val out = StringBuilder(text.length)
    for (c in text) if (!isAsciiSpace(c)) out.append(c) else if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
    return out.toString().trimEnd(' ')
}

internal fun isValidAttributeName(name: String): Boolean =
    name.isNotEmpty() && name.none { isAsciiSpace(it) || it == '\u0000' || it == '/' || it == '=' || it == '>' }

internal fun isValidElementName(name: String): Boolean {
    if (name.isEmpty()) return false
    val first = name[0]
    if (first in 'a'..'z' || first in 'A'..'Z') return name.none { isAsciiSpace(it) || it == '\u0000' || it == '/' || it == '>' }
    if (first != ':' && first != '_' && first.code < 0x80) return false
    return name.drop(1).all { it.code >= 0x80 || it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '.' || it == ':' || it == '_' }
}

/** Whether [name] can be the name of a custom element, such as `my-list`. */
@InternalKiteWebApi
public fun isCustomElementName(name: String): Boolean =
    name.isNotEmpty() && name[0] in 'a'..'z' && '-' in name && name !in RESERVED_CUSTOM_NAMES &&
        name.none { it in 'A'..'Z' || isAsciiSpace(it) || it == '\u0000' || it == '/' || it == '>' }

private val RESERVED_CUSTOM_NAMES = setOf(
    "annotation-xml", "color-profile", "font-face", "font-face-src", "font-face-uri", "font-face-format", "font-face-name", "missing-glyph",
)

/** "Validate and extract" of the DOM standard: the namespace, the prefix and the local name. */
internal fun splitQualifiedName(namespace: String?, qualifiedName: String, attribute: Boolean): Triple<String?, String?, String> {
    val ns = if (namespace.isNullOrEmpty()) null else namespace
    val colon = qualifiedName.indexOf(':')
    val prefix = if (colon < 0) null else qualifiedName.substring(0, colon)
    val local = qualifiedName.substring(colon + 1)
    val valid = (prefix == null || prefix.isNotEmpty() && prefix.none { isAsciiSpace(it) || it == '\u0000' || it == '/' || it == '>' }) &&
        if (attribute) isValidAttributeName(local) else isValidElementName(local)
    if (!valid) throw KiteDomException("InvalidCharacterError", "'$qualifiedName' is not a valid name.")
    if (prefix != null && ns == null || prefix == "xml" && ns != Namespaces.XML ||
        (qualifiedName == "xmlns" || prefix == "xmlns") != (ns == Namespaces.XMLNS)
    ) throw KiteDomException("NamespaceError", "The namespace of '$qualifiedName' does not fit its prefix.")
    return Triple(ns, prefix, local)
}

internal val VOID_ELEMENTS: Set<String> = setOf(
    "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "source", "track", "wbr",
    "basefont", "bgsound", "frame", "keygen", "param",
)
