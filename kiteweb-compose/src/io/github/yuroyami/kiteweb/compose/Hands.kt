@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.compose

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.spring
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Velocity
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.ToPage
import kotlinx.coroutines.*
import kotlin.math.abs

/** Turns what fingers, mice and wheels do into messages for the page and into scrolls of the view. It runs on the UI thread. */
internal class Hands(private val stage: Stage, private val scope: CoroutineScope, private val dispatcher: NestedScrollDispatcher) {
    lateinit var decay: DecayAnimationSpec<Float>
    var slop = 8f
    /** How far apart in pixels two taps may be for a double one. */
    var near = 24f
    var onDown: () -> Unit = {}
    /** Whether the last thing that touched the view was a finger. Then a selection has handles. */
    var isFinger = false; private set

    private enum class Mode {
        /** The finger has not moved far. */
        Waits,
        /** It has, and a script may still take it. */
        Asks,
        Scrolls,
        /** The page has the finger. */
        Page,
        /** The finger stayed for long. */
        Holds, Pinches,
    }
    private var mode = Mode.Waits
    private var first = PointerId(-1); private var start = Offset.Zero; private var last = Offset.Zero
    /** Where the view is. What is around it may move it while the finger is down, so a scroll counts in the window and not in the view. */
    var place: () -> Offset = { Offset.Zero }
    private var origin = Offset.Zero; private var lastOrigin = Offset.Zero
    private var flags = 0; private var chain = emptyList<Int>(); private var tracker = VelocityTracker()
    private var asked = 0; private var answered = 0; private var isTaken = false
    private var holdJob: Job? = null; private var askJob: Job? = null; private var flingJob: Job? = null
    private var isQuiet = false; private var axisX = true; private var axisY = true
    private var tapAt = Offset.Zero; private var tapTime = 0L; private var taps = 0
    private val down = LinkedHashMap<PointerId, Offset>()

    fun touched(id: Int, taken: Boolean) {
        if (id == -1) { wheelAnswer(taken); return }
        if (id != first.value.toInt()) return
        answered++
        if (taken) { isTaken = true; if (mode == Mode.Asks) { askJob?.cancel(); mode = Mode.Page } }
        else if (mode == Mode.Asks && answered >= asked) begin()
    }

    private fun send(kind: String, c: PointerInputChange, m: Int, clicks: Int = 0, at: Offset = c.position) {
        if (isApps) return
        val p = stage.toCss(at)
        stage.page.send(ToPage.Pointer(kind, c.id.value.toInt(), if (c.type == PointerType.Stylus || c.type == PointerType.Eraser) "pen" else "touch", p.x, p.y, 0, if (kind == "up" || kind == "cancel") 0 else 1, c.pressure, m, clicks))
    }

    /** Whether the finger or the mouse belongs to a composable of the app. A scroll that begins there still moves the page. */
    private var isApps = false
    /** Whether the page itself gets [e], although a composable of the app may lie below. It is asked before [event]. */
    fun isPages(e: PointerEvent): Boolean {
        val c = e.changes.firstOrNull() ?: return true
        if (if (c.type == PointerType.Mouse) buttons == 0 else down.isEmpty()) isApps = stage.isApps(c.position)
        return !isApps
    }

    fun event(e: PointerEvent) {
        if (stage.fills.isEmpty()) isApps = false
        origin = place()
        val c = e.changes.firstOrNull() ?: return
        if (c.type == PointerType.Mouse) mouse(e, c) else touch(e)
    }

    // ---- Fingers ----

    private fun touch(e: PointerEvent) {
        val m = modifiers(e.keyboardModifiers)
        for (c in e.changes) when {
            c.changedToDownIgnoreConsumed() -> down(c, m)
            c.changedToUpIgnoreConsumed() -> up(c, m)
            c.pressed && c.positionChangedIgnoreConsumed() -> { val old = down[c.id] ?: continue; if (c.isConsumed && mode == Mode.Waits) { lost(c, m); continue }; if (mode != Mode.Pinches) move(c, m); down[c.id] = c.position; if (mode == Mode.Pinches) pinch(c.id, old, c.position); if (mode != Mode.Waits) c.consume() }
        }
    }
    private fun down(c: PointerInputChange, m: Int) {
        isFinger = true
        down[c.id] = c.position
        if (down.size == 2 && stage.mayZoom && stage.flags(c.position) and 8 == 0 && !(mode == Mode.Page && isTaken)) {
            if (mode == Mode.Waits || mode == Mode.Asks || mode == Mode.Page) send("cancel", c.copyFor(first), m, at = last)
            holdJob?.cancel(); askJob?.cancel(); mode = Mode.Pinches; c.consume(); return
        }
        if (down.size > 1) { if (mode == Mode.Page) send("down", c, m); return }
        if (!isApps) onDown()
        // A finger that stops a page in motion does not tap on it.
        isQuiet = flingJob?.isActive == true; flingJob?.cancel()
        first = c.id; start = c.position; last = c.position; lastOrigin = origin; mode = Mode.Waits; isTaken = false; asked = 1; answered = 0
        flags = if (isApps) 0 else stage.flags(c.position); chain = stage.chain(c.position)
        tracker = VelocityTracker(); tracker.addPosition(c.uptimeMillis, c.position + origin)
        taps = if (c.uptimeMillis - tapTime < 300 && (c.position - tapAt).getDistance() < near) taps + 1 else 1
        send("down", c, m, if (isQuiet) 0 else taps)
        holdJob?.cancel()
        holdJob = scope.launch { delay(500); if (!isApps && mode == Mode.Waits && down.size == 1) { mode = Mode.Holds; send("hold", c, m) } }
    }
    private fun move(c: PointerInputChange, m: Int) {
        if (c.id != first) { if (mode == Mode.Page) send("move", c, m); return }
        val old = last + lastOrigin - origin; last = c.position; lastOrigin = origin
        tracker.addPosition(c.uptimeMillis, c.position + origin)
        when (mode) {
            Mode.Waits -> {
                send("move", c, m); asked++
                val d = c.position - start
                if (d.getDistance() <= slop) return
                holdJob?.cancel()
                val isSideways = abs(d.x) > abs(d.y)
                // The other axis may move along only when the finger goes at a slant.
                axisX = flags and 2 == 0 && (isSideways || abs(d.x) > abs(d.y) * 0.5f); axisY = flags and 4 == 0 && (!isSideways || abs(d.y) > abs(d.x) * 0.5f)
                when {
                    isTaken || (if (isSideways) flags and (2 or if (d.x > 0) 16 else 32) else flags and (4 or if (d.y > 0) 64 else 128)) != 0 -> mode = Mode.Page
                    flags and 1 == 0 || answered >= asked -> begin()
                    else -> { mode = Mode.Asks; askJob?.cancel(); askJob = scope.launch { delay(200); if (mode == Mode.Asks) begin() } }
                }
            }
            Mode.Asks -> { send("move", c, m); asked++ }
            Mode.Page, Mode.Holds -> send("move", c, m)
            Mode.Scrolls -> drag(c.position - old)
            Mode.Pinches -> Unit
        }
    }
    /** The finger scrolls from now on, and the page hears that it is gone. */
    private fun begin() {
        askJob?.cancel(); mode = Mode.Scrolls
        val p = stage.toCss(last)
        if (!isApps) stage.page.send(ToPage.Pointer("cancel", first.value.toInt(), "touch", p.x, p.y, 0, 0, 0f, 0, 0))
        val d = last - start; val l = d.getDistance()
        if (l > slop) drag(d * ((l - slop) / l))
    }
    /** Somebody around the view took the finger. */
    private fun lost(c: PointerInputChange, m: Int) { holdJob?.cancel(); askJob?.cancel(); send("cancel", c, m); down.remove(c.id); mode = Mode.Scrolls; chain = emptyList(); isLost = true }
    private var isLost = false
    private fun drag(d0: Offset) {
        if (isLost) return
        val d = Offset(if (axisX) d0.x else 0f, if (axisY) d0.y else 0f)
        val before = dispatcher.dispatchPreScroll(d, NestedScrollSource.UserInput)
        val rest = d - before; val used = stage.scroll(chain, rest)
        dispatcher.dispatchPostScroll(before + used, if (ends) Offset.Zero else rest - used, NestedScrollSource.UserInput)
    }
    /** Whether `overscroll-behavior` keeps what is left. */
    private val ends: Boolean get() = 0 !in chain || stage.keepsScroll
    private fun up(c: PointerInputChange, m: Int) {
        if (down.remove(c.id) == null) return
        if (mode == Mode.Pinches) { if (down.size == 1) { first = down.keys.first(); last = down.values.first(); start = last; axisX = true; axisY = true; isLost = false; chain = stage.chain(last); tracker = VelocityTracker(); mode = Mode.Scrolls }; c.consume(); return }
        if (c.id != first) { if (mode == Mode.Page) send("up", c, m); return }
        holdJob?.cancel(); askJob?.cancel()
        when (mode) {
            Mode.Waits -> { send("up", c, m, if (isQuiet) 0 else taps); tapAt = c.position; tapTime = c.uptimeMillis; if (!isQuiet && !isApps) c.consume() }
            Mode.Asks, Mode.Page, Mode.Holds -> { send("up", c, m); c.consume() }
            Mode.Scrolls -> { if (!isLost) { tracker.addPosition(c.uptimeMillis, c.position + origin); val v = tracker.calculateVelocity(); fling(Velocity(if (axisX) v.x else 0f, if (axisY) v.y else 0f)) }; isLost = false }
            Mode.Pinches -> Unit
        }
    }
    private fun fling(v0: Velocity) {
        val chain = chain
        flingJob = scope.launch {
            val before = dispatcher.dispatchPreFling(v0); val v = v0 - before
            val speed = kotlin.math.sqrt(v.x * v.x + v.y * v.y)
            var left = Velocity.Zero
            val snapper = stage.snapper(chain)
            if (snapper != null) {
                val far = if (speed > 50) decay.calculateTargetValue(0f, speed) else 0f
                glide(snapper, stage.offsetOf(snapper), if (speed > 50) Offset(-v.x, -v.y) / speed * far / stage.scale else Offset.Zero, speed > 50, speed)
            } else if (speed > 50) {
                val dx = v.x / speed; val dy = v.y / speed; var done = 0f
                AnimationState(0f, speed).animateDecay(decay) {
                    val step = value - done; done = value
                    val d = Offset(dx * step, dy * step); val used = stage.scroll(chain, d)
                    if ((d - used).getDistance() > d.getDistance() * 0.9f && d.getDistance() > 0.1f) { left = Velocity(dx * velocity, dy * velocity); cancelAnimation() }
                }
            }
            dispatcher.dispatchPostFling(v - left, if (ends) Velocity.Zero else left)
        }
    }
    /** Brings the box [id] to a place where it may rest. */
    private suspend fun glide(id: Int, start: Offset, far: Offset, isMoving: Boolean, speed: Float) {
        val way = (stage.settle(id, start, far, isMoving) ?: return) * stage.scale; val d = way.getDistance()
        if (d < 0.5f) return
        val dir = way / d; var done = 0f
        AnimationState(0f, speed.coerceAtMost(d * 12)).animateTo(d, spring(stiffness = 220f, visibilityThreshold = 0.5f)) { val step = value - done; done = value; stage.scroll(listOf(id), Offset(-dir.x * step, -dir.y * step)) }
        // The last part of a pixel counts too, or the box would not stand where its style says.
        if (done != d) stage.scroll(listOf(id), Offset(-dir.x * (d - done), -dir.y * (d - done)))
    }
    private fun pinch(id: PointerId, old: Offset, new: Offset) {
        val other = down.entries.firstOrNull { it.key != id }?.value ?: return
        val a = (old - other).getDistance(); val b = (new - other).getDistance()
        if (a > 1 && b > 1) stage.zoomBy(b / a, (new + other) / 2f)
        // The page follows the point between the fingers.
        stage.scroll(listOf(0), (new - old) / 2f)
    }
    private fun PointerInputChange.copyFor(id: PointerId): PointerInputChange = copy(id = id)

    /** The gesture ended from outside. */
    fun cancel() {
        holdJob?.cancel(); askJob?.cancel()
        if (!isApps && down.isNotEmpty() && mode != Mode.Scrolls && mode != Mode.Pinches) { val p = stage.toCss(last); stage.page.send(ToPage.Pointer("cancel", first.value.toInt(), "touch", p.x, p.y, 0, 0, 0f, 0, 0)) }
        down.clear(); mode = Mode.Waits; isLost = false
    }

    // ---- Mice and wheels ----

    private var clicks = 0; private var buttons = 0
    private fun mouse(e: PointerEvent, c: PointerInputChange) {
        val m = modifiers(e.keyboardModifiers); val at = stage.toCss(c.position)
        fun tell(kind: String, button: Int, count: Int) = stage.page.send(ToPage.Pointer(kind, 1, "mouse", at.x, at.y, button, buttons, if (buttons != 0) 0.5f else 0f, m, count))
        val now = (if (e.buttons.isPrimaryPressed) 1 else 0) or (if (e.buttons.isSecondaryPressed) 2 else 0) or (if (e.buttons.isTertiaryPressed) 4 else 0) or (if (e.buttons.isBackPressed) 8 else 0) or (if (e.buttons.isForwardPressed) 16 else 0)
        val changed = now xor buttons
        if (isApps && e.type != PointerEventType.Scroll) { if (e.type == PointerEventType.Press || e.type == PointerEventType.Release) buttons = now; return }
        val button = when { changed and 1 != 0 -> 0; changed and 4 != 0 -> 1; changed and 2 != 0 -> 2; changed and 8 != 0 -> 3; changed and 16 != 0 -> 4; else -> 0 }
        when (e.type) {
            PointerEventType.Press -> {
                isFinger = false; onDown(); flingJob?.cancel()
                clicks = if (c.uptimeMillis - tapTime < 500 && (c.position - tapAt).getDistance() < near / 3) clicks + 1 else 1
                tapTime = c.uptimeMillis; tapAt = c.position; buttons = now
                if (button < 3) tell("down", button, clicks)
                c.consume()
            }
            PointerEventType.Release -> {
                val was = buttons; buttons = now
                if (button == 3 && was and 8 != 0) stage.page.back() else if (button == 4 && was and 16 != 0) stage.page.forward() else tell("up", button, clicks)
                c.consume()
            }
            PointerEventType.Move, PointerEventType.Enter -> { buttons = now; tell("move", 0, 0); if (now != 0) c.consume() }
            PointerEventType.Exit -> if (now == 0) tell("leave", 0, 0)
            PointerEventType.Scroll -> wheel(c, m)
        }
    }

    private var wheelRest = Offset.Zero; private var wheelChain = emptyList<Int>(); private var wheelJob: Job? = null; private var wheelIsTaken = false; private var wheelTime = 0L
    private fun wheel(c: PointerInputChange, m: Int) {
        val d = c.scrollDelta / wheelUnitsPerNotch * NOTCH
        if (d == Offset.Zero || isApps && c.isConsumed) return
        c.consume(); flingJob?.cancel()
        if (m and (2 or 8) != 0 && stage.mayZoom && d.y != 0f) { stage.zoomBy(if (d.y < 0) 1.1f else 1 / 1.1f, c.position); return }
        val by = if (m and 1 != 0 && d.x == 0f) Offset(d.y, 0f) else d
        val at = stage.toCss(c.position)
        // Notches that follow each other go to the same box, although another one may be under the pointer by now.
        if (c.uptimeMillis - wheelTime > 400) wheelChain = stage.chain(c.position)
        wheelTime = c.uptimeMillis
        if (!isApps) stage.page.send(ToPage.Wheel(at.x, at.y, by.x, by.y, m))
        if (isApps || stage.flags(c.position) and 1 == 0) { roll(by); return }
        wheelRest += by
        if (wheelJob?.isActive != true) wheelJob = scope.launch { delay(200); val r = wheelRest; wheelRest = Offset.Zero; roll(r) }
    }
    private fun wheelAnswer(taken: Boolean) { val r = wheelRest; if (r == Offset.Zero) return; wheelJob?.cancel(); wheelRest = Offset.Zero; if (!taken) roll(r) }
    private var restJob: Job? = null; private var rollFrom = Offset.Zero
    /** Rolls by CSS pixels. Down is positive. */
    private fun roll(by: Offset) {
        val d = Offset(-by.x * stage.scale, -by.y * stage.scale)
        val before = dispatcher.dispatchPreScroll(d, NestedScrollSource.UserInput); val rest = d - before
        val snapper = stage.snapper(wheelChain)
        if (snapper != null && restJob?.isActive != true) rollFrom = stage.offsetOf(snapper)
        val used = stage.scroll(wheelChain, rest)
        // After the last notch the box goes on to where it may rest.
        if (snapper != null) { restJob?.cancel(); restJob = scope.launch { delay(120); flingJob = scope.launch { glide(snapper, rollFrom, Offset.Zero, true, 0f) } } }
        dispatcher.dispatchPostScroll(before + used, if (0 !in wheelChain || stage.keepsScroll) Offset.Zero else rest - used, NestedScrollSource.UserInput)
    }

    companion object {
        /** CSS pixels for one notch, as in Chrome. */
        private const val NOTCH = 100f
        fun modifiers(k: PointerKeyboardModifiers): Int = (if (k.isShiftPressed) 1 else 0) or (if (k.isCtrlPressed) 2 else 0) or (if (k.isAltPressed) 4 else 0) or (if (k.isMetaPressed) 8 else 0)
    }
}
