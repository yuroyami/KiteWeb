package io.github.yuroyami.kiteweb.base

/**
 * One content security policy (CSP Level 3). The page half asks it before it loads or runs something, and the host half
 * asks it again for each address that a redirect leads to.
 */
@InternalKiteWebApi
public class ContentPolicy private constructor(
    /** The policy as the page wrote it. */
    public val text: String,
    /** It only reports, and forbids nothing. */
    public val isReport: Boolean,
    /** What `'self'` means. */
    private val self: String,
) {
    /** The directives with their words. Of two with one name the first counts. */
    public val directives: Map<String, List<String>> = HashMap<String, List<String>>().also { all ->
        for (d in text.split(';')) { val w = words(d); if (w.isNotEmpty() && d.all { it.code < 128 }) all.getOrPut(w[0].lowercaseAscii()) { w.drop(1) } }
    }

    /** The words that rule over [name], which can stand under a more general directive. Null when nothing does. */
    public fun sources(name: String): List<String>? = (FALLBACKS[name] ?: if (name.endsWith("-src")) listOf(name, "default-src") else listOf(name)).firstNotNullOfOrNull { directives[it] }

    /** Whether something may come from [url]. */
    public fun allows(name: String, url: KiteUrl, nonce: String? = null, integrity: String? = null, isParserInserted: Boolean = false): Boolean {
        val list = sources(name) ?: return true
        if (rests(name, list, nonce, integrity, isParserInserted)) return true
        return if (name == "script-src-elem" && isStrict(list)) false else matches(list, url, self, false)
    }
    /** Whether [url] does not count, because of something else. */
    private fun rests(name: String, list: List<String>, nonce: String?, integrity: String?, isParserInserted: Boolean): Boolean {
        if (name != "script-src-elem" && name != "style-src-elem" && name != "worker-src") return false
        if (hasNonce(list, nonce) || name == "worker-src" && "worker-src" !in directives && "child-src" !in directives && isStrict(list)) return true
        if (name != "script-src-elem") return false
        if (isStrict(list) && !isParserInserted) return true
        val all = integrity?.let { hashes(it) }.orEmpty()
        return all.isNotEmpty() && all.all { (kind, value) -> list.any { it.startsWith("'") && it.endsWith("'") && it.lowercaseAscii().startsWith("'$kind-") && same(it.substring(kind.length + 2, it.length - 1), value) } }
    }

    /** What the host half checks each redirect with, or null when the address does not count. */
    public fun hop(name: String, nonce: String?, integrity: String?, isParserInserted: Boolean): String? {
        val list = sources(name) ?: return null
        return if (rests(name, list, nonce, integrity, isParserInserted)) null else (if (isReport) "R" else "E") + " " + self + " " + list.joinToString(" ")
    }

    /** Whether code or styles that stand in the page itself count. [kind] says where. */
    public fun allowsInline(name: String, text: String, nonce: String?, kind: Inline, isParserInserted: Boolean = true): Boolean {
        val list = sources(name) ?: return true
        val low = list.map { it.lowercaseAscii() }
        val isScript = name.startsWith("script")
        if ("'unsafe-inline'" in low && low.none { isNonce(it) || isHash(it) } && !(isScript && isStrict(list))) return true
        if (kind == Inline.ELEMENT && (hasNonce(list, nonce) || isScript && !isParserInserted && isStrict(list))) return true
        if (kind != Inline.ELEMENT && "'unsafe-hashes'" !in low) return false
        if (low.none(::isHash)) return false
        val bytes = WebEncoding.utf8Encode(text)
        for (n in HASHES) if (low.any { it.startsWith("'$n-") }) {
            val h = base64(digest("SHA-" + n.substring(3), bytes)!!)
            if (list.any { it.lowercaseAscii().startsWith("'$n-") && it.endsWith("'") && same(it.substring(n.length + 2, it.length - 1), h) }) return true
        }
        return false
    }
    public enum class Inline { ELEMENT, ATTRIBUTE, ADDRESS }

    /** Whether the page may make code from text. */
    public val allowsEval: Boolean get() = sources("script-src")?.any { it.equals("'unsafe-eval'", true) } != false
    /** Whether the reports about [name] may quote the code. */
    public fun quotes(name: String): Boolean = sources(name)?.any { it.equals("'report-sample'", true) } == true

    public companion object {
        private val HASHES = listOf("sha256", "sha384", "sha512")
        private val FALLBACKS = mapOf(
            "script-src-elem" to listOf("script-src-elem", "script-src", "default-src"), "script-src-attr" to listOf("script-src-attr", "script-src", "default-src"),
            "style-src-elem" to listOf("style-src-elem", "style-src", "default-src"), "style-src-attr" to listOf("style-src-attr", "style-src", "default-src"),
            "worker-src" to listOf("worker-src", "child-src", "script-src", "default-src"), "frame-src" to listOf("frame-src", "child-src", "default-src"),
        )
        private fun words(s: String) = s.split(' ', '\t', '\n', '\r', '\u000C').filter { it.isNotEmpty() }
        private fun String.lowercaseAscii(): String = if (none { it in 'A'..'Z' }) this else map { if (it in 'A'..'Z') it + 32 else it }.joinToString("")
        private fun isNonce(w: String) = w.startsWith("'nonce-") && w.endsWith("'") && w.length > 8
        private fun isHash(w: String) = w.endsWith("'") && HASHES.any { w.startsWith("'$it-") }
        private fun isStrict(l: List<String>) = l.any { it.equals("'strict-dynamic'", true) }
        private fun hasNonce(l: List<String>, nonce: String?) = !nonce.isNullOrEmpty() && l.any { it.length > 8 && it.substring(0, 7).equals("'nonce-", true) && it.endsWith("'") && it.substring(7, it.length - 1) == nonce }
        private fun same(a: String, b: String) = a.replace('-', '+').replace('_', '/').trimEnd('=') == b.replace('-', '+').replace('_', '/').trimEnd('=')
        private fun base64(b: ByteArray): String = WebEncoding.btoa(CharArray(b.size) { (b[it].toInt() and 255).toChar() }.concatToString())!!
        private fun hashes(integrity: String): List<Pair<String, String>> = words(integrity).mapNotNull { w -> val x = w.substringBefore('?'); val k = x.substringBefore('-').lowercaseAscii(); if (k in HASHES && '-' in x) k to x.substringAfter('-') else null }

        /** The policies of one header. [self] is the address or the origin that `'self'` means. */
        public fun parse(header: String, isReport: Boolean, self: String): List<ContentPolicy> = header.split(',').map { it.trim(' ', '\t', '\n', '\r', '\u000C') }.filter { p -> p.any { it != ';' && it != ' ' } }.map { ContentPolicy(it, isReport, KiteUrl.parse(self)?.let { u -> KiteOrigin.of(u) }?.takeIf { !it.isOpaque }?.toString() ?: self) }

        /** All of [list] in one line, for a document that takes them over. */
        public fun write(list: List<ContentPolicy>): String = list.joinToString(",") { (if (it.isReport) "R" else "E") + it.self + " " + it.text.replace('\n', ' ').replace(',', ' ') }
        public fun read(text: String): List<ContentPolicy> = text.split(',').filter { ' ' in it }.map { ContentPolicy(it.substringAfter(' '), it[0] == 'R', it.substring(1).substringBefore(' ')) }

        /** Which of [rules], lines of [hop], do not allow that a redirect leads to [url]. */
        public fun broken(rules: String, url: KiteUrl): List<Pair<Int, Boolean>> = rules.split('\n').mapNotNull { l ->
            val w = l.split(' '); if (w.size < 3 || w[1] != "E" && w[1] != "R" || matches(w.drop(3), url, w[2], true)) null else w[0].toInt() to (w[1] == "E")
        }
        /** Whether [bytes] are what the page expects, by the strongest of the hashes in [integrity]. */
        public fun isWhole(integrity: String, bytes: ByteArray): Boolean {
            val all = hashes(integrity); val best = all.maxOfOrNull { HASHES.indexOf(it.first) } ?: return true
            val h = base64(digest("SHA-" + HASHES[best].substring(3), bytes)!!)
            return all.any { it.first == HASHES[best] && same(it.second, h) }
        }

        /** Whether one of the words in [list] covers [url]. */
        public fun matches(list: List<String>, url: KiteUrl, self: String, isRedirected: Boolean): Boolean {
            val own = KiteUrl.parse(self)
            return list.any { covers(it, url, own, isRedirected) }
        }
        private fun isScheme(a: String, b: String) = a == b || a == "http" && b == "https" || a == "ws" && (b == "wss" || b == "http" || b == "https") || a == "wss" && b == "https"
        private fun usual(scheme: String) = when (scheme) { "http", "ws" -> 80; "https", "wss" -> 443; "ftp" -> 21; else -> null }
        private fun covers(word: String, u: KiteUrl, own: KiteUrl?, isRedirected: Boolean): Boolean {
            val low = word.lowercaseAscii()
            if (low == "*") return u.scheme in setOf("http", "https", "ws", "wss") || own != null && isScheme(own.scheme, u.scheme)
            if (low == "'self'") {
                if (own == null || own.hostname != u.hostname || own.hostname.isEmpty()) return false
                if (own.scheme == u.scheme && own.portString == u.portString) return true
                val isUsual = own.portString.isEmpty() && u.portString.isEmpty()
                return (isUsual || (own.port ?: usual(own.scheme)) == (u.port ?: usual(u.scheme))) && (u.scheme == "https" || u.scheme == "wss" || own.scheme == "http" && u.scheme == "ws")
            }
            if (low.startsWith("'")) return false
            if (SCHEME.matches(low)) return isScheme(low.dropLast(1), u.scheme)
            val m = HOST.matchEntire(word) ?: return false
            val (scheme, host, port, path) = m.destructured
            val from = scheme.lowercaseAscii().ifEmpty { own?.scheme ?: return false }
            if (!isScheme(from, u.scheme) || u.hostname.isEmpty()) return false
            val h = host.lowercaseAscii(); val at = u.hostname.lowercaseAscii()
            if (h != "*" && !(if (h.startsWith("*.")) at.endsWith(h.substring(1)) else at == h)) return false
            // Of all numeric addresses only this one can be named.
            if (h != "*" && (at.startsWith("[") || at.all { it.isDigit() || it == '.' }) && at != "127.0.0.1") return false
            val real = u.port ?: usual(u.scheme)
            if (port != "*") { val p = port.toIntOrNull() ?: usual(from); if (p != real && !(if (port.isEmpty()) real == usual(u.scheme) else p == 80 && real == 443)) return false }
            if (isRedirected || path.isEmpty() || path == "/") return true
            val a = path.split('/').map { KiteUrl.percentDecode(it).decodeToString() }; val b = u.pathname.split('/').map { KiteUrl.percentDecode(it).decodeToString() }
            if (a.last().isEmpty()) return b.size >= a.size && a.dropLast(1) == b.take(a.size - 1)
            return a == b
        }
        private val SCHEME = Regex("[a-z][a-z0-9+.-]*:")
        private val HOST = Regex("(?:([A-Za-z][A-Za-z0-9+.-]*)://)?(\\*|(?:\\*\\.)?[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*\\.?)(?::([0-9]+|\\*))?(/[^?#]*)?")

        /** Whether the pages with the origins [around] may show this one, by `frame-ancestors`. Null without that directive. */
        public fun ancestors(policies: List<ContentPolicy>, around: List<String>): Boolean? {
            val all = policies.filter { !it.isReport }.mapNotNull { p -> p.directives["frame-ancestors"]?.let { p to it } }
            return if (all.isEmpty()) null else all.all { (p, list) -> around.all { o -> KiteUrl.parse(o)?.let { matches(list, it, p.self, false) } == true } }
        }
        /** What the `sandbox` directives leave to the page, or null when there is none. */
        public fun sandbox(policies: List<ContentPolicy>): Set<String>? = policies.filter { !it.isReport }.mapNotNull { it.directives["sandbox"] }.takeIf { it.isNotEmpty() }?.map { l -> l.map { it.lowercaseAscii() }.toSet() }?.reduce { a, b -> a intersect b }
        /** The policies in the headers of an answer. */
        public fun of(headers: List<Pair<String, String>>, self: String): List<ContentPolicy> = headers.flatMap { (n, v) ->
            if (n.equals("content-security-policy", true)) parse(v, false, self) else if (n.equals("content-security-policy-report-only", true)) parse(v, true, self) else emptyList()
        }
    }
}
