package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.css.CssValue
import io.github.yuroyami.kiteweb.css.FunctionValue
import io.github.yuroyami.kiteweb.css.UrlValue
import io.github.yuroyami.kiteweb.dom.KiteElement

/** The size that a picture, a video or a frame has of its own, in pixels. A side or the ratio can be missing. */
@InternalKiteWebApi
public class NaturalSize(public val width: Double?, public val height: Double?, /** Width divided by height, or null. */ public val ratio: Double? = if (width != null && height != null && width > 0 && height > 0) width / height else null)

/** What the layout asks about elements whose content is not in the tree. */
@InternalKiteWebApi
public interface ContentSource {
    /** Whether [e] shows something with a size of its own in place of its children. */
    public fun isReplaced(e: KiteElement): Boolean = e.isHtml && e.localName in REPLACED
    /** The size of the content of [e], or null when there is none yet. */
    public fun natural(e: KiteElement): NaturalSize? = null
    /** Whether [e], as a block without a width, is as wide as its parent. A picture is not. */
    public fun fillsLine(e: KiteElement): Boolean = false
    /** Whether [value] is a picture that can stand in `content`. */
    public fun isImage(value: CssValue): Boolean = value is UrlValue || value is FunctionValue && (value.name.endsWith("gradient") || value.name == "image-set" || value.name == "-webkit-image-set" || value.name == "cross-fade")
    public fun natural(image: CssValue): NaturalSize? = null
    /** The text that a control shows, such as the value of an `input`, or null for none. */
    public fun controlText(e: KiteElement): String? = null

    /** What stands above the page, from the lowest to the highest: the elements with `overlay: auto`. */
    public val raised: List<KiteElement> get() = emptyList()

    /** Whether [controlText] is a hint and not the value. */
    public fun isHint(e: KiteElement): Boolean = false

    public companion object { private val REPLACED = setOf("img", "video", "canvas", "iframe", "embed", "object", "audio", "input") }
}
