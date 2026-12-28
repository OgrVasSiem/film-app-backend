package api.profile

import api.auth.requireAccount
import api.dto.ErrorResponse
import catalog.auth.AuthStore
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.receive
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.util.UUID

@Serializable private data class Streak(
    val today: String, val timeZone: String, val streakDays: Int, val activeToday: Boolean,
    val activeDays: List<String>, val restoredDays: List<String>, val lostStreakDays: Int,
    val canRestore: Boolean, val missedDate: String?, val expiresAt: String?, val method: String?
)
@Serializable private data class Gap(val missedDate: String)
@Serializable private data class Ticket(val rewardId: String)

internal fun Route.streakRoutes(store: AuthStore) {
    get("/me/streak") {
        val user = call.requireAccount(store) ?: return@get
        call.response.header("Cache-Control", "private, no-store")
        val s = store.streak(user.id)
        call.respond(Streak(s.today, s.zone, s.days, s.activeToday, s.active, s.restored,
            s.lost, s.gap != null, s.gap, s.deadline, s.gap?.let { "REWARDED" }))
    }
    post("/me/streak/rewards") {
        val user = call.requireAccount(store) ?: return@post
        val date = call.receive<Gap>().missedDate
        val gap = runCatching { LocalDate.parse(date) }.getOrNull()
            ?.takeIf { it.year in 1..9999 } ?: throw BadRequestException("Invalid date")
        val id = store.issueRecovery(user.id, gap)
            ?: return@post call.respond(HttpStatusCode.Conflict, ErrorResponse("NOT_ELIGIBLE", "Gap is not recoverable"))
        call.respond(Ticket(id))
    }
    post("/me/streak/rewards/confirm") {
        val user = call.requireAccount(store) ?: return@post
        val value = call.receive<Ticket>().rewardId
        val id = runCatching { UUID.fromString(value) }.getOrNull()
            ?.takeIf { it.toString().equals(value, true) } ?: throw BadRequestException("Invalid rewardId")
        when (store.confirmRecovery(user.id, id)) {
            "OK" -> call.respond(HttpStatusCode.NoContent)
            "REWARD_EXPIRED" -> call.respond(HttpStatusCode.Gone, ErrorResponse("REWARD_EXPIRED", "Reward expired"))
            else -> call.respond(HttpStatusCode.NotFound, ErrorResponse("NOT_FOUND", "Resource not found"))
        }
    }
}
