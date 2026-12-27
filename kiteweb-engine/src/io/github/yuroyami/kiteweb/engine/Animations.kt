@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.script.*
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** When an effect runs. Times are in milliseconds. */
internal class Timing {
    var delay = 0.0; var endDelay = 0.0; var fill = "auto"; var iterationStart = 0.0; var iterations = 1.0
    /** Null is `auto`. */
    var duration: Double? = null
    var direction = "normal"; var easing: Easing = Easing.LINEAR

    val length: Double get() = duration ?: 0.0
    val active: Double get() = if (length == 0.0 || iterations == 0.0) 0.0 else length * iterations
    val end: Double get() = max(0.0, delay + active + endDelay)
}

/** Where an effect is at one moment. */
internal class Place(val phase: Int, val activeTime: Double?, val progress: Double?, val iteration: Double?, val isBefore: Boolean)

/** One keyframe. The values are in [block] as a page wrote them, or in [ready] when they are computed. */
internal class Frame(var offset: Double?, val easing: Easing, val composite: String?, val block: DeclarationBlock?, val ready: Map<Any, Any>? = null) {
    var computed = 0.0
    /** The names and values that a script gave. */
    var texts: Map<String, String>? = null
}

internal class Effect(var target: KiteElement?, var pseudo: String?) {
    val timing = Timing()
    var frames: List<Frame> = emptyList()
    var composite = "replace"; var iterationComposite = "replace"
    var animation: Motion? = null
    private var madeFor: ComputedStyle? = null
    private var madeUnder: ComputedStyle? = null
    private var made: List<Map<Any, Any>>? = null
    fun forget() { made = null }

    /** The values of each frame for an element with the style [base]: by the id of a property, or by the name of a custom one. */
    fun values(tree: StyleTree, base: ComputedStyle): List<Map<Any, Any>> {
        val parent = target?.let { tree.data(it).above }
        made?.let { if (madeFor === base && madeUnder === parent) return it }
        madeFor = base; madeUnder = parent
        return frames.map { f ->
            f.ready ?: HashMap<Any, Any>().also { out ->
                val b = f.block!!
                if (b.size == 0) return@also
                val s = tree.keyframe(target!!, pseudo, b) ?: return@also
                for (d in b.declarations) {
                    if (d.isImportant) continue
                    val c = d.custom
                    if (c != null) s.custom[c]?.let { out[c] = it }
                    else { val id = Logical.physical(d.id, base.word(P.WRITING_MODE), base.isRtl); if (id !in FIXED) out[id] = s[id] }
                }
            }
        }.also { made = it }
    }

    fun at(local: Double?, rate: Double, fills: Boolean = false): Place {
        val t = timing
        if (local == null) return Place(IDLE, null, null, null, false)
        val before = max(min(t.delay, t.end), 0.0); val after = max(min(t.delay + t.active, t.end), 0.0)
        val phase = if (local < before || rate < 0 && local == before) BEFORE else if (local > after || rate >= 0 && local == after) AFTER else ACTIVE
        val fill = if (fills) "both" else if (t.fill == "auto") "none" else t.fill
        val active = when (phase) {
            BEFORE -> if (fill == "backwards" || fill == "both") max(local - t.delay, 0.0) else null
            ACTIVE -> local - t.delay
            else -> if (fill == "forwards" || fill == "both") max(min(local - t.delay, t.active), 0.0) else null
        } ?: return Place(phase, null, null, null, false)
        val overall = (if (t.length == 0.0) (if (phase == BEFORE) 0.0 else t.iterations) else active / t.length) + t.iterationStart
        var simple = if (overall.isInfinite()) t.iterationStart % 1.0 else overall % 1.0
        if (simple == 0.0 && (phase == ACTIVE || phase == AFTER) && active == t.active && t.iterations != 0.0) simple = 1.0
        val iteration = if (phase == AFTER && t.iterations.isInfinite()) Double.POSITIVE_INFINITY else if (simple == 1.0) floor(overall) - 1 else floor(overall)
        val isBack = when (t.direction) { "normal" -> false; "reverse" -> true; else -> { val d = if (t.direction == "alternate-reverse") iteration + 1 else iteration; !d.isInfinite() && d % 2 != 0.0 } }
        val directed = if (isBack) 1 - simple else simple
        val isBefore = !isBack && phase == BEFORE || isBack && phase == AFTER
        return Place(phase, active, t.easing.at(directed, isBefore), iteration, isBefore)
    }

    companion object {
        const val IDLE = 0; const val BEFORE = 1; const val ACTIVE = 2; const val AFTER = 3
        /** What describes animations cannot be animated. */
        val FIXED: Set<Int> by lazy { (0 until Properties.computedCount).filter { Properties[it].name.let { n -> n.startsWith("animation-") || n.startsWith("transition-") } }.toSet() }
    }
}

/** One animation: an effect with a clock. */
internal class Motion(val number: Int, val kind: Int) {
    var effect: Effect? = null
        set(v) { field?.animation = null; v?.animation?.let { if (it !== this) it.effect = null }; field = v; v?.animation = this }
    var id = ""
    var hasTimeline = true
    var start: Double? = null
    var hold: Double? = null
    var rate = 1.0
    var nextRate: Double? = null
    /** 0 nothing, 1 waits to play, 2 waits to pause. */
    var pending = 0
    var previous: Double? = null
    var replaceState = "active"
    var isDoneTold = false
    var order = 0L

    // CSS animations and transitions.
    var owner: KiteElement? = null; var ownerPseudo: String? = null
    var name = ""
    var rule: KeyframesRule? = null; var version = 0
    var index = 0
    var generation = 0L
    var key: Any = 0
    var from: Any? = null; var to: Any? = null
    var reversingStart: Any? = null; var shortening = 1.0
    /** What a script set stays when the style changes. */
    val fixed = HashSet<String>()
    var wasPaused = false
    /** The curve towards values that no keyframe names. */
    var usual: Easing = Easing.LINEAR
    var lastPhase = 0; var lastIteration = 0.0

    val rateNow: Double get() = nextRate ?: rate
    companion object { const val SCRIPT = 0; const val ANIMATION = 1; const val TRANSITION = 2 }
}

/** All animations of one document. */
internal class Animations(private val window: Window) : StyleAnimator {
    private val page get() = window.page
    private val tree get() = window.styles.tree

    /** What acts on one element or pseudo-element. */
    private class Target(val element: KiteElement, val pseudo: String?) {
        /** Those that an effect points at, in the order in which they count. */
        val all = ArrayList<Motion>()
        val css = ArrayList<Motion>()
        val transitions = HashMap<Any, Motion>()
        val finished = HashMap<Any, Any>()
        val isEmpty get() = all.isEmpty() && css.isEmpty() && transitions.isEmpty() && finished.isEmpty()
    }
    private val targets = HashMap<KiteElement, HashMap<String?, Target>>()
    val motions = HashMap<Int, Motion>()
    val effects = HashMap<Int, Effect>()
    private var last = 0
    private var orders = 0L
    private var generation = 0L
    /** Animations whose clock runs or that wait for it. */
    private val running = LinkedHashSet<Motion>()

    /** The time of `document.timeline`. */
    var now: Double = 0.0; private set
    private var hasTime = false
    /** The clock stands still between two frames. The first question starts it. */
    fun time(): Double { if (!hasTime) { hasTime = true; now = page.now() }; return now }

    /** Brings the style of [e] up to date, since that can start and end animations. */
    fun fresh(e: KiteElement, pseudo: String?) { val t = window.styles.ready(); if (pseudo == null) t.style(e) else t.pseudo(e, pseudo) }

    fun nextNumber() = ++last
    fun make(kind: Int): Motion = Motion(++last, kind).also { it.order = ++orders; motions[it.number] = it }

    private fun target(e: KiteElement, pseudo: String?) = targets.getOrPut(e) { HashMap() }.getOrPut(pseudo) { Target(e, pseudo) }
    private fun find(e: KiteElement, pseudo: String?) = targets[e]?.get(pseudo)
    private fun clean(t: Target) { if (t.isEmpty) targets[t.element]?.let { it.remove(t.pseudo); if (it.isEmpty()) targets.remove(t.element) } }

    // ---- The clock ----

    fun current(m: Motion): Double? {
        m.hold?.let { return it }
        val s = m.start
        if (!m.hasTimeline || s == null) return null
        return (time() - s) * m.rate
    }
    private fun end(m: Motion) = m.effect?.timing?.end ?: 0.0
    fun state(m: Motion): String {
        val t = current(m)
        if (t == null && m.start == null && m.pending == 0) return "idle"
        if (m.pending == 2 || m.start == null && m.pending != 1) return "paused"
        if (t != null && (m.rateNow > 0 && t >= end(m) || m.rateNow < 0 && t <= 0)) return "finished"
        return "running"
    }
    private fun previousTime(m: Motion) = m.previous

    fun updateFinished(m: Motion, didSeek: Boolean, isNow: Boolean = false) {
        val s = m.start; val e = end(m)
        val free = if (didSeek) current(m) else if (s != null && m.hasTimeline) (time() - s) * m.rate else current(m)
        if (free != null && s != null && m.pending == 0) {
            if (m.rate > 0 && free >= e) m.hold = if (didSeek) free else max(previousTime(m) ?: e, e)
            else if (m.rate < 0 && free <= 0) m.hold = if (didSeek) free else min(previousTime(m) ?: 0.0, 0.0)
            else if (m.rate != 0.0) { m.hold?.let { h -> if (didSeek) m.start = time() - h / m.rate }; m.hold = null }
        }
        m.previous = current(m)
        val isFinished = state(m) == "finished"
        if (isFinished && !m.isDoneTold) {
            m.isDoneTold = true
            tell(m, if (isNow) "finishNow" else "finish")
        }
        if (!isFinished && m.isDoneTold) { m.isDoneTold = false; tell(m, "again") }
        touch(m)
    }
    private var mayReplace = false
    /** Something about [m] changed that its element can show. */
    fun touch(m: Motion) {
        val s = state(m)
        if (m.pending != 0 || s == "running" && m.hasTimeline) running.add(m) else if (s == "paused" || s == "idle") running.remove(m)
        if (s == "finished") mayReplace = true
        if (m.kind != Motion.SCRIPT || m in running || mayReplace) page.loop.wantFrame()
        attach(m)
        m.effect?.target?.let { if (it.ownerDocument === window.document) tree.animationChanged(it) }
    }
    /** An animation acts on its element as long as it plays or fills. */
    private fun attach(m: Motion) {
        val e = m.effect; val el = e?.target
        val isRelevant = el != null && m.replaceState != "removed" && isInEffect(m)
        for (t in attached[m] ?: emptyList()) if (!isRelevant || t.element !== el || t.pseudo != e?.pseudo) { t.all.remove(m); tree.animationChanged(t.element); clean(t) }
        if (!isRelevant) { attached.remove(m); return }
        val t = target(el!!, e.pseudo)
        if (m !in t.all) { t.all.add(m); t.all.sortWith(ORDER) }
        attached[m] = listOf(t)
    }
    private val attached = HashMap<Motion, List<Target>>()
    private fun isInEffect(m: Motion): Boolean { val e = m.effect ?: return false; val t = current(m) ?: return false; val p = e.at(t, m.rate); return p.activeTime != null || isCurrent(m, p) }
    private fun isCurrent(m: Motion, p: Place): Boolean = state(m).let { it != "finished" && it != "idle" } && (p.phase == Effect.ACTIVE || p.phase == Effect.BEFORE && m.rate > 0 || p.phase == Effect.AFTER && m.rate < 0)
    fun isRelevant(m: Motion): Boolean { val e = m.effect ?: return false; val t = current(m) ?: return m.pending != 0; val p = e.at(t, m.rate); return m.replaceState != "removed" && (p.activeTime != null || isCurrent(m, p)) }

    // ---- What scripts do ----

    fun setCurrent(m: Motion, t: Double?) {
        if (t == null) { if (current(m) != null) throw ScriptError("TypeError", "currentTime may not be changed from resolved to unresolved"); return }
        silentlySet(m, t)
        if (m.pending == 2) { m.hold = t; applyRate(m); m.start = null; m.pending = 0; tell(m, "ready") }
        updateFinished(m, true)
    }
    private fun silentlySet(m: Motion, t: Double) {
        if (m.hold != null || m.start == null || !m.hasTimeline || m.rate == 0.0) m.hold = t else m.start = time() - t / m.rate
        if (!m.hasTimeline) m.start = null
        m.previous = null
    }
    private fun applyRate(m: Motion) { m.nextRate?.let { m.rate = it }; m.nextRate = null }
    fun setStart(m: Motion, t: Double?) {
        if (!m.hasTimeline && t != null) m.hold = null
        val was = current(m)
        applyRate(m)
        m.start = t
        if (t != null) { if (m.rate != 0.0) m.hold = null } else m.hold = was
        if (m.pending != 0) { m.pending = 0; tell(m, "ready") }
        updateFinished(m, true)
    }
    fun play(m: Motion, rewinds: Boolean = true) {
        val wasPausing = m.pending == 2
        var hasReady = m.pending != 0
        var seek: Double? = null
        val t = current(m); val e = end(m); val r = m.rateNow
        if (rewinds) {
            if (r >= 0 && (t == null || t < 0 || t >= e)) seek = 0.0
            else if (r < 0 && (t == null || t <= 0 || t > e)) { if (e.isInfinite()) throw ScriptError("InvalidStateError", "Cannot play reversed Animation with infinite target effect end."); seek = e }
            else if (r == 0.0 && t == null) seek = 0.0
        } else if (t == null) seek = if (r >= 0) 0.0 else e
        if (seek != null) { m.start = null; m.hold = seek }
        if (m.hold != null) m.start = null
        if (hasReady && m.pending != 0) { m.pending = 0 } else hasReady = false
        if (m.hold == null && seek == null && !wasPausing && m.nextRate == null) return
        if (!hasReady) tell(m, "wait")
        m.pending = 1
        running.add(m)
        updateFinished(m, false)
    }
    fun pause(m: Motion) {
        if (m.pending == 2 || state(m) == "paused") return
        val e = end(m)
        if (current(m) == null) { if (m.rate >= 0) m.hold = 0.0 else { if (e.isInfinite()) throw ScriptError("InvalidStateError", "Cannot pause reversed Animation with infinite target effect end."); m.hold = e } }
        if (m.pending == 1) m.pending = 0 else tell(m, "wait")
        m.pending = 2
        running.add(m)
        updateFinished(m, false)
    }
    fun finish(m: Motion) {
        val r = m.rateNow
        if (r == 0.0 || r > 0 && end(m).isInfinite()) throw ScriptError("InvalidStateError", if (r == 0.0) "Cannot finish Animation with a playbackRate of 0." else "Cannot finish Animation with an infinite target effect end.")
        applyRate(m)
        val limit = if (m.rate > 0) end(m) else 0.0
        silentlySet(m, limit)
        if (m.start == null && m.hasTimeline) m.start = time() - limit / m.rate
        if (m.pending == 2 && m.start != null) { m.hold = null; m.pending = 0; tell(m, "ready") }
        if (m.pending == 1 && m.start != null) { m.pending = 0; tell(m, "ready") }
        updateFinished(m, true, true)
    }
    fun cancel(m: Motion, isScript: Boolean = true) {
        val was = current(m)
        if (state(m) != "idle") {
            if (m.pending != 0) { m.pending = 0; applyRate(m); tell(m, "cancelReady") }
            tell(m, "cancel")
        }
        if (m.kind != Motion.SCRIPT) cssCancelled(m, was)
        m.hold = null; m.start = null; m.isDoneTold = false; m.previous = null
        running.remove(m)
        detach(m)
        if (isScript && m.kind == Motion.TRANSITION) m.owner?.let { o -> find(o, m.ownerPseudo)?.let { t -> if (t.transitions[m.key] === m) t.transitions.remove(m.key); clean(t) } }
    }
    private fun detach(m: Motion) { for (t in attached.remove(m) ?: emptyList()) { t.all.remove(m); tree.animationChanged(t.element); clean(t) } }
    fun setRate(m: Motion, r: Double) { m.nextRate = null; val t = current(m); m.rate = r; if (t != null) setCurrent(m, t) else touch(m) }
    fun updateRate(m: Motion, r: Double) {
        val was = state(m); val t = current(m)
        m.nextRate = r
        if (m.pending != 0) return
        when (was) {
            "idle", "paused" -> { applyRate(m); touch(m) }
            "finished" -> { m.start = if (r == 0.0) time() else t?.let { time() - it / r }; applyRate(m); updateFinished(m, false) }
            else -> play(m, false)
        }
    }
    fun reverse(m: Motion) {
        if (!m.hasTimeline) throw ScriptError("InvalidStateError", "Cannot reverse an animation with no active timeline")
        val was = m.nextRate
        m.nextRate = -m.rateNow
        try { play(m) } catch (e: ScriptError) { m.nextRate = was; throw e }
    }
    fun setTimeline(m: Motion, has: Boolean) {
        if (m.hasTimeline == has) return
        val t = current(m)
        m.hasTimeline = has
        if (m.start != null) m.hold = null
        if (!has && t != null && state(m) == "paused") m.hold = t
        updateFinished(m, false)
    }
    fun setEffect(m: Motion, e: Effect?) {
        if (m.effect === e) return
        val before = e?.animation
        detach(m)
        m.effect = e
        if (before != null && before !== m) updateFinished(before, false)
        updateFinished(m, false)
    }
    fun changed(e: Effect) { e.forget(); e.animation?.let { updateFinished(it, false) } }
    /** Free numbers of objects that no script holds. */
    fun drop(number: Int) { val m = motions[number] ?: run { effects.remove(number); return }; if (m !in running && m.kind == Motion.SCRIPT && attached[m] == null) motions.remove(number) }

    fun list(e: KiteElement?, pseudo: String?, isDeep: Boolean, root: KiteNode?): List<Motion> {
        // What the style starts must have started.
        if (e != null) tree.style(e)?.let { if (pseudo != null) tree.pseudo(e, pseudo) }
        window.styles.ready().update()
        if (e != null) for (n in PSEUDOS) tree.shownPseudo(e, n)
        val out = ArrayList<Motion>()
        for ((el, byPseudo) in targets) {
            if (!el.isConnected && e == null) continue
            val fits = if (e != null) el === e || isDeep && isInside(el, e) else root is KiteDocument && el.ownerDocument === root || root === el.root
            if (!fits) continue
            for ((p, t) in byPseudo) { if (el === e && !isDeep && p != pseudo || el === e && isDeep && pseudo != null && p != pseudo) continue; for (m in t.all) if (isRelevant(m)) out.add(m) }
        }
        for (m in running) if (m !in out && isRelevant(m)) m.effect?.target?.let { el -> if (if (e != null) (el === e && (isDeep || m.effect?.pseudo == pseudo) || isDeep && isInside(el, e)) else el.isConnected && (root is KiteDocument || el.root === root)) out.add(m) }
        return out.sortedWith(ORDER)
    }
    private fun isInside(x: KiteElement, e: KiteElement): Boolean { var n: KiteNode? = x; while (n != null) { if (n === e) return true; n = n.parent ?: (n as? KiteShadowRoot)?.host }; return false }

    // ---- The style asks ----

    override fun actsOn(e: KiteElement): Boolean = targets[e] != null
    override fun gone(e: KiteElement, pseudo: String) {
        val t = find(e, pseudo) ?: return
        for (m in t.css.toList() + t.transitions.values) cancel(m, false)
        t.css.clear(); t.transitions.clear(); t.finished.clear()
        clean(t)
    }
    override fun gone(e: KiteElement) {
        val all = targets[e] ?: return
        for (t in all.values.toList()) {
            for (m in t.css.toList() + t.transitions.values) cancel(m, false)
            t.css.clear(); t.transitions.clear(); t.finished.clear()
            clean(t)
        }
    }

    override fun styled(e: KiteElement, pseudo: String?, before: ComputedStyle?, base: ComputedStyle, isNew: Boolean): StyleOverlay? {
        var t = find(e, pseudo)
        if (t == null && !base.isAnimated) return null
        if (isNew) {
            if (t != null) for (m in t.all) if (m.kind != Motion.TRANSITION) m.effect?.forget()
            if (base.isAnimated || t != null && t.css.isNotEmpty()) { t = t ?: target(e, pseudo); declared(t, base) }
            val old = before ?: if (pseudo == null && base.isAnimated) tree.startingStyle(e) else null
            if (old != null && old !== base && (base.isAnimated || t != null)) { t = t ?: target(e, pseudo); transit(t, old, base) }
            // An element that is not shown has no animations, but `display` itself can hold it a little longer.
            if (t != null && base.word(P.DISPLAY) == "none" && (overlay(t, base)?.let { it.values[P.DISPLAY] ?: it.transitions[P.DISPLAY] } ?: base[P.DISPLAY]).isKeyword("none")) {
                for (m in t.css + t.transitions.values) cancel(m, false)
                t.css.clear(); t.transitions.clear()
            }
        }
        if (t == null) return null
        if (t.isEmpty) { clean(t); return null }
        return overlay(t, base)
    }

    /** Makes, changes and ends the animations that `animation-name` asks for. */
    private fun declared(t: Target, s: ComputedStyle) {
        val names = s[P.ANIMATION_NAME].commaItems
        val old = t.css.toMutableList()
        val new = ArrayList<Motion>()
        generation++
        for (i in names.indices.reversed()) {
            val n = names[i].let { if (it is StringValue) it.text else if (it is Ident) it.name else if (it is Keyword && it.name != "none") it.name else null } ?: continue
            val rule = tree.keyframes(t.element, n) ?: continue
            fun item(id: Int) = s[id].commaItems.let { it[i % it.size] }
            val known = old.indexOfLast { it.name == n }
            val m = if (known >= 0) old.removeAt(known) else make(Motion.ANIMATION).also { it.name = n; it.owner = t.element; it.ownerPseudo = t.pseudo; it.effect = Effect(t.element, t.pseudo); it.generation = generation }
            m.index = i
            val e = m.effect
            if (e != null) {
                val x = e.timing
                if ("timing" !in m.fixed) {
                    x.delay = time(item(P.ANIMATION_DELAY)); x.duration = item(P.ANIMATION_DURATION).let { if (it.isKeyword("auto")) 0.0 else time(it) }
                    x.iterations = item(P.ANIMATION_ITERATION_COUNT).let { if (it.isKeyword("infinite")) Double.POSITIVE_INFINITY else (it as? NumberValue)?.value ?: 1.0 }
                    x.direction = item(P.ANIMATION_DIRECTION).toString(); x.fill = item(P.ANIMATION_FILL_MODE).toString()
                }
                if ("composite" !in m.fixed) e.composite = item(P.ANIMATION_COMPOSITION).toString()
                val easing = Easing.of(item(P.ANIMATION_TIMING_FUNCTION))
                m.usual = easing
                val version = rule.rules.sumOf { ((it as? KeyframeRule)?.style?.version ?: 0) + 1 } * 31 + easing.toString().hashCode()
                if ("frames" !in m.fixed && (m.rule !== rule || m.version != version)) { m.rule = rule; m.version = version; e.frames = framesOf(rule, easing, s); e.forget() }
            }
            val isPaused = item(P.ANIMATION_PLAY_STATE).isKeyword("paused")
            if (known < 0) { m.wasPaused = isPaused; if (isPaused) pause(m) else play(m) }
            else {
                if (isPaused != m.wasPaused) { m.wasPaused = isPaused; if ("state" !in m.fixed) { if (isPaused) pause(m) else if (state(m) == "paused") play(m, false) } }
                updateFinished(m, false)
            }
            new.add(0, m)
        }
        for (m in old) cancel(m, false)
        t.css.clear(); t.css.addAll(new)
        t.all.sortWith(ORDER)
    }
    /** Writes what [m] shows now into the `style` attribute of its element. */
    fun commit(m: Motion) {
        val e = m.effect ?: return; val el = e.target ?: return
        if (e.pseudo != null || !el.isHtml && el.namespace != Namespaces.SVG && el.namespace != Namespaces.MATHML) throw ScriptError("NoModificationAllowedError", "The target has no style attribute.")
        val base = tree.style(el)?.let { tree.data(el).own } 
        if (base == null || !el.isConnected || !tree.data(el).isShown) throw ScriptError("InvalidStateError", "Target element is not rendered.")
        val out = HashMap<Any, Any>()
        for (x in (find(el, null)?.all?.toList() ?: emptyList()).let { if (m in it) it else it + m }) { val f = x.effect ?: continue; val p = f.at(current(x), x.rate, x === m); p.progress?.let { apply(f, it, p, base, out, out) }; if (x === m) break }
        val keys = e.values(tree, base).flatMap { it.keys }.toSet()
        val s = base.with(HashMap<Int, CssValue>().also { for ((k, v) in out) if (k is Int) it[k] = v as CssValue })
        val block = tree.inline(el)
        for (k in keys) { if (k is Int) block.setValue(Properties[k].name, Resolved.value(s, Properties[k].name)) else (out[k] as CustomValue?)?.let { block.setValue(k as String, it.text) } }
    }

    private fun time(v: CssValue): Double = (v as? Dimension)?.let { if (it.unit == "ms") it.value else it.value * 1000 } ?: 0.0

    private fun framesOf(rule: KeyframesRule, easing: Easing, s: ComputedStyle): List<Frame> {
        // Frames with the same place, curve and composite are one.
        class Key(val offset: Double, val easing: Easing, val composite: String?) 
        val out = ArrayList<Pair<Key, ArrayList<Declaration>>>()
        for (r in rule.rules) {
            if (r !is KeyframeRule) continue
            val own = r.style.declarations.lastOrNull { it.id == P.ANIMATION_TIMING_FUNCTION }?.value?.let { if (it is WideKeyword || it is TokenValue) null else Easing.of(it.commaItems[0]) } ?: easing
            val composite = r.style.declarations.lastOrNull { it.id == P.ANIMATION_COMPOSITION }?.value?.let { (it.commaItems[0] as? Keyword)?.name }
            val list = r.style.declarations.filter { !it.isImportant && it.id !in Effect.FIXED }
            for (k in r.offsets) {
                val at = out.firstOrNull { it.first.offset == k && it.first.easing.toString() == own.toString() && it.first.composite == composite }
                if (at == null) out.add(Key(k, own, composite) to ArrayList(list)) else at.second.addAll(list)
            }
        }
        return out.sortedBy { it.first.offset }.map { (k, l) -> Frame(k.offset, k.easing, k.composite, DeclarationBlock.of(l)).also { it.computed = k.offset } }
    }

    // ---- Transitions ----

    private fun transit(t: Target, old: ComputedStyle, new: ComputedStyle) {
        val names = new[P.TRANSITION_PROPERTY].commaItems
        fun item(id: Int, i: Int) = new[id].commaItems.let { it[i % it.size] }
        fun combined(i: Int) = max(time(item(P.TRANSITION_DURATION, i)), 0.0) + time(item(P.TRANSITION_DELAY, i))
        val byKey = HashMap<Any, Int>()
        val customs = LinkedHashSet<String>()
        for (i in names.indices) {
            val n = when (val x = names[i]) { is Ident -> x.name; is Keyword -> x.name; else -> continue }
            if (n == "none") continue
            if (n.startsWith("--")) { byKey[n] = i; customs.add(n); continue }
            if (n == "all") {
                for (id in 0 until Properties.computedCount) if (id !in Effect.FIXED) byKey[id] = i
                for (k in old.custom.keys + new.custom.keys) { byKey[k] = i; customs.add(k) }
                continue
            }
            val p = Properties[n.lowercaseAscii()] ?: continue
            for (id in p.longhands) byKey[Logical.physical(id, new.word(P.WRITING_MODE), new.isRtl)] = i
        }
        generation++
        for ((k, m) in t.transitions.entries.toList()) if (k !in byKey) { cancel(m, false); t.transitions.remove(k) }
        if (byKey.values.toSet().none { combined(it) > 0 } && t.transitions.isEmpty()) { t.finished.clear(); return }
        // Where an animation already sets the value, a transition would not be seen.
        var moved: Set<Any>? = null
        for ((k, i) in byKey.entries.sortedBy { if (it.key is Int) Properties[it.key as Int].name else it.key as String }) {
            val end: Any? = if (k is Int) new[k] else new.custom[k as String]
            val running = t.transitions[k]
            val done = t.finished[k]
            if (done != null && done != end) t.finished.remove(k)
            val start: Any? = if (running != null) sample(running, new) else if (k is Int) old[k] else old.custom[k as String]
            if (running == null) {
                if (start == null || end == null || start == end || done == end) continue
                val total = combined(i)
                if (total <= 0) continue
                if (moved == null) moved = t.all.filter { it.kind != Motion.TRANSITION }.flatMap { m -> m.effect?.let { e -> if (e.at(current(m), m.rate).progress != null) e.values(tree, new).flatMap { it.keys } else null } ?: emptyList() }.toSet()
                if (k in moved) continue
                if (!mixes(k, start, end, new) && !item(P.TRANSITION_BEHAVIOR, i).isKeyword("allow-discrete")) continue
                begin(t, k, start, end, start, 1.0, new, i, ::item)
                continue
            }
            if (running.to == end) continue
            t.transitions.remove(k)
            val isAllowed = end != null && start != null && (mixes(k, start, end, new) || item(P.TRANSITION_BEHAVIOR, i).isKeyword("allow-discrete"))
            if (start == end || !isAllowed || combined(i) <= 0) { cancel(running, false); continue }
            if (running.reversingStart == end) {
                val p = running.effect?.at(current(running), running.rate)?.progress ?: 0.0
                val s = min(1.0, abs(p * running.shortening + (1 - running.shortening)))
                val was = running.to!!
                cancel(running, false)
                begin(t, k, start!!, end!!, was, s, new, i, ::item)
            } else { cancel(running, false); begin(t, k, start!!, end!!, start, 1.0, new, i, ::item) }
        }
    }
    private fun mixes(k: Any, a: Any, b: Any, s: ComputedStyle): Boolean = if (k is Int) Interpolation.canMix(k, a as CssValue, b as CssValue, s) else tree.registration(k as String)?.let { Interpolation.between(it, a as CustomValue, b as CustomValue, 0.5, s) != null } == true
    private fun begin(t: Target, k: Any, a: Any, b: Any, reversing: Any, shortening: Double, s: ComputedStyle, i: Int, item: (Int, Int) -> CssValue) {
        val m = make(Motion.TRANSITION)
        m.owner = t.element; m.ownerPseudo = t.pseudo; m.key = k; m.from = a; m.to = b; m.reversingStart = reversing; m.shortening = shortening; m.generation = generation
        m.name = if (k is Int) Properties[k].name else k as String
        val e = Effect(t.element, t.pseudo)
        e.timing.fill = "backwards"
        val delay = time(item(P.TRANSITION_DELAY, i))
        e.timing.delay = if (delay < 0) delay * shortening else delay
        e.timing.duration = max(time(item(P.TRANSITION_DURATION, i)), 0.0) * shortening
        e.timing.easing = Easing.of(item(P.TRANSITION_TIMING_FUNCTION, i))
        e.frames = listOf(Frame(0.0, Easing.LINEAR, null, null, mapOf(k to a)), Frame(1.0, Easing.LINEAR, null, null, mapOf(k to b)).also { it.computed = 1.0 })
        m.effect = e
        t.transitions[k] = m
        play(m)
    }
    private fun sample(m: Motion, s: ComputedStyle): Any? { val e = m.effect ?: return m.to; val p = e.at(current(m), m.rate).progress ?: return m.to; return between(m.key, m.from!!, m.to!!, p, s) }

    // ---- The values of a moment ----

    private fun between(k: Any, a: Any, b: Any, t: Double, s: ComputedStyle): Any =
        if (k is Int) Interpolation.between(k, a as CssValue, b as CssValue, t, s) ?: Interpolation.step(k, a, b, t)
        else tree.registration(k as String)?.let { Interpolation.between(it, a as CustomValue, b as CustomValue, t, s) } ?: if (t < 0.5) a else b
    private fun sum(k: Any, under: Any, over: Any, accumulates: Boolean, s: ComputedStyle): Any =
        if (k is Int) Interpolation.sum(k, under as CssValue, over as CssValue, accumulates, s) else tree.registration(k as String)?.let { Interpolation.sum(it, under as CustomValue, over as CustomValue, accumulates, s) } ?: over

    private fun overlay(t: Target, base: ComputedStyle): StyleOverlay? {
        val out = HashMap<Any, Any>(); val top = HashMap<Any, Any>()
        for (m in t.all) {
            val e = m.effect ?: continue
            val p = e.at(current(m) ?: continue, m.rate)
            val progress = p.progress ?: continue
            apply(e, progress, p, base, if (m.kind == Motion.TRANSITION && t.transitions[m.key] === m) top else out, out)
        }
        for (k in out.keys) top.remove(k)
        if (out.isEmpty() && top.isEmpty()) return null
        fun ids(m: Map<Any, Any>): Map<Int, CssValue> = HashMap<Int, CssValue>().also { for ((k, v) in m) if (k is Int) it[k] = v as CssValue }
        fun names(m: Map<Any, Any>): Map<String, CustomValue> = HashMap<String, CustomValue>().also { for ((k, v) in m) if (k is String) it[k] = v as CustomValue }
        return StyleOverlay(ids(out), names(out), ids(top), names(top))
    }

    private fun apply(e: Effect, progress: Double, place: Place, base: ComputedStyle, out: HashMap<Any, Any>, below: Map<Any, Any>) {
        val values = e.values(tree, base)
        val keys = LinkedHashSet<Any>(); for (v in values) keys.addAll(v.keys)
        for (k in keys) {
            val under: Any = out[k] ?: below[k] ?: (if (k is Int) base[k] else base.custom[k as String]) ?: values.firstNotNullOf { it[k] }
            // The frames with this property, with the usual value at both ends when these are missing.
            class At(val offset: Double, val easing: Easing, val value: Any, val composite: String)
            val list = ArrayList<At>()
            for (i in values.indices) values[i][k]?.let { list.add(At(e.frames[i].computed, e.frames[i].easing, it, e.frames[i].composite ?: e.composite)) }
            if (list.isEmpty()) continue
            val easing = if (e.animation?.kind == Motion.ANIMATION) (e.animation?.usual ?: Easing.LINEAR) else Easing.LINEAR
            if (list[0].offset != 0.0) list.add(0, At(0.0, easing, under, "replace"))
            if (list.last().offset != 1.0) list.add(At(1.0, easing, under, "replace"))
            fun value(a: At): Any {
                var v = a.value
                if (a.composite != "replace") v = sum(k, under, v, a.composite == "accumulate", base)
                return v
            }
            val a: At; val b: At
            if (progress < 0 && list.count { it.offset == 0.0 } > 1) { out[k] = value(list[0]); continue }
            if (progress >= 1 && list.count { it.offset == 1.0 } > 1) { out[k] = value(list.last()); continue }
            var i = list.indexOfLast { it.offset <= progress && it.offset < 1 }
            if (i < 0) i = list.indexOfLast { it.offset == 0.0 }
            a = list[i]; b = list[i + 1]
            val local = if (b.offset == a.offset) 0.0 else (progress - a.offset) / (b.offset - a.offset)
            var r = between(k, value(a), value(b), a.easing.at(local, place.isBefore), base)
            if (e.iterationComposite == "accumulate" && (place.iteration ?: 0.0) > 0) { val end = value(list.last()); for (n in 0 until min(place.iteration!!.toInt(), 1000)) r = sum(k, end, r, true, base) }
            out[k] = r
        }
    }

    // ---- Frames and events ----

    private class Told(val m: Motion, val name: String, val elapsed: Double, val at: Double, val order: Int)
    private val events = ArrayList<Told>()

    /** One frame at [time]: moves the clocks, tells the promises and fires what happened. */
    fun frame(time: Double) {
        hasTime = true
        now = max(now, time)
        if (running.isEmpty() && events.isEmpty() && !hasPlayback && !mayReplace) return
        for (m in running.toList()) {
            if (m !in running) continue
            if (m.pending == 1 && m.hasTimeline) {
                m.pending = 0
                if (m.hold != null) { applyRate(m); if (m.rate == 0.0) m.start = now else { m.start = now - m.hold!! / m.rate; m.hold = null } }
                else if (m.start != null && m.nextRate != null) { val t = (now - m.start!!) * m.rate; applyRate(m); if (m.rate == 0.0) { m.hold = t; m.start = now } else m.start = now - t / m.rate }
                tell(m, "ready")
            } else if (m.pending == 2) {
                m.pending = 0
                if (m.start != null && m.hold == null) m.hold = (now - m.start!!) * m.rate
                applyRate(m); m.start = null
                tell(m, "ready")
            }
            updateFinished(m, false)
            css(m)
            if (state(m) == "finished") {
                running.remove(m)
                if (m.kind == Motion.TRANSITION) m.owner?.let { o -> find(o, m.ownerPseudo)?.let { t -> if (t.transitions[m.key] === m) { t.transitions.remove(m.key); t.finished[m.key] = m.to!! } } }
            }
        }
        if (mayReplace) { mayReplace = false; replace() }
        flush()
        if (running.isNotEmpty()) page.loop.wantFrame()
    }

    /** An animation that fills for ever under a newer one with the same properties is not needed. */
    private fun replace() {
        for (byPseudo in targets.values.toList()) for (t in byPseudo.values.toList()) {
            if (t.all.size < 2) continue
            val covered = HashSet<Any>()
            for (m in t.all.toList().asReversed()) {
                val e = m.effect ?: continue
                val s = tree.data(t.element).style ?: continue
                val keys = e.values(tree, s).flatMap { it.keys }.toSet()
                val isDone = state(m) == "finished" && m.hasTimeline
                if (isDone && m.kind == Motion.SCRIPT && m.replaceState == "active" && keys.isNotEmpty() && covered.containsAll(keys)) { m.replaceState = "removed"; tell(m, "remove"); detach(m); continue }
                if (isDone) covered.addAll(keys)
            }
        }
    }

    /** The events of CSS animations and transitions, by the phases that were passed. */
    private fun css(m: Motion) {
        if (m.kind == Motion.SCRIPT) return
        val e = m.effect ?: return
        val x = e.timing
        val p = e.at(current(m), m.rate)
        val was = m.lastPhase; val phase = p.phase
        // The iteration counts also where nothing fills.
        val iteration = if (phase == Effect.ACTIVE) p.iteration ?: 0.0 else m.lastIteration
        val start = max(min(-x.delay, x.active), 0.0); val end = max(min(x.end - x.delay, x.active), 0.0)
        fun at(local: Double) = (m.start ?: now) + (if (m.rate != 0.0) local / m.rate else 0.0)
        fun put(name: String, elapsed: Double, local: Double) { events.add(Told(m, name, elapsed / 1000, at(local), events.size)) }
        if (m.kind == Motion.ANIMATION) {
            val isEarly = was == Effect.IDLE || was == Effect.BEFORE
            if (isEarly && phase == Effect.ACTIVE) put("animationstart", start, x.delay + start)
            else if (isEarly && phase == Effect.AFTER) { put("animationstart", start, x.delay + start); put("animationend", end, x.delay + end) }
            else if (was == Effect.ACTIVE && phase == Effect.BEFORE) put("animationend", start, x.delay + start)
            else if (was == Effect.ACTIVE && phase == Effect.ACTIVE && iteration != m.lastIteration) { val b = if (iteration > m.lastIteration) iteration else iteration + 1; put("animationiteration", (b - x.iterationStart) * x.length, x.delay + (b - x.iterationStart) * x.length) }
            else if (was == Effect.ACTIVE && phase == Effect.AFTER) put("animationend", end, x.delay + end)
            else if (was == Effect.AFTER && phase == Effect.ACTIVE) put("animationstart", end, x.delay + end)
            else if (was == Effect.AFTER && phase == Effect.BEFORE) { put("animationstart", end, x.delay + end); put("animationend", start, x.delay + start) }
        } else {
            if (was == Effect.IDLE && phase != Effect.IDLE) put("transitionrun", start, min(0.0, x.delay))
            if ((was == Effect.IDLE || was == Effect.BEFORE) && (phase == Effect.ACTIVE || phase == Effect.AFTER)) put("transitionstart", start, x.delay + start)
            if (was != Effect.AFTER && phase == Effect.AFTER) put("transitionend", end, x.delay + end)
            if (was == Effect.ACTIVE && phase == Effect.BEFORE) put("transitionend", start, x.delay + start)
            if (was == Effect.AFTER && phase == Effect.ACTIVE) put("transitionstart", end, x.delay + end)
            if (was == Effect.AFTER && phase == Effect.BEFORE) { put("transitionstart", end, x.delay + end); put("transitionend", start, x.delay + start) }
        }
        m.lastPhase = phase; m.lastIteration = iteration
    }
    private fun cssCancelled(m: Motion, time: Double?) {
        if (m.lastPhase != Effect.IDLE && m.lastPhase != Effect.AFTER) {
            val x = m.effect?.timing
            val t = if (x == null || time == null) 0.0 else max(0.0, min(time - x.delay, x.active))
            events.add(Told(m, if (m.kind == Motion.ANIMATION) "animationcancel" else "transitioncancel", t / 1000, Double.NEGATIVE_INFINITY, events.size))
            page.loop.wantFrame()
        }
        m.lastPhase = Effect.IDLE; m.lastIteration = 0.0
    }

    /** Messages for the objects of scripts wait until no style is computed. */
    private val waiting = ArrayList<Pair<Motion, String>>()
    private var isPosted = false
    private fun tell(m: Motion, what: String) {
        if (window.realm < 0) return
        waiting.add(m to what)
        if (!isPosted) { isPosted = true; page.soon { isPosted = false; flushPromises() } }
    }
    fun flushPromises() { while (waiting.isNotEmpty()) news()?.let { window.call("motionTold", it) } }
    /** What the objects of scripts do not know yet. */
    fun news(): ScriptJson? {
            if (waiting.isEmpty()) return null
            val list = waiting.toList(); waiting.clear()
            if (list.any { it.second in PLAYBACK }) { hasPlayback = true; page.loop.wantFrame() }
            return ScriptJson(list.joinToString(",", "[", "]") { (m, w) -> "[${m.number},\"$w\",${m.kind},${current(m) ?: "null"},${if (m.hasTimeline) time() else "null"}]" })
    }
    private var hasPlayback = false
    private fun flush() {
        flushPromises()
        if (events.isEmpty()) { if (hasPlayback) { hasPlayback = false; window.call("motionEvents") }; return }
        val list = events.sortedWith(Comparator { a, b -> var c = a.at.compareTo(b.at); if (c == 0) c = ORDER.compare(a.m, b.m); if (c == 0) c = a.order.compareTo(b.order); c })
        events.clear()
        for (t in list) {
            val target = t.m.owner ?: continue
            if (window.isClosed) return
            val old = OLD[t.name]
            if (t.name !in window.heard && (old == null || old !in window.heard) && !window.hears(t.name) && (old == null || !window.hears(old))) continue
            window.call("motionEvent", target, t.name, t.m.number, t.m.name, t.elapsed, t.m.ownerPseudo?.let { "::$it" } ?: "", t.m.kind)
        }
        if (hasPlayback) { hasPlayback = false; window.call("motionEvents") }
    }

    companion object {
        private val OLD = mapOf("animationstart" to "webkitAnimationStart", "animationend" to "webkitAnimationEnd", "animationiteration" to "webkitAnimationIteration", "transitionend" to "webkitTransitionEnd")
        private val PLAYBACK = setOf("finish", "finishNow", "cancel", "remove")
        val PSEUDOS = listOf("before", "after", "marker")
        /** Transitions come first, then the animations of style sheets, then those of scripts. */
        val ORDER = Comparator<Motion> { a, b ->
            fun level(m: Motion) = if (m.owner == null) 2 else if (m.kind == Motion.TRANSITION) 0 else if (m.kind == Motion.ANIMATION) 1 else 2
            var c = level(a).compareTo(level(b))
            if (c == 0 && level(a) < 2) {
                if (a.owner !== b.owner) c = before(a.owner!!, b.owner!!)
                if (c == 0) c = place(a.ownerPseudo).compareTo(place(b.ownerPseudo))
                if (c == 0) c = if (level(a) == 0) (a.generation.compareTo(b.generation)).let { if (it == 0) a.name.compareTo(b.name) else it } else a.index.compareTo(b.index)
            }
            if (c == 0) a.order.compareTo(b.order) else c
        }
        private fun place(p: String?) = when (p) { null -> 0; "marker" -> 1; "before" -> 2; "after" -> 4; else -> 3 }
        private fun before(a: KiteElement, b: KiteElement): Int { if (!a.isConnected || !b.isConnected) return 0; return if (a.comparePosition(b)) -1 else 1 }
        /** Whether this stands before [other] in the document. */
        private fun KiteElement.comparePosition(other: KiteElement): Boolean {
            fun chain(n: KiteNode): List<KiteNode> { val l = ArrayList<KiteNode>(); var x: KiteNode? = n; while (x != null) { l.add(x); x = x.parent ?: (x as? KiteShadowRoot)?.host }; return l.asReversed() }
            val x = chain(this); val y = chain(other)
            var i = 0
            while (i < x.size && i < y.size && x[i] === y[i]) i++
            if (i >= x.size) return true
            if (i >= y.size) return false
            var n: KiteNode? = x[i]; while (n != null) { if (n === y[i]) return true; n = n.nextSibling }
            return false
        }
    }
}
