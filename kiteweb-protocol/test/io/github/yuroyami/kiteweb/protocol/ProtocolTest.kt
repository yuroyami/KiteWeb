package io.github.yuroyami.kiteweb.protocol

import kotlin.random.Random
import kotlin.test.*

class ProtocolTest {
    @Test
    fun valuesComeBack() {
        val w = ByteWriter(1)
        val ints = listOf(0, 1, -1, 63, 64, -64, -65, Int.MAX_VALUE, Int.MIN_VALUE)
        ints.forEach { w.int(it) }
        w.text("é"); w.text("語\uD800"); w.textOrNull(null); w.double(-0.0); w.float(1.5f); w.long(Long.MIN_VALUE); w.bytes(byteArrayOf(1, -1)); w.pairs(listOf("a" to "b"))
        val r = ByteReader(w.toByteArray())
        assertEquals(ints, ints.map { r.int() })
        assertEquals("é", r.text()); assertEquals("語\uD800", r.text()); assertNull(r.textOrNull()); assertEquals(-0.0, r.double()); assertEquals(1.5f, r.float())
        assertEquals(Long.MIN_VALUE, r.long()); assertContentEquals(byteArrayOf(1, -1), r.bytes()); assertEquals(listOf("a" to "b"), r.pairs())
        assertTrue(r.isAtEnd)
    }

    @Test
    fun messagesComeBack() {
        val a = ToPage.decode(ToPage.ResponseStart(7, "https://a.example/", 200, "OK", listOf("X" to "ä"), "basic").toBytes()) as ToPage.ResponseStart
        assertEquals(listOf<Any>(7, "https://a.example/", 200, "OK", listOf("X" to "ä"), "basic"), listOf(a.id, a.url, a.status, a.statusText, a.headers, a.kind))
        val b = FromPage.decode(FromPage.SocketSend(1, null, byteArrayOf(5)).toBytes()) as FromPage.SocketSend
        assertNull(b.text); assertContentEquals(byteArrayOf(5), b.bytes)
    }

    @Test
    fun anyBytesEndInAMessageOrAnError() {
        val random = Random(3)
        repeat(20_000) {
            val bytes = random.nextBytes(random.nextInt(40))
            try { FromPage.decode(bytes) } catch (_: ProtocolException) {}
            try { ToPage.decode(bytes) } catch (_: ProtocolException) {}
        }
    }
}
