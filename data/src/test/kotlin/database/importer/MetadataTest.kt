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
    }
}
