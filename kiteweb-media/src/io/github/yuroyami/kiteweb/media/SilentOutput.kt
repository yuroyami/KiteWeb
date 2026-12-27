package io.github.yuroyami.kiteweb.media

import io.github.yuroyami.kiteplayer.LatencyQuality
import io.github.yuroyami.kiteplayer.MonotonicClock
import io.github.yuroyami.kiteplayer.spi.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.time.TimeSource

/** An output for a device without speakers. Videos play there as they do in browsers, only that nobody hears them. */
internal class SilentOutput : OutputBackend {
    private val began = TimeSource.Monotonic.markNow()
    override val clock: MonotonicClock = object : MonotonicClock { override fun nanos(): Long = began.elapsedNow().inWholeNanoseconds }
    override val audioSink: AudioSinkFactory = object : AudioSinkFactory {
        override val name = "silent"
        override suspend fun create(): AudioSink = Sink()
    }

    private inner class Sink : AudioSink {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private var format: AudioFormat? = null
        private var render: AudioRenderCallback? = null
        private var job: Job? = null
        override val deviceBufferFrames get() = (format?.sampleRate ?: 48000) / 50
        override val latencyQuality = LatencyQuality.entries.last()
        override val events: Flow<AudioSinkEvent> = emptyFlow()
        override fun latencyNanos(): Long = 0

        override suspend fun open(request: AudioFormat, render: AudioRenderCallback): AudioFormat { format = request; this.render = render; return request }
        override suspend fun start() {
            if (job?.isActive == true) return
            val f = format ?: return; val r = render ?: return
            job = scope.launch {
                val hole = object : AudioSinkBuffer { override val format = f; override fun writeInterleaved(source: FloatArray, sourceOffset: Int, destinationFrameOffset: Int, frames: Int) {}; override fun writeSilence(frameOffset: Int, frames: Int) {} }
                val from = clock.nanos(); var taken = 0L
                // It takes as many samples as the time that has passed is worth.
                while (isActive) {
                    val due = (clock.nanos() - from) * f.sampleRate / 1_000_000_000 + f.sampleRate / 50
                    while (taken < due) { val n = minOf(due - taken, (f.sampleRate / 50).toLong()).toInt(); taken += n; r.onRender(hole, n, from + taken * 1_000_000_000 / f.sampleRate) }
                    delay(10)
                }
            }
        }
        override suspend fun stop() { job?.cancelAndJoin(); job = null }
        override suspend fun drain() { stop() }
        override suspend fun setPaused(paused: Boolean): Boolean { if (paused) stop() else start(); return true }
        override fun close() { scope.cancel() }
    }
}
