package io.github.yuroyami.kiteweb.media

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.yuroyami.kiteplayer.*
import io.github.yuroyami.kiteplayer.compose.*
import io.github.yuroyami.kiteweb.compose.KiteWebVideo
import io.github.yuroyami.kiteweb.host.*
import kotlinx.coroutines.*
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeSource

/**
 * Plays the videos and sounds of pages with KitePlayer. Give it to `media(...)` of the engine.
 *
 * [config] holds the settings of each player. When [needsTap] is true, sound begins only after a person has touched the page.
 */
public class KitePlayerMedia(private val config: PlayerConfig = PlayerConfig(), override val needsTap: Boolean = true) : KiteWebMedia {
    override val types: Set<String> = setOf(
        "video/mp4", "video/webm", "video/ogg", "video/quicktime", "video/x-m4v", "video/x-matroska", "video/mp2t", "video/3gpp", "application/ogg",
        "audio/mp4", "audio/x-m4a", "audio/mpeg", "audio/mp3", "audio/webm", "audio/ogg", "audio/aac", "audio/flac", "audio/x-flac", "audio/wav", "audio/x-wav", "audio/wave", "audio/3gpp",
        "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl",
    )
    override val codecs: Set<String> = setOf("avc1", "avc3", "hvc1", "hev1", "av01", "vp8", "vp08", "vp9", "vp09", "mp4v", "mp4a", "opus", "vorbis", "flac", "mp3", "ac-3", "ec-3", "theora", "1")

    override fun open(events: KiteWebMediaEvents): KiteWebMediaSession = PlayerSession(config, events)
}

/** One element of a page and its player. */
private class PlayerSession(private val config: PlayerConfig, private val events: KiteWebMediaEvents) : KiteWebVideo {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1) + CoroutineExceptionHandler { _, e -> events.failed(KiteWebMediaFailure.DECODER, e.message ?: "The player failed.") })
    private var player: KitePlayer? by mutableStateOf(try { KitePlayer(config) } catch (e: PlaybackException) { events.failed(KiteWebMediaFailure.NOT_SUPPORTED, e.message ?: "There is no player."); null })
    private var plays = false
    private var isOpen = false
    private var isLoop = false
    /** The last order of the page. What the player does right after it, is no act of a person. */
    private var ordered = TimeSource.Monotonic.markNow()
    private var jump: Job? = null
    private var volume = 1f; private var speed = 1.0
    private var words by mutableStateOf("")

    private fun act(f: suspend (KitePlayer) -> Unit) { val p = player ?: return; scope.launch { ordered = TimeSource.Monotonic.markNow(); f(p) } }

    override fun load(file: KiteWebMediaFile) = act { first ->
        var p = first
        val item = MediaItem.from(MediaIoFactory { FileReader.open(file) }, label = file.url.substringBefore('?').substringAfterLast('/').ifEmpty { "media" })
        try { p.open(item) } catch (e: PlaybackException) {
            // A device without speakers still shows the video.
            val isSilent = e.error is PlaybackError.AudioDeviceUnavailable || e.error is PlaybackError.Internal && "audio output" in e.error.message
            if (!isSilent) { fail(e.error); return@act }
            first.close()
            p = KitePlayer(config.copy(backends = Backends(config.backends.backend, SilentOutput())))
            p.setLoop(if (isLoop) LoopMode.One else LoopMode.Off); p.setSpeed(speed); p.setMuted(volume == 0f)
            player = p
            try { p.open(item) } catch (x: PlaybackException) { fail(x.error); return@act }
        }
        isOpen = true
        val s = p.state.value; val v = s.videoSize
        events.ready(s.duration?.toDouble(DurationUnit.SECONDS), v?.width ?: 0, v?.height ?: 0, s.tracks.audio.isNotEmpty(), s.seekable)
        if (plays) p.play()
        watch(p)
    }
    private fun fail(e: PlaybackError) = events.failed(when (e) {
        is PlaybackError.SourceUnavailable, is PlaybackError.SourceStalled -> KiteWebMediaFailure.NETWORK
        is PlaybackError.DecoderFailed -> KiteWebMediaFailure.DECODER
        else -> KiteWebMediaFailure.NOT_SUPPORTED
    }, e.message)

    private fun watch(p: KitePlayer) {
        scope.launch {
            var isDone = false
            p.progress.collect { g ->
                val at = g.position.toDouble(DurationUnit.SECONDS)
                val end = p.state.value.duration?.toDouble(DurationUnit.SECONDS)
                val until = (at + g.bufferedAhead.toDouble(DurationUnit.SECONDS)).let { if (end != null) minOf(it, end) else it }
                val ranges = g.bufferedRanges.map { it.start.toDouble(DurationUnit.SECONDS)..it.endInclusive.toDouble(DurationUnit.SECONDS) }.ifEmpty { listOf(at..until) }
                events.time(at, ranges)
                if (!isDone && end != null && ranges.any { it.endInclusive >= end - 0.05 }) { isDone = true; events.loaded() }
            }
        }
        scope.launch {
            var before = PlaybackStatus.Paused
            p.state.collect { s ->
                val now = s.status
                if (now != before) {
                    val isPerson = ordered.elapsedNow() > 500.milliseconds
                    when (now) {
                        PlaybackStatus.Playing -> { if (!plays && isPerson) { plays = true; events.person(true) }; events.playing() }
                        PlaybackStatus.Buffering -> { if (!plays && isPerson) { plays = true; events.person(true) }; events.waiting() }
                        PlaybackStatus.Paused -> if (plays && isPerson) { plays = false; events.person(false) }
                        PlaybackStatus.Ended -> { plays = false; events.ended() }
                        PlaybackStatus.Failed -> s.error?.let { fail(it) }
                        else -> {}
                    }
                    before = now
                }
                if (ordered.elapsedNow() > 500.milliseconds) {
                    val v = if (s.muted) 0f else s.volume
                    if (abs(v - volume) > 0.001f) { volume = v; events.personVolume(s.volume.toDouble().coerceIn(0.0, 1.0), s.muted) }
                    if (abs(s.speed - speed) > 0.001) { speed = s.speed; events.personSpeed(speed) }
                }
            }
        }
    }

    override fun play() = act { p -> plays = true; if (isOpen) p.play() }
    override fun pause() = act { p -> plays = false; if (isOpen) p.pause() }
    override fun seek(seconds: Double, isFast: Boolean) = act { p ->
        jump?.cancel()
        jump = scope.launch {
            try { p.seek(seconds.seconds, if (isFast) SeekMode.KeyframeThenRefine else SeekMode.Precise) } catch (e: PlaybackException) { fail(e.error); return@launch } catch (e: IllegalStateException) { }
            ordered = TimeSource.Monotonic.markNow()
            events.seeked(p.position().toDouble(DurationUnit.SECONDS).let { if (abs(it - seconds) < 0.25) seconds else it })
            if (plays) p.play()
        }
    }
    override fun volume(value: Double) = act { p -> volume = value.toFloat(); p.setMuted(value == 0.0); if (value != 0.0) p.setVolume(volume) }
    override fun speed(value: Double, keepsPitch: Boolean) = act { p -> speed = value.coerceIn(0.25, 4.0); p.setPreservePitch(keepsPitch); p.setSpeed(speed) }
    override fun loop(isOn: Boolean) = act { p -> isLoop = isOn; p.setLoop(if (isOn) LoopMode.One else LoopMode.Off) }
    override fun captions(text: String) { words = text }
    override fun close() { scope.cancel(); player?.close() }

    @Composable
    override fun Show(hasPicture: Boolean, hasControls: Boolean, fit: String) {
        val p = player ?: return
        LaunchedEffect(fit) { p.setVideoScale(when (fit) { "cover" -> VideoScale.Fill; "fill" -> VideoScale.Stretch; else -> VideoScale.Fit }) }
        Box(Modifier.fillMaxSize()) {
            // The canvas of Compose, so that the page can clip, turn and cover the video.
            if (hasPicture) KitePlayerVideo(p, Modifier.fillMaxSize(), KiteRenderPath.ComposeCanvas)
            if (words.isNotEmpty()) BasicText(words, Modifier.align(Alignment.BottomCenter).padding(bottom = if (hasControls) 64.dp else 12.dp, start = 12.dp, end = 12.dp).background(Color(0xCC000000)).padding(horizontal = 6.dp, vertical = 2.dp),
                style = TextStyle(Color.White, 16.sp, textAlign = TextAlign.Center))
            if (hasControls) KitePlayerControls(p, Modifier.fillMaxSize(), windowInsets = WindowInsets(0, 0, 0, 0))
        }
    }
}

/** Gives the bytes of a page's file to KitePlayer. */
private class FileReader(private val file: KiteWebMediaFile, private val reader: KiteWebMediaReader) : MediaIo {
    override val size: Long? get() = reader.size
    override val seekable: Boolean get() = reader.canSeek
    override val location: String? get() = reader.location.ifEmpty { null }
    override val contentType: String? get() = reader.type
    override suspend fun read(into: ByteArray, offset: Int, length: Int): Int = reader.read(into, offset, length)
    override suspend fun seek(position: Long) = reader.seek(position)
    override suspend fun openRelated(uri: String): MediaIo? = file.related(uri)?.let { open(it) }
    override fun close() = reader.close()

    companion object { suspend fun open(file: KiteWebMediaFile): FileReader { val r = file.open(); try { r.begin() } catch (e: Throwable) { r.close(); throw e }; return FileReader(file, r) } }
}
