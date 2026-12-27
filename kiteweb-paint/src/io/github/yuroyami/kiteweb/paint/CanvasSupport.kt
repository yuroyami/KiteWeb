@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.paint

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.layout.FontBook

/** The box around the ink of these letters as left, top, right and bottom, or null when they have none. */
@InternalKiteWebApi
public fun Item.Glyphs.inkBox(): DoubleArray? {
    var l = Double.MAX_VALUE; var t = Double.MAX_VALUE; var r = -Double.MAX_VALUE; var b = -Double.MAX_VALUE
    val k = size / face.font.unitsPerEm
    for (i in glyphs.indices) {
        val o = (try { face.font.outline(glyphs[i]) } catch (e: Exception) { null })?.bounds() ?: continue
        l = minOf(l, xs[i] + o.minX * k); r = maxOf(r, xs[i] + o.maxX * k); t = minOf(t, ys[i] - o.maxY * k); b = maxOf(b, ys[i] - o.minY * k)
    }
    return if (l > r) null else doubleArrayOf(l, t, r, b)
}

/** The steps of a CSS `filter` for something that is no element. */
@InternalKiteWebApi
public fun filtersOf(value: CssValue, style: ComputedStyle, styles: StyleTree, fonts: FontBook, width: Double, height: Double): List<Filter> =
    SvgPainter(Sink(1.0), object : PaintSource {}, styles, fonts).filters(value, style, RoundRect(0.0, 0.0, width, height))
