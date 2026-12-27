@file:OptIn(io.github.yuroyami.kiteweb.base.InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.paint.Raster
import kotlin.test.Test
import kotlin.test.assertEquals

/** Draws pages with the rasterizer and looks at single pixels. */
class PaintTest {
    private fun colors(html: String, vararg at: Pair<Int, Int>): List<String> {
        val p = TestPage()
        try {
            p.open("<!DOCTYPE html><style>body{margin:0}</style>$html")
            val b = Raster().draw(p.page.top!!.painting.frame(), 100.0, 100.0)
            return at.map { (x, y) -> (b.argbAt(x, y) and 0xFFFFFF).toString(16).padStart(6, '0') }
        } finally { p.close() }
    }

    @Test
    fun laterBoxesAndHigherLayersCoverOthers() {
        val box = "position:absolute;width:40px;height:40px;"
        assertEquals(listOf("ff0000", "0000ff", "ffffff"), colors("<div style='$box;background:red;z-index:2'></div><div style='$box;left:20px;top:20px;background:blue'></div>", 30 to 30, 50 to 50, 80 to 10))
    }

    @Test
    fun clipsTransformsAndOpacity() {
        assertEquals(listOf("008000", "ffffff"), colors("<div style='width:20px;height:20px;overflow:hidden'><div style='width:60px;height:60px;background:green'></div></div>", 10 to 10, 30 to 10))
        assertEquals(listOf("ffffff", "008000"), colors("<div style='width:20px;height:20px;transform:translate(40px,0);background:green'></div>", 10 to 10, 50 to 10))
        assertEquals(listOf("808080"), colors("<div style='width:20px;height:20px;opacity:.5;background:#010101'></div>", 10 to 10))
        assertEquals(listOf("ffffff", "008000"), colors("<div style='width:40px;height:40px;border-radius:20px;background:green'></div>", 1 to 1, 20 to 20))
    }

    @Test
    fun gradientsAndShapes() {
        assertEquals(listOf("ff0000", "0000ff"), colors("<div style='width:40px;height:20px;background:linear-gradient(90deg,red 50%,blue 50%)'></div>", 5 to 5, 35 to 5))
        assertEquals(listOf("ff0000", "ffffff", "008000"), colors("<svg width=100 height=50 style='display:block'><circle cx=20 cy=20 r=15 fill=red /><g transform='translate(50)'><path d='M0 0h20v20h-20z' fill=green /></g></svg>", 20 to 20, 2 to 2, 60 to 10))
    }

    @Test
    fun findsTheElementUnderAPlace() {
        val p = TestPage()
        p.open("<!DOCTYPE html><style>body{margin:0}div{width:50px;height:50px}</style><div id=a></div><div id=b style='margin-top:-50px;transform:translate(25px)'></div><div id=c style='pointer-events:none;margin-top:-50px'></div>")
        assertEquals("\"a b HTML\"", p.eval("[document.elementFromPoint(10,10).id, document.elementFromPoint(30,10).id, document.elementFromPoint(10,300).tagName].join(' ')"))
        assertEquals("\"true\"", p.eval("String(document.elementFromPoint(-1,10) === null)"))
        assertEquals("\"b a BODY HTML\"", p.eval("document.elementsFromPoint(30,10).map(e => e.id || e.tagName).join(' ')"))
        p.close()
    }
}
