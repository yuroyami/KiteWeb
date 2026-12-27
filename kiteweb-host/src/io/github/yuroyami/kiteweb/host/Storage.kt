package io.github.yuroyami.kiteweb.host

import io.github.yuroyami.kiteweb.base.*
import io.github.yuroyami.kiteweb.protocol.*
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray

/** Where cookies and the storage of sites live. */
public class KiteWebStorage private constructor(internal val folder: String?, /** Foreign sites stay signed in after a restart. */ internal val keepsForeignSites: Boolean) {
    public companion object {
        /** Everything ends with the engine. The disk is never touched. */
        public fun inMemory(): KiteWebStorage = KiteWebStorage(null, false)
        /**
         * Keeps the data in [folder], which belongs to this engine alone. With [foreignSites] false the data of foreign
         * sites stays in memory.
         */
        public fun onDisk(folder: String, foreignSites: Boolean = true): KiteWebStorage = KiteWebStorage(folder, foreignSites)
    }
}

/** What the engine keeps for one site: how much, and when it was last visited. */
public class SiteData internal constructor(/** The site, such as `https://example.com`. */ public val site: String, /** About how many bytes. */ public val bytes: Long, /** Milliseconds since 1970. */ public val visited: Long, public val isForeign: Boolean)

/** The data of one site around the page. */
internal class SiteStore(val site: String, now: () -> Long) {
    val cookies = CookieJar(now)
    /** The local storage of each origin that was in the page. */
    val local = HashMap<String, LinkedHashMap<String, String>>()
    var visited = now()
    var isForeign = true
    var isChanged = false
    /** The databases of each origin that was in the page. */
    private val bases = HashMap<String, Databases<KiteWebPage.Part>>()
    var onDatabase: () -> Unit = {}
    var isDatabaseChanged = false
    fun databases(origin: String): Databases<KiteWebPage.Part> = bases.getOrPut(origin) { Databases(DATABASE_LIMIT, { isDatabaseChanged = true; onDatabase() }) { part, m -> part.runner?.send(m) } }
    val isWriting: Boolean get() = bases.values.any { it.isBusy }
    fun clearDatabases() { bases.clear(); isDatabaseChanged = false }
    fun databaseBytes(): ByteArray = ByteWriter(4096).also { o -> o.int(1); o.list(bases.entries) { text(it.key); bytes(it.value.toBytes()) } }.toByteArray()
    fun loadDatabases(data: ByteArray) { val r = ByteReader(data); if (r.int() != 1) throw ProtocolException("an unknown file"); for ((o, b) in r.list { text() to bytes() }) databases(o).load(b); isDatabaseChanged = false }
    val bytes: Long get() = bases.values.sumOf { it.bytes } + cookies.cookies.sumOf { it.name.length + it.value.length + 60L } + local.values.sumOf { m -> m.entries.sumOf { (it.key.length + it.value.length) * 2L } }

    fun toBytes(now: Long): ByteArray = ByteWriter(1024).also { o ->
        o.int(1); o.text(site); o.long(visited); o.flag(isForeign)
        // A cookie of the session ends with the app, as in other browsers that start anew.
        o.list(cookies.cookies.filter { it.expires != null && it.expires > now }) { it.write(this) }
        o.list(local.entries.filter { it.value.isNotEmpty() }) { e -> text(e.key); pairs(e.value.entries.map { it.key to it.value }) }
    }.toByteArray()
    companion object {
        fun of(bytes: ByteArray, now: () -> Long): SiteStore {
            val r = ByteReader(bytes); if (r.int() != 1) throw ProtocolException("an unknown file")
            val s = SiteStore(r.text(), now); s.visited = r.long(); s.isForeign = r.flag()
            s.cookies.load(r.list { Cookie.read(this) })
            for ((o, l) in r.list { text() to pairs() }) s.local[o] = LinkedHashMap<String, String>().also { m -> for ((k, v) in l) m[k] = v }
            return s
        }
    }
}

/** All sites of an engine. Only the host lane uses it. */
internal class Sites(private val storage: KiteWebStorage, private val now: () -> Long, private val log: (String) -> Unit) {
    private val all = HashMap<String, SiteStore>()
    private var isRead = false
    var onDirty: () -> Unit = {}

    /** The data for pages under [site], the site in the address bar. */
    fun of(site: String): SiteStore { read(); return all.getOrPut(site) { SiteStore(site, now).also { watch(it) } } }
    fun list(): List<SiteData> { read(); return all.values.filter { it.bytes > 0 }.map { SiteData(it.site, it.bytes, it.visited, it.isForeign) }.sortedByDescending { it.visited } }
    fun visit(s: SiteStore, isForeign: Boolean) { s.visited = now(); s.isForeign = isForeign; if (s.bytes > 0) changed(s) }
    fun changed(s: SiteStore) { s.isChanged = true; onDirty() }
    private fun watch(s: SiteStore) { s.cookies.onChange = { changed(s) }; s.onDatabase = { onDirty() } }
    /** Empties the stores and keeps the objects, because open pages hold them. */
    fun clear(site: String?) {
        read()
        for (s in all.values.toList()) if (site == null || s.site == site) { s.cookies.onChange = {}; s.cookies.clear(); s.local.clear(); s.clearDatabases(); watch(s); s.isChanged = false; for (it in listOfNotNull(file(s.site), file(s.site, DATABASES))) try { SystemFileSystem.delete(it, mustExist = false) } catch (e: Exception) { log("The data of ${s.site} is still on the disk: ${e.message}") } }
    }

    private fun file(site: String, ending: String = ".kws"): Path? = storage.folder?.let { Path(it, "sites", KiteUrl.percentEncode(site, { c -> !(c in 'a'.code..'z'.code || c in '0'.code..'9'.code || c == '.'.code || c == '-'.code) }).take(200) + ending) }
    private fun read() {
        if (isRead) return
        isRead = true
        val dir = storage.folder?.let { Path(it, "sites") } ?: return
        try {
            if (!SystemFileSystem.exists(dir)) return
            for (f in SystemFileSystem.list(dir)) {
                if (!f.name.endsWith(".kws")) continue
                try {
                    val s = SiteStore.of(SystemFileSystem.source(f).buffered().use { it.readByteArray() }, now)
                    // A foreign site that nobody visited for thirty days goes away.
                    if (s.isForeign && now() - s.visited > MONTH || s.isForeign && !storage.keepsForeignSites) { SystemFileSystem.delete(f); SystemFileSystem.delete(file(s.site, DATABASES)!!, mustExist = false) } else {
                        all[s.site] = s; watch(s)
                        val d = file(s.site, DATABASES)!!
                        if (SystemFileSystem.exists(d)) try { s.loadDatabases(SystemFileSystem.source(d).buffered().use { it.readByteArray() }) } catch (e: ProtocolException) { s.clearDatabases(); log("The damaged databases of ${s.site} were removed."); SystemFileSystem.delete(d) }
                    }
                } catch (e: ProtocolException) { log("A damaged file with the data of a site was removed."); SystemFileSystem.delete(f) }
            }
        } catch (e: Exception) { log("The data of sites cannot be read: ${e.message}") }
    }
    /** Writes what changed. */
    fun save() {
        val dir = storage.folder?.let { Path(it, "sites") }
        for (s in all.values) {
            // A database waits until no transaction writes in it. The end of that one calls again.
            val hasBases = s.isDatabaseChanged && !s.isWriting
            if (!s.isChanged && !hasBases) continue
            s.isChanged = false; if (hasBases) s.isDatabaseChanged = false
            if (dir == null || s.isForeign && !storage.keepsForeignSites) continue
            try {
                SystemFileSystem.createDirectories(dir)
                fun write(to: Path, bytes: ByteArray) { val part = Path(dir, to.name + ".part"); SystemFileSystem.sink(part).buffered().use { it.write(bytes) }; SystemFileSystem.atomicMove(part, to) }
                // The databases are read together with the file of the site, so that file must be there as well.
                write(file(s.site)!!, s.toBytes(now()))
                if (hasBases) write(file(s.site, DATABASES)!!, s.databaseBytes())
            } catch (e: Exception) { log("The data of ${s.site} cannot be written: ${e.message}") }
        }
    }
    private companion object { const val DATABASES = ".kwd"; const val MONTH = 30L * 24 * 3600 * 1000 }
}

/** How many bytes the databases of one origin can hold. They are in memory while the engine runs. */
internal const val DATABASE_LIMIT: Long = 64L shl 20
/** How many characters one origin can keep in its local storage, as in other browsers. */
internal const val LOCAL_LIMIT: Int = 5 * 1024 * 1024

/** Targets that mean a page around the frame. */
internal val NEAR: Set<String> = setOf("_top", "_parent")
/** How many frames of other origins stand in a page at once. */
internal const val FRAMES: Int = 60
