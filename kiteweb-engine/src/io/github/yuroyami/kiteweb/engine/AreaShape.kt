package io.github.yuroyami.kiteweb.engine

import io.github.yuroyami.kiteweb.dom.KiteElement

/** The place of an `area` in the picture that shows its map. */
internal class AreaShape private constructor(private val kind: Int, private val c: DoubleArray) {
    fun has(x: Double, y: Double): Boolean = when (kind) {
        RECTANGLE -> x >= c[0] && x < c[2] && y >= c[1] && y < c[3]
        CIRCLE -> (x - c[0]) * (x - c[0]) + (y - c[1]) * (y - c[1]) <= c[2] * c[2]
        else -> {
            var isIn = false; var j = c.size - 2
            for (i in c.indices step 2) {
                if (c[i + 1] > y != c[j + 1] > y && x < (c[j] - c[i]) * (y - c[i + 1]) / (c[j + 1] - c[i + 1]) + c[i]) isIn = !isIn
                j = i
            }
            isIn
        }
    }

    companion object {
        private const val RECTANGLE = 0
        private const val CIRCLE = 1
        private const val POLYGON = 2

        /** The shape of [area] in a picture of [width] and [height], or null when its numbers make none. */
        fun of(area: KiteElement, width: Double, height: Double): AreaShape? {
            val n = numbers(area.attribute("coords").orEmpty())
            return when (area.attribute("shape")?.lowercase()) {
                "default" -> AreaShape(RECTANGLE, doubleArrayOf(0.0, 0.0, width, height))
                "circle", "circ" -> if (n.size < 3 || n[2] <= 0) null else AreaShape(CIRCLE, n)
                "poly", "polygon" -> if (n.size < 6) null else AreaShape(POLYGON, if (n.size % 2 == 0) n else n.copyOf(n.size - 1))
                else -> if (n.size < 4) null else AreaShape(RECTANGLE, doubleArrayOf(minOf(n[0], n[2]), minOf(n[1], n[3]), maxOf(n[0], n[2]), maxOf(n[1], n[3])))
            }
        }

        /** A list of numbers by the rules of HTML: what is not one counts as zero, and what stands after one is left out. */
        private fun numbers(text: String): DoubleArray {
            val out = ArrayList<Double>(); var i = 0
            fun isSeparator(ch: Char) = ch == ',' || ch == ';' || ch == ' ' || ch in '\t'..'\r'
            while (i < text.length) {
                while (i < text.length && isSeparator(text[i])) i++
                if (i >= text.length) break
                val from = i
                while (i < text.length && !isSeparator(text[i])) i++
                val word = text.substring(from, i).dropWhile { it !in '0'..'9' && it != '.' && it != '-' }
                out.add(Regex("^-?[0-9]*(\\.[0-9]+)?([eE][+-]?[0-9]+)?").find(word)?.value?.toDoubleOrNull() ?: 0.0)
            }
            return out.toDoubleArray()
        }
    }
}
