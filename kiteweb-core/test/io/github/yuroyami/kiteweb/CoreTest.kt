package io.github.yuroyami.kiteweb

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
}
