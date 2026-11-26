package api.profile

import api.auth.requireAccount
import api.auth.normalizedLogin
import api.dto.ErrorResponse
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.receive
import catalog.auth.Account
import catalog.auth.AuthStore
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable

internal fun Route.profileRoutes(store: AuthStore) {
    put("/me/password") {
        val user = call.requireAccount(store) ?: return@put
        val password = call.receive<Password>().password
        if (password.length !in 8..128) throw BadRequestException("Invalid password")
        val profile = store.protect(user.id,password)
            ?: return@put call.respond(HttpStatusCode.Conflict,ErrorResponse("ALREADY_PROTECTED","Password already set"))
        call.respond(profile.response())
    }
    get("/me/login-availability") {
        call.requireAccount(store) ?: return@get
        val login = normalizedLogin(call.request.queryParameters["login"].orEmpty())
        call.respond(Availability(login,store.available(login)))
    }
    put("/me/login") {
        val user = call.requireAccount(store) ?: return@put
        val profile = store.rename(user.id,normalizedLogin(call.receive<Login>().login))
            ?: return@put call.respond(HttpStatusCode.Conflict,ErrorResponse("LOGIN_TAKEN","Login already in use"))
        call.respond(profile.response())
    }
    delete("/me") {
        val user = call.requireAccount(store) ?: return@delete
        if (!call.receive<Deletion>().confirmed) throw BadRequestException("Confirmation required")
        store.deleteAccount(user.id)
        call.respond(HttpStatusCode.NoContent)
    }
    get("/me") {
        val account = call.requireAccount(store) ?: return@get
        call.respond(account.response())
    }
}

@Serializable private data class Password(val password: String)
@Serializable private data class Login(val login: String)
@Serializable private data class Availability(val login: String,val available: Boolean)
@Serializable private data class Deletion(val confirmed: Boolean)

@Serializable internal data class AccountResponse(val id: Long, val login: String, val premium: Boolean, val adsEnabled: Boolean,val passwordProtected: Boolean, val streakDays: Int)

internal fun Account.response() = AccountResponse(id, login, premium, !premium,passwordProtected,streakDays)
