package io.github.yuroyami.kiteweb.paint

import io.github.yuroyami.kiteweb.css.CssValue
import io.github.yuroyami.kiteweb.dom.KiteElement
import kotlin.math.floor

/** Collects items into chunks. */
internal class Sink(/** Pixels of the screen for each CSS pixel. */ val scale: Double) {
    private val chunks = ArrayList<Chunk>()
    private var items = ArrayList<Item>()
    var space: SpaceNode? = null; private set
    var clip: ClipNode? = null; private set
    var effect: EffectNode? = null; private set

    fun at(space: SpaceNode?, clip: ClipNode?, effect: EffectNode?) {
        if (space === this.space && clip === this.clip && effect === this.effect) return
        flush()
        this.space = space; this.clip = clip; this.effect = effect
    }
    fun add(i: Item) { items.add(i) }
    private fun flush() { if (items.isNotEmpty()) { chunks.add(Chunk(space, clip, effect, items)); items = ArrayList() } }
    fun finish(): List<Chunk> { flush(); return chunks.toList() }
    /** The number of chunks that are closed, and a way to take those back that came after. */
    fun take(content: () -> Unit): List<Chunk> {
        flush(); val from = chunks.size
        val s = space; val c = clip; val e = effect
        content()
        flush()
        val out = chunks.subList(from, chunks.size).toList()
        while (chunks.size > from) chunks.removeAt(chunks.size - 1)
        space = s; clip = c; effect = e
        return out
    }

    /** The nearest edge of a pixel of the screen. */
    fun snap(v: Double): Double = floor(v * scale + 0.5) / scale
    fun snap(l: Double, t: Double, r: Double, b: Double, radii: DoubleArray? = null) = RoundRect(snap(l), snap(t), snap(r), snap(b), radii)
}

/** What the painter asks about things that are not in the tree. */
@io.github.yuroyami.kiteweb.base.InternalKiteWebApi
public interface PaintSource {
    /** The picture that [e] shows, or null when there is none yet. */
    public fun picture(e: KiteElement): Picture? = null
    /** The picture behind `url()` or `image-set()`. */
    public fun picture(value: CssValue): Picture? = null
    /** Whether the picture of [e] failed, so that its text shows instead. */
    public fun isBroken(e: KiteElement): Boolean = false
    /** The page inside of a frame, when it belongs to this page. */
    public fun frame(e: KiteElement, width: Double, height: Double): PaintFrame? = null
    /** Whether an app or another page fills the place of [e]. */
    public fun isSlot(e: KiteElement): Boolean = false
    /** The page stands in another one, which shows where it has no background. */
    public val isFramed: Boolean get() = false
    /** The state of a control: whether it is checked, and the part of a slider or a progress bar that is done, or -1. */
    public fun isChecked(e: KiteElement): Boolean = e.hasAttribute("checked")
    public fun isIndeterminate(e: KiteElement): Boolean = false
    /** Whether an option of a list is selected. */
    public fun isSelected(e: KiteElement): Boolean = false
    public fun progress(e: KiteElement): Double = -1.0
    /** The part of the text of [node] that is selected, as two offsets, or null. */
    public fun selection(node: io.github.yuroyami.kiteweb.dom.KiteText): IntRange? = null
    /** The same for the text that a control shows. */
    public fun selection(control: KiteElement): IntRange? = null
}
