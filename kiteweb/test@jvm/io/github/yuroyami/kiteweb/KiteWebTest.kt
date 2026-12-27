package io.github.yuroyami.kiteweb

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import com.sun.net.httpserver.HttpServer
import io.github.yuroyami.kiteweb.compose.*
import io.github.yuroyami.kiteweb.host.*
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import kotlin.test.*

/** The examples of the README, as an app would write them. */
class KiteWebTest {
    private fun ImageComposeScene.until(f: () -> Boolean) { var t = 0L; val end = System.nanoTime() + 15_000_000_000; while (!f() && System.nanoTime() < end) { render(t).close(); t += 16_000_000; Thread.sleep(8) } }

    @Test fun ownPage() {
        val web = KiteWebEngine { app("shop") { path -> if (path.endsWith("index.html")) "<title>Shop</title><body style='background:teal'><script>kite.add({a: 2, b: 3}).then(n => document.title = 'Sum ' + n)</script>".encodeToByteArray() else null }; scripts(QuickJs) }
        lateinit var state: KiteWebViewState
        val scene = ImageComposeScene(300, 200) { state = rememberKiteWebViewState(web, "app://shop/index.html") { on("app://shop") { exposeJson("add") { json -> "${Regex("\\d+").findAll(json).sumOf { it.value.toInt() }}" } } }; KiteWebView(state) }
        scene.until { state.state.title == "Sum 5" && !state.state.isLoading }
        assertEquals("Sum 5", state.state.title)
        scene.close(); web.close()
    }

    @Test fun oneLine() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { x -> val b = "<body style='background:#ff0000'>Hi".encodeToByteArray(); x.responseHeaders.add("Content-Type", "text/html"); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) } }
        server.start()
        try {
            val scene = ImageComposeScene(300, 200) { KiteWebView("http://localhost:${server.address.port}/") }
            fun red() = scene.render(0).toComposeImageBitmap().toPixelMap()[150, 150].let { it.red > 0.9f && it.green < 0.1f }
            scene.until { red() }
            assertTrue(red(), "the page is not there")
            scene.close()
        } finally { server.stop(0) }
    }

    @Test fun withoutAView(): Unit = runBlocking {
        KiteWebEngine { app("a") { "<title>One</title>".encodeToByteArray() } }.use { web -> web.open("app://a/").use { page -> assertEquals("One", page.state.value.title) } }
    }
}
