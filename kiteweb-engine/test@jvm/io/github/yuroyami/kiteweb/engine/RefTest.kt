@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.paint.Raster
import io.github.yuroyami.kiteweb.protocol.*
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.*
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test

/**
 * Runs the reference tests of the Web Platform Tests: a page passes when it looks the same as the page it names, drawn by the rasterizer, pixel by
 * pixel, apart from the difference that the test itself allows. The results go to `wpt/results`, in files that end with `.ref.txt`.
 * `KITEWEB_WPT=/path/to/wpt KITEWEB_REF_FOLDERS="css/CSS2" ./kotlin test -p jvm -m kiteweb-engine --include-classes='*RefTest'`.
 */
class RefTest {
    private val root = System.getenv("KITEWEB_WPT")?.let { File(it) }
    private class Rule(val path: String, val isMatch: Boolean)
    private class Fuzzy(val ref: String?, val depth: IntRange, val pixels: IntRange)
    private class Result(val name: String, val isGood: Boolean, val note: String)
    private class Shot(val pixels: IntArray, val problem: String?)

    private fun find(url: String): Any? {
        if (!url.startsWith(HOST)) return null
        val path = java.net.URLDecoder.decode(url.removePrefix(HOST).substringBefore('?').substringBefore('#').replace("+", "%2B"), "UTF-8").removePrefix("/")
        return File(root, path).takeIf { it.isFile }?.readBytes()
    }
    private fun shoot(path: String): Shot {
        val p = TestPage(options = PageOptions(scriptMemory = 128 shl 20, scriptTime = 10_000.0, fonts = io.github.yuroyami.kiteweb.testkit.SystemFonts), find = ::find)
        try {
            p.send(ToPage.Viewport(W.toFloat(), H.toFloat(), 1f, W.toFloat(), H.toFloat(), "{}"))
            p.send(ToPage.Open(HOST + "/" + path, null, "", "", true, "{\"app\":true}"))
            p.settle(3000.0)
            fun waits() = p.page.top?.document?.documentElement?.attribute("class")?.split(' ')?.contains("reftest-wait") == true
            // The tests are told when the first picture is there, and change the page then.
            if (waits()) { p.page.top!!.painting.frame(); p.eval("document.documentElement.dispatchEvent(new Event('TestRendered', {bubbles: true})), 0"); p.settle(6000.0) { !waits() } }
            val top = p.page.top ?: return Shot(IntArray(0), "no page")
            // Drawing asks for the pictures of backgrounds, which come after it.
            var frame = top.painting.frame()
            for (i in 0..3) { p.settle(500.0); val next = top.painting.frame(); if (next === frame) break; frame = next }
            val b = Raster().draw(frame, W.toDouble(), H.toDouble())
            val out = IntArray(W * H)
            for (y in 0 until H) for (x in 0 until W) out[y * W + x] = b.argbAt(x, y)
            return Shot(out, if (waits()) "still waits" else null)
        } catch (t: Throwable) {
            return Shot(IntArray(0), "the engine threw $t at ${t.stackTrace.firstOrNull { "kiteweb" in it.className }}")
        } finally { p.close() }
    }

    private fun rules(path: String, text: String): List<Rule> = LINK.findAll(text).mapNotNull { m ->
        val rel = REL.find(m.value)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.lowercase()?.trim() ?: return@mapNotNull null
        if (rel != "match" && rel != "mismatch") return@mapNotNull null
        val href = HREF.find(m.value)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() } ?: return@mapNotNull null
        Rule(java.net.URI("$HOST/$path").resolve(href.trim()).toString().removePrefix("$HOST/"), rel == "match")
    }.toList()
    private fun fuzzy(path: String, text: String): List<Fuzzy> = META.findAll(text).mapNotNull { m ->
        var v = CONTENT.find(m.value)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() } ?: return@mapNotNull null
        var ref: String? = null
        if (':' in v) { ref = java.net.URI("$HOST/$path").resolve(v.substringBeforeLast(':').trim()).toString().removePrefix("$HOST/"); v = v.substringAfterLast(':') }
        val p = v.split(';').map { it.substringAfter('=').trim() }
        fun range(s: String): IntRange = if ('-' in s) s.substringBefore('-').trim().toInt()..s.substringAfter('-').trim().toInt() else s.toInt().let { it..it }
        runCatching { Fuzzy(ref, range(p[0]), range(p[1])) }.getOrNull()
    }.toList()

    private fun run(path: String, shots: File?): Result {
        val text = File(root, path).readText(Charsets.ISO_8859_1)
        val rules = rules(path, text); val fuzzy = fuzzy(path, text)
        val own = shoot(path)
        if (own.pixels.isEmpty() || own.problem != null) return Result(path, false, own.problem ?: "")
        var note = ""
        var matched = rules.none { it.isMatch }
        for (r in rules) {
            val other = shoot(r.path)
            if (other.pixels.isEmpty()) { note = "reference: ${other.problem}"; continue }
            var count = 0; var most = 0
            for (i in own.pixels.indices) {
                val a = own.pixels[i]; val b = other.pixels[i]
                if (a == b) continue
                count++
                for (s in intArrayOf(24, 16, 8, 0)) most = maxOf(most, abs((a shr s and 255) - (b shr s and 255)))
            }
            val f = fuzzy.firstOrNull { it.ref == r.path } ?: fuzzy.firstOrNull { it.ref == null }
            val isSame = count == 0 || f != null && most <= f.depth.last && count <= f.pixels.last
            if (shots != null) save(own.pixels, other.pixels, File(shots, path.replace('/', '_') + ".png"))
            if (r.isMatch) { if (isSame) matched = true else note = "$count pixels differ, by $most at most" }
            else if (isSame) return Result(path, false, "looks like ${r.path.substringAfterLast('/')}")
        }
        return Result(path, matched, if (matched) "" else note)
    }
    private fun save(a: IntArray, b: IntArray, f: File) {
        val i = BufferedImage(W * 2 + 4, H, BufferedImage.TYPE_INT_RGB)
        i.setRGB(0, 0, W, H, a, 0, W); i.setRGB(W + 4, 0, W, H, b, 0, W)
        ImageIO.write(i, "png", f)
    }

    @Test
    fun looksLikeTheReference() {
        if (root == null) return
        val folders = (System.getenv("KITEWEB_REF_FOLDERS") ?: return).split(' ')
        val only = System.getenv("KITEWEB_WPT_ONLY")?.let { Regex(it) }
        val shots = System.getenv("KITEWEB_REF_SHOTS")?.let { File(it) }?.also { it.mkdirs() }
        val out = File(System.getenv("KITEWEB_WPT_OUT") ?: "../wpt/results").also { it.mkdirs() }
        for (folder in folders) {
            val files = File(root, folder).walkTopDown().filter { it.isFile && it.extension in listOf("html", "htm", "xhtml", "xht", "svg") }.map { it.relativeTo(root).path }.sorted().filter { path ->
                (only == null || only.containsMatchIn(path)) && listOf("/resources/", "/support/", "/crashtests/", "/tools/", "/reference/").none { it in path } &&
                    !Regex("-(manual|print|support)\\.|\\.(sub|https|tentative)\\.").containsMatchIn(path) && File(root, path).readText(Charsets.ISO_8859_1).let { t -> "match" in t && rules(path, t).isNotEmpty() }
            }.toList()
            val pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors()) { Thread(null, it, "ref", 64L shl 20) }
            val results = files.map { pool.submit(Callable { run(it, shots) }) }.map { it.get() }
            pool.shutdown()
            val text = StringBuilder("# $folder, reference tests: ${results.count { it.isGood }} of ${results.size} look the same as their reference.\n# Made by RefTest.\n")
            for (r in results) text.append(if (r.isGood) "ok   " else "FAIL ").append(r.name).append(if (r.isGood) "" else " [${r.note.take(300)}]").append('\n')
            File(out, folder.replace('/', '-') + ".ref.txt").writeText(text.toString())
            println(text.lineSequence().first())
        }
    }

    private companion object {
        const val HOST = "http://web-platform.test:8000"
        const val W = 800
        const val H = 600
        val LINK = Regex("<(?:\\w+:)?link\\b[^>]*>", RegexOption.IGNORE_CASE)
        val META = Regex("<(?:\\w+:)?meta\\b[^>]*name\\s*=\\s*[\"']?fuzzy[^>]*>", RegexOption.IGNORE_CASE)
        val REL = Regex("\\brel\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", RegexOption.IGNORE_CASE)
        val HREF = Regex("\\bhref\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", RegexOption.IGNORE_CASE)
        val CONTENT = Regex("\\bcontent\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))", RegexOption.IGNORE_CASE)
    }
}
