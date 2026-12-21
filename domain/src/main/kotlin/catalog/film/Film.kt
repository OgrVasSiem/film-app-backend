package catalog.film

data class Rating(val value: Double, val votes: Long?)

data class CommunityRating(val value: Double, val votes: Long)

data class WatchOnline(val name: String, val url: String?, val logoUrl: String?)

sealed interface CatalogCard {
    val fields: CardFields
    val id get() = fields.id
    val contentType: String
}
data class Film(override val fields: CardFields) : CatalogCard { override val contentType = "films" }
data class Series(override val fields: CardFields) : CatalogCard { override val contentType = "series" }

data class CardFields(
    val id: Long,
    val title: String,
    val description: String,
    val posterUrl: String?,
    val year: Int?,
    val director: String?,
    val actors: List<String>,
    val durationMinutes: Int?,
    val genres: List<String>,
    val rating: Rating?,
    val premiereDate: String?,
    val countries: List<String> = emptyList(),
    val ageRating: String? = null,
    val watchOnline: List<WatchOnline> = emptyList(),
    val userRating: CommunityRating? = null,
    // Оценка текущего зрителя; заполняется только в деталях карточки.
    val viewerRating: Int? = null,
    val personPhotos: Map<String,String> = emptyMap(),
)
