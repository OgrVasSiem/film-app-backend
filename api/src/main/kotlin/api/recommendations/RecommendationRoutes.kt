package api.recommendations

import api.auth.requireAccount
import api.film.FilmResponse
import api.film.response
import catalog.FilmStore
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import java.util.UUID
import kotlinx.serialization.Serializable
import api.dto.ErrorResponse

@Serializable internal data class DeckSummary(val deckState: String, val availableCount: Long, val onboarding: Boolean, val nextRefreshAt: String?, val rewardAvailable: Boolean = false)
@Serializable private data class Deck(val state: String, val items: List<FilmResponse>, val nextCursor: String?, val onboarding: Boolean, val nextRefreshAt: String?, val rewardAvailable: Boolean = false)
@Serializable private data class DeckReward(val eventId: String)
@Serializable private data class Pick(
    val film: FilmResponse?,
    val source: String,
    val completedToday: Boolean,
    val nextRefreshAt: String,
    val mood: String = "",
    val becauseFilm: String? = null,
)

private val moods = setOf("GRIPPING", "COZY", "FUNNY", "EMOTIONAL", "DARK", "SMART", "EPIC")

internal fun ApplicationCall.pageLimit() = (request.queryParameters["limit"] ?: "10").toIntOrNull()
    ?.takeIf { it in 1..30 } ?: throw BadRequestException("Invalid limit")

internal fun Route.recommendationRoutes(store: FilmStore, prefix: String = "") {
    get("/recommendations/deck") {
        val account = call.requireAccount(store) ?: return@get
        val limit = call.pageLimit()
        val cursor = call.request.queryParameters["cursor"]?.let {
            Regex("([a-f0-9]{32}):([0-9]{1,9})").matchEntire(it.removePrefix(prefix))?.takeIf { _ -> it.startsWith(prefix) }?.groupValues
                ?: throw BadRequestException("Invalid cursor")
        }
        val offset = cursor?.get(2)?.toInt() ?: 0
        val open = call.request.queryParameters["open"].equals("true", true)
        val result = store.recommendations(account.id,offset,limit,open)
        if (cursor != null && cursor[1] != result.version)
            return@get call.respond(HttpStatusCode.Conflict, ErrorResponse("DECK_CHANGED","Restart from the first page"))
        val end = offset + result.films.size
        call.respond(Deck(result.state,result.films.map { it.response(call) },
            if (end < result.available) "${prefix}${result.version}:$end" else null, result.onboarding, result.nextRefreshAt, result.rewardAvailable))
    }
    post("/recommendations/deck/reward") {
        val account = call.requireAccount(store) ?: return@post
        val reward = call.receive<DeckReward>()
        val eventId = runCatching { UUID.fromString(reward.eventId) }.getOrElse { throw BadRequestException("INVALID_EVENT") }
        store.deckReward(account.id, eventId)
        call.respond(HttpStatusCode.NoContent)
    }
    get("/recommendations/film") {
        val account = call.requireAccount(store) ?: return@get
        val mood = call.request.queryParameters["mood"]?.trim()?.uppercase()
            ?.let { if (it == "ANY") "" else it } ?: ""
        if (mood.isNotEmpty() && mood !in moods) throw BadRequestException("Invalid mood")
        val result = store.dailyPick(account.id, mood)
        call.respond(Pick(result.film?.response(call), result.source, result.completedToday, result.nextRefreshAt, result.mood, result.becauseFilm))
    }
}
