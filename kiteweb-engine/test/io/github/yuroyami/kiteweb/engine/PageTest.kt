@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.*
import kotlin.test.*

class PageTest {
    @Test
    fun scriptsChangeThePage() = onPage("""<!DOCTYPE html><title>A</title><p id=a class="x y">one</p><script>
        const p = document.getElementById('a');
        console.log(p.textContent, p.classList.contains('y'), p === document.querySelector('p'), p.nextSibling.nodeName, a === p);
        p.innerHTML = '<b>two</b> three'; p.dataset.fooBar = 1; document.title = 'B';
        console.log(document.body.innerHTML.split('<script')[0], document.readyState);
        </script>""") {
        assertEquals(listOf("one true true SCRIPT true", "<p id=\"a\" class=\"x y\" data-foo-bar=\"1\"><b>two</b> three</p> loading"), log.map { it.trimEnd() })
        assertEquals("\"B\"", eval("document.title"))
    }

    @Test
    fun eventsRunInOrder() = onPage("<div id=o><button id=i onclick=\"log.push('attribute', this.id, event.type)\"></button></div><script>var log=[]</script>") {
        assertEquals("""["window capture","outer capture","attribute","i","click","target","outer","body once"]""", eval("""
            const o = document.getElementById('o'), i = document.getElementById('i');
            addEventListener('click', () => log.push('window capture'), true);
            o.addEventListener('click', () => log.push('outer capture'), {capture: true});
            i.addEventListener('click', { handleEvent(e) { log.push('target') } });
            o.addEventListener('click', () => log.push('outer'));
            document.body.addEventListener('click', e => { log.push('body once'); e.stopPropagation(); Promise.resolve().then(() => 0) }, {once: true});
            document.addEventListener('click', () => log.push('document'));
            i.click(); log"""))
        assertEquals("[1,true,false]", eval("var n=0; o.onclick = () => { n++; return false }; const e = new MouseEvent('click', {bubbles: true, cancelable: true}); [ (o.dispatchEvent(e), n), e.defaultPrevented, o.dispatchEvent(new Event('click', {cancelable:true})) ]"))
    }

    @Test
    fun theOrderOfTasksAndPromises() = onPage("""<script>
        var log = [];
        setTimeout(() => { log.push('timer 0'); Promise.resolve().then(() => log.push('job of timer')) }, 0);
        setTimeout(() => log.push('timer 10'), 10);
        Promise.resolve().then(() => { log.push('job'); queueMicrotask(() => log.push('job of job')) });
        requestAnimationFrame(t => log.push('frame ' + typeof t));
        log.push('script');
        </script><script>log.push('second script')</script>""") {
        val l = eval("log")!!
        assertTrue(l.startsWith("""["script","job","job of job","second script""""), l)
        assertTrue(l.indexOf("timer 0") < l.indexOf("job of timer") && l.indexOf("job of timer") < l.indexOf("timer 10") && "frame number" in l, l)
    }

    @Test
    fun scriptsLoadInTheirOrder() = onPage(
        """<script src=a.js></script><script>log.push('inline')</script><script defer src=d.js></script><script type=module>import {x} from './m.js'; log.push('module ' + x + ' ' + (import.meta.url))</script>
            <script>document.addEventListener('DOMContentLoaded', () => log.push('ready')); addEventListener('load', () => log.push('load'));
            document.write('<script src=w.js><\/script><i>written</i>')</script><script>log.push(document.querySelector('i').textContent)</script>""",
        mapOf("https://test.example/a.js" to "var log=['a']", "https://test.example/d.js" to "log.push('d')", "https://test.example/m.js" to "import y from './n.js'; export const x = y + 1", "https://test.example/n.js" to "export default 41", "https://test.example/w.js" to "log.push('w')"),
    ) {
        assertEquals("""["a","inline","w","written","d","module 42 https://test.example/","ready","load"]""", eval("log"), "$log")
        assertEquals("42", eval("import('./m.js').then(m => m.x)"))
        assertEquals("true", eval("import('./none.js').catch(e => e instanceof TypeError)"))
    }

    @Test
    fun errorsGoToTheWindow() = onPage("<script>var log=[]; onerror=(m,u,l,c,e)=>{log.push(m,l,e instanceof Error); return true}; addEventListener('unhandledrejection', e=>{log.push(e.reason.message);e.preventDefault()})</script><script>\nnull.x</script><script>Promise.reject(new Error('no'))</script><script>x x</script>") {
        val l = eval("log")!!
        assertTrue("TypeError" in l && "SyntaxError" in l && "\"no\"" in l && ",2,true" in l, l)
        assertEquals("[\"HierarchyRequestError\",3,true]", eval("try { document.body.appendChild(document.documentElement) } catch (e) { [e.name, e.code, e instanceof DOMException] }"))
    }

    @Test
    fun theNetwork() = onPage("<p>", mapOf("https://test.example/d.json" to """{"a":[1,2]}""", "https://test.example/t.txt" to "héllo")) {
        assertEquals("[2,200,true,\"application/json\"]", eval("fetch('d.json').then(async r => [(await r.json()).a[1], r.status, r.ok, r.headers.get('Content-Type')])"))
        assertEquals("[\"héllo\",4]", eval("new Promise(r => { const x = new XMLHttpRequest(); x.open('GET', 't.txt'); x.onload = () => r([x.responseText, x.readyState]); x.send() })"))
        assertEquals("404", eval("fetch('none').then(r => r.status)"))
        assertEquals("\"AbortError\"", eval("{ const c = new AbortController(); const p = fetch('d.json', {signal: c.signal}).catch(e => e.name); c.abort(); p }"))
        assertEquals("[\"a b\",\"é\",2]", eval("fetch('data:text/plain,a%20b').then(r => r.text()).then(async t => [t, await fetch(URL.createObjectURL(new Blob(['é']))).then(r => r.text()), new Blob(['é']).size])"))
        eval("fetch('/post', {method: 'POST', body: new URLSearchParams({a: '1 2', b: '&'})})")
        val r = requests.last()
        assertEquals("a=1+2&b=%26", r.body!!.decodeToString())
        assertTrue("content-type" to "application/x-www-form-urlencoded;charset=UTF-8" in r.headers)
    }

    @Test
    fun customElements() = onPage("<my-a x=1></my-a><script>var log=[]; class A extends HTMLElement { static observedAttributes=['x']; constructor(){super(); log.push('new')} connectedCallback(){log.push('in ' + this.isConnected)} disconnectedCallback(){log.push('out')} attributeChangedCallback(n,o,v){log.push(n+o+v)} }; customElements.define('my-a', A)</script>") {
        assertEquals("""["new","xnull1","in true"]""", eval("log"), "$log")
        assertEquals("""["x12","out","new","in true",true]""", eval("log=[]; const e=document.querySelector('my-a'); e.setAttribute('x',2); e.remove(); const f=document.createElement('my-a'); document.body.append(f); log.push(f instanceof A); log"))
        assertEquals("\"out,new,in true,new,in true\"", eval("log=[]; document.body.innerHTML='<my-a></my-a><my-a></my-a>'; log.join()"))
    }

    @Test
    fun observersAndShadowTrees() = onPage("<div id=h><b slot=s>1</b>text</div>") {
        assertEquals("""["childList:1:0","attributes:t:null","characterData:text"]""", eval("""
            const h = document.getElementById('h');
            new Promise(r => { new MutationObserver(l => r(l.map(m => m.type === 'childList' ? 'childList:' + m.addedNodes.length + ':' + m.removedNodes.length : m.type + ':' + (m.attributeName ?? m.oldValue) + (m.type === 'attributes' ? ':' + m.oldValue : '')))).observe(h, {childList: true, attributes: true, subtree: true, attributeOldValue: true, characterDataOldValue: true});
            h.append(document.createElement('i')); h.setAttribute('t', 1); h.childNodes[1].data = 'x' })"""))
        assertEquals("""["B","h",4]""", eval("""
            const s = h.attachShadow({mode: 'open'}); s.innerHTML = '<slot name=s></slot><slot></slot><u>u</u>';
            let at, seen; s.addEventListener('ping', e => at = e.target); h.addEventListener('ping', e => { seen = e.target.id }); 
            const u = s.querySelector('u'); let path; h.addEventListener('ping', e => path = e.composedPath().length - 3); u.dispatchEvent(new Event('ping', {bubbles: true, composed: true}));
            [s.querySelector('slot').assignedNodes()[0].nodeName, seen, path]"""))
    }

    @Test
    fun formsSend() = onPage("<form action=/go><input name=a value='x y'><input type=checkbox name=b checked><input type=checkbox name=c><select name=d><option>1<option selected value=two>2</select><textarea name=e>t\n</textarea><button name=f value=g>") {
        eval("document.querySelector('button').click()")
        val n = messages.last { it is FromPage.Navigate } as FromPage.Navigate
        assertEquals("https://test.example/go?a=x+y&b=on&d=two&e=t%0D%0A&f=g", n.url)
        assertEquals("[\"two\",1,\"2\",5,true]", eval("var f=document.forms[0]; [f.elements.d.value, f.d.selectedIndex, f.d.selectedOptions[0].text, new FormData(f).get('e').length + 3, 'a' in f]"))
        assertEquals("[false,true]", eval("f.a.required = true; f.a.value = ''; let bad; f.a.oninvalid = () => bad = true; [f.checkValidity(), bad]"))
    }

    @Test
    fun historyAndLocation() = onPage("<p>") {
        assertEquals("[\"/a\",{\"n\":1},2]", eval("history.pushState({n:1}, '', '/a'); [location.pathname, history.state, history.length]"))
        assertEquals("[\"/\",null]", eval("new Promise(r => { onpopstate = e => r([location.pathname, e.state]); history.back() })"))
        eval("location.href = '/other'")
        assertEquals("https://test.example/other", (messages.last { it is FromPage.Navigate } as FromPage.Navigate).url)
        assertEquals("[\"v\",1,null]", eval("localStorage.k = 'v'; [localStorage.getItem('k'), localStorage.length, sessionStorage.getItem('k')]"))
    }

    @Test
    fun copiesAndPorts() = onPage("<p>") {
        assertEquals("[true,2,\"RegExp\",true]", eval("const a = {d: new Date(5), m: new Map([[1, {x: 2}]]), r: /a/g}; a.self = a; const b = structuredClone(a); [b.self === b, b.m.get(1).x, b.r.constructor.name, b.d.getTime() === 5]"))
        assertEquals("\"pong\"", eval("new Promise(r => { const c = new MessageChannel(); c.port2.onmessage = e => e.target.postMessage(e.data.replace('i', 'o')); c.port1.onmessage = e => r(e.data); c.port1.postMessage('ping') })"))
        assertEquals("\"DataCloneError\"", eval("try { structuredClone(() => 1) } catch (e) { e.name }"))
        assertEquals("\"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad\"", eval("crypto.subtle.digest('SHA-256', new TextEncoder().encode('abc')).then(b => [...new Uint8Array(b)].map(x => x.toString(16).padStart(2, '0')).join(''))"))
        assertEquals("\"ddaf35a1\"", eval("crypto.subtle.digest('SHA-512', new TextEncoder().encode('abc')).then(b => [...new Uint8Array(b)].map(x => x.toString(16).padStart(2, '0')).join('').slice(0, 8))"))
        assertEquals("\"a9993e36\"", eval("crypto.subtle.digest('SHA-1', new TextEncoder().encode('abc')).then(b => [...new Uint8Array(b)].map(x => x.toString(16).padStart(2, '0')).join('').slice(0, 8))"))
    }

    @Test
    fun theAppAndThePage() = onPage("<p>") {
        send(ToPage.Expose("add")); settle()
        eval("var got; kite.add({a: 1}).then(v => got = v); 0")
        val c = messages.last { it is FromPage.Call } as FromPage.Call
        assertEquals("""{"a":1}""", c.json)
        send(ToPage.ExposedResult(c.id, "[2]", null))
        assertEquals("[2]", eval("got"))
    }

    @Test
    fun everythingIsFreedAgain() = onPage("<div id=r></div>") {
        eval("0"); page.collect()
        val before = page.objectCount
        eval("""for (let i = 0; i < 2000; i++) { const d = document.createElement('div'); d.innerHTML = '<p><b>x</b></p>'; const b = d.querySelector('b'); b.me = d; b.onclick = () => d; d.addEventListener('x', () => b); r.append(d); b.childNodes; b.classList; d.children } 0""")
        assertTrue(page.objectCount > before + 6000, "${page.objectCount}")
        eval("r.innerHTML = ''; 0"); page.collect(); page.collect()
        assertTrue(page.objectCount <= before + 5, "${page.objectCount} and $before before")
        // What hangs in the page stays, with all that scripts put on it.
        eval("{ const d = document.createElement('div'); d.innerHTML = '<i></i>'; d.firstChild.mine = 7; r.append(d) } 0"); page.collect()
        assertEquals("7", eval("r.firstChild.firstChild.mine"))
        // And a node outside of the page keeps its whole tree.
        eval("var kept = r.firstChild.firstChild; r.firstChild.mark = 8; r.innerHTML = ''; 0"); page.collect()
        assertEquals("[7,8]", eval("[kept.mine, kept.parentNode.mark]"))
    }

    @Test
    fun frames() = onPage("<script>var log=[]; onmessage=e=>log.push('message ' + e.data + ' ' + (e.source === frames[0])); onload=()=>log.push('load')</script><iframe name=f src=f.html onload=\"log.push('frame loaded')\"></iframe><script>log.push(typeof f, f.document.URL)</script>",
        mapOf("https://test.example/f.html" to "<p id=q>in</p><script>var log=['x']; parent.postMessage('hello', '*')</script>")) {
        assertEquals("""["object","about:blank","message hello true","frame loaded","load"]""", eval("log"))
        assertEquals("[\"in\",\"x\",true,true,1]", eval("[f.document.getElementById('q').textContent, f.log[0], f.parent === window, f.Array !== Array, length]"))
        assertEquals("[\"made\",true]", eval("{ const i = document.createElement('iframe'); i.srcdoc = '<b>made</b>'; new Promise(r => { i.onload = () => r([i.contentDocument.body.textContent, i.contentWindow.frameElement === i]); document.body.append(i) }) }"))
        assertEquals("[null,1]", eval("{ const i = document.querySelectorAll('iframe')[1]; i.remove(); [i.contentWindow, length] }"))
    }

    @Test
    fun xmlPages() = onPage("<iframe src=a.xml></iframe>", mapOf("https://test.example/a.xml" to "<r><x xmlns='http://www.w3.org/1999/xhtml'><script>document.documentElement.setAttribute('ran', document.contentType)</script></x></r>")) {
        assertEquals(emptyList(), log)
        assertEquals("[\"r\",\"text/xml\"]", eval("{ const d = frames[0].document.documentElement; [d.tagName, d.getAttribute('ran')] }"))
    }

    /** The memory of a removed frame comes back, and who still has its window can go on with it. */
    @Test
    fun framesComeAndGo() = onPage("<body>") {
        eval("var kept = []; var add = () => { const f = document.createElement('iframe'); document.body.append(f); const w = f.contentWindow; w.x = 5; w.mine = w.document; f.remove(); return w }; kept.push(add()), 0")
        page.collect()
        val before = page.scriptMemoryUsed
        repeat(4) { eval("for (let i = 0; i < 10; i++) add(); 0"); page.collect() }
        page.collect()
        assertTrue(page.scriptMemoryUsed < before + (2 shl 20), "${page.scriptMemoryUsed} after $before")
        assertEquals("[6,true,\"BODY\",true]", eval("{ const w = kept[0]; [w.eval('x + 1'), w.mine === w.document, w.document.body.tagName, new w.Array() instanceof w.Array] }"))
        eval("kept = null; 0"); page.collect(); page.collect()
        assertTrue(page.scriptMemoryUsed < before, "${page.scriptMemoryUsed} is not below $before")
    }

    /** What a page writes on an object of the browser stays, even when the page does not keep the object. */
    @Test
    fun objectsOfTheWindowStay() = onPage("<style>a{}</style>") {
        eval("for (const o of [navigator, screen, location, history, document.styleSheets[0]]) o.mine = 1; self.n = 0; matchMedia('(min-width: 500px)').addListener(() => n++), 0")
        page.collect()
        assertEquals("[1,1,1,1,1]", eval("[navigator.mine, screen.mine, location.mine, history.mine, document.styleSheets[0].mine]"))
        send(ToPage.Viewport(300f, 200f, 1f, 300f, 200f, "{}")); settle()
        assertEquals("1", eval("n"))
    }

    @Test
    fun viewportOfAPhone() = onPage("<meta name=Viewport content='width=device-width, initial-scale=2'><body style='padding-top:env(safe-area-inset-top);height:3000px'>") {
        assertEquals(listOf<String?>("width=device-width, initial-scale=2"), messages.filterIsInstance<FromPage.ViewportTag>().map { it.content })
        assertEquals("[0,1,true]", eval("self.seen = []; visualViewport.onresize = () => seen.push('resize'); visualViewport.onscroll = () => seen.push('scroll'); [visualViewport.offsetTop, visualViewport.scale, visualViewport.width === innerWidth]"))
        send(ToPage.Visual(10f, 20f, 200f, 100f, 2f)); send(ToPage.Viewport(400f, 200f, 1f, 400f, 200f, "{\"safe\":[24,0,8,0]}")); settle()
        assertEquals("[[\"resize\",\"scroll\"],20,2,200,\"24px\"]", eval("[seen, visualViewport.offsetTop, visualViewport.scale, visualViewport.width, getComputedStyle(document.body).paddingTop]"))
        eval("document.querySelector('meta').remove(); document.body.append('x'), 0"); settle()
        assertEquals(null, messages.filterIsInstance<FromPage.ViewportTag>().last().content)
    }
}
