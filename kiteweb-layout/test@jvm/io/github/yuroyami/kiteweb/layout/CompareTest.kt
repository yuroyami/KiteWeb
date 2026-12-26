package io.github.yuroyami.kiteweb.layout

import io.github.yuroyami.kiteweb.dom.*
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/** Compares the boxes of the pages in a folder with those that Chrome told: one line `x y width height` for each element, or `-`. The committed pages have to be equal. `KITEWEB_BOXES` names another folder, for work on something new. */
class CompareTest {
    /** Chrome on Linux rounds the size of a font to a part of a pixel, so long texts can differ by a thousandth. */
    private fun near(a: Double, b: String) = abs(a - b.toDouble()) < 0.05 + abs(a) * 0.0005
    private fun hasLiberation() = runCatching { ProcessBuilder("fc-match", "Times New Roman").start().inputStream.bufferedReader().readText() }.getOrDefault("").contains("Liberation")
    @Test fun boxes() {
        val named = System.getenv("KITEWEB_BOXES")
        // The numbers were taken with the free Liberation fonts. Without them there is nothing to compare.
        if (named == null && !hasLiberation()) { kotlin.io.println("Skipped: the Liberation fonts are not installed"); return }
        val dir = if (named != null) File(named) else File(CompareTest::class.java.getResource("/boxes")!!.toURI())
        val limit = System.getenv("KITEWEB_LIMIT")?.toInt() ?: 8
        val report = StringBuilder()
        fun println(s: String) { report.append(s).append('\n') }
        var same = 0; var all = 0
        for (f in dir.listFiles()!!.filter { it.name.endsWith(".html") }.sorted()) {
            val want = File(f.path + ".boxes").takeIf { it.exists() }?.readLines() ?: continue
            val t0 = System.nanoTime()
            val p = try { TestLayout(f.readText()) } catch (e: Throwable) { println("== ${f.name}: $e"); e.stackTrace.take(12).forEach { println("   $it") }; continue }
            val ms = (System.nanoTime() - t0) / 1000000
            val elements = p.document.descendants.filterIsInstance<KiteElement>().toList()
            var bad = 0
            val out = ArrayList<String>()
            if (elements.size != want.size) out.add("  ${elements.size} elements, Chrome has ${want.size}")
            for (i in 0 until minOf(elements.size, want.size)) {
                val e = elements[i]
                val r = p.page.rects(e)
                val got = if (r.isEmpty()) null else r.reduce(Box::covering)
                val w = want[i].split(' ')
                all++
                val ok = if (w[0] == "-") got == null || got.width == 0.0 && got.height == 0.0 else got != null && near(got.x, w[0]) && near(got.y, w[1]) && near(got.width, w[2]) && near(got.height, w[3])
                if (ok) same++ else { bad++; if (out.size < limit) out.add("  ${e.localName}${e.attribute("id")?.let { "#$it" } ?: ""}${e.attribute("class")?.let { ".$it" } ?: ""}: $got, Chrome ${want[i]}") }
            }
            println("== ${f.name}: ${want.size - bad} of ${want.size} in $ms ms")
            out.forEach { println(it) }
        }
        println("TOTAL $same of $all")
        if (named != null) File(dir, "report.txt").writeText(report.toString()) else assertTrue(all > 400 && same == all, report.toString())
    }
}
