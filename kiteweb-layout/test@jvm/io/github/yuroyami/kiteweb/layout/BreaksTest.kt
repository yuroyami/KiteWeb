package io.github.yuroyami.kiteweb.layout

import kotlin.test.Test
import kotlin.test.assertEquals

class BreaksTest {
    /** Lines of the test files of Unicode: `÷ 0020 × 0308 ÷`. */
    private fun lines(name: String) = javaClass.getResource("/unicode/$name")!!.readText().lineSequence().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }
    private fun check(name: String, breaksAt: (String) -> (Int) -> Boolean) {
        var bad = 0; val shown = StringBuilder(); var count = 0
        for (l in lines(name)) {
            val parts = l.split(' ')
            val text = StringBuilder(); val expected = ArrayList<Pair<Int, Boolean>>()
            var i = 0
            while (i < parts.size) { expected.add(text.length to (parts[i] == "÷")); if (i + 1 < parts.size) { val c = parts[i + 1].toInt(16); if (c >= 0x10000) { text.append(((c - 0x10000) / 0x400 + 0xD800).toChar()); text.append(((c - 0x10000) % 0x400 + 0xDC00).toChar()) } else text.append(c.toChar()) }; i += 2 }
            count++
            val f = breaksAt(text.toString())
            val wrong = expected.drop(1).filter { f(it.first) != it.second }
            if (wrong.isNotEmpty()) { bad++; if (bad <= 15) shown.append('\n').append(l).append(" wrong at ").append(wrong.map { it.first }) }
        }
        assertEquals(0, bad, "of $count in $name:$shown")
    }

    @Test fun lines() = check("LineBreakTest.txt") { t -> val b = LineBreaks.find(t, isWeb = false); { b[it] } }
    @Test fun clusters() = check("GraphemeBreakTest.txt") { t -> val ends = HashSet<Int>(); var i = 0; while (i < t.length) { i = Characters.clusterEnd(t, i); ends.add(i) }; { it in ends } }
    @Test fun words() = check("WordBreakTest.txt") { t -> val ends = HashSet<Int>(); var i = 0; while (i < t.length) { i = Characters.wordEnd(t, i); ends.add(i) }; { it in ends } }
}
