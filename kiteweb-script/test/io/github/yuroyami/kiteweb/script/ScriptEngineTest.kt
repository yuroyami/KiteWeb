package io.github.yuroyami.kiteweb.script

import kotlin.test.*

class ScriptEngineTest {
    private open class Host : ScriptHost {
        val gone = ArrayList<Int>()
        val treesGone = ArrayList<Int>()
        var stopAfter = Int.MAX_VALUE
        var onMember: (Int, CallFrame) -> Unit = { _, _ -> }
        override fun member(number: Int, call: CallFrame) = onMember(number, call)
        override fun finalized(id: Int) { gone.add(id) }
        override fun treeGone(tree: Int) { treesGone.add(tree) }
        override fun interrupted(): Boolean = stopAfter-- <= 0
        override fun rejection(realm: Int, promise: ScriptHandle, reason: ScriptHandle, handled: Boolean) {}
        override fun dynamicImport(realm: Int, token: Int, base: String, specifier: String, attributes: ScriptHandle) {}
        override fun resolveModule(realm: Int, base: String, specifier: String): String = if (specifier == "bad") throw ScriptError("TypeError", "no such name") else "m:$specifier"
        override fun timeZoneOffset(epochSeconds: Long): Int = -60
    }

    private fun run(table: InterfaceTable = InterfaceTable(), host: Host = Host(), window: Int = -1, test: (ScriptEngine, Int) -> Unit) {
        val engine = ScriptEngine(table.encode(), host, memory = 64 shl 20, stack = 1 shl 20)
        try {
            test(engine, engine.newRealm(1, window))
        } finally {
            engine.close()
        }
    }

    @Test
    fun valuesGoOutAndIn() = run { e, r ->
        assertEquals(2, e.evaluate(r, "1+1", "a.js"))
        assertEquals(0.5, e.evaluate(r, "1/2", "a.js"))
        assertEquals("é", e.evaluate(r, "'\\u00e9'", "a.js"))
        assertEquals("Ω😀", e.evaluate(r, "'Ω'+'😀'", "a.js"))
        assertEquals(null, e.evaluate(r, "null", "a.js"))
        assertEquals(Undefined, e.evaluate(r, "void 0", "a.js"))
        assertEquals(true, e.evaluate(r, "!0", "a.js"))
        val f = e.evaluate(r, "(function(a,b,c,d,e){ return JSON.stringify([this.x,a,b,c,d,e]) })", "a.js") as ScriptHandle
        assertTrue(f.isFunction)
        assertEquals("""[7,1,"zß","語",[1,[true,null]],{"k":[1]}]""", e.call(r, f, ScriptJson("{\"x\":7}"), 1, "zß", "語", listOf(1, listOf(true, null)), ScriptJson("{\"k\":[1]}")))
        val long = "x".repeat(300_000) + "語"
        assertEquals(long.length, e.call(r, e.evaluate(r, "(s=>s.length)", "a.js") as ScriptHandle, Undefined, long))
        assertEquals("01:00", e.evaluate(r, "new Date(0).toTimeString().slice(0,5)", "a.js"))
    }

    @Test
    fun errorsComeOut() = run { e, r ->
        val thrown = assertFailsWith<ScriptThrow> { e.evaluate(r, "\n\nnull.x", "a.js", 10) }
        assertTrue("TypeError" in e.string(r, thrown.value))
        assertTrue("a.js:12" in e.get(r, thrown.value as ScriptHandle, "stack") as String)
        assertFailsWith<ScriptThrow> { e.evaluate(r, "(function f(){ f() })()", "a.js") }
        assertFailsWith<ScriptThrow> { e.evaluate(r, "var a=[]; for(;;) a.push(new Array(1000).fill(1))", "a.js") }
        e.evaluate(r, "a=0", "a.js")
        assertEquals(3, e.evaluate(r, "1+2", "a.js"))
    }

    @Test
    fun anEndlessScriptEnds() {
        val host = Host()
        run(host = host) { e, r ->
            host.stopAfter = 5
            assertTrue(assertFailsWith<ScriptThrow> { e.evaluate(r, "try { for(;;); } catch (e) { 1 }", "a.js") }.isStop)
            host.stopAfter = 5
            assertTrue(assertFailsWith<ScriptThrow> { e.evaluate(r, "/^(?:a|b|ab)*c/.test('ab'.repeat(1000))", "a.js") }.isStop)
            host.stopAfter = Int.MAX_VALUE
            assertEquals(1, e.evaluate(r, "1", "a.js"))
        }
    }

    @Test
    fun aDeadCageStaysDead() = run { e, r ->
        e.stop()
        assertFailsWith<CageEnded> { e.evaluate(r, "for(;;);", "a.js") }
        assertFailsWith<CageEnded> { e.evaluate(r, "1", "a.js") }
        assertNotNull(e.ended)
    }

    @Test
    fun hostObjects() {
        val table = InterfaceTable()
        val node = table.add("Node", -1)
        val setter = table.memberCount
        val name = node.attribute("name", "S".encodeToByteArray())
        val add = node.method("add", InterfaceTable.hostType(0) + "!i".encodeToByteArray(), 1)
        val item = node.hidden("item", "u".encodeToByteArray(), 1)
        val length = node.attribute("length", null)
        val make = node.hidden("make", ByteArray(0), 0)
        node.constant("ONE", 1.0)
        node.special(InterfaceTable.Special.INDEX_GET, item)
        node.special(InterfaceTable.Special.LENGTH, length)
        node.special(InterfaceTable.Special.CONSTRUCTOR, make)
        val host = Host()
        val names = HashMap<Int, String>()
        val calls = ArrayList<String>()
        var next = 10
        host.onMember = { number, call ->
            when (number) {
                setter -> names[call.self] = call.text(0)
                name -> call.result = names[call.self] ?: "none"
                add -> { calls.add("${call.self}+${call.host(0)},${if (call.has(1)) call.int(1) else "-"}"); call.returnSelf() }
                item -> if (call.int(0) < 2) call.result = "item${call.int(0)}"
                length -> call.result = 2
                make -> call.returnHost(next++, 0, call.realm, 5)
            }
        }
        run(table, host) { e, r ->
            e.set(r, null, "n", HostObject(3, 0, r, 5))
            assertEquals("none", e.evaluate(r, "n.name", "a.js"))
            assertEquals("7", e.evaluate(r, "n.name = 7; n.name", "a.js"))
            assertEquals(true, e.evaluate(r, "n.add(n) === n && n.add(n, '4') === n && n instanceof Node && Node.ONE === 1", "a.js"))
            assertEquals(listOf("3+3,-", "3+3,4"), calls)
            for (bad in listOf("n.add()", "n.add({})", "n.add(null)", "Node.prototype.name", "n.add.call({}, n)", "Node()")) assertFailsWith<ScriptThrow>(bad) { e.evaluate(r, bad, "a.js") }
            assertEquals("item1,item0,,2,0;1", e.evaluate(r, "[n[1],n[0],n[2],n.length,Object.keys(n).join(';')].join()", "a.js"))
            assertEquals("[object Node]", e.evaluate(r, "class A extends Node { hi() { return ''+this } } ; k = new A(); k.hi()", "a.js"))
            // Both objects are in the tree 5, so one of them keeps the other, with what the script put on it.
            e.evaluate(r, "k.mark = 1; k = 0", "a.js")
            e.collect()
            assertEquals(emptyList(), host.gone)
            e.evaluate(r, "n = 0", "a.js")
            e.collect()
            assertEquals(setOf(3, 10), host.gone.toSet())
            assertEquals(listOf(5), host.treesGone)
            // Trees join and split.
            fun hold(variable: String, id: Int, tree: Int) = e.set(r, null, variable, HostObject(id, 0, r, tree))
            hold("a", 20, 6); hold("b", 21, 7); hold("c", 22, 7)
            host.gone.clear(); host.treesGone.clear()
            e.joinTrees(7, 6)
            e.evaluate(r, "b = c = 0", "a.js"); e.collect()
            assertEquals(emptyList(), host.gone)
            e.splitTree(8, intArrayOf(21, 22))
            assertEquals(listOf(7), host.treesGone)
            e.collect()
            assertEquals(setOf(21, 22), host.gone.toSet())
            assertEquals(true, e.hasObject(20))
        }
    }

    @Test
    fun modules() = run { e, r ->
        val a = e.compileModule(r, "import { x } from './b'; import './c'; export let y = x + 1; globalThis.y = y; import.meta.k = 1", "m:a")
        assertEquals(listOf("./b", "./c"), a.imports.map { it.first })
        // The engine finds modules by the name that the host resolves.
        e.compileModule(r, "export let x = await 41", "m:./b")
        e.compileModule(r, "globalThis.c = 1", "m:./c")
        assertTrue(e.runModule(r, a.handle) is ScriptHandle)
        e.runJobs()
        assertEquals(42, e.evaluate(r, "y", "a.js"))
        assertEquals(42, e.get(r, e.moduleNamespace(r, a.handle) as ScriptHandle, "y"))
    }

    @Test
    fun manyEngines() {
        val engines = List(20) { ScriptEngine(InterfaceTable().encode(), Host(), 4 shl 20, 1 shl 20) }
        engines.forEachIndexed { i, e -> assertEquals(i, e.evaluate(e.newRealm(1, -1), "$i", "a.js")) }
        engines.forEach { it.close() }
    }
}
