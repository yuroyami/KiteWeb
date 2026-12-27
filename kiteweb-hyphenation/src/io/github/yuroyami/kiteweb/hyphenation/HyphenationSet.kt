package io.github.yuroyami.kiteweb.hyphenation

/**
 * The patterns of one language that say where its words may be cut, in the plain form of the hyph-utf8 project.
 * [HyphenationSets] has 71 of them. An app can also bring its own.
 */
public interface HyphenationSet {
    /**
     * The name of the set, as hyph-utf8 names its files (`hyph-<id>.pat.txt`): `"en-us"`,
     * `"de-1996"`, `"sh-latn"`. [Hyphenation] maps a language tag to these names, and
     * for a language with one set the name is the language subtag, such as `"cs"`.
     */
    public val id: String

    /** TeX's `lefthyphenmin`: the fewest characters a break leaves before it. */
    public val minPrefix: Int

    /** TeX's `righthyphenmin`: the fewest characters a break leaves after it. */
    public val minSuffix: Int

    /** The patterns, one to a line, such as `.ach4` or `4b1b`. */
    public val patterns: String

    /** The exception words, one to a line with a hyphen at each break; empty when the set has none. */
    public val exceptions: String
}
