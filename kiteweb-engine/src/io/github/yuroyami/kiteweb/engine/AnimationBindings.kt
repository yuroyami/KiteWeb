@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.*
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.script.*

private fun number(v: Double?) = if (v == null) "null" else if (v.isInfinite()) (if (v > 0) "1e999" else "-1e999") else v.toString()

private val UNMOVED = setOf("contain", "direction", "text-combine-upright", "text-orientation", "unicode-bidi", "will-change", "writing-mode")

/** What the animation classes in `web.js` ask. They know animations and effects by number. */
internal fun Behaviours.animations() {
    fun Window.motion(c: CallFrame) = animations.motions[c.int(0)] ?: throw ScriptError("InvalidStateError", "The animation is gone.")
    fun Window.effect(c: CallFrame) = animations.effects[c.int(0)] ?: throw ScriptError("InvalidStateError", "The effect is gone.")
    fun Window.numberOf(e: Effect): Int = animations.effects.entries.firstOrNull { it.value === e }?.key ?: animations.nextNumber().also { animations.effects[it] = e }

    on<Internals>("KiteInternals.motionTime") { _, _ -> animations.time() }
    on<Internals>("KiteInternals.motionMake") { _, c -> animations.make(Motion.SCRIPT).also { it.hasTimeline = c.flag(0) }.number }
    on<Internals>("KiteInternals.motionDrop") { _, c -> animations.drop(c.int(0)); Undefined }
    on<Internals>("KiteInternals.motionCommit") { _, c -> animations.commit(motion(c)); Undefined }
    on<Internals>("KiteInternals.motionRead") { _, c ->
        val m = motion(c); val a = animations
        // A style that nobody asked for yet can change the animation.
        if (m.kind != Motion.SCRIPT) m.owner?.let { e -> a.fresh(e, m.ownerPseudo) }
        when (c.text(1)) {
            "currentTime" -> a.current(m); "startTime" -> m.start; "playState" -> a.state(m); "pending" -> m.pending != 0; "playbackRate" -> m.rate; "replaceState" -> m.replaceState; "id" -> m.id
            "effect" -> m.effect?.let { numberOf(it) }; "timeline" -> m.hasTimeline; "name" -> m.name; "kind" -> m.kind; else -> null
        }
    }
    on<Internals>("KiteInternals.motionDo") { _, c ->
        val m = motion(c); val a = animations; val name = c.text(1)
        val v = c.any(2); val n = (v as? Number)?.toDouble()
        if (m.kind != Motion.SCRIPT) { m.owner?.let { e -> a.fresh(e, m.ownerPseudo) }; if (name in listOf("play", "pause", "cancel", "finish", "reverse", "startTime")) m.fixed.add("state") }
        when (name) {
            "play" -> a.play(m); "pause" -> a.pause(m); "finish" -> a.finish(m); "cancel" -> a.cancel(m); "reverse" -> a.reverse(m)
            "currentTime" -> a.setCurrent(m, n); "startTime" -> a.setStart(m, n); "playbackRate" -> a.setRate(m, n!!); "updateRate" -> a.updateRate(m, n!!)
            "id" -> m.id = v.toString(); "timeline" -> a.setTimeline(m, v == true); "effect" -> a.setEffect(m, n?.let { a.effects[it.toInt()] })
            "persist" -> if (m.replaceState != "persisted") { m.replaceState = "persisted"; a.touch(m) }
        }
        a.news() ?: Undefined
    }
    on<Internals>("KiteInternals.motionNews") { _, _ -> animations.news() ?: Undefined }
    on<Internals>("KiteInternals.motionList") { _, c ->
        val e = if (c.isNull(0)) null else page.objectAt(c.host(0)) as KiteElement
        val how = if (c.isNull(1)) null else c.text(1)
        val pseudo = how?.substringBefore(' ')?.takeIf { it.isNotEmpty() }
        animations.list(e, pseudo, how?.endsWith(" deep") == true, page.objectAt(c.host(2)) as KiteNode).map { it.number }
    }

    on<Internals>("KiteInternals.effectMake") { _, _ -> val n = animations.nextNumber(); animations.effects[n] = Effect(null, null); n }
    on<Internals>("KiteInternals.effectTarget") { _, c -> effect(c).target }
    on<Internals>("KiteInternals.effectAim") { _, c ->
        val e = effect(c)
        val target = if (c.isNull(1)) null else page.objectAt(c.host(1)) as KiteElement
        // An effect that leaves its element leaves it unchanged behind.
        e.animation?.let { m -> val x = e.target; e.target = null; animations.changed(e); e.target = x }
        e.target = target; e.pseudo = if (c.isNull(2)) null else c.text(2)
        animations.changed(e); Undefined
    }
    on<Internals>("KiteInternals.effectPseudo") { _, c ->
        // The usual name of a pseudo-element, or nothing when there is none like this.
        val t = c.text(0)
        if (!t.startsWith(":") ) null else if (t in listOf(":before", ":after", ":first-line", ":first-letter")) t.drop(1)
        else if (!t.startsWith("::")) null else selectors(t)?.selectors?.singleOrNull()?.takeIf { it.pseudoElement != null && it.compounds.size == 1 && it.compounds[0].parts.isEmpty() && it.pseudoStates.isEmpty() }?.let { s -> s.pseudoElement!! + (s.pseudoArgumentText?.let { "($it)" } ?: "") }
    }
    on<Internals>("KiteInternals.effectRead") { _, c ->
        val e = effect(c); val t = e.timing
        e.animation?.let { m -> if (m.kind != Motion.SCRIPT) m.owner?.let { animations.fresh(it, m.ownerPseudo) } }
        when (c.text(1)) {
            "composite" -> e.composite; "iterationComposite" -> e.iterationComposite; "pseudo" -> e.pseudo?.let { "::$it" }
            "timing" -> ScriptJson("""{"delay":${number(t.delay)},"direction":"${t.direction}","duration":${t.duration?.let { number(it) } ?: "\"auto\""},"easing":${json(t.easing.toString())},"endDelay":${number(t.endDelay)},"fill":"${t.fill}","iterationStart":${number(t.iterationStart)},"iterations":${number(t.iterations)}}""")
            "computed" -> {
                val local = e.animation?.let { animations.current(it) }
                val p = e.at(local, e.animation?.rate ?: 1.0)
                ScriptJson("""{"activeDuration":${number(t.active)},"currentIteration":${number(p.iteration)},"startTime":0,"delay":${number(t.delay)},"direction":"${t.direction}","duration":${number(t.length)},"easing":${json(t.easing.toString())},"endDelay":${number(t.endDelay)},"endTime":${number(t.end)},"fill":"${if (t.fill == "auto") "none" else t.fill}","iterationStart":${number(t.iterationStart)},"iterations":${number(t.iterations)},"localTime":${number(local)},"progress":${number(p.progress)}}""")
            }
            else -> null
        }
    }
    on<Internals>("KiteInternals.effectWrite") { _, c -> val e = effect(c); val (k, v) = c.text(1).split('='); if (k == "composite") e.composite = v else e.iterationComposite = v; e.animation?.fixed?.add(k); animations.changed(e); Undefined }
    on<Internals>("KiteInternals.motionEasing") { _, c -> Easing.parse(c.text(0))?.toString() }
    // The names out of a list, with commas, that are properties which animations can change.
    on<Internals>("KiteInternals.motionNames") { _, c -> c.text(0).split(',').filter { n -> n.startsWith("--") && n.length > 2 || Properties[n]?.let { p -> (p.name == n || n.startsWith("-webkit-") ) && p.name !in UNMOVED && p.longhands.none { it in Effect.FIXED } } == true } }
    // Name and value by turns.
    on<Internals>("KiteInternals.effectTiming") { _, c ->
        val e = effect(c); val t = e.timing; val l = c.text(1).split('\u0000')
        for (i in 0 until l.size - 1 step 2) { val v = l[i + 1]; fun d() = if (v == "Infinity") Double.POSITIVE_INFINITY else v.toDouble()
            when (l[i]) { "delay" -> t.delay = d(); "endDelay" -> t.endDelay = d(); "fill" -> t.fill = v; "iterationStart" -> t.iterationStart = d(); "iterations" -> t.iterations = d(); "duration" -> t.duration = if (v == "auto") null else d(); "direction" -> t.direction = v; "easing" -> t.easing = Easing.parse(v)!! } }
        e.animation?.fixed?.add("timing")
        animations.changed(e); Undefined
    }
    on<Internals>("KiteInternals.effectFrames") { _, c ->
        val e = effect(c)
        val style = e.target?.let { t -> styles.ready().let { tree -> tree.style(t)?.let { if (e.pseudo == null) tree.data(t).own else tree.pseudo(t, e.pseudo!!) } } }
        val isCss = e.frames.any { it.texts == null }
        val s = StringBuilder("[")
        val values = if (isCss && style != null) e.values(styles.tree, style) else null
        fun one(offset: Double?, computed: Double, easing: String, composite: String?, texts: Map<String, String>) {
            if (s.length > 1) s.append(',')
            s.append("[${number(offset)},$computed,${json(easing)},${json(composite ?: "auto")},{${texts.entries.joinToString(",") { "${json(it.key)}:${json(it.value)}" }}}]")
        }
        fun text(k: Any, v: Any) = if (k is Int) Resolved.value(style!!.with(mapOf(k to v as CssValue)), Properties[k].name) else (v as CustomValue).text
        fun name(k: Any) = if (k is Int) Properties[k].name else k as String
        if (values == null) for (f in e.frames) one(f.offset, f.computed, f.easing.toString(), f.composite, f.texts ?: f.block?.declarations?.associate { it.name to it.value.toString() } ?: emptyMap())
        else {
            val all = LinkedHashSet<Any>(); for (v in values) all.addAll(v.keys)
            fun usual(at: Double): Map<String, String> = all.filter { k -> e.frames.indices.none { e.frames[it].computed == at && k in values[it] } }.associate { k -> name(k) to text(k, if (k is Int) style!![k] else style!!.custom[k as String] ?: CustomValue(emptyList(), "")) }
            val first = usual(0.0); val last = usual(1.0)
            val easing = (e.animation?.usual ?: Easing.LINEAR).toString()
            var isFirstDone = first.isEmpty(); var isLastDone = last.isEmpty()
            val list = ArrayList<Pair<Frame?, Map<String, String>>>()
            for (i in e.frames.indices) list.add(e.frames[i] to values[i].entries.associate { (k, v) -> name(k) to text(k, v) })
            if (!isFirstDone) { val i = list.indexOfFirst { it.first!!.computed == 0.0 && it.first!!.easing.toString() == easing && (it.first!!.composite ?: "replace") == "replace" }; if (i >= 0) { list[i] = list[i].first to list[i].second + first; isFirstDone = true } }
            if (!isLastDone) { val i = list.indexOfLast { it.first!!.computed == 1.0 && it.first!!.easing.toString() == easing && (it.first!!.composite ?: "replace") == "replace" }; if (i >= 0) { list[i] = list[i].first to list[i].second + last; isLastDone = true } }
            if (!isFirstDone) one(0.0, 0.0, easing, "replace", first)
            for ((f, t) in list) one(f!!.offset ?: f.computed, f.computed, f.easing.toString(), f.composite, t)
            if (!isLastDone) one(1.0, 1.0, easing, "replace", last)
        }
        ScriptJson(s.append(']').toString())
    }
    // The frames as texts: place, curve, composite, how many properties, and these.
    on<Internals>("KiteInternals.effectSet") { _, c ->
        val e = effect(c); val l = c.text(1).split('\u0000')
        val out = ArrayList<Frame>()
        var i = 0
        while (i + 3 < l.size) {
            val offset = l[i].toDoubleOrNull(); val easing = Easing.parse(l[i + 1]) ?: Easing.LINEAR; val composite = l[i + 2].takeIf { it != "auto" }; val n = l[i + 3].toInt()
            i += 4
            val texts = LinkedHashMap<String, String>(); repeat(n) { texts[l[i]] = l[i + 1]; i += 2 }
            val block = DeclarationBlock.empty()
            // Longhands win over shorthands, and small shorthands over big ones.
            for ((k, v) in texts.entries.sortedWith(compareBy({ -(Properties[it.key]?.longhands?.size ?: 1) }, { it.key }))) block.setValue(k, v)
            out.add(Frame(offset, easing, composite, block).also { f -> f.texts = LinkedHashMap<String, String>().also { t -> for ((k, v) in texts) { val now = if (k.startsWith("--")) v else DeclarationBlock.empty().let { b -> if (b.setValue(k, v)) b.getValue(k) else null }; if (now != null) t[k] = now } } })
        }
        // Frames without a place stand evenly between their neighbours.
        if (out.isNotEmpty()) {
            for (f in out) f.computed = f.offset ?: Double.NaN
            if (out.size > 1 && out[0].computed.isNaN()) out[0].computed = 0.0
            if (out.last().computed.isNaN()) out.last().computed = 1.0
            var a = 0
            for (b in 1 until out.size) if (!out[b].computed.isNaN()) { for (k in a + 1 until b) out[k].computed = out[a].computed + (out[b].computed - out[a].computed) * (k - a) / (b - a); a = b }
        }
        e.frames = out
        e.animation?.fixed?.add("frames")
        animations.changed(e); Undefined
    }
}
