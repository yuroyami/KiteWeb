@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.*

/** A small host for tests. Every message goes through bytes, and time goes on only when nothing else is due. */
class TestPage(
    val files: Map<String, Any> = emptyMap(), options: PageOptions = PageOptions(scriptMemory = 128 shl 20), private val answer: (String) -> String? = { null },
    private val find: (String) -> Any? = { files[it] },
) : PageHost {
    private var time = 0.0
    private val started = kotlin.time.TimeSource.Monotonic.markNow()
    private val pipe = BytePipe(this)
    val page = Page(pipe, { time + started.elapsedNow().inWholeMicroseconds / 1000.0 }, options)
    val messages = ArrayList<FromPage>()
    val requests = ArrayList<FromPage.Request>()
    val log = ArrayList<String>()
    private var wake: Double? = null
    private val inbox = ArrayDeque<ToPage>()

    override fun send(message: FromPage) {
        messages.add(message)
        when (message) {
            is FromPage.Request -> {
                requests.add(message)
                val body = find(message.url.substringBefore('#'))
                if (body == null) { inbox.add(ToPage.ResponseStart(message.id, message.url, 404, "Not Found", emptyList(), "basic")); inbox.add(ToPage.ResponseEnd(message.id, null)) }
                else {
                    val type = when (message.url.substringBefore('?').substringAfterLast('.')) { "js", "mjs" -> "text/javascript"; "css" -> "text/css"; "json" -> "application/json"; "xml" -> "text/xml"; "xhtml", "xht" -> "application/xhtml+xml"; "svg" -> "image/svg+xml"; "png" -> "image/png"; "gif" -> "image/gif"; "jpg" -> "image/jpeg"; "txt" -> "text/plain"; else -> "text/html" }
                    inbox.add(ToPage.ResponseStart(message.id, message.url, 200, "OK", listOf("Content-Type" to type), "basic"))
                    val bytes = body as? ByteArray ?: (body as String).encodeToByteArray()
                    for (i in bytes.indices step 4096) inbox.add(ToPage.ResponseData(message.id, bytes.copyOfRange(i, minOf(bytes.size, i + 4096))))
                    inbox.add(ToPage.ResponseEnd(message.id, null))
                }
            }
            is FromPage.Wake -> wake = message.time
            is FromPage.WantFrame -> frame = maxOf(lastFrame + 1000.0 / 60, if (lastFrame < 0) 0.0 else page.now())
            is FromPage.Console -> log.add(message.text)
            is FromPage.Uncaught -> log.add(message.message)
            else -> Unit
        }
    }

    override fun ask(question: Question): Answer = Answer.Text(answer(if (question is Question.Dialog) question.text else "cookie"))

    /** When the next frame comes, if the page wants one. */
    private var frame: Double? = null
    private var lastFrame = -1000.0

    /** Runs until nothing is left, or until [limit] milliseconds of the page have passed. */
    fun settle(limit: Double = 5000.0, until: () -> Boolean = { false }) {
        val end = time + limit
        // A page whose every frame takes longer than its share of a second never comes to that end.
        val patience = started.elapsedNow().inWholeMilliseconds + maxOf(20_000.0, limit * 4)
        while (!until()) {
            while (inbox.isNotEmpty()) page.receive(pipe.pass(inbox.removeFirst()))
            frame?.let { if (it <= page.now()) { frame = null; lastFrame = page.now(); page.receive(pipe.pass(ToPage.Frame(lastFrame))) } }
            if (started.elapsedNow().inWholeMilliseconds > patience) return
            if (page.run(1000.0) || inbox.isNotEmpty()) continue
            // Nothing is due, so the clock goes to what comes next: a frame, 60 in a second, or a timer.
            val f = frame; val t = wake
            val w = if (f == null) t ?: return else if (t == null) f else minOf(f, t)
            if (w == t) wake = null
            val now = page.now()
            if (w > now) time += w - now
            if (time > end) return
        }
    }

    fun send(message: ToPage) { inbox.add(message) }

    fun open(html: String, url: String = "https://test.example/", limit: Double = 5000.0): TestPage {
        send(ToPage.Open(url, html, "", "", true, "{\"app\":true}"))
        settle(limit)
        return this
    }

    private var evaluations = 0

    /** Runs [code] and gives its result as JSON, or the error. */
    fun eval(code: String): String? {
        val id = ++evaluations
        send(ToPage.Evaluate(id, code, ""))
        settle()
        val m = messages.lastOrNull { it is FromPage.Evaluated && it.id == id } as? FromPage.Evaluated ?: return "no answer: ${page.scriptsEnded} $log"
        return m.error ?: m.json
    }

    fun close() = page.close()
}

fun onPage(html: String, files: Map<String, Any> = emptyMap(), url: String = "https://test.example/", options: PageOptions = PageOptions(scriptMemory = 128 shl 20), answer: (String) -> String? = { null }, test: TestPage.() -> Unit) {
    val p = TestPage(files, options, answer)
    try { p.open(html, url); p.test(); p.page.scriptFailure?.let { throw it } } catch (e: Throwable) { p.page.scriptFailure?.printStackTrace(); throw e } finally { p.close() }
}
