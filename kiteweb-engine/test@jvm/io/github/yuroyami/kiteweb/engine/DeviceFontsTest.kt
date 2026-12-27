@file:OptIn(io.github.yuroyami.kiteweb.base.InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import kotlin.test.*

class DeviceFontsTest {
    @Test fun findsFonts() {
        val t = System.nanoTime(); val sans = DeviceFonts.generic("sans-serif", null); println("$sans in ${(System.nanoTime() - t) / 1000000} ms")
        assertTrue(DeviceFonts.family(sans[0]).any { 400 in it.weights && it.slant == 0 })
        for ((w, l) in listOf(0x41 to null, 0x4E00 to "ja", 0x0E01 to null, 0x2603 to null)) println("${w.toString(16)} ${DeviceFonts.fallback(w, l, 400, false)?.name}")
        println((System.nanoTime() - t) / 1000000)
        assertTrue(DeviceFonts.family("Arial").size >= 4); assertNull(DeviceFonts.fallback(0xE1234, null, 400, false))
    }

    @Test fun textOnACanvas() {
        val p = TestPage(options = PageOptions(fonts = DeviceFonts))
        p.open("<!DOCTYPE html><canvas id=c width=100 height=50></canvas>")
        assertEquals("\"true|true|true\"", p.eval("""(() => { const x = c.getContext('2d'); x.font = '20px serif'; const m = x.measureText('Hello'); x.textAlign = 'right'; x.fillText('Hello', 90, 30);
            const d = x.getImageData(0, 0, 100, 50).data; let l = 100, r = 0; for (let i = 3; i < d.length; i += 4) if (d[i]) { const c = (i >> 2) % 100; l = Math.min(l, c); r = Math.max(r, c); }
            return [m.width > 20 && m.width < 80, r > 80 && r <= 90, Math.abs(l - (90 - m.width)) < 3].join('|') })()"""))
        p.close()
    }
}
