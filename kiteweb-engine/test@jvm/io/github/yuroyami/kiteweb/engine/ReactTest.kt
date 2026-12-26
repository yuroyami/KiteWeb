@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import kotlin.test.*

class ReactTest {
    private fun file(name: String) = javaClass.getResource("/react/$name")!!.readText()

    @Test
    fun aThousandRows() = onPage(
        "<!DOCTYPE html><div id=root></div><script src=react.production.min.js></script><script src=react-dom.production.min.js></script>",
        mapOf("https://test.example/react.production.min.js" to file("react.production.min.js"), "https://test.example/react-dom.production.min.js" to file("react-dom.production.min.js")),
    ) {
        eval("""
            var h = React.createElement, clicks = 0, set;
            var Row = React.memo(({i, n}) => h('tr', {className: n % 2 ? 'odd' : 'even'}, h('td', null, String(i)), h('td', null, h('a', {href: '#' + i, onClick: () => clicks++}, 'row ' + n)), h('td', {style: {color: 'red', width: n}}, n)));
            var App = () => { const [n, s] = React.useState(0); set = s; return h('table', null, h('tbody', null, Array.from({length: 1000}, (_, i) => h(Row, {key: i, i, n: i + n})))) };
            0""")
        page.collect(); page.collect()
        val before = page.objectCount
        repeat(3) { round ->
            println("DBG " + eval("ReactDOM.flushSync(() => ReactDOM.createRoot(document.createElement(\"p\")).render(h(App))); document.body.innerHTML.slice(0,300)") + log)
            eval("var root = ReactDOM.createRoot(document.getElementById('root')); ReactDOM.flushSync(() => root.render(h(App))); 0")
            assertEquals("[1000,\"row 0\",\"width: 7px\"]", eval("[document.querySelectorAll('tr').length, document.querySelector('a').textContent, document.querySelectorAll('tr')[7].lastChild.getAttribute('style').split('; ')[1].replace(';', '')]"))
            eval("document.querySelectorAll('a')[3].click()")
            assertEquals("${round + 1}", eval("clicks"))
            eval("ReactDOM.flushSync(() => set(5)); 0")
            assertEquals("[\"row 1004\",\"even\"]", eval("[document.querySelectorAll('a')[999].textContent, document.querySelectorAll('tr')[999].className]"))
            eval("ReactDOM.flushSync(() => root.unmount()); root = null; 0")
            assertEquals("0", eval("document.querySelectorAll('tr').length"))
        }
        eval("set = null; 0"); settle()
        page.collect(); page.collect(); page.collect()
        // React keeps the last fiber it worked on, and with it a few objects.
        assertTrue(page.objectCount < before + 40, "${page.objectCount} objects, $before before")
        assertEquals(emptyList(), log)
    }
}
