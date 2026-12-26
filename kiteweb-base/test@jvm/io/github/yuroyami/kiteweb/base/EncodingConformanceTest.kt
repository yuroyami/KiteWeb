package io.github.yuroyami.kiteweb.base

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/** The decoders against Chrome, over every pair of bytes and random runs. `tools/record_encodings.mjs` writes the answers. */
class EncodingConformanceTest {
    @Test
    fun decodesAsChromeDoes() {
        val recorded = Json.parseToJsonElement(javaClass.getResource("/chrome/encodings.json")!!.readText()).jsonObject
        assertEquals(39, recorded.size)
        val some = intArrayOf(0x1b, 0x24, 0x28, 0x42, 0x4a, 0x49, 0x40, 0x81, 0x30, 0x39, 0x84, 0x90, 0x8f, 0x8e, 0xe3, 0xf0, 0x9f, 0xff, 0xfe, 0x80, 0xed, 0xa0, 0xd8, 0xdc)
        val failures = ArrayList<String>()
        for ((name, list) in recorded) {
            val expected = list.jsonArray.map { it.jsonPrimitive.int }
            val encoding = WebEncoding.forLabel(name)!!
            fun decode(bytes: ByteArray, pieces: Boolean = false): String {
                val decoder = WebDecoder(encoding, fatal = false, ignoreBom = true)
                if (!pieces) return decoder.decode(bytes, flush = true)!!
                val out = StringBuilder()
                for (i in bytes.indices) out.append(decoder.decode(bytes, i, i + 1, flush = false))
                return out.append(decoder.decode(ByteArray(0), flush = true)).toString()
            }
            for (a in 0..255) {
                var h = 0
                for (b in 0..255) h = h * 31 + decode(byteArrayOf(a.toByte(), b.toByte())).hashCode()
                // Four letters with a mark stand here (88 62 is U+00CA U+0304). Chrome cuts them to U+0093 U+DF04.
                if (name == "big5" && a == 0x88) continue
                if (h != expected[a]) failures.add("$name pairs of 0x${a.toString(16)}")
            }
            var seed = 99L
            fun rnd(n: Int): Int { seed = seed * 48271 % 2147483647; return (seed / 65536).toInt() % n }
            for (i in 0 until 400) {
                val bytes = ByteArray(rnd(30))
                for (k in bytes.indices) bytes[k] = (if (rnd(2) != 0) some[rnd(some.size)] else rnd(256)).toByte()
                val text = decode(bytes)
                // After ESC $ and a byte that ends no escape, the standard reads the $ again as a letter. Chrome drops it.
                val brokenEscape = name == "iso-2022-jp" && (0 until bytes.size - 2).any { bytes[it].toInt() == 0x1b && bytes[it + 1].toInt() == 0x24 && bytes[it + 2] < 0 }
                if (!brokenEscape && text.hashCode() != expected[256 + i]) failures.add("$name run $i ${bytes.joinToString(" ") { (it.toInt() and 255).toString(16) }} gave ${text.map { it.code.toString(16) }}")
                if (decode(bytes, pieces = true) != text) failures.add("$name run $i in pieces")
            }
        }
        assertEquals("\u00CA\u0304", WebEncoding.decode(byteArrayOf(0x88.toByte(), 0x62), "Big5"))
        assertEquals(0, failures.size, failures.take(30).joinToString("\n"))
    }
}
