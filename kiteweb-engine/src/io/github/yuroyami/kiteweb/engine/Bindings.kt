package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.dom.*
import io.github.yuroyami.kiteweb.script.*

/** What a member of an interface does. It gets the window of the function, the object and the arguments. */
internal typealias Behaviour = Window.(self: Any?, call: CallFrame) -> Any?

/** An object of the page that is no node. Its number is 0 while no script has it. */
@OptIn(InternalKiteWebApi::class)
internal abstract class WebObject(val iface: String) {
    var number = 0

    /** The script object lives as long as the tree of this node. */
    open val owner: KiteNode? get() = null

    /** The scripts let go of the object. */
    open fun released(page: Page) {}
}

/** Collects the behaviours by the name of their member, such as `Node.firstChild` or `set Node.nodeValue`. */
@OptIn(InternalKiteWebApi::class)
internal class Behaviours {
    val all = HashMap<String, Behaviour>()

    fun add(name: String, run: Behaviour) { check(all.put(name, run) == null) { "$name is there twice" } }

    /** An attribute that a script reads. */
    inline fun <reified T> get(name: String, crossinline run: Window.(T) -> Any?) = add(name) { self, _ -> run(self as T) }

    /** An attribute that a script writes. */
    inline fun <reified T> set(name: String, crossinline run: Window.(T, CallFrame) -> Unit) = add("set $name") { self, c -> run(self as T, c); Undefined }

    /** A method. The result `Unit` is undefined. */
    inline fun <reified T> on(name: String, crossinline run: Window.(T, CallFrame) -> Any?) = add(name) { self, c -> run(self as T, c) }
}

/** The interfaces of the web as the engine shows them: the data of the standards, cut down to what KiteWeb has. */
@OptIn(InternalKiteWebApi::class)
internal class Bindings private constructor() {
    val table = InterfaceTable()
    val behaviours: Array<Behaviour?>
    val reacts: BooleanArray
    val numbers = HashMap<String, Int>()
    val names = ArrayList<String>()
    val bytes: ByteArray
    private val parents = HashMap<String, String>()

    /** Interfaces that a window or a worker does not have. */
    val onlyInWorkers = ArrayList<String>()
    val onlyInWindows = ArrayList<String>()

    /** For the prelude: the events with their attributes. */
    val events = StringBuilder()

    private class Entry(val name: String, val parent: String, val flags: String) { val lines = ArrayList<String>() }

    init {
        val known = Behaviours().apply { nodes(); elements(); collections(); windows(); internals(); documents(); network(); forms(); selections(); input(); editing(); styles(); innerText(); layout(); canvas(); workers(); media() }.all
        val entries = LinkedHashMap<String, Entry>()
        var entry: Entry? = null
        for (line in (Embedded.interfacesTxt() + EXTRA + STYLE_LINES).lineSequence()) {
            if (line.isEmpty() || line[0] == '#') continue
            if (line[0] == ' ') { entry!!.lines.add(line); continue }
            val colon = line.indexOf(':')
            val space = line.indexOf(' ', colon)
            entry = Entry(line.substring(0, colon), line.substring(colon + 1, if (space < 0) line.length else space), if (space < 0) "" else line.substring(space + 1))
            // More lines for an interface that is there already.
            entry = entries.getOrPut(entry.name) { entry!! }
        }
        // An interface is there when something of it works, or when it only names a kind of element.
        val used = HashSet<String>()
        fun isElement(e: Entry): Boolean { var x: Entry? = e; while (x != null) { if (x.name == "HTMLElement" || x.name == "SVGElement") return true; x = entries[x.parent] }; return false }
        fun use(name: String) { var e = entries[name]; while (e != null && used.add(e.name)) e = entries[e.parent] }
        for (name in listOf("DedicatedWorkerGlobalScope", "SharedWorkerGlobalScope", "WorkerLocation", "WorkerNavigator", "CanvasPattern", "CDATASection", "ProcessingInstruction", "DocumentType", "XMLDocument", "NodeFilter")) use(name)
        for (name in known.keys) use(name.removePrefix("set ").substringBefore('.'))
        val events = HashSet<String>()
        fun isEvent(e: Entry): Boolean { var x: Entry? = e; while (x != null) { if (x.name == "Event") return true; x = entries[x.parent] }; return false }
        for (e in entries.values) {
            if (isElement(e)) use(e.name)
            if (isEvent(e)) events.add(e.name)
        }
        used.removeAll(events)
        val missing = known.keys.filter { it.removePrefix("set ").substringBefore('.') !in entries }
        check(missing.isEmpty()) { "no such interface: $missing" }

        val ordered = ArrayList<Entry>()
        fun order(e: Entry) { if (e in ordered) return; entries[e.parent]?.let { order(it) }; ordered.add(e) }
        for (e in entries.values) if (e.name in used) order(e)
        ordered.forEachIndexed { i, e -> numbers[e.name] = i; names.add(e.name); parents[e.name] = e.parent }
        for (e in entries.values) { if ('W' !in e.flags) onlyInWorkers.add(e.name); if ('K' !in e.flags) onlyInWindows.add(e.name) }
        events.let { writeEvents(entries.values.filter { e -> e.name in it }) }

        val list = ArrayList<Behaviour?>()
        val reacting = ArrayList<Boolean>()
        val found = HashSet<String>()
        fun take(number: Int, b: Behaviour, flags: String = "") {
            while (list.size <= number) { list.add(null); reacting.add(false) }
            list[number] = b
            reacting[number] = 'c' in flags
        }
        for (e in ordered) {
            var flags = 0
            if ('n' in e.flags) flags = flags or InterfaceTable.NO_OBJECT
            if ('g' in e.flags) flags = flags or InterfaceTable.GLOBAL
            if ('N' in e.flags) flags = flags or InterfaceTable.NAMESPACE
            if ('o' in e.flags) flags = flags or InterfaceTable.OVERRIDES
            if ('h' in e.flags) flags = flags or InterfaceTable.HIDDEN_NAMES
            if (e.name == "HTMLAllCollection") flags = flags or InterfaceTable.CALLABLE
            if (isElement(e)) flags = flags or InterfaceTable.NEW_TARGET
            val i = table.add(e.name, numbers[e.parent] ?: -1, flags)
            val special = IntArray(8) { -1 }
            val seen = HashSet<String>()
            for (line in e.lines) {
                val p = line.substring(3).split(' ')
                val key = "${e.name}.${p[0]}"
                when (line[1]) {
                    'k' -> i.constant(p[0], p[1].toDouble())
                    'h' -> i.handler(p[0])
                    'a' -> {
                        if (!seen.add(p[0])) continue
                        val auto = reflected(p[2], p[3])
                        val reading = known[key] ?: auto?.first ?: continue
                        val writing = if ('w' in p[1]) known["set $key"] ?: auto?.second else null
                        found.add(key); found.add("set $key")
                        val number = i.attribute(p[0], if (writing != null) types(p[3]) else null, flags(p[1]), 's' in p[1])
                        take(number, reading)
                        if (writing != null) take(number - 1, writing, p[1])
                        if (p[0] == "length") special[InterfaceTable.Special.LENGTH] = number
                    }
                    'm' -> {
                        val run = known[key] ?: continue
                        if (!seen.add(p[0])) continue
                        found.add(key)
                        take(i.method(p[0], types(p.getOrElse(3) { "" }), p[2].toInt(), flags(p[1]), 's' in p[1]), run, p[1])
                    }
                    'x' -> {
                        val name = "${e.name}.${p[0]}"
                        val run = known[name] ?: if (p[0] == "new" && isElement(e)) ELEMENT_CONSTRUCTOR else continue
                        found.add(name)
                        val number = if (run === ELEMENT_CONSTRUCTOR) i.hidden(p[0], types("a"), 1) else i.hidden(p[0], types(p.getOrElse(2) { "" }), p[1].toInt())
                        take(number, run, if (p[0] == "name-set" || p[0] == "name-delete" || p[0] == "index-set") "c" else "")
                        special[SPECIALS.indexOf(p[0])] = number
                    }
                    'i' -> when (p[0]) {
                        "v" -> {
                            i.alias("iterator", "@values", InterfaceTable.SYMBOL)
                            for (n in listOf("entries", "forEach", "keys", "values")) i.alias(n, "@$n")
                        }
                    }
                }
            }
            if (e.lines.any { it.startsWith(" x index-get ") } && e.lines.none { it.startsWith(" i ") }) i.alias("iterator", "@values", InterfaceTable.SYMBOL)
            for (n in listOf("name-list")) known["${e.name}.$n"]?.let {
                found.add("${e.name}.$n")
                val number = i.hidden(n, ByteArray(0), 0)
                take(number, it)
                special[InterfaceTable.Special.NAME_LIST] = number
            }
            // `String(x)` for those that have it. An attribute named here answers.
            e.lines.firstOrNull { it.startsWith(" t ") }?.let { line ->
                val of = known["${e.name}.${line.substring(3)}"] ?: e.lines.firstOrNull { it.startsWith(" a ${line.substring(3)} ") }?.split(' ')?.let { reflected(it[4], it[5])?.first }
                if (of != null) take(i.method("toString", ByteArray(0), 0, if (e.name == "Location") InterfaceTable.UNFORGEABLE else 0), of)
            }
            special.forEachIndexed { k, n -> if (n >= 0) i.special(k, n) }
        }
        val lost = known.keys.filter { it !in found && it.removePrefix("set ") !in found }
        check(lost.isEmpty()) { "no interface has $lost" }
        while (list.size < table.memberCount) { list.add(null); reacting.add(false) }
        behaviours = list.toTypedArray()
        reacts = reacting.toBooleanArray()
        bytes = table.encode()
    }

    private fun flags(text: String): Int {
        var f = 0
        if ('u' in text) f = f or InterfaceTable.UNFORGEABLE
        if ('l' in text) f = f or InterfaceTable.LENIENT
        if ('p' in text) f = f or InterfaceTable.PROMISE
        if ('r' in text) f = f or InterfaceTable.REPLACEABLE
        return f
    }

    private fun types(text: String): ByteArray {
        val out = ArrayList<Byte>()
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if ((c == 'o' || c == 'w') && i < text.length && text[i] == '(') {
                val end = text.indexOf(')', i)
                val name = text.substring(i + 1, end)
                i = end + 1
                val number = numbers[name]
                // An object that KiteWeb does not have, or one that the prelude makes.
                if (number == null) out.add('a'.code.toByte()) else InterfaceTable.hostType(number, c == 'w').forEach { out.add(it) }
            } else out.add(c.code.toByte())
        }
        return out.toByteArray()
    }

    private fun writeEvents(list: List<Entry>) {
        val done = HashSet<String>()
        fun write(e: Entry) {
            if (!done.add(e.name)) return
            list.firstOrNull { it.name == e.parent }?.let { write(it) }
            if (e.name == "Event") return
            events.append(e.name).append(' ').append(e.parent).append(" {")
            e.lines.filter { it.startsWith(" e ") }.forEachIndexed { i, line ->
                val p = line.substring(3)
                val name = p.substringBefore(' ')
                if (i > 0) events.append(',')
                events.append('"').append(name).append("\":").append(p.substringAfter(' ', "null").ifEmpty { "null" })
            }
            events.append("}\n")
        }
        list.forEach { write(it) }
    }

    fun isKind(iface: String, of: String): Boolean {
        var x: String? = iface
        while (x != null) { if (x == of) return true; x = parents[x] }
        return false
    }

    companion object {
        val shared: Bindings by lazy { Bindings() }
        val SPECIALS = listOf("new", "length", "index-get", "index-set", "name-get", "name-set", "name-delete", "name-list")
        val ELEMENT_CONSTRUCTOR: Behaviour = { _, c -> page.elements.construct(this, c) }

        private val STYLE_LINES by lazy { "\nCSSContainerRule:CSSConditionRule W\n a containerName - - S\n a containerQuery - - S\nCSSFontFaceRule:CSSRule W\n a style w - a\nCSSStyleProperties:CSSStyleDeclaration W\n" + STYLE_PROPERTIES.joinToString("") { " a ${it.first} wc - N\n" } }

        /** Interfaces of KiteWeb itself. */
        const val EXTRA = """
IDBVersionChangeEvent:Event WK
 e oldVersion 0
 e newVersion null
ShadowRoot:DocumentFragment W
 m elementFromPoint - 2 dd
 m elementsFromPoint - 2 dd
WindowProperties:EventTarget nh
 x name-get 1 S
KiteInternals: n
 m link - 3 iSS!z
 m newLink - 0
 m hasOpener - 0
 m isFramed - 0
 m setOuter - 2 aa
 m mayOpen - 0
 m frameNamed - 1 S
 m openWindow - 4 SSSi
 m workerStart - 4 iSSS
 m isWorker - 0
 m address - 0
 m workerName - 0
 m isSecure - 0
 m importScript - 1 S
 m workerClose - 0
 m hidden - 0
 m broadcast - 2 SS!z
 m bitmapOut - 1 a
 m bitmapIn - 4 iibz
 m canvasOut - 1 a
 m canvasIn - 3 iii
 m database - 3 iSS!z
 m databaseCall - 0
 m turn - 0
 m now - 0
 m listening - 1 S
 m isTop - 1 a
 m isWindow - 0
 m path - 4 o(Node)baa
 m composedPath - 4 o(Node)abb
 m activationTarget - 2 o(Node)b
 m isTouch - 0
 m blocks - 1 o
 m preActivate - 1 o(Element)
 m activate - 4 o(Element)iba
 m checkpoint - 0
 m handlers - 1 a
 m allowsInline - 2 aS
 m allowsEval - 1 S
 m mayConnect - 1 S
 m resources - 0
 m navigationEntry - 0
 m pageTimes - 0
 m hearResources - 1 b
 m belongsToWindow - 1 S
 m uncaught - 4 SSiS
 m scriptAddress - 0
 m shared - 0
 m startTimer - 2 ib
 m stopTimer - 1 i
 m wantFrame - 0
 m adopt - 2 o(Node)a
 m cssSupports - 1 S!S
 m cssEscape - 1 S
 m cssRegister - 1 a
 m wantIdle - 2 id
 m nodeList - 0 *a
 m newObserver - 0
 m observe - 4 io(Node)ia
 m disconnect - 1 i
 m takeRecords - 1 i
 m observersWithRecords - 0
 m changedSlots - 0
 m newIterator - 1 o(Node)
 m iteratorNode - 1 i
 m iteratorBefore - 1 i
 m setIterator - 3 io(Node)b
 m after - 2 o(Node)o(Node)
 m before - 2 o(Node)o(Node)
 m offsetIn - 3 o(Element)dd
 m console - 2 SS
 m define - 5 iS?SSi
 m definition - 1 S
 m upgrade - 1 o(Node)
 m isCustomName - 1 S
 m url - 2 S?S
 m urlSet - 3 SSS
 m canParse - 2 S?S
 m formParse - 1 S
 m formWrite - 1 S
 m encode - 1 S
 m encodeInto - 2 Si
 m newDecoder - 3 Sbb
 m decode - 3 izb
 m random - 1 i
 m digest - 2 Sz
 m request - 6 SSSzSS
 m cancel - 1 i
 m syncRequest - 4 SSSz
 m base - 0
 m origin - 0
 m parse - 2 SS
 m socket - 2 SS
 m socketSend - 2 iz
 m socketClose - 3 iiS
 m post - 1 S
 m exposed - 2 SS
 m feature - 1 S
 m languages - 0
 m watch - 2 ib
 m sizes - 1 o(Element)
 m flatDepth - 1 o(Element)
 m view - 3 o(Element)?o(Node)S
 m motionMake - 2 bb
 m motionRead - 2 iS
 m motionDo - 3 iSa
 m motionList - 3 ?o(Element)?So(Node)
 m motionTime - 0
 m motionNews - 0
 m motionDrop - 1 i
 m effectMake - 0
 m effectRead - 2 iS
 m effectTarget - 1 i
 m effectAim - 3 i?o(Element)?S
 m effectWrite - 2 iS
 m effectTiming - 2 iS
 m effectFrames - 1 i
 m effectSet - 2 iS
 m effectPseudo - 1 S
 m motionNames - 1 S
 m motionEasing - 1 S
 m motionCommit - 1 i
 m fonts - 0
 m fontMake - 2 Sz
 m fontPut - 2 ib
 m fontLoad - 1 i
 m fontState - 1 i
 m fontRead - 2 iS
 m fontWrite - 3 iSS
 m fontMatch - 2 SS
 m imageState - 1 o(Element)
 m cssFont - 2 SS
 m source - 0
 m task - 0
 m resolveModule - 2 SS
 m navigate - 4 SSzS
 m evaluated - 3 i?S?S
 m history - 3 ?S?Sb
 m historyState - 0
 m blob - 3 SSz
 m dropBlob - 1 S
 m formEntries - 2 o(Element)?o(Element)
 m canvasContext - 2 ab
 m canvasGive - 1 o(Element)
 m canvasPattern - 2 aS
 m mediaPlay - 1 o(Element)
 m mediaRanges - 2 o(Element)i
 m mediaSource - 2 o(Element)?S
 m mediaCaptions - 2 o(Element)S
 m mediaPlace - 1 o(Element)
 m canvasRound - 2 aS
 m canvasDash - 1 a!S
 m canvasMatrix - 1 a
 m canvasRead - 5 aiiii
 m canvasWrite - 3 azS
 m canvasEncode - 3 aSd
 m canvasUrl - 3 aSd
 m canvasBitmap - 2 aS
 m canvasDecode - 1 z
 m canvasTake - 1 a
 m canvasMove - 1 a
 m canvasGone - 1 a
 m watchClose - 1 i
 m find - 4 Sbbb
 m goFull - 2 ai
 m leaveFull - 1 i
 m activation - 1 b
 m unwatchClose - 1 i
 m pathAdd - 3 aaS
 m matrixText - 1 S
"""
    }
}

// ---- Attributes that only mirror an attribute of the page ----

@OptIn(InternalKiteWebApi::class)
private fun reflected(column: String, type: String): Pair<Behaviour, Behaviour>? {
    if (column == "-") return null
    if (type == "a" && column.startsWith("aria-") || type == "?o(Element)" && (column.startsWith("aria-") || column in setOf("popovertarget", "commandfor"))) return references(column, type == "a")
    if (type.startsWith("a") || "o(" in type) return null
    var name = column.substringBefore('=')
    val standard = column.substringAfter('=', "").ifEmpty { null }
    val onlySetter = name.startsWith('~')
    name = name.trimStart('~')
    val isUrl = name.startsWith('@')
    name = name.trimStart('@')
    val isPositive = name.startsWith('+')
    name = name.trimStart('+')
    if (onlySetter) return null.let { REFUSED to writer(name, type, false, standard) }
    val attribute = name
    val read: Behaviour = when {
        isUrl -> { self, _ -> val e = self as KiteElement; e.attribute(attribute)?.let { v -> page.resolve(e.ownerDocument, v) ?: v } ?: "" }
        type == "S" || type == "N" -> { self, _ -> (self as KiteElement).attribute(attribute) ?: standard ?: "" }
        type == "?S" -> { self, _ -> (self as KiteElement).attribute(attribute) }
        type == "b" -> { self, _ -> (self as KiteElement).attribute(attribute) != null }
        type == "i" -> { self, _ -> parseInteger((self as KiteElement).attribute(attribute))?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt() ?: standard?.toInt() ?: 0 }
        type == "u" -> { self, _ -> parseInteger((self as KiteElement).attribute(attribute))?.takeIf { it in (if (isPositive) 1L else 0L)..Int.MAX_VALUE }?.toInt() ?: standard?.toInt() ?: if (isPositive) 1 else 0 }
        type == "d" || type == "f" -> { self, _ -> (self as KiteElement).attribute(attribute)?.trim()?.toDoubleOrNull() ?: standard?.toDouble() ?: 0.0 }
        else -> return null
    }
    return read to writer(attribute, type, isPositive, standard)
}

/** Attributes that name other elements, as elements. */
@OptIn(InternalKiteWebApi::class)
private fun references(name: String, isList: Boolean): Pair<Behaviour, Behaviour> {
    val read: Behaviour = if (isList) { self, _ -> references(self as KiteElement, name) } else { self, _ -> reference(self as KiteElement, name) }
    val write: Behaviour = { self, c ->
        val e = self as KiteElement
        fun element(v: Any?) = (v as? HostObject)?.let { page.objectAt(it.id) as? KiteElement } ?: throw ScriptError("TypeError", "Failed to set the property: the provided value is not of type 'Element'.")
        if (c.isNull(0)) { e.more.references?.remove(name); e.removeAttribute(name) }
        else {
            val list = if (!isList) listOf(element(c.any(0))) else { val h = c.any(0) as? ScriptHandle ?: throw ScriptError("TypeError", "Failed to set the property: the provided value cannot be converted to a sequence."); val s = page.engine!!; List(((s.get(c.realm, h, "length") as? Number)?.toInt() ?: 0).coerceIn(0, 10000)) { element(s.get(c.realm, h, it.toString())) } }
            e.setAttribute(name, "")
            (e.more.references ?: HashMap<String, List<KiteElement>>().also { m -> e.more.references = m })[name] = list
        }
        Undefined
    }
    return read to write
}

private val REFUSED: Behaviour = { _, _ -> "" }

@OptIn(InternalKiteWebApi::class)
private fun writer(attribute: String, type: String, isPositive: Boolean, standard: String?): Behaviour = { self, c ->
    val e = self as KiteElement
    when (type) {
        "b" -> if (c.flag(0)) e.setAttribute(attribute, "") else e.removeAttribute(attribute)
        "?S" -> if (c.isNull(0)) e.removeAttribute(attribute) else e.setAttribute(attribute, c.text(0))
        "i" -> e.setAttribute(attribute, c.int(0).toString())
        "u" -> {
            val v = c.number(0).toLong() and 0xffffffffL
            if (isPositive && v == 0L) throw ScriptError("IndexSizeError", "The value provided is 0, which is an invalid size.")
            e.setAttribute(attribute, if (v > Int.MAX_VALUE) (standard ?: if (isPositive) "1" else "0") else v.toString())
        }
        "d", "f" -> e.setAttribute(attribute, numberText(c.number(0)))
        else -> e.setAttribute(attribute, c.text(0))
    }
    Undefined
}

/** A number as scripts write it. */
internal fun numberText(v: Double): String = when {
    v == v.toLong().toDouble() && v < 1e15 && v > -1e15 -> v.toLong().toString()
    else -> v.toString()
}

/** The rules of HTML for parsing integers. */
internal fun parseInteger(text: String?): Long? {
    if (text == null) return null
    var i = 0
    while (i < text.length && text[i] in " \t\n\r\u000C") i++
    var negative = false
    if (i < text.length && (text[i] == '-' || text[i] == '+')) negative = text[i++] == '-'
    val from = i
    var v = 0L
    while (i < text.length && text[i] in '0'..'9') { v = v * 10 + (text[i++] - '0'); if (v > 1L shl 40) return null }
    return if (i == from) null else if (negative) -v else v
}
