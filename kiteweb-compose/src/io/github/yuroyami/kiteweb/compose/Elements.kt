@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.github.yuroyami.kiteweb.host.KiteWebMediaSession
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.SceneItem
import io.github.yuroyami.kiteweb.protocol.SceneShape
import kotlin.math.*

@DslMarker public annotation class KiteWebDsl

/** What an app puts into the pages of a view. */
@KiteWebDsl
public class KiteWebContent internal constructor() {
    internal class Fill(val address: String, val selector: String, val content: @Composable () -> Unit)
    internal val fills = ArrayList<Fill>()
    /** The composables for the pages at [address], such as `app://shop`. The app has to name that address in the engine first. */
    public fun on(address: String, elements: KiteWebElements.() -> Unit) { KiteWebElements(this, address).elements() }
}

/** The composables for the pages of one address. */
@KiteWebDsl
public class KiteWebElements internal constructor(private val content: KiteWebContent, private val address: String) {
    /**
     * Shows [composable] at the place of each element that matches the CSS [selector]. The style sheet of the page gives the
     * place and the size, and a side without a size takes the one that the composable wants. The element shows no children
     * of its own. What the page draws over the element also lies over the composable.
     *
     * The composable moves with a scroll and is cut as the element is. A transform may move, turn and scale it.
     */
    public fun element(selector: String, composable: @Composable () -> Unit) { content.fills.add(KiteWebContent.Fill(address, selector, composable)) }
}

/** Where a composable of the app stands now: [box] in CSS pixels, seen through [matrix]. [cut] is what the clips leave, in the pixels of the view. */
internal class SlotPlace(val id: Int, val matrix: FloatArray, val box: SceneShape.Box, val cut: Path?, val opacity: Float) {
    val turn: Float = atan2(matrix[1], matrix[0])
    val scaleX: Float = hypot(matrix[0], matrix[1])
    val scaleY: Float = if (scaleX == 0f) 0f else (matrix[0] * matrix[5] - matrix[1] * matrix[4]) / scaleX
    val origin: Offset = Offset(matrix[0] * box.left + matrix[4] * box.top + matrix[12], matrix[1] * box.left + matrix[5] * box.top + matrix[13])

    fun shows(p: Offset): Boolean { val c = cut ?: return true; return c.getBounds().contains(p) }

    /** The outline of what shows, in the pixels of the composable. */
    fun shape(): Shape = object : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
            val own = Path().also { it.addRoundRect(roundRect(size)) }
            if (cut == null) return if (box.radii == null) Outline.Rectangle(Rect(Offset.Zero, size)) else Outline.Generic(own)
            val there = Matrix(); there.translate(origin.x, origin.y); there.rotateZ(turn * 180f / PI.toFloat()); there.scale(scaleX / density.density, scaleY / density.density); there.invert()
            val c = Path().also { it.addPath(cut); it.transform(there) }
            return Outline.Generic(Path().also { it.op(own, c, PathOperation.Intersect) })
        }
        private fun roundRect(size: Size): androidx.compose.ui.geometry.RoundRect {
            val r = box.radii; val k = if (box.width > 0) size.width / box.width else 1f
            fun at(i: Int) = if (r == null) androidx.compose.ui.geometry.CornerRadius.Zero else androidx.compose.ui.geometry.CornerRadius(r[i * 2] * k, r[i * 2 + 1] * k)
            return androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, size.height, at(0), at(1), at(2), at(3))
        }
    }
}

/** The places that the app fills and that are in the view now, from the back to the front. */
internal fun Stage.slotPlaces(size: Size): List<SlotPlace> {
    val scene = shown?.frame?.scene ?: return emptyList()
    if (fills.isEmpty()) return emptyList()
    val at = places(scene); val view = Rect(Offset.Zero, size); val out = ArrayList<SlotPlace>()
    for (c in scene.chunks) for (i in c.items) {
        if (i !is SceneItem.Slot || i.box.isEmpty || fills.none { it.id == i.id } || at.isAway(c.space)) continue
        val m = at.of(c.space)
        val place = Matrix(m.copyOf()).map(Rect(i.box.left, i.box.top, i.box.right, i.box.bottom))
        if (!place.overlaps(view)) continue
        // The clips together. Most are boxes that hold the whole element, and those cut nothing.
        var cut: Path? = null; var isGone = false; var x = c.clip
        while (x >= 0 && !isGone) {
            val k = scene.clips[x]; val n = at.of(k.space); val s = k.shapes.singleOrNull(); x = k.parent
            if (at.isAway(k.space)) { isGone = true; break }
            if (s is SceneShape.Box && s.radii == null && isStraight(n)) {
                val r = Matrix(n.copyOf()).map(Rect(s.left, s.top, s.right, s.bottom))
                if (!r.overlaps(place)) isGone = true
                if (r.left <= place.left + 0.5f && r.top <= place.top + 0.5f && r.right >= place.right - 0.5f && r.bottom >= place.bottom - 0.5f) continue
            }
            val p = Path(); for (q in k.shapes) p.addPath(pathOf(q)); p.transform(Matrix(n.copyOf()))
            cut = if (cut == null) p else Path().also { it.op(cut!!, p, PathOperation.Intersect) }
        }
        if (isGone || cut?.isEmpty == true) continue
        var opacity = 1f; var l = c.layer; while (l >= 0) { opacity *= scene.layers[l].opacity; l = scene.layers[l].parent }
        out.add(SlotPlace(i.id, m, i.box, cut, opacity))
    }
    return out
}
private fun pathOf(s: SceneShape): Path = when (s) {
    is SceneShape.Outline -> path(s.verbs, s.points, s.isEvenOdd)
    is SceneShape.Box -> Path().also { p ->
        val r = s.radii; fun at(i: Int) = if (r == null) androidx.compose.ui.geometry.CornerRadius.Zero else androidx.compose.ui.geometry.CornerRadius(r[i * 2], r[i * 2 + 1])
        p.addRoundRect(androidx.compose.ui.geometry.RoundRect(s.left, s.top, s.right, s.bottom, at(0), at(1), at(2), at(3)))
    }
}

/** A player that can stand in the page as a composable. `KitePlayerMedia` of the module `kiteweb-media` makes them. */
public interface KiteWebVideo : KiteWebMediaSession {
    /** Shows the picture when there is one, the captions, and with [hasControls] the controls. [fit] is the value of `object-fit`. It fills its place. */
    @Composable public fun Show(hasPicture: Boolean, hasControls: Boolean, fit: String)
}
