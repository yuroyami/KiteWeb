@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import kotlin.test.*

/** A tree of 100,000 levels. The stack of a debug build of Kotlin/Native is the smallest, so this runs there too. */
class DeepTreeTest {
    @Test
    fun aDeepTreeFromAScript() = onPage("<div id=top></div>", options = PageOptions(scriptMemory = 128 shl 20, scriptTime = 600_000.0)) {
        assertEquals("100000", eval("""let n = top_ = document.getElementById('top'), d = 100000; for (let i = 0; i < d; i++) { const e = document.createElement('div'); n.appendChild(e); n = e } n.id = 'deep'; n.append('text'); n.className = 'c'; n.addEventListener('x', () => {}); d"""))
        assertEquals("\"text\"", eval("top_.textContent"))
        assertEquals("[true,true,1,100001]", eval("[top_.contains(deep), deep.closest('#top') === top_, document.querySelectorAll('.c').length, top_.parentNode.querySelectorAll('div').length]"))
        assertEquals("[1100044,true]", eval("[top_.outerHTML.length, top_.cloneNode(true).isEqualNode(top_)]"))
        assertEquals("[100005,10]", eval("{ let p; deep.addEventListener('y', e => p = e.composedPath().length); deep.dispatchEvent(new Event('y', {bubbles: true})); [p, deep.compareDocumentPosition(top_)] }"))
        assertEquals("[100000,4]", eval("{ const w = document.createTreeWalker(top_, 1); let n = 0; while (w.nextNode()) n++; const r = document.createRange(); r.selectNodeContents(top_); [n, r.toString().length] }"))
        assertEquals("[false,true]", eval("{ const all = top_; all.remove(); const f = document.adoptNode(all); [deep_ = all.isConnected, all.querySelector('.c') !== null] }"))
        eval("top_ = null; 0"); page.collect()
    }

    /** Calls every member that a node has, at the top and at the bottom. What it throws does not count, but the page has to stay alive. */
    @Test
    fun everyCallOnADeepTree() = onPage("<div id=top></div>", options = PageOptions(scriptMemory = 256 shl 20, scriptTime = 600_000.0)) {
        assertEquals("100000", eval("""globalThis.first = document.getElementById('top'); let n = first, d = 100000; for (let i = 0; i < d; i++) { const e = document.createElement('div'); n.appendChild(e); n = e } n.id = 'deep'; globalThis.last = n; d"""))
        val calls = eval("""{
            const skip = new Set(['constructor', 'outerHTML', 'innerText', 'outerText', 'textContent', 'nodeValue', 'remove', 'replaceWith', 'replaceChildren']);
            const args = { insertBefore: () => [document.createElement('p'), null], appendChild: () => [document.createElement('p')], removeChild: () => [document.createElement('p')], replaceChild: () => [document.createElement('p'), first], cloneNode: () => [true],
                isEqualNode: () => [first], isSameNode: () => [last], contains: () => [last], compareDocumentPosition: () => [last], insertAdjacentHTML: () => ['beforeend', '<b>x</b>'], insertAdjacentElement: () => ['beforeend', document.createElement('b')], insertAdjacentText: () => ['beforeend', 'x'],
                closest: () => ['#none, body x'], matches: () => [':has(#none) div'], querySelector: () => ['div > div > .none'], querySelectorAll: () => ['div div:nth-child(1)'], setAttribute: () => ['title', 'x'], getElementsByTagName: () => ['p'], getElementsByClassName: () => ['none'], addEventListener: () => ['z', () => {}], dispatchEvent: () => [new Event('z', { bubbles: true, composed: true })] };
            let done = 0;
            for (const node of [last, first]) for (let p = Object.getPrototypeOf(node); p && p !== Object.prototype; p = Object.getPrototypeOf(p)) for (const name of Object.getOwnPropertyNames(p)) {
                if (skip.has(name)) continue;
                try { const v = node[name]; if (typeof v === 'function') v.apply(node, args[name]?.() ?? ['div', 'x', 'y']); else if (v && typeof v.length === 'number') v.length; } catch {}
                done++;
            }
            done > 300 && last.isConnected;
        }""")
        assertEquals("true", calls)
        assertEquals("[4,true]", eval("first.append('text'); first.normalize(); const c = document.importNode(first, true); getComputedStyle(last).color; [first.textContent.length > 3 ? 4 : 0, c.innerHTML.length > 1e6]"))
        eval("first.replaceChildren(); first.remove(); first = last = null; 0"); page.collect()
        assertNull(page.scriptsEnded)
    }
}
