package api.recommendations

import api.auth.requireAccount
import api.film.FilmResponse
import api.film.response
import catalog.FilmStore
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import api.dto.ErrorResponse

@Serializable internal data class DeckSummary(val deckState: String, val availableCount: Long)
@Serializable private data class Deck(val state: String, val items: List<FilmResponse>, val nextCursor: String?)
@Serializable private data class Pick(val film: FilmResponse?, val source: String)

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
        val result = store.recommendations(account.id,offset,limit,false)
        if (cursor != null && cursor[1] != result.version)
            return@get call.respond(HttpStatusCode.Conflict, ErrorResponse("DECK_CHANGED","Restart from the first page"))
        val end = offset + result.films.size
        call.respond(Deck(result.state,result.films.map { it.response(call) },
            if (end < result.available) "${prefix}${result.version}:$end" else null))
    }
    get("/recommendations/film") {
        val account = call.requireAccount(store) ?: return@get
        val result = store.recommendations(account.id,0,1,true)
        val film = result.films.firstOrNull()?.response(call)
        val source = when { film == null -> "EXHAUSTED"; result.available > 0 -> "PERSONALIZED"; else -> "DISCOVERY" }
        call.respond(Pick(film,source))
    }
}
