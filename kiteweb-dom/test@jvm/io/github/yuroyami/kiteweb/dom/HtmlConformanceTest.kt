package io.github.yuroyami.kiteweb.dom

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The parser against the public tests that the browsers share. */
class HtmlConformanceTest {
    private fun folder(path: String): List<File> = File(javaClass.getResource(path)!!.toURI()).listFiles()!!.sortedBy { it.name }

    private class Case(val file: String, val line: Int, val data: String, val fragment: String?, val scripting: Boolean?, val expected: String)

    private fun read(file: File): List<Case> {
        val out = ArrayList<Case>()
        val lines = file.readBytes().decodeToString().split('\n')
        var i = 0
        while (i < lines.size) {
            if (lines[i] != "#data") { i++; continue }
            val start = i + 1
            val sections = LinkedHashMap<String, ArrayList<String>>()
            var name = ""
            while (i < lines.size && !(lines[i] == "#data" && name.isNotEmpty())) {
                val line = lines[i]
                if (line.startsWith("#") && (line in HEADERS) && (name != "#document" || line == "#description")) {
                    name = line
                    sections[name] = ArrayList()
                } else sections[name]?.add(line)
                i++
            }
            val expected = sections["#document"]!!.toMutableList()
            while (expected.isNotEmpty() && expected.last().isEmpty()) expected.removeLast()
            val scripting = if ("#script-on" in sections) true else if ("#script-off" in sections) false else null
            out.add(Case(file.name, start, sections["#data"]!!.joinToString("\n"), sections["#document-fragment"]?.firstOrNull(), scripting, expected.joinToString("\n")))
        }
        return out
    }

    private fun dump(top: KiteNode): String {
        val out = ArrayList<String>()
        fun line(depth: Int, text: String) { out.add("| " + "  ".repeat(depth) + text) }
        fun walk(node: KiteNode, depth: Int) {
            when (node) {
                is KiteDoctype -> line(depth, "<!DOCTYPE ${node.name}" + (if (node.publicId.isEmpty() && node.systemId.isEmpty()) "" else " \"${node.publicId}\" \"${node.systemId}\"") + ">")
                is KiteComment -> line(depth, "<!-- ${node.data} -->")
                is KiteProcessingInstruction -> line(depth, "<?${node.target} ${node.data}?>")
                is KiteText -> line(depth, "\"${node.data}\"")
                is KiteElement -> {
                    val prefix = when (node.namespace) { Namespaces.SVG -> "svg "; Namespaces.MATHML -> "math "; else -> "" }
                    line(depth, "<$prefix${node.localName}>")
                    node.attributes.map { a -> (if (a.namespace != null) "${a.prefix ?: "xmlns"} ${a.localName}" else a.localName) to a.value }.map { (n, v) -> (if (n == "xmlns xmlns") "xmlns xmlns" else n) to v }
                        .sortedBy { it.first }.forEach { line(depth + 1, "${it.first}=\"${it.second}\"") }
                    node.shadowRoot?.let { s -> line(depth + 1, "#shadow-root"); s.children.forEach { walk(it, depth + 2) } }
                    node.templateContents?.let { c -> line(depth + 1, "content"); c.children.forEach { walk(it, depth + 2) } }
                }
                else -> Unit
            }
            if (node !is KiteElement || node.templateContents == null) node.children.forEach { walk(it, depth + 1) }
        }
        top.children.forEach { walk(it, 0) }
        return out.joinToString("\n")
    }

    private fun run(case: Case, scripting: Boolean, pieces: Random?): String {
        val doc = KiteDocument.empty()
        if (case.fragment != null) {
            val (ns, name) = case.fragment.split(' ').let { if (it.size == 2) (if (it[0] == "svg") Namespaces.SVG else Namespaces.MATHML) to it[1] else Namespaces.HTML to it[0] }
            return dump(KiteDocument.parseFragment(case.data, doc.createElementNS(ns, name), scripting))
        }
        val parser = HtmlParser(doc, scripting = scripting)
        if (pieces == null) parser.write(case.data) else {
            var at = 0
            while (at < case.data.length) { val n = minOf(case.data.length, at + pieces.nextInt(1, 5)); parser.write(case.data.substring(at, n)); at = n }
        }
        parser.end()
        return dump(doc)
    }

    @Test
    fun treesOfThePublicTests() {
        var count = 0
        val failures = ArrayList<String>()
        val random = Random(1)
        // The `scripted_` files need a script engine. kiteweb-script runs them.
        for (file in folder("/wpt/html")) if (!file.name.startsWith("scripted_")) for (case in read(file)) {
            for (scripting in listOfNotNull(case.scripting ?: true, if (case.scripting == null) false else null)) for (pieces in listOf(null, random)) {
                count++
                val actual = try { run(case, scripting, pieces) } catch (e: Throwable) { "threw $e ${e.stackTrace.take(4)}" }
                if (actual != case.expected) failures.add("${case.file}:${case.line} scripting=$scripting pieces=${pieces != null}\n${case.data.take(300)}\n--- expected\n${case.expected.take(900)}\n--- actual\n${actual.take(900)}")
            }
        }
        report("trees", count, failures)
    }

    @Test
    fun tokensOfThePublicTests() {
        var count = 0
        val failures = ArrayList<String>()
        for (file in folder("/html5lib/tokenizer")) {
            val tests = Json.parseToJsonElement(file.readText()).jsonObject["tests"]?.jsonArray ?: continue
            for (test in tests) {
                val t = test.jsonObject
                val escaped = t["doubleEscaped"]?.jsonPrimitive?.boolean == true
                fun text(s: String) = if (escaped) Regex("\\\\u([0-9a-fA-F]{4})").replace(s) { it.groupValues[1].toInt(16).toChar().toString() } else s
                val input = text(t["input"]!!.jsonPrimitive.content)
                val expected = merge((t["output"]!!.jsonArray).map { token ->
                    val a = token as JsonArray
                    val kind = a[0].jsonPrimitive.content
                    when (kind) {
                        "StartTag" -> "<" + text(a[1].jsonPrimitive.content) + (a[2] as JsonObject).entries.map { text(it.key) to text(it.value.jsonPrimitive.content) }.sortedBy { it.first }.joinToString("") { " ${it.first}=${it.second}" } + (if (a.size > 3) "/" else "") + ">"
                        "EndTag" -> "</" + text(a[1].jsonPrimitive.content) + ">"
                        "DOCTYPE" -> "DOCTYPE " + a.drop(1).joinToString("|") { it.jsonPrimitive.contentOrNull?.let(::text) ?: "null" }
                        "ProcessingInstruction" -> "$kind:${text(a[1].jsonPrimitive.content)} ${a.getOrNull(2)?.jsonPrimitive?.contentOrNull?.let(::text).orEmpty()}"
                        else -> "$kind:" + text(a[1].jsonPrimitive.content)
                    }
                })
                for (state in t["initialStates"]?.jsonArray?.map { it.jsonPrimitive.content } ?: listOf("Data state")) {
                    count++
                    val got = ArrayList<String>()
                    val tokenizer = HtmlTokenizer(object : TokenSink {
                        override fun characters(text: String) { got.add("Character:$text") }
                        override fun tag(token: TagToken) {
                            got.add(if (token.isEnd) "</${token.name}>" else "<" + token.name + token.names.zip(token.values).sortedBy { it.first }.joinToString("") { " ${it.first}=${it.second}" } + (if (token.selfClosing) "/" else "") + ">")
                        }
                        override fun comment(data: String) { got.add("Comment:$data") }
                        override fun doctype(token: DoctypeToken) { got.add("DOCTYPE ${token.name}|${token.publicId}|${token.systemId}|${!token.forceQuirks}") }
                        override fun instruction(target: String, data: String) { got.add("ProcessingInstruction:$target $data") }
                        override fun end() = Unit
                        override val allowsCData: Boolean get() = state == "CDATA section state"
                    })
                    tokenizer.state = when (state) {
                        "Data state" -> HtmlTokenizer.State.DATA
                        "PLAINTEXT state" -> HtmlTokenizer.State.PLAINTEXT
                        "RCDATA state" -> HtmlTokenizer.State.RCDATA
                        "RAWTEXT state" -> HtmlTokenizer.State.RAWTEXT
                        "Script data state" -> HtmlTokenizer.State.SCRIPT_DATA
                        "CDATA section state" -> HtmlTokenizer.State.CDATA
                        else -> error(state)
                    }
                    tokenizer.lastStartTag = t["lastStartTag"]?.jsonPrimitive?.content.orEmpty()
                    tokenizer.append(input)
                    tokenizer.close()
                    tokenizer.run()
                    if (merge(got) != expected) failures.add("${file.name} ${t["description"]} [$state]\n$input\n--- expected $expected\n--- actual   ${merge(got)}")
                }
            }
        }
        report("tokens", count, failures)
    }

    private fun merge(tokens: List<String>): List<String> {
        val out = ArrayList<String>()
        for (t in tokens) if (t.startsWith("Character:") && out.lastOrNull()?.startsWith("Character:") == true) out[out.size - 1] += t.substring(10) else out.add(t)
        return out
    }

    private fun report(name: String, count: Int, failures: List<String>) {
        println("$name: ${count - failures.size} of $count pass")
        File("build/kiteweb-reports").also { it.mkdirs() }.resolve("$name.txt").writeText(failures.joinToString("\n\n========\n"))
        assertTrue(count > 1000, "only $count tests were found")
        assertEquals(0, failures.size, "${failures.size} of $count fail, the first ones:\n" + failures.take(5).joinToString("\n\n"))
    }

    private companion object {
        val HEADERS = setOf("#data", "#errors", "#new-errors", "#document-fragment", "#script-on", "#script-off", "#document", "#description")
    }
}
