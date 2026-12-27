@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.media

import io.github.yuroyami.kiteweb.*
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.host.*
import io.github.yuroyami.kiteweb.protocol.ToPage
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import io.github.yuroyami.kiteweb.compose.*
import kotlinx.coroutines.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.*

class MediaTest {
    /** A tone of [seconds] as a WAV file. */
    private fun tone(seconds: Double): ByteArray {
        val n = (8000 * seconds).toInt()
        val b = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".encodeToByteArray()).putInt(36 + n * 2).put("WAVEfmt ".encodeToByteArray()).putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000).putShort(2).putShort(16).put("data".encodeToByteArray()).putInt(n * 2)
        for (i in 0 until n) b.putShort((sin(2 * PI * 440 * i / 8000) * 8000).toInt().toShort())
        return b.array()
    }
    private val green = MediaTest::class.java.getResourceAsStream("/green.webm")!!.readBytes()

    private fun test(html: String, more: KiteWebConfig.() -> Unit = { media(KitePlayerMedia(needsTap = false)) }, takesFrames: Boolean = true, run: suspend (KiteWebPage) -> Unit) = runBlocking {
        val web = KiteWebEngine {
            app("t") { p -> when (p) { "/index.html" -> "<!doctype html><body>$html".encodeToByteArray(); "/tone.wav" -> tone(2.0); "/green.webm" -> green; "/words.vtt" -> "WEBVTT\n\n00:00.000 --> 00:01.000\nHello <b>you</b>\n".encodeToByteArray(); else -> null } }
            scripts(QuickJs); log { println(it) }; more()
        }
        val page = web.newPage()
        val frames = launch(Dispatchers.Default) { while (takesFrames) { delay(16); page.frame() } }
        try { withTimeout(30_000) { page.send(ToPage.Viewport(400f, 300f, 1f, 400f, 300f, "{}")); page.load("app://t/"); page.awaitLoaded(); run(page) } } finally { frames.cancel(); page.close(); web.close() }
    }
    private suspend fun KiteWebPage.js(code: String): String = withTimeoutOrNull(8_000) { on("app://t").evaluateJson(code).toString() } ?: fail("no answer to $code; seen: ${on("app://t").evaluateJson("typeof seen == 'object' ? seen.join(' ') + ' ' + m.readyState + ' ' + m.currentTime : ''")}")

    private val events = "const seen = []; for (const n of 'loadstart durationchange loadedmetadata loadeddata canplay canplaythrough play playing pause seeking seeked ended error emptied volumechange'.split(' ')) m.addEventListener(n, () => seen.push(n));"

    @Test fun soundPlaysToItsEnd() = test("<audio id=m src=tone.wav></audio><script>$events</script>") { p ->
        assertEquals("[2,false,\"\"]", p.js("new Promise(r => { const f = () => r([m.duration, m.paused === false, m.error ? m.error.message : '']); if (m.readyState > 0 || m.error) f(); else m.onloadedmetadata = m.onerror = f; })"))
        assertEquals("true", p.js("m.play().then(() => !m.paused)"))
        assertEquals("true", p.js("new Promise(r => m.onended = () => r(m.ended && m.paused && m.currentTime === 2))"))
        assertEquals("\"loadstart durationchange loadedmetadata loadeddata canplay canplaythrough play playing pause ended\"", p.js("seen.join(' ')"))
    }

    @Test fun jumpsAndCaptions() = test("<audio id=m src=tone.wav#t=0.5><track default src=words.vtt></audio><script>$events</script>") { p ->
        assertEquals("0.5", p.js("new Promise(r => { const f = () => r(m.currentTime); if (m.readyState > 2 && !m.seeking) f(); else m.onseeked = f; })"))
        assertEquals("[1.5,1.5,false]", p.js("new Promise(r => { m.onseeked = () => r([m.currentTime, m.seekable.end(0) - 0.5, m.seeking]); m.currentTime = 1.5; })"))
        assertEquals("[\"Hello <b>you</b>\",0]", p.js("new Promise(r => { const t = m.textTracks[0], f = () => r([t.cues[0].text, t.activeCues.length]); if (t.cues?.length) f(); else m.querySelector('track').onload = f; })"))
        assertEquals("[\"Hello you\",1]", p.js("new Promise(r => { const t = m.textTracks[0]; t.oncuechange = () => r([t.activeCues[0].getCueAsHTML().textContent, t.activeCues.length]); m.currentTime = 0.2; })"))
    }

    @Test fun pagesSeeWhatIsMissing() = test("<video id=m src=green.webm></video>", more = {}) { p ->
        assertEquals("[\"\",0]", p.js("[m.canPlayType('video/mp4'), m.networkState]"))
        assertEquals("\"NotSupportedError\"", p.js("m.play().then(() => 'plays', e => e.name)"))
    }

    @Test fun soundWaitsForATap() = test("<audio id=m src=tone.wav></audio>", more = { media(KitePlayerMedia()) }) { p ->
        assertEquals("\"NotAllowedError\"", p.js("m.play().then(() => 'plays', e => e.name)"))
        for (k in listOf("down", "up")) p.send(ToPage.Pointer(k, 1, "touch", 5f, 5f, 0, if (k == "down") 1 else 0, 0.5f, 0, 1))
        assertEquals("\"plays\"", p.js("new Promise(r => setTimeout(r, 200)).then(() => m.play()).then(() => 'plays', e => e.name)"))
    }

    @Test fun videoStandsInTheView() = test("<style>body { margin: 0 } video { width: 200px; height: 100px; object-fit: fill; display: block; border-radius: 40px } i { position: absolute; left: 150px; top: 40px; width: 20px; height: 20px; background: red }</style><video id=m loop src=green.webm></video><i></i>", takesFrames = false) { p ->
        val state = KiteWebViewState(p)
        val scene = ImageComposeScene(400, 300, Density(1f)) { KiteWebView(state) }
        try {
            assertEquals("[2,2]", p.js("new Promise(r => { const f = () => r([m.videoWidth, m.videoHeight]); if (m.readyState > 1) f(); else m.onloadeddata = f; })"))
            p.js("m.play().then(() => 0)")
            var time = 0L
            fun shot(): org.jetbrains.skia.Bitmap { time += 16_000_000; val i = scene.render(time); return org.jetbrains.skia.Bitmap.makeFromImage(i) }
            var b = shot(); var tries = 0
            fun isGreen(c: Int) = (c shr 8 and 255) > 100 && (c shr 16 and 255) < 60 && (c and 255) < 60
            while (!isGreen(b.getColor(100, 50))) { delay(16); b = shot(); if (tries++ > 500) fail("${p.mediaSessions.value} " + p.js("[m.currentTime, m.paused, m.readyState, m.offsetWidth]") + "the video does not show: ${b.getColor(100, 50).toUInt().toString(16)}") }
            // The page rounds its corners and draws above it.
            assertEquals(0xFFFFFFFFu, b.getColor(2, 2).toUInt()); assertEquals(0xFFFF0000u, b.getColor(160, 50).toUInt()); assertEquals(0xFFFFFFFFu, b.getColor(220, 50).toUInt())
        } finally { scene.close() }
    }
}
