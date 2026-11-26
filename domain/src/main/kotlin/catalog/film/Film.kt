package catalog.film

data class Rating(val value: Double, val votes: Long?)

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
)
