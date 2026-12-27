package io.github.yuroyami.kiteweb.host

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Plays the videos and sounds of the app's own pages. The module `kiteweb-media` has one for KitePlayer, and an app can bring
 * its own. Foreign pages play nothing.
 */
public interface KiteWebMedia {
    /** The MIME types that can play, such as `video/mp4`, without parameters. */
    public val types: Set<String>
    /** The names of codecs that can play, up to their first dot, such as `avc1` and `opus`. */
    public val codecs: Set<String>
    /** Whether sound waits until a person has touched the page. Silent videos play without that. */
    public val needsTap: Boolean get() = true

    /** Makes a player for one element. It is called on a thread of the engine, as all calls to the session are. */
    public fun open(events: KiteWebMediaEvents): KiteWebMediaSession
}

/** The player of one `video` or `audio` element. Calls may come before [load], and no call waits. */
public interface KiteWebMediaSession {
    /** Reads [file] and tells the size and length of it. It does not play yet. */
    public fun load(file: KiteWebMediaFile)
    public fun play()
    public fun pause()
    /** Goes to [seconds]. When [isFast] is true, a near place that is quick to reach is good enough. */
    public fun seek(seconds: Double, isFast: Boolean)
    /** From 0 to 1. */
    public fun volume(value: Double)
    public fun speed(value: Double, keepsPitch: Boolean)
    public fun loop(isOn: Boolean)
    /** The words that stand in the picture now, from the WebVTT files of the page. */
    public fun captions(text: String) {}
    /** Ends the player. Nothing comes after this call. */
    public fun close()
}

/** What a player tells the page. Each call may come from any thread. */
public interface KiteWebMediaEvents {
    /** The first picture is there. [duration] is in seconds, and null for a live stream. A sound has a [width] and [height] of 0. */
    public fun ready(duration: Double?, width: Int, height: Int, hasSound: Boolean, canSeek: Boolean)
    /** The place now, and the parts that are loaded, in seconds. A player calls it about four times each second. */
    public fun time(seconds: Double, loaded: List<ClosedFloatingPointRange<Double>>)
    /** All of the file is loaded. */
    public fun loaded()
    /** The player has nothing to show for the moment. */
    public fun waiting()
    /** Pictures and sound move, after [KiteWebMediaSession.play] or [waiting]. */
    public fun playing()
    /** A jump begins, by the page or by a person at the controls. */
    public fun seeking(seconds: Double)
    public fun seeked(seconds: Double)
    public fun ended()
    /** A person used the controls of the player. */
    public fun person(plays: Boolean)
    public fun personVolume(value: Double, isMuted: Boolean)
    public fun personSpeed(value: Double)
    /** The file cannot play any more. */
    public fun failed(kind: KiteWebMediaFailure, message: String)
}
public enum class KiteWebMediaFailure { NETWORK, DECODER, NOT_SUPPORTED }

/**
 * The file of a video or a sound. It comes through the network of KiteWeb, with the cookies and the rules of the page, and a
 * player opens as many readers of it as it needs.
 */
public class KiteWebMediaFile internal constructor(private val from: MediaLoads, /** The address, or empty for bytes that the page made itself. */ public val url: String, private val bytes: ByteArray?, private val mode: String, private val credentials: String) {
    public fun open(): KiteWebMediaReader = KiteWebMediaReader(from, url, bytes, mode, credentials)
    /** A file that this one names, such as a part of an HLS stream. Null when the page may not load it. */
    public fun related(address: String): KiteWebMediaFile? {
        val u = KiteUrl.parse(address, KiteUrl.parse(url)) ?: return null
        return if (u.scheme == "http" || u.scheme == "https" || u.scheme == "app" && url.startsWith("app:")) KiteWebMediaFile(from, u.href(), null, mode, credentials) else null
    }
}

/** What the readers need of the page. */
internal class MediaLoads(val network: Network, val lane: CoroutineDispatcher, val scope: CoroutineScope, val asker: () -> Asker)

/** Reads a file from any place on. One coroutine uses a reader at a time. */
public class KiteWebMediaReader internal constructor(private val from: MediaLoads, private val url: String, private var whole: ByteArray?, private val mode: String, private val credentials: String) : AutoCloseable {
    private class Stream(val start: Long) { val parts = Channel<ByteArray>(16); val head = CompletableDeferred<Head>(); var job: Job? = null; var at = start; var part: ByteArray? = null; var used = 0; var failure: String? = null }
    private var stream: Stream? = null
    private var at = 0L
    private var isClosed = false

    /** The size in bytes, or null when the server did not say. It is known after [begin]. */
    public var size: Long? = whole?.size?.toLong(); private set
    /** Whether [seek] works. Some servers give a file only from its start. */
    public var canSeek: Boolean = whole != null; private set
    /** The type that the server gave. */
    public var type: String? = null; private set
    /** The address after all redirects. */
    public var location: String = url; private set

    /** Asks for the file and waits for the first answer. */
    public suspend fun begin() { if (whole == null && stream == null) start(0) }

    /** Reads up to [length] bytes to [offset] of [into]. It gives their number, or -1 at the end. */
    public suspend fun read(into: ByteArray, offset: Int, length: Int): Int {
        whole?.let { w ->
            if (at >= w.size) return -1
            val n = minOf(length.toLong(), w.size - at).toInt()
            w.copyInto(into, offset, at.toInt(), at.toInt() + n); at += n
            return n
        }
        if (length == 0) return 0
        if (size?.let { at >= it } == true) return -1
        var s = stream
        // A short way ahead is quicker to read than to ask for.
        if (s == null || at < s.at || at > s.at + SKIP) { start(at); if (whole != null) return read(into, offset, length); s = stream!! }
        while (true) {
            val p = s.part
            if (p == null || s.used >= p.size) {
                val next = s.parts.receiveCatching().getOrNull()
                if (next == null) { s.failure?.let { throw LoadException(it) }; if (s.at < (size ?: s.at)) throw LoadException("The connection ended in the middle of the file."); return -1 }
                s.part = next; s.used = 0
                continue
            }
            if (s.at < at) { val n = minOf(at - s.at, (p.size - s.used).toLong()).toInt(); s.used += n; s.at += n; continue }
            val n = minOf(length, p.size - s.used)
            p.copyInto(into, offset, s.used, s.used + n); s.used += n; s.at += n; at += n
            return n
        }
    }
    /** Goes to [position]. The next [read] begins there. */
    public fun seek(position: Long) { check(canSeek) { "The server gives $url only from its start." }; at = position }
    override fun close() { isClosed = true; stream?.job?.cancel(); stream = null }

    private suspend fun start(position: Long) {
        if (isClosed) throw LoadException("The reader is closed.")
        stream?.job?.cancel()
        val s = Stream(position); stream = s
        val u = KiteUrl.parse(url) ?: throw LoadException("'$url' is not an address.")
        s.job = from.scope.launch(from.lane) {
            try {
                from.network.fetch(Fetch(u, headers = listOf("Range" to "bytes=$position-"), destination = "video", mode = mode, credentials = credentials, cache = "no-store"), from.asker(),
                    head = { s.head.complete(it) }, data = { s.parts.send(it) })
            } catch (e: CancellationException) { throw e } catch (e: Exception) { val f = e.message ?: "Nothing answered."; s.failure = f; s.head.completeExceptionally(LoadException(f)) } finally { s.head.completeExceptionally(LoadException("The load was stopped.")); s.parts.close() }
        }
        val h = s.head.await()
        type = h.header("content-type"); location = h.url.href()
        if (u.scheme == "app" && h.status == 200) {
            // The app gave all bytes already.
            val parts = ArrayList<ByteArray>(); for (p in s.parts) parts.add(p)
            val all = ByteArray(parts.sumOf { it.size }); var i = 0; for (p in parts) { p.copyInto(all, i); i += p.size }
            whole = all; size = all.size.toLong(); canSeek = true; stream = null
            return
        }
        when (h.status) {
            206 -> { canSeek = true; h.length?.let { size = it } }
            200 -> { canSeek = false; s.at = 0; if (position == 0L) size = h.length else throw LoadException("The server gives $url only from its start.") }
            416 -> { s.job?.cancel(); size = position }
            else -> { s.job?.cancel(); stream = null; throw LoadException("The server answered with ${h.status} ${h.statusText}.".trim()) }
        }
    }
    private companion object { const val SKIP = 256L shl 10 }
}

/** The players of one document. All of it runs on the lane of the engine. */
internal class MediaHub(private val media: KiteWebMedia, private val loads: MediaLoads, private val send: (ToPage) -> Unit, private val shown: MutableStateFlow<Map<Int, KiteWebMediaSession>>) {
    private val sessions = HashMap<Int, KiteWebMediaSession>()
    private val bytes = HashMap<Int, ArrayList<ByteArray>>()

    val options: String get() = media.types.joinToString(" ") + "|" + media.codecs.joinToString(" ") + "|" + (if (media.needsTap) "tap" else "free")

    fun take(m: FromPage.Media) {
        if (m.command == "close") { bytes.remove(m.id); sessions.remove(m.id)?.let { s -> shown.update { it - m.id }; s.close() }; return }
        if (m.command == "bytes") { m.bytes?.let { bytes.getOrPut(m.id) { ArrayList() }.add(it) }; return }
        val s = sessions[m.id] ?: run {
            if (sessions.size >= MOST) { news(m.id, "error", "4", "The page has too many videos at once."); return }
            media.open(Events(m.id)).also { n -> sessions[m.id] = n; shown.update { it + (m.id to n) } }
        }
        when (m.command) {
            "open" -> {
                val parts = bytes.remove(m.id)
                val all = parts?.let { l -> ByteArray(l.sumOf { it.size }).also { a -> var i = 0; for (p in l) { p.copyInto(a, i); i += p.size } } }
                val cors = m.bytes?.decodeToString().orEmpty()
                s.load(KiteWebMediaFile(loads, m.text, if (m.text.isEmpty()) all ?: ByteArray(0) else null, if (cors.isEmpty()) "no-cors" else "cors", if (cors.isEmpty() || cors == "use-credentials") "include" else "same-origin"))
            }
            "play" -> s.play()
            "pause" -> s.pause()
            "seek" -> s.seek(m.number, m.text == "fast")
            "volume" -> s.volume(m.number)
            "rate" -> s.speed(m.number, m.text == "pitch")
            "loop" -> s.loop(m.number != 0.0)
            "captions" -> s.captions(m.text)
        }
    }
    fun close() { for (s in sessions.values) s.close(); sessions.clear(); bytes.clear(); shown.value = emptyMap() }

    private fun news(id: Int, event: String, vararg numbers: Any) { send(ToPage.Media(id, event, numbers.map { it.toString() })) }
    private inner class Events(val id: Int) : KiteWebMediaEvents {
        private fun tell(event: String, vararg numbers: Any) { loads.scope.launch(loads.lane) { if (id in sessions) news(id, event, *numbers) } }
        override fun ready(duration: Double?, width: Int, height: Int, hasSound: Boolean, canSeek: Boolean) = tell("ready", duration ?: "live", width, height, if (hasSound) 1 else 0, if (canSeek) 1 else 0)
        override fun time(seconds: Double, loaded: List<ClosedFloatingPointRange<Double>>) = tell("time", seconds, *loaded.flatMap { listOf(it.start, it.endInclusive) }.toTypedArray())
        override fun loaded() = tell("loaded")
        override fun waiting() = tell("waiting")
        override fun playing() = tell("playing")
        override fun seeking(seconds: Double) = tell("seeking", seconds)
        override fun seeked(seconds: Double) = tell("seeked", seconds)
        override fun ended() = tell("ended")
        override fun person(plays: Boolean) = tell(if (plays) "play" else "pause")
        override fun personVolume(value: Double, isMuted: Boolean) = tell("volume", value, if (isMuted) 1 else 0)
        override fun personSpeed(value: Double) = tell("rate", value)
        override fun failed(kind: KiteWebMediaFailure, message: String) = tell("error", when (kind) { KiteWebMediaFailure.NETWORK -> 2; KiteWebMediaFailure.DECODER -> 3; KiteWebMediaFailure.NOT_SUPPORTED -> 4 }, message)
    }
    private companion object { const val MOST = 64 }
}
