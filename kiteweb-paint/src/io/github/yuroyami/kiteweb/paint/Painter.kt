package io.github.yuroyami.kiteweb.paint

import kotlin.math.floor
import io.github.yuroyami.kitecanvas.vector.*
import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.layout.*

/**
 * Turns the finished layout of a page into a [PaintFrame] (CSS 2, appendix E).
 *
 * The boxes go into stacking contexts first, in one pass over the tree, and are drawn after that in the order of their layers.
 */
@InternalKiteWebApi
public class Painter(private val layout: PageLayout, private val source: PaintSource = object : PaintSource {}, /** Pixels of the screen for each CSS pixel. */ private val scale: Double = 1.0) {
    private val glyphs = GlyphCache()

    /** Draws the page as it stands now. The layout has to be up to date. */
    public fun paint(): PaintFrame = Run().paint()

    /** Where a fragment stands: its numbers count in [space], and [clip] cuts it. */
    private class Place(val space: SpaceNode?, val clip: ClipNode?, val scroller: SpaceNode.Scroll?, val originX: Int, val originY: Int, val portWidth: Int, val portHeight: Int, val sticky: StickyRule?, val perspective: Matrix?)
    private class Entry(val fragment: Fragment, val x: Int, val y: Int, val place: Place, val lineBase: Int = 0, val group: Group? = null)
    /** Boxes that are drawn together: a stacking context, or a box that is drawn like one but whose layers belong to the context around it. */
    private class Group(val fragment: BoxFragment, val x: Int, val y: Int, val place: Place, val context: Context, val effect: EffectNode?) {
        val blocks = ArrayList<Entry>(); val floats = ArrayList<Group>(); val lines = ArrayList<Entry>(); val outlines = ArrayList<Entry>()
        var owns = false
    }
    private class Context(val parent: Context?, var effect: EffectNode?) { val below = ArrayList<Layer>(); val middle = ArrayList<Layer>(); val above = ArrayList<Layer>() }
    private class Layer(val group: Group, val z: Int, val order: Int)

    private inner class Run {
        val sink = Sink(scale)
        val boxes = BoxPainter(sink, source)
        val texts = TextPainter(sink, layout.fonts, glyphs)
        val svg = SvgPainter(sink, source, layout.styles, layout.fonts)
        val controls = ControlPainter(sink, source, layout.fonts)
        val hits = ArrayList<HitArea>()
        val contexts = HashMap<LayoutBox, Context>()
        val orders = HashMap<LayoutBox, Int>()
        var followsWindow = false
        /** The box whose background fills the window. */
        var canvasBox: LayoutBox? = null
        val view = RoundRect(0.0, 0.0, layout.viewWidth.toPx(), layout.viewHeight.toPx())

        fun paint(): PaintFrame {
            val top = layout.top ?: return PaintFrame(view.width, view.height, view.width, view.height, -1, emptyList(), emptyList())
            val range = layout.scrollRange(null); val all = layout.overflowRange(null)
            val still = Place(null, null, null, 0, 0, layout.viewWidth, layout.viewHeight, null, null)
            val scroll = SpaceNode.Scroll(null, null, layout.scrollX.toPx(), layout.scrollY.toPx(), range.x.toPx(), range.y.toPx(), (range.x + range.width).toPx(), (range.y + range.height).toPx(), view, layout)
            val moving = Place(scroll, null, scroll, 0, 0, layout.viewWidth, layout.viewHeight, null, null)
            number()
            val context = Context(null, null)
            val group = Group(top, 0, 0, still, context, null); group.owns = true
            for (c in top.children) collect(c.fragment, c.x, c.y, if ((c.fragment as? BoxFragment)?.box?.position == Position.FIXED) still else moving, group)
            val background = canvas(moving, all)
            TreeLoop.run { with(this) { draw(group) } }
            return PaintFrame(view.width, view.height, view.width + all.width.toPx(), view.height + all.height.toPx(), background, sink.finish(), hits, followsWindow)
        }

        /** The order of the boxes in the page, for layers with the same `z-index`. */
        private fun number() {
            val stack = ArrayList<LayoutBox>(); layout.rootBox?.let { stack.add(it) }
            var n = 0
            while (stack.isNotEmpty()) { val b = stack.removeAt(stack.size - 1); if (b.position != Position.STATIC || b.css[P.Z_INDEX] is NumberValue || isContext(b) || b.parent === layout.rootBox) orders[b] = n; n++; for (i in b.children.indices.reversed()) stack.add(b.children[i]) }
        }

        /** The background of the first element, or of `body`, fills the window. */
        private fun canvas(place: Place, range: Rect): Int {
            val html = layout.styles.document.documentElement ?: return -1
            val h = layout.boxOf(html) ?: return -1
            var b = h
            if (!boxes.hasBackground(h.css) && html.isHtml("html") && h.css[P.CONTAIN] == Keyword.NONE) {
                val body = html.children.firstOrNull { it is KiteElement && it.isHtml && (it.localName == "body" || it.localName == "frameset") } as KiteElement?
                body?.let { layout.boxOf(it) }?.let { if (it.css[P.CONTAIN] == Keyword.NONE) b = it }
            }
            canvasBox = b
            val s = b.css
            val color = s.color(Q.BACKGROUND_COLOR).argb
            val base = if (h.css.isDark) 0xFF121212.toInt() else if (source.isFramed) 0 else -1
            if (s[Q.BACKGROUND_IMAGE] != Keyword.NONE && h.css.word(P.VISIBILITY) != "hidden") {
                val p = h.pieces.firstOrNull() ?: return base
                val f = p.fragment as? BoxFragment ?: return base
                val cover = RoundRect(minOf(0, range.x).toPx(), minOf(0, range.y).toPx(), (layout.viewWidth + maxOf(0, range.x + range.width)).toPx(), (layout.viewHeight + maxOf(0, range.y + range.height)).toPx())
                sink.at(place.space, null, null)
                val fixed = window(place)
                boxes.background(s, areas(f, p.x, p.y, null), cover, fixed, skipColor = true)
            }
            return if (color ushr 24 == 255 || base == 0) color else Gradients.mix(base, color or 0xFF000000.toInt(), (color ushr 24) / 255.0)
        }
        /** The window in the numbers of [place], for things that do not scroll with the page. */
        private fun window(place: Place): RoundRect? {
            var x = 0.0; var y = 0.0
            var s = place.space
            while (s != null) { if (s is SpaceNode.Scroll) { x += s.x; y += s.y } else if (s is SpaceNode.Transform) return null; s = s.parent }
            return view.moved(x, y)
        }

        // ---- Sorting into layers ----

        private fun isContext(b: LayoutBox): Boolean {
            val s = b.css
            if (b.position == Position.FIXED || b.position == Position.STICKY) return true
            if (s[P.Z_INDEX] is NumberValue && (b.position != Position.STATIC || b.parent?.holdsItems == true)) return true
            if (s.number(Q.OPACITY, 1.0) < 1.0 || b.isTransformed || s[Q.FILTER] != Keyword.NONE || s[Q.BACKDROP] != Keyword.NONE || s[Q.CLIP_PATH] != Keyword.NONE) return true
            if (s.word(Q.BLEND) != "normal" || s.word(Q.ISOLATION) == "isolate" || s[Q.MASK_IMAGE] != Keyword.NONE || s[Q.PERSPECTIVE] != Keyword.NONE && b.kind != BoxKind.INLINE || s.word(Q.TRANSFORM_STYLE) == "preserve-3d") return true
            if (b.containsPaint || s[P.CONTAIN].spaceItems.any { it.isKeyword("layout") || it.isKeyword("strict") || it.isKeyword("content") }) return true
            val w = s[Q.WILL_CHANGE]
            return w != Keyword.AUTO && w.commaItems.any { val n = (it as? Ident)?.name ?: (it as? Keyword)?.name; n in WILL }
        }

        private inner class Step(val fragment: Fragment, val x: Int, val y: Int, val place: Place, val group: Group, val lineBase: Int)
        private fun collect(first: Fragment, fx: Int, fy: Int, fp: Place, fg: Group) {
            val stack = ArrayList<Step>()
            stack.add(Step(first, fx, fy, fp, fg, 0))
            while (stack.isNotEmpty()) {
                val s = stack.removeAt(stack.size - 1)
                when (val f = s.fragment) {
                    is LineFragment -> for (i in f.children.indices.reversed()) { val c = f.children[i]; stack.add(Step(c.fragment, s.x + c.x, s.y + c.y, s.place, s.group, if (layoutIsVertical(c.fragment)) s.x + f.width - f.baseline else s.y + f.baseline)) }
                    is TextFragment -> s.group.lines.add(Entry(f, s.x, s.y, s.place, s.lineBase))
                    is BoxFragment -> box(f, s, stack)
                }
            }
        }
        private fun layoutIsVertical(f: Fragment) = when (f) { is TextFragment -> f.orientation != Orientation.HORIZONTAL; is BoxFragment -> f.box.direction.isVertical; else -> false }

        private fun box(f: BoxFragment, s: Step, stack: ArrayList<Step>) {
            val b = f.box
            var place = s.place; var x = s.x; var y = s.y
            var group = s.group
            // What stands above the page comes after all of it.
            val isRaised = b.parent != null && b.parent === layout.rootBox && b.element !== layout.styles.document.documentElement
            val isContext = isRaised || isContext(b)
            val isPositioned = b.position != Position.STATIC
            if (isContext || isPositioned) {
                // A box out of the flow stands under the box that holds it, but it belongs to the context of its parent.
                val context = if (b.isOutOfFlow) contextAround(b) ?: s.group.context else s.group.context
                val before = Triple(place, x, y)
                if (b.position == Position.STICKY && f.box.kind != BoxKind.INLINE) place = sticky(f, place, x, y)
                if (b.isTransformed || place.perspective != null) {
                    var m = layout.transform(f) ?: Matrix.IDENTITY
                    m = Matrix.translate(x.toPx(), y.toPx()) * m
                    place.perspective?.let { m = it * m }
                    place = Place(SpaceNode.Transform(place.space, m, b.css.word(Q.TRANSFORM_STYLE) == "preserve-3d", b.css.word(Q.BACKFACE) == "hidden", b.element), place.clip, place.scroller, place.originX - x, place.originY - y, place.portWidth, place.portHeight, place.sticky, null)
                    x = 0; y = 0
                }
                val z = if (isRaised) Int.MAX_VALUE else (b.css[P.Z_INDEX] as? NumberValue)?.value?.toInt()?.takeIf { isPositioned || b.parent?.holdsItems == true }
                place = clipProperty(f, place, x, y)
                val effect = if (isContext) effect(f, place, x, y, context.effect) else context.effect
                val own = if (isContext) Context(context, effect).also { contexts[b] = it } else context
                val g = Group(f, x, y, place, own, effect); g.owns = isContext
                val l = Layer(g, z ?: 0, orders[b] ?: 0)
                if (z != null && z < 0) context.below.add(l) else if (z != null && z > 0) context.above.add(l) else context.middle.add(l)
                group = g
            } else if (b.isFloat) { group = Group(f, x, y, place, s.group.context, s.group.effect); s.group.floats.add(group) }
            else if (b.isAtomic || b.parent?.holdsItems == true) { group = Group(f, x, y, place, s.group.context, s.group.effect); s.group.lines.add(Entry(f, x, y, place, 0, group)) }
            else if (b.kind == BoxKind.INLINE) s.group.lines.add(Entry(f, x, y, place, s.lineBase))
            else { s.group.blocks.add(Entry(f, x, y, place)); if (b.isReplaced || b.control != null) s.group.lines.add(Entry(f, x, y, place, 0)) }
            if (group.fragment === f && b.kind != BoxKind.INLINE && (b.isReplaced || b.control != null)) group.lines.add(Entry(f, x, y, place, 0))
            if (b.css.word(Q.OUTLINE_STYLE) != "none") group.outlines.add(Entry(f, x, y, place))
            if (f.children.isEmpty()) return
            val inside = inside(f, place, x, y)
            // Boxes in the flow of a transformed box can all share its perspective.
            for (i in f.children.indices.reversed()) { val c = f.children[i]; stack.add(Step(c.fragment, x + c.x, y + c.y, inside, group, if (b.kind == BoxKind.INLINE) s.lineBase else 0)) }
        }
        private fun contextAround(b: LayoutBox): Context? { var p = b.parent; while (p != null) { contexts[p]?.let { return it }; p = p.parent }; return null }

        private fun sticky(f: BoxFragment, p: Place, x: Int, y: Int): Place {
            val b = f.box; val s = b.css
            val piece = b.pieces.firstOrNull { it.fragment === f } ?: return p
            val holder = piece.parent?.fragment as? BoxFragment ?: return p
            val w = p.portWidth.toPx(); val h = p.portHeight.toPx()
            fun inset(id: Int, base: Double) = s[id].let { if (it == Keyword.AUTO) null else it.length(base) }
            val hx = x - piece.x; val hy = y - piece.y
            fun m(id: Int) = s[id].length(holder.paddingWidth.toPx())
            val ox = p.originX; val oy = p.originY
            fun at(v: Int, o: Int) = (v - o).toPx()
            val area = RoundRect(at(hx + holder.border.left + holder.padding.left, ox) + m(P.MARGIN_LEFT), at(hy + holder.border.top + holder.padding.top, oy) + m(P.MARGIN_TOP),
                at(hx + holder.width - holder.border.right - holder.padding.right, ox) - m(P.MARGIN_RIGHT), at(hy + holder.height - holder.border.bottom - holder.padding.bottom, oy) - m(P.MARGIN_BOTTOM))
            val r = StickyRule(p.scroller, w, h, RoundRect(at(x, ox), at(y, oy), at(x + f.width, ox), at(y + f.height, oy)), area, inset(P.TOP, h), inset(P.RIGHT, w), inset(P.BOTTOM, h), inset(P.LEFT, w), p.sticky)
            return Place(SpaceNode.Sticky(p.space, r), p.clip, p.scroller, ox, oy, p.portWidth, p.portHeight, r, p.perspective)
        }

        private fun clipProperty(f: BoxFragment, p: Place, x: Int, y: Int): Place {
            val v = f.box.css[Q.CLIP]
            if (v !is FunctionValue || !f.box.isOutOfFlow) return p
            val i = v.argument?.let { if (it is ListValue) it.items else listOf(it) } ?: return p
            if (i.size != 4) return p
            val l = x.toPx(); val t = y.toPx(); val r = l + f.width.toPx(); val b = t + f.height.toPx()
            fun e(k: Int, start: Double, other: Double) = if (i[k] == Keyword.AUTO) other else start + i[k].length(0.0)
            return cut(p, RoundRect(e(3, l, l), e(0, t, t), e(1, l, r), e(2, t, b)).let { RoundRect(it.left, it.top, maxOf(it.left, it.right), maxOf(it.top, it.bottom)) })
        }
        private fun cut(p: Place, f: Figure) = Place(p.space, ClipNode(p.clip, p.space, f), p.scroller, p.originX, p.originY, p.portWidth, p.portHeight, p.sticky, p.perspective)

        /** The place for the children of [f]: cut by it when it cuts, and moved when it scrolls. */
        private fun inside(f: BoxFragment, p: Place, x: Int, y: Int): Place {
            val b = f.box; val s = b.css
            var out = p
            if (p.perspective != null) out = Place(p.space, p.clip, p.scroller, p.originX, p.originY, p.portWidth, p.portHeight, p.sticky, null)
            if (b.kind == BoxKind.INLINE) return out
            val cutsX = b.clipsX || b.containsPaint; val cutsY = b.clipsY || b.containsPaint
            if (cutsX || cutsY) {
                val a = areas(f, x, y, null)
                var r = a.padding
                val margin = s[Q.CLIP_MARGIN]
                if (!b.scrolls && margin != Keyword.NONE && !(margin is Dimension && margin.value == 0.0)) {
                    val i = margin.spaceItems; val word = i.firstNotNullOfOrNull { (it as? Keyword)?.name }; val by = i.firstOrNull { it is Dimension }.length(0.0)
                    r = (if (word == "content-box") a.content else if (word == "border-box") a.border else a.padding).spread(by)
                }
                if (!cutsX) r = RoundRect(-1e7, r.top, 1e7, r.bottom) else if (!cutsY) r = RoundRect(r.left, -1e7, r.right, 1e7)
                out = cut(out, r)
            }
            if (b.scrolls) {
                val range = layout.scrollRange(b)
                val port = RoundRect((x + f.border.left).toPx(), (y + f.border.top).toPx(), (x + f.width - f.border.right).toPx(), (y + f.height - f.border.bottom).toPx())
                val n = SpaceNode.Scroll(out.space, b.element, b.scrollX.toPx(), b.scrollY.toPx(), range.x.toPx(), range.y.toPx(), (range.x + range.width).toPx(), (range.y + range.height).toPx(), port)
                out = Place(n, out.clip, n, x + f.border.left, y + f.border.top, f.paddingWidth, f.paddingHeight, null, null)
            }
            val v = s[Q.PERSPECTIVE]
            if (v is Dimension) {
                val o = s[Q.PERSPECTIVE_ORIGIN].spaceItems
                val ox = x.toPx() + o[0].length(f.width.toPx()); val oy = y.toPx() + o.getOrNull(1).length(f.height.toPx(), f.height.toPx() / 2)
                val m = Matrix.translate(ox, oy) * Matrix.perspective(v.value) * Matrix.translate(-ox, -oy)
                out = Place(out.space, out.clip, out.scroller, out.originX, out.originY, out.portWidth, out.portHeight, out.sticky, m)
            }
            return out
        }

        private fun effect(f: BoxFragment, p: Place, x: Int, y: Int, parent: EffectNode?): EffectNode? {
            val s = f.box.css
            val opacity = s.number(Q.OPACITY, 1.0).coerceIn(0.0, 1.0)
            val blend = BoxPainter.blendOf(s.word(Q.BLEND))
            val filters = svg.filters(s[Q.FILTER], s, RoundRect(x.toPx(), y.toPx(), (x + f.width).toPx(), (y + f.height).toPx()))
            val backdrop = svg.filters(s[Q.BACKDROP], s, RoundRect(x.toPx(), y.toPx(), (x + f.width).toPx(), (y + f.height).toPx()))
            var mask: MaskNode? = null
            if (s[Q.CLIP_PATH] != Keyword.NONE) {
                val a = areas(f, x, y, null)
                svg.clipPath(s[Q.CLIP_PATH], s, a, f.box.element)?.let { mask = it }
            }
            if (s[Q.MASK_IMAGE] != Keyword.NONE) mask = maskOf(s, areas(f, x, y, null), f.box.element, mask)
            val isIsolated = s.word(Q.ISOLATION) == "isolate" && hasBlend
            if (opacity == 1.0 && blend == KiteBlendMode.Normal && filters.isEmpty() && backdrop.isEmpty() && mask == null && !isIsolated) return parent
            return EffectNode(parent, p.space, if (filters.isEmpty() && backdrop.isEmpty()) null else p.clip, opacity, blend, filters, backdrop, if (backdrop.isEmpty()) null else areas(f, x, y, null).border, mask, f.box.element)
        }
        private val hasBlend: Boolean by lazy { orders.keys.any { it.css.word(Q.BLEND) != "normal" } }

        private fun maskOf(s: ComputedStyle, a: BoxPainter.Areas, e: KiteElement?, next: MaskNode?): MaskNode? {
            val list = s[Q.MASK_IMAGE].commaItems
            if (list.size == 1 && list[0] is UrlValue) svg.mask(list[0] as UrlValue, a.border, e)?.let { return MaskNode(it.chunks, it.isLuminance, next) }
            var isLuminance = false
            var node: MaskNode? = next
            val space = sink.space
            val own = ArrayList<List<Chunk>>()
            for (i in list.indices.reversed()) {
                if (list[i] == Keyword.NONE) continue
                val clipWord = (s[Q.MASK_CLIP].layer(i) as? Keyword)?.name ?: "border-box"
                val origin = a.of((s[Q.MASK_ORIGIN].layer(i) as? Keyword)?.name ?: "border-box"); val target = if (clipWord == "no-clip") RoundRect(-1e6, -1e6, 1e6, 1e6) else a.of(clipWord)
                val pos = s[Q.MASK_POSITION].layer(i).spaceItems
                val word = (s[Q.MASK_MODE].layer(i) as? Keyword)?.name
                if (word == "luminance") isLuminance = true
                val ink = boxes.image(list[i], s, pos[0], pos.getOrNull(1) ?: Percentage(50.0), s[Q.MASK_SIZE].layer(i), s[Q.MASK_REPEAT].layer(i), origin, target)
                val chunks = sink.take {
                    sink.at(space, null, null)
                    if (ink != null) { val c = ink.second; val r = if (c == null) target else RoundRect(maxOf(target.left, c.left), maxOf(target.top, c.top), minOf(target.right, c.right), minOf(target.bottom, c.bottom)); if (!r.isEmpty) sink.add(Item.Fill(r, ink.first)) }
                }
                val how = (s[Q.MASK_COMPOSITE].layer(i) as? Keyword)?.name ?: "add"
                if (how == "intersect" && own.isNotEmpty()) { node = MaskNode(own.flatten(), isLuminance, node); own.clear() }
                own.add(chunks)
            }
            return MaskNode(own.flatten(), isLuminance, node)
        }

        // ---- Drawing ----

        private suspend fun TreeLoop.draw(g: Group) {
            decoration(Entry(g.fragment, g.x, g.y, g.place), g.effect, g)
            val c = g.context
            if (g.owns) for (l in c.below.sortedWith(compareBy({ it.z }, { it.order }))) nest { draw(l.group) }
            for (e in g.blocks) decoration(e, g.effect, g)
            for (f in g.floats) nest { draw(f) }
            for (e in g.lines) {
                val inner = e.group
                if (inner != null) { nest { draw(inner) }; continue }
                sink.at(e.place.space, e.place.clip, g.effect)
                when (val f = e.fragment) {
                    is TextFragment -> text(f, e)
                    is BoxFragment -> if (f.box.kind == BoxKind.INLINE) decoration(e, g.effect, g) else content(f, e)
                    else -> Unit
                }
            }
            for (e in g.outlines) { val f = e.fragment as BoxFragment; if (isSeen(f.box.css)) { sink.at(e.place.space, e.place.clip, g.effect); val a = areas(f, e.x, e.y, null); boxes.outline(f.box.css, a.border) } }
            if (g.owns) {
                for (l in c.middle.sortedBy { it.order }) nest { draw(l.group) }
                for (l in c.above.sortedWith(compareBy({ it.z }, { it.order }))) nest { draw(l.group) }
            }
            checkpoint()
        }
        private fun isSeen(s: ComputedStyle) = s.word(P.VISIBILITY).let { it != "hidden" && it != "collapse" }

        private fun text(f: TextFragment, e: Entry) {
            val node = f.box.node as? KiteText
            val chosen = (if (node != null) source.selection(node) else if (f.box.pseudo == "control") closest(f.box)?.let { source.selection(it) } else null)?.let { f.part(it.first, it.last) }
            texts.text(f, e.x.toPx(), e.y.toPx(), e.lineBase.toPx(), chosen)
            if (f.css.word(Q.POINTER_EVENTS) == "none" || !isSeen(f.css) || f.width <= 0 && f.height <= 0) return
            hits.add(HitArea(node ?: closest(f.box) ?: return, RoundRect(e.x.toPx(), e.y.toPx(), (e.x + f.width).toPx(), (e.y + f.height).toPx()), e.place.space, e.place.clip, pseudo = pseudoOf(f.box)))
        }
        private fun closest(b: LayoutBox): KiteElement? { var p: LayoutBox? = b; while (p != null) { p.element?.let { return it }; p = p.parent }; return null }
        private fun pseudoOf(b: LayoutBox): String? { var p: LayoutBox? = b; while (p != null && p.node == null) { p.pseudo?.let { return it }; p = p.parent }; return null }

        /** The three boxes of [f] at a place, on whole pixels. */
        fun areas(f: BoxFragment, x: Int, y: Int, widths: DoubleArray?): BoxPainter.Areas {
            val s = f.box.css
            var l = sink.snap(x.toPx()); var t = sink.snap(y.toPx()); var r = sink.snap((x + f.width).toPx()); var b = sink.snap((y + f.height).toPx())
            if (f.extra is TableExtra) {
                // The captions stand outside of the borders of a table.
                val g = f.extra as TableExtra
                if (!f.box.direction.isVertical) { t = sink.snap((y + g.gridTop).toPx()); b = sink.snap((y + g.gridTop + g.gridHeight).toPx()) }
                else if (f.box.direction.mode.isFlippedBlocks) { r = sink.snap((x + f.width - g.gridTop).toPx()); l = sink.snap((x + f.width - g.gridTop - g.gridHeight).toPx()) }
                else { l = sink.snap((x + g.gridTop).toPx()); r = sink.snap((x + g.gridTop + g.gridHeight).toPx()) }
            }
            if (f.frameStart > 0) when (f.box.direction.blockStart) { 0 -> t = sink.snap((y + f.frameStart).toPx()); 1 -> r = sink.snap((x + f.width - f.frameStart).toPx()); 3 -> l = sink.snap((x + f.frameStart).toPx()); else -> b = sink.snap((y + f.height - f.frameStart).toPx()) }
            var radii = boxes.radii(s, r - l, b - t)
            if (radii != null && (!f.hasStart || !f.hasEnd) && s.word(Q.BREAK) != "clone") {
                // Only the first and the last part of a box have round corners.
                val d = f.box.direction
                val start = if (f.box.kind == BoxKind.INLINE) d.inlineStart else d.blockStart
                fun sharp(side: Int) { val c = when (side) { 0 -> intArrayOf(0, 1); 1 -> intArrayOf(1, 2); 2 -> intArrayOf(2, 3); else -> intArrayOf(3, 0) }; for (k in c) { radii!![k * 2] = 0.0; radii[k * 2 + 1] = 0.0 } }
                if (!f.hasStart) sharp(start); if (!f.hasEnd) sharp((start + 2) % 4)
            }
            val border = RoundRect(l, t, r, b, radii?.let { RoundRect.clean(it) }).fitted()
            val bw = widths ?: doubleArrayOf(f.border.top.toPx(), f.border.right.toPx(), f.border.bottom.toPx(), f.border.left.toPx())
            val padding = border.inset(bw[0], bw[1], bw[2], bw[3])
            val content = padding.inset(f.padding.top.toPx(), f.padding.right.toPx(), f.padding.bottom.toPx(), f.padding.left.toPx())
            return BoxPainter.Areas(border, padding, content)
        }

        private fun decoration(e: Entry, effect: EffectNode?, g: Group) {
            val f = e.fragment as BoxFragment
            val b = f.box; val s = b.css
            if (b.isAnonymous && b.pseudo == null && f.extra == null) return
            if (!isSeen(s)) return
            sink.at(e.place.space, e.place.clip, effect)
            val a = areas(f, e.x, e.y, null)
            val role = b.role
            if (role == Role.TABLE_CELL && s.word(Q.EMPTY_CELLS) == "hide" && f.children.isEmpty() && s.word(P.BORDER_COLLAPSE) != "collapse") return
            val isPart = role == Role.TABLE_ROW || role == Role.TABLE_ROW_GROUP || role == Role.TABLE_HEADER_GROUP || role == Role.TABLE_FOOTER_GROUP || role == Role.TABLE_COLUMN || role == Role.TABLE_COLUMN_GROUP
            if (b.element?.isHtml("option") == true && source.isSelected(b.element!!) && generateSequence(b.parent) { it.parent }.take(6).any { it.control?.type == "list" }) sink.add(Item.Fill(a.border, Ink.Flat(if (s.isDark) 0xFF545454.toInt() else 0xFFCECECE.toInt())))
            else if (controls.draws(b)) controls.frame(b, a, s)
            else {
                if (!isPart) boxes.shadows(s, a.border, a.padding, false)
                if (b !== canvasBox && boxes.hasBackground(s)) {
                    val fixed = if (s[Q.BACKGROUND_ATTACHMENT].commaItems.any { it.isKeyword("fixed") }) { followsWindow = true; window(e.place) } else null
                    val asText: ((Ink) -> Unit)? = if (s[Q.BACKGROUND_CLIP].commaItems.any { it.isKeyword("text") }) { ink -> letters(f, e.x, e.y, ink) } else null
                    if (isPart) cells(b, f, e) { boxes.background(s, a, null, fixed, asText) }
                    else {
                        // The parts of an inline box share one background that goes on from line to line.
                        val areas = if (b.kind == BoxKind.INLINE && b.pieces.size > 1 && s[Q.BACKGROUND_IMAGE] != Keyword.NONE && s.word(Q.BREAK) != "clone") spread(b, f, a) else a
                        boxes.background(s, areas, if (areas !== a) a.border else null, fixed, asText, local = local(b, f, a, e))
                    }
                }
                if (!isPart) {
                    boxes.shadows(s, a.border, a.padding, true)
                    val gap = f.legend; val clip = sink.clip
                    if (gap != null) sink.at(sink.space, ClipNode(clip, sink.space, PathFigure(KitePath.Builder().also { q ->
                        val lx = (e.x + gap.x).toPx(); val ly = (e.y + gap.y).toPx()
                        val o = a.border.inset(-1.0, -1.0, -1.0, -1.0)
                        RoundRect(o.left, o.top, o.right, o.bottom).addTo(q, false); RoundRect(maxOf(lx, o.left), maxOf(ly, o.top), minOf(lx + gap.fragment.width.toPx(), o.right), minOf(ly + gap.fragment.height.toPx(), o.bottom)).addTo(q, true)
                    }.build())), sink.effect)
                    if (!(b.isTableWithJoinedBorders) && !(role == Role.TABLE_CELL && s.word(P.BORDER_COLLAPSE) == "collapse")) boxes.border(if (b.element?.isHtml("hr") == true && s.word(P.BORDER_TOP_STYLE) == "inset" && s[Q.BORDER_COLORS[0]] == Keyword.CURRENT_COLOR) s.with(Q.BORDER_COLORS.associateWith { CssColor.rgb(0xFFEEEEEE.toInt()) }) else s, a.border, doubleArrayOf(f.border.top.toPx(), f.border.right.toPx(), f.border.bottom.toPx(), f.border.left.toPx()))
                    if (gap != null) sink.at(sink.space, clip, sink.effect)
                }
            }
            val x = f.extra
            if (x is ColumnRules) rules(f, x, e)
            if (x is TableExtra && b.isTableWithJoinedBorders) g.lines.add(0, Entry(f, e.x, e.y, e.place, JOINED))
            if (s.word(Q.POINTER_EVENTS) != "none") closestOf(b)?.let { hits.add(HitArea(it, a.border, e.place.space, e.place.clip, pseudo = b.pseudo)) }
        }
        /** The space of the content of a box that scrolls, when a background goes with it. */
        private fun local(b: LayoutBox, f: BoxFragment, a: BoxPainter.Areas, e: Entry): BoxPainter.Local? {
            if (!b.scrolls || b.css[Q.BACKGROUND_ATTACHMENT].commaItems.none { it.isKeyword("local") }) return null
            val space = inside(f, e.place, e.x, e.y).space ?: return null
            val r = layout.scrollRange(b); val p = a.padding
            val inner = RoundRect(p.left + minOf(0, r.x).toPx(), p.top + minOf(0, r.y).toPx(), p.right + maxOf(0, r.x + r.width).toPx(), p.bottom + maxOf(0, r.y + r.height).toPx())
            fun d(q: RoundRect, o: RoundRect, k: Double) = RoundRect(o.left + (q.left - p.left) * k, o.top + (q.top - p.top) * k, o.right + (q.right - p.right) * k, o.bottom + (q.bottom - p.bottom) * k)
            return BoxPainter.Local(space, BoxPainter.Areas(d(a.border, inner, 1.0), inner, d(a.content, inner, 1.0)))
        }
        private fun closestOf(b: LayoutBox): KiteNode? = b.element ?: if (b.pseudo != null) closest(b) else null

        /** Where the background of an inline box starts for this part, as if all parts stood in one line. */
        private fun spread(b: LayoutBox, f: BoxFragment, a: BoxPainter.Areas): BoxPainter.Areas {
            var before = 0; var all = 0; var isPast = false
            val vertical = b.direction.isVertical
            for (p in b.pieces) { if (p.fragment === f) isPast = true; val n = if (vertical) p.fragment.height else p.fragment.width; if (!isPast) before += n; all += n }
            fun wide(r: RoundRect) = if (vertical) RoundRect(r.left, a.border.top - before.toPx(), r.right, a.border.top - before.toPx() + all.toPx()) else RoundRect(a.border.left - before.toPx(), r.top, a.border.left - before.toPx() + all.toPx(), r.bottom)
            return BoxPainter.Areas(wide(a.border), wide(a.padding), wide(a.content))
        }
        /** Backgrounds of rows and columns show only behind their cells. */
        private fun cells(b: LayoutBox, f: BoxFragment, e: Entry, draw: () -> Unit) {
            val table = generateSequence(b.parent) { it.parent }.firstOrNull { it.firstFragment?.extra is TableExtra }
            val isOpen = table != null && !table.isTableWithJoinedBorders && (table.css[P.BORDER_SPACING].spaceItems.any { it.length(0.0) > 0 })
            if (!isOpen) { draw(); return }
            val list = ArrayList<Figure>()
            fun add(q: BoxFragment, x: Int, y: Int) { list.add(sink.snap(x.toPx(), y.toPx(), (x + q.width).toPx(), (y + q.height).toPx())) }
            if (b.role == Role.TABLE_ROW) for (c in f.children) { val q = c.fragment as? BoxFragment ?: continue; if (q.box.role == Role.TABLE_CELL) add(q, e.x + c.x, e.y + c.y) }
            else if (b.role == Role.TABLE_COLUMN || b.role == Role.TABLE_COLUMN_GROUP) {
                val t = table!!.pieces.firstOrNull() ?: return; val p = b.pieces.firstOrNull() ?: return
                val ox = e.x - p.x; val oy = e.y - p.y
                for (sec in t.fragment.children) { val sf = sec.fragment as? BoxFragment ?: continue; for (row in sf.children) for (c in row.fragment.children) { val q = c.fragment as? BoxFragment ?: continue; if (q.box.role != Role.TABLE_CELL) continue
                    val cx = ox + sec.x + row.x + c.x; val cy = oy + sec.y + row.y + c.y
                    if (cx >= e.x && cx < e.x + f.width) add(q, cx, cy) } }
            } else for (row in f.children) for (c in row.fragment.children) { val q = c.fragment as? BoxFragment ?: continue; if (q.box.role == Role.TABLE_CELL) add(q, e.x + row.x + c.x, e.y + row.y + c.y) }
            if (list.isEmpty()) return
            val clip = sink.clip
            sink.at(sink.space, ClipNode(clip, sink.space, list[0], list.drop(1)), sink.effect); draw(); sink.at(sink.space, clip, sink.effect)
        }
        /** All letters inside of a box, for a background that shows through them. */
        private fun letters(f: BoxFragment, x: Int, y: Int, ink: Ink) {
            class At(val f: Fragment, val x: Int, val y: Int, val base: Int)
            val stack = ArrayList<At>(); stack.add(At(f, x, y, y))
            while (stack.isNotEmpty()) {
                val a = stack.removeAt(stack.size - 1)
                if (a.f is TextFragment) texts.plain(a.f, a.x.toPx(), a.y.toPx(), a.base.toPx(), ink)
                else for (c in a.f.children) if ((c.fragment as? BoxFragment)?.box?.isOutOfFlow != true) stack.add(At(c.fragment, a.x + c.x, a.y + c.y, (a.f as? LineFragment)?.let { l -> if (layoutIsVertical(c.fragment)) a.x + l.width - l.baseline else a.y + l.baseline } ?: a.base))
            }
        }
        private fun rules(f: BoxFragment, r: ColumnRules, e: Entry) {
            val s = f.box.css
            val w = s.px(Q.RULE_WIDTH); val style = s.word(Q.RULE_STYLE)
            if (w <= 0 || style == "none" || style == "hidden") return
            val argb = s.color(Q.RULE_COLOR).argb
            val d = f.box.direction
            for (row in r.rows) for (i in 1 until row.count) {
                val inline = d.let { if (it.isVertical) f.border.top + f.padding.top else 0 } + (if (d.isVertical) 0 else if (d.isRtl) f.border.right + f.padding.right else f.border.left + f.padding.left) + i * r.width + (i - 1) * r.gap + r.gap / 2 - (w * 32).toInt()
                val x = d.x(inline, row.top, d.width((w * 64).toInt(), row.height), f.width); val y = d.y(inline, row.top, d.height((w * 64).toInt(), row.height), f.height)
                val box = sink.snap((e.x + x).toPx(), (e.y + y).toPx(), (e.x + x + d.width((w * 64).toInt(), row.height)).toPx(), (e.y + y + d.height((w * 64).toInt(), row.height)).toPx())
                val side = if (d.isVertical) 0 else 3
                boxes.sides(box, DoubleArray(4) { if (it == side) w else 0.0 }, Array(4) { style }, IntArray(4) { argb })
            }
        }
        private fun joined(f: BoxFragment, t: TableExtra, e: Entry) {
            val d = f.box.direction
            class Edge(val j: JoinedEdge, val row: Int, val column: Int, val isAcross: Boolean)
            val list = ArrayList<Edge>()
            val across = t.across ?: return; val along = t.along ?: return
            for ((r, line) in across.withIndex()) for ((c, j) in line.withIndex()) if (j != null && j.width > 0) list.add(Edge(j, r, c, true))
            for ((r, line) in along.withIndex()) for ((c, j) in line.withIndex()) if (j != null && j.width > 0) list.add(Edge(j, r, c, false))
            // Wider and stronger lines go over the others where they cross.
            for (x in list.sortedWith(compareBy({ it.j.width }, { it.j.rank }))) {
                val w = x.j.width
                val inline: Int; val block: Int; val iw: Int; val bh: Int
                if (x.isAcross) {
                    val before = maxOf(widthAt(along, x.row - 1, x.column), widthAt(along, x.row, x.column)); val after = maxOf(widthAt(along, x.row - 1, x.column + 1), widthAt(along, x.row, x.column + 1))
                    inline = t.columns[x.column] - before / 2; iw = t.columns[x.column + 1] + (after + 1) / 2 - inline; block = t.rows[x.row] - w / 2; bh = w
                } else {
                    val before = maxOf(widthAt(across, x.row, x.column - 1), widthAt(across, x.row, x.column)); val after = maxOf(widthAt(across, x.row + 1, x.column - 1), widthAt(across, x.row + 1, x.column))
                    block = t.rows[x.row] - before / 2; bh = t.rows[x.row + 1] + (after + 1) / 2 - block; inline = t.columns[x.column] - w / 2; iw = w
                }
                val pw = d.width(iw, bh); val ph = d.height(iw, bh)
                val px = e.x + d.x(inline, block, pw, f.width); val py = e.y + d.y(inline, block, ph, f.height)
                val box = sink.snap(px.toPx(), py.toPx(), (px + pw).toPx(), (py + ph).toPx())
                val side = if (x.isAcross != d.isVertical) 0 else 3
                val style = when (x.j.style) { "inset" -> "ridge"; "outset" -> "groove"; else -> x.j.style }
                val argb = x.j.source.color(Q.BORDER_COLORS[x.j.side]).argb
                boxes.sides(box, DoubleArray(4) { if (it == side) (if (side == 0) box.height else box.width) else 0.0 }, Array(4) { style }, IntArray(4) { argb })
            }
        }
        private fun widthAt(a: Array<Array<JoinedEdge?>>, r: Int, c: Int) = a.getOrNull(r)?.getOrNull(c)?.width ?: 0

        /** What stands in a box instead of children: a picture, a drawing, a control. */
        private fun content(f: BoxFragment, e: Entry) {
            val b = f.box; val s = b.css
            if (e.lineBase == JOINED && f.extra is TableExtra) { joined(f, f.extra as TableExtra, e); return }
            if (!isSeen(s)) return
            val a = areas(f, e.x, e.y, null)
            val el = b.element
            if (b.control != null) controls.content(b, a, s)
            if (b.pseudo == "symbol") { symbol(b, f, e, s); return }
            if (el == null) { b.css[P.CONTENT].let { v -> if (b.isReplaced && v != Keyword.NORMAL) source.picture(v)?.let { picture(it, a.content, s) } }; return }
            if (b.kind == BoxKind.SVG) { svg.root(el, a, s, hits, e.place.space, e.place.clip); return }
            if (!b.isReplaced || a.content.isEmpty) return
            if (source.isSlot(el)) { sink.add(Item.Slot(el, a.content)); return }
            if (el.isHtml("iframe") || el.isHtml("object") || el.isHtml("embed") || el.isHtml("frame")) {
                val frame = source.frame(el, a.content.width, a.content.height)
                if (frame != null) {
                    val chunks = (if (frame.background ushr 24 != 0 && !isClear(el)) listOf(Chunk(null, null, null, listOf(Item.Fill(RoundRect(0.0, 0.0, a.content.width, a.content.height), Ink.Flat(frame.background))))) else emptyList()) + frame.chunks
                    sink.add(Item.Image(VectorPicture(a.content.width, a.content.height, chunks), 0.0, 0.0, a.content.width, a.content.height, a.content, Scaling.SMOOTH)); return
                }
            }
            val v = s[P.CONTENT]
            val p = (if (v is UrlValue || v is FunctionValue) source.picture(v) else null) ?: source.picture(el)
            if (p != null) picture(p, a.content, s)
        }
        private fun isClear(e: KiteElement) = false

        /** The disc, the square or the triangle in front of a list item. */
        private fun symbol(b: LayoutBox, f: BoxFragment, e: Entry, s: ComputedStyle) {
            val x = e.x.toPx(); val y = e.y.toPx(); val w = f.width.toPx(); val h = f.height.toPx()
            val ink = Ink.Flat(s.color(P.COLOR).argb)
            if (b.text.startsWith("disclosure")) {
                val vertical = b.direction.isVertical; val size = minOf(w, h); val rtl = s.word(P.DIRECTION) == "rtl"
                val top = y + h - size
                val points = if ((b.text == "disclosure-open") != vertical) doubleArrayOf(0.0, 0.07, 0.5, 0.93, 1.0, 0.07) else if (rtl) doubleArrayOf(1.0, 0.0, 0.14, 0.5, 1.0, 1.0) else doubleArrayOf(0.0, 0.0, 0.86, 0.5, 0.0, 1.0)
                val p = KitePath.Builder()
                p.moveTo(x + points[0] * size, top + points[1] * size); p.lineTo(x + points[2] * size, top + points[3] * size); p.lineTo(x + points[4] * size, top + points[5] * size); p.close()
                sink.add(Item.Fill(PathFigure(p.build()), ink)); return
            }
            val vertical = b.direction.isVertical
            val size = floor((if (vertical) h else w) + 0.01) - 2; val a = floor((if (vertical) w else h) + 0.01)
            // Half of the free height of the letters, one and a half times, as Chrome puts it.
            val down = floor(3 * (a - floor(a * 2 / 3)) / 2)
            val left = sink.snap(if (vertical) x + down else x + 1); val top = sink.snap(if (vertical) y + 1 else y + down)
            val box = RoundRect(left, top, left + size, top + size)
            when (b.text) {
                "square" -> sink.add(Item.Fill(box, ink))
                "circle" -> sink.add(Item.Stroke(Shapes.ellipse(left + size / 2, top + size / 2, size / 2, size / 2).toPath(), StrokeStyle(1.0), ink))
                else -> sink.add(Item.Fill(Shapes.ellipse(left + size / 2, top + size / 2, size / 2, size / 2), ink))
            }
        }

        private fun picture(free: Picture, box: RoundRect, s: ComputedStyle) {
            val ratio = free.ratio
            var w = free.width; var h = free.height
            if (w <= 0 && h <= 0) { if (ratio == null) { w = box.width; h = box.height } else if (box.width / box.height > ratio) { h = box.height; w = h * ratio } else { w = box.width; h = w / ratio } }
            else if (w <= 0) w = if (ratio != null) h * ratio else box.width
            else if (h <= 0) h = if (ratio != null) w / ratio else box.height
            val fit = s.word(Q.OBJECT_FIT)
            var dw = box.width; var dh = box.height
            when (fit) {
                "contain", "scale-down" -> { var k = minOf(box.width / w, box.height / h); if (fit == "scale-down") k = minOf(k, s.zoom); dw = w * k; dh = h * k }
                "cover" -> { val k = maxOf(box.width / w, box.height / h); dw = w * k; dh = h * k }
                "none" -> { dw = w * s.zoom; dh = h * s.zoom }
            }
            val (px, py) = place(s[Q.OBJECT_POSITION], box.width - dw, box.height - dh)
            var x = box.left + px; var y = box.top + py
            // The part of the picture outside of the box is cut before it is drawn.
            if (dw <= 0 || dh <= 0) return
            val p = free.at(dw, dh)
            if (p !== free) { w = dw; h = dh }
            var sx = 0.0; var sy = 0.0; var sw = w; var sh = h
            if (x < box.left) { val c = (box.left - x) / dw * w; sx += c; sw -= c; x = box.left }; if (y < box.top) { val c = (box.top - y) / dh * h; sy += c; sh -= c; y = box.top }
            val r = x + sw / w * dw; if (r > box.right) sw -= (r - box.right) / dw * w
            val t = y + sh / h * dh; if (t > box.bottom) sh -= (t - box.bottom) / dh * h
            val to = RoundRect(x, y, x + sw / w * dw, y + sh / h * dh, null)
            if (to.isEmpty) return
            val round = box.radii
            val clip = sink.clip
            if (round != null) sink.at(sink.space, ClipNode(clip, sink.space, box), sink.effect)
            sink.add(Item.Image(p, sx, sy, sw, sh, to, boxes.scaling(s)))
            if (round != null) sink.at(sink.space, clip, sink.effect)
        }
    }

    private companion object {
        const val JOINED = Int.MIN_VALUE
        val WILL = setOf("transform", "opacity", "filter", "backdrop-filter", "perspective", "clip-path", "mask", "mask-image", "mix-blend-mode", "isolation", "z-index", "position", "translate", "rotate", "scale", "-webkit-transform", "-webkit-filter", "contain", "view-transition-name")
    }
}
