package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.layout.FontSource
import io.github.yuroyami.kiteweb.layout.Hyphenator
import io.github.yuroyami.kiteweb.protocol.*

/** Makes pages that run in the process of the app. [fonts] are those of the device, and [hyphenator] cuts words. */
@InternalKiteWebApi
public class EnginePages(private val fonts: FontSource, private val hyphenator: Hyphenator? = null) : PageHalfMaker {
    override fun make(host: PageHost, clock: () -> Double, settings: PageSettings): PageHalf =
        Page(host, clock, PageOptions(scriptMemory = settings.scriptMemory, scriptStack = settings.scriptStack, memory = settings.memory, userAgent = settings.userAgent, fonts = fonts, hyphenator = hyphenator, languages = settings.languages))
}

/** The picture of the page as the layout made it, for tests of other modules. */
@InternalKiteWebApi
public fun Page.frameForTest(): io.github.yuroyami.kiteweb.paint.PaintFrame = top!!.painting.frame()
