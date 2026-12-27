@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.host

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.engine.EnginePages
import io.github.yuroyami.kiteweb.protocol.*
import io.github.yuroyami.kiteweb.testkit.SystemFonts
import io.github.yuroyami.kiteweb.protocol.ToPage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

private object Scripts : KiteWebScripts

/** A network of a few servers. */
private class Servers(val answer: (LoadRequest) -> Reply?) : KiteWebLoader {
    class Reply(val status: Int, val body: String, vararg val headers: Pair<String, String>)
    val seen = CopyOnWriteArrayList<LoadRequest>()
    fun of(part: String) = seen.filter { part in it.url }
    override suspend fun <T> load(request: LoadRequest, take: suspend (LoadResponse) -> T): T {
        seen.add(request)
        val r = answer(request) ?: throw LoadException("Nothing is at ${request.url}.", LoadException.Reason.REFUSED)
        return take(object : LoadResponse {
            override val status = r.status; override val headers = r.headers.toList(); var isRead = false
            override suspend fun read(): ByteArray? = if (isRead) null else { isRead = true; r.body.encodeToByteArray() }
        })
    }
}
private fun html(body: String, vararg h: Pair<String, String>) = Servers.Reply(200, body, "Content-Type" to "text/html", *h)
private fun LoadRequest.header(n: String) = headers.firstOrNull { it.first.equals(n, true) }?.second

class PageTest {
    private fun engine(loader: KiteWebLoader?, foreign: Foreign = Foreign.Full, storage: KiteWebStorage = KiteWebStorage.inMemory(), more: KiteWebConfig.() -> Unit = {}): KiteWebEngine =
        KiteWebEngine(storage, KiteWebConfig(foreign).apply { maker = EnginePages(SystemFonts); scripts(Scripts); loader?.let { loader(it) }; log { println(it) }; more() })
    private fun test(run: suspend CoroutineScope.() -> Unit): Unit = runBlocking { withTimeout(40_000) { run() } }

    @Test fun pageOfTheApp() = test {
        val e = engine(null) { app("shop", "/index.html") { p -> when (p) { "/index.html" -> "<title>Shop</title><script src=/a.js></script><body>".encodeToByteArray(); "/a.js" -> "window.x = 41 + 1".encodeToByteArray(); else -> null } } }
        val p = e.newPage()
        p.on("app://shop").expose<String, Int>("length") { it.length }
        p.load("app://shop/cart/7"); p.awaitLoaded()
        assertEquals("Shop", p.state.first { it.title.isNotEmpty() }.title)
        assertFalse(p.state.value.isForeign)
        assertEquals(42, p.on("app://shop").evaluate<Int>("x"))
        assertEquals(5, p.on("app://shop").evaluate<Int>("kite.length('hello')"))
        assertFailsWith<IllegalArgumentException> { p.on("https://other.example") }
        assertFailsWith<IllegalArgumentException> { p.load("javascript:alert(1)") }
        e.close()
    }

    /** A worker has a thread of its own, so the page goes on while the worker counts. */
    @Test fun workersRunBeside() = test {
        val e = engine(null) { app("shop", "/index.html") { p -> when (p) { "/index.html" -> "<title>Shop</title>".encodeToByteArray(); "/lib.js" -> "function until(t) { const s = Date.now(); while (Date.now() - s < t); return t }".encodeToByteArray()
            "/w.js" -> "importScripts('/lib.js'); onmessage = async e => { postMessage('begun'); const n = until(e.data); const t = await (await fetch('/lib.js')).text(); postMessage([n, t.length > 9]); close() }".encodeToByteArray(); else -> null } } }
        val p = e.newPage(); p.load("app://shop/"); p.awaitLoaded(); val r = p.on("app://shop")
        r.evaluate<Int>("window.w = new Worker('/w.js'); window.got = []; window.first = new Promise(d => w.onmessage = e => { got.push(e.data); d(1); if (got.length > 1) end() }); window.all = new Promise(d => window.end = d); w.postMessage(1500); 0")
        r.evaluate<Int>("first")
        val start = System.nanoTime()
        for (i in 1..20) assertEquals(i, r.evaluate<Int>("$i"))
        assertTrue(System.nanoTime() - start < 1_000_000_000, "the page waited for its worker")
        assertEquals("[\"begun\",[1500,true]]", r.evaluateJson("all.then(() => got)"))
        // Another page of the origin hears the channel.
        val q = e.newPage(); q.load("app://shop/"); q.awaitLoaded()
        q.on("app://shop").evaluate<Int>("window.heard = new Promise(d => new BroadcastChannel('n').onmessage = e => d(e.data)); 0")
        r.evaluate<Int>("new BroadcastChannel('n').postMessage({ a: [1, 2] }); 0")
        assertEquals("{\"a\":[1,2]}", q.on("app://shop").evaluateJson("heard"))
        e.close()
    }

    /** What the app gives belongs to an address. A redirect to a stranger leaves nothing of it. */
    /** A policy of the page counts in the page half, and in the host half after a redirect. */
    @Test fun contentPolicies() = test {
        val net = Servers { r -> when (r.url) {
            "https://own.example/" -> Servers.Reply(200, "<!doctype html><script nonce=n>window.said = []; document.addEventListener('securitypolicyviolation', e => said.push([e.effectiveDirective, e.blockedURI])); window.t = {}; try { eval('t.eval = 1') } catch (e) { t.eval = e.name }</script>" +
                "<script>t.inline = 1</script><script nonce=n src=/good.js integrity='sha256-3RqKc7gVPttA8jbKToTpMoawkG4r5IKlVwfZ1wiZxa8='></script><script nonce=n src=/bad.js integrity='sha256-3RqKc7gVPttA8jbKToTpMoawkG4r5IKlVwfZ1wiZxa8='></script><button onclick='t.button = 1'></button>",
                "Content-Type" to "text/html", "Content-Security-Policy" to "script-src 'nonce-n'; connect-src 'self'; report-uri /report")
            "https://own.example/good.js" -> Servers.Reply(200, "t.good = 1", "Content-Type" to "text/javascript")
            "https://own.example/bad.js" -> Servers.Reply(200, "t.bad = 1", "Content-Type" to "text/javascript")
            "https://own.example/away" -> Servers.Reply(302, "", "Location" to "https://other.example/")
            "https://own.example/report" -> Servers.Reply(204, "")
            else -> null
        } }
        val e = engine(net) { site("https://own.example", scripts = true) }
        val p = e.newPage(); val r = p.on("https://own.example")
        p.load("https://own.example/"); p.awaitLoaded()
        assertEquals("""{"eval":"EvalError","good":1}""", r.evaluateJson("(document.querySelector('button').click(), t)"))
        assertEquals("\"TypeError\"", r.evaluateJson("fetch('/away').catch(e => e.name)"))
        assertEquals("\"TypeError\"", r.evaluateJson("fetch('https://third.example/').catch(e => e.name)"))
        assertTrue(net.seen.none { "other.example" in it.url || "third.example" in it.url })
        assertEquals("""[["script-src","eval"],["script-src-elem","inline"],["script-src-attr","inline"],["connect-src","https://own.example/away"],["connect-src","https://third.example/"]]""", r.evaluateJson("new Promise(d => setTimeout(() => d(said), 50))"))
        assertTrue(net.seen.any { it.url.endsWith("/report") && "blocked-uri" in it.body!!.decodeToString() })
        e.close()
    }

    /** A frame of another origin is a page of its own, which can only send messages. */
    @Test fun framesOfOthers() = test {
        val net = Servers { r -> when {
            r.url == "https://own.example/" -> html("<title>own</title><iframe id=f name=inner src=https://other.example/a></iframe><iframe id=g src=/moves></iframe><iframe id=h src=https://deny.example/></iframe><script>window.got = []; onmessage = e => { got.push(e.data); if (got.length == 2) all() }; window.done = new Promise(d => window.all = d); window.over = new Promise(d => onload = d)</script>")
            r.url == "https://own.example/moves" -> Servers.Reply(302, "", "Location" to "https://other.example/b")
            r.url == "https://deny.example/" -> Servers.Reply(200, "<script>parent.postMessage('denied stands', '*')</script>", "Content-Type" to "text/html", "X-Frame-Options" to "DENY")
            r.url.startsWith("https://other.example/deep") -> html("<script>top.postMessage(['deep', top === parent, parent === self], '*')</script>")
            r.url.startsWith("https://other.example/") -> Servers.Reply(200, "<script>let r; try { r = parent.document.title } catch (e) { r = e.name }; document.cookie = 'plain=1'; document.cookie = 'open=1; Secure; SameSite=None'; localStorage.x = 1; parent.postMessage([location.pathname, r, document.cookie, typeof kite, top === parent, name, document.referrer], 'https://own.example')</script>", "Content-Type" to "text/html", "Set-Cookie" to "id=1; Secure; SameSite=None")
            else -> null
        } }
        val e = engine(net) { site("https://own.example", scripts = true) }
        val p = e.newPage(); val r = p.on("https://own.example"); r.expose<Int, Int>("gift") { it }
        val told = async { p.refusals.first() }; yield()
        p.load("https://own.example/"); p.awaitLoaded()
        r.evaluateJson("done.then(() => 0)")
        assertEquals("""[["/a","SecurityError","id=1; open=1","undefined",true,"inner","https://own.example/"],["/b","SecurityError","id=1; open=1","undefined",true,"","https://own.example/"]]""", r.evaluateJson("got.sort()"))
        assertTrue("deny.example" in told.await().reason)
        assertEquals("""[null,"SecurityError",3]""", r.evaluateJson("(() => { let n; try { f.contentWindow.document } catch (e) { n = e.name } return [f.contentDocument, n, length] })()"))
        // The data of the frame belongs to this site around it.
        assertEquals("https://own.example", net.of("other.example").first().header("Referer")?.trimEnd('/'))
        assertEquals(3, p.frames.value.size)
        r.evaluateJson("f.remove()"); p.frames.first { it.size == 2 }
        p.load("https://own.example/moves"); p.frames.first { it.isEmpty() }
        e.close()
    }

    /** A sign-in at another site, in a window that answers the page and then closes itself. */
    @Test fun signInWindow() = test {
        val net = Servers { r -> when (r.url) {
            "https://login.example/" -> html("<title>login</title><script>addEventListener('message', e => { e.source.postMessage({ token: e.data + 1, from: e.origin, name }, e.origin); }); opener.postMessage('ready', 'app://shop'); opener.postMessage('lost', 'https://other.example')</script>")
            "https://shy.example/" -> Servers.Reply(200, "<title>-</title><script>document.title = String(opener)</script>", "Content-Type" to "text/html", "Cross-Origin-Opener-Policy" to "same-origin")
            else -> html("<title>other</title>")
        } }
        val e = engine(net) { app("shop", "/index.html") { "<body onclick='run()'>shop".encodeToByteArray() }; site("https://login.example", scripts = true); site("https://shy.example", scripts = true) }
        val p = e.newPage(); val r = p.on("app://shop")
        val shown = launch { p.windows.collect { } }; yield()
        p.load("app://shop/"); p.awaitLoaded()
        suspend fun tap() { for (k in listOf("down", "up")) p.send(ToPage.Pointer(k, 1, "mouse", 15f, 15f, 0, if (k == "down") 1 else 0, 0.5f, 0, 1)); r.evaluate<Int>("0") }
        // Without a tap there is no window.
        assertEquals("null", r.evaluateJson("open('https://login.example/')")); assertEquals(0, p.windows.value.size)
        r.evaluate<Int>("window.got = []; window.run = () => { window.w = open('https://login.example/', 'login'); }; onmessage = e => { got.push(e.data); if (e.data === 'ready') w.postMessage(41, 'https://login.example'); else done(got) }; window.all = new Promise(d => window.done = d); 0")
        tap()
        assertEquals("""["ready",{"token":42,"from":"app://shop","name":"login"}]""", r.evaluateJson("all"))
        val w = p.windows.value.single(); assertTrue(w.state.value.url.startsWith("https://login.example/"))
        assertEquals("""[false,"SecurityError",null]""", r.evaluateJson("(() => { let n; try { w.document } catch (e) { n = e.name } return [w.closed, n, open('https://login.example/', 'x', 'noopener')] })()"))
        runCatching { w.on("https://login.example").evaluateJson("close()") }; p.windows.first { l -> w !in l }
        assertEquals("true", r.evaluateJson("new Promise(d => { const i = setInterval(() => { if (w.closed) { clearInterval(i); d(true) } }, 5) })"))
        // A page can refuse to know who opened it.
        for (x in p.windows.value) x.close(); p.windows.first { it.isEmpty() }
        r.evaluate<Int>("window.run = () => { window.w = open('https://shy.example/') }; 0"); tap()
        assertEquals("null", p.windows.first { it.size == 1 }.single().state.first { it.title == "null" }.title)
        assertEquals("true", r.evaluateJson("w.closed"))
        shown.cancel(); e.close()
    }

    @Test fun giftsStayAtHome() = test {
        val net = Servers { r -> when { r.url == "https://own.example/out" -> Servers.Reply(302, "", "Location" to "https://evil.example/"); r.url.startsWith("https://own.example/") -> html("own"); r.url == "https://evil.example/" -> html("<title>evil</title><script>document.title = typeof kite + ' ' + Object.keys(window).includes('kite')</script>"); else -> null } }
        val e = engine(net) { site("https://own.example", scripts = true) }
        val p = e.newPage(); var calls = 0
        p.on("https://own.example").expose<Int, Int>("secret") { calls++; it }
        p.load("https://own.example/"); p.awaitLoaded()
        assertEquals("function", p.on("https://own.example").evaluate<String>("typeof kite.secret"))
        p.load("https://own.example/out"); p.state.first { it.url == "https://evil.example/" }; p.awaitLoaded()
        assertTrue(p.state.value.isForeign)
        assertEquals("undefined false", p.state.first { it.title.startsWith("undef") }.title)
        assertFailsWith<KiteWebScriptException> { p.on("https://own.example").evaluate<String>("document.title") }
        assertEquals(0, calls)
        e.close()
    }

    /** One tracker in the frames and pictures of two sites gets two different cookies. */
    @Test fun trackersAreDivided() = test {
        var n = 0
        val net = Servers { r -> when { "tracker" in r.url -> Servers.Reply(200, "x", "Content-Type" to "image/png", "Set-Cookie" to "id=${++n}; Secure; SameSite=None; Max-Age=9999", "Cache-Control" to "no-store"); else -> html("<img src=https://tracker.example/p.png>", "Set-Cookie" to "own=1") } }
        val e = engine(net)
        for (u in listOf("https://a.example/", "https://b.example/", "https://a.example/2")) e.open(u).close()
        assertEquals(listOf(null, null, "id=1"), net.of("tracker").map { it.header("Cookie") })
        assertEquals(listOf(null, null, "own=1"), net.seen.filter { "tracker" !in it.url }.map { it.header("Cookie") })
        assertEquals(setOf("https://a.example", "https://b.example"), e.sites().map { it.site }.toSet())
        e.clear("https://a.example"); assertEquals(1, e.sites().size)
        e.close()
    }

    @Test fun privateAddressesAreClosed() = test {
        val net = Servers { r -> if ("evil" in r.url) html("<script>Promise.all(['https://192.168.0.1/', 'http://localhost:8080/', 'https://[::ffff:10.0.0.1]/'].map(u => fetch(u, {mode: 'no-cors'}).then(() => 'open', () => 'closed'))).then(r => document.title = r.join())</script>") else html("secret") }
        val e = engine(net); val p = e.newPage()
        val told = async { p.refusals.take(3).toList() }; yield()
        p.load("https://evil.example/")
        assertEquals("closed,closed,closed", p.state.first { it.title.isNotEmpty() }.title)
        assertEquals(3, told.await().size)
        assertEquals(1, net.seen.size)
        e.close()
    }

    @Test fun answersOfOthersNeedTheirWord() = test {
        val net = Servers { r -> when {
            "page" in r.url -> html("""<script>(async () => { const o = [];
                for (const [u, i] of [['open', {}], ['closed', {}], ['open', {headers: {'x-a': '1'}}], ['strict', {method: 'PUT', headers: {'x-a': '1'}}], ['strict', {method: 'DELETE'}], ['open', {credentials: 'include'}]])
                    o.push(await fetch('https://api.example/' + u, i).then(r => r.text(), () => 'no'));
                document.title = o.join() })()</script>""")
            r.method == "OPTIONS" -> if ("strict" in r.url) Servers.Reply(204, "", "Access-Control-Allow-Origin" to "https://page.example", "Access-Control-Allow-Methods" to "PUT", "Access-Control-Allow-Headers" to "X-A") else Servers.Reply(204, "")
            "open" in r.url -> Servers.Reply(200, "yes", "Access-Control-Allow-Origin" to "*")
            "strict" in r.url -> Servers.Reply(200, "put", "Access-Control-Allow-Origin" to "https://page.example")
            else -> Servers.Reply(200, "secret")
        } }
        val e = engine(net); val p = e.newPage(); p.load("https://page.example/")
        assertEquals("yes,no,no,put,no,no", p.state.first { it.title.isNotEmpty() }.title)
        assertEquals("https://page.example", net.of("api").first().header("Origin"))
        assertEquals("cross-site", net.of("api").first().header("Sec-Fetch-Site"))
        assertTrue("KiteWeb/" in net.seen[0].header("User-Agent")!!)
        e.close()
    }

    /** A canvas with a picture of another site cannot be read, also when the picture came over a redirect. */
    @Test fun picturesOfOthersCloseACanvas() = test {
        val svg = "<svg xmlns='http://www.w3.org/2000/svg' width='4' height='4'><rect width='4' height='4' fill='red'/></svg>"
        val net = Servers { r -> when {
            "page" in r.url && "pic" !in r.url -> html("""<script>(async () => { const o = [];
                for (const [u, c] of [['/pic', null], ['https://other.example/pic', null], ['/picout', null], ['https://other.example/pic', 'anonymous'], ['https://open.example/pic', 'anonymous']]) {
                    const i = new Image(); if (c) i.crossOrigin = c; i.src = u;
                    try { await i.decode(); const x = document.createElement('canvas').getContext('2d'); x.drawImage(i, 0, 0); o.push([...x.getImageData(1, 1, 1, 1).data].join('.')); } catch (e) { o.push(e.name); }
                } document.title = o.join() })()</script>""")
            r.url.endsWith("/picout") -> Servers.Reply(302, "", "Location" to "https://other.example/pic")
            "open.example" in r.url -> Servers.Reply(200, svg, "Content-Type" to "image/svg+xml", "Access-Control-Allow-Origin" to "*")
            else -> Servers.Reply(200, svg, "Content-Type" to "image/svg+xml")
        } }
        val e = engine(net); val p = e.newPage(); p.load("https://page.example/")
        assertEquals("255.0.0.255,SecurityError,SecurityError,EncodingError,255.0.0.255", p.state.first { it.title.isNotEmpty() }.title)
        e.close()
    }

    @Test fun historyGoesBackAndForward() = test {
        val net = Servers { r -> html("<title>${r.url.substringAfterLast('/')}</title><script>if (location.pathname == '/2') { history.pushState(1, '', '/2b'); document.title = '2b'; onpopstate = () => document.title = 'popped' + location.pathname }</script>") }
        val e = engine(net); val p = e.newPage()
        p.load("https://s.example/1"); p.awaitLoaded(); assertFalse(p.state.value.canGoBack)
        p.load("https://s.example/2"); p.awaitLoaded(); p.state.first { it.url.endsWith("/2b") && it.title == "2b" }
        // The entry that the script made without a tap is passed over.
        assertTrue(p.back()); p.state.first { it.url.endsWith("/1") && !it.isLoading }
        assertTrue(p.state.value.canGoForward)
        p.forward(); p.state.first { it.url.endsWith("/2b") }
        e.close()
    }

    @Test fun foreignPagesCanBeOff() = test {
        val net = Servers { html("x") }
        val e = engine(net, Foreign.Off); val p = e.newPage(); p.load("https://s.example/")
        assertFailsWith<LoadException> { p.awaitLoaded() }; assertEquals(0, net.seen.size); e.close()
        val e2 = engine(Servers { html("<title>a</title><script>document.title = 'b'</script>") }, Foreign.NoScripts)
        val q = e2.open("https://s.example/"); assertEquals("a", q.state.first { it.title.isNotEmpty() }.title); assertFalse(q.state.value.runsScripts); e2.close()
    }

    @Test fun pagesWithoutEncryptionNeedAYes() = test {
        val net = Servers { r -> if (r.url.startsWith("https")) null else html("<title>old</title>") }
        val e = engine(net); val p = e.newPage(); p.load("http://old.example/")
        val q = p.questions.first { it.isNotEmpty() }[0]; assertIs<KiteWebQuestion.NoEncryption>(q); q.accept()
        assertEquals("old", p.state.first { it.title.isNotEmpty() }.title); assertFalse(p.state.value.isEncrypted)
        e.close()
    }

    @Test fun dialogsWaitForThePerson() = test {
        val e = engine(Servers { html("<script>document.title = confirm('Sure?') + ' ' + prompt('Name?', 'x')</script>") }); val p = e.newPage(); p.load("https://s.example/")
        (p.questions.first { it.isNotEmpty() }[0] as KiteWebQuestion.Dialog).also { assertEquals("Sure?", it.text); assertEquals("s.example", it.host) }.accept()
        (p.questions.first { l -> l.any { (it as KiteWebQuestion.Dialog).kind == KiteWebQuestion.Dialog.Kind.Prompt } }[0] as KiteWebQuestion.Dialog).accept("Ann")
        assertEquals("true Ann", p.state.first { it.title.isNotEmpty() }.title)
        e.close()
    }

    @Test fun filesAreAsked() = test {
        val e = engine(Servers { Servers.Reply(200, "hello", "Content-Type" to "application/zip", "Content-Disposition" to "attachment; filename=\"../../a b.zip\"") }); val p = e.newPage(); p.load("https://s.example/x")
        val d = p.questions.first { it.isNotEmpty() }[0] as KiteWebQuestion.Download; assertEquals("a b.zip", d.name)
        val got = CompletableDeferred<String>()
        d.accept { read -> var t = ""; while (true) t += (read() ?: break).decodeToString(); got.complete(t) }
        assertEquals("hello", got.await()); e.close()
    }

    @Test fun storageComesBackAfterARestart() = test {
        val dir = Files.createTempDirectory("kiteweb").toString()
        val net = Servers { html("<script>localStorage.n = (+localStorage.n || 0) + 1; document.cookie = 'c=' + localStorage.n + '; max-age=1000'; document.title = localStorage.n + document.cookie</script>") }
        repeat(2) { i ->
            val e = engine(net, storage = KiteWebStorage.onDisk(dir)); val p = e.open("https://s.example/")
            assertEquals("${i + 1}c=${i + 1}", p.state.first { it.title.isNotEmpty() }.title); p.close(); e.close(); e.job.join()
        }
        assertEquals("c=1", net.seen[1].header("Cookie"))
        val e = engine(net, storage = KiteWebStorage.onDisk(dir)).privateSession(); assertEquals("1c=1", e.open("https://s.example/").state.first { it.title.isNotEmpty() }.title); e.close()
    }

    @Test fun databasesComeBackAfterARestart() = test {
        val dir = Files.createTempDirectory("kiteweb").toString()
        val net = Servers { html("""<script>
            const r = indexedDB.open('d', 1);
            r.onupgradeneeded = () => r.result.createObjectStore('s', { autoIncrement: true }).createIndex('n', 'name', { unique: true });
            r.onsuccess = () => { const t = r.result.transaction('s', 'readwrite'), s = t.objectStore('s'); s.add({ name: 'v' + Math.random(), bytes: new Uint8Array([1, 2, 3]) });
                s.getAll().onsuccess = e => t.oncomplete = () => { document.title = e.target.result.map(x => x.bytes.join('')).join() } };
            </script>""") }
        for (want in listOf("123", "123,123", "123,123,123")) {
            val e = engine(net, storage = KiteWebStorage.onDisk(dir)); val p = e.open("https://s.example/")
            assertEquals(want, p.state.first { it.title.isNotEmpty() }.title)
            assertTrue(e.sites().single().bytes > 100); p.close(); e.close(); e.job.join()
        }
        val e = engine(net, storage = KiteWebStorage.onDisk(dir)); e.clear("https://s.example/"); assertEquals("123", e.open("https://s.example/").state.first { it.title.isNotEmpty() }.title); e.close()
    }

    @Test fun databasesAreSharedByThePagesOfAnOrigin() = test {
        val e = engine(null) { app("shop", "/index.html") { "<title>Shop</title>".encodeToByteArray() } }
        val p = e.newPage(); p.load("app://shop/"); p.awaitLoaded(); val q = e.newPage(); q.load("app://shop/"); q.awaitLoaded(); val r = p.on("app://shop"); val s = q.on("app://shop")
        assertEquals("1", r.evaluateJson("new Promise(d => { const o = indexedDB.open('d', 1); o.onsuccess = () => { window.db = o.result; db.onversionchange = () => db.close(); d(db.version) } })"))
        assertEquals("2", s.evaluateJson("new Promise(d => { const o = indexedDB.open('d', 2); o.onsuccess = () => d(o.result.version) })"))
        e.close()
    }

    @Test fun slowScriptsCanBeStopped() = test {
        val e = engine(Servers { html("<title>s</title><script>while (true);</script>") }); val p = e.newPage(); p.load("https://s.example/")
        (p.questions.first { it.isNotEmpty() }[0] as KiteWebQuestion.TooSlow).stopScripts()
        assertFalse(p.state.first { !it.runsScripts && it.url.startsWith("https") }.runsScripts)
        e.close()
    }

    @Test fun answersAreKept() = test {
        val net = Servers { r -> if ("a.js" in r.url) (if (r.header("If-None-Match") == "\"1\"") Servers.Reply(304, "") else Servers.Reply(200, "document.title += 'x'", "Content-Type" to "text/javascript", "ETag" to "\"1\"")) else if ("b.js" in r.url) Servers.Reply(200, "document.title += 'y'", "Cache-Control" to "max-age=100") else html("<script src=a.js></script><script src=b.js></script>") }
        val e = engine(net); repeat(2) { assertEquals("xy", e.open("https://s.example/").state.first { it.title.length == 2 }.title) }
        assertEquals(2, net.of("a.js").size); assertEquals(1, net.of("b.js").size); e.close()
    }

    @Test fun redirectsAndHeaders() = test {
        val net = Servers { r -> when { r.url.endsWith("/go") -> Servers.Reply(301, "", "Location" to "/end#x"); r.url.endsWith("loop") -> Servers.Reply(302, "", "Location" to "loop"); else -> html("<title>${r.method}</title>") } }
        val e = engine(net); assertEquals("https://s.example/end#x", e.open("https://s.example/go").state.value.url)
        assertFailsWith<LoadException> { e.open("https://s.example/loop") }
        assertEquals("none", net.seen[0].header("Sec-Fetch-Site")); assertEquals("document", net.seen[0].header("Sec-Fetch-Dest")); e.close()
    }
}
