@file:OptIn(InternalKiteWebApi::class, androidx.compose.ui.InternalComposeUiApi::class)

package io.github.yuroyami.kiteweb.compose

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.engine.*
import io.github.yuroyami.kiteweb.paint.Raster
import io.github.yuroyami.kiteweb.protocol.*
import io.github.yuroyami.kiteweb.testkit.SystemFonts
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.*

/** Runs a page without a host, and keeps its last picture. */
internal class Still(html: String, val width: Int = 400, val height: Int = 300) : PageHost {
    val assets = Assets(); var frame: SceneFrame? = null
    private var wants = false; private var time = 0.0
    override fun send(message: FromPage) { when (message) {
        is FromPage.Paint -> frame = SceneFrame.of(message.list); is FromPage.Outlines -> assets.add(Assets.Outlines(message.font, message.em, message.list))
        is FromPage.Pixels -> assets.pictures[message.id] = bitmapOf(message.columns, message.rows, message.pixels); is FromPage.WantFrame -> wants = true; else -> Unit
    } }
    override fun ask(question: Question): Answer = Answer.Text(null)
    val page = Page(this, { time }, PageOptions(scriptMemory = 128 shl 20, fonts = SystemFonts))
    init {
        page.receive(ToPage.Viewport(width.toFloat(), height.toFloat(), 1f, width.toFloat(), height.toFloat(), "{}")); page.receive(ToPage.Open("https://t.example/", html, "", "", true, "{\"paints\":true}"))
        repeat(200) { page.run(1000.0); time += 16; if (wants) { wants = false; page.receive(ToPage.Frame(time)) } }
    }
    fun draw(scale: Float = 1f, scroll: (SceneSpace.Scroll) -> Offset? = { null }): ImageBitmap {
        val b = ImageBitmap((width * scale).toInt(), (height * scale).toInt()); val c = Canvas(b); val f = frame!!
        c.drawRect(0f, 0f, b.width.toFloat(), b.height.toFloat(), Paint().apply { color = Color(f.background) })
        Painter(assets).draw(c, f.scene, scale(scale, scale), Rect(0f, 0f, b.width.toFloat(), b.height.toFloat()), scroll)
        return b
    }
}
internal fun save(b: ImageBitmap, f: File) { val p = b.toPixelMap(); val i = BufferedImage(b.width, b.height, BufferedImage.TYPE_INT_ARGB); for (y in 0 until b.height) for (x in 0 until b.width) i.setRGB(x, y, p[x, y].toArgb()); f.parentFile.mkdirs(); ImageIO.write(i, "png", f) }

/** The picture in Compose is the one that the rasterizer of the engine draws. */
class PainterTest {
    init { androidx.compose.ui.platform.registerSkikoComposeImplementation() }
    private fun check(name: String, html: String, ink: Int, limit: Double = 1.0) {
        val s = Still(html)
        try {
            val b = s.draw(); val p = b.toPixelMap()
            val r = Raster().draw(s.page.let { it.frameForTest() }, 400.0, 300.0)
            System.getenv("KITEWEB_OUT")?.let { dir -> save(b, File(dir, "$name.compose.png")); val i = BufferedImage(400, 300, BufferedImage.TYPE_INT_ARGB); for (y in 0 until 300) for (x in 0 until 400) i.setRGB(x, y, r.argbAt(x, y)); ImageIO.write(i, "png", File(dir, "$name.raster.png")) }
            // Two empty pictures are equal too, so at least [ink] pixels must not be white.
            var drawn = 0; for (y in 0 until 300) for (x in 0 until 400) if (r.argbAt(x, y) and 0xFFFFFF != 0xFFFFFF) drawn++
            assertTrue(drawn >= ink, "$name has only $drawn pixels that are not white")
            var sum = 0.0
            for (y in 0 until 300) for (x in 0 until 400) { val a = p[x, y].toArgb(); val c = r.argbAt(x, y); for (k in intArrayOf(0, 8, 16)) sum += abs((a shr k and 255) - (c shr k and 255)) }
            val mean = sum / (400 * 300 * 3)
            println("DBG $name $mean, $drawn pixels")
            assertTrue(mean < limit, "$name differs by $mean of 255")
        } finally { s.page.close() }
    }
    private val body = "<style>body{margin:0;font:16px Arial}div{box-sizing:border-box}</style>"
    @Test fun text() = check("text", "$body<h1>Hello world</h1><p style='width:300px'>Some <b>bold</b>, <i>slanted</i> and <u>underlined</u> text in several lines with <a href=x>a link</a>. <span style='text-shadow:2px 2px 3px red'>Shadow</span> <span style='-webkit-text-stroke:1px blue;font-size:30px;color:white'>Outline</span></p>", 2500, 2.0)
    @Test fun boxes() = check("boxes", "$body<div style='margin:20px;width:200px;height:100px;border:5px solid green;border-radius:20px 40px;background:linear-gradient(45deg,red,yellow 40%,blue);box-shadow:5px 5px 10px #0008,inset 0 0 8px white'></div><div style='margin:20px;width:200px;height:80px;border:6px dashed purple;background:repeating-linear-gradient(90deg,#fff 0 10px,#ccc 10px 20px)'></div>", 30000)
    @Test fun gradients() = check("gradients", "$body<div style='float:left;width:120px;height:120px;background:radial-gradient(circle at 30% 30%,white,black)'></div><div style='float:left;width:120px;height:120px;background:conic-gradient(from 45deg,red,lime,blue,red)'></div><div style='float:left;width:120px;height:120px;background:repeating-radial-gradient(circle,#f00 0 5px,#0f0 5px 10px)'></div><svg width=120 height=120><defs><radialGradient id=a fx=.2 fy=.2><stop offset=0 stop-color=white /><stop offset=1 stop-color=navy /></radialGradient></defs><rect width=120 height=120 fill=url(#a) /></svg>", 50000)
    @Test fun layers() = check("layers", "$body<div style='opacity:.5;width:200px;height:100px;background:red'><div style='width:100px;height:50px;background:blue'></div></div><div style='filter:blur(4px) hue-rotate(90deg);width:100px;height:60px;background:orange;margin:20px'></div><div style='filter:drop-shadow(5px 5px 4px black);width:60px;height:40px;background:pink;margin:20px;border-radius:50%'></div><div style='position:absolute;left:220px;top:20px;width:100px;height:100px;background:lime;mask:linear-gradient(black,transparent)'></div><div style='position:absolute;left:50px;top:50px;width:100px;height:100px;background:yellow;mix-blend-mode:multiply'></div>", 30000)
    @Test fun turns() = check("turns", "$body<div style='transform:rotate(20deg) scale(.8);width:200px;height:100px;background:teal;overflow:hidden;margin:30px'><p style='color:white;font-size:40px'>Turned text</p></div><div style='perspective:300px'><div style='transform:rotateY(40deg);width:150px;height:100px;margin-left:60px;background:linear-gradient(red,blue)'>3D</div></div>", 25000)
    @Test fun clips() = check("clips", "$body<div style='clip-path:circle(50px);width:100px;height:100px;background:red;float:left'></div><div style='border-radius:30px;overflow:hidden;width:150px;height:100px;float:left'><div style='height:200px;background:repeating-linear-gradient(#000 0 9px,#fff 9px 18px)'></div></div><svg width=120 height=120 style='clear:left;display:block'><path d='M10 10 L110 60 L10 110z' fill=gold stroke=black stroke-width=5 stroke-dasharray='10 5' /></svg>", 18000)
}
