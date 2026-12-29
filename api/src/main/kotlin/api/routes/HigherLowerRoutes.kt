package api.routes

import api.auth.requireAccount
import api.dto.ErrorResponse
import api.plugins.PublicOriginKey
import catalog.FilmStore
import catalog.game.*
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.receive
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable private data class Advance(val previousRoundId: String? = null)
@Serializable private data class Guess(val roundId: String, val choice: String)
@Serializable private data class RatingRevive(val eventId: String)
@Serializable private data class Movie(val title: String, val year: Int?, val posterUrl: String, val rating: Double?)
@Serializable private data class PairResponse(
    val state: String, val roundId: String?, val first: Movie?, val second: Movie?,
    val choice: String?, val correctChoice: String?, val score: Long, val bestScore: Long, val lives: Int,
    val revived: Boolean
)

private fun parseRound(value: String) = runCatching { UUID.fromString(value) }.getOrNull()
    ?.takeIf { it.toString().equals(value,true) } ?: throw BadRequestException("Invalid round")

private suspend fun ApplicationCall.compareRatings(store: FilmStore, action: suspend () -> RatingAction) {
    val viewer = requireAccount(store) ?: return
    response.header("Cache-Control","private, no-store")
    val result = try { store.higherLower(viewer.id,action()) }
    catch (e: GameError) {
        return when (e.code) {
            "INVALID_EVENT" -> respond(HttpStatusCode.BadRequest,ErrorResponse(e.code,"Invalid or already used ad event"))
            "REWARD_NOT_NEEDED" -> respond(HttpStatusCode.Conflict,ErrorResponse(e.code,"No life to restore"))
            "REVIVE_USED" -> respond(HttpStatusCode.Conflict,ErrorResponse(e.code,"Revive already used in this run"))
            else -> respond(HttpStatusCode.Conflict,ErrorResponse(e.code,
                if (e.code=="STALE_ROUND") "Reload current round" else "Not enough rated movies"))
        }
    }
    fun RatingMovie.dto() = Movie(title,year,attributes[PublicOriginKey]+posterPath,rating)
    respond(PairResponse(result.state,result.roundId?.toString(),result.first?.dto(),result.second?.dto(),
        result.choice?.name,result.correctChoice?.name,result.score,result.bestScore,result.lives,result.revived))
}

internal fun Route.higherLowerRoutes(store: FilmStore) {
    route("/games/higher-lower") {
        get { call.compareRatings(store) { RatingAction.Read } }
        post("/next") {
            call.compareRatings(store) { RatingAction.Next(call.receive<Advance>().previousRoundId?.let(::parseRound), call.restartRequested()) }
        }
        post("/answer") {
            call.compareRatings(store) {
                val input = call.receive<Guess>()
                val choice = Direction.entries.find { it.name == input.choice }
                    ?: throw BadRequestException("Invalid choice")
                RatingAction.Answer(parseRound(input.roundId),choice)
            }
        }
        post("/revive") {
            call.compareRatings(store) {
                val eventId = runCatching { UUID.fromString(call.receive<RatingRevive>().eventId) }
                    .getOrElse { throw BadRequestException("INVALID_EVENT") }
                RatingAction.Revive(eventId)
            }
        }
    }
}
