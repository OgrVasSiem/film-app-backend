package api.routes

import api.auth.requireAccount
import api.dto.ErrorResponse
import api.film.FilmResponse
import api.film.response
import api.library.*
import api.packs.*
import api.recommendations.*
import catalog.FilmStore
import catalog.recommendations.*
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.*
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import java.time.LocalDate

@Serializable
private data class Cards(val items: List<FilmResponse>, val nextCursor: String?)

internal fun Route.typedRoutes(
    type: String,
    store: FilmStore
) = route("/api/v2/$type") {
    val prefix = "$type|"

    recommendationRoutes(
        store = store,
        prefix = prefix
    )

    libraryRoutes(
        store = store,
        auth = store
    )

    libraryPageRoutes(
        store = store,
        prefix = prefix
    )

    filmPageRoutes(
        store = store,
        auth = store,
        prefix = prefix
    )

    get("/cards/{id}") {
        val user = call.requireAccount(store) ?: return@get
        call.respond((store.detail(user.id, call.positiveId()) ?: throw NotFoundException()).response(call))
    }

    get("/catalog") {
        val user = call.requireAccount(store) ?: return@get
        val rec = store.recommendations(user.id, 0, 1, true)
        val packs = store.packs(user.id).map { it.response(user.premium) }
        val today = LocalDate.now(PeriodWindow.zone)
        val sections = buildList {
            add(
                CatalogSection(
                    key = "FOR_YOU",
                    state = rec.state,
                    availableCount = rec.available,
                    periodStart = null,
                    nextRefreshAt = null,
                )
            )
            add(
                CatalogSection(
                    key = "SINGLE",
                    state = if (rec.films.isEmpty()) "EXHAUSTED" else "READY",
                    availableCount = rec.films.size.toLong(),
                    periodStart = null,
                    nextRefreshAt = null,
                )
            )
            for (kind in PeriodKind.entries) {
                val w = PeriodWindow.current(kind, today)
                val n = store.periodPage(user.id, user.premium, w, 0, 0).total
                add(
                    CatalogSection(
                        key = kind.name,
                        state = if (n == 0L) "EXHAUSTED" else "READY",
                        availableCount = n,
                        periodStart = w.start.toString(),
                        nextRefreshAt = w.next.atStartOfDay(PeriodWindow.zone).toInstant().toString(),
                        coverUrl = "/api/v1/pack-covers/${type}_${kind.name.lowercase()}.jpg"
                    )
                )
            }
            add(
                CatalogSection(
                    key = "EDITORIAL",
                    state = if (packs.isEmpty()) "EXHAUSTED" else "READY",
                    availableCount = packs.size.toLong(),
                    periodStart = null,
                    nextRefreshAt = null,
                )
            )
        }
        call.respondCatalog(
            accountId = user.id,
            packs = packs,
            recommendations = DeckSummary(deckState = rec.state, availableCount = rec.available),
            type = type,
            sections = sections,
            version = rec.version + store.catalogVersion(
                viewer = user.id,
                premium = user.premium
            )
        )
    }
    get("/decks/{key}") {
        val user = call.requireAccount(store) ?: return@get
        val key = PeriodKind.entries.find { it.name == call.parameters["key"] } ?: throw NotFoundException()
        val limit = call.pageLimit()
        val w = PeriodWindow.current(key)
        val scope = type + "|" + key.name + "|"
        val version = w.next.toString() + "|" + user.premium
        val after = call.request.queryParameters["cursor"]?.let { raw ->
            if (!raw.startsWith(scope)) throw BadRequestException("Invalid cursor")
            val parts = raw.removePrefix(scope).split('|')
            if (parts.size != 3) throw BadRequestException("Invalid cursor")
            if (parts.take(2).joinToString("|") != version) return@get call.respond(
                HttpStatusCode.Conflict,
                ErrorResponse("DECK_CHANGED", "Restart from the first page")
            )
            parts.last().toLongOrNull()?.takeIf { it > 0 } ?: throw BadRequestException("Invalid cursor")
        } ?: 0
        val rows = store.periodPage(user.id, user.premium, w, after, limit + 1).items
        val page = rows.take(limit)
        call.respond(
            Cards(
                page.map { it.card.response(call) },
                if (rows.size > limit) scope + version + "|" + page.last().position else null
            )
        )
    }
}
