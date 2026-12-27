@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.compose

import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.SceneFilter
import org.jetbrains.skia.*
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.ColorMatrix
import org.jetbrains.skia.Shader
import androidx.compose.ui.graphics.BlendMode as ComposeBlend
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.Paint as ComposePaint
import androidx.compose.ui.graphics.Shader as ComposeShader
import androidx.compose.ui.geometry.Rect as ComposeRect

internal actual fun ComposePaint.blurred(sigma: Float) { skiaPaint.maskFilter = MaskFilter.makeBlur(FilterBlurMode.NORMAL, sigma, true) }

internal actual fun twoCircles(from: Offset, fromRadius: Float, to: Offset, toRadius: Float, colors: List<ComposeColor>, stops: List<Float>, tile: TileMode): ComposeShader? {
    val mode = when (tile) { TileMode.Repeated -> FilterTileMode.REPEAT; TileMode.Mirror -> FilterTileMode.MIRROR; else -> FilterTileMode.CLAMP }
    val table = colors.map { val c = it.toArgb(); Color4f((c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f, (c ushr 24) / 255f) }.toTypedArray()
    return Shader.makeTwoPointConicalGradient(from.x, from.y, fromRadius, to.x, to.y, toRadius, Gradient(Gradient.Colors(table, stops.toFloatArray(), mode, ColorSpace.sRGB), Gradient.Interpolation(Gradient.Interpolation.InPremul.YES))).asComposeShader()
}

private fun chain(filters: List<SceneFilter>, k: Float): ImageFilter? {
    var f: ImageFilter? = null
    for (x in filters) f = when (x) {
        is SceneFilter.Blur -> if (x.x <= 0 && x.y <= 0) f else ImageFilter.makeBlur(x.x * k, x.y * k, FilterTileMode.DECAL, f, null)
        is SceneFilter.Colors -> ImageFilter.makeColorFilter(ColorFilter.makeMatrix(ColorMatrix(x.matrix)), f, null)
        is SceneFilter.Shadow -> ImageFilter.makeDropShadow(x.dx * k, x.dy * k, x.sigma * k, x.sigma * k, x.argb, f, null as IRect?)
    }
    return f
}

internal actual fun drawFiltered(canvas: ComposeCanvas, bounds: ComposeRect, filters: List<SceneFilter>, scale: Float, alpha: Float, blend: ComposeBlend, body: (ComposeCanvas) -> Unit) {
    val p = ComposePaint().apply { this.alpha = alpha; blendMode = blend; skiaPaint.imageFilter = chain(filters, scale) }
    canvas.saveLayer(bounds, p); body(canvas); canvas.restore()
}

internal actual fun drawBackdrop(canvas: ComposeCanvas, area: ComposeRect, filters: List<SceneFilter>, scale: Float, alpha: Float) {
    val f = chain(filters, scale) ?: return
    canvas.skiaCanvas.saveLayer(org.jetbrains.skia.Canvas.SaveLayerRec(Rect.makeLTRB(area.left, area.top, area.right, area.bottom), ComposePaint().apply { this.alpha = alpha }.skiaPaint, f, null, org.jetbrains.skia.Canvas.SaveLayerFlags()))
    canvas.restore()
}

internal actual fun bitmapOf(width: Int, height: Int, pixels: ByteArray): ImageBitmap =
    Image.makeRaster(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.PREMUL), pixels, width * 4).toComposeImageBitmap()
