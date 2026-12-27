package io.github.yuroyami.kiteweb.css

import io.github.yuroyami.kiteweb.base.CssToken
import io.github.yuroyami.kiteweb.base.CssTokenType
import io.github.yuroyami.kiteweb.base.CssTokenizer
import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/** One `name: value` of a rule. */
@InternalKiteWebApi
public class Declaration(
    /** The id of a longhand, or -1 for a custom property. */
    public val id: Int,
    /** The name of a custom property, with its dashes, or null. */
    public val custom: String?,
    public val value: CssValue,
    public val isImportant: Boolean,
) {
    public val name: String get() = custom ?: Properties[id].name
}

/** What stands between the braces of a rule, or in a `style` attribute. It is read when somebody looks at it. */
@InternalKiteWebApi
public class DeclarationBlock internal constructor(private var source: List<CssToken>?, internal val context: ValueContext) {
    private val list = ArrayList<Declaration>()
    /** A number for hash tables that know blocks by their object and not by their content. */
    internal val seed: Int = kotlin.random.Random.nextInt()
    /** Called after a script changed something. */
    public var onChange: (() -> Unit)? = null
    /** Grows with each change. */
    public var version: Int = 0; private set

    public val declarations: List<Declaration> get() { read(); return list }
    public val size: Int get() = declarations.size

    private fun read() {
        val tokens = source ?: return
        source = null
        // Later declarations win, so the last one with a name stays, at its place.
        val parsed = ArrayList<Declaration>()
        parse(tokens, context) { parsed.add(it) }
        if (parsed.size < 2) { list.addAll(parsed); return }
        val seen = HashMap<Any, Int>()
        val keep = BooleanArray(parsed.size)
        for (i in parsed.indices.reversed()) {
            val d = parsed[i]
            val key: Any = d.custom ?: d.id
            val later = seen[key]
            if (later == null) { seen[key] = i; keep[i] = true } else if (d.isImportant && !parsed[later].isImportant) { keep[later] = false; keep[i] = true; seen[key] = i }
        }
        for (i in parsed.indices) if (keep[i]) list.add(parsed[i])
    }

    private fun changed() { version++; onChange?.invoke() }
    public fun find(id: Int): Declaration? = declarations.firstOrNull { it.id == id }
    public fun findCustom(name: String): Declaration? = declarations.firstOrNull { it.custom == name }

    /** The value of the property [name] as text, or an empty text. */
    public fun getValue(name: String): String {
        if (name.startsWith("--")) return findCustom(name)?.value?.toString() ?: ""
        val p = Properties[name.lowercase()] ?: return ""
        if (!p.isShorthand) return find(p.id)?.value?.toString() ?: ""
        val all = p.longhands.map { find(it) ?: return "" }
        if (all.any { it.isImportant != all[0].isImportant }) return ""
        return Shorthands.write(p, all.map { it.value })
    }

    public fun isImportant(name: String): Boolean {
        if (name.startsWith("--")) return findCustom(name)?.isImportant ?: false
        val p = Properties[name.lowercase()] ?: return false
        return p.longhands.all { find(it)?.isImportant == true }
    }

    /** Sets a property from a script. A wrong value changes nothing. True when something changed. */
    public fun setValue(name: String, text: String, important: Boolean = false): Boolean {
        if (text.isEmpty() && !name.startsWith("--") || name.startsWith("--") && text.isEmpty()) return remove(name).isNotEmpty()
        val tokens = trim(CssTokenizer.tokenize(text))
        read()
        val fresh = ArrayList<Declaration>()
        if (!one(name, tokens, important, context) { fresh.add(it) }) return false
        var differs = false
        for (d in fresh) {
            val i = list.indexOfFirst { it.id == d.id && it.custom == d.custom }
            if (i >= 0) { if (list[i].value != d.value || list[i].isImportant != d.isImportant) { list[i] = d; differs = true } } else { list.add(d); differs = true }
        }
        if (differs) changed()
        return true
    }

    /** Removes a property and gives its old value. */
    public fun remove(name: String): String {
        val old = getValue(name)
        read()
        val removed = if (name.startsWith("--")) list.removeAll { it.custom == name } else { val p = Properties[name.lowercase()] ?: return ""; list.removeAll { d -> d.id >= 0 && d.id in p.longhands } }
        if (removed) changed()
        return old
    }

    /** Everything as text. Setting it replaces everything. */
    public var text: String
        get() = write()
        set(v) { list.clear(); source = CssTokenizer.tokenize(v); read(); changed() }

    /** Takes the text of a `style` attribute without telling anyone. */
    public fun replace(text: String) { list.clear(); source = CssTokenizer.tokenize(text); version++ }

    private fun write(): String {
        val all = declarations
        val out = StringBuilder()
        val done = HashSet<Any>()
        for (d in all) {
            val key: Any = d.custom ?: d.id
            if (key in done) continue
            var short: Property? = null
            var text = ""
            if (d.custom == null) for (s in candidates(d.id)) {
                val parts = s.longhands.map { id -> if (id in done) null else find(id) }
                if (parts.any { it == null } || parts.any { it!!.isImportant != d.isImportant }) continue
                text = Shorthands.write(s, parts.map { it!!.value })
                if (text.isNotEmpty()) { short = s; break }
            }
            if (short != null) for (l in short.longhands) done.add(l) else { done.add(key); text = d.value.toString() }
            if (out.isNotEmpty()) out.append(' ')
            if (d.custom != null) CssToken.writeIdent(out, d.custom) else out.append(short?.name ?: d.name)
            out.append(':')
            if (text.isNotEmpty()) out.append(' ').append(text)
            if (d.isImportant) out.append(" !important")
            out.append(';')
        }
        return out.toString()
    }

    override fun toString(): String = write()

    public companion object {
        public fun parse(text: String, quirks: Boolean = false, base: String? = null): DeclarationBlock = DeclarationBlock(CssTokenizer.tokenize(text), ValueContext(quirks, base))
        /** A block with the declarations [list], for a keyframe. */
        public fun of(list: List<Declaration>): DeclarationBlock = empty().also { it.read(); it.list.addAll(list) }
        public fun empty(): DeclarationBlock = DeclarationBlock(emptyList(), ValueContext())

        /** The shorthands of a longhand, the widest one first. */
        private val shorthandsOf: Map<Int, List<Property>> by lazy {
            val out = HashMap<Int, ArrayList<Property>>()
            for (p in Properties.all) if (p.isShorthand && p.kind != "all") for (l in p.longhands) out.getOrPut(l) { ArrayList() }.add(p)
            for (l in out.values) l.sortByDescending { it.longhands.size }
            out
        }
        private fun candidates(id: Int) = shorthandsOf[id] ?: emptyList()

        internal fun trim(tokens: List<CssToken>): List<CssToken> {
            var a = 0; var b = tokens.size
            while (a < b && tokens[a].type == CssTokenType.SPACE) a++
            while (b > a && tokens[b - 1].type == CssTokenType.SPACE) b--
            return tokens.subList(a, b)
        }

        /** Reads one declaration whose parts are already separate. */
        internal fun one(name: String, tokens: List<CssToken>, important: Boolean, context: ValueContext, sink: (Declaration) -> Unit): Boolean {
            if (name.startsWith("--")) {
                if (name.length == 2 || !Substitution.isWellFormed(tokens) || tokens.any { it.type == CssTokenType.BAD_STRING || it.type == CssTokenType.BAD_URL || it.type == CssTokenType.CLOSE || it.isDelim('!') || it.type == CssTokenType.SEMICOLON }) return false
                val wide = tokens.singleOrNull()?.takeIf { it.type == CssTokenType.IDENT }?.let { WideKeyword.of(it.text) }
                sink(Declaration(-1, name, wide ?: TokenValue(tokens, CssToken.text(tokens), base = context.base), important))
                return true
            }
            val p = Properties[Matcher.lower(name)] ?: return false
            return ValueParser.parseDeclaration(p, tokens, context) { id, v -> sink(Declaration(id, null, v, important)) }
        }

        /** Splits off `!important`. */
        internal fun important(tokens: List<CssToken>): Pair<List<CssToken>, Boolean> {
            val t = trim(tokens)
            if (t.isEmpty() || !t.last().isIdent("important")) return t to false
            var i = t.size - 2
            while (i >= 0 && t[i].type == CssTokenType.SPACE) i--
            return if (i >= 0 && t[i].isDelim('!')) trim(t.subList(0, i)) to true else t to false
        }

        /** Reads the declarations in [tokens]. What stands in braces is a nested rule and is skipped here. */
        internal fun parse(tokens: List<CssToken>, context: ValueContext, sink: (Declaration) -> Unit) {
            var i = 0
            while (i < tokens.size) {
                val t = tokens[i]
                if (t.type == CssTokenType.SPACE || t.type == CssTokenType.SEMICOLON) { i++; continue }
                var end = i
                while (end < tokens.size && tokens[end].type != CssTokenType.SEMICOLON) end++
                if (t.type == CssTokenType.IDENT) {
                    var c = i + 1
                    while (c < end && tokens[c].type == CssTokenType.SPACE) c++
                    if (c < end && tokens[c].type == CssTokenType.COLON) {
                        val (value, important) = important(tokens.subList(c + 1, end))
                        one(t.text, value, important, context, sink)
                    }
                }
                i = end + 1
            }
        }
    }
}

/** `var()`, `env()` and `attr()`. */
@InternalKiteWebApi
public object Substitution {
    /** Whether each `var()` has a name and no strange signs stand around it. */
    internal fun isWellFormed(tokens: List<CssToken>, depth: Int = 0): Boolean {
        if (depth > 200) return false
        for (t in tokens) {
            if (t.type == CssTokenType.BAD_STRING || t.type == CssTokenType.BAD_URL || t.type == CssTokenType.CLOSE) return false
            if (t.type == CssTokenType.FUNCTION) {
                val name = Matcher.lower(t.text)
                val inner = t.children.filter { it.type != CssTokenType.SPACE }
                if ((name == "var" || name == "inherit") && (inner.isEmpty() || inner[0].type != CssTokenType.IDENT || !inner[0].text.startsWith("--") || inner[0].text.length < 3 || inner.size > 1 && inner[1].type != CssTokenType.COMMA)) return false
                if (name == "if" && (inner.isEmpty() || branches(t.children) == null)) return false
                if ((name == "env" || name == "attr") && (inner.isEmpty() || inner[0].type != CssTokenType.IDENT)) return false
            }
            if (t.children.isNotEmpty() && !isWellFormed(t.children, depth + 1)) return false
        }
        return true
    }

    /** Gives the values that a substitution asks for. */
    public interface Source {
        /** The tokens of the custom property [name], or null when it has no value. */
        public fun variable(name: String): List<CssToken>?
        public fun environment(name: String): List<CssToken>?
        /** The value of an attribute, or null. */
        public fun attribute(name: String): String?
        /** What the parent has for the custom property [name]. */
        public fun parentVariable(name: String): List<CssToken>? = null
        /** Whether the condition of a branch of `if()` holds. */
        public fun holds(condition: List<CssToken>): Boolean = false
    }

    /** More tokens than this are an attack, such as a chain of properties that each repeat the one before. */
    private const val MAX_TOKENS = 100_000

    /** [tokens] with each function replaced, or null when one of them has no value. */
    public fun apply(tokens: List<CssToken>, source: Source): List<CssToken>? { val budget = intArrayOf(MAX_TOKENS); return apply(tokens, source, 0, budget) }

    private fun apply(tokens: List<CssToken>, source: Source, depth: Int, budget: IntArray): List<CssToken>? {
        if (depth > 200) return null
        val out = ArrayList<CssToken>(tokens.size)
        for (t in tokens) {
            if (t.type == CssTokenType.FUNCTION) {
                val name = Matcher.lower(t.text)
                if (name == "if") {
                    var value: List<CssToken> = emptyList()
                    for ((condition, result) in branches(t.children) ?: return null) if (condition == null || source.holds(condition)) { value = apply(result, source, depth + 1, budget) ?: return null; break }
                    budget[0] -= value.size
                    if (budget[0] < 0) return null
                    out.addAll(value)
                    continue
                }
                if (name == "var" || name == "env" || name == "attr" || name == "inherit") {
                    val inner = t.children
                    val first = inner.indexOfFirst { it.type != CssTokenType.SPACE }
                    val comma = inner.indexOfFirst { it.type == CssTokenType.COMMA }
                    val key = inner[first].text
                    val fallback = if (comma < 0) null else inner.subList(comma + 1, inner.size)
                    val value = when (name) {
                        "var" -> source.variable(key)
                        "inherit" -> source.parentVariable(key)
                        "env" -> source.environment(key)
                        else -> source.attribute(key)?.let { attribute(it, inner.subList(first + 1, if (comma < 0) inner.size else comma)) } ?: if (fallback == null && inner.drop(first + 1).all { it.type == CssTokenType.SPACE }) listOf(CssToken(CssTokenType.STRING, "")) else null
                    } ?: (if (fallback != null) apply(DeclarationBlock.trim(fallback), source, depth + 1, budget) else null) ?: return null
                    budget[0] -= value.size
                    if (budget[0] < 0) return null
                    out.addAll(value)
                    continue
                }
            }
            if (t.children.isEmpty()) out.add(t)
            else out.add(CssToken(t.type, t.text, t.number, t.flag, t.signed, apply(t.children, source, depth + 1, budget) ?: return null, t.start, t.end))
        }
        return out
    }

    /** The branches of `if()`: a condition, or null for `else`, and what stands for it. Null when the form is wrong. */
    internal fun branches(tokens: List<CssToken>): List<Pair<List<CssToken>?, List<CssToken>>>? {
        val out = ArrayList<Pair<List<CssToken>?, List<CssToken>>>()
        var from = 0
        while (from < tokens.size) {
            var end = from
            while (end < tokens.size && tokens[end].type != CssTokenType.SEMICOLON) end++
            val part = tokens.subList(from, end)
            from = end + 1
            if (part.all { it.type == CssTokenType.SPACE }) { if (from >= tokens.size && out.isNotEmpty()) break else return null }
            val colon = part.indexOfFirst { it.type == CssTokenType.COLON }
            if (colon < 0) return null
            val condition = DeclarationBlock.trim(part.subList(0, colon))
            val isElse = condition.singleOrNull()?.isIdent("else") == true
            if (!isElse && (condition.isEmpty() || condition.any { it.type != CssTokenType.SPACE && it.type != CssTokenType.ROUND && it.type != CssTokenType.FUNCTION && !it.isIdent("not") && !it.isIdent("and") && !it.isIdent("or") })) return null
            out.add((if (isElse) null else condition) to part.subList(colon + 1, part.size).dropWhile { it.type == CssTokenType.SPACE })
        }
        return out.ifEmpty { null }
    }

    /** `attr(name)` is a string, `attr(name type(...))`, `attr(name px)` and `attr(name raw-string)` more than that. */
    private fun attribute(text: String, how: List<CssToken>): List<CssToken>? {
        val t = how.firstOrNull { it.type != CssTokenType.SPACE } ?: return listOf(CssToken(CssTokenType.STRING, text))
        if (t.isIdent("raw-string") || t.isIdent("string")) return listOf(CssToken(CssTokenType.STRING, text))
        val tokens = DeclarationBlock.trim(CssTokenizer.tokenize(text))
        if (t.type == CssTokenType.IDENT || t.isDelim('%')) {
            val n = tokens.singleOrNull()?.takeIf { it.type == CssTokenType.NUMBER } ?: return null
            return listOf(if (t.isDelim('%')) CssToken(CssTokenType.PERCENTAGE, "", n.number) else if (t.isIdent("number")) n else CssToken(CssTokenType.DIMENSION, t.text, n.number))
        }
        if (!t.isFunction("type")) return null
        val syntax = CustomSyntax.parse(CssToken.text(t.children).trim()) ?: return null
        return if (syntax.matches(tokens)) tokens else null
    }
}

/** The `syntax` of `@property`: names of types with `+`, `#` and `|`. */
@InternalKiteWebApi
public class CustomSyntax private constructor(
    /** Null takes everything. */
    private val grammar: Grammar?) {
    public val isUniversal: Boolean get() = grammar == null
    internal fun parse(tokens: List<CssToken>, context: ValueContext): CssValue? = if (grammar == null) null else Matcher(tokens, context).whole(grammar)
    internal fun matches(tokens: List<CssToken>): Boolean = grammar == null || parse(tokens, ValueContext()) != null

    public companion object {
        private val TYPES = setOf("length", "number", "percentage", "length-percentage", "string", "color", "image", "url", "integer", "angle", "time", "resolution", "transform-function", "transform-list", "custom-ident")
        public fun parse(text: String): CustomSyntax? {
            val t = text.trim(' ', '\n', '\t', '\r', '\u000C')
            if (t == "*") return CustomSyntax(null)
            if (t.isEmpty()) return null
            val out = ArrayList<String>()
            for (raw in t.split('|')) {
                val part = raw.trim(' ', '\n', '\t', '\r', '\u000C')
                val multiplied = part.endsWith('+') || part.endsWith('#')
                val core = if (multiplied) part.dropLast(1) else part
                val mark = if (multiplied) part.takeLast(1) else ""
                if (core.startsWith('<')) {
                    if (!core.endsWith('>')) return null
                    val name = core.substring(1, core.length - 1)
                    if (name !in TYPES || name == "transform-list" && multiplied) return null
                    out.add((if (name == "transform-function") "<transform-list>" else "<$name>") + mark)
                } else {
                    val word = CssTokenizer.tokenize(core).singleOrNull()?.takeIf { it.type == CssTokenType.IDENT && Matcher.isCustomIdent(it.text) } ?: return null
                    if (word.text.any { !it.isLetterOrDigit() && it != '-' && it != '_' }) return null
                    out.add(word.text + mark)
                }
            }
            return CustomSyntax(Properties.grammar(out.joinToString(" | ")))
        }
    }
}
