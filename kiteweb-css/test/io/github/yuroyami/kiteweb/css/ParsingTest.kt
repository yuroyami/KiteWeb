@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import kotlin.test.*

class ParsingTest {
    private fun style(text: String) = DeclarationBlock.parse(text).text
    private fun same(vararg pairs: Pair<String, String>) { val wrong = pairs.filter { style(it.first) != it.second }; assertTrue(wrong.isEmpty(), wrong.joinToString("\n") { "${it.first}\n  wanted ${it.second}\n  got    ${style(it.first)}" }) }

    @Test
    fun everyInitialValueIsAValue() { for (p in Properties.all) if (!p.isShorthand) p.initial; for (p in Properties.all) if (p.isShorthand && p.kind != "all") Shorthands.write(p, p.longhands.map { Properties[it].initial }) }

    @Test
    fun valuesHaveOneForm() = same(
        "COLOR: RED" to "color: red;",
        "color: #ABC; color: nonsense" to "color: rgb(170, 187, 204);",
        "color: rgb(1 2 3 / 50%)" to "color: rgba(1, 2, 3, 0.5);",
        "color: hsl(120deg 100% 25%)" to "color: rgb(0, 128, 0);",
        "color: oklch(0.5 0.1 30)" to "color: oklch(0.5 0.1 30);",
        "color: color-mix(in srgb, red 30%, blue)" to "color: color-mix(in srgb, red 30%, blue);",
        "margin: 1px 2px 1px 2px" to "margin: 1px 2px;",
        "margin: 0 auto !important" to "margin: 0px auto !important;",
        "border: 1px solid red" to "border: 1px solid red;",
        "border: none" to "border: medium;",
        "font: italic bold 12px/1.5 Arial, 'Times New Roman', serif" to "font: italic bold 12px / 1.5 Arial, \"Times New Roman\", serif;",
        "background: url(a.png) no-repeat center / cover, red" to "background: url(\"a.png\") center center / cover no-repeat, red;",
        "flex: 1" to "flex: 1 1 0%;",
        "grid-area: a" to "grid-area: a;",
        "grid-template: 'a b' 10px 'c d' auto / 1fr 2fr" to "grid-template: \"a b\" 10px \"c d\" / 1fr 2fr;",
        "width: calc(1px + 2px)" to "width: calc(3px);",
        "width: calc(10% + (1em - 2px) * 3)" to "width: calc(10% + 3em - 6px);",
        "width: min(10px, 20px)" to "width: calc(10px);",
        "transition: opacity .3s ease-in" to "transition: opacity 0.3s ease-in;",
        "animation: spin 2s linear infinite" to "animation: 2s linear infinite spin;",
        "-webkit-transform: rotate(45deg)" to "transform: rotate(45deg);",
        "--x:  a b ; color: var(--x)" to "--x: a b; color: var(--x);",
        "width: 10; height: -1px" to "",
        "transform: translate(10px) scale(2)" to "transform: translate(10px) scale(2);",
        "background-image: linear-gradient(to right, red 10%, blue)" to "background-image: linear-gradient(to right, red 10%, blue);",
        "display: inline flow-root" to "display: inline-block;",
        "margin: var(--a) 2px" to "margin: var(--a) 2px;",
        "grid-template-columns: [a] repeat(2, minmax(10px, 1fr)) [b] auto" to "grid-template-columns: [a] repeat(2, minmax(10px, 1fr)) [b] auto;",
        "text-decoration: underline dotted red" to "text-decoration: underline dotted red;",
        "box-shadow: inset 0 0 5px red, 1px 1px" to "box-shadow: red 0px 0px 5px inset, 1px 1px;",
    )

    @Test
    fun quirks() {
        assertEquals("width: 10px; color: rgb(171, 205, 239);", DeclarationBlock.parse("width: 10; color: abcdef", quirks = true).text)
        assertEquals("", DeclarationBlock.parse("width: 10; color: abcdef").text)
    }

    @Test
    fun sheets() {
        val s = StyleSheet.parse("@layer a, b; @import 'x.css' layer(q) screen; a:hover, b > c { color: red; & d { width: 1px } margin: 0 } @media (min-width: 100px) and (hover) { p { color: blue } } ::-webkit-nonsense { color: red } ::nonsense { color: red } @unknown x { y { } } @keyframes k { from { top: 0 } 50%, to { top: 1px } } @supports (display: grid) and (not (display: nonsense)) { x { top: 0 } }")
        assertEquals("@layer a, b;\n@import url(\"x.css\") layer(q) screen;\na:hover, b > c {\n  color: red;\n  & d { width: 1px; }\n  margin: 0px;\n}\n@media (min-width: 100px) and (hover) {\n  p { color: blue; }\n}\n::-webkit-nonsense { color: red; }\n@keyframes k { \n  0% { top: 0px; }\n  50%, 100% { top: 1px; }\n}\n@supports (display: grid) and (not (display: nonsense)) {\n  x { top: 0px; }\n}", s.rules.joinToString("\n") { it.text })
        assertTrue((s.rules.last() as SupportsRule).holds)
    }

    @Test
    fun media() {
        val env = MediaEnvironment(800.0, 600.0)
        for ((q, r) in listOf("" to true, "screen" to true, "print" to false, "not print" to true, "(width >= 800px)" to true, "(400px < width < 800px)" to false, "(max-width: 50em)" to true, "(orientation: landscape)" to true, "(nonsense)" to false, "not (nonsense)" to false, "(aspect-ratio: 4/3)" to true, "print, (hover)" to true, "(min-width: 100px) or (nonsense)" to true, "(prefers-color-scheme: dark)" to false))
            assertEquals(r, MediaList.parse(q).matches(env), q)
        assertEquals("not all", MediaList.parse("(width").let { MediaList.parse("a b") }.toString())
    }

    @Test
    fun supports() {
        assertTrue(Supports.test("display", "grid")); assertFalse(Supports.test("display", "nonsense")); assertTrue(Supports.test("(display: grid) and (color: red)")); assertTrue(Supports.test("selector(a > b)")); assertFalse(Supports.test("selector(::nonsense)")); assertTrue(Supports.test("display: flex")); assertFalse(Supports.test("not (display: flex)"))
    }

    @Test
    fun attacks() {
        style("width: " + "calc(".repeat(50_000)); style("width: calc(" + "1px + ".repeat(20_000) + "1px)"); style("color: " + "color-mix(in srgb, red, ".repeat(5_000)); style("font-family: " + "a, ".repeat(50_000) + "b")
        style("background: " + "url(a) ".repeat(5_000)); style("grid-template-columns: " + "[a] 1fr ".repeat(20_000)); style("transform: " + "scale(1) ".repeat(20_000)); style("font-variant: " + "ruby ".repeat(3_000))
        StyleSheet.parse("a{".repeat(20_000)); StyleSheet.parse("@media x{".repeat(20_000)); StyleSheet.parse("a:is(".repeat(20_000)); MediaList.parse("(".repeat(50_000)); MediaList.parse("not (".repeat(50_000))
    }
}
