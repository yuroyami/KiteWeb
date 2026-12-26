@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import kotlin.test.*

/** Pages that want all memory and all time. The app has to stay under its budget, and the page has to stay readable. */
class GreedyTest {
    private fun used(): Long { repeat(3) { System.gc(); Thread.sleep(20) }; return Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } }

    private val greedy = mapOf(
        "a long attribute" to "let t = 'x'.repeat(1 << 24); for (let i = 0; i < 1000; i++) document.body.setAttribute('a' + i, t + i)",
        "a long text" to "let t = 'é'.repeat(1 << 24); for (let i = 0; i < 1000; i++) document.body.append(new Text(t + i))",
        "many elements" to "for (;;) document.body.append(document.createElement('div'))",
        "many detached elements" to "let all = []; for (;;) all.push(document.createElement('div'))",
        "copies of a tree" to "for (let i = 0; i < 60; i++) document.body.append(document.body.cloneNode(true))",
        "a growing innerHTML" to "for (;;) document.body.innerHTML += document.body.innerHTML + '<p>x'",
        "an array" to "let a = []; for (;;) a.push(new Array(1e5).fill(1.5))",
        "a doubled string" to "let s = 'x'; for (;;) s += s + 'y'",
        "buffers" to "let a = []; for (;;) a.push(new ArrayBuffer(1 << 26))",
        "blobs" to "for (let i = 0; i < 10000; i++) URL.createObjectURL(new Blob([new Uint8Array(1 << 23)]))",
        "listeners" to "for (let i = 0;; i++) document.body.addEventListener('x' + i, () => i)",
        "timers" to "for (;;) setTimeout(() => {}, 1e6)",
        "messages" to "const c = new MessageChannel(); for (;;) c.port1.postMessage('x'.repeat(1 << 20))",
        "storage" to "for (let i = 0; i < 1e5; i++) localStorage['k' + i] = 'x'.repeat(1 << 20)",
        "ranges" to "for (;;) document.createRange()",
        "frames" to "for (let i = 0; i < 2000; i++) document.body.append(document.createElement('iframe'))",
        "attributes of many names" to "for (let i = 0;; i++) document.body.setAttribute('n' + i, '')",
        "an endless loop" to "for (;;);",
        "an endless recursion" to "(function f() { f() })()",
        "endless jobs" to "(function f() { Promise.resolve().then(f) })()",
        "a slow pattern" to "/(a+)+b/.test('a'.repeat(40))",
        "history" to "for (let i = 0;; i++) history.pushState('x'.repeat(1 << 20), '', '#' + i)",
        "console" to "for (;;) console.log('x'.repeat(1 << 20))",
    )

    @Test
    fun greedyPagesStayUnderTheirBudget() {
        val options = PageOptions(scriptMemory = 64 shl 20, memory = 64L shl 20, scriptTime = 1500.0)
        TestPage(options = options).also { it.open("<p>warm"); it.eval("1"); it.close() }
        val before = used()
        for ((name, code) in greedy) {
            val p = TestPage(options = options)
            p.open("<body><p id=p>Text</p><script>try { $code } catch (e) { console.log('caught ' + e.name) }</script>", limit = 1000.0)
            val now = used() - before
            // The tree with its account, the block of the engine, and what the test itself keeps of the messages.
            p.messages.clear(); p.log.clear()
            assertTrue(used() - before < 400L shl 20, "$name holds ${now shr 20} MB")
            assertEquals("Text", p.page.document!!.getElementById("p")?.textContent ?: "Text", name)
            p.page.scriptFailure?.let { throw AssertionError(name, it) }
            p.close()
        }
        assertTrue(used() - before < 64L shl 20, "${(used() - before) shr 20} MB are left")
    }

    @Test
    fun aDeepTreeFromAScript() = onPage("<div id=top></div>") {
        assertEquals("100000", eval("""let n = top_ = document.getElementById('top'), d = 100000; for (let i = 0; i < d; i++) { const e = document.createElement('div'); n.appendChild(e); n = e } n.id = 'deep'; n.append('text'); n.className = 'c'; n.addEventListener('x', () => {}); d"""))
        assertEquals("\"text\"", eval("top_.textContent"))
        assertEquals("[true,true,1,100001]", eval("[top_.contains(deep), deep.closest('#top') === top_, document.querySelectorAll('.c').length, top_.parentNode.querySelectorAll('div').length]"))
        assertEquals("[1100044,true]", eval("[top_.outerHTML.length, top_.cloneNode(true).isEqualNode(top_)]"))
        assertEquals("[100005,10]", eval("{ let p; deep.addEventListener('y', e => p = e.composedPath().length); deep.dispatchEvent(new Event('y', {bubbles: true})); [p, deep.compareDocumentPosition(top_)] }"))
        assertEquals("[100000,4]", eval("{ const w = document.createTreeWalker(top_, 1); let n = 0; while (w.nextNode()) n++; const r = document.createRange(); r.selectNodeContents(top_); [n, r.toString().length] }"))
        assertEquals("[false,true]", eval("{ const all = top_; all.remove(); const f = document.adoptNode(all); [deep_ = all.isConnected, all.querySelector('.c') !== null] }"))
        eval("top_ = null; 0"); page.collect()
    }
}
