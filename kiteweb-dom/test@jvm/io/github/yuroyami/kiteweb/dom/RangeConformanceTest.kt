package io.github.yuroyami.kiteweb.dom

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/** Random changes of a tree and a range against what Chrome made of them. `tools/record_ranges.mjs` writes the answers. */
class RangeConformanceTest {
    @Test
    fun changesTheTreeAsChromeDoes() {
        val recorded = Json.parseToJsonElement(javaClass.getResource("/chrome/ranges.json")!!.readText()).jsonObject
        val start = recorded["start"]!!.jsonPrimitive.content
        for ((number, case) in recorded["cases"]!!.jsonArray.withIndex()) {
            val document = KiteDocument.empty()
            val set = RangeSet(document)
            document.listeners = listOf(set)
            val x = document.createElement("div")
            x.innerHtml = start
            val range = set.create()
            range.selectNodeContents(x)
            fun all() = listOf<KiteNode>(x) + x.descendants
            val done = ArrayList<String>()
            for (step in case.jsonArray) {
                val call = step.jsonArray[0].jsonArray
                val op = call[0].jsonPrimitive.content
                val (i, o, j) = call.drop(1).map { it.jsonPrimitive.int }
                done.add("$op $i $o $j")
                val l = all()
                val n = l[i]
                var text = ""
                fun html(f: KiteFragment) = document.createElement("div").also { it.appendChild(f) }.innerHtml
                try {
                    when (op) {
                        "setStart" -> range.setStart(n, o)
                        "setEnd" -> range.setEnd(n, o)
                        "delete" -> range.deleteContents()
                        "extract" -> text = html(range.extractContents())
                        "clone" -> text = html(range.extractContents(copy = true))
                        "insertText" -> range.insertNode(document.createText("new"))
                        "insertElement" -> range.insertNode(document.createElement("q"))
                        "splitText" -> (n as KiteText).splitText(o)
                        "replaceData" -> (n as KiteCharacterData).replaceData(o, j, "xy")
                        "normalize" -> n.normalize()
                        "move" -> l[j].insertBefore(n, l[j].children.drop(o).firstOrNull())
                        "remove" -> n.remove()
                        "selectNode" -> range.selectNode(n)
                        "collapse" -> range.collapse(o % 2 == 0)
                    }
                } catch (e: KiteDomException) { text = "!" + e.name }
                val after = all()
                val tree = after.joinToString("|") { if (it is KiteElement) "<${it.localName} ${it.children.count()}" else if (it is KiteComment) "<!--${it.data}" else (it as KiteText).data }
                val where = "case $number after $done"
                assertEquals(step.jsonArray[1].jsonPrimitive.content, text, where)
                assertEquals(step.jsonArray[2].jsonPrimitive.content, tree, where)
                assertEquals(step.jsonArray[3].jsonArray.map { it.jsonPrimitive.int }, listOf(after.indexOf(range.start.node), range.start.offset, after.indexOf(range.end.node), range.end.offset), where)
                assertEquals(step.jsonArray[4].jsonPrimitive.content, range.text, where)
            }
        }
    }
}
