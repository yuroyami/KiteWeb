package io.github.yuroyami.kiteweb.host

import io.github.yuroyami.kiteweb.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

/** Keeps one page half going on a thread of its own. */
internal class Runner(private val maker: PageHalfMaker, private val settings: PageSettings, private val host: PageHost, private val ended: (Throwable?) -> Unit) {
    // The page counts from the moment it is ready.
    @Volatile private var start: TimeSource.Monotonic.ValueTimeMark? = null
    private val lane = newPageLane()
    private val inbox = Channel<ToPage>(Channel.UNLIMITED)
    private var wake: Double? = null
    @Volatile private var half: PageHalf? = null
    /** When the work that runs now began, or a negative number for a page that waits. */
    @Volatile var busySince: Double = -1.0; private set
    /** How many milliseconds pass between two steps of a hidden page. */
    @Volatile var pause: Long = 0
    @Volatile private var isClosed = false

    /** Milliseconds since the page began. */
    fun clock(): Double = start?.let { it.elapsedNow().inWholeMicroseconds / 1000.0 } ?: 0.0

    private val job = CoroutineScope(lane.dispatcher).launch {
        var failure: Throwable? = null
        try {
            val h = maker.make(object : PageHost {
                override fun send(message: FromPage) { if (message is FromPage.Wake) wake = message.time else host.send(message) }
                override fun ask(question: Question): Answer { val b = busySince; busySince = -1.0; try { return host.ask(question) } finally { busySince = if (b < 0) -1.0 else clock() } }
            }, ::clock, settings)
            start = TimeSource.Monotonic.markNow()
            half = h
            while (isActive && !isClosed) {
                while (true) h.receive(inbox.tryReceive().getOrNull() ?: break)
                busySince = clock()
                val more = h.run(12.0)
                busySince = -1.0
                if (pause > 0) delay(pause)
                if (more) { yield(); continue }
                val w = wake
                if (w == null) { h.receive(inbox.receive()); continue }
                val wait = w - clock()
                if (wait <= 0) { wake = null; continue }
                // Not withTimeout around receive: that can take a message out of the channel and lose it when the time ends right then.
                @OptIn(ExperimentalCoroutinesApi::class)
                val m = select<ToPage?> { inbox.onReceive { it }; onTimeout(kotlin.math.ceil(wait).toLong().coerceIn(1, 3_600_000)) { null } }
                if (m != null) h.receive(m)
            }
        } catch (e: CancellationException) { } catch (e: Throwable) { failure = e }
        finally {
            busySince = -1.0
            val h = half; half = null
            try { h?.close() } catch (e: Throwable) { if (failure == null) failure = e }
            ended(failure)
        }
    }
    init { job.invokeOnCompletion { lane.close() } }

    fun send(m: ToPage) { if (!isClosed) inbox.trySend(m) }
    fun stopScripts() { half?.stopScripts() }
    fun close() { if (isClosed) return; isClosed = true; half?.stopScripts(); job.cancel() }
}
