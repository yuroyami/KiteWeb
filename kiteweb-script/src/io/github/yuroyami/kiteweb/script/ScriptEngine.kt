package io.github.yuroyami.kiteweb.script

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import kotlin.random.Random

/** What the engine asks of the page. Each function runs inside a script, so it must not throw anything but [ScriptError] and [ScriptThrow]. */
@InternalKiteWebApi
public interface ScriptHost {
    /** Runs the behaviour of a member. The object is [CallFrame.self]. */
    public fun member(number: Int, call: CallFrame)

    /** The script has no way to the object any more. This runs in the collector, so it must not call the engine. */
    public fun finalized(id: Int)

    /** All script objects of a tree are gone. This runs in the collector as well. */
    public fun treeGone(tree: Int)

    /** The engine asks now and then while a script runs. `true` ends the script with an error that it cannot catch. */
    public fun interrupted(): Boolean

    /** A promise was rejected without a handler, or got its handler later. The handles belong to the host. */
    public fun rejection(realm: Int, promise: ScriptHandle, reason: ScriptHandle, handled: Boolean)

    /** `import()`. The host answers with [ScriptEngine.finishImport]. */
    public fun dynamicImport(realm: Int, token: Int, base: String, specifier: String, attributes: ScriptHandle)

    /** The full address of an import. Throws [ScriptError]. */
    public fun resolveModule(realm: Int, base: String, specifier: String): String

    /** Minutes that local time is behind UTC, at a time in seconds. */
    public fun timeZoneOffset(epochSeconds: Long): Int
}

/** A module that is compiled and not yet linked: its handle and the pairs of address and type that it imports. */
@InternalKiteWebApi
public class CompiledModule(public val handle: ScriptHandle, public val imports: List<Pair<String, String?>>)

/**
 * QuickJS in its cage. One page and its frames of the same site share one engine. One thread uses it at a time,
 * and only [stop] may come from another.
 *
 * [memory] is the size of the block in bytes, a power of two. [stack] is how much of the thread's stack the engine may use.
 */
@InternalKiteWebApi
public class ScriptEngine(
    table: ByteArray,
    private val host: ScriptHost,
    memory: Int = 256 shl 20,
    private val stack: Int = 6 shl 20,
) {
    internal val block = CageBlock(memory, (memory / 65536 * 15L / 16).toInt(), ::fromCage)
    private val io: Int
    private val transfer: Int
    private var transferUsed = 0
    private val frames = ArrayList<CallFrame>()
    private var depth = 0
    private var closed = false
    private var fault: String? = null

    init {
        enter(Export.INITIALIZE)
        io = enter(Export.IO)
        transfer = enter(Export.TRANSFER)
        // The engine measures its own stack, inside the cage. The real one is larger for the same depth.
        val own = minOf(700_000, stack / 6)
        if (enter(Export.START, (memory.toLong() * 14 / 16).toInt(), own) != 0) throw CageEnded("it did not start")
        val at = allocate(table.size)
        block.putBytes(at, table)
        if (enter(Export.TABLE, at) != 0) throw CageEnded("it refused the table of interfaces")
        enter(Export.FREE, at)
    }

    /** Why the engine has ended, or null while it runs. */
    public val ended: String?
        get() = fault ?: if (closed) "closed" else when (block.dead) {
            0 -> null
            1 -> "the engine failed"
            2 -> "a call went astray"
            3 -> "the stack was used up"
            4 -> "it was stopped"
            5 -> "an address was out of bounds"
            6 -> "a division failed"
            else -> "it left"
        }

    /** Bytes that the scripts use now. */
    public val memoryUsed: Int get() = enter(Export.USED)

    /** Ends the engine from any thread. Nothing of it can run after that. */
    public fun stop() {
        block.stop()
    }

    /** Gives the memory back. */
    public fun close() {
        if (closed) return
        check(depth == 0) { "the engine is running" }
        closed = true
        block.free()
    }

    private fun enter(number: Int, a: Int = 0, b: Int = 0, c: Int = 0, d: Int = 0): Int {
        ended?.let { throw CageEnded(it) }
        val result = block.call(number, a, b, c, d, stack)
        ended?.let { throw CageEnded(it) }
        return result
    }

    private fun allocate(bytes: Int): Int {
        val at = enter(Export.ALLOC, bytes)
        if (at == 0) throw ScriptError("RangeError", "Out of memory")
        return at
    }

    // Values on their way in.

    private fun isLatin1(text: String): Boolean {
        for (c in text) if (c.code > 255) return false
        return true
    }

    /** Short texts go through a fixed buffer, long ones through memory that the engine frees. */
    private fun putText(slot: Int, text: String) {
        val narrow = isLatin1(text)
        val bytes = if (narrow) text.length.toLong() else text.length * 2L
        if (bytes > MAX_TEXT) throw ScriptError("RangeError", "Invalid string length")
        val short = transferUsed + bytes + 2 <= TRANSFER_SIZE
        val at = if (short) (transfer + transferUsed + 1 and 1.inv()).also { transferUsed = (it - transfer + bytes).toInt() } else allocate(bytes.toInt())
        if (narrow) block.putLatin1(at, text) else block.putUtf16(at, text)
        block.putInt(slot, if (narrow) Tag.LATIN1 else Tag.UTF16)
        block.putInt(slot + 4, if (short) 0 else 1)
        block.putInt(slot + 8, at)
        block.putInt(slot + 12, text.length)
    }

    private fun putInt(slot: Int, tag: Int, value: Int) {
        block.putInt(slot, tag)
        block.putInt(slot + 8, value)
        block.putInt(slot + 12, value shr 31)
    }

    internal fun put(slot: Int, value: Any?) {
        when (value) {
            null -> block.putInt(slot, Tag.NULL)
            Undefined, Unit -> block.putInt(slot, Tag.UNDEFINED)
            is Boolean -> putInt(slot, Tag.BOOL, if (value) 1 else 0)
            is Int -> putInt(slot, Tag.INT, value)
            is Long -> putNumber(slot, value.toDouble())
            is Float -> putNumber(slot, value.toDouble())
            is Double -> putNumber(slot, value)
            is String -> putText(slot, value)
            is HostObject -> putHost(slot, value.id, value.iface, value.realm, value.tree)
            is ScriptHandle -> putInt(slot, Tag.HANDLE, value.number)
            is List<*> -> {
                val at = allocate(value.size * 16)
                value.forEachIndexed { i, item -> put(at + i * 16, item) }
                block.putInt(slot, Tag.LIST)
                block.putInt(slot + 8, at)
                block.putInt(slot + 12, value.size)
            }
            is ScriptBytes -> {
                val at = allocate(value.bytes.size)
                block.putBytes(at, value.bytes)
                block.putInt(slot, Tag.BYTES)
                block.putInt(slot + 4, 1)
                block.putInt(slot + 8, at)
                block.putInt(slot + 12, value.bytes.size)
            }
            is ScriptJson -> {
                putText(slot, value.text)
                val wide = block.getInt(slot) == Tag.UTF16
                block.putInt(slot, Tag.JSON)
                block.putInt(slot + 4, block.getInt(slot + 4) or if (wide) 2 else 0)
            }
            else -> error("no script value stands for ${value::class}")
        }
    }

    private fun putNumber(slot: Int, value: Double) {
        block.putInt(slot, Tag.NUMBER)
        block.putDouble(slot + 8, value)
    }

    internal fun putHost(slot: Int, id: Int, iface: Int, realm: Int, tree: Int) {
        block.putInt(slot, Tag.HOST)
        block.putInt(slot + 4, iface or (realm shl 16))
        block.putInt(slot + 8, id)
        block.putInt(slot + 12, tree)
    }

    // Values on their way out.

    internal fun tag(slot: Int): Int = block.getInt(slot)
    internal fun int(slot: Int): Int = block.getInt(slot + 8)
    internal fun aux(slot: Int): Int = block.getInt(slot + 4)
    internal fun number(slot: Int): Double = block.getDouble(slot + 8)
    internal fun text(slot: Int): String {
        val at = block.getInt(slot + 8)
        val count = block.getInt(slot + 12)
        return when (block.getInt(slot)) {
            Tag.LATIN1 -> if (count == 0) "" else block.getLatin1(at, count)
            Tag.UTF16 -> if (count == 0) "" else block.getUtf16(at, count)
            else -> throw CageFault("no text")
        }
    }

    internal fun bytes(slot: Int): ByteArray = block.getBytes(block.getInt(slot + 8), block.getInt(slot + 12))

    internal fun any(slot: Int): Any? = when (val tag = block.getInt(slot)) {
        Tag.UNDEFINED, Tag.MISSING -> Undefined
        Tag.NULL -> null
        Tag.BOOL -> int(slot) != 0
        Tag.INT -> int(slot)
        Tag.NUMBER -> number(slot)
        Tag.LATIN1, Tag.UTF16 -> text(slot)
        Tag.HOST -> HostObject(int(slot), aux(slot))
        Tag.HANDLE, Tag.EXCEPTION -> ScriptHandle(int(slot), aux(slot) and 1 != 0 && tag == Tag.HANDLE)
        Tag.BYTES -> ScriptBytes(bytes(slot))
        else -> throw CageFault("tag $tag")
    }

    /** The answer of an export that leaves a value in the first slot. */
    private fun answer(status: Int): Any? = when (status) {
        0 -> any(io)
        1 -> throw ScriptThrow(ScriptHandle(int(io), false), aux(io) != 0)
        // The answer itself found no room.
        else -> { if (fault == null) fault = "it has no memory left"; throw CageEnded(fault!!) }
    }

    // The life of pages.

    /** A new set of global objects for the window [window]. Its number names it in all other calls. */
    public fun newRealm(window: Int, iface: Int): Int = enter(Export.REALM, window, iface).also { if (it < 0) throw CageEnded("no room for another window") }

    /** Lets go of the global objects. What scripts still hold of them lives on. */
    public fun endRealm(realm: Int) { enter(Export.REALM_END, realm) }

    // Running.

    /** Runs a script. [line] is the line of its first character in [name]. */
    public fun evaluate(realm: Int, code: String, name: String, line: Int = 1): Any? {
        transferUsed = 0
        putText(io, code)
        putText(io + 16, name)
        return answer(enter(Export.EVAL, realm, 0, line))
    }

    /** Compiles a script so that [run] can start it quickly in any realm of any engine of this version. Do this before a foreign script ran in the engine. */
    public fun compile(realm: Int, code: String, name: String): ByteArray {
        transferUsed = 0
        putText(io, code)
        putText(io + 16, name)
        val status = enter(Export.EVAL, realm, 4, 1)
        if (status != 0) answer(status)
        val at = int(io)
        val bytes = block.getBytes(at, block.getInt(io + 12))
        enter(Export.FREE, at)
        return bytes
    }

    /** Runs what [compile] made. The bytes are trusted like the engine itself, so they never come from a page. */
    public fun run(realm: Int, compiled: ByteArray): Any? {
        put(io, ScriptBytes(compiled))
        return answer(enter(Export.EVAL, realm, 8, 1))
    }

    /** Compiles a module without its imports. They have to be compiled before [runModule]. */
    public fun compileModule(realm: Int, code: String, name: String, line: Int = 1): CompiledModule {
        transferUsed = 0
        putText(io, code)
        putText(io + 16, name)
        val status = enter(Export.EVAL, realm, 2, line)
        if (status != 0) answer(status)
        val module = ScriptHandle(int(io), false)
        val list = ScriptHandle(int(io + 16), false)
        val count = (get(realm, list, "length") as? Int ?: 0).coerceAtMost(200_000)
        val imports = (0 until count step 2).map { (get(realm, list, it) as? String).orEmpty() to get(realm, list, it + 1) as? String }
        drop(list)
        return CompiledModule(module, imports)
    }

    /** Links a module and runs it. The answer is a promise. */
    public fun runModule(realm: Int, module: ScriptHandle): Any? = answer(enter(Export.MODULE_RUN, realm, module.number))
    public fun moduleNamespace(realm: Int, module: ScriptHandle): Any? = answer(enter(Export.MODULE_NAMESPACE, realm, module.number))
    public fun moduleMeta(realm: Int, module: ScriptHandle): Any? = answer(enter(Export.MODULE_META, realm, module.number))

    /** Calls a function of the script. */
    public fun call(realm: Int, function: ScriptHandle, self: Any?, vararg arguments: Any?): Any? {
        require(arguments.size <= 32)
        transferUsed = 0
        put(io, self)
        for (i in arguments.indices) put(io + 16 * (i + 1), arguments[i])
        return answer(enter(Export.CALL, realm, function.number, arguments.size))
    }

    /** Runs jobs of promises until none is left. [onError] gets what a job threw. */
    public fun runJobs(onError: (Any?) -> Unit = {}) {
        while (true) {
            val ran = enter(Export.JOBS, 1000)
            if (ran < 0) onError(any(io)) else if (ran < 1000) return
        }
    }

    public fun collect() { enter(Export.GC) }

    // Objects.

    public fun get(realm: Int, target: ScriptHandle, name: String): Any? {
        transferUsed = 0
        putText(io, name)
        return answer(enter(Export.GET, realm, target.number, -1))
    }

    public fun get(realm: Int, target: ScriptHandle, index: Int): Any? = answer(enter(Export.GET, realm, target.number, index))

    /** Sets a property, of the global object when [target] is null. */
    public fun set(realm: Int, target: ScriptHandle?, name: String, value: Any?) {
        transferUsed = 0
        putText(io, name)
        put(io + 16, value)
        val status = enter(Export.SET, realm, target?.number ?: 0)
        if (status != 0) answer(status)
    }

    /** The value as `String(value)` makes it. */
    public fun string(realm: Int, value: Any?): String = when (value) {
        is String -> value
        is ScriptHandle -> answer(enter(Export.TEXT, realm, value.number, 0)) as String
        is Double -> if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
        else -> value.toString()
    }

    /** The value as `JSON.stringify` makes it, or null for a value that has no JSON. */
    public fun json(realm: Int, value: ScriptHandle): String? = answer(enter(Export.TEXT, realm, value.number, 1)) as? String

    /** A handle for a value of Kotlin. */
    public fun handle(realm: Int, value: Any?): ScriptHandle {
        transferUsed = 0
        put(io, value)
        return ScriptHandle(enter(Export.HANDLE, realm), false)
    }

    /** Lets go of a handle. An engine that has ended has nothing to let go. */
    public fun drop(value: Any?) { if (value is ScriptHandle && ended == null) enter(Export.DROP, value.number) }

    /** Keeps an argument of a call beyond the call. */
    public fun keep(handle: ScriptHandle): ScriptHandle { enter(Export.KEEP, handle.number); return handle }

    /** The functions that only the engine's own scripts may have. */
    public fun tools(realm: Int): ScriptHandle = ScriptHandle(enter(Export.TOOLS, realm), false)
    /** Puts a host object into the chain of prototypes, right above the interface [iface]. */
    public fun chain(realm: Int, iface: Int, above: HostObject) {
        put(io, above)
        enter(Export.CHAIN, realm, iface)
    }
    public fun global(realm: Int): ScriptHandle = ScriptHandle(enter(Export.GLOBAL, realm), false)
    public fun prototype(realm: Int, iface: Int): ScriptHandle = ScriptHandle(enter(Export.PROTO, realm, iface), false)

    // Which script objects keep each other alive.

    /** The tree [child] now hangs in the tree [parent]. A number below zero names a tree by an object in it, here and in [HostObject.tree]. */
    public fun joinTrees(child: Int, parent: Int) { enter(Export.TREE_JOIN, child, parent) }

    /** The objects [ids] now form the new tree [tree]. */
    public fun splitTree(tree: Int, ids: IntArray) {
        if (ids.isEmpty()) return
        val at = allocate(ids.size * 4)
        for (i in ids.indices) block.putInt(at + i * 4, ids[i])
        enter(Export.TREE_SPLIT, tree, at, ids.size)
        enter(Export.FREE, at)
    }

    /** Keeps the object [id] alive while something runs for it. Each `true` needs a `false`. */
    public fun pin(id: Int, on: Boolean) { if (ended == null) enter(Export.PIN, id, if (on) 1 else -1) }
    public fun hasObject(id: Int): Boolean = enter(Export.HAS_WRAPPER, id) != 0

    // The way out of the cage.

    internal fun fromCage(kind: Int, a: Int, b: Int, c: Int, d: Int): Int = try {
        when (kind) {
            Kind.MEMBER -> member(a, b, c, d and 255, d ushr 8)
            Kind.FINALIZE -> { host.finalized(a); 0 }
            Kind.TREE_GONE -> { host.treeGone(a); 0 }
            Kind.INTERRUPT -> if (host.interrupted()) 1 else 0
            Kind.REJECTION -> { host.rejection(d, ScriptHandle(b, false), ScriptHandle(c, false), a != 0); 0 }
            Kind.IMPORT -> { host.dynamicImport(d, a, utf8(b), utf8(b + 16), ScriptHandle(int(b + 32), false)); 0 }
            Kind.RESOLVE -> {
                val base = utf8(a)
                val specifier = utf8(a + 16)
                transferUsed = 0
                try {
                    putText(a, host.resolveModule(d, base, specifier))
                    0
                } catch (e: ScriptError) {
                    putError(a, e)
                    1
                }
            }
            Kind.RANDOM -> { if (b in 0..65536) block.putBytes(a, Random.nextBytes(b)) else throw CageFault("$b random bytes"); 0 }
            Kind.OFFSET -> host.timeZoneOffset(a * 86400L + b).coerceIn(-1440, 1440)
            else -> throw CageFault("call $kind")
        }
    } catch (e: Throwable) {
        // Whatever went wrong here must not run through the frames of the cage.
        fault = fault ?: if (e is CageEnded) e.reason else "the border refused a call: ${e.message ?: e::class.simpleName}"
        failure = failure ?: e
        block.stop()
        0
    }

    /** The error that ended the engine at its border, for tests and logs. */
    public var failure: Throwable? = null
        private set

    private fun utf8(slot: Int): String = block.getBytes(int(slot), block.getInt(slot + 12)).decodeToString()

    private fun putError(slot: Int, error: ScriptError) {
        putText(slot, error.name)
        putText(slot + 16, error.message.orEmpty())
    }

    private fun member(number: Int, self: Int, slots: Int, count: Int, realm: Int): Int {
        if (count > 32) throw CageFault("$count arguments")
        if (depth == frames.size) frames.add(CallFrame(this))
        val frame = frames[depth++]
        frame.start(self, slots, count, realm)
        try {
            host.member(number, frame)
            transferUsed = 0
            when (val r = frame.result) {
                CallFrame.SAME -> return 3
                CallFrame.NODE -> putHost(slots, frame.hostId, frame.hostIface, frame.hostRealm, frame.hostTree)
                else -> put(slots, r)
            }
            return 0
        } catch (e: ScriptError) {
            transferUsed = 0
            putError(slots, e)
            return 1
        } catch (e: ScriptThrow) {
            putInt(slots, Tag.HANDLE, (e.value as? ScriptHandle ?: handle(realm, e.value)).number)
            return 2
        } finally {
            frame.end()
            depth--
        }
    }

    /** Ends `import()` with the namespace of a module or with an error. */
    public fun finishImport(realm: Int, token: Int, value: Any?, isError: Boolean) {
        val pair = ScriptHandle(token, false)
        try {
            val function = get(realm, pair, if (isError) "reject" else "resolve") as? ScriptHandle ?: return
            call(realm, function, Undefined, value)
            drop(function)
        } finally {
            drop(pair)
        }
    }

    private object Kind {
        const val MEMBER = 1
        const val FINALIZE = 2
        const val TREE_GONE = 3
        const val INTERRUPT = 4
        const val REJECTION = 5
        const val IMPORT = 6
        const val RESOLVE = 7
        const val RANDOM = -1
        const val OFFSET = -2
    }

    private companion object {
        const val TRANSFER_SIZE = 65536
        const val MAX_TEXT = 1L shl 29
    }
}

internal object Tag {
    const val UNDEFINED = 0
    const val NULL = 1
    const val BOOL = 2
    const val INT = 3
    const val NUMBER = 4
    const val LATIN1 = 5
    const val UTF16 = 6
    const val HOST = 7
    const val HANDLE = 8
    const val LIST = 9
    const val BYTES = 10
    const val JSON = 11
    const val EXCEPTION = 14
    const val MISSING = 15
}

/** One call of a script into Kotlin: its arguments, already converted by the table, and its result. */
@InternalKiteWebApi
public class CallFrame internal constructor(private val engine: ScriptEngine) {
    private var slots = 0

    /** The number of the object that the member belongs to, or 0 for a static member. */
    public var self: Int = 0
        private set
    public var realm: Int = 0
        private set
    public var size: Int = 0
        private set
    internal var hostId = 0
    internal var hostIface = 0
    internal var hostRealm = 0
    internal var hostTree = 0

    /** What the script gets back. It starts as [Undefined]. */
    public var result: Any? = Undefined

    internal fun start(self: Int, slots: Int, size: Int, realm: Int) {
        this.self = self; this.slots = slots; this.size = size; this.realm = realm
        result = Undefined
    }

    internal fun end() { slots = 0; size = 0; result = Undefined }

    private fun slot(i: Int): Int {
        if (i !in 0 until size) throw CageFault("argument $i of $size")
        return slots + i * 16
    }

    /** Whether the script gave the argument [i]. */
    public fun has(i: Int): Boolean = i < size && engine.tag(slot(i)) != Tag.MISSING
    public fun isNull(i: Int): Boolean = i >= size || engine.tag(slot(i)).let { it == Tag.NULL || it == Tag.UNDEFINED || it == Tag.MISSING }
    public fun text(i: Int): String = engine.text(slot(i))
    public fun textOrNull(i: Int): String? = if (isNull(i)) null else text(i)
    public fun isText(i: Int): Boolean = i < size && engine.tag(slot(i)).let { it == Tag.LATIN1 || it == Tag.UTF16 }
    public fun int(i: Int): Int = slot(i).let { if (engine.tag(it) == Tag.NUMBER) engine.number(it).toInt() else engine.int(it) }
    public fun number(i: Int): Double = slot(i).let { if (engine.tag(it) == Tag.NUMBER) engine.number(it) else engine.int(it).toDouble() }
    public fun flag(i: Int): Boolean = i < size && engine.tag(slot(i)) == Tag.BOOL && engine.int(slot(i)) != 0

    /** The number of the host object [i], or 0. */
    public fun host(i: Int): Int = if (i < size && engine.tag(slot(i)) == Tag.HOST) engine.int(slot(i)) else 0
    public fun handle(i: Int): ScriptHandle? = if (i < size && engine.tag(slot(i)) == Tag.HANDLE) engine.any(slot(i)) as ScriptHandle else null
    public fun bytes(i: Int): ByteArray? = if (i < size && engine.tag(slot(i)) == Tag.BYTES) engine.bytes(slot(i)) else null
    public fun any(i: Int): Any? = if (i < size) engine.any(slot(i)) else Undefined

    /** Answers with a host object, without making a [HostObject] for it. */
    public fun returnHost(id: Int, iface: Int, realm: Int, tree: Int) {
        hostId = id; hostIface = iface; hostRealm = realm; hostTree = tree
        result = NODE
    }

    /** Answers with the object that the member belongs to. */
    public fun returnSelf() { result = SAME }

    internal companion object {
        val SAME = Any()
        val NODE = Any()
    }
}
