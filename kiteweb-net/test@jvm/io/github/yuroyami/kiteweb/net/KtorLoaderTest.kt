package io.github.yuroyami.kiteweb.net

import com.sun.net.httpserver.HttpServer
import io.github.yuroyami.kiteweb.host.*
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.zip.GZIPOutputStream
import kotlin.test.*

class KtorLoaderTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val body = x.requestBody.readBytes()
            when (x.requestURI.path) {
                "/go" -> { x.responseHeaders.add("Location", "/end"); x.responseHeaders.add("Set-Cookie", "a=1"); x.responseHeaders.add("Set-Cookie", "b=2"); x.sendResponseHeaders(302, -1) }
                "/gzip" -> { val b = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write("hello ".repeat(20_000).encodeToByteArray()) } }.toByteArray(); x.responseHeaders.add("Content-Encoding", "gzip"); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b) }
                else -> { val b = (x.requestMethod + " " + x.requestURI + " " + x.requestHeaders.getFirst("Content-Type") + " " + x.requestHeaders.getFirst("X-A") + " " + body.decodeToString()).encodeToByteArray(); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b) }
            }
            x.close()
        }
        start()
    }
    private val at = "http://localhost:${server.address.port}"
    private val loader = KtorLoader()
    @AfterTest fun end() { loader.close(); server.stop(0) }
    private suspend fun LoadResponse.text(): String { var all = ByteArray(0); while (true) all += read() ?: break; return all.decodeToString() }

    @Test fun loads() = runBlocking {
        assertEquals("GET /a%20b?x=%2B&y null 1 ", loader.load(LoadRequest("$at/a%20b?x=%2B&y", headers = listOf("X-A" to "1"))) { it.text() })
        assertEquals("PUT / text/plain;charset=UTF-8 null body", loader.load(LoadRequest("$at/", "PUT", listOf("Content-Type" to "text/plain;charset=UTF-8"), "body".encodeToByteArray())) { it.text() })
        loader.load(LoadRequest("$at/go")) { r -> assertEquals(302, r.status); assertEquals(listOf("a=1", "b=2"), r.headers.filter { it.first.equals("set-cookie", true) }.map { it.second }); assertEquals("/end", r.headers.first { it.first.equals("location", true) }.second) }
        loader.load(LoadRequest("$at/gzip")) { r -> assertEquals(120_000, r.text().length); assertTrue(r.headers.none { it.first.equals("content-encoding", true) }) }
    }

    @Test fun refusals() = runBlocking {
        assertEquals(LoadException.Reason.PRIVATE, assertFailsWith<LoadException> { loader.load(LoadRequest("$at/", refusesPrivateAddresses = true)) { } }.reason)
        assertEquals(LoadException.Reason.REFUSED, assertFailsWith<LoadException> { loader.load(LoadRequest("http://localhost:1/")) { } }.reason)
        assertFailsWith<IllegalStateException> { loader.load(LoadRequest("$at/")) { error("mine") } }
        Unit
    }

    /** A server for one socket. It says back what it hears, and closes with 3001 when it hears "end". */
    private fun echo(): Int {
        val s = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        Thread {
            s.accept().use { c ->
                val input = java.io.DataInputStream(c.getInputStream()); val out = c.getOutputStream()
                val head = buildString { while (!endsWith("\r\n\r\n")) append(input.read().toChar()) }
                val key = Regex("Sec-WebSocket-Key: (.*)\r", RegexOption.IGNORE_CASE).find(head)!!.groupValues[1]
                val answer = java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encodeToByteArray()))
                out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $answer\r\nSec-WebSocket-Protocol: two\r\nSet-Cookie: a=1\r\n\r\n".encodeToByteArray())
                while (true) {
                    val kind = input.read() and 15; if (kind == 15) break
                    val size = (input.read() and 127).let { if (it == 126) input.readUnsignedShort() else it }
                    val mask = ByteArray(4).also { input.readFully(it) }; val b = ByteArray(size).also { input.readFully(it) }
                    for (i in b.indices) b[i] = (b[i].toInt() xor mask[i and 3].toInt()).toByte()
                    if (kind == 8) break
                    if (b.decodeToString() == "end") { out.write(byteArrayOf(0x88.toByte(), 5, (3001 shr 8).toByte(), 3001.toByte()) + "bye".encodeToByteArray()); continue }
                    out.write(byteArrayOf((0x80 or kind).toByte(), 126, (size shr 8).toByte(), size.toByte()) + b)
                }
            }
            s.close()
        }.apply { isDaemon = true; start() }
        return s.localPort
    }
    @Test fun sockets() = runBlocking {
        loader.connect(LoadRequest("ws://localhost:${echo()}/"), listOf("one", "two")) { s ->
            assertEquals("two", s.protocol); assertEquals("a=1", s.headers.single { it.first.equals("set-cookie", true) }.second)
            s.send("hé"); assertEquals("hé", s.receive())
            s.send(ByteArray(500) { it.toByte() }); assertContentEquals(ByteArray(500) { it.toByte() }, s.receive() as ByteArray)
            s.send("end"); assertNull(s.receive()); assertEquals(3001, s.closeCode); assertEquals("bye", s.closeReason)
        }
    }
}
