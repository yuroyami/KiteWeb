package io.github.yuroyami.kiteweb.dom

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** Writes a tree as XML, by the DOM Parsing standard. */
@InternalKiteWebApi
public object XmlSerializer {
    private class Open(val node: KiteNode, val prefixes: Map<String, String>, val namespace: String?, val end: String)

    public fun write(top: KiteNode): String {
        val out = StringBuilder()
        val open = ArrayList<Open>()
        var made = 1
        var node: KiteNode? = top
        while (node != null) {
            val around = open.lastOrNull()
            var into: KiteNode? = null
            when (node) {
                is KiteElement -> {
                    val prefixes = HashMap(around?.prefixes ?: mapOf("xml" to Namespaces.XML))
                    var standard = around?.namespace
                    val declared = StringBuilder()
                    for (a in node.attributes) if (a.namespace == Namespaces.XMLNS) { if (a.prefix == null) standard = a.value.ifEmpty { null } else prefixes[a.localName] = a.value }
                    val own = node.attributes.firstOrNull { it.namespace == Namespaces.XMLNS && it.prefix == null }
                    var name = node.localName
                    val prefix = node.prefix
                    if (prefix != null && node.namespace != null) {
                        if (prefixes[prefix] != node.namespace) { prefixes[prefix] = node.namespace; declared.append(" xmlns:$prefix=\"").append(escape(node.namespace, true)).append('"') }
                        name = "$prefix:$name"
                    } else if (standard != node.namespace || own != null && own.value.ifEmpty { null } != node.namespace) {
                        standard = node.namespace
                        declared.append(" xmlns=\"").append(escape(node.namespace.orEmpty(), true)).append('"')
                    }
                    out.append('<').append(name).append(declared)
                    for (a in node.attributes) {
                        if (a === own && declared.startsWith(" xmlns=")) continue
                        out.append(' ')
                        if (a.namespace == null) out.append(a.localName)
                        else if (a.namespace == Namespaces.XMLNS) out.append(if (a.prefix == null) "xmlns" else "xmlns:" + a.localName)
                        else {
                            val p = prefixes.entries.firstOrNull { it.key == a.prefix && it.value == a.namespace }?.key ?: prefixes.entries.firstOrNull { it.value == a.namespace }?.key
                                ?: (a.prefix?.takeIf { it !in prefixes } ?: "ns${made++}").also { prefixes[it] = a.namespace; out.append("xmlns:$it=\"").append(escape(a.namespace, true)).append("\" ") }
                            out.append(p).append(':').append(a.localName)
                        }
                        out.append("=\"").append(escape(a.value, true)).append('"')
                    }
                    val inside: KiteNode = node.templateContents ?: node
                    if (inside.firstChild == null) {
                        if (node.isHtml && node.localName !in VOID_ELEMENTS) out.append("></").append(name).append('>') else out.append(if (node.isHtml) " />" else "/>")
                    } else { out.append('>'); into = inside; open.add(Open(node, prefixes, standard, "</$name>")) }
                }
                is KiteCData -> out.append("<![CDATA[").append(node.data).append("]]>")
                is KiteText -> out.append(escape(node.data, false))
                is KiteComment -> out.append("<!--").append(node.data).append("-->")
                is KiteProcessingInstruction -> out.append("<?").append(node.target).append(' ').append(node.data).append("?>")
                is KiteDoctype -> {
                    out.append("<!DOCTYPE ").append(node.name)
                    if (node.publicId.isNotEmpty()) out.append(" PUBLIC \"").append(node.publicId).append('"') else if (node.systemId.isNotEmpty()) out.append(" SYSTEM")
                    if (node.systemId.isNotEmpty()) out.append(" \"").append(node.systemId).append('"')
                    out.append('>')
                }
                else -> if (node.firstChild != null) { into = node; open.add(Open(node, around?.prefixes ?: mapOf("xml" to Namespaces.XML), around?.namespace, "")) }
            }
            if (into != null) { node = into.firstChild; continue }
            var next: KiteNode? = null
            while (true) {
                if (node === top) return out.toString()
                next = node!!.nextSibling
                if (next != null) break
                val o = open.removeLast()
                out.append(o.end)
                node = o.node
            }
            node = next
        }
        return out.toString()
    }

    private fun escape(text: String, attribute: Boolean): String {
        if (text.none { it in "&<>\"\t\n\r" }) return text
        return buildString {
            for (c in text) when (c) {
                '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;")
                '"' -> if (attribute) append("&quot;") else append(c)
                '\t' -> if (attribute) append("&#9;") else append(c)
                '\n' -> if (attribute) append("&#xA;") else append(c)
                '\r' -> if (attribute) append("&#xD;") else append(c)
                else -> append(c)
            }
        }
    }
}
