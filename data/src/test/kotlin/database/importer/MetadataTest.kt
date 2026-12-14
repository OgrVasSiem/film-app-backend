package database.importer

import kotlinx.serialization.json.*
import kotlin.test.*
import java.time.LocalDate

class MetadataTest {
    @Test fun typedMetadata() {
        val series=PoiskKino("",true)
        val movie=PoiskKino("",false)
        val doc=Json.parseToJsonElement("""{"id":1,"type":"animated-series","rating":{"kp":8.25},"votes":{"kp":73},"premiere":{"world":"2024-02-29T00:00:00Z"},"seriesLength":24,"movieLength":90}""").jsonObject
        val card=series.parseDetails(1,doc)
        assertEquals(8.25,card.rating)
        assertEquals(73L,card.votes)
        assertEquals(24,card.minutes)
        assertEquals(LocalDate.of(2024,2,29),card.premiere)
        assertFailsWith<ImportStopped> { movie.parseDetails(1,doc) }
        val sparse=movie.parseDetails(2,Json.parseToJsonElement("""{"id":2,"type":"movie","year":2025,"rating":{"kp":0}}""").jsonObject)
        assertNull(sparse.rating)
        assertNull(sparse.votes)
        assertNull(sparse.premiere)
        assertTrue(sparse.countries.isEmpty())
        assertNull(sparse.ageRating)
        assertTrue(sparse.watchOnline.isEmpty())
    }

    @Test fun cardExtras() {
        val movie=PoiskKino("",false)
        val doc=Json.parseToJsonElement("""{"id":3,"type":"movie",
            "countries":[{"name":"США"},{"name":"Канада"},{"name":"США"}],
            "ageRating":"16+",
            "watchability":{"online":[{"name":"Кинопоиск","logo":"https://logo.png","url":"https://watch"},{"name":"Без ссылки"}]}}""").jsonObject
        val card=movie.parseDetails(3,doc)
        assertEquals(listOf("США","Канада"),card.countries)
        assertEquals("16+",card.ageRating)
        assertEquals(2,card.watchOnline.size)
        assertEquals("Кинопоиск",card.watchOnline[0].name)
        assertEquals("https://watch",card.watchOnline[0].url)
        assertEquals("https://logo.png",card.watchOnline[0].logoUrl)
        assertNull(card.watchOnline[1].url)
        assertNull(card.watchOnline[1].logoUrl)
    }

    @Test fun ageRatingFallsBackToRatingAgeLimits() {
        val movie=PoiskKino("",false)
        val card=movie.parseDetails(4,Json.parseToJsonElement("""{"id":4,"type":"movie","ratingAgeLimits":{"value":"12"}}""").jsonObject)
        assertEquals("12+",card.ageRating)
        val ready=movie.parseDetails(5,Json.parseToJsonElement("""{"id":5,"type":"movie","ratingAgeLimits":{"value":"18+"}}""").jsonObject)
        assertEquals("18+",ready.ageRating)
    }
}
