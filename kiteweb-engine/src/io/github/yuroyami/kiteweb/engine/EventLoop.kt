package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.protocol.FromPage

/** The tasks, timers and frames of a page. */
@OptIn(InternalKiteWebApi::class)
internal class EventLoop(private val page: Page) {
    private class Timer(val id: Int, val window: Window, var due: Double, val order: Long, val every: Double)

    private val tasks = ArrayDeque<() -> Unit>()
    private val timers = HashMap<Int, Timer>()
    private var lastId = 0
    private var order = 0L

    /** How many calls into scripts are open. */
    var depth = 0
    private var wantsFrame = false
    private var frameTime = 0.0
    private var frameIsDue = false
    private class Idle(val window: Window, val id: Int, val due: Double)
    private val idles = ArrayList<Idle>()
    private var told = Double.MAX_VALUE
    private var named = -1000.0

    fun post(task: () -> Unit) { tasks.addLast(task) }
    fun clear() { tasks.clear(); timers.clear(); idles.clear() }

    fun startTimer(window: Window, delay: Int, repeat: Boolean): Int {
        page.account.charge(TIMER)
        val id = ++lastId
        timers[id] = Timer(id, window, page.now() + maxOf(delay, 1), order++, if (repeat) maxOf(delay, 4).toDouble() else -1.0)
        return id
    }

    /** The number of a task that runs with the next ones. */
    fun startTask(window: Window): Int {
        val id = ++lastId
        post { if (!window.isClosed) page.script(window) { window.call("timer", id) } }
        return id
    }

    fun stopTimer(id: Int) { if (timers.remove(id) != null) page.account.charge(-(TIMER)) }
    fun stop(window: Window) { timers.values.filter { it.window === window }.forEach { stopTimer(it.id) }; idles.removeAll { it.window === window } }

    fun wantFrame() {
        if (wantsFrame) return
        wantsFrame = true
        page.host.send(FromPage.WantFrame())
    }

    fun wantIdle(window: Window, id: Int, timeout: Double) { idles.add(Idle(window, id, if (timeout > 0) page.now() + timeout else Double.MAX_VALUE)) }
    fun frame(time: Double) { frameIsDue = true; frameTime = time }

    /** Runs one step. False when nothing is due. */
    /** Counts the tasks. */
    var turn = 0L; private set
    private fun step(): Boolean {
        turn++
        if (page.workers.isOver) { clear(); page.workers.tellEnd(); return false }
        val now = page.now()
        if (frameIsDue) {
            frameIsDue = false
            wantsFrame = false
            val all = page.windows.toList()
            for (w in all) if (!w.isClosed) w.geometry.beforeFrame()
            for (w in all) if (!w.isClosed) w.animations.frame(frameTime)
            page.fulls.run()
            page.top?.takeIf { !it.isClosed && it.workerKind.isEmpty() }?.autofocus()
            for (w in all) if (!w.isClosed) page.script(w) { w.call("frame", frameTime) }
            for (w in all) if (!w.isClosed && w.workerKind.isEmpty()) w.render()
            page.workers.sendCanvases()
            page.painter.send()
            page.tellName()
            return true
        }
        val timer = timers.values.filter { it.due <= now }.minWithOrNull(compareBy({ it.due }, { it.order }))
        val task = if (timer == null) tasks.removeFirstOrNull() else if (tasks.isNotEmpty() && order++ % 2 == 0L) tasks.removeFirst() else null
        if (task != null) { task(); return true }
        if (timer != null) {
            if (timer.every < 0) stopTimer(timer.id) else timer.due = now + timer.every
            page.script(timer.window) { timer.window.call("timer", timer.id) }
            return true
        }
        val idle = idles.firstOrNull() ?: return false
        idles.remove(idle)
        page.script(idle.window) { idle.window.call("idle", idle.id, idle.due <= now) }
        return true
    }

    private companion object { const val TIMER = 120L }

    fun run(budget: Double): Boolean {
        val end = page.now() + budget
        while (step()) {
            if (depth == 0) { page.checkpoint(); page.recycle() }
            if (page.now() >= end) return true
        }
        // A page that nobody sees draws little, and its name can change all the same.
        if (page.now() - named > 100) { named = page.now(); page.tellName() }
        val look = page.reading.rest()
        val next = listOfNotNull(timers.values.minOfOrNull { it.due }, look).minOrNull()
        if (next != null && next != told) { told = next; page.host.send(FromPage.Wake(next)) }
        return false
    }
}
