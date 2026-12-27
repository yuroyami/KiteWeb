@file:OptIn(InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.hyphenation

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi
import io.github.yuroyami.kiteweb.layout.Hyphenator

/**
 * Cuts words with some [sets]. A set is read when a page first has a text of its language, and all pages share it.
 * A language without a set stays uncut.
 */
@InternalKiteWebApi
public class Hyphenation(sets: List<HyphenationSet>) : Hyphenator {
    private val byName = sets.associate { it.id to lazy { Trie.of(listOf(it)) } }
    // A Serbian text that does not name its alphabet can be in either.
    private val serbian = lazy { Trie.of(sets.filter { it.id == "sh-latn" || it.id == "sh-cyrl" }) }
    override fun points(word: String, language: String): IntArray {
        val names = Trie.patternSetsFor(language)?.filter { it in byName } ?: return NONE
        val t = when (names.size) { 0 -> return NONE; 1 -> byName.getValue(names[0]); else -> serbian }
        return t.value.hyphenate(word).toIntArray()
    }
    private companion object { val NONE = IntArray(0) }
}
