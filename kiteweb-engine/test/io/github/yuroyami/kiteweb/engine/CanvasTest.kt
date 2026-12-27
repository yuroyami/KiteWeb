@file:OptIn(io.github.yuroyami.kiteweb.base.InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.imagekodec.ImageKodec
import io.github.yuroyami.kiteweb.paint.Raster
import kotlin.io.encoding.Base64
import kotlin.math.abs
import kotlin.test.*

class CanvasTest {
    private val head = "const x = document.getElementById('c').getContext('2d'); const p = (a, b) => [...x.getImageData(a, b, 1, 1).data].join(' ');"
    private fun canvas(code: String, vararg expected: String) {
        val p = TestPage()
        try { p.open("<!DOCTYPE html><style>body{margin:0}</style><canvas id=c width=100 height=50></canvas>"); assertEquals("\"${expected.joinToString("|")}\"", p.eval("(() => { $head $code })()")) } finally { p.close() }
    }

    @Test fun shapesAndTheirState() = canvas(
        "x.fillStyle = 'red'; x.fillRect(0, 0, 10, 10); x.save(); x.translate(20, 0); x.fillStyle = '#00f'; x.fillRect(0, 0, 10, 10); x.restore(); x.fillRect(40, 0, 10, 10); x.clearRect(2, 2, 4, 4);" +
            "x.beginPath(); x.arc(75, 25, 20, 0, 7); x.clip(); x.fillStyle = 'lime'; x.fillRect(50, 0, 50, 50); return [p(0, 0), p(3, 3), p(25, 5), p(45, 5), p(75, 25), p(56, 1)].join('|')",
        "255 0 0 255", "0 0 0 0", "0 0 255 255", "255 0 0 255", "0 255 0 255", "0 0 0 0",
    )

    @Test fun operationsReachOutsideOfTheFigure() = canvas(
        "x.fillStyle = 'red'; x.fillRect(0, 0, 50, 50); x.globalCompositeOperation = 'source-in'; x.fillStyle = 'blue'; x.fillRect(25, 0, 50, 50); return [p(10, 10), p(30, 10), p(60, 10)].join('|')",
        "0 0 0 0", "0 0 255 255", "0 0 0 0",
    )

    @Test fun pixelsGoInAndOut() = canvas(
        "const d = x.createImageData(2, 1); d.data.set([1, 2, 3, 255, 200, 100, 50, 0]); x.putImageData(d, 4, 4); const g = x.createLinearGradient(0, 0, 100, 0); g.addColorStop(0, '#000'); g.addColorStop(1, '#fff');" +
            "const o = [p(4, 4), p(5, 4)]; x.fillStyle = g; x.fillRect(0, 10, 100, 10); const v = x.getImageData(50, 15, 1, 1).data[0]; o.push(v > 120 && v < 136, x.fillStyle === g); return o.join('|')",
        "1 2 3 255", "0 0 0 0", "true", "true",
    )

    @Test fun drawsItselfAndOthers() = canvas(
        "x.fillStyle = 'red'; x.fillRect(0, 0, 10, 10); x.drawImage(x.canvas, 0, 0, 10, 10, 20, 0, 20, 20); const o = new OffscreenCanvas(4, 4), y = o.getContext('2d'); y.fillStyle = '#123456'; y.fillRect(0, 0, 4, 4);" +
            "x.drawImage(o, 60, 0); x.drawImage(o.transferToImageBitmap(), 70, 0); x.fillStyle = x.createPattern(o, 'repeat'); return [p(39, 19), p(61, 1), p(71, 1), x.fillStyle.constructor.name].join('|')",
        "255 0 0 255", "18 52 86 255", "18 52 86 255", "CanvasPattern",
    )

    @Test fun wrongValuesAreIgnored() = canvas(
        "x.fillStyle = 'red'; x.fillStyle = 'nothing'; x.lineWidth = -1; x.lineWidth = NaN; x.globalAlpha = 2; x.font = 'bogus'; x.fillRect(NaN, 0, 10, 10); x.setLineDash([1, -1]);" +
            "return [x.fillStyle, x.lineWidth, x.globalAlpha, x.font, p(0, 0), x.getLineDash().length].join('|')", "#ff0000", "1", "1", "10px sans-serif", "0 0 0 0", "0",
    )

    /** What a canvas shows is a part of the page. */
    @Test fun thePageShowsIt() {
        val p = TestPage()
        p.open("<!DOCTYPE html><style>body{margin:0}</style><canvas id=c width=50 height=50 style='width:100px;height:100px'></canvas><script>const x = c.getContext('2d'); x.fillStyle = 'red'; x.fillRect(0, 0, 25, 50)</script>")
        fun color(x: Int) = Raster().draw(p.page.top!!.painting.frame(), 100.0, 100.0).argbAt(x, 50) and 0xFFFFFF
        assertEquals(0xFF0000, color(20)); assertEquals(0xFFFFFF, color(80))
        p.eval("x.fillRect(25, 0, 25, 50)"); assertEquals(0xFF0000, color(80))
        p.eval("c.width = 50"); assertEquals(0xFFFFFF, color(20))
        p.close()
    }

    @Test fun filesOfCanvases() {
        val p = TestPage()
        p.open("<!DOCTYPE html><canvas id=c width=37 height=21></canvas><script>const x = c.getContext('2d'); const g = x.createLinearGradient(0, 0, 37, 0); g.addColorStop(0, '#204060'); g.addColorStop(1, '#c0a080'); x.fillStyle = g; x.fillRect(0, 0, 37, 21)</script>")
        for ((kind, off) in listOf("png" to 0, "webp" to 24, "jpeg" to 12)) for (quality in listOf(0.6, 0.95)) {
            val url = p.eval("c.toDataURL('image/$kind', $quality)")!!.trim('"')
            assertTrue(url.startsWith("data:image/$kind;base64,"), url.take(40))
            val b = ImageKodec.decode(Base64.decode(url.substringAfter(',')))
            assertEquals(37 to 21, b.width to b.height)
            val left = b.argb[10 * 37 + 1]; val right = b.argb[10 * 37 + 35]
            for ((v, e) in listOf(left to 0x204060, right to 0xC0A080)) for (s in listOf(16, 8, 0)) assertTrue(abs((v shr s and 255) - (e shr s and 255)) <= 6 + off, "$kind $quality ${v.toString(16)}")
        }
        p.close()
    }

    @Test fun matrices() {
        val p = TestPage(); p.open("<!DOCTYPE html><p>")
        assertEquals("\"matrix(2, 0, 0, 2, 10, 20)|15 26|true|matrix3d(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 5, 1)|matrix(0.5, 0, 0, 0.5, -5, -10)\"", p.eval("(() => { const m = new DOMMatrix('translate(10px, 20px) scale(2)'); const q = m.transformPoint({ x: 2.5, y: 3 }); return [m, q.x + ' ' + q.y, m.is2D, new DOMMatrix().translate(0, 0, 5), m.inverse()].join('|') })()"))
        p.close()
    }
}
