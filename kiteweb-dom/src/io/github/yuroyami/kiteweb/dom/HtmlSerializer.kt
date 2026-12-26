package io.github.yuroyami.kiteweb.dom

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** Writes a tree as HTML, by the fragment serializing algorithm of the HTML standard. */
@InternalKiteWebApi
public object HtmlSerializer {
    public fun outer(node: KiteNode): String = StringBuilder().also { write(it, node, node) }.toString()

    public fun inner(node: KiteNode): String {
        val out = StringBuilder()
        if (node is KiteElement && node.isHtml && node.localName in VOID_ELEMENTS) return ""
        val from = (node as? KiteElement)?.templateContents ?: node
        var child = from.firstChild
        while (child != null) {
            write(out, child, child)
            child = child.nextSibling
        }
        return out.toString()
    }

    private class Open(val element: KiteElement, val contents: KiteNode)

    private fun write(out: StringBuilder, top: KiteNode, within: KiteNode) {
        val open = ArrayList<Open>()
        var node: KiteNode = top
        while (true) {
            val inside = start(out, node)
            if (inside != null) {
                open.add(Open(node as KiteElement, inside))
                val first = inside.firstChild
                if (first != null) { node = first; continue }
                out.append("</").append(nameOf(node)).append('>')
                open.removeLast()
            }
            while (true) {
                if (node === within) return
                val next = node.nextSibling
                if (next != null) { node = next; break }
                val done = open.removeLastOrNull() ?: return
                out.append("</").append(nameOf(done.element)).append('>')
                node = done.element
            }
        }
    }

    private fun nameOf(element: KiteElement): String =
        if (element.isHtml || element.isSvg || element.namespace == Namespaces.MATHML) element.localName else element.qualifiedName

    /** Writes [node], or its start tag. Returns where its children are when it has an end tag. */
    private fun start(out: StringBuilder, node: KiteNode): KiteNode? {
        when (node) {
            is KiteElement -> {
                out.append('<').append(nameOf(node))
                for (a in node.attributes) {
                    out.append(' ')
                    out.append(
                        when (a.namespace) {
                            Namespaces.XML -> "xml:" + a.localName
                            Namespaces.XMLNS -> if (a.localName == "xmlns") "xmlns" else "xmlns:" + a.localName
                            Namespaces.XLINK -> "xlink:" + a.localName
                            else -> a.name
                        },
                    )
                    out.append("=\"")
                    escape(out, a.value, attribute = true)
                    out.append('"')
                }
                out.append('>')
                if (node.isHtml && node.localName in VOID_ELEMENTS) return null
                val shadow = node.shadowRoot
                if (shadow != null && shadow.isSerializable) {
                    out.append("<template shadowrootmode=\"").append(if (shadow.isOpen) "open" else "closed").append('"')
                    if (shadow.delegatesFocus) out.append(" shadowrootdelegatesfocus=\"\"")
                    out.append(" shadowrootserializable=\"\"")
                    if (shadow.isClonable) out.append(" shadowrootclonable=\"\"")
                    out.append('>').append(inner(shadow)).append("</template>")
                }
                return node.templateContents ?: node
            }
            is KiteText -> {
                val parent = node.parent
                if (parent is KiteElement && parent.isHtml && parent.localName in RAW_TEXT) out.append(node.data)
                else escape(out, node.data, attribute = false)
            }
            is KiteComment -> out.append("<!--").append(node.data).append("-->")
            is KiteProcessingInstruction -> out.append("<?").append(node.target).append(' ').append(node.data).append(if (node.ownerDocument.isHtml) "?>" else "?>")
            is KiteDoctype -> out.append("<!DOCTYPE ").append(node.name).append('>')
            else -> Unit
        }
        return null
    }

    private val RAW_TEXT = setOf("style", "script", "xmp", "iframe", "noembed", "noframes", "plaintext", "noscript")

    private fun escape(out: StringBuilder, text: String, attribute: Boolean) {
        for (c in text) when (c) {
            '&' -> out.append("&amp;")
            '\u00A0' -> out.append("&nbsp;")
            '"' -> if (attribute) out.append("&quot;") else out.append(c)
            '<' -> out.append("&lt;")
            '>' -> out.append("&gt;")
            else -> out.append(c)
        }
    }
}
