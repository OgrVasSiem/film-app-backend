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
import java.util.UUID

@Serializable private data class NextQuiz(val previousRoundId: String? = null)
@Serializable private data class QuizAnswer(val roundId: String, val choiceIndex: Int)
@Serializable private data class QuizRevive(val eventId: String)
@Serializable private data class QuizResponse(
    val state: String, val roundId: String?, val questionType: String?, val prompt: String?,
    val hints: List<String>, val choices: List<String>, val stage: Int, val remainingMs: Long,
    val points: Int, val correctIndex: Int?, val selectedIndex: Int?, val earned: Int,
    val score: Long, val bestScore: Long, val lives: Int, val solved: Int, val roundMs: Long,
    val revived: Boolean
)

private fun quizId(value: String) = runCatching { UUID.fromString(value) }.getOrNull()
    ?.takeIf { it.toString().equals(value,true) } ?: throw BadRequestException("Invalid round")

private suspend fun ApplicationCall.playQuiz(store: FilmStore, game: Quiz, action: suspend () -> QuizAction) {
    val viewer = requireAccount(store) ?: return
    response.header("Cache-Control","private, no-store")
    val s = try { store.quiz(viewer.id, game, action()) }
    catch (e: GameError) {
        return when (e.code) {
            "INVALID_EVENT" -> respond(HttpStatusCode.BadRequest, ErrorResponse(e.code, "Invalid or already used ad event"))
            "REWARD_NOT_NEEDED" -> respond(HttpStatusCode.Conflict, ErrorResponse(e.code, "No life to restore"))
            "REVIVE_USED" -> respond(HttpStatusCode.Conflict, ErrorResponse(e.code, "Revive already used in this run"))
            else -> respond(HttpStatusCode.Conflict, ErrorResponse(e.code,
                if (e.code=="STALE_ROUND") "Reload current round" else "Not enough available movies"))
        }
    }
    respond(QuizResponse(s.state,s.roundId?.toString(),s.questionType,s.prompt,s.hints,s.choices,
        s.stage,s.remainingMs,s.points,s.correctIndex,s.selectedIndex,s.earned,s.score,s.bestScore,
        s.lives,s.solved,s.roundMs,s.revived))
}

internal fun Route.movieQuizRoutes(store: FilmStore) {
    for (game in Quiz.entries) route("/games/${game.name.lowercase()}") {
        get { call.playQuiz(store, game) { QuizAction.Read } }
        post("/next") {
            call.playQuiz(store, game) {
                QuizAction.Next(call.receive<NextQuiz>().previousRoundId?.let(::quizId), call.restartRequested())
            }
        }
        post("/answer") {
            call.playQuiz(store, game) {
                val answer = call.receive<QuizAnswer>()
                if (answer.choiceIndex !in 0 until 4) throw BadRequestException("Invalid choice")
                QuizAction.Answer(quizId(answer.roundId), answer.choiceIndex)
            }
        }
        post("/revive") {
            call.playQuiz(store, game) {
                val eventId = runCatching { UUID.fromString(call.receive<QuizRevive>().eventId) }
                    .getOrElse { throw BadRequestException("INVALID_EVENT") }
                QuizAction.Revive(eventId)
            }
        }
    }
}
