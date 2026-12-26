package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.testkit.SystemFonts

/** A page with styles and a layout and no scripts. */
class TestLayout(html: String, width: Double = 800.0, height: Double = 600.0, source: ContentSource = object : ContentSource {}) {
    val document = KiteDocument.parse(html)
    val fonts = FontBook(SystemFonts)
    val styles = StyleTree(document, MediaEnvironment(width, height))
    val page: PageLayout
    init {
        styles.setSheets(document, document.descendants.filterIsInstance<KiteElement>().filter { it.isHtml("style") }.map { StyleSheet.parse(it.textContent.orEmpty(), null, styles.isQuirks, it.attribute("media") ?: "") }.toList())
        page = PageLayout(styles, fonts, source)
        document.listeners = listOf(styles, page)
        page.layout()
    }
    fun box(selector: String): Box = document.querySelector(selector)!!.let { page.rects(it).reduce(Box::covering) }
}
