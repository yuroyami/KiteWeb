package io.github.yuroyami.kiteweb.dom

/** The named character references of the HTML standard. */
internal object HtmlEntities {
    /** The longest name, without `&` and `;`. */
    const val LONGEST: Int = 31

    private class Table(val text: Map<String, String>, val bare: Set<String>)

    private val table: Table by lazy {
        val text = HashMap<String, String>(4096)
        val bare = HashSet<String>(256)
        for (chunk in HTML_ENTITIES) for (line in chunk.split('\n')) {
            val space = line.indexOf(' ')
            if (space < 0) continue
            val legacy = line[space - 1] == '!'
            val name = line.substring(0, if (legacy) space - 1 else space)
            text[name] = line.substring(space + 1)
            if (legacy) bare.add(name)
        }
        text["NewLine"] = "\n" // The one value that the lines of the table cannot hold.
        Table(text, bare)
    }

    /** The characters of `&name;`, or null. */
    fun lookup(name: String): String? = table.text[name]

    /** The longest start of [name] that works without a semicolon, or null. */
    fun longestBare(name: String): String? {
        for (length in minOf(name.length, 6) downTo 2) {
            val start = name.substring(0, length)
            if (start in table.bare) return start
        }
        return null
    }
}
