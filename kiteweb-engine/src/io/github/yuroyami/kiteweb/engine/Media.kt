@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.css.MediaList
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.protocol.*
import io.github.yuroyami.kiteweb.script.*

/** What the player of the app can play. Without one, a page has no video and no sound. */
internal class MediaKinds(val containers: Set<String>, val codecs: Set<String>, val needsTap: Boolean) {
    /** The answer of `canPlayType`. */
    fun answer(type: String): String {
        val m = MimeType.parse(type.trim()) ?: return ""
        if (m.essence !in containers) return ""
        val list = Regex("codecs\\s*=\\s*(\"([^\"]*)\"|[^;]*)", RegexOption.IGNORE_CASE).find(type)?.let { it.groupValues[2].ifEmpty { it.groupValues[1].trim('"', ' ') } } ?: return "maybe"
        val names = list.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return if (names.isEmpty()) "maybe" else if (names.all { it.substringBefore('.').lowercaseAscii() in codecs }) "probably" else ""
    }
}

/** The state of one `video` or `audio` element. The player itself lives in the host half, and no picture of a video comes here. */
internal class MediaState(val id: Int, val window: Window, val element: KiteElement) {
    var network = EMPTY; var ready = NOTHING
    var error: MediaFault? = null
    var url = ""
    var isPaused = true; var isSeeking = false; var isEnded = false
    /** Whether the player waits for data although it should play. */
    var isWaiting = false
    var autoplays = true
    var duration = Double.NaN
    var place = 0.0; var placeAt = 0.0
    var startAt = 0.0
    var rate = 1.0; var usualRate = 1.0; var volume = 1.0
    /** What a script or a person chose. Until then the attribute counts. */
    var mutes: Boolean? = null
    val isMuted get() = mutes ?: (element.attribute("muted") != null)
    /** Grows with each load, which drops the events that still wait. */
    var epoch = 0
    var keepsPitch = true
    var width = 0; var height = 0
    var hasPicture = false; var hasSound = false; var canSeek = false
    var buffered = emptyList<Pair<Double, Double>>()
    val played = ArrayList<Pair<Double, Double>>()
    var playedFrom = -1.0
    var generation = 0
    var isOpen = false
    var holdsLoad = false
    /** Waits for a tap or a script before it asks for anything, because of `preload="none"`. */
    var isDeferred: (() -> Unit)? = null
    /** After the last `source` failed, a new one goes on from here. */
    var lastSource: KiteNode? = null; var waitsForSource = false
    var source: KiteElement? = null
    var streamed: Any? = null
    var showsPoster = true
    var poster: Picture? = null; var posterUrl: String? = null
    var turn = -1L; var seen = 0.0

    companion object {
        const val EMPTY = 0; const val IDLE = 1; const val LOADING = 2; const val NO_SOURCE = 3
        const val NOTHING = 0; const val METADATA = 1; const val CURRENT = 2; const val FUTURE = 3; const val ENOUGH = 4
    }
}
internal class MediaFault(val code: Int, val message: String) : WebObject("MediaError")

/** The videos and sounds of a page, by the chapter "Media elements" of the HTML Standard. */
internal class Medias(private val page: Page) {
    var kinds: MediaKinds? = null
    private val all = LinkedHashMap<Int, MediaState>()
    private var last = 0
    private val isOn get() = kinds != null

    fun isMedia(e: KiteElement) = e.isHtml && (e.localName == "video" || e.localName == "audio")
    fun of(e: KiteElement): MediaState = known(e) ?: MediaState(++last, page.windows.firstOrNull { it.document === e.ownerDocument } ?: page.top!!, e).also { e.more.media = it }
    fun known(e: KiteElement): MediaState? = e.moreOrNull?.media

    /** The elements that have something to show now, for the view. */
    val shown: List<MediaState> get() = all.values.filter { m -> m.isOpen && m.ready >= MediaState.METADATA && m.element.isConnected && m.window === page.top && (m.hasPicture && m.element.localName == "video" || showsControls(m)) }
    fun showsControls(m: MediaState) = m.element.attribute("controls") != null || !page.scriptsAllowed

    private fun send(m: MediaState, command: String, text: String = "", number: Double = 0.0, bytes: ByteArray? = null) { page.host.send(FromPage.Media(m.id, command, text, number, bytes)) }
    private fun later(m: MediaState, f: () -> Unit) { page.loop.post { if (!m.window.isClosed) f() } }
    private fun event(m: MediaState, name: String) { val e = m.epoch; later(m) { if (e == m.epoch) m.window.fire(m.element, name) } }
    private fun hold(m: MediaState, on: Boolean) {
        if (m.holdsLoad == on) return
        m.holdsLoad = on
        if (on) m.window.blockLoad++ else { m.window.blockLoad--; m.window.checkLoaded() }
    }
    /** Ends the promises of `play()`: with a name of an error, or well. Only those that exist now are meant. */
    private fun settle(m: MediaState, error: String?, message: String = "") {
        if (m.window.realm < 0) return
        val list = (m.window.call("mediaTake", m.element) as? Number)?.toDouble() ?: return
        if (list >= 0) later(m) { m.window.call("mediaSettle", list, error, message) }
    }

    // ---- What changes in the tree ----

    fun inserted(node: KiteNode) {
        if (!isOn) return
        forEachShadowIncluding(node) { e ->
            if (e !is KiteElement || !e.isHtml) return@forEachShadowIncluding
            if (isMedia(e)) { for (c in e.children) if (c is KiteElement && c.isHtml("track")) track(e, c, true);  if (known(e) == null && (e.attribute("src") != null || e.children.any { it is KiteElement && it.isHtml("source") })) load(of(e)) }
            else if (e.localName == "source") (e.parent as? KiteElement)?.takeIf { isMedia(it) }?.let { sourceCame(of(it)) }
        }
    }
    fun changed(parent: KiteNode, added: List<KiteNode>, removed: List<KiteNode>, previous: KiteNode?) {
        if (!isOn) return
        for (n in removed) { removed(n); track(parent, n, false) }
        // The search for a source stays at its place in the list.
        if (parent is KiteElement && isMedia(parent)) known(parent)?.let { m -> if (m.lastSource in removed) m.lastSource = previous }
        for (n in added) { inserted(n); track(parent, n, true) }
    }
    private fun track(parent: KiteNode, n: KiteNode, isHere: Boolean) {
        if (n is KiteElement && n.isHtml("track") && parent is KiteElement && isMedia(parent)) of(parent).window.let { if (it.realm >= 0) it.call("mediaTrack", parent, n, isHere) }
    }
    private fun sourceCame(m: MediaState) {
        if (m.waitsForSource) { m.waitsForSource = false; m.network = MediaState.LOADING; hold(m, true); val g = m.generation; page.soon { if (g == m.generation) nextSource(m, g) } }
        else if (m.network == MediaState.EMPTY && m.element.attribute("src") == null && m.streamed == null) select(m)
    }
    fun removed(node: KiteNode) {
        if (!isOn || all.isEmpty()) return
        forEachShadowIncluding(node) { e -> if (e is KiteElement && isMedia(e)) known(e)?.let { m -> page.soon { if (!e.isConnected) { if (m.network != MediaState.EMPTY) pause(m); page.slots.again() } } } }
    }
    fun attributeChanged(e: KiteElement, name: String, new: String?) {
        if (!isOn || !e.isHtml) return
        if (e.localName == "track" && name == "src") { (e.parent as? KiteElement)?.takeIf { isMedia(it) }?.let { val w = of(it).window; if (w.realm >= 0) w.call("mediaTrackSource", e) }; return }
        if (!isMedia(e)) return
        when (name) {
            "src" -> if (new != null) load(of(e))
            "controls" -> page.slots.again()
            "poster" -> poster(of(e))
            "loop" -> known(e)?.takeIf { it.isOpen }?.let { send(it, "loop", number = if (new != null) 1.0 else 0.0) }
            "autoplay" -> known(e)?.let { m -> if (new != null && m.ready == MediaState.ENOUGH) autoplay(m) }
            "muted" -> known(e)?.takeIf { it.isOpen && it.mutes == null }?.let { send(it, "volume", number = if (it.isMuted) 0.0 else it.volume) }
            "preload" -> if (new != null && new.lowercaseAscii() != "none") wake(of(e))
        }
    }
    /** A frame or the page goes away. */
    fun closed(w: Window) { for (m in all.values.toList()) if (m.window === w) stop(m) }

    private fun poster(m: MediaState) {
        val u = m.element.attribute("poster")?.takeIf { it.isNotEmpty() }?.let { page.resolve(m.element.ownerDocument, it) }
        if (u == m.posterUrl) return
        m.posterUrl = u; m.poster = null
        if (u != null && m.window.policy.allows("img-src", u, Guard(m.element))) m.poster = page.images.load(m.window, u, guard = Guard(m.element)) { m.window.geometry.layout.kindChanged(m.element); page.loop.wantFrame() }
        m.window.geometry.layout.kindChanged(m.element)
    }
    /** The picture that stands in for the video. */
    fun posterOf(e: KiteElement): Picture? = known(e)?.takeIf { it.showsPoster || !it.isOpen }?.poster?.takeIf { it.isReady }
    /** The size of the video, or of its poster. */
    fun natural(e: KiteElement): Pair<Double, Double>? {
        val m = known(e) ?: return null
        if (m.width > 0 && m.height > 0) return m.width.toDouble() to m.height.toDouble()
        return m.poster?.takeIf { it.isReady }?.size?.let { s -> (s.width ?: return null) to (s.height ?: return null) }
    }

    // ---- Loading ----

    private fun stop(m: MediaState) { m.generation++; m.isDeferred = null; m.waitsForSource = false; if (m.isOpen) { m.isOpen = false; all.remove(m.id); send(m, "close"); page.slots.again() }; hold(m, false) }

    /** The steps of `load()`. */
    fun load(m: MediaState) {
        stop(m); m.epoch++
        poster(m)
        if (m.network == MediaState.LOADING || m.network == MediaState.IDLE) event(m, "abort")
        if (m.network != MediaState.EMPTY) {
            event(m, "emptied")
            m.network = MediaState.EMPTY
            if (m.ready != MediaState.NOTHING) { m.ready = MediaState.NOTHING; m.window.call("mediaTracks", m.element, "reset", false, false) }
            if (!m.isPaused) { m.isPaused = true; endPlayed(m); settle(m, "AbortError", "The play() request was interrupted by a new load request.") }
            m.isSeeking = false
            if (m.place != 0.0) { m.place = 0.0; event(m, "timeupdate") }
            m.startAt = 0.0
            m.duration = Double.NaN; m.width = 0; m.height = 0; m.buffered = emptyList(); m.played.clear(); m.isEnded = false; m.isWaiting = false; m.hasPicture = false; m.hasSound = false
            m.window.geometry.layout.kindChanged(m.element)
        } else settle(m, "AbortError", "The play() request was interrupted by a new load request.")
        m.rate = m.usualRate; m.error = null; m.autoplays = true
        select(m)
    }

    private fun select(m: MediaState) {
        m.network = MediaState.NO_SOURCE; m.showsPoster = true
        hold(m, true)
        val g = ++m.generation
        page.soon {
            if (g != m.generation) return@soon
            val e = m.element
            m.lastSource = null
            when {
                m.streamed != null -> { m.network = MediaState.LOADING; event(m, "loadstart"); (m.streamed as? String).let { u -> if (u == null) fail(m, g, "KiteWeb plays no stream that a script makes.") else { m.url = u; m.source = null; fetch(m, g) } } }
                e.attribute("src") != null -> {
                    m.network = MediaState.LOADING; event(m, "loadstart")
                    val s = e.attribute("src")!!
                    val u = if (s.isEmpty()) null else page.resolve(e.ownerDocument, s)
                    if (u == null) fail(m, g, "MEDIA_ELEMENT_ERROR: Empty src attribute") else { m.url = u; m.source = null; fetch(m, g) }
                }
                e.children.any { it is KiteElement && it.isHtml("source") } -> { m.network = MediaState.LOADING; event(m, "loadstart"); nextSource(m, g) }
                else -> { m.network = MediaState.EMPTY; hold(m, false) }
            }
        }
    }

    private fun nextSource(m: MediaState, g: Int) {
        var at: KiteNode? = m.lastSource.let { if (it == null) m.element.firstChild else it.nextSibling }
        while (at != null) {
            val s = at
            at = s.nextSibling
            if (s !is KiteElement || !s.isHtml("source")) continue
            m.lastSource = s
            val media = s.attribute("media")
            val misses = media != null && !MediaList.parse(media).matches(m.window.styles.tree.environment)
            val src = s.attribute("src").orEmpty()
            val u = if (src.isEmpty()) null else page.resolve(s.ownerDocument, src)
            val type = s.attribute("type")
            if (misses || u == null || !type.isNullOrEmpty() && kinds!!.answer(type).isEmpty()) { sourceFailed(m, s); page.soon { if (g == m.generation) nextSource(m, g) }; return }
            m.url = u; m.source = s; fetch(m, g)
            return
        }
        m.source = null; m.waitsForSource = true
        m.network = MediaState.NO_SOURCE; m.showsPoster = true
        later(m) { if (g == m.generation && m.waitsForSource) hold(m, false) }
    }
    private fun sourceFailed(m: MediaState, s: KiteElement) = later(m) { m.window.fire(s, "error") }

    /** The present source does not work. The state changes at once, and the events come after it. */
    private fun fail(m: MediaState, g: Int, message: String) {
        if (g != m.generation) return
        if (m.isOpen) { m.isOpen = false; all.remove(m.id); send(m, "close"); page.slots.again() }
        val s = m.source
        if (s != null) {
            if (s.parent === m.element) sourceFailed(m, s)
            page.soon { if (g == m.generation) nextSource(m, g) }
            return
        }
        m.error = MediaFault(4, message)
        m.network = MediaState.NO_SOURCE; m.showsPoster = true
        val e = m.epoch
        later(m) { if (e == m.epoch) { settleNow(m, "NotSupportedError", "Failed to load because no supported source was found."); m.window.fire(m.element, "error"); hold(m, false) } }
    }
    private fun settleNow(m: MediaState, error: String?, message: String) { if (m.window.realm >= 0) (m.window.call("mediaTake", m.element) as? Number)?.toDouble()?.let { if (it >= 0) m.window.call("mediaSettle", it, error, message) } }

    private fun fetch(m: MediaState, g: Int) {
        val waits = m.element.attribute("preload")?.lowercaseAscii() == "none" && m.element.attribute("autoplay") == null && m.isPaused && !showsControls(m)
        val begin = { if (g == m.generation) open(m, g) }
        if (waits) { m.isDeferred = begin; m.network = MediaState.IDLE; event(m, "suspend"); later(m) { if (g == m.generation && m.isDeferred != null) hold(m, false) } } else begin()
    }
    private fun wake(m: MediaState) { val f = m.isDeferred ?: return; m.isDeferred = null; m.network = MediaState.LOADING; f() }

    private fun open(m: MediaState, g: Int) {
        val u = KiteUrl.parse(m.url)
        if (u == null || !m.window.policy.allows("media-src", m.url, Guard(m.element))) { fail(m, g, "The page's own rules refuse this address."); return }
        all[m.id] = m; m.isOpen = true
        when (u.scheme) {
            "blob", "data" -> page.loads.whole(m.window, m.url, "video", false) { a ->
                if (g != m.generation) return@whole
                if (a.error != null) { fail(m, g, a.error); return@whole }
                // Pieces, so that no message is as large as the film.
                for (i in a.body.indices step PIECE) send(m, "bytes", bytes = a.body.copyOfRange(i, minOf(a.body.size, i + PIECE)))
                begin(m, "")
            }
            else -> begin(m, m.url)
        }
    }
    private fun begin(m: MediaState, url: String) {
        send(m, "volume", number = if (m.isMuted) 0.0 else m.volume)
        send(m, "rate", if (m.keepsPitch) "pitch" else "", m.rate)
        send(m, "loop", number = if (m.element.attribute("loop") != null) 1.0 else 0.0)
        send(m, "open", url, bytes = (m.element.attribute("crossorigin")?.lowercaseAscii() ?: "").encodeToByteArray())
        if (!m.isPaused) send(m, "play")
    }

    // ---- What the player says ----

    fun receive(t: ToPage.Media) {
        val m = all[t.id] ?: return
        val n = t.numbers.map { it.toDoubleOrNull() ?: Double.NaN }
        when (t.event) {
            "ready" -> {
                m.duration = if (n[0].isNaN()) Double.POSITIVE_INFINITY else n[0]
                m.width = n[1].toInt(); m.height = n[2].toInt(); m.hasPicture = n[1] > 0; m.hasSound = n[3] != 0.0; m.canSeek = n[4] != 0.0
                m.place = 0.0; m.placeAt = page.now()
                later(m) { if (m.isOpen) isReady(m) }
            }
            "time" -> {
                val before = m.place
                if (!m.isSeeking && !m.isPaused && !m.isEnded) { m.place = n[0]; m.placeAt = page.now() }
                m.buffered = n.drop(1).chunked(2).filter { it.size == 2 && it[1] > it[0] }.map { it[0] to it[1] }
                if (m.network == MediaState.LOADING) event(m, "progress")
                // The player goes round by itself, without a gap.
                if (!m.isSeeking && !m.isPaused && m.place < before - minOf(0.3, m.duration / 4) && m.element.attribute("loop") != null) { event(m, "seeking"); event(m, "timeupdate"); event(m, "seeked"); if (m.playedFrom >= 0) { m.played.add(m.playedFrom to m.duration); m.playedFrom = 0.0 } }
                if (!m.isPaused && !m.isSeeking && (m.place != before)) { event(m, "timeupdate"); tell(m) }
            }
            "loaded" -> if (m.network == MediaState.LOADING) { event(m, "progress"); val g = m.generation; later(m) { if (g == m.generation && m.network == MediaState.LOADING) { m.network = MediaState.IDLE; m.window.fire(m.element, "suspend") } } }
            "waiting" -> if (!m.isWaiting) { m.isWaiting = true; if (m.ready > MediaState.CURRENT) { m.ready = MediaState.CURRENT; if (!m.isPaused && !m.isEnded) { event(m, "timeupdate"); event(m, "waiting") } } }
            "playing" -> { m.isWaiting = false; m.placeAt = page.now(); if (m.ready == MediaState.CURRENT) { m.ready = MediaState.ENOUGH; event(m, "canplay"); if (!m.isPaused) event(m, "playing"); event(m, "canplaythrough") } }
            // The person used the controls.
            "play" -> if (m.isPaused) start(m)
            "pause" -> if (!m.isPaused) pause(m, tells = false)
            "volume" -> { m.volume = n[0].coerceIn(0.0, 1.0); m.mutes = n[1] != 0.0; event(m, "volumechange") }
            "rate" -> { m.rate = n[0]; event(m, "ratechange") }
            "seeking" -> { if (!m.isSeeking) { m.isSeeking = true; event(m, "seeking") }; m.place = n[0]; m.placeAt = page.now() }
            "seeked" -> if (m.isSeeking) {
                m.place = n[0]; m.placeAt = page.now(); m.isSeeking = false
                if (!m.isPaused) m.playedFrom = m.place
                if (m.ready == MediaState.METADATA || m.ready == MediaState.CURRENT) m.ready = MediaState.ENOUGH
                event(m, "timeupdate"); event(m, "seeked"); tell(m)
            }
            "ended" -> {
                m.place = if (m.duration.isFinite()) m.duration else m.place
                if (!m.duration.isFinite()) { m.duration = m.place; event(m, "durationchange") }
                endPlayed(m); m.isEnded = true
                event(m, "timeupdate")
                later(m) { if (m.isEnded && !m.isPaused) { m.isPaused = true; m.window.fire(m.element, "pause"); settle(m, "AbortError", "The media ended.") } }
                event(m, "ended"); tell(m)
            }
            "error" -> {
                val text = t.numbers.getOrNull(1).orEmpty()
                if (m.ready == MediaState.NOTHING) fail(m, m.generation, text)
                else { m.error = MediaFault(n[0].toInt(), text); m.network = MediaState.IDLE; event(m, "error"); hold(m, false) }
            }
        }
    }
    private fun isReady(m: MediaState) {
        val g = m.generation; val w = m.window
        m.ready = MediaState.METADATA
        w.geometry.layout.kindChanged(m.element); page.slots.again()
        w.call("mediaTracks", m.element, "ready", m.hasPicture, m.hasSound)
        w.fire(m.element, "durationchange"); if (m.hasPicture) event(m, "resize")
        event(m, "loadedmetadata")
        later(m) {
            if (g != m.generation) return@later
            // `film.mp4#t=10` begins there.
            val from = if (m.startAt > 0) m.startAt else KiteUrl.parse(m.url)?.hash.orEmpty().removePrefix("#").split('&').lastOrNull { it.startsWith("t=") }?.let { KiteUrl.utf8Decode(KiteUrl.percentDecode(it.drop(2))) }?.let { moment(it.substringBefore(',')) } ?: 0.0
            m.startAt = 0.0
            if (from > 0) seek(m, from)
            m.ready = MediaState.CURRENT
            if (!m.isSeeking) m.showsPoster = m.isPaused && m.poster != null
            event(m, "loadeddata")
            later(m) {
                if (g != m.generation) return@later
                hold(m, false)
                m.ready = MediaState.ENOUGH
                event(m, "canplay")
                if (!m.isPaused) { event(m, "playing"); settle(m, null) }
                event(m, "canplaythrough")
                autoplay(m); page.slots.again()
            }
        }
    }
    private fun moment(s: String): Double? { val p = s.removePrefix("npt:").split(':').map { it.toDoubleOrNull() ?: return null }; return p.fold(0.0) { a, b -> a * 60 + b } }

    /** Tells the script side where the video is, for its captions. */
    private fun tell(m: MediaState) { if (m.window.realm >= 0) later(m) { m.window.call("mediaTime", m.element, place(m), !m.isPaused && !m.isSeeking, m.rate, m.isSeeking) } }

    // ---- What scripts ask ----

    /** Sound without a tap is for nobody. A silent video may play. */
    private fun mayPlay(m: MediaState) = kinds?.needsTap != true || m.isMuted || m.volume == 0.0 || m.ready >= MediaState.METADATA && !m.hasSound || page.wasTapped

    private fun autoplay(m: MediaState) { if (m.autoplays && m.isPaused && m.element.attribute("autoplay") != null && mayPlay(m)) { start(m) } }

    fun play(m: MediaState): String? {
        if (m.error?.code == 4) return "NotSupportedError"
        if (!isOn) return "NotSupportedError"
        if (m.isPaused && !mayPlay(m)) return "NotAllowedError"
        if (m.network == MediaState.EMPTY) select(m)
        wake(m)
        if (m.isEnded && m.rate >= 0) seek(m, 0.0)
        if (m.isPaused) start(m) else if (m.ready >= MediaState.FUTURE) settle(m, null)
        m.autoplays = false
        return null
    }
    private fun start(m: MediaState) {
        m.isPaused = false; m.isEnded = false; m.autoplays = false
        m.place = m.place.also { m.placeAt = page.now() }; m.playedFrom = m.place
        if (m.showsPoster) { m.showsPoster = false; page.slots.again(); page.loop.wantFrame() }
        event(m, "play")
        if (m.ready >= MediaState.FUTURE) { event(m, "playing"); settle(m, null) } else event(m, "waiting")
        if (m.isOpen) send(m, "play")
        tell(m)
    }
    fun pause(m: MediaState, tells: Boolean = true) {
        if (m.network == MediaState.EMPTY) select(m)
        m.autoplays = false
        if (m.isPaused) return
        m.place = place(m); m.placeAt = page.now()
        m.isPaused = true; endPlayed(m)
        event(m, "timeupdate"); event(m, "pause")
        settle(m, "AbortError", "The play() request was interrupted by a call to pause().")
        if (tells && m.isOpen) send(m, "pause")
        tell(m)
    }
    fun seek(m: MediaState, to: Double, isFast: Boolean = false) {
        if (m.ready == MediaState.NOTHING) { m.startAt = to; return }
        if (!m.canSeek && to != 0.0) return
        endPlayed(m)
        val end = if (m.duration.isFinite()) m.duration else Double.MAX_VALUE
        m.isSeeking = true; m.place = to.coerceIn(0.0, end); m.placeAt = page.now()
        if (m.isEnded && to < end) m.isEnded = false
        if (m.showsPoster) { m.showsPoster = false; page.slots.again() }
        event(m, "seeking")
        send(m, "seek", if (isFast) "fast" else "", m.place)
        tell(m)
    }
    fun rate(m: MediaState, r: Double) { if (r == m.rate) return; m.place = place(m); m.placeAt = page.now(); m.rate = r; event(m, "ratechange"); if (m.isOpen) send(m, "rate", if (m.keepsPitch) "pitch" else "", r); tell(m) }
    fun pitch(m: MediaState, keeps: Boolean) { m.keepsPitch = keeps; if (m.isOpen) send(m, "rate", if (keeps) "pitch" else "", m.rate) }
    fun volume(m: MediaState, v: Double, muted: Boolean) {
        if (v == m.volume && muted == m.isMuted) return
        m.volume = v; m.mutes = muted; event(m, "volumechange")
        if (m.isOpen) send(m, "volume", number = if (muted) 0.0 else v)
        // What began to play because it was silent, has to stay silent without a tap.
        if (!m.isPaused && !mayPlay(m)) pause(m)
    }
    fun captions(m: MediaState, text: String) { if (m.isOpen) send(m, "captions", text) }

    /** Where the video is now. It stays the same while one task runs. */
    fun place(m: MediaState): Double {
        if (m.ready == MediaState.NOTHING) return m.startAt
        if (m.isPaused || m.isSeeking || m.isWaiting || m.isEnded || m.ready < MediaState.FUTURE) return m.place
        if (m.turn != page.loop.turn) { m.turn = page.loop.turn; m.seen = (m.place + minOf(1000.0, page.now() - m.placeAt) / 1000 * m.rate).coerceIn(0.0, if (m.duration.isFinite()) m.duration else Double.MAX_VALUE) }
        return m.seen
    }
    fun played(m: MediaState): List<Pair<Double, Double>> {
        val l = ArrayList(m.played); if (m.playedFrom >= 0) { val p = place(m); if (p > m.playedFrom) l.add(m.playedFrom to p) }
        l.sortBy { it.first }
        val r = ArrayList<Pair<Double, Double>>()
        for (p in l) if (r.isNotEmpty() && p.first <= r.last().second) r[r.size - 1] = r.last().first to maxOf(r.last().second, p.second) else r.add(p)
        return r
    }
    private fun endPlayed(m: MediaState) { if (m.playedFrom < 0) return; val all = played(m); m.played.clear(); m.played.addAll(all); m.playedFrom = -1.0 }

    private companion object { const val PIECE = 1 shl 20 }
}

internal fun Behaviours.media() {
    val a = "HTMLMediaElement"
    fun ranges(l: List<Pair<Double, Double>>) = ScriptJson(l.joinToString(",", "[", "]") { "${it.first},${it.second}" })
    get<KiteElement>("$a.error") { page.medias.known(it)?.error }
    get<KiteElement>("$a.currentSrc") { page.medias.known(it)?.url.orEmpty() }
    get<KiteElement>("$a.networkState") { page.medias.known(it)?.network ?: 0 }
    get<KiteElement>("$a.readyState") { page.medias.known(it)?.ready ?: 0 }
    get<KiteElement>("$a.seeking") { page.medias.known(it)?.isSeeking == true }
    get<KiteElement>("$a.duration") { page.medias.known(it)?.duration ?: Double.NaN }
    get<KiteElement>("$a.paused") { page.medias.known(it)?.isPaused != false }
    get<KiteElement>("$a.ended") { page.medias.known(it)?.isEnded == true }
    get<KiteElement>("$a.currentTime") { e -> page.medias.known(e)?.let { page.medias.place(it) } ?: 0.0 }
    set<KiteElement>("$a.currentTime") { e, c -> page.medias.seek(page.medias.of(e), c.number(0)) }
    on<KiteElement>("$a.fastSeek") { e, c -> page.medias.seek(page.medias.of(e), c.number(0), true); Undefined }
    get<KiteElement>("$a.defaultPlaybackRate") { page.medias.known(it)?.usualRate ?: 1.0 }
    set<KiteElement>("$a.defaultPlaybackRate") { e, c -> val m = page.medias.of(e); if (m.usualRate != c.number(0)) { m.usualRate = c.number(0); page.loop.post { fire(e, "ratechange") } } }
    get<KiteElement>("$a.playbackRate") { page.medias.known(it)?.rate ?: 1.0 }
    set<KiteElement>("$a.playbackRate") { e, c ->
        val r = c.number(0)
        if (r != 0.0 && r !in 0.0625..16.0) throw ScriptError("NotSupportedError", "Failed to set the 'playbackRate' property on 'HTMLMediaElement': The provided playback rate ($r) is not in the supported playback range.")
        page.medias.rate(page.medias.of(e), r)
    }
    get<KiteElement>("$a.preservesPitch") { page.medias.known(it)?.keepsPitch != false }
    set<KiteElement>("$a.preservesPitch") { e, c -> page.medias.pitch(page.medias.of(e), c.flag(0)) }
    get<KiteElement>("$a.volume") { page.medias.known(it)?.volume ?: 1.0 }
    set<KiteElement>("$a.volume") { e, c ->
        val v = c.number(0)
        if (v !in 0.0..1.0) throw ScriptError("IndexSizeError", "Failed to set the 'volume' property on 'HTMLMediaElement': The volume provided ($v) is outside the range [0, 1].")
        val m = page.medias.of(e); page.medias.volume(m, v, m.isMuted)
    }
    get<KiteElement>("$a.muted") { page.medias.known(it)?.isMuted ?: (it.attribute("muted") != null) }
    set<KiteElement>("$a.muted") { e, c -> val m = page.medias.of(e); page.medias.volume(m, m.volume, c.flag(0)) }
    get<KiteElement>("$a.preload") { e -> when (e.attribute("preload")?.lowercaseAscii()) { "none" -> "none"; "", "auto" -> "auto"; else -> "metadata" } }
    set<KiteElement>("$a.preload") { e, c -> e.setAttribute("preload", c.text(0)) }
    on<KiteElement>("$a.load") { e, _ -> page.medias.load(page.medias.of(e)); Undefined }
    on<KiteElement>("$a.canPlayType") { _, c -> page.medias.kinds?.answer(c.text(0)).orEmpty() }
    on<KiteElement>("$a.pause") { e, _ -> page.medias.pause(page.medias.of(e)); Undefined }
    get<KiteElement>("HTMLVideoElement.videoWidth") { page.medias.known(it)?.width ?: 0 }
    get<KiteElement>("HTMLVideoElement.videoHeight") { page.medias.known(it)?.height ?: 0 }
    get<MediaFault>("MediaError.code") { it.code }
    get<MediaFault>("MediaError.message") { it.message }
    internalsOfMedia(::ranges)
}
private fun Behaviours.internalsOfMedia(ranges: (List<Pair<Double, Double>>) -> Any) {
    fun one(name: String, f: Window.(KiteElement, CallFrame) -> Any?) = add("KiteInternals.$name") { _, c -> f(page.objectAt(c.host(0)) as KiteElement, c) }
    one("mediaPlay") { e, _ -> page.medias.play(page.medias.of(e)) }
    one("mediaRanges") { e, c ->
        val m = page.medias.known(e)
        ranges(when { m == null || m.ready == 0 -> emptyList(); c.int(1) == 0 -> m.buffered; c.int(1) == 1 -> page.medias.played(m); !m.canSeek || !m.duration.isFinite() -> emptyList(); else -> listOf(0.0 to m.duration) })
    }
    one("mediaSource") { e, c -> val m = page.medias.of(e); m.streamed = if (c.isNull(1)) null else c.text(1).ifEmpty { true }; page.medias.load(m); Undefined }
    one("mediaCaptions") { e, c -> page.medias.captions(page.medias.of(e), c.text(1)); Undefined }
    one("mediaPlace") { e, _ -> page.medias.known(e)?.let { page.medias.place(it) } ?: 0.0 }
}
