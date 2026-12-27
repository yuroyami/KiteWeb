@file:OptIn(io.github.yuroyami.kiteweb.base.InternalKiteWebApi::class)

package io.github.yuroyami.kiteweb.hyphenation

import kotlin.test.Test
import kotlin.test.assertEquals

/** The expected places come from another implementation of the algorithm over the same patterns. */
class HyphenationTest {
    private val all = Hyphenation(HyphenationSets.all)
    private fun check(language: String, cases: List<Pair<String, List<Int>>>) { for ((word, expected) in cases) assertEquals(expected, all.points(word, language).toList(), word) }

    @Test fun german_de1996() = check(
        "de",
        listOf(
            "Autobahn" to listOf(2, 4),            // Au-to-bahn
            "Universität" to listOf(3, 6, 8),      // Uni-ver-si-tät
            "Krankenhaus" to listOf(4, 7),         // Kran-ken-haus
            "Wissenschaft" to listOf(3, 6),        // Wis-sen-schaft
            "Bundesregierung" to listOf(3, 6, 8, 11), // Bun-des-re-gie-rung
        ),
    )

    @Test fun french() = check(
        "fr-FR",
        listOf(
            "bonjour" to listOf(3),                   // bon-jour
            "université" to listOf(3, 6, 8),          // uni-ver-si-té
            "développement" to listOf(2, 4, 7, 9),    // dé-ve-lop-pe-ment
            "extraordinaire" to listOf(2, 5, 7, 9),   // ex-tra-or-di-naire
            "bibliothèque" to listOf(2, 6),           // bi-blio-thèque
        ),
    )

    @Test fun spanish() = check(
        "es",
        listOf(
            "ferrocarril" to listOf(2, 5, 7),             // fe-rro-ca-rril
            "universidad" to listOf(3, 6, 8),             // uni-ver-si-dad
            "desarrollo" to listOf(2, 4, 7),              // de-sa-rro-llo
            "extraordinario" to listOf(2, 5, 7, 9, 11),   // ex-tra-or-di-na-rio
            "biblioteca" to listOf(2, 6, 8),              // bi-blio-te-ca
        ),
    )

    @Test fun italian() = check(
        "it",
        listOf(
            "università" to listOf(3, 6, 8),      // uni-ver-si-tà
            "sviluppo" to listOf(3, 6),           // svi-lup-po
            "straordinario" to listOf(6, 8, 10),  // straor-di-na-rio
            "biblioteca" to listOf(2, 6, 8),      // bi-blio-te-ca
            "macchina" to listOf(3, 6),           // mac-chi-na
        ),
    )

    @Test fun portuguese() = check(
        "pt_BR",
        listOf(
            "universidade" to listOf(3, 6, 8),           // uni-ver-si-dade
            "desenvolvimento" to listOf(2, 5, 8, 10),    // de-sen-vol-vi-mento
            "extraordinário" to listOf(2, 5, 7, 9, 11),  // ex-tra-or-di-ná-rio
            "biblioteca" to listOf(2, 5, 6),             // bi-bli-o-teca
            "computador" to listOf(3, 5, 7),             // com-pu-ta-dor
        ),
    )

    @Test fun dutch() = check(
        "nl",
        listOf(
            "universiteit" to listOf(3, 6, 8),   // uni-ver-si-teit
            "ontwikkeling" to listOf(3, 6, 8),   // ont-wik-ke-ling
            "buitengewoon" to listOf(3, 6, 8),   // bui-ten-ge-woon
            "bibliotheek" to listOf(2, 5, 6),    // bi-bli-o-theek
            "ziekenhuis" to listOf(3, 6),        // zie-ken-huis
        ),
    )

    @Test fun en_us_full_set() = check(
        "en",
        listOf(
            "hyphenation" to listOf(2, 6),        // hy-phen-ation
            "computer" to listOf(3),              // com-puter
            "derivative" to listOf(2, 5, 6),      // de-riv-a-tive
            "information" to listOf(2, 5, 7),     // in-for-ma-tion
            "presentation" to listOf(3, 6, 8),    // pre-sen-ta-tion
        ),
    )

    @Test fun en_us_exceptions_win() = check(
        "en",
        listOf(
            "associate" to listOf(2, 4),          // as-so-ciate
            "Associates" to listOf(2, 4),         // the lookup ignores case like the patterns
        ),
    )

    @Test fun languagesWithoutASet() {
        assertEquals(0, all.points("wort", "ja").size)
        assertEquals(0, Hyphenation(listOf(HyphenationSets.Fr)).points("Universität", "de").size)
        assertEquals(listOf(3, 6), all.points("Wissenschaft", "de-AT").toList())
    }
}
