package io.github.yuroyami.kiteweb

import io.github.yuroyami.kiteweb.hyphenation.*
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CoreTest {
    @Test fun runsAPageWithoutAView() = runTest {
        val web = KiteWebEngine { app("a") { "<title>One</title><script>document.title += ' and ' + [1, 2].length</script>".encodeToByteArray() }; scripts(QuickJs) }
        val page = web.open("app://a/")
        assertEquals("One and 2", page.state.value.title)
        page.close(); web.close()
    }

    @Test fun drawsAPicture() = runTest {
        val web = KiteWebEngine { app("a") { "<!doctype html><style>body{margin:0;height:2000px}@media(min-width:500px){body{height:1000px}}</style>".encodeToByteArray() } }
        val page = web.open("app://a/")
        val one = page.snapshot(width = 400); assertEquals("400 2000", "${one.width} ${one.height}")
        val two = page.snapshot(width = 600, scale = 2f); assertEquals("1200 2000", "${two.width} ${two.height}")
        assertEquals("PNG", two.png.decodeToString(1, 4)); assertEquals(50, page.snapshot(400, 50).height)
        page.close(); web.close()
    }

    @Test fun cutsWords() = runTest {
        val html = "<!doctype html><p id=p lang=de style='hyphens:auto;width:1px;margin:0;line-height:10px'>Wissenschaft".encodeToByteArray()
        suspend fun height(sets: List<HyphenationSet>): String? {
            val web = KiteWebEngine(hyphenation = sets) { app("a") { html }; scripts(QuickJs) }
            val page = web.open("app://a/")
            return page.on("app://a").evaluateJson("p.offsetHeight").also { page.close(); web.close() }
        }
        assertEquals("10", height(emptyList()))
        assertEquals("30", height(listOf(HyphenationSets.De1996)))
    }
}
