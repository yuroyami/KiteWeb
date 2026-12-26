package io.github.yuroyami.kiteweb.dom

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** A file that a page will need, found before the parser comes to it. */
@InternalKiteWebApi
public class Preload(
    public val kind: Kind,
    /** The address as the page writes it, or the value of `srcset`. */
    public val address: String,
    /** The nearest `<base href>` before it, or null. */
    public val base: String?,
    /** All attributes of the tag. */
    public val attributes: Map<String, String>,
) {
    public enum class Kind { SCRIPT, MODULE, STYLE, FONT, IMAGE, PRECONNECT, OTHER }
}

/**
 * Runs ahead of a parser that waits for a script, and names the files that the rest of the page asks for. It makes no
 * tree, so what it finds is only a guess.
 */
@InternalKiteWebApi
public class PreloadScanner(private val found: (Preload) -> Unit) {
    private var base: String? = null
    private var templateDepth = 0
    private var styleText: StringBuilder? = null
    private var pictureSource: Map<String, String>? = null
    private var inPicture = false
    private val seen = HashSet<String>()

    private val tokenizer: HtmlTokenizer = HtmlTokenizer(object : TokenSink {
        override fun characters(text: String) { styleText?.append(text) }
        override fun tag(token: TagToken) = this@PreloadScanner.tag(token)
        override fun comment(data: String) = Unit
        override fun doctype(token: DoctypeToken) = Unit
        override fun instruction(target: String, data: String) = Unit
        override fun end() = Unit
        override val allowsCData: Boolean get() = false
    })

    /** Reads the next piece of the page. */
    public fun write(html: CharSequence) {
        tokenizer.append(html)
        tokenizer.run()
    }

    private fun report(kind: Preload.Kind, address: String?, attributes: Map<String, String>) {
        val text = address?.trim() ?: return
        if (text.isEmpty() || text.startsWith("data:") || !seen.add("$kind $text")) return
        found(Preload(kind, text, base, attributes))
    }

    private fun tag(token: TagToken) {
        if (token.isEnd) {
            when (token.name) {
                "template" -> if (templateDepth > 0) templateDepth--
                "picture" -> { inPicture = false; pictureSource = null }
                "style" -> styleText?.let { imports(it.toString()); styleText = null }
            }
            return
        }
        tokenizer.state = when (token.name) {
            "script" -> HtmlTokenizer.State.SCRIPT_DATA
            "style", "xmp", "iframe", "noembed", "noframes", "noscript" -> HtmlTokenizer.State.RAWTEXT
            "title", "textarea" -> HtmlTokenizer.State.RCDATA
            "plaintext" -> HtmlTokenizer.State.PLAINTEXT
            else -> tokenizer.state
        }
        if (token.name == "template") templateDepth++
        if (templateDepth > 0) return
        when (token.name) {
            "base" -> if (base == null) base = token.value("href")
            "script" -> {
                val type = token.value("type")?.trim()?.lowercaseAscii().orEmpty()
                val module = type == "module"
                if (module || token.value("nomodule") == null && (type.isEmpty() || type.endsWith("javascript") || type.endsWith("ecmascript"))) {
                    report(if (module) Preload.Kind.MODULE else Preload.Kind.SCRIPT, token.value("src"), map(token))
                }
            }
            "link" -> link(token)
            "style" -> styleText = StringBuilder()
            "picture" -> inPicture = true
            "source" -> if (inPicture && pictureSource == null && token.value("srcset") != null) pictureSource = map(token)
            "img" -> if (token.value("loading")?.equalsIgnoreAsciiCase("lazy") != true) {
                val source = pictureSource
                if (source != null) report(Preload.Kind.IMAGE, source["srcset"], source)
                else report(Preload.Kind.IMAGE, token.value("srcset") ?: token.value("src"), map(token))
            }
            "input" -> if (token.value("type")?.equalsIgnoreAsciiCase("image") == true) report(Preload.Kind.IMAGE, token.value("src"), map(token))
            "video" -> report(Preload.Kind.IMAGE, token.value("poster"), map(token))
        }
    }

    private fun link(token: TagToken) {
        val rel = splitWords(token.value("rel")?.lowercaseAscii())
        val href = token.value("href")
        when {
            "stylesheet" in rel && "alternate" !in rel && token.value("disabled") == null -> report(Preload.Kind.STYLE, href, map(token))
            "modulepreload" in rel -> report(Preload.Kind.MODULE, href, map(token))
            "preload" in rel -> report(
                when (token.value("as")?.lowercaseAscii()) {
                    "script" -> Preload.Kind.SCRIPT
                    "style" -> Preload.Kind.STYLE
                    "font" -> Preload.Kind.FONT
                    "image" -> Preload.Kind.IMAGE
                    "fetch", "track" -> Preload.Kind.OTHER
                    else -> return
                },
                if (token.value("as")?.lowercaseAscii() == "image") token.value("imagesrcset") ?: href else href, map(token),
            )
            "preconnect" in rel || "dns-prefetch" in rel -> report(Preload.Kind.PRECONNECT, href, map(token))
        }
    }

    private fun map(token: TagToken): Map<String, String> = token.names.zip(token.values).toMap()

    /** The `@import` rules at the start of a `<style>`. */
    private fun imports(css: String) {
        for (match in IMPORT.findAll(css.replace(COMMENT, ""))) report(Preload.Kind.STYLE, match.groupValues[1].ifEmpty { match.groupValues[2] }, emptyMap())
    }

    private companion object {
        val COMMENT = Regex("/\\*[\\s\\S]*?\\*/")
        val IMPORT = Regex("@import\\s+(?:url\\(\\s*)?(?:[\"']([^\"']+)[\"']|([^\"')\\s;]+))", RegexOption.IGNORE_CASE)
    }
}
