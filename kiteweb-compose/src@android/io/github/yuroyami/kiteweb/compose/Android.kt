@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.compose

import android.graphics.*
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.SceneFilter
import java.nio.ByteBuffer
import kotlin.math.ceil
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.graphics.BlendMode as ComposeBlend
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.Paint as ComposePaint
import androidx.compose.ui.graphics.Shader as ComposeShader

// Android counts the radius of a blur: sigma = radius * 0.57735 + 0.5.
internal actual fun ComposePaint.blurred(sigma: Float) { asFrameworkPaint().maskFilter = BlurMaskFilter(((sigma - 0.5f) / 0.57735f).coerceAtLeast(0.1f), BlurMaskFilter.Blur.NORMAL) }

internal actual fun twoCircles(from: Offset, fromRadius: Float, to: Offset, toRadius: Float, colors: List<ComposeColor>, stops: List<Float>, tile: TileMode): ComposeShader? {
    if (Build.VERSION.SDK_INT < 31) return RadialGradientShader(to, toRadius, colors, stops, tile)
    val mode = when (tile) { TileMode.Repeated -> Shader.TileMode.REPEAT; TileMode.Mirror -> Shader.TileMode.MIRROR; else -> Shader.TileMode.CLAMP }
    return RadialGradient(from.x, from.y, fromRadius, to.x, to.y, toRadius, LongArray(colors.size) { Color.pack(colors[it].toArgb()) }, stops.toFloatArray(), mode)
}

private fun matrixFilter(f: SceneFilter.Colors): ColorMatrixColorFilter = ColorMatrixColorFilter(FloatArray(20) { if (it % 5 == 4) f.matrix[it] * 255 else f.matrix[it] })

@RequiresApi(31)
private fun chain(filters: List<SceneFilter>, k: Float): RenderEffect? {
    var f: RenderEffect? = null
    fun radius(sigma: Float) = ((sigma * k - 0.5f) / 0.57735f).coerceAtLeast(0f)
    for (x in filters) {
        val old = f
        when (x) {
            is SceneFilter.Blur -> f = if (old == null) RenderEffect.createBlurEffect(radius(x.x), radius(x.y), Shader.TileMode.DECAL) else RenderEffect.createBlurEffect(radius(x.x), radius(x.y), old, Shader.TileMode.DECAL)
            is SceneFilter.Colors -> f = if (old == null) RenderEffect.createColorFilterEffect(matrixFilter(x)) else RenderEffect.createColorFilterEffect(matrixFilter(x), old)
            is SceneFilter.Shadow -> {
                // The picture in one color, moved and blurred, with the picture itself on top.
                val c = x.argb; val tint = PorterDuffColorFilter(c, PorterDuff.Mode.SRC_IN)
                var s = if (old == null) RenderEffect.createColorFilterEffect(tint) else RenderEffect.createColorFilterEffect(tint, old)
                if (x.sigma > 0) s = RenderEffect.createBlurEffect(radius(x.sigma), radius(x.sigma), s, Shader.TileMode.DECAL)
                s = RenderEffect.createOffsetEffect(x.dx * k, x.dy * k, s)
                f = RenderEffect.createBlendModeEffect(s, old ?: RenderEffect.createOffsetEffect(0f, 0f), BlendMode.SRC_OVER)
            }
        }
    }
    return f
}

internal actual fun drawFiltered(canvas: ComposeCanvas, bounds: ComposeRect, filters: List<SceneFilter>, scale: Float, alpha: Float, blend: ComposeBlend, body: (ComposeCanvas) -> Unit) {
    val native = canvas.nativeCanvas
    if (Build.VERSION.SDK_INT >= 31 && native.isHardwareAccelerated) {
        val node = RenderNode("KiteWeb filter")
        node.setPosition(bounds.left.toInt(), bounds.top.toInt(), ceil(bounds.right).toInt(), ceil(bounds.bottom).toInt())
        node.setRenderEffect(chain(filters, scale)); node.alpha = alpha
        node.setUseCompositingLayer(true, ComposePaint().apply { blendMode = blend }.asFrameworkPaint())
        val c = node.beginRecording()
        try { c.translate(-bounds.left.toInt().toFloat(), -bounds.top.toInt().toFloat()); body(androidx.compose.ui.graphics.Canvas(c)) } finally { node.endRecording() }
        native.drawRenderNode(node); return
    }
    // Before Android 12 only the filters for colors have an effect.
    var depth = 0
    for (f in filters.asReversed()) if (f is SceneFilter.Colors) { canvas.saveLayer(bounds, ComposePaint().apply { if (depth == 0) { this.alpha = alpha; blendMode = blend } }.also { it.asFrameworkPaint().colorFilter = matrixFilter(f) }); depth++ }
    if (depth == 0) { canvas.saveLayer(bounds, ComposePaint().apply { this.alpha = alpha; blendMode = blend }); depth = 1 }
    body(canvas); repeat(depth) { canvas.restore() }
}

// An Android canvas cannot read what it holds.
internal actual fun drawBackdrop(canvas: ComposeCanvas, area: ComposeRect, filters: List<SceneFilter>, scale: Float, alpha: Float) {}

internal actual fun bitmapOf(width: Int, height: Int, pixels: ByteArray): ImageBitmap {
    // The bytes of an Android bitmap are red, green, blue and alpha.
    val b = pixels.copyOf(); var i = 0
    while (i + 3 < b.size) { val x = b[i]; b[i] = b[i + 2]; b[i + 2] = x; i += 4 }
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(ByteBuffer.wrap(b)) }.asImageBitmap()
}
