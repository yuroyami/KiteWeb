package io.github.yuroyami.kiteweb.script

import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.*

/** What a cage must hold even when the engine in it is broken or hostile. */
class CageTest {
    private class Host : ScriptHost {
        val names = HashMap<Int, String>()
        var kept = 0L
        override fun member(number: Int, call: CallFrame) {
            // Every way to read an argument, whatever the cage says that it is.
            when (number % 4) {
                0 -> { val t = call.text(0); kept += t.length; names[call.self] = t.take(10) }
                1 -> call.result = names[call.self]
                2 -> { call.any(0); call.bytes(0); call.number(0); call.returnSelf() }
                else -> call.result = List(3) { HostObject(it + 1, 0, 0, 1) }
            }
        }
        override fun finalized(id: Int) { names.remove(id) }
        override fun treeGone(tree: Int) {}
        override fun interrupted() = false
        override fun rejection(realm: Int, promise: ScriptHandle, reason: ScriptHandle, handled: Boolean) {}
        override fun dynamicImport(realm: Int, token: Int, base: String, specifier: String, attributes: ScriptHandle) {}
        override fun resolveModule(realm: Int, base: String, specifier: String) = specifier
        override fun timeZoneOffset(epochSeconds: Long) = 0
    }

    private fun table(): ByteArray {
        val table = InterfaceTable()
        val node = table.add("Node", -1)
        node.attribute("name", "S".encodeToByteArray())
        node.method("read", "a".encodeToByteArray(), 0)
        node.method("list", ByteArray(0), 0)
        return table.encode()
    }

    private val script = """
        var rows = rows || [];
        for (let i = 0; i < 300; i++) { let n = root.list()[i % 3]; n.name = 'row ' + i; rows.push({ n, text: n.name + i, f: () => i }) }
        rows.sort((a, b) => a.text < b.text ? -1 : 1);
        rows = rows.filter((r, i) => i % 2 && /row (\d+)/.test(r.text) && r.f() >= 0);
        JSON.parse(JSON.stringify(rows.map(r => r.text))).length
    """

    @Test
    fun damageInsideStaysInside() {
        val random = Random(7)
        val outcomes = HashMap<String, Int>()
        val outside = ByteArray(1 shl 20) { it.toByte() }
        repeat(400) {
            val engine = ScriptEngine(table(), Host(), 16 shl 20, 1 shl 20)
            // Nothing in a damaged engine promises an end, so a watcher stops it, as the page does.
            var done = false
            val watcher = thread { val end = System.nanoTime() + 1_500_000_000; while (!done && System.nanoTime() < end) Thread.sleep(1); engine.stop() }
            val outcome = try {
                val realm = engine.newRealm(1000, -1)
                engine.set(realm, null, "root", HostObject(1, 0, 0, 1))
                // The undamaged engine must run it, or the rounds would show nothing.
                try { assertEquals(150, engine.evaluate(realm, script, "a.js")) } catch (e: ScriptThrow) { fail(engine.string(realm, e.value)) }
                val size = engine.memoryUsed + (2 shl 20)
                repeat(1 + random.nextInt(200)) { engine.block.putInt(random.nextInt(size / 4) * 4, if (random.nextBoolean()) random.nextInt() else random.nextInt(size)) }
                engine.evaluate(realm, script, "a.js")
                engine.collect()
                "ran on"
            } catch (e: CageEnded) {
                e.reason.substringBefore(':')
            } catch (e: ScriptThrow) {
                "script error"
            } catch (e: CageFault) {
                "refused"
            } catch (e: ScriptError) {
                "refused"
            }
            done = true
            watcher.join()
            engine.close()
            outcomes.merge(outcome, 1, Int::plus)
        }
        println("damage: $outcomes")
        assertEquals(400, outcomes.values.sum())
        assertTrue(outside.indices.all { outside[it] == it.toByte() })
    }

    @Test
    fun aHostileEngineAtTheBorder() {
        val random = Random(11)
        val used = { Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } }
        System.gc()
        val before = used()
        var engine: ScriptEngine? = null
        var refused = 0
        fun wild(): Int = when (random.nextInt(6)) {
            0 -> random.nextInt()
            1 -> random.nextInt(16)
            2 -> random.nextInt(16 shl 20) and 15.inv()
            3 -> -random.nextInt(100)
            4 -> Int.MAX_VALUE - random.nextInt(20)
            else -> 65536 + random.nextInt(4096) * 16
        }
        repeat(120_000) {
            val e = engine ?: ScriptEngine(table(), Host(), 16 shl 20, 1 shl 20).also { engine = it }
            repeat(4) { e.block.putInt(random.nextInt(4096) * 16 + 65536 + random.nextInt(4) * 4, wild()) }
            e.fromCage(random.nextInt(-3, 9), wild(), wild(), wild(), if (random.nextBoolean()) random.nextInt(6) else wild())
            if (e.ended != null) { refused++; e.close(); engine = null }
        }
        engine?.close()
        System.gc()
        println("border: $refused of 120000 calls refused, ${(used() - before) / 1024} KB more in use")
        assertTrue(refused > 1000)
        assertTrue(used() - before < 100 shl 20)
    }

    @Test
    fun aStopFromAnotherThread() {
        val engine = ScriptEngine(table(), Host(), 16 shl 20, 1 shl 20)
        val realm = engine.newRealm(1000, -1)
        thread { Thread.sleep(100); engine.stop() }
        assertFailsWith<CageEnded> { engine.evaluate(realm, "for(;;);", "a.js") }
        engine.close()
    }

    @Test
    fun theStackOfTheThreadIsNeverUsedUp() {
        val engine = ScriptEngine(table(), Host(), 64 shl 20, 1 shl 20)
        val realm = engine.newRealm(1000, -1)
        val deep = listOf(
            "(function f(){ f() })()", "var a=[]; for(let i=0;i<1e5;i++) a=[a]; JSON.stringify(a)", "JSON.parse('['.repeat(1e5))",
            "eval('('.repeat(1e5))", "new RegExp('('.repeat(1e5))", "/^(?:a|b)*$/.test('ab'.repeat(1e5))", "var o={get x(){return this.x}}; o.x",
            "[1].sort.call({length:2, get 0(){ return [0].sort.call(this) }})", "var p=new Proxy({}, {get(t,k,r){ return r[k] }}); p.x",
            "var s=''; for(let i=0;i<1e5;i++) s=s+'a'+i; s.length", "`\${{toString(){ return `\${this}` }}}`",
        )
        for (code in deep) {
            try { engine.evaluate(realm, code, "a.js") } catch (e: ScriptThrow) { assertFalse(e.isStop); engine.drop(e.value) }
            assertNull(engine.ended, code)
        }
        engine.close()
    }

    @Test
    fun theNamesOfTheExportsAgree() {
        val names = java.io.File("native/exports.txt").takeIf { it.exists() } ?: java.io.File("kiteweb-script/native/exports.txt")
        assertEquals(Export.COUNT, names.readLines().count { it.isNotBlank() })
    }
}
