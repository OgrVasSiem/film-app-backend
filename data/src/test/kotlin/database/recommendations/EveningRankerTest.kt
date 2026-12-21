package database.recommendations

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EveningRankerTest {
    private fun card(id: Long, vararg genres: String, age: Int = 100) =
        EveningCard(id, id, genres.toSet(), emptySet(), emptySet(), 2025, "", 8.0, 9000, age)

    private val any = MoodRule("", emptyMap(), emptyList())
    private val funny = MoodRule("FUNNY", mapOf("комедия" to 1.0, "семейный" to .35, "ужасы" to -.8), listOf("забавн"))

    @Test
    fun moodCombinesGenresAndDescription() {
        val comedy = card(1,"комедия")
        assertTrue(funny.fit(comedy) > funny.fit(card(2,"семейный")))
        assertTrue(funny.fit(comedy) > funny.fit(card(3,"комедия","ужасы")))
        assertTrue(funny.fit(comedy) < funny.fit(card(4,"комедия","семейный")))
        assertTrue(funny.fit(comedy) < funny.fit(comedy.copy(description="забавная история")))
        assertEquals(0.0, funny.fit(card(5,"ужасы")))
    }

    @Test
    fun historyWindowsAndReservedPicks() {
        val ages = listOf(15, 8, 4, 2, 1)
        for (i in ages.indices) {
            val cards = ages.drop(i).map { card(it.toLong(),"комедия",age=it) }
            val result = eveningChoices(cards.reversed(),listOf(any),emptyList())
            assertEquals(ages[i], result.getValue("").card.age)
        }
        val cards = listOf(card(1,"комедия"),card(2,"комедия",age=1))
        assertEquals(2L,eveningChoices(cards,listOf(funny),emptyList(),setOf(1L)).getValue("FUNNY").card.id)
    }

    @Test
    fun strongSignalsChangeRankingWithoutFixingTheLowestId() {
        val liked = card(50,"комедия").copy(directors=setOf("director"),actors=setOf("actor"))
        val cards = listOf(card(1,"драма"),liked.copy(id=99,provider=99))
        fun selected(signal: Double) = (1..100).count {
            val choice = eveningChoices(cards,listOf(any),listOf(Opinion(liked,signal)),random=Random(it)).getValue("")
            if (choice.card.id == 99L && signal > 0) assertEquals(50L,choice.because)
            choice.card.id == 99L
        }
        assertTrue(selected(0.0) in 25..75)
        assertTrue(selected(2.5) > 90)
        assertTrue(selected(-2.5) < 10)
    }

    @Test
    fun scarceCandidateWinsAndAnyUsesTheRemainder() {
        val cozy = MoodRule("COZY",mapOf("семейный" to 1.0),emptyList())
        val cards = listOf(card(1,"семейный","комедия"),card(2,"комедия"),card(3,"спорт"))
        for (rules in listOf(listOf(any,funny,cozy),listOf(cozy,funny,any))) {
            val picks = eveningChoices(cards,rules,emptyList())
            assertEquals(1L,picks.getValue("COZY").card.id)
            assertEquals(2L,picks.getValue("FUNNY").card.id)
            assertEquals(3L,picks.getValue("").card.id)
        }
    }
}
