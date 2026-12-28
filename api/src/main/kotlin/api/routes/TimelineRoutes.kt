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

@Serializable private data class TimelineNext(val previousRoundId: String? = null)
@Serializable private data class TimelineAnswer(val roundId: String, val gapIndex: Int)
@Serializable private data class TimelineMovie(val title: String, val posterUrl: String, val year: Int?)
@Serializable private data class TimelineResponse(
    val state: String, val roundId: String?, val timeline: List<TimelineMovie>, val movie: TimelineMovie?,
    val selectedGap: Int?, val correctGap: Int?, val mistakes: Int, val livesLeft: Int,
    val score: Int, val bestScore: Int
)

private fun timelineId(value: String) = runCatching { UUID.fromString(value) }.getOrNull()
    ?.takeIf { it.toString().equals(value, true) } ?: throw BadRequestException("Invalid round")

private suspend fun ApplicationCall.playTimeline(store: FilmStore, action: suspend () -> TimelineAction) {
    val viewer = requireAccount(store) ?: return
    response.header("Cache-Control", "private, no-store")
    val s = try { store.timeline(viewer.id, action()) }
    catch (e: GameError) {
        if (e.code == "INVALID_GAP") return respond(HttpStatusCode.BadRequest, ErrorResponse(e.code, "Invalid gap index"))
        return respond(HttpStatusCode.Conflict, ErrorResponse(e.code,
            if (e.code == "STALE_ROUND") "Reload current round" else "Need movies from three different years"))
    }
    fun TimelineCard.dto() = TimelineMovie(title, attributes[PublicOriginKey] + posterPath, year)
    respond(TimelineResponse(s.state, s.roundId?.toString(), s.timeline.map { it.dto() }, s.movie?.dto(),
        s.selectedGap, s.correctGap, s.mistakes, 3 - s.mistakes, s.score, s.bestScore))
}

internal fun Route.timelineRoutes(store: FilmStore) {
    route("/games/timeline") {
        get { call.playTimeline(store) { TimelineAction.Read } }
        post("/next") {
            call.playTimeline(store) {
                TimelineAction.Next(call.receive<TimelineNext>().previousRoundId?.let(::timelineId), call.restartRequested())
            }
        }
        post("/answer") {
            call.playTimeline(store) {
                val input = call.receive<TimelineAnswer>()
                TimelineAction.Answer(timelineId(input.roundId), input.gapIndex)
            }
        }
    }
}
