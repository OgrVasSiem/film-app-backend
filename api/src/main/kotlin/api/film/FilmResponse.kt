package api.film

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
    id, title, description, posterUrl?.takeIf { it.startsWith("/api/v1/posters/") }?.let { path ->
        val origin = System.getenv("PUBLIC_BASE_URL")?.trimEnd('/')?.takeIf { it.isNotEmpty() }
            ?: (call.request.local.scheme + "://" + call.request.headers["Host"])
        origin + path
    }, year, director, actors, durationMinutes, genres, rating?.let { RatingResponse(it.value,"KINOPOISK",it.votes) }, premiereDate, contentType
) }
