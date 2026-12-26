package io.github.yuroyami.kiteweb.dom

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** Selectors against what Chrome finds. `tools/record_selectors.mjs` writes the answers. */
class SelectorConformanceTest {
    @Test
    fun findsWhatChromeFinds() {
        val page = KiteDocument.parse(javaClass.getResource("/chrome/selectors.html")!!.readText())
        val recorded = Json.parseToJsonElement(javaClass.getResource("/chrome/selectors.json")!!.readText()).jsonObject
        val all = page.descendants.filterIsInstance<KiteElement>().toList()
        assertEquals(recorded["elements"]!!.jsonPrimitive.int, all.size)
        val index = all.withIndex().associate { it.value to it.index }
        val failures = ArrayList<String>()
        val cases = recorded["cases"]!!.jsonArray
        for (case in cases) {
            val (selector, found) = case.jsonArray.let { it[0].jsonPrimitive.content to it[1] }
            if (selector in OTHER_THAN_CHROME) continue
            val expected = if (found is JsonNull) null else (found as JsonArray).map { it.jsonPrimitive.int }
            val actual = try { page.querySelectorAll(selector).map { index[it] } } catch (_: KiteDomException) { null }
            if (actual != expected) failures.add("$selector\n  expected $expected\n  actual   $actual")
        }
        File("build/kiteweb-reports").also { it.mkdirs() }.resolve("selectors.txt").writeText(failures.joinToString("\n\n========\n"))
        println("selectors: ${cases.size - OTHER_THAN_CHROME.size - failures.size} of ${cases.size - OTHER_THAN_CHROME.size} pass, ${OTHER_THAN_CHROME.size} left out")
        assertEquals(0, failures.size, failures.take(20).joinToString("\n"))
    }

    private companion object {
        /** What the Selectors standard allows and Chrome does not know, and what needs the state of a form. */
        val OTHER_THAN_CHROME = setOf(
            "[type=TEXT s]", ":lang(\"en\")", ":lang(\"*-GB\")", ":lang(en, fr)", ":lang(fr-*)", "p:before:hover",
            ":valid", // The engine answers it with the values of the page, not the markup.
        )
    }
}
