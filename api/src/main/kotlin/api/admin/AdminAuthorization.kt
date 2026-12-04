package api.admin

import io.ktor.server.application.ApplicationCall
import java.security.MessageDigest

internal fun ApplicationCall.hasAdminKey(secret: String): Boolean {
    val supplied = request.headers["X-Admin-Key"] ?: return false
    return secret.isNotBlank() && MessageDigest.isEqual(secret.toByteArray(), supplied.toByteArray())
}
