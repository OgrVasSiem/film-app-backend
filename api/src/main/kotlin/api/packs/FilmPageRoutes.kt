package api.packs

import api.auth.requireAccount
import api.dto.ErrorResponse
import api.film.FilmResponse
import api.film.response
import api.routes.positiveId
import catalog.auth.AuthStore
import catalog.packs.PackStore
import catalog.packs.FilmCursor
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.NotFoundException
import io.ktor.server.response.respond
import io.ktor.server.routing.*

@kotlinx.serialization.Serializable
private data class FilmPageResponse(val items: List<FilmResponse>, val nextCursor: String?)

internal fun Route.filmPageRoutes(store: PackStore, auth: AuthStore, prefix: String = "") {
    suspend fun io.ktor.server.application.ApplicationCall.setLike(like:Boolean) {
        val user=requireAccount(auth) ?: return
        val id=positiveId()
        val target=store.pack(id,user.id) ?: throw NotFoundException()
        if(!target.isAuthor) throw BadRequestException("Author packs only")
        if(target.premium && !user.premium) return respond(HttpStatusCode.Forbidden,ErrorResponse("PREMIUM_REQUIRED","Premium access required"))
        if(!store.likePack(id,user.id,like)) throw NotFoundException()
        respond(HttpStatusCode.NoContent)
    }
    put("/packs/{id}/like") { call.setLike(true) }
    delete("/packs/{id}/like") { call.setLike(false) }
    get("/packs/{id}/films/page") {
        val account = call.requireAccount(auth) ?: return@get
        val id = call.positiveId()
        val pack = store.pack(id, account.id) ?: throw NotFoundException()
        if (pack.premium && !account.premium) {
            return@get call.respond(HttpStatusCode.Forbidden, ErrorResponse("PREMIUM_REQUIRED", "Premium access required"))
        }
        val params = call.request.queryParameters
        val all=params["includeDecided"]?.let { it.toBooleanStrictOrNull() ?: throw BadRequestException("Invalid includeDecided") } ?: false
        val scope=if(all) prefix+"all|" else prefix
        val limit = (params["limit"] ?: "10").toIntOrNull()?.takeIf { it in 1..30 }
            ?: throw BadRequestException("Invalid limit")
        val cursor = params["cursor"]?.let { value ->
            if (!value.startsWith(scope)) throw BadRequestException("Invalid cursor")
            val raw = value.removePrefix(scope)
            val parts = raw.split(':', limit = 3)
            val position = parts.getOrNull(1)?.toIntOrNull()
            val filmId = parts.getOrNull(2)?.toLongOrNull()
            if (parts.first().toLongOrNull() != id || position == null || filmId == null || filmId <= 0)
                throw BadRequestException("Invalid cursor")
            FilmCursor(position, filmId)
        }
        val rows = store.filmPage(id, account.id, cursor, limit + 1, all)
        val page = rows.take(limit)
        val next = if (rows.size > limit) page.last().let { "${scope}$id:${it.position}:${it.film.id}" } else null
        call.respond(FilmPageResponse(page.map { it.film.response(call) }, next))
    }
}
