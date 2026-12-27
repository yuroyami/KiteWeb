@file:OptIn(io.github.yuroyami.kiteweb.base.InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kitecanvas.pixels.PixelBuffer
import io.github.yuroyami.kiteweb.paint.Raster
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/** Draws the pages of the folder in KITEWEB_SHOTS, to compare them with another browser by eye or by a script. */
class ShotTest {
    @Test fun shots() {
        val dir = File(System.getenv("KITEWEB_SHOTS") ?: return)
        val raster = Raster()
        for (f in dir.listFiles()!!.filter { it.extension == "html" || it.extension == "svg" }.sorted()) {
            val start = System.nanoTime()
            val base = "https://test.example/"
            val p = TestPage(options = PageOptions(scriptMemory = 256 shl 20, fonts = io.github.yuroyami.kiteweb.testkit.SystemFonts), find = { u -> File(dir, u.removePrefix(base).substringBefore('?')).takeIf { it.isFile }?.readBytes() })
            try {
                p.send(io.github.yuroyami.kiteweb.protocol.ToPage.Viewport(800f, 600f, 1f, 800f, 600f, "{}"))
                p.open(f.readText(), base + f.name)
                val t = System.nanoTime()
                val frame = p.page.top!!.painting.frame()
                p.settle()
                val again = p.page.top!!.painting.frame()
                val m = System.nanoTime()
                val px = raster.draw(again, 800.0, 600.0)
                write(px, File(dir, f.nameWithoutExtension + ".kite.png"))
                println("DBG ${f.name}: page ${(t - start) / 1000000} ms, paint ${(m - t) / 1000000} ms, raster ${(System.nanoTime() - m) / 1000000} ms, ${frame.chunks.size} chunks ${p.log.take(3)}")
            } catch (e: Throwable) { println("DBG ${f.name}: " + e.stackTraceToString().take(1500).replace('\n', '|')) } finally { p.close() }
        }
    }
    private fun write(p: PixelBuffer, f: File) {
        val i = BufferedImage(p.width, p.height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until p.height) for (x in 0 until p.width) i.setRGB(x, y, p.argbAt(x, y))
        ImageIO.write(i, "png", f)
    }
}
