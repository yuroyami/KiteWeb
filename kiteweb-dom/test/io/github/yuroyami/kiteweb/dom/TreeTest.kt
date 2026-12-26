package io.github.yuroyami.kiteweb.dom

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TreeTest {
    private val page = KiteDocument.parse("<!doctype html><title> A  page </title><h1 id=top class='a b'>Hi <b>there</b></h1><p>One<p>Two")

    @Test
    fun readsThePageOfTheReadme() {
        assertEquals("Hi there", page.querySelector("h1")?.textContent)
        assertEquals("A page", page.title)
        assertEquals(QuirksMode.NONE, page.quirksMode)
        assertEquals(listOf("One", "Two"), page.querySelectorAll("p").map { it.textContent })
        assertSame(page.querySelector("h1"), page.getElementById("top"))
        assertEquals(listOf("a", "b"), page.querySelector("h1")!!.classes)
    }

    @Test
    fun movesAndRemovesNodes() {
        val h1 = page.querySelector("h1")!!
        val body = page.body!!
        body.appendChild(h1)
        assertSame(h1, body.lastChild)
        assertTrue(h1.isConnected)
        h1.remove()
        assertNull(page.getElementById("top"))
        assertEquals(false, h1.firstChild!!.isConnected)
        assertFailsWith<KiteDomException> { h1.querySelector("b")!!.appendChild(h1) }
        val fragment = page.createFragment()
        fragment.appendChild(page.createText("x"))
        fragment.appendChild(h1)
        body.insertBefore(fragment, body.firstChild)
        assertEquals("x", (body.firstChild as KiteText).data)
        assertNull(fragment.firstChild)
        assertSame(h1, page.getElementById("top"))
    }

    @Test
    fun setsInnerHtml() {
        val body = page.body!!
        body.innerHtml = "<ul><li>a<li>b &amp; c</ul>"
        assertEquals("<ul><li>a</li><li>b &amp; c</li></ul>", body.innerHtml)
        body.innerHtml = "<table><td>x"
        assertEquals("<table><tbody><tr><td>x</td></tr></tbody></table>", body.innerHtml)
    }

    @Test
    fun readsXml() {
        val svg = KiteDocument.parseXml("<?xml version='1.0'?><!DOCTYPE s [<!ENTITY hi 'a<b>c</b>'>]><s xmlns='urn:x' xmlns:q='urn:q' q:a='1'>&hi;<![CDATA[<z>]]></s>")
        val top = assertNotNull(svg.documentElement)
        assertEquals("urn:x", top.namespace)
        assertEquals("1", top.getAttributeNS("urn:q", "a"))
        assertEquals("ac<z>", top.textContent)
        for (bad in listOf("", "<a>", "<a></b>", "<a x=1/>", "<a x='1' x='2'/>", "<a>&nope;</a>", "<a/><b/>", "<q:a/>", "<a>&amp</a>", "<a><!-- -- --></a>", "text<a/>")) {
            assertFailsWith<KiteXmlException>(bad) { KiteDocument.parseXml(bad) }
        }
        // Entities that hold each other ten times over do not fill the memory.
        val bomb = (1..12).joinToString("") { "<!ENTITY e$it '${"&e${it - 1};".repeat(10)}'>" }
        assertFailsWith<KiteXmlException> { KiteDocument.parseXml("<!DOCTYPE a [<!ENTITY e0 'xxxxxxxxxx'>$bomb]><a>&e12;</a>") }
    }

    /** A page may nest as deep as it likes. No walk may use the stack of the thread. */
    @Test
    fun survivesDeepTrees() {
        val depth = 100_000
        val document = KiteDocument.empty()
        var at: KiteNode = document
        repeat(depth) { at = at.appendChild(document.createElement("div")) }
        at.appendChild(document.createText("deep"))
        assertEquals("deep", document.documentElement!!.textContent)
        assertEquals(depth * 11 + 4, document.toHtml().length)
        val top = document.documentElement!!
        assertTrue(top.contains(at))
        assertSame(document, at.root)
        assertEquals(20, top.compareDocumentPosition(at))
        assertEquals(1, document.querySelectorAll("div:not(:has(div))").size)
        assertEquals("deep", at.children.first().textContent)
        top.normalize()
        val set = RangeSet(document)
        document.listeners = listOf(set)
        val range = set.create()
        range.selectNodeContents(at)
        assertEquals("deep", range.text)
        document.listeners = emptyList()
        val other = KiteDocument.empty()
        other.adopt(top)
        assertSame(other, at.ownerDocument)
        document.adopt(top)
        document.appendChild(top)
        val copy = top.cloneNode(deep = true)
        assertEquals("deep", copy.textContent)
        assertEquals(depth, document.querySelectorAll("div").size)
        document.documentElement!!.remove()
        assertNull(document.documentElement)
        assertEquals("x", KiteDocument.parse("<div>".repeat(depth) + "x").documentElement!!.textContent)
        assertEquals("x", KiteDocument.parse("<b><p>".repeat(3000) + "x").body!!.textContent)
    }

    @Test
    fun anyTextIsAPage() {
        val random = Random(7)
        val pieces = listOf(
            "<", ">", "</", "/>", "<!--", "-->", "<![CDATA[", "]]>", "&", "&amp", "&#x", ";", "\"", "'", "=", " ", "\u0000", "a", "é", "\uD800",
            "<table>", "<tr>", "<td>", "</table>", "<p>", "</p>", "<b>", "</b>", "<a>", "<template>", "</template>", "<svg>", "<math>", "<mi>", "<foreignObject>",
            "<select>", "<option>", "<script>", "</script>", "<title>", "<form>", "<frameset>", "</body>", "</html>", "<!doctype html>", "<?x", "<plaintext>", "<caption>",
            "<li>", "<button>", "<h1>", "</h2>", "<nobr>", "<applet>", "</br>", "<image>", "<selectedcontent>", "<template shadowrootmode=open>", "<col>",
        )
        repeat(4000) {
            val text = buildString { repeat(random.nextInt(1, 60)) { append(pieces[random.nextInt(pieces.size)]) } }
            val document = KiteDocument.parse(text)
            assertNotNull(document.documentElement, text)
            checkLinks(document)
            document.toHtml()
            document.body?.let { KiteDocument.parseFragment(text, it) }
        }
    }

    private fun checkLinks(node: KiteNode) {
        var n: KiteNode? = node
        while (n != null) {
            var previous: KiteNode? = null
            var child = n.firstChild
            while (child != null) {
                assertSame(n, child.parent)
                assertSame(previous, child.previousSibling)
                previous = child
                child = child.nextSibling
            }
            assertSame(previous, n.lastChild)
            n = n.next(node)
        }
    }

    @Test
    fun findsFilesAhead() {
        val found = ArrayList<String>()
        val scanner = PreloadScanner { found.add("${it.kind} ${it.address}") }
        val html = """<base href=/a/><link rel=stylesheet href=s.css><link rel="preload" as=font href=f.woff2><script src=a.js></script>
            <script>'<img src=no1.png>'</script><!-- <img src=no2.png> --><img src=i.png><img src=late.png loading=lazy><script type=module src=m.js></script>
            <template><img src=no3.png></template><style>/* @import "no4.css"; */ @import url("t.css"); p{}</style><script nomodule src=no5.js></script>
            <picture><source srcset="big.png 2x"><img src=small.png></picture><video poster=p.png></video><img src=i.png><script type=text/x src=no6.js></script>"""
        html.chunked(7).forEach { scanner.write(it) }
        assertEquals(
            listOf("STYLE s.css", "FONT f.woff2", "SCRIPT a.js", "IMAGE i.png", "MODULE m.js", "STYLE t.css", "IMAGE big.png 2x", "IMAGE p.png"), found,
        )
    }

    @Test
    fun writesSelectors() {
        fun same(from: String, to: String = from) = assertEquals(to, SelectorList.parse(from).toString())
        same("a.b#c[d=\"e\"]:not(f, g) > h + i ~ j k")
        same("*.a", ".a")
        same(":nth-child(2n+1)")
        same(":nth-child(odd)", ":nth-child(2n+1)")
        same("a:hover::before")
        same("a:before", "a::before")
        same(".\\31 a")
        assertEquals((1 shl 20) + (2 shl 10) + 1, SelectorList.parse("a.b#c:hover").specificity)
        assertEquals(0, SelectorList.parse(":where(#a)").specificity)
    }
}
