package io.github.yuroyami.kiteweb.host

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.protocol.*
import kotlinx.coroutines.*

/** What the engine does with pages that do not belong to the app. */
public enum class Foreign {
    /** They open and run their scripts in the cage. This is experimental until version 1.0. */
    Full,
    /** They open without scripts. */
    NoScripts,
    /** They do not open. */
    Off,
}

/** Who shows the pages of strangers on an iPhone or iPad. Rule 2.5.6 of Apple's App Review asks apps that browse the web to use WebKit. */
public enum class ForeignOnIos {
    /** This engine, as everywhere else. The app then has to pass the review with it. */
    SameEngine,
    /** The sheet of the system, `SFSafariViewController`. The app cannot see or change what is in it. */
    SystemSheet,
}

/** A script engine for pages. */
public interface KiteWebScripts

/** Something that the app serves at an `app://` address. */
public class AppContent(public val bytes: ByteArray, /** A MIME type, or null to take it from the name. */ public val type: String? = null, public val headers: List<Pair<String, String>> = emptyList())

internal fun interface AppSource { suspend fun answer(path: String): AppContent? }

/** The settings of an engine, which stay as they are after it was made. */
public class KiteWebConfig @InternalKiteWebApi constructor(internal val foreign: Foreign) {
    internal val apps = HashMap<String, AppSource>()
    internal val sites = ArrayList<Pair<Address, Boolean>>()
    private val insecure = ArrayList<Address>()
    internal var loader: KiteWebLoader? = null
    internal var requestFilter: ((PageRequest) -> Boolean)? = null
    internal var hasScripts = false
    internal var media: KiteWebMedia? = null
    @InternalKiteWebApi public var maker: PageHalfMaker? = null
    /** Lets pages open windows without a tap. Only tests want that. */
    @InternalKiteWebApi
    public var windowsNeedNoTap: Boolean = false
    internal var rules: Pair<String, ByteArray>? = null
    internal var log: (String) -> Unit = {}

    /** The languages of the person, first choice first. */
    public var languages: List<String> = listOf("en-US", "en")
    /**
     * Who shows the pages of strangers on an iPhone or iPad. As long as an app has not said it, this engine shows them, and
     * in debug builds the bar names the rule of Apple.
     */
    public var foreignOnIos: ForeignOnIos? = null
    /** How many pages with scripts live at once. When there are more, the hidden page that was shown longest ago closes. */
    public var livePages: Int = 8
    /** The largest answer that a page can load, in bytes. */
    public var answerLimit: Long = 256L shl 20
    /** How much of the network's answers stays in memory, in bytes. */
    public var cacheSize: Long = 48L shl 20
    /** The memory of one page without its scripts, in bytes. */
    public var pageMemory: Long = 512L shl 20
    /** The block of memory of the scripts of one page, a power of two in bytes. */
    public var scriptMemory: Int = 256 shl 20

    /**
     * Serves pages of the app at `app://[name]/`. [read] gets a path such as `/index.html` and gives the bytes, or null
     * when there is nothing. [fallback] names a path such as `/index.html` that answers for unknown paths without an extension, as
     * an app with one page needs it.
     */
    public fun app(name: String, fallback: String? = null, read: suspend (path: String) -> ByteArray?) {
        serve(name) { path -> (read(path) ?: if (fallback != null && '.' !in path.substringAfterLast('/')) read(fallback) else null)?.let { AppContent(it, if (fallback != null && '.' !in path.substringAfterLast('/')) "text/html" else null) } }
    }
    /** The same for answers with a type and headers of their own. */
    public fun serve(name: String, answer: suspend (path: String) -> AppContent?) {
        require(name.isNotEmpty() && name.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.' }) { "'$name' cannot name content of the app. Use small letters, digits, dots and hyphens." }
        apps[name] = AppSource(answer)
        sites.add(Address.of("app://$name") to true)
    }
    /** Makes [address], such as `https://help.example.com`, a page of the app. It can then use what the app gives it. */
    public fun site(address: String, scripts: Boolean) { sites.add(Address.of(address) to scripts) }
    /** Lets pages at [address] load without HTTPS, and lets foreign pages reach it when it is a private address. Meant for tests. */
    public fun insecure(address: String) { insecure.add(Address.of(address)) }
    /** Runs scripts with [engine]. Without this line, pages are documents only. */
    public fun scripts(@Suppress("UNUSED_PARAMETER") engine: KiteWebScripts) { hasScripts = true }
    /** Plays videos and sounds of the app's own pages with [player]. Without this line, pages see that they have no video. */
    public fun media(player: KiteWebMedia) { media = player }
    /** Brings answers from the network with [loader]. */
    public fun loader(loader: KiteWebLoader) { this.loader = loader }
    /** Asks [allow] before each request. This is the place for a block list. It runs on a thread of the engine. */
    public fun requests(allow: (PageRequest) -> Boolean) { requestFilter = allow }
    /**
     * Loads newer rules for sites, and the switch for features with a known hole, from [address]. [key] is the public key
     * of the signature, 64 hexadecimal digits.
     */
    public fun rules(address: String, key: String) { rules = address to requireNotNull(Rules.hex(key)?.takeIf { it.size == 32 }) { "The key has to have 64 hexadecimal digits." } }
    /** Gets the messages of the engine for developers. */
    public fun log(write: (String) -> Unit) { log = write }

    internal fun isInsecure(url: KiteUrl) = insecure.any { it.covers(url) }
    internal fun isAllowedPrivate(url: KiteUrl) = isInsecure(url)
}

/**
 * Holds what the pages of one app share: rights, cookies, storage, cache and the network. An app needs one engine.
 * Close it when no page needs it any more.
 */
public class KiteWebEngine @InternalKiteWebApi constructor(public val storage: KiteWebStorage, internal val config: KiteWebConfig) : AutoCloseable {
    internal val job = SupervisorJob()
    /** All of the host half runs here, one step after the other. */
    internal val lane: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)
    internal val scope = CoroutineScope(job + lane + CoroutineExceptionHandler { _, e -> config.log("An error inside KiteWeb: ${e.stackTraceToString()}") })
    internal val sites = Sites(storage, ::now) { config.log(it) }
    internal val network = Network(this)
    internal val pages = ArrayList<KiteWebPage>()
    private var rules = Rules.shipped
    private val httpAllowed = HashSet<String>()
    private var saving: Job? = null

    init {
        sites.onDirty = { if (saving?.isActive != true) saving = scope.launch { delay(1000); withContext(NonCancellable) { sites.save() } } }
        val age = (now() - BUILT) / 2_629_800_000L
        if (age >= OLD) config.log("This version of KiteWeb, $VERSION, is $age months old. Newer ones close holes that strangers can know by now.")
        config.rules?.let { (address, key) -> scope.launch { loadRules(address, key) } }
    }

    internal fun now(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

    /** Whether the app named the address of [url], so that its page can use what the app gives. */
    internal fun isOwn(url: KiteUrl): Boolean = config.sites.any { it.first.covers(url) }
    internal fun runsScripts(url: KiteUrl): Boolean {
        if (!config.hasScripts) return false
        val own = config.sites.filter { it.first.covers(url) }
        if (own.isNotEmpty()) return own.last().second
        return config.foreign == Foreign.Full && !rules.isOff("foreign-scripts", VERSION) && rules.site(url.host.orEmpty())?.off?.contains("scripts") != true
    }
    internal fun userAgent(url: KiteUrl): String = rules.site(url.host.orEmpty())?.words?.takeIf { "KiteWeb/" in it } ?: "Mozilla/5.0 ($systemWords) KiteWeb/$VERSION AppleWebKit/537.36 (KHTML, like Gecko) Chrome/${rules.chrome}.0.0.0${if (isPhone) " Mobile" else ""} Safari/537.36"
    internal fun siteCss(url: KiteUrl): String? = rules.site(url.host.orEmpty())?.css
    internal fun isHttpAllowed(url: KiteUrl) = siteOf(url) in httpAllowed
    internal fun allowHttp(url: KiteUrl) { val u = KiteUrl.parse(url.href())!!; u.scheme = "http"; httpAllowed.add(siteOf(u)) }

    private suspend fun loadRules(address: String, key: ByteArray) {
        try {
            val file = config.loader?.load(LoadRequest(address, headers = listOf("Accept" to "*/*"))) { r -> var b = ByteArray(0); if (r.status == 200) while (b.size < 1 shl 20) b += r.read() ?: break; b } ?: return
            val new = Rules.signed(file, key)
            if (new == null) config.log("The rules at $address have no right signature and are not used.") else if (new.number > rules.number) rules = new
        } catch (e: LoadException) { config.log("The rules at $address cannot be loaded: ${e.message}") }
    }

    /** A page without a window, or for a view that comes later. It shows nothing until [KiteWebPage.load]. */
    public fun newPage(): KiteWebPage = KiteWebPage(this).also { p -> scope.launch { pages.add(p) } }

    /** Opens [url] without a window, and waits until all of it has loaded. Close the page after use. */
    public suspend fun open(url: String): KiteWebPage { val p = newPage(); try { p.load(url); p.awaitLoaded() } catch (e: Throwable) { p.close(); throw e }; return p }

    /** An engine with the same settings that keeps everything in memory and shares nothing with this one. */
    public fun privateSession(): KiteWebEngine = KiteWebEngine(KiteWebStorage.inMemory(), config)

    /** The cookies that a page at [url] has, with all that is known of them, for tools and tests. */
    @InternalKiteWebApi
    public suspend fun cookieFacts(url: String): List<Map<String, String?>> = withContext(lane) { sites.of(siteOf(KiteUrl.parse(url)!!)).cookies.cookies.map { c ->
        mapOf("name" to c.name, "value" to c.value, "domain" to (if (c.isHostOnly) c.domain else "." + c.domain), "path" to c.path, "secure" to c.isSecure.toString(), "httpOnly" to c.isHttpOnly.toString(), "expiry" to c.expires?.let { (it / 1000).toString() }, "sameSite" to if (c.sameSite == "Default") "Lax" else c.sameSite)
    } }
    /** Open pages have a copy of what their site stores. */
    private fun forget() { for (p in pages) p.showStorage() }
    /** The sites that keep data, the last visited first. */
    public suspend fun sites(): List<SiteData> = withContext(lane) { sites.list() }
    /** Deletes the cookies, the storage and the cache of [site], such as `https://example.com`. */
    public suspend fun clear(site: String): Unit = withContext(lane) { val s = KiteUrl.parse(site)?.let { siteOf(it) } ?: site; sites.clear(s); network.cache.clear(s); forget() }
    /** Deletes the data of all sites. */
    public suspend fun clearAll(): Unit = withContext(lane) { sites.clear(null); network.cache.clear(); httpAllowed.clear(); forget() }

    /** Gives a page of the app a cookie, in the words of a `Set-Cookie` header, for example to hand over a sign-in. */
    public suspend fun setCookie(url: String, cookie: String): Boolean = withContext(lane) { own(url).let { sites.of(siteOf(it)).cookies.set(it, cookie, false, false) } }
    /** The cookies that a request to a page of the app would carry. */
    public suspend fun cookies(url: String): String = withContext(lane) { own(url).let { sites.of(siteOf(it)).cookies.header(it) } }
    private fun own(url: String): KiteUrl { val u = requireNotNull(KiteUrl.parse(url)) { "'$url' is not an address." }; require(isOwn(u)) { "$url does not belong to the app. Name it with site(...) first." }; return u }

    /** Closes hidden pages with scripts when there are too many. */
    internal fun makeRoom(forPage: KiteWebPage) {
        val live = pages.filter { it.isLive && it.hasScripts && !it.isFramed }
        var over = live.size + 1 - config.livePages
        for (p in live.filter { it !== forPage && !it.isShown && !it.isPinned }.sortedWith(compareBy({ it.wasTyped }, { it.shownAt }))) { if (over <= 0) return; p.sleep(); over-- }
    }

    /** Ends all pages and writes what is not on the disk yet. */
    override fun close() {
        scope.launch { for (p in pages.toList()) p.end(); sites.save(); job.cancel() }
    }

    public companion object {
        public const val VERSION: String = "0.1.0"
        /** The day of this version, in milliseconds since 1970. It changes together with the version. */
        private const val BUILT = 1_798_329_600_000L
        /** After so many months the log warns. */
        private const val OLD = 18
    }
}
