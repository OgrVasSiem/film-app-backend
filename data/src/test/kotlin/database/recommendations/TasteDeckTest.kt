package database.recommendations

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TasteDeckTest {
    private fun card(
        id: Long, vararg genres: String, director: String = "", actors: Set<String> = emptySet(),
        year: Int = 2020, rating: Double = 7.0, votes: Long = 1000,
    ) = EveningCard(
        id, id, genres.toSet(), actors, if (director.isEmpty()) emptySet() else setOf(director),
        year, "", rating, votes, 0
    )

    @Test
    fun positiveTasteLiftsMatchingCandidates() {
        val liked = card(1, "драма", director = "reelov", actors = setOf("actor a"), year = 2010)
        val match = card(2, "драма", director = "reelov", actors = setOf("actor a"), year = 2012)
        val other = card(3, "комедия")
        assertEquals(
            listOf(2L),
            tasteSelection(listOf(other, match), listOf(Opinion(liked, 1.0)), 1, Random(7))
        )
    }

    @Test
    fun negativeSignalsSinkMatchingCandidates() {
        val disliked = card(1, "ужасы")
        val horror = card(2, "ужасы")
        val drama = card(3, "драма")
        assertEquals(
            listOf(3L),
            tasteSelection(listOf(horror, drama), listOf(Opinion(disliked, -1.0)), 1, Random(7))
        )
    }

    @Test
    fun directorAndActorsMatterWithoutSharedGenres() {
        val liked = card(1, "драма", director = "x")
        val byDirector = card(2, "криминал", director = "x")
        val plain = card(3, "криминал", director = "y")
        val wins = (1..50).count {
            tasteSelection(listOf(byDirector, plain), listOf(Opinion(liked, 1.0)), 1, Random(it)) == listOf(2L)
        }
        assertTrue(wins >= 40, "director affinity must win the majority of draws, got $wins/50")
    }

    @Test
    fun firstCardPrioritizesTasteOverPopularUnrelatedFilms() {
        val opinions = listOf(Opinion(card(100, "драма", director = "x", actors = setOf("a")), 2.5))
        val match = card(1, "драма", director = "x", actors = setOf("a"))
        val popular = (2L..30L).map { card(it, "боевик", rating = 9.5, votes = 50000) }
        for (seed in 1..100) {
            val deck = tasteSelection(popular + match, opinions, 20, Random(seed))
            assertEquals(1L, deck.first())
            assertEquals(20, deck.distinct().size)
        }
    }

    @Test
    fun explorationReservesQualityLeaders() {
        val opinions = listOf(Opinion(card(100, "драма"), 1.0))
        val clones = (1..12).map { card(it.toLong(), "драма", rating = 5.0, votes = 10) }
        val gems = listOf(
            card(21, "нуар", rating = 9.5, votes = 40000),
            card(22, "арт", rating = 9.2, votes = 30000),
        )
        val picked = tasteSelection(clones + gems, opinions, 10, Random(5))
        assertEquals(10, picked.distinct().size)
        assertTrue(picked.containsAll(listOf(21L, 22L)), "quality leaders must occupy the exploration slots")
    }

    @Test
    fun deckAvoidsSingleGenreBubble() {
        val opinions = listOf(Opinion(card(100, "драма", director = "d", actors = setOf("a")), 1.0))
        val dramas = (1..10).map { card(it.toLong(), "драма", director = "d", actors = setOf("a")) }
        val comedies = (11..20).map { card(it.toLong(), "комедия") }
        var total = 0
        for (seed in 1..10) {
            val picked = tasteSelection(dramas + comedies, opinions, 10, Random(seed))
            val comedyCount = picked.count { it in 11..20 }
            assertTrue(comedyCount >= 1, "every deck must break the genre bubble, seed $seed got $comedyCount comedies")
            total += comedyCount
        }
        assertTrue(total >= 25, "MMR must interleave genres on average, got $total comedies in 10 decks")
    }

    @Test
    fun trainingPicksTenDistinctPreferringQuality() {
        val pool = (1..30).map {
            card(it.toLong(), "жанр${it % 5}", rating = if (it <= 5) 9.0 else 5.0, votes = if (it <= 5) 20000 else 10)
        }
        val picked = trainingSelection(pool, Random(1))
        assertEquals(10, picked.distinct().size)
        assertTrue(picked.count { it in 1L..5L } >= 3, "training deck must lean on quality leaders")
    }

    @Test
    fun smallCatalogFillsDeckWithoutDuplicates() {
        val opinions = listOf(Opinion(card(100, "драма"), 1.0))
        val pool = listOf(card(1, "драма"), card(2, "комедия"))
        assertEquals(2, tasteSelection(pool, opinions, 10, Random(3)).distinct().size)
        assertEquals(2, trainingSelection(pool, Random(3)).distinct().size)
    }
}
