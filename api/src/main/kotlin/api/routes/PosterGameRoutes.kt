package api.routes

import api.auth.requireAccount
import api.dto.ErrorResponse
import catalog.FilmStore
import catalog.game.*
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.receive
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import java.util.Base64
import java.util.UUID

@Serializable private data class NextPoster(val previousRoundId: String? = null)
@Serializable private data class PosterAnswer(val roundId: String, val choiceIndex: Int)
@Serializable private data class PosterRevive(val eventId: String)
@Serializable private data class PosterResponse(
    val state: String, val roundId: String?, val choices: List<String>, val posterBase64: String?,
    val stage: Int, val remainingMs: Long, val points: Int, val correctIndex: Int?,
    val selectedIndex: Int?, val earned: Int, val score: Long, val bestScore: Long, val solved: Int,
    val lives: Int, val revived: Boolean
)

private fun roundId(value: String) = runCatching { UUID.fromString(value) }.getOrNull()
    ?.takeIf { it.toString().equals(value,true) } ?: throw BadRequestException("Invalid round")

private suspend fun ApplicationCall.playPoster(store: FilmStore, action: suspend () -> PosterAction) {
    val viewer = requireAccount(store) ?: return
    response.header("Cache-Control","private, no-store")
    val s = try { store.posterGame(viewer.id, action()) }
    catch (e: GameError) {
        return when (e.code) {
            "INVALID_EVENT" -> respond(HttpStatusCode.BadRequest, ErrorResponse(e.code, "Invalid or already used ad event"))
            "REWARD_NOT_NEEDED" -> respond(HttpStatusCode.Conflict, ErrorResponse(e.code, "No life to restore"))
            "REVIVE_USED" -> respond(HttpStatusCode.Conflict, ErrorResponse(e.code, "Revive already used in this run"))
            else -> respond(HttpStatusCode.Conflict, ErrorResponse(e.code,
                if (e.code=="STALE_ROUND") "Reload current round" else "Not enough available movies"))
        }
    }
    respond(PosterResponse(s.state,s.roundId?.toString(),s.choices,
        s.jpeg?.let { Base64.getEncoder().encodeToString(it) },s.stage,s.remainingMs,s.points,
        s.correctIndex,s.selectedIndex,s.earned,s.score,s.bestScore,s.solved,s.lives,s.revived))
}

internal fun Route.posterGameRoutes(store: FilmStore) {
    route("/games/poster") {
        get { call.playPoster(store) { PosterAction.Read } }
        post("/next") {
            call.playPoster(store) {
                PosterAction.Next(call.receive<NextPoster>().previousRoundId?.let(::roundId), call.restartRequested())
            }
        }
        post("/answer") {
            call.playPoster(store) {
                val answer = call.receive<PosterAnswer>()
                if (answer.choiceIndex !in 0..3) throw BadRequestException("Invalid choice")
                PosterAction.Answer(roundId(answer.roundId), answer.choiceIndex)
            }
        }
        post("/revive") {
            call.playPoster(store) {
                val eventId = runCatching { UUID.fromString(call.receive<PosterRevive>().eventId) }
                    .getOrElse { throw BadRequestException("INVALID_EVENT") }
                PosterAction.Revive(eventId)
            }
        }
    }
}
