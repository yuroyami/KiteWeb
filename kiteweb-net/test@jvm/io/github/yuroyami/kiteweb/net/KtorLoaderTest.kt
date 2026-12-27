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
}
