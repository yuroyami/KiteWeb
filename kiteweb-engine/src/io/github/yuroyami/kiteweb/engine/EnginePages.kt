package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.layout.FontSource
import io.github.yuroyami.kiteweb.protocol.*

/** Makes pages that run in the process of the app. [fonts] are those of the device. */
@InternalKiteWebApi
public class EnginePages(private val fonts: FontSource) : PageHalfMaker {
    override fun make(host: PageHost, clock: () -> Double, settings: PageSettings): PageHalf =
        Page(host, clock, PageOptions(scriptMemory = settings.scriptMemory, scriptStack = settings.scriptStack, memory = settings.memory, userAgent = settings.userAgent, fonts = fonts, languages = settings.languages))
}
