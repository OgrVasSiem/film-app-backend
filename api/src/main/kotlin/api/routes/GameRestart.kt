package api.routes

import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.BadRequestException

internal fun ApplicationCall.restartRequested(): Boolean {
    val values = request.queryParameters.getAll("restart") ?: return false
    return values.singleOrNull()?.toBooleanStrictOrNull()
        ?: throw BadRequestException("Expected restart=true or restart=false")
}
