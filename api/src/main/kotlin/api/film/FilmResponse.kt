package api.film

import api.plugins.PublicOriginKey
import catalog.film.CatalogCard
import io.ktor.server.application.ApplicationCall
import kotlinx.serialization.Serializable

@Serializable internal data class RatingResponse(
    val value: Double,
    val source: String,
    val votes: Long?
)

@Serializable internal data class FilmResponse(
    val id: Long,
    val title: String,
    val description: String,
    val posterUrl: String?,
    val year: Int?,
    val director: String?,
    val actors: List<String>,
    val durationMinutes: Int?,
    val genres: List<String>,
    val rating: RatingResponse?,
    val premiereDate: String?,
    val contentType: String,
)

internal fun CatalogCard.response(call: ApplicationCall) = with(fields) { FilmResponse(
    id, title, description, posterUrl?.takeIf { it.startsWith("/api/posters/") }?.let { path ->
        call.attributes[PublicOriginKey] + path
    }, year, director, actors, durationMinutes, genres, rating?.let { RatingResponse(it.value,"KINOPOISK",it.votes) }, premiereDate, contentType
) }
