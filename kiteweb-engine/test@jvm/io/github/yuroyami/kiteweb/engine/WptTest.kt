@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.*
import java.io.File
import java.util.concurrent.*
import kotlin.test.Test

/**
 * Runs folders of the Web Platform Tests and writes what they said to `wpt/results`. It needs a checkout of the tests:
 * `KITEWEB_WPT=/path/to/wpt KITEWEB_WPT_FOLDERS="dom html/syntax" ./kotlin test -p jvm -m kiteweb-engine --include-classes='*WptTest'`.
 */
class WptTest {
    private val root = System.getenv("KITEWEB_WPT")?.let { File(it) }

    private class Result(val name: String, val passed: Int, val total: Int, val problem: String?, val failed: List<Pair<String, String>>)

    private val report = """
        setup({output: false, explicit_timeout: false});
        add_completion_callback((tests, status) => { const s = kite.postMessage; s({status: status.status, message: status.message ?? null, tests: tests.map(t => t.name.replace(/[\n\r]/g, ' ') + '\u0001' + t.status + '\u0001' + (t.message ?? '').replace(/[\n\r]/g, ' '))}); });
    """.trimIndent()

    /** The texts of an array in an array, as calls of `kite` send them. */
    private fun jsonStrings(t: String): List<String> = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(t).map { m ->
        Regex("\\\\(u[0-9a-fA-F]{4}|.)").replace(m.groupValues[1]) { e -> val x = e.groupValues[1]; when (x[0]) { 't' -> "\t"; 'n' -> "\n"; 'r' -> "\r"; 'b' -> "\b"; 'f' -> "\u000C"; 'u' -> x.drop(1).toInt(16).toChar().toString(); else -> x } }
    }.toList()
    /** The hands of the test driver, and what a screen reader hears: the element gets a mark, by which Kotlin finds it. */
    private val driver by lazy { File("../wpt/driver.js").readText() }
    private fun read(page: Page, json: String): String {
        val (n, what) = Regex("\"([^\"]*)\"").findAll(json).map { it.groupValues[1] }.toList()
        for (w in page.windows) forEachShadowIncluding(w.document) { if (it is io.github.yuroyami.kiteweb.dom.KiteElement && it.getAttribute("data-kite-asked") == n) return Names(w).let { a -> if (what == "touch") page.painter.fingers(w, it).toString() else if (what == "role") a.role(it) else a.name(it) } }
        return "no element"
    }

    private fun wrapper(file: File, path: String): String? {
        val meta = file.readLines().filter { it.startsWith("// META:") }.map { it.removePrefix("// META:").trim() }
        val global = meta.firstOrNull { it.startsWith("global=") }?.substringAfter('=')?.split(',')
        if (path.endsWith(".any.js") && global != null && global.none { it == "window" || it.startsWith("!") }) return null
        return "<!DOCTYPE html><meta charset=utf-8><script src=/resources/testharness.js></script><script src=/resources/testharnessreport.js></script>" +
            meta.filter { it.startsWith("script=") }.joinToString("") { "<script src=\"${it.substringAfter('=')}\"></script>" } + "<div id=log></div><script src=\"/$path\"></script>"
    }

    /** The queries that a test wants to run with, one after the other. */
    private fun variants(file: File): List<String> = if (file.extension == "js") meta(file).filter { it.startsWith("variant=") }.map { it.substringAfter('=') }.ifEmpty { listOf("") }
        else Regex("<meta\\s+name=[\"']?variant[\"']?\\s+content=(?:\"([^\"]*)\"|'([^']*)')").findAll(file.readText(Charsets.ISO_8859_1)).map { it.groupValues[1] + it.groupValues[2] }.toList().ifEmpty { listOf("") }
    private fun meta(file: File): List<String> = file.readLines().filter { it.startsWith("// META:") }.map { it.removePrefix("// META:").trim() }
    /** Whether a file for several kinds of global objects also runs in a worker. */
    private fun runsInWorker(file: File): Boolean = meta(file).firstOrNull { it.startsWith("global=") }?.substringAfter('=')?.split(',')?.any { it == "worker" || it == "dedicatedworker" } ?: true
    private fun worker(file: File, path: String): String = "self.GLOBAL = { isWindow: () => false, isWorker: () => true, isShadowRealm: () => false };\nimportScripts('/resources/testharness.js');\n" +
        meta(file).filter { it.startsWith("script=") }.joinToString("") { "importScripts('${it.substringAfter('=')}');\n" } + "importScripts('/$path');\ndone();\n"

    private fun find(url: String): Any? {
        val path = java.net.URLDecoder.decode(url.removePrefix(HOST).substringBefore('?').substringBefore('#').replace("+", "%2B"), "UTF-8").removePrefix("/")
        if (!url.startsWith(HOST)) return null
        if (path == "resources/testharnessreport.js") return report
        if (path == "resources/testdriver-vendor.js") return driver
        val f = File(root, path)
        if (f.isFile) {
            // The headers that the test server would send: from a file beside it, and from the address.
            val lines = listOf(File(f.parentFile, "__dir__.headers"), File(f.path + ".headers")).filter { it.isFile }.flatMap { it.readLines() }.filter { ':' in it }.map { it.substringBefore(':').trim() to it.substringAfter(':').trim() } +
                Regex("header\\(([^,]+),([^)]*)\\)").findAll(java.net.URLDecoder.decode(url.substringAfter('?', ""), "UTF-8")).map { it.groupValues[1] to it.groupValues[2] }
            return if (lines.isEmpty()) f.readBytes() else Reply(f.readBytes(), lines)
        }
        if (path.endsWith(".any.worker.js")) File(root, path.removeSuffix(".worker.js") + ".js").takeIf { it.isFile }?.let { return worker(it, it.relativeTo(root!!).path) }
        if (path.endsWith(".worker.html")) { val script = path.removeSuffix(".html") + ".js"; if (find("$HOST/$script") != null) return "<!DOCTYPE html><meta charset=utf-8><script src=/resources/testharness.js></script><script src=/resources/testharnessreport.js></script><div id=log></div><script>fetch_tests_from_worker(new Worker('/$script' + location.search))</script>" }
        for (kind in listOf(".any", ".window")) if (path.endsWith("$kind.html")) File(root, path.removeSuffix(".html") + ".js").takeIf { it.isFile }?.let { return wrapper(it, it.relativeTo(root!!).path) }
        return null
    }

    private fun run(path: String): Result {
        val p = TestPage(options = PageOptions(scriptMemory = 256 shl 20, scriptTime = 20_000.0, fonts = io.github.yuroyami.kiteweb.testkit.SystemFonts), find = ::find)
        try {
            p.onCall = { c ->
                if (c.name == "hand") { for (l in jsonStrings(c.json)) p.send(io.github.yuroyami.kiteweb.testkit.Hands.message(l)); ToPage.ExposedResult(c.id, "null", null) } else ToPage.ExposedResult(c.id, json(read(p.page, c.json)), null)
            }
            p.send(ToPage.Viewport(800f, 600f, 1f, 800f, 600f, "{}"))
            p.send(ToPage.Open(HOST + "/" + path, null, "", "", true, "{\"app\":true}"))
            p.send(ToPage.Expose("read")); p.send(ToPage.Expose("hand"))
            p.settle(12_000.0) { p.messages.lastOrNull() is FromPage.Post }
            val m = p.messages.firstOrNull { it is FromPage.Post } as? FromPage.Post
                ?: return Result(path, 0, 0, "no result" + (p.page.scriptsEnded?.let { ", the engine ended: $it at ${p.page.scriptFailure?.stackTrace?.firstOrNull { "kiteweb.engine" in it.className }}" } ?: "") + (p.log.firstOrNull()?.let { ", $it" } ?: ""), emptyList())
            val text = m.json
            val tests = jsonList(text.substring(text.indexOf("\"tests\":") + 8)).map { it.split('\u0001') }
            val status = Regex("\"status\":(\\d)").find(text)!!.groupValues[1]
            val bad = tests.filter { it[1] != "0" && it[1] != "4" }.map { it[0] to it[2] }
            val problem = when (status) { "0" -> null; "1" -> "error: " + Regex("\"message\":\"(.*?)\",\"tests").find(text)?.groupValues?.get(1); "2" -> "timeout"; else -> "status $status" }
            return Result(path, tests.size - bad.size, tests.size, problem, bad)
        } catch (t: Throwable) {
            return Result(path, 0, 0, "the engine threw $t at ${t.stackTrace.firstOrNull { "kiteweb" in it.className }}", emptyList())
        } finally { p.close() }
    }

    @Test
    fun runsTheFolders() {
        if (root == null) return
        val folders = (System.getenv("KITEWEB_WPT_FOLDERS") ?: "dom html/syntax").split(' ')
        val only = System.getenv("KITEWEB_WPT_ONLY")?.let { Regex(it) }
        val out = File(System.getenv("KITEWEB_WPT_OUT") ?: "../wpt/results").also { it.mkdirs() }
        for (folder in folders) {
            val files = File(root, folder).walkTopDown().filter { it.isFile }.map { it.relativeTo(root).path }.sorted().flatMap { path ->
                val name = path.substringAfterLast('/')
                when {
                    listOf("/resources/", "/support/", "/crashtests/", "/tools/").any { it in path } || Regex("-(manual|ref|notref|support)\\.|\\.(sub|https|tentative)\\.|\\.(headers|py|md|yml|css|json)$").containsMatchIn(name) -> emptyList()
                    path.endsWith(".any.js") || path.endsWith(".window.js") -> listOfNotNull(if (wrapper(File(root, path), path) == null) null else path.removeSuffix(".js") + ".html", if (path.endsWith(".any.js") && runsInWorker(File(root, path))) path.removeSuffix(".js") + ".worker.html" else null)
                    path.endsWith(".worker.js") -> listOf(path.removeSuffix(".js") + ".html")
                    name.substringAfterLast('.') in listOf("html", "htm", "xhtml", "xht", "svg", "xml") && "testharness.js" in File(root, path).readText(Charsets.ISO_8859_1) -> listOf(path)
                    else -> emptyList()
                }.let { pages -> if (pages.isEmpty()) pages else variants(File(root, path)).let { v -> pages.flatMap { p -> v.map { p + it } } } }
            }.filter { only == null || only.containsMatchIn(it) }.toList()
            // The scripts of a page may use much stack.
            val pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors()) { Thread(null, it, "wpt", 64L shl 20) }
            val results = files.map { pool.submit(Callable { run(it) }) }.map { it.get() }
            pool.shutdown()
            val text = StringBuilder("# $folder of the Web Platform Tests: ${results.sumOf { it.passed }} of ${results.sumOf { it.total }} tests in ${results.size} files pass. ")
            text.append("${results.count { it.problem == null && it.failed.isEmpty() }} files are clean, ${results.count { it.total == 0 }} gave no result.\n")
            text.append("# Made by WptTest. A line with a file gives what passed, the lines below it what did not.\n")
            for (r in results) {
                text.append("${r.name} ${r.passed}/${r.total}${r.problem?.let { " [${it.take(400)}]" } ?: ""}\n")
                for ((name, message) in r.failed.take(MAX)) text.append("  - ${name.take(150)}: ${message.take(LENGTH)}\n")
                if (r.failed.size > MAX) text.append("  - and ${r.failed.size - MAX} more\n")
            }
            File(out, folder.replace('/', '-') + ".txt").writeText(text.toString())
            println(text.lineSequence().first())
        }
    }

    private companion object {
        const val HOST = "http://web-platform.test:8000"

        /** How many failed tests of a file the results name. */
        val MAX = System.getenv("KITEWEB_WPT_LINES")?.toInt() ?: 3
        val LENGTH = System.getenv("KITEWEB_WPT_LENGTH")?.toInt() ?: 200
    }
}
