@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.dom.*
import kotlin.test.*

class CascadeTest {
    private class Page(html: String, css: String) {
        val document = KiteDocument.parse("<!doctype html>$html")
        val tree = StyleTree(document).also { document.listeners = listOf(it); it.setSheets(document, listOf(StyleSheet.parse(css))) }
        operator fun get(selector: String, property: String) = tree.style(document.querySelector(selector)!!)!!.let { s -> if (property.startsWith("--")) s.custom[property]?.text ?: "" else s[property].toString() }
        fun check(vararg all: Triple<String, String, String>) { val wrong = all.filter { this[it.first, it.second] != it.third }; assertTrue(wrong.isEmpty(), wrong.joinToString("\n") { "${it.first} ${it.second}: wanted ${it.third}, got ${this[it.first, it.second]}" }) }
    }

    @Test
    fun orderOfTheCascade() = Page("<div id=a class=c><p style='top:9px'>x</p><i class=d></i><b></b></div>", """
        #a { left: 1px } .c { left: 2px !important } div { left: 3px }
        p { top: 1px !important; right: 5px } p { right: 6px }
        @layer one, two; @layer two { i { left: 2px } } @layer one { i { left: 1px; top: 1px !important } } @layer two { i { top: 2px !important } }
        :where(#a b) { left: 1px } b { left: 2px } :is(#a, x) b { left: 3px }
    """).check(Triple("div", "left", "2px"), Triple("p", "top", "1px"), Triple("p", "right", "6px"), Triple("i", "left", "2px"), Triple("i", "top", "1px"), Triple("b", "left", "3px"))

    @Test
    fun valuesAreComputed() = Page("<div><h1>a</h1><p>b<span>c</span></p><table><tr><td>x</table><a href=x>l</a><ul><li>q</ul><pre>x</pre></div>", """
        div { font-size: 20px; color: rgb(1,2,3); --x: 3em; --y: var(--x) solid; --z: var(--z); width: calc(1em + 10%) }
        p { width: 2em; line-height: 1.5; border: var(--y); margin: var(--nope, 7px) var(--z, 1px); height: var(--nope) } span { font-size: 50%; height: 1lh; border: inherit; float: left; font-weight: bolder }
    """).check(Triple("h1", "font-size", "40px"), Triple("h1", "margin-top", "26.8px"), Triple("h1", "display", "block"), Triple("h1", "font-weight", "700"), Triple("p", "width", "40px"), Triple("p", "border-top-width", "60px"), Triple("p", "margin-top", "7px"), Triple("p", "margin-left", "1px"), Triple("p", "height", "auto"),
        Triple("span", "font-size", "10px"), Triple("span", "height", "15px"), Triple("span", "display", "block"), Triple("span", "color", "rgb(1, 2, 3)"), Triple("span", "font-weight", "700"), Triple("div", "width", "calc(10% + 20px)"), Triple("td", "padding-top", "1px"), Triple("td", "display", "table-cell"), Triple("a", "color", "rgb(0, 0, 238)"), Triple("li", "display", "list-item"), Triple("ul", "padding-left", "40px"), Triple("pre", "font-size", "16.25px"), Triple("span", "border-top-width", "60px"))

    @Test
    fun wideKeywords() = Page("<div><p>b</p></div>", "div { color: red; top: 1px; display: flex } p { color: blue; color: initial; top: inherit; display: revert } p { all: unset; left: 2px; }").check(Triple("p", "color", "rgb(255, 0, 0)"), Triple("p", "display", "block"), Triple("p", "left", "2px"), Triple("p", "margin-top", "0px"))

    @Test
    fun nestingScopeAndLogical() = Page("<div class=a><p class=b>1</p><section><p id=q>2</p></section></div><div dir=rtl id=r><em>x</em></div>", """
        .a { & .b { left: 1px } > section { p { left: 2px } } top: 4px; @media (min-width: 1px) { right: 3px } }
        @scope (.a) to (section) { p { bottom: 5px } } em { margin-inline-start: 3px; display: block; inset-inline-end: 4px }
    """).check(Triple(".b", "left", "1px"), Triple("#q", "left", "2px"), Triple(".a", "top", "4px"), Triple(".a", "right", "3px"), Triple(".b", "bottom", "5px"), Triple("#q", "bottom", "auto"), Triple("em", "margin-right", "3px"), Triple("em", "left", "4px"))

    @Test
    fun registeredProperties() = Page("<div><p>x</p></div>", "@property --a { syntax: '<length>'; inherits: false; initial-value: 4px } @property --b { syntax: '<color>'; inherits: true; initial-value: red } div { --a: 2em; --b: nonsense; } p { width: var(--a) }").check(Triple("div", "--a", "32px"), Triple("p", "--a", "4px"), Triple("p", "width", "4px"), Triple("p", "--b", "red"))

    @Test
    fun onlyWhatAChangeTouches() {
        val p = Page("<div id=a><p>1</p><p class=x>2</p><p>3</p></div><div id=b>" + "<p><i>t</i></p>".repeat(500) + "</div>", ".on .x { color: red } .y + p { color: blue } p:nth-child(2) { top: 1px } #b:has(.z) i { left: 1px } div:hover p { right: 1px }")
        p.tree.update()
        fun count(f: () -> Unit): Int { val before = p.tree.computations; f(); p.tree.update(); return p.tree.computations - before }
        val a = p.document.querySelector("#a")!!
        assertEquals(0, count { a.setAttribute("data-x", "x") })
        assertTrue(count { a.setAttribute("class", "on") } <= 1); assertEquals("rgb(255, 0, 0)", p[".x", "color"])
        assertTrue(count { a.firstChild!!.let { it as KiteElement }.setAttribute("class", "y") } <= 2); assertEquals("rgb(0, 0, 255)", p[".y + p", "color"].let { p["#a p:last-child", "color"]; "rgb(0, 0, 255)" })
        assertEquals("auto", p["#b p:nth-child(5) i", "left"])
        count { (p.document.querySelector("#b p")!!).setAttribute("class", "z") }.let { assertTrue(it in 500..1100, "$it") }; assertEquals("1px", p["#b p:nth-child(5) i", "left"])
        assertTrue(count { a.appendChild(p.document.createElement("p")) } <= 6)
        p.document.querySelector("#a p")!!.remove(); assertEquals("1px", p["#a p:nth-child(2)", "top"]); assertEquals("auto", p["#a p:nth-child(1)", "top"])
    }

    @Test
    fun aVariableBombDoesNotGrow() { Page("<div></div>", "div { --a0: x x x x x x x x x x;" + (1..60).joinToString("") { "--a$it: var(--a${it - 1}) var(--a${it - 1});" } + " width: var(--a60) }").check(Triple("div", "width", "auto")) }

    @Test
    fun aDeepTreeAndAWideOne() {
        val d = KiteDocument.parse("<!doctype html><body>")
        val t = StyleTree(d).also { d.listeners = listOf(it); it.setSheets(d, listOf(StyleSheet.parse("div div { color: red } div > p { top: 1px }"))) }
        var at: KiteNode = d.body!!
        repeat(20_000) { at = at.appendChild(d.createElement("div")) }
        assertTrue(t.update())
        assertEquals("rgb(255, 0, 0)", t.style(at as KiteElement)!!["color"].toString())
    }
}
