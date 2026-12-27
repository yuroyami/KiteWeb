@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.media

import io.github.yuroyami.kiteweb.*
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.engine.EnginePages
import io.github.yuroyami.kiteweb.host.*
import io.github.yuroyami.kiteweb.net.KtorLoader
import io.github.yuroyami.kiteweb.protocol.ToPage
import io.github.yuroyami.kiteweb.testkit.SystemFonts
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.util.concurrent.Executors
import kotlin.test.Test

/**
 * Runs folders of the Web Platform Tests through all of KiteWeb: the host with its rules, the real network and the player, against
 * the server that belongs to the tests. Add its names to the hosts of the machine with `./wpt make-hosts-file`, start it with
 * `./wpt serve` in the checkout, and then
 * `KITEWEB_WPT=/path/to/wpt KITEWEB_WPT_FOLDERS="fetch cookies" ./kotlin test -p jvm -m kiteweb-media --include-classes='*HostWptTest'`.
 */
class HostWptTest {
    private val root = System.getenv("KITEWEB_WPT")?.let { File(it) }
    private class Result(val name: String, val passed: Int, val total: Int, val problem: String?, val failed: List<Pair<String, String>>)

    private val report = """
        setup({output: false, explicit_timeout: false});
        if (self.kite && kite.report) add_completion_callback((tests, status) => kite.report({status: status.status, message: status.message ?? null, tests: tests.map(t => [t.name.replace(/[\n\r]/g, ' '), t.status, String(t.message ?? '').replace(/[\n\r]/g, ' ')])}));
    """.trimIndent()

    private object Scripts : KiteWebScripts
    /** The network of the machine, with one file of its own: how the tests tell what they found. */
    private inner class Net(val inner: KiteWebLoader) : KiteWebLoader by inner {
        override suspend fun <T> load(request: LoadRequest, take: suspend (LoadResponse) -> T): T =
            if (request.url.substringBefore('?').substringAfterLast('/') !in setOf("testharnessreport.js", "testdriver-vendor.js")) inner.load(request, take) else take(object : LoadResponse {
                override val status = 200; override val headers = listOf("Content-Type" to "text/javascript", "Access-Control-Allow-Origin" to "*"); private var left: ByteArray? = (if ("vendor" in request.url) DRIVER else report).encodeToByteArray()
                override suspend fun read() = left.also { left = null }
            })
    }

    private fun isHttps(path: String) = Regex("\\.(https|serviceworker|h2)\\.|wpt_flags=https").containsMatchIn(path)
    private suspend fun run(net: KiteWebLoader, path: String): Result {
        val base = if (isHttps(path)) "https://$HOST:8443" else "http://$HOST:8000"
        val engine = KiteWebEngine(KiteWebStorage.inMemory(), KiteWebConfig(Foreign.Full).apply {
            maker = EnginePages(SystemFonts); scripts(Scripts); System.getenv("KITEWEB_WPT_LOG")?.let { log { l -> println("$path: $l") } }; loader(net); media(KitePlayerMedia(needsTap = false)); livePages = 1000; windowsNeedNoTap = true
            site("http://$HOST:8000", scripts = true); site("https://$HOST:8443", scripts = true)
            site("http://www.$HOST:8000", scripts = true); site("https://www.$HOST:8443", scripts = true)
            for (h in HOSTS) for (p in listOf(8000, 8001)) insecure("http://$h:$p")
            for (h in HOSTS) for (p in listOf(8443, 8444)) insecure("https://$h:$p")
        })
        val page = engine.newPage()
        try {
            val answer = CompletableDeferred<String>()
            page.on(base) { exposeJson("report") { answer.complete(it); "null" } }
            // The fingers of the test driver.
            fun drives(page: KiteWebPage) { for (at in listOf(base, base.replace("//", "//www."))) {
            page.on(at) { exposeJson("click") { a -> val (x, y) = Regex("-?[0-9.]+").findAll(a).map { it.value.toFloat() }.toList(); for (k in listOf("down", "up")) page.send(ToPage.Pointer(k, 1, "mouse", x, y, 0, if (k == "down") 1 else 0, if (k == "down") 0.5f else 0f, 1, 0)); "null" } }
            page.on(at) { exposeJson("clearCookies") { engine.clearAll(); "null" }; exposeJson("cookieFacts") { JsonArray(engine.cookieFacts(base).map { m -> JsonObject(m.mapValues { (_, v) -> JsonPrimitive(v) }) }).toString() } }
            } }
            drives(page)
            page.send(ToPage.Viewport(800f, 600f, 1f, 800f, 600f, "{}"))
            val frames = engine.scope0().launch { while (true) { delay(16); page.frame() } }
            // Windows that a test opens, and those that they open.
            val windows = java.util.concurrent.ConcurrentHashMap.newKeySet<KiteWebPage>()
            fun shows(p: KiteWebPage) { engine.scope0().launch(frames) { p.windows.collect { l -> for (w in l) if (windows.add(w)) { drives(w); launch { while (true) { delay(16); w.frame() } }; shows(w) } } } }
            shows(page)
            if (System.getenv("KITEWEB_WPT_LOG") != null) { fun hears(p: KiteWebPage, n: String) { engine.scope0().launch(frames) { p.console.collect { println("$n: $it") } } }; hears(page, "page"); engine.scope0().launch(frames) { page.windows.collect { l -> for (w in l) hears(w, "window ${w.state.value.url}") } } }
            page.load("$base/$path")
            val text = try { withTimeout(LIMIT) { answer.await() } } catch (e: TimeoutCancellationException) { return Result(path, 0, 0, "no result; ${page.state.value.error?.message ?: page.state.value.url}", emptyList()) } finally { frames.cancel() }
            val o = Json.parseToJsonElement(text).let { (it as? JsonArray)?.first() ?: it }.jsonObject
            val tests = o["tests"]!!.jsonArray.map { it.jsonArray }
            val bad = tests.filter { it[1].jsonPrimitive.int != 0 && it[1].jsonPrimitive.int != 4 }.map { it[0].jsonPrimitive.content to it[2].jsonPrimitive.content }
            val problem = when (val s = o["status"]!!.jsonPrimitive.int) { 0 -> null; 1 -> "error: " + o["message"]?.jsonPrimitive?.contentOrNull; 2 -> "timeout"; else -> "status $s" }
            return Result(path, tests.size - bad.size, tests.size, problem, bad)
        } catch (e: CancellationException) { throw e } catch (t: Throwable) { return Result(path, 0, 0, "the engine threw $t at ${t.stackTrace.firstOrNull { "kiteweb" in it.className }}", emptyList()) } finally { page.close(); engine.close() }
    }
    private fun KiteWebEngine.scope0() = CoroutineScope(Dispatchers.Default)

    private fun variants(path: String): List<String> {
        val f = File(root, path); val text = f.readText(Charsets.ISO_8859_1)
        val meta = text.lineSequence().filter { it.startsWith("// META:") }.map { it.removePrefix("// META:").trim() }.toList()
        val all = (meta.filter { it.startsWith("variant=") }.map { it.substringAfter('=') } + Regex("<meta name=\"?variant\"? content=\"([^\"]*)\"").findAll(text).map { it.groupValues[1] }).ifEmpty { listOf("") }
        val global = meta.firstOrNull { it.startsWith("global=") }?.substringAfter('=')?.split(',')
        val pages = when {
            path.endsWith(".any.js") -> { val b = path.removeSuffix(".js"); listOfNotNull(if (global == null || "window" in global || "dedicatedworker-module" !in global && global.all { it.startsWith("!") }) "$b.html" else null, if (global == null || "worker" in global || "dedicatedworker" in global) "$b.worker.html" else null) }
            path.endsWith(".window.js") || path.endsWith(".worker.js") -> listOf(path.removeSuffix(".js") + ".html")
            path.substringAfterLast('.') in setOf("html", "htm", "xhtml", "svg", "xml") && "testharness.js" in text -> listOf(path)
            else -> emptyList()
        }
        return pages.flatMap { p -> all.filter { "wpt_flags=h2" !in it && "websocket-h3" !in it }.map { p + it } }
    }

    @Test fun runsTheFolders() {
        if (root == null) return
        trust(File(root, "tools/certs/cacert.pem"))
        val only = System.getenv("KITEWEB_WPT_ONLY")?.let { Regex(it) }
        val out = File(System.getenv("KITEWEB_WPT_OUT") ?: "../wpt/results").also { it.mkdirs() }
        val net = Net(KtorLoader())
        val pool = Executors.newFixedThreadPool(WIDTH).asCoroutineDispatcher()
        for (folder in (System.getenv("KITEWEB_WPT_FOLDERS") ?: "fetch").split(' ')) {
            val files = File(root, folder).walkTopDown().filter { it.isFile }.map { it.relativeTo(root).path }.sorted().filter { path ->
                listOf("/resources/", "/support/", "/crashtests/", "/tools/").none { it in path } && !Regex("-(manual|ref|notref|support)\\.|\\.(tentative|h2)\\.|\\.(headers|py|md|yml|css|json)$").containsMatchIn(path)
            }.flatMap { variants(it) }.filter { only == null || only.containsMatchIn(it) }.toList()
            val gate = kotlinx.coroutines.sync.Semaphore(WIDTH)
            val results = runBlocking { files.map { async(pool) { gate.acquire(); try { run(net, it) } finally { gate.release() } } }.awaitAll() }
            val text = StringBuilder("# $folder of the Web Platform Tests: ${results.sumOf { it.passed }} of ${results.sumOf { it.total }} tests in ${results.size} files pass. ")
            text.append("${results.count { it.problem == null && it.failed.isEmpty() }} files are clean, ${results.count { it.total == 0 }} gave no result.\n")
            text.append("# Made by HostWptTest with the server of the tests. A line with a file gives what passed, the lines below it what did not.\n")
            for (r in results) {
                text.append("${r.name} ${r.passed}/${r.total}${r.problem?.let { " [${it.take(400)}]" } ?: ""}\n")
                for ((name, message) in r.failed.take(MAX)) text.append("  - ${name.take(150)}: ${message.take(200)}\n")
                if (r.failed.size > MAX) text.append("  - and ${r.failed.size - MAX} more\n")
            }
            File(out, folder.replace('/', '-') + ".txt").writeText(text.toString())
            println(text.lineSequence().first())
        }
        pool.close()
    }

    /** Trusts the certificates of the test server besides those of the machine. */
    private fun trust(file: File) {
        val c = file.inputStream().use { java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(it) }
        val store = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType()); store.load(null, null); store.setCertificateEntry("wpt", c)
        val f = File.createTempFile("trust", ".jks"); f.outputStream().use { store.store(it, "changeit".toCharArray()) }
        // The hosts of the tests are this machine, so no proxy knows them.
        System.setProperty("http.nonProxyHosts", listOfNotNull(System.getProperty("http.nonProxyHosts"), HOST, "*.$HOST", "not-$HOST", "*.not-$HOST").joinToString("|"))
        System.setProperty("javax.net.ssl.trustStore", f.path); System.setProperty("javax.net.ssl.trustStorePassword", "changeit")
    }

    private companion object {
        val DRIVER = """{ let kite = self.kite; try { kite ??= top.kite; } catch {}
            if (kite?.click) { const i = test_driver_internal; i.in_automation = true; i.click = async (e, at) => { await kite.click([at.x, at.y]); await new Promise(r => setTimeout(r, 30)); };
                const facts = async () => (await kite.cookieFacts()).map(c => ({ ...c, secure: c.secure === 'true', httpOnly: c.httpOnly === 'true', expiry: c.expiry === null ? undefined : +c.expiry }));
                i.delete_all_cookies = async () => { await kite.clearCookies(); }; i.get_all_cookies = facts; i.get_named_cookie = async n => (await facts()).find(c => c.name === n); }
        }""".trimIndent()
        const val HOST = "web-platform.test"
        val HOSTS = listOf(HOST, "not-$HOST").flatMap { h -> listOf(h) + listOf("www", "www1", "www2", "xn--n8j6ds53lwwkrqhv28a", "xn--lve-6lad").map { "$it.$h" } }
        val MAX = System.getenv("KITEWEB_WPT_LINES")?.toInt() ?: 3
        val WIDTH = System.getenv("KITEWEB_WPT_WIDTH")?.toInt() ?: 6
        val LIMIT = System.getenv("KITEWEB_WPT_SECONDS")?.toLongOrNull()?.times(1000) ?: 25_000L
    }
}
