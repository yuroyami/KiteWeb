package io.github.yuroyami.kiteweb.layout

import kotlin.test.Test
import kotlin.test.assertEquals

class FloatsTest {
    private fun page(content: String) = TestLayout("<!doctype html><style>body{margin:0;width:400px;font:16px Arial}i{float:left;width:120px;height:120px}#x{display:inline-block;width:120px;height:50px}</style>$content")

    /** What does not fit beside the floats of its own line goes below them, and the floats stay. */
    @Test fun firstWordGoesBelowTheFloats() {
        val p = page("<i id=a></i><i id=b></i><i id=c></i><span id=x></span>")
        assertEquals(listOf(0.0, 120.0, 240.0), listOf("#a", "#b", "#c").map { p.box(it).x })
        assertEquals(listOf(0.0, 0.0, 0.0), listOf("#a", "#b", "#c").map { p.box(it).y })
        assertEquals(0.0 to 120.0, p.box("#x").let { it.x to it.y })
    }

    @Test fun whatFitsStaysBesideThem() {
        val p = page("<i id=a></i><i id=b></i><span id=x></span>")
        assertEquals(240.0 to 0.0, p.box("#x").let { it.x to it.y })
    }

    /** A second line that has to go down does not take the floats of the first one along. */
    @Test fun laterLines() {
        val p = page("<span>word</span><br><i id=a></i><i id=b></i><i id=c></i><span id=x></span>")
        val top = p.box("#a").y
        assertEquals(listOf(top, top), listOf("#b", "#c").map { p.box(it).y })
        assertEquals(0.0 to top + 120, p.box("#x").let { it.x to it.y })
    }
}
