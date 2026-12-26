package io.github.yuroyami.kiteweb.base

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The data of the Web Platform Tests for URLs and host names. */
class UrlConformanceTest {
    private fun data(name: String): JsonElement =
        Json.parseToJsonElement(checkNotNull(javaClass.getResource("/wpt/$name")) { "no $name" }.readText())

    private fun JsonObject.text(key: String): String? = this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content

    private fun part(url: KiteUrl, name: String): String = when (name) {
        "href" -> url.href()
        "protocol" -> url.protocol
        "username" -> url.username
        "password" -> url.password
        "host" -> url.hostWithPort
        "hostname" -> url.hostname
        "port" -> url.portString
        "pathname" -> url.pathname
        "search" -> url.search
        "hash" -> url.hash
        "origin" -> url.origin()
        else -> error(name)
    }

    private fun report(kind: String, run: Int, failures: List<String>) {
        assertTrue(run > 100, "$kind ran only $run cases")
        assertEquals(0, failures.size, "$kind: ${failures.size} of $run failed:\n" + failures.take(20).joinToString("\n"))
    }

    @Test
    fun parses() {
        val failures = ArrayList<String>()
        var run = 0
        for (case in data("urltestdata.json").jsonArray) {
            if (case !is JsonObject) continue
            run++
            val input = case.text("input")!!
            val url = KiteUrl.parse(input, case.text("base"))
            if (case.text("failure") == "true") {
                if (url != null) failures += "$input should fail, got ${url.href()}"
                continue
            }
            if (url == null) { failures += "$input should parse"; continue }
            for (name in listOf("href", "protocol", "username", "password", "host", "hostname", "port", "pathname", "search", "hash", "origin")) {
                val expected = case.text(name) ?: continue
                if (part(url, name) != expected) failures += "$input $name: ${part(url, name)} not $expected"
            }
        }
        report("urltestdata", run, failures)
    }

    @Test
    fun sets() {
        val failures = ArrayList<String>()
        var run = 0
        for ((name, cases) in data("setters_tests.json").jsonObject) {
            if (cases !is JsonArray || name == "comment") continue
            for (case in cases) {
                run++
                case as JsonObject
                val url = KiteUrl.parse(case.text("href")!!)!!
                url.set(name, case.text("new_value")!!)
                for ((key, expected) in case["expected"]!!.jsonObject) {
                    if (part(url, key) != expected.jsonPrimitive.content) failures += "$case: $key is ${part(url, key)}"
                }
            }
        }
        report("setters", run, failures)
    }

    @Test
    fun hostNames() {
        val failures = ArrayList<String>()
        var run = 0
        for (file in listOf("toascii.json", "IdnaTestV2.json")) for (case in data(file).jsonArray) {
            if (case !is JsonObject) continue
            run++
            val input = case.text("input")!!
            // The row for an empty name checks ToASCII alone. In a URL, the `x` of the path becomes the host.
            if (input.isEmpty()) continue
            if (UNASSIGNED.any { it in input } && case.text("output") != null) continue
            val host = KiteUrl.parse("https://$input/x")?.host
            if (host != case.text("output")) failures += "$input: $host not ${case.text("output")}"
        }
        report("host names", run, failures)
    }

    private companion object {
        /**
         * U+3E8AC and U+3F8CD. The rows want a host for them, but IdnaMappingTable.txt of Unicode 17 lists both as
         * disallowed because no character has these numbers. Chrome and Node refuse them too.
         */
        val UNASSIGNED = listOf("\uD8BA\uDCAC", "\uD8BE\uDCCD")
    }
}
