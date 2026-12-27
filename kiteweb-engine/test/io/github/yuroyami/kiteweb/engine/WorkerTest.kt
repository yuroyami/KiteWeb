@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import kotlin.test.*

class WorkerTest {
    private fun worker(script: String, code: String, files: Map<String, Any> = emptyMap(), expected: String) = onPage("<body><canvas id=c width=4 height=2>", files + ("https://test.example/w.js" to script)) {
        eval("window.log = []; window.w = new Worker('w.js', { name: 'helper' }); w.onmessage = e => log.push(e.data); w.onerror = e => { log.push(e.message ?? 'failed'); e.preventDefault(); }; $code; 0")
        settle(2000.0)
        assertEquals(expected, eval("log"), "$log")
    }

    @Test
    fun answersMessages() = worker("onmessage = e => { postMessage(e.data * 2); if (e.data === 2) close(); }; postMessage([name, typeof document, typeof window, typeof Worker, self instanceof DedicatedWorkerGlobalScope, location.pathname, typeof HTMLElement])",
        "w.postMessage(1); w.postMessage(2); w.postMessage(3)", expected = "[[\"helper\",\"undefined\",\"undefined\",\"function\",true,\"/w.js\",\"undefined\"],2,4]")

    @Test
    fun copiesValues() = worker("onmessage = ({ data }) => postMessage([data.m.get('a') === data, data.d.getTime(), data.u8[1], data.big === 5n, Object.is(data.z, -0), data.e instanceof TypeError, data.e.message, data.un === undefined, 'un' in data, data.r.test('B'), [...data.s][0], data.sparse.length, data.f.name, new Uint8Array(data.b)[2]])",
        "const u = new Uint8Array([1, 2, 3]), b = new Uint8Array([7, 8, 9]).buffer; const o = { d: new Date(5), u8: u, big: 5n, z: -0, e: new TypeError('no'), un: undefined, r: /b/i, s: new Set(['x']), sparse: [,,1], f: new File(['q'], 'n.txt'), b, m: new Map() }; o.m.set('a', o); w.postMessage(o, [b]); log.push(b.byteLength)",
        expected = "[0,[true,5,2,true,true,true,\"no\",true,true,true,\"x\",3,\"n.txt\",9]]")

    @Test
    fun portsReachOverTwoWorkers() = worker("onmessage = e => { if (e.ports[0]) { e.ports[0].onmessage = m => e.ports[0].postMessage(name + m.data); } }",
        "const v = new Worker('w.js', { name: 'second' }); const a = new MessageChannel(); w.postMessage(0, [a.port1]); a.port2.onmessage = e => log.push(e.data); a.port2.postMessage('!'); const b = new MessageChannel(); v.postMessage(0, [b.port1]); w.postMessage(0, [b.port2])",
        expected = "[\"helper!\"]")

    @Test
    fun errorsAndImports() = worker("importScripts('lib.js'); postMessage(fromLib()); try { importScripts('none.js') } catch (e) { postMessage(e.name) } setTimeout(() => { throw new Error('bad') }, 1)", "", mapOf("https://test.example/lib.js" to "function fromLib() { return 'lib' }"), "[\"lib\",\"NetworkError\",\"Uncaught Error: bad\"]")

    @Test
    fun modulesBlobsAndNesting() = onPage("", mapOf("https://test.example/m.js" to "import { x } from './x.js'; const w = new Worker(URL.createObjectURL(new Blob(['postMessage(6)']))); w.onmessage = e => postMessage(e.data * x);", "https://test.example/x.js" to "export const x = 7;")) {
        eval("window.log = []; const w = new Worker('m.js', { type: 'module' }); w.onmessage = e => log.push(e.data); const n = new Worker('gone.js'); n.onerror = e => log.push(e.type); 0")
        settle(2000.0)
        assertEquals("[\"error\",42]", eval("log.sort((a, b) => typeof a === 'string' ? -1 : 1)"), "$log")
    }

    @Test
    fun drawsACanvas() = worker("onmessage = e => { const x = e.data.getContext('2d'); x.fillStyle = '#f00'; x.fillRect(0, 0, 4, 2); const o = new OffscreenCanvas(1, 1), y = o.getContext('2d'); y.fillStyle = '#00f'; y.fillRect(0, 0, 1, 1); const b = o.transferToImageBitmap(); postMessage(b, [b]); }",
        "w.onmessage = e => setTimeout(() => { const o = new OffscreenCanvas(4, 2), x = o.getContext('2d'); x.drawImage(document.getElementById('c'), 0, 0); x.drawImage(e.data, 0, 0); log.push([...x.getImageData(0, 0, 2, 1).data]); }, 100); const o = document.getElementById('c').transferControlToOffscreen(); w.postMessage(o, [o])",
        expected = "[[0,0,255,255,255,0,0,255]]")

    @Test
    fun sharesAWorkerAndAChannel() = worker("let n = 0; self.onconnect = e => { e.ports[0].postMessage(++n) }; if (self.onmessage === null) new BroadcastChannel('news').postMessage('hello')",
        "const c = new BroadcastChannel('news'); c.onmessage = e => log.push(e.data); for (let i = 0; i < 2; i++) new SharedWorker('w.js', 'one').port.onmessage = e => log.push(e.data)", expected = "[\"hello\",1,2]")
}
