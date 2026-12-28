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

@Serializable internal data class WatchOnlineResponse(
    val name: String,
    val url: String?,
    val logoUrl: String?
)

@Serializable internal data class CommunityRatingResponse(
    val value: Double,
    val votes: Long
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
    val countries: List<String> = emptyList(),
    val ageRating: String? = null,
    val watchOnline: List<WatchOnlineResponse>? = null,
    val userRating: CommunityRatingResponse? = null,
    val viewerRating: Int? = null,
    val viewerStatus: String?,
    val personPhotos: Map<String,String> = emptyMap(),
)

internal fun CatalogCard.response(call: ApplicationCall) = with(fields) { FilmResponse(
    id, title, description, posterUrl?.takeIf { it.startsWith("/api/posters/") }?.let { path ->
        call.attributes[PublicOriginKey] + path
    }, year, director, actors, durationMinutes, genres, rating?.let { RatingResponse(it.value,"KINOPOISK",it.votes) }, premiereDate, contentType,
    countries, ageRating, watchOnline.takeIf { it.isNotEmpty() }?.map { WatchOnlineResponse(it.name, it.url, it.logoUrl) },
    userRating?.let { CommunityRatingResponse(it.value, it.votes) }, viewerRating, viewerStatus,
    personPhotos.mapValues { call.attributes[PublicOriginKey] + it.value }
) }
