@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.testkit

import io.github.yuroyami.kitefont.KiteFont
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.layout.FontFace
import io.github.yuroyami.kiteweb.layout.FontSource
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** The fonts of a machine with fontconfig. It asks `fc-list` once and `fc-match` for each name that no font has. */
public object SystemFonts : FontSource {
    private class Entry(val file: String, val index: Int, val families: List<String>, val weight: Int, val slant: Int, val width: Double, val names: List<String>, val charset: List<IntRange>) {
        val face: FontFace? by lazy { runCatching { KiteFont.parseOrNull(File(file).readBytes(), index)?.let { FontFace(it, weight..weight, slant, width..width, null, names.firstOrNull() ?: families.first()) } }.getOrNull() }
    }
    private fun run(vararg command: String): String = runCatching { ProcessBuilder(*command).redirectError(ProcessBuilder.Redirect.DISCARD).start().inputStream.readBytes().decodeToString() }.getOrDefault("")
    private val all: List<Entry> by lazy {
        run("fc-list", "--format", "%{file}\t%{index}\t%{family}\t%{weight}\t%{slant}\t%{width}\t%{fullname},%{postscriptname}\t%{charset}\t%{scalable}\t%{variable}\n").lineSequence().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 10 || p[8] != "True" || p[9] == "True" || !p[0].let { it.endsWith(".ttf") || it.endsWith(".otf") || it.endsWith(".ttc") }) null
            else Entry(p[0], p[1].toIntOrNull()?.and(0xFFFF) ?: 0, p[2].split(','), weightOf(p[3].toDoubleOrNull() ?: 80.0), if ((p[4].toIntOrNull() ?: 0) > 0) 1 else 0, p[5].toDoubleOrNull() ?: 100.0, p[6].split(','),
                p[7].split(' ').mapNotNull { r -> val e = r.split('-'); val a = e[0].toIntOrNull(16) ?: return@mapNotNull null; a..(e.getOrNull(1)?.toIntOrNull(16) ?: a) })
        }.toList()
    }
    /** The scale of fontconfig in that of CSS. */
    private fun weightOf(w: Double): Int = when { w < 20 -> 100; w < 45 -> 200; w < 65 -> 300; w < 90 -> 400; w < 140 -> 500; w < 190 -> 600; w < 203 -> 700; w < 208 -> 800; else -> 900 }
    private val families = ConcurrentHashMap<String, List<FontFace>>()

    override fun family(name: String): List<FontFace> = families.getOrPut(name.lowercase()) {
        fun of(n: String) = all.filter { e -> e.families.any { it.equals(n, true) } }.mapNotNull { it.face }
        of(name).ifEmpty { ALIASES[name.lowercase()]?.let { of(it) } ?: emptyList() }
    }
    private val generics = ConcurrentHashMap<String, String>()
    override fun generic(word: String, language: String?): List<String> = listOf(generics.getOrPut(word) {
        val asked = when (word) { "serif", "-webkit-standard", "math", "fangsong" -> "Times New Roman"; "sans-serif" -> "Arial"; "monospace" -> "Monospace"; "cursive" -> "Comic Sans MS"; "fantasy" -> "Impact"; "system-ui", "ui-sans-serif", "-webkit-body" -> "sans"; "ui-monospace" -> "Monospace"; "ui-serif" -> "serif"; else -> word }
        ALIASES[asked.lowercase()] ?: run("fc-match", "--format", "%{family}", asked).substringBefore(',')
    })
    private val fallbacks = ConcurrentHashMap<String, List<Entry>>()
    override fun fallback(codePoint: Int, language: String?, weight: Int, isItalic: Boolean): FontFace? {
        val family = fallbacks.getOrPut("$codePoint $language") {
            val f = run("fc-match", "--format", "%{family}", ":charset=${codePoint.toString(16)}:scalable=true" + (if (language != null) ":lang=$language" else "")).substringBefore(',')
            all.filter { e -> f in e.families && e.charset.any { codePoint in it } }.ifEmpty { all.filter { e -> e.charset.any { codePoint in it } }.take(1) }
        }
        return family.minByOrNull { kotlin.math.abs(it.weight - weight) + if ((it.slant > 0) != isItalic) 1000 else 0 }?.face
    }
    override fun local(name: String): FontFace? = all.firstOrNull { e -> e.names.any { it.equals(name, true) } }?.face

    private val ALIASES = mapOf("arial" to "Liberation Sans", "helvetica" to "Liberation Sans", "times new roman" to "Liberation Serif", "times" to "Liberation Serif", "courier new" to "Liberation Mono", "courier" to "Liberation Mono", "calibri" to "Carlito", "cambria" to "Caladea")
}
