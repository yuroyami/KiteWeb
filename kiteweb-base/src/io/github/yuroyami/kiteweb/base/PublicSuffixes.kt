package io.github.yuroyami.kiteweb.base

/**
 * The [Public Suffix List](https://publicsuffix.org): which part of a host name is open for registration by
 * anybody. The registered part of a host is one label longer than its public suffix.
 */
public object PublicSuffixes {
    private val rules: HashSet<String> by lazy {
        val out = HashSet<String>(24_000)
        for (chunk in PUBLIC_SUFFIX_RULES) {
            var from = 0
            while (from < chunk.length) {
                val to = chunk.indexOf(' ', from).let { if (it < 0) chunk.length else it }
                out.add(chunk.substring(from, to))
                from = to + 1
            }
        }
        out
    }

    /** The public suffix of [host], an ASCII host name in lower case, such as `co.uk`. */
    public fun suffixOf(host: String): String {
        val name = host.trimEnd('.')
        var from = 0
        while (true) {
            val rest = name.substring(from)
            if ("!$rest" in rules) return rest.substringAfter('.')
            if (rest in rules) return rest
            val dot = name.indexOf('.', from)
            if (dot < 0) return rest
            if ("*." + name.substring(dot + 1) in rules) return rest
            from = dot + 1
        }
    }

    /**
     * The registered part of [host], such as `example.co.uk` for `www.example.co.uk`. Null for an address, for a
     * name without dots and for a public suffix itself.
     */
    public fun registrableDomain(host: String): String? {
        val name = host.trimEnd('.')
        if (name.isEmpty() || name.startsWith("[") || name.last().isDigit() && name.all { it.isDigit() || it == '.' }) return null
        val suffix = suffixOf(name)
        if (suffix.length >= name.length) return null
        val before = name.lastIndexOf('.', name.length - suffix.length - 2)
        return name.substring(before + 1)
    }
}
