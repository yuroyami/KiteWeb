package io.github.yuroyami.kiteweb.protocol

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/**
 * The databases of one origin, as IndexedDB needs them: stores of records in the order of their keys, indexes, transactions
 * with their locks, and what an ended transaction takes back. Keys and values are texts that the page half made, and the order
 * of the keys is the order of their characters. [send] answers a page half. All calls come from one thread.
 *
 * [most] is how many bytes all of it can hold.
 */
@InternalKiteWebApi
public class Databases<C : Any>(private val most: Long, private val changed: () -> Unit = {}, private val send: (C, ToPage.Database) -> Unit) {
    /** A list that stays in the order of its keys. */
    private class Sorted<V> {
        val keys = ArrayList<String>(); val values = ArrayList<V>()
        val size get() = keys.size
        /** The place of the first key that is not below [key]. */
        fun from(key: String): Int { var a = 0; var b = keys.size; while (a < b) { val m = (a + b) ushr 1; if (keys[m] < key) a = m + 1 else b = m }; return a }
        fun at(key: String): Int = from(key).let { if (it < keys.size && keys[it] == key) it else -1 }
        fun put(key: String, value: V) { val i = from(key); if (i < keys.size && keys[i] == key) values[i] = value else { keys.add(i, key); values.add(i, value) } }
        fun remove(key: String) { val i = at(key); if (i >= 0) { keys.removeAt(i); values.removeAt(i) } }
    }
    private class Row(val key: String, val text: String, val bytes: ByteArray?, /** The keys in each index. */ var marks: Map<String, List<String>>) { val size get() = (key.length + text.length) * 2L + (bytes?.size ?: 0) + marks.values.sumOf { l -> l.sumOf { it.length * 2L } } + 40 }
    /** One place in an index: its key there, and the key in the store. */
    private class Mark(val key: String, val row: String)
    private class Index(var name: String, val about: String, val isUnique: Boolean) { val marks = Sorted<Mark>() }
    private class Store(var name: String, val about: String) { var next = 1.0; val rows = Sorted<Row>(); val indexes = LinkedHashMap<String, Index>() }
    private inner class Base(val name: String) {
        var version = 0.0; val stores = LinkedHashMap<String, Store>()
        val links = ArrayList<Link>(); val works = ArrayList<Work>(); val calls = ArrayDeque<Call>()
    }
    /** An open connection. */
    private inner class Link(val number: Int, val client: C, val base: Base) { var isClosing = false; var hasSeen = true }
    private class Call(val id: Int, val kind: String, val version: Double?, val client: Any) { var isTold = false; var isBlocked = false; var link: Any? = null; var old = 0.0 }
    /** A transaction. */
    private inner class Work(val number: Int, val link: Link, val mode: String, val scope: Set<String>) { var isLive = false; val waiting = ArrayList<FromPage.Database>(); val undo = ArrayList<() -> Unit>(); var call: Call? = null; var hasWritten = false }

    private val bases = LinkedHashMap<String, Base>()
    private val links = HashMap<Int, Link>()
    private val works = HashMap<Pair<Any, Int>, Work>()
    private var lastLink = 0
    /** How many bytes the records take. */
    public var bytes: Long = 0; private set

    private fun tell(c: C, id: Int, kind: String, vararg words: String, bytes: ByteArray? = null) = send(c, ToPage.Database(id, kind, words.toList(), bytes))
    private fun text(d: Double): String = d.toLong().toString()

    /** Takes one message of [client]. */
    public fun take(client: C, m: FromPage.Database) {
        val w = m.words
        when (m.kind) {
            "open", "drop" -> { val b = bases.getOrPut(w[0]) { Base(w[0]) }; b.calls.add(Call(m.id, m.kind, w.getOrNull(1)?.toDoubleOrNull(), client)); next(b) }
            "names" -> tell(client, m.id, "names", *bases.values.map { b -> b.name to (b.works.firstOrNull { it.call != null }?.call?.old ?: b.version) }.filter { it.second > 0 }.flatMap { listOf(it.first, text(it.second)) }.toTypedArray())
            "seen" -> links[w[0].toInt()]?.let { it.hasSeen = true; next(it.base) }
            "close" -> links[w[0].toInt()]?.takeIf { it.client == client }?.let { it.isClosing = true; settle(it) }
            "begin" -> { val l = links[w[0].toInt()]?.takeIf { it.client == client } ?: return
                val t = Work(w[1].toInt(), l, w[2], w.drop(3).toSet()); works[client to t.number] = t; l.base.works.add(t); start(l.base) }
            "commit", "abort" -> works[client to w[0].toInt()]?.let { if (m.kind == "abort") end(it, false) else if (it.isLive) end(it, true) else it.waiting.add(m) }
            else -> { val t = works[client to w[0].toInt()] ?: return; if (t.isLive) run(t, m) else t.waiting.add(m) }
        }
    }

    /** The page half [client] is gone: its transactions end without effect, and its connections close. */
    public fun gone(client: C) {
        for (t in works.values.filter { it.link.client == client }) end(t, false, isTold = false)
        for (b in bases.values.toList()) { b.calls.removeAll { it.client == client && it !== b.calls.firstOrNull() }; val c = b.calls.firstOrNull(); if (c != null && c.client == client && c.link == null) b.calls.removeFirst() }
        for (l in links.values.filter { it.client == client }) { l.isClosing = true; settle(l) }
        for (b in bases.values.toList()) next(b)
    }

    // ---- Opening and deleting ----

    @Suppress("UNCHECKED_CAST")
    private fun next(b: Base) {
        while (true) {
            val c = b.calls.firstOrNull() ?: break
            if (c.link != null) return
            val client = c.client as C
            val others = b.links.filter { !it.isClosing }
            val wanted = if (c.kind == "drop") null else c.version ?: maxOf(b.version, 1.0)
            if (wanted != null) {
                if (wanted < b.version) { b.calls.removeFirst(); tell(client, c.id, "error", "VersionError", "The requested version (${text(wanted)}) is less than the existing version (${text(b.version)})."); continue }
                if (wanted == b.version) { b.calls.removeFirst(); val l = connect(b, client); tell(client, c.id, "opened", "${l.number}", text(b.version), plan(b)); continue }
            }
            if (!c.isTold) { c.isTold = true; for (l in others) { l.hasSeen = false; tell(l.client, 0, "versionchange", "${l.number}", text(b.version), wanted?.let { text(it) } ?: "") } }
            if (b.links.isNotEmpty()) {
                if (b.links.all { it.hasSeen || it.isClosing } && !c.isBlocked && others.isNotEmpty()) { c.isBlocked = true; tell(client, c.id, "blocked", text(b.version), wanted?.let { text(it) } ?: "") }
                return
            }
            if (wanted == null) {
                b.calls.removeFirst(); val old = b.version
                for (s in b.stores.values) for (r in s.rows.values) bytes -= r.size
                b.version = 0.0; b.stores.clear(); if (old > 0) changed()
                tell(client, c.id, "deleted", text(old)); continue
            }
            // The upgrade is a transaction over everything.
            val l = connect(b, client); c.link = l; c.old = b.version
            val t = Work(-l.number, l, "versionchange", emptySet()); t.call = c; t.isLive = true; t.hasWritten = true
            works[client to t.number] = t; b.works.add(t)
            val old = b.version; b.version = wanted; t.undo.add { b.version = old }
            tell(client, c.id, "upgrade", "${l.number}", "${t.number}", text(old), text(wanted), plan(b))
            return
        }
        if (b.calls.isEmpty() && b.version == 0.0 && b.links.isEmpty()) bases.remove(b.name)
    }
    private fun connect(b: Base, client: C) = Link(++lastLink, client, b).also { b.links.add(it); links[it.number] = it }
    private fun settle(l: Link) { if (!l.isClosing || l.base.works.any { it.link === l }) return; l.base.links.remove(l); links.remove(l.number); next(l.base) }

    /** The stores and indexes: for each store its name, what the page said about it, and the number of its indexes, which follow. */
    private fun plan(b: Base): String = buildString {
        fun word(s: String) { append(s.length).append(':').append(s) }
        for (s in b.stores.values) { word(s.name); word(s.about); word("${s.indexes.size}"); for (i in s.indexes.values) { word(i.name); word(i.about) } }
    }

    // ---- Transactions ----

    /** Starts what no earlier transaction holds back. */
    private fun start(b: Base) {
        var i = 0
        while (i < b.works.size) {
            val t = b.works[i]
            if (!t.isLive && (0 until i).none { k -> val o = b.works[k]; o.mode == "versionchange" || (o.mode == "readwrite" || t.mode == "readwrite") && o.scope.any { it in t.scope } }) {
                t.isLive = true
                val all = t.waiting.toList(); t.waiting.clear()
                for (m in all) { if (t !in b.works) break; if (m.kind == "commit") end(t, true) else run(t, m) }
                if (t !in b.works) { i = 0; continue }
            }
            i++
        }
    }
    @Suppress("UNCHECKED_CAST")
    private fun end(t: Work, isGood: Boolean, isTold: Boolean = true) {
        val b = t.link.base
        if (works.remove(t.link.client to t.number) == null) return
        b.works.remove(t)
        if (!isGood) for (u in t.undo.asReversed()) u()
        if (t.hasWritten) changed()
        if (isTold) tell(t.link.client, 0, if (isGood) "complete" else "aborted", "${t.number}")
        val c = t.call
        if (c != null) {
            b.calls.remove(c)
            if (!isGood || t.link.isClosing) { if (isTold) tell(t.link.client, c.id, "error", "AbortError", if (isGood) "The connection was closed." else "Version change transaction was aborted in upgradeneeded event handler."); t.link.isClosing = true }
            else tell(t.link.client, c.id, "opened", "${t.link.number}", text(b.version), plan(b))
        }
        settle(t.link); start(b); if (c != null) next(b)
    }

    // ---- What a transaction does ----

    private fun unmark(s: Store, r: Row) { for ((n, l) in r.marks) s.indexes[n]?.let { i -> for (k in l) i.marks.remove(k + r.key) } }
    private fun mark(s: Store, r: Row) { for ((n, l) in r.marks) s.indexes[n]?.let { i -> for (k in l) i.marks.put(k + r.key, Mark(k, r.key)) } }
    private fun remove(t: Work, s: Store, key: String) {
        val i = s.rows.at(key); if (i < 0) return
        val r = s.rows.values[i]; unmark(s, r); s.rows.remove(key); bytes -= r.size
        t.undo.add { s.rows.put(key, r); mark(s, r); bytes += r.size }
    }
    private fun insert(t: Work, s: Store, r: Row) { s.rows.put(r.key, r); mark(s, r); bytes += r.size; t.undo.add { unmark(s, r); s.rows.remove(r.key); bytes -= r.size } }

    private class Problem(val name: String, message: String) : Exception(message)

    private fun run(t: Work, m: FromPage.Database) {
        val w = m.words; val b = t.link.base; val c = t.link.client
        val s = b.stores[w.getOrElse(1) { "" }]
        try {
            if (t.mode == "readonly" && m.kind in WRITES) throw Problem("ReadOnlyError", "The transaction is read-only.")
            if (m.kind in WRITES) t.hasWritten = true
            when (m.kind) {
                "createStore" -> { val n = Store(w[1], w[2]); val old = b.stores[w[1]]; b.stores[w[1]] = n; t.undo.add { if (old == null) b.stores.remove(w[1]) else b.stores[w[1]] = old } }
                "deleteStore" -> { if (s == null) return; val all = LinkedHashMap(b.stores); var n = 0L; for (r in s.rows.values) n += r.size; bytes -= n; b.stores.remove(w[1]); t.undo.add { b.stores.clear(); b.stores.putAll(all); bytes += n } }
                "renameStore" -> { if (s == null) return; val all = LinkedHashMap(b.stores); rename(b.stores, w[1], w[2]); s.name = w[2]; t.undo.add { b.stores.clear(); b.stores.putAll(all); s.name = w[1] } }
                "createIndex" -> { if (s == null) return; val i = Index(w[2], w[3], w[4] == "1"); s.indexes[w[2]] = i; t.undo.add { if (s.indexes[i.name] === i) s.indexes.remove(i.name) } }
                "deleteIndex" -> { if (s == null) return; val all = LinkedHashMap(s.indexes); s.indexes.remove(w[2]); t.undo.add { s.indexes.clear(); s.indexes.putAll(all) } }
                "renameIndex" -> { if (s == null) return; val i = s.indexes[w[2]] ?: return; val all = LinkedHashMap(s.indexes); rename(s.indexes, w[2], w[3]); i.name = w[3]
                    val rows = s.rows.values.toList(); val old = rows.map { it.marks }; for (r in rows) r.marks = r.marks.mapKeys { if (it.key == w[2]) w[3] else it.key }
                    t.undo.add { s.indexes.clear(); s.indexes.putAll(all); i.name = w[2]; for (k in rows.indices) rows[k].marks = old[k] } }
                // The keys of rows that are there already, for a new index: pairs of the row and its key in the index.
                "fillIndex" -> { if (s == null) return; val i = s.indexes[w[2]] ?: return
                    val found = LinkedHashMap<String, ArrayList<String>>(); for (k in 3 until w.size step 2) found.getOrPut(w[k]) { ArrayList() }.add(w[k + 1])
                    if (i.isUnique) { val seen = HashMap<String, String>(); for ((row, l) in found) for (k in l) { val o = seen.put(k, row); if (o != null && o != row) throw Problem("ConstraintError", "Unable to add key to index '${i.name}': at least one key does not satisfy the uniqueness requirements.") } }
                    for ((row, l) in found) { val x = s.rows.at(row); if (x < 0) continue; val r = s.rows.values[x]; val before = r.marks; bytes -= r.size; r.marks = before + (i.name to l.toList()); bytes += r.size; for (k in l) i.marks.put(k + row, Mark(k, row)); t.undo.add { bytes -= r.size; r.marks = before; bytes += r.size } }
                    tell(c, m.id, "done") }
                "put", "add" -> put(t, s ?: throw Problem("NotFoundError", "The object store is gone."), m)
                "delete" -> { if (s != null) { val (from, to) = range(s.rows, w, 2); for (k in s.rows.keys.subList(from, to).toList()) remove(t, s, k) }; tell(c, m.id, "done") }
                "clear" -> { if (s != null) for (k in s.rows.keys.toList()) remove(t, s, k); tell(c, m.id, "done") }
                "count" -> { val (from, to) = if (s == null) 0 to 0 else s.indexes[w[2].drop(1)]?.takeIf { w[2].isNotEmpty() }?.let { range(it.marks, w, 3) } ?: range(s.rows, w, 3); tell(c, m.id, "count", "${maxOf(0, to - from)}") }
                "get" -> rows(t, m, s ?: throw Problem("NotFoundError", "The object store is gone."))
                "step" -> step(m, s ?: throw Problem("NotFoundError", "The object store is gone."), c)
            }
        } catch (e: Problem) { tell(c, m.id, "error", e.name, e.message!!) }
    }
    private fun <V> rename(map: LinkedHashMap<String, V>, from: String, to: String) { val all = map.entries.map { (if (it.key == from) to else it.key) to it.value }; map.clear(); for ((k, v) in all) map[k] = v }

    // words: transaction, store, key or nothing, value, "1" for a store that makes keys, then pairs of an index and a key in it
    private fun put(t: Work, s: Store, m: FromPage.Database) {
        val w = m.words; var key = w[2]
        val before = s.next
        if (w[4] == "1") {
            if (key.isEmpty()) { if (s.next > MOST_KEY) throw Problem("ConstraintError", "Maximum key generator value reached."); key = numberKey(s.next); s.next = after(s.next) }
            else if (key[0] == NUMBER) { val n = numberOf(key); if (n >= s.next) s.next = after(kotlin.math.floor(n)) }
            if (s.next != before) t.undo.add { s.next = before }
        }
        try { store(t, s, m, key) } catch (e: Problem) { s.next = before; throw e }
    }
    private fun store(t: Work, s: Store, m: FromPage.Database, key: String) {
        val w = m.words
        val old = s.rows.at(key).let { if (it < 0) null else s.rows.values[it] }
        if (m.kind == "add" && old != null) throw Problem("ConstraintError", "Key already exists in the object store.")
        val marks = HashMap<String, ArrayList<String>>()
        for (i in 5 until w.size - 1 step 2) marks.getOrPut(w[i]) { ArrayList() }.add(filled(w[i + 1], key))
        for ((n, l) in marks) { val i = s.indexes[n] ?: continue; if (i.isUnique) for (k in l) { val at = i.marks.from(k); if (at < i.marks.size && i.marks.values[at].key == k && i.marks.values[at].row != key) throw Problem("ConstraintError", "Unable to add key to index '$n': at least one key does not satisfy the uniqueness requirements.") } }
        val r = Row(key, w[3], m.bytes, marks)
        if (bytes + r.size - (old?.size ?: 0) > most) throw Problem("QuotaExceededError", "The databases of the site are full.")
        if (old != null) remove(t, s, key)
        insert(t, s, r)
        tell(t.link.client, m.id, "key", key)
    }

    /** The places from the first to the one after the last. [at] is where the words of the range begin: lower, upper, and whether each is left out. */
    private fun range(list: Sorted<*>, w: List<String>, at: Int): Pair<Int, Int> {
        val low = w[at]; val high = w[at + 1]
        val from = if (low.isEmpty()) 0 else list.from(if (w[at + 2] == "1") low + LAST else low)
        val to = if (high.isEmpty()) list.size else list.from(if (w[at + 3] == "1") high else high + LAST)
        return from to maxOf(from, to)
    }

    // words: transaction, store, index, range (4), direction, how many or 0 for all, what: v values, k keys, r both
    private fun rows(t: Work, m: FromPage.Database, s: Store) {
        val w = m.words; val i = if (w[2].isEmpty()) null else s.indexes[w[2].drop(1)] ?: throw Problem("NotFoundError", "The index is gone.")
        val (from, to) = range(i?.marks ?: s.rows, w, 3)
        val count = w[8].toLong().let { if (it == 0L) Long.MAX_VALUE else it }
        val back = w[7].startsWith("prev"); val single = w[7].endsWith("unique") && i != null
        val words = ArrayList<String>(); val parts = ArrayList<ByteArray>(); var n = 0L
        var at = if (back) to - 1 else from
        while (at in from until to && n < count) {
            if (i == null) add(words, parts, s.rows.keys[at], s.rows.values[at], w[9])
            else {
                val key = i.marks.values[at].key
                // Backwards the first of those with the same key counts.
                if (single && back) at = maxOf(from, i.marks.from(key))
                val x = i.marks.values[at]; add(words, parts, x.key, s.rows.values[s.rows.at(x.row)], w[9])
                if (single && !back) at = i.marks.from(key + LAST) - 1
            }
            n++; at += if (back) -1 else 1
        }
        send(t.link.client, ToPage.Database(m.id, "rows", words, join(parts)))
    }
    private fun add(words: ArrayList<String>, parts: ArrayList<ByteArray>, key: String, r: Row, what: String) {
        words.add(key); words.add(r.key)
        if (what != "k") { words.add(r.text); words.add("${r.bytes?.size ?: -1}"); r.bytes?.let { parts.add(it) } }
    }
    private fun join(parts: List<ByteArray>): ByteArray? { if (parts.isEmpty()) return null; if (parts.size == 1) return parts[0]; val all = ByteArray(parts.sumOf { it.size }); var at = 0; for (p in parts) { p.copyInto(all, at); at += p.size }; return all }

    // words: transaction, store, index, range (4), direction, the place before (key and row), how many steps, a key to go to, its row, what
    private fun step(m: FromPage.Database, s: Store, c: C) {
        val w = m.words; val i = if (w[2].isEmpty()) null else s.indexes[w[2].drop(1)] ?: throw Problem("NotFoundError", "The index is gone.")
        val list: Sorted<*> = i?.marks ?: s.rows
        var (from, to) = range(list, w, 3)
        val back = w[7].startsWith("prev"); val single = w[7].endsWith("unique") && i != null
        val key = w[8]; val row = if (i == null) "" else w[9]; val goal = w[11]; val goalRow = w[12]
        if (!back) { if (key.isNotEmpty()) from = maxOf(from, list.from((if (single) key else key + row) + LAST)); if (goal.isNotEmpty()) from = maxOf(from, list.from(goal + goalRow)) }
        else { if (key.isNotEmpty()) to = minOf(to, list.from(if (single) key else key + row)); if (goal.isNotEmpty()) to = minOf(to, list.from(goal + goalRow + LAST)) }
        var at = if (back) to - 1 else from
        var left = w[10].toLong()
        while (at in from until to) {
            if (single && back) at = maxOf(from, list.from(i!!.marks.values[at].key))
            if (--left <= 0) break
            at = if (back) at - 1 else if (single) i!!.marks.let { it.from(it.values[at].key + LAST) } else at + 1
        }
        if (at !in from until to) { tell(c, m.id, "rows"); return }
        val words = ArrayList<String>(); val parts = ArrayList<ByteArray>()
        if (i == null) add(words, parts, s.rows.keys[at], s.rows.values[at], w[13]) else { val x = i.marks.values[at]; add(words, parts, x.key, s.rows.values[s.rows.at(x.row)], w[13]) }
        send(c, ToPage.Database(m.id, "rows", words, join(parts)))
    }

    // ---- On the disk ----

    /** Everything as bytes. What a running transaction has written so far is in it, so the call belongs into a moment without one: see [isBusy]. */
    public fun toBytes(): ByteArray = ByteWriter(4096).also { o ->
        o.int(1); val all = bases.values.filter { it.version > 0 }
        o.int(all.size)
        for (b in all) {
            o.text(b.name); o.double(b.version); o.int(b.stores.size)
            for (s in b.stores.values) {
                o.text(s.name); o.text(s.about); o.double(s.next); o.int(s.indexes.size)
                for (i in s.indexes.values) { o.text(i.name); o.text(i.about); o.flag(i.isUnique) }
                o.int(s.rows.size)
                for (r in s.rows.values) { o.text(r.key); o.text(r.text); o.flag(r.bytes != null); r.bytes?.let { o.bytes(it) }; o.int(r.marks.size); for ((n, l) in r.marks) { o.text(n); o.texts(l) } }
            }
        }
    }.toByteArray()
    /** Whether a transaction is writing now. */
    public val isBusy: Boolean get() = works.values.any { it.isLive && it.hasWritten }
    /** Takes what [toBytes] wrote. */
    public fun load(data: ByteArray) {
        val r = ByteReader(data); if (r.int() != 1) throw ProtocolException("an unknown file")
        repeat(r.count()) {
            val b = Base(r.text()); b.version = r.double()
            repeat(r.count()) {
                val s = Store(r.text(), r.text()); s.next = r.double(); b.stores[s.name] = s
                repeat(r.count()) { val i = Index(r.text(), r.text(), r.flag()); s.indexes[i.name] = i }
                repeat(r.count()) {
                    val key = r.text(); val text = r.text(); val bytes = if (r.flag()) r.bytes() else null
                    val marks = HashMap<String, List<String>>(); repeat(r.count()) { val n = r.text(); marks[n] = r.texts() }
                    val row = Row(key, text, bytes, marks); s.rows.put(key, row); mark(s, row); this.bytes += row.size
                }
            }
            bases[b.name] = b
        }
    }

    private companion object {
        const val NUMBER = '\u0010'
        /** After everything that begins with the same key. */
        const val LAST = "\uFFFF"
        const val MOST_KEY = 9007199254740992.0
        val WRITES = setOf("put", "add", "delete", "clear", "createStore", "deleteStore", "renameStore", "createIndex", "deleteIndex", "renameIndex", "fillIndex")
        fun after(n: Double): Double = if (n >= MOST_KEY) MOST_KEY + 2 else n + 1
        /** The key in an index, where [mark] leaves places for the [key] that the store made. */
        fun filled(mark: String, key: String): String {
            if (mark.isEmpty()) return key
            if (mark[0] != '\u0001') return mark
            val colon = mark.indexOf(':'); val rest = mark.substring(colon + 1)
            return buildString { var at = 0; for (p in mark.substring(1, colon).split(',')) { append(rest, at, p.toInt()).append(key); at = p.toInt() }; append(rest, at, rest.length) }
        }
        fun numberKey(d: Double): String { val b = d.toRawBits().let { if (it < 0) it.inv() else it xor Long.MIN_VALUE }; return charArrayOf(NUMBER, (b ushr 48).toInt().toChar(), (b ushr 32).toInt().toChar(), (b ushr 16).toInt().toChar(), b.toInt().toChar()).concatToString() }
        fun numberOf(k: String): Double { var b = 0L; for (i in 1..4) b = b shl 16 or k[i].code.toLong(); return Double.fromBits(if (b < 0) b xor Long.MIN_VALUE else b.inv()) }
    }
}
