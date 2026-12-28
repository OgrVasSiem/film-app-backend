package api.library

import api.auth.requireAccount
import api.routes.positiveId
import catalog.auth.AuthStore
import catalog.library.FilmStatus
import catalog.library.LibraryStore
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.NotFoundException
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable

internal fun Route.libraryRoutes(store: LibraryStore, auth: AuthStore) {
    put("/library/{id}") {
        val account = call.requireAccount(auth) ?: return@put
        if (!store.setStatus(account, call.positiveId(), call.receive<StatusRequest>().status)) {
            throw NotFoundException()
        }
        call.respond(HttpStatusCode.NoContent)
    }
    delete("/library/joint-matches/{id}") {
        val account = call.requireAccount(auth) ?: return@delete
        val params = call.request.queryParameters
        val key = when {
            params.names() == setOf("allGroups") && params.getAll("allGroups") == listOf("true") -> null
            params.names() == setOf("groupKey") -> params.getAll("groupKey")?.singleOrNull()
                ?.takeIf { it.matches(Regex("[0-9a-f]{32}")) } ?: throw BadRequestException("Invalid groupKey")
            else -> throw BadRequestException("Specify one groupKey or allGroups=true")
        }
        store.removeJointMatch(account.id, call.positiveId(), key)
        call.respond(HttpStatusCode.NoContent)
    }
    delete("/library/joint-matches") {
        val account = call.requireAccount(auth) ?: return@delete
        if (call.request.queryParameters.names().isNotEmpty()) throw BadRequestException("Unexpected parameters")
        store.clearJointMatches(account.id)
        call.respond(HttpStatusCode.NoContent)
    }
    delete("/library/{id}") {
        val account = call.requireAccount(auth) ?: return@delete
        store.clearStatus(account.id, call.positiveId())
        call.respond(HttpStatusCode.NoContent)
    }
    put("/ratings/{id}") {
        val account = call.requireAccount(auth) ?: return@put
        val rating = call.receive<RatingRequest>().rating
        if (rating !in 1..10) throw BadRequestException("Rating must be between 1 and 10")
        if (!store.setRating(account.id, call.positiveId(), rating)) throw NotFoundException()
        call.respond(HttpStatusCode.NoContent)
    }
    delete("/ratings/{id}") {
        val account = call.requireAccount(auth) ?: return@delete
        store.clearRating(account.id, call.positiveId())
        call.respond(HttpStatusCode.NoContent)
    }
}

@Serializable private data class StatusRequest(val status: FilmStatus)
@Serializable internal data class RatingRequest(val rating: Int)
