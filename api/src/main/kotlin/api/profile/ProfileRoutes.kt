package api.profile

import io.ktor.server.request.receiveChannel
import io.ktor.server.request.contentType
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import io.ktor.server.response.*
import io.ktor.http.ContentType
import api.auth.requireAccount
import api.auth.normalizedLogin
import api.auth.token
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
    streakRoutes(store)
    get("/avatars") {
        call.requireAccount(store) ?: return@get
        call.respond((1..6).map { Avatar("dino-$it","/api/avatars/dino-$it") })
    }
    get("/avatars/{name}") {
        val user=call.requireAccount(store) ?: return@get
        val asset=store.avatar(user.id,call.parameters["name"].orEmpty()) ?: throw io.ktor.server.plugins.NotFoundException()
        call.response.header("Cache-Control","private, no-cache")
        call.respondBytes(asset.bytes,ContentType.parse(asset.mime))
    }
    put("/me/avatar") {
        val user=call.requireAccount(store) ?: return@put
        val updated=when(call.request.contentType().withoutParameters()) {
            ContentType.Application.Json -> store.changeAvatar(user.id,call.receive<Selection>().avatarId,null)
            ContentType.Image.JPEG,ContentType.Image.PNG -> {
                val data=call.receiveChannel().readRemaining(65537L).readByteArray()
                if(data.size>65536) return@put call.respond(HttpStatusCode.PayloadTooLarge,ErrorResponse("AVATAR_TOO_LARGE","Maximum 65536 bytes"))
                store.changeAvatar(user.id,null,data)
            }
            else -> null
        } ?: return@put call.respond(HttpStatusCode.BadRequest,ErrorResponse("INVALID_AVATAR","Select a dinosaur or upload JPEG/PNG"))
        call.respond(updated.response())
    }
    put("/me/password") {
        val user = call.requireAccount(store) ?: return@put
        if (user.passwordProtected) return@put call.respond(HttpStatusCode.Conflict,ErrorResponse("ALREADY_PROTECTED","Password already set"))
        if (user.loginChangeRequired) return@put call.respond(HttpStatusCode.Conflict,ErrorResponse("LOGIN_CHANGE_REQUIRED","Choose a login first"))
        val password = call.receive<Password>().password
        validatePassword(password)
        val profile = store.protect(user.id,password)
            ?: return@put call.respond(HttpStatusCode.Conflict,ErrorResponse("ALREADY_PROTECTED","Password already set"))
        call.respond(profile.response())
    }
    put("/me/password/change") {
        val user = call.requireAccount(store) ?: return@put
        val input = call.receive<PasswordChange>()
        validatePassword(input.newPassword)
        if (input.currentPassword.length !in 8..128 || !store.changePassword(user.id,input.currentPassword,input.newPassword,call.token()))
            return@put call.respond(HttpStatusCode.Forbidden,ErrorResponse("INVALID_CURRENT_PASSWORD","Incorrect current password"))
        call.respond(HttpStatusCode.NoContent)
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

private fun validatePassword(value: String) {
    if (value.length !in 8..24 || value.none { it in 'A'..'Z' || it in 'a'..'z' } ||
        value.none { it in '0'..'9' } || value.codePoints().anyMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.CYRILLIC })
        throw BadRequestException("Invalid password")
}

@Serializable private data class Selection(val avatarId:String)
@Serializable private data class Avatar(val avatarId:String,val avatarUrl:String)
@Serializable private data class PasswordChange(val currentPassword: String,val newPassword: String)
@Serializable private data class Password(val password: String)
@Serializable private data class Login(val login: String)
@Serializable private data class Availability(val login: String,val available: Boolean)
@Serializable private data class Deletion(val confirmed: Boolean)

@Serializable internal data class AccountResponse(val id: Long, val login: String, val premium: Boolean, val adsEnabled: Boolean,val passwordProtected: Boolean, val streakDays: Int, val totalDays: Int,val loginChangeRequired: Boolean, val activeDays: List<String>,val avatarId:String,val avatarUrl:String)

internal fun Account.response() = AccountResponse(id, login, premium, !premium,passwordProtected,streakDays,totalDays,loginChangeRequired,activeDays,avatarId,"/api/avatars/$avatarId")
