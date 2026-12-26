package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.dom.*
import kotlin.test.*

/** A change lays out only the boxes that it touches. */
class IncrementalTest {
    private fun page(n: Int) = TestLayout("<!doctype html><body>" + (1..n).joinToString("") { "<section><h2>Title $it</h2><p id=p$it>Some text in paragraph $it</p><div style='display:flex'><b>a</b><i>b</i></div></section>" })
    private fun TestLayout.countOf(change: () -> Unit): Int { change(); page.layout(); return page.boxesLaidOut }

    @Test fun oneTextTouchesOnlyWhatIsAroundIt() {
        val counts = listOf(10, 1000).map { n ->
            val t = page(n)
            val text = t.document.querySelector("#p5")!!.firstChild as KiteText
            t.countOf { text.data = "Another text" }
        }
        // The paragraph, its section, the body, the page and the box around it.
        assertTrue(counts[0] in 1..6, "$counts")
        assertEquals(counts[0], counts[1])
    }
    @Test fun nothingChangesWithoutAChange() { val t = page(20); val v = t.page.version; t.countOf { }; assertEquals(v, t.page.version); assertFalse(t.page.isDirty) }
    @Test fun whatStandsBelowMovesAlong() {
        val t = page(50)
        val y = t.box("#p6").y
        (t.document.querySelector("#p5")!!.firstChild as KiteText).data = "word ".repeat(400)
        t.page.layout()
        assertTrue(t.box("#p6").y > y)
        val fresh = TestLayout("<!doctype html><body>" + t.document.body!!.innerHtml)
        assertEquals(fresh.box("#p50").y, t.box("#p50").y)
    }
}
