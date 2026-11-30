package api.packs

import api.auth.requireAccount
import api.dto.ErrorResponse
import api.film.response
import api.recommendations.DeckSummary
import api.routes.positiveId
import catalog.auth.AuthStore
import io.ktor.http.*
import io.ktor.server.plugins.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

internal fun Route.packRoutes(store: catalog.FilmStore, auth: AuthStore) {
    get("/packs") {
        val account = call.requireAccount(auth) ?: return@get
        call.respond(store.packs(account.id).map { it.response(account.premium) })
    }

    filmPageRoutes(store, auth)

    get("/packs/catalog") {
        val account = call.requireAccount(store = auth) ?: return@get
        val rec = store.recommendations(
            accountId = account.id,
            offset = 0,
            limit = 0,
            discovery = false
        )

        call.respondCatalog(
            accountId = account.id,
            packs = store.packs(
                accountId = account.id
            ).map { it.response(hasPremium = account.premium) },
            recommendations = DeckSummary(rec.state, rec.available)
        )
    }

    get("/packs/{id}/films") {
        val account = call.requireAccount(auth) ?: return@get
        val pack = store.pack(call.positiveId(), account.id) ?: throw NotFoundException()
        if (pack.premium && !account.premium) {
            return@get call.respond(
                status = HttpStatusCode.Forbidden,
                message = ErrorResponse("PREMIUM_REQUIRED", "Premium access required")
            )
        }
        call.respond(store.packFilms(pack.id, account.id).map { it.response(call) })
    }
}
