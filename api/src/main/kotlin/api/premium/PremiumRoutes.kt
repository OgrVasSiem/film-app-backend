package api.premium

import api.auth.requireAccount
import api.dto.ErrorResponse
import api.profile.response
import catalog.auth.AuthStore
import catalog.premium.PremiumStore
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable

private val purchaseIdPattern = Regex("[A-Za-z0-9._-]{1,128}")

internal fun Route.premiumRoutes(store: AuthStore, premium: PremiumStore) {
    post("/premium/validate") {
        val user = call.requireAccount(store) ?: return@post
        val input = call.receive<PurchaseValidate>()
        if (!purchaseIdPattern.matches(input.purchaseId) || !purchaseIdPattern.matches(input.productId) || !purchaseIdPattern.matches(input.invoiceId))
            throw BadRequestException("Invalid purchase")
        val state = premium.validate(user.id, input.purchaseId, input.productId, input.invoiceId, input.sandbox)
        call.respondOutcome(store, user.id, state)
    }
    post("/premium/sync") {
        val user = call.requireAccount(store) ?: return@post
        val input = call.receive<SubscriptionSync>()
        if (!purchaseIdPattern.matches(input.purchaseId) || !purchaseIdPattern.matches(input.productId))
            throw BadRequestException("Invalid purchase")
        val state = premium.sync(user.id, input.purchaseId, input.productId, input.expirationMillis, input.sandbox)
        call.respondOutcome(store, user.id, state)
    }
}

private suspend fun ApplicationCall.respondOutcome(store: AuthStore, accountId: Long, state: String) {
    if (state == "OK") {
        val account = store.accountById(accountId) ?: return respond(HttpStatusCode.NotFound, ErrorResponse("NOT_FOUND", "Account not found"))
        return respond(account.response())
    }
    val status = when (state) {
        "PRODUCT_MISMATCH", "INVALID_PURCHASE", "SANDBOX_NOT_ALLOWED" -> HttpStatusCode.BadRequest
        "PURCHASE_TAKEN" -> HttpStatusCode.Forbidden
        "PASSWORD_REQUIRED" -> HttpStatusCode.Conflict
        "PURCHASE_NOT_FOUND" -> HttpStatusCode.NotFound
        else -> HttpStatusCode.ServiceUnavailable
    }
    val message = when (state) {
        "PRODUCT_MISMATCH" -> "Unknown subscription product"
        "INVALID_PURCHASE" -> "Purchase is not confirmed by RuStore"
        "SANDBOX_NOT_ALLOWED" -> "Sandbox purchases are not accepted"
        "PURCHASE_TAKEN" -> "Purchase belongs to another account"
        "PASSWORD_REQUIRED" -> "Set a password before purchasing Premium"
        "PURCHASE_NOT_FOUND" -> "Purchase is not registered, validate it first"
        "KEY_MISSING" -> "RuStore service key is not configured"
        else -> "RuStore validation failed, try again later"
    }
    respond(status, ErrorResponse(state, message))
}

@Serializable private data class PurchaseValidate(val purchaseId: String, val productId: String, val invoiceId: String, val sandbox: Boolean)
@Serializable private data class SubscriptionSync(val purchaseId: String, val productId: String, val expirationMillis: Long? = null, val sandbox: Boolean)
