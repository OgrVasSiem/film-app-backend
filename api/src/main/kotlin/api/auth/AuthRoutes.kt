package api.auth

import api.dto.ErrorResponse
import api.plugins.SlidingWindowLimiter
import api.profile.AccountResponse
import api.profile.response
import catalog.auth.AuthStore
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import java.util.Locale
import kotlinx.serialization.Serializable

internal fun Route.authRoutes(store: AuthStore) {
    val loginFailures = SlidingWindowLimiter(limit = 10, windowMillis = 10 * 60_000)
    post("/auth/start") {
        val session = store.start()
        call.respond(HttpStatusCode.Created, SessionResponse(session.token,session.account.response()))
    }
    post("/auth/login") {
        val (login, password) = call.credentials()
        val account = store.signIn(login, password)
        if (account == null) {
            if (!loginFailures.allow(login)) {
                call.response.header("Retry-After", "600")
                return@post call.respond(HttpStatusCode.TooManyRequests, ErrorResponse("RATE_LIMITED", "Too many attempts, try again later"))
            }
            return@post call.respond(HttpStatusCode.Unauthorized, ErrorResponse("INVALID_CREDENTIALS", "Invalid login or password"))
        }
        call.respond(SessionResponse(store.createSession(account.id), account.response()))
    }
    post("/auth/logout") {
        call.requireAccount(store) ?: return@post
        call.token()?.let { store.endSession(it) }
        call.respond(HttpStatusCode.NoContent)
    }
}

@Serializable private data class Credentials(val login: String, val password: String)
@Serializable private data class SessionResponse(val token: String, val account: AccountResponse)

private val loginPattern = Regex("[a-z0-9_.-]{3,32}")

internal fun normalizedLogin(raw: String): String {
    val login = raw.trim().lowercase(Locale.ROOT)
    if (!loginPattern.matches(login)) throw BadRequestException("Invalid login")
    return login
}

private suspend fun ApplicationCall.credentials(): Credentials {
    val body = receive<Credentials>()
    val login = normalizedLogin(body.login)
    if (body.password.length !in 8..128) {
        throw BadRequestException("Invalid credentials format")
    }
    return body.copy(login = login)
}
