@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.*

/** An answer with its headers, for files that are not what their name says. */
class Reply(val body: Any, val headers: List<Pair<String, String>>, val status: Int = 200)

/** A small host for tests. Every message goes through bytes, and time goes on only when nothing else is due. */
class TestPage(
    val files: Map<String, Any> = emptyMap(), private val options: PageOptions = PageOptions(scriptMemory = 128 shl 20), private val answer: (String) -> String? = { null },
    private val owner: TestPage? = null, private val find: (String) -> Any? = { files[it] },
) : PageHost {
    private var time = 0.0
    /** The workers of the page. They take turns with it. */
    private val root: TestPage = owner?.root ?: this
    val workers = ArrayList<TestPage>()
    private val hub: WorkerHub<TestPage> = owner?.hub ?: WorkerHub(make = { from, open -> TestPage(files, PageOptions(scriptMemory = 64 shl 20, scriptTime = options.scriptTime, fonts = options.fonts), answer, from, find).also { root.workers.add(it); it.send(open) } },
        send = { to, m -> to.send(m) }, end = { root.workers.remove(it); databases.gone(it); it.close() })
    val databases: Databases<TestPage> by lazy { owner?.databases ?: Databases(64L shl 20) { to, m -> to.send(m) } }
    private val started = kotlin.time.TimeSource.Monotonic.markNow()
    private val pipe = BytePipe(this)
    val page = Page(pipe, { now() }, options)
    private fun now(): Double = if (owner == null) time + started.elapsedNow().inWholeMicroseconds / 1000.0 else root.now()
    val messages = ArrayList<FromPage>()
    val requests = ArrayList<FromPage.Request>()
    val log = ArrayList<String>()
    /** Answers a call of `window.kite`. */
    var onCall: ((FromPage.Call) -> ToPage)? = null
    private var wake: Double? = null
    private val inbox = ArrayDeque<ToPage>()

    override fun send(message: FromPage) {
        messages.add(message)
        when (message) {
            is FromPage.Database -> databases.take(this, message)
            is FromPage.Broadcast -> for (p in listOf(root) + root.workers) if (p !== this) p.send(ToPage.Broadcast(message.origin, message.name, message.text, message.bytes))
            is FromPage.Worker -> hub.take(this, message, "", "")
            is FromPage.Request -> {
                requests.add(message)
                val found = find(message.url.substringBefore('#')); val body = (found as? Reply)?.body ?: found
                if (body == null) { inbox.add(ToPage.ResponseStart(message.id, message.url, 404, "Not Found", emptyList(), "basic")); inbox.add(ToPage.ResponseEnd(message.id, null)) }
                else {
                    val type = typeOf(message.url)
                    inbox.add(ToPage.ResponseStart(message.id, message.url, (found as? Reply)?.status ?: 200, "OK", headers(found, type), "basic"))
                    val bytes = body as? ByteArray ?: (body as String).encodeToByteArray()
                    for (i in bytes.indices step 4096) inbox.add(ToPage.ResponseData(message.id, bytes.copyOfRange(i, minOf(bytes.size, i + 4096))))
                    inbox.add(ToPage.ResponseEnd(message.id, null))
                }
            }
            is FromPage.Call -> onCall?.let { inbox.add(it(message)) }
            is FromPage.Wake -> wake = message.time
            is FromPage.WantFrame -> frame = maxOf(lastFrame + 1000.0 / 60, if (lastFrame < 0) 0.0 else page.now())
            is FromPage.Console -> root.log.add(message.text)
            is FromPage.Uncaught -> root.log.add(message.message)
            else -> Unit
        }
    }

    override fun ask(question: Question): Answer {
        if (question !is Question.Fetch) return Answer.Text(answer(if (question is Question.Dialog) question.text else "cookie"))
        val found = find(question.url.substringBefore('#')); val body = (found as? Reply)?.body ?: found ?: return Answer.Response(question.url, 404, "Not Found", emptyList(), ByteArray(0), null)
        return Answer.Response(question.url, (found as? Reply)?.status ?: 200, "OK", headers(found, typeOf(question.url)), body as? ByteArray ?: (body as String).encodeToByteArray(), null)
    }
    private fun headers(found: Any?, type: String) = (found as? Reply)?.headers.orEmpty().let { h -> if (h.any { it.first.equals("content-type", true) }) h else h + ("Content-Type" to type) }
    private fun typeOf(url: String) = when (url.substringBefore('?').substringBefore('#').substringAfterLast('.')) { "js", "mjs" -> "text/javascript"; "css" -> "text/css"; "json" -> "application/json"; "xml" -> "text/xml"; "xhtml", "xht" -> "application/xhtml+xml"; "svg" -> "image/svg+xml"; "png" -> "image/png"; "gif" -> "image/gif"; "jpg" -> "image/jpeg"; "txt" -> "text/plain"; else -> "text/html" }

    /** When the next frame comes, if the page wants one. */
    private var frame: Double? = null
    private var lastFrame = -1000.0

    /** Runs until nothing is left, or until [limit] milliseconds of the page have passed. */
    fun settle(limit: Double = 5000.0, until: () -> Boolean = { false }) {
        val end = time + limit
        // A page whose every frame takes longer than its share of a second never comes to that end.
        val patience = started.elapsedNow().inWholeMilliseconds + maxOf(20_000.0, limit * 4)
        while (!until()) {
            if (started.elapsedNow().inWholeMilliseconds > patience) return
            var isBusy = false
            for (p in listOf(this) + workers.toList()) if (p === this || p in workers) if (p.turn(if (workers.isEmpty()) 1000.0 else 50.0)) isBusy = true
            if (isBusy || inbox.isNotEmpty() || workers.any { it.inbox.isNotEmpty() }) continue
            // Nothing is due, so the clock goes to what comes next: a frame, 60 in a second, or a timer.
            val all = listOf(this) + workers
            val w = all.mapNotNull { p -> val f = p.frame; val t = p.wake; (if (f == null) t else if (t == null) f else minOf(f, t))?.minus(p.page.now()) }.minOrNull() ?: return
            if (w > 0) time += w
            if (time > end) return
        }
    }
    /** Gives the page its messages and some time. True when it has more to do. */
    private fun turn(budget: Double): Boolean {
        wake?.let { if (it <= page.now()) wake = null }
        while (inbox.isNotEmpty()) page.receive(pipe.pass(inbox.removeFirst()))
        frame?.let { if (it <= page.now()) { frame = null; lastFrame = page.now(); page.receive(pipe.pass(ToPage.Frame(lastFrame))) } }
        return page.run(budget) || inbox.isNotEmpty()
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

    fun close() { for (w in workers.toList()) w.page.close(); page.close() }
}

fun onPage(html: String, files: Map<String, Any> = emptyMap(), url: String = "https://test.example/", options: PageOptions = PageOptions(scriptMemory = 128 shl 20), answer: (String) -> String? = { null }, test: TestPage.() -> Unit) {
    val p = TestPage(files, options, answer)
    try { p.open(html, url); p.test(); p.page.scriptFailure?.let { throw it } } catch (e: Throwable) { p.page.scriptFailure?.printStackTrace(); throw e } finally { p.close() }
}
