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
) = route("/api/$type") {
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
        val rec = store.recommendations(user.id, 0, 0)
        val pick = store.dailyPick(user.id)
        val packs = store.packs(user.id).map { it.response(user.premium) }
        val today = LocalDate.now(PeriodWindow.zone)
        val sections = buildList {
            add(
                CatalogSection(
                    key = "FOR_YOU",
                    state = rec.state,
                    availableCount = rec.available,
                    periodStart = null,
                    nextRefreshAt = rec.nextRefreshAt,
                )
            )
            add(
                CatalogSection(
                    key = "SINGLE",
                    state = if (pick.completedToday || pick.film == null) "EXHAUSTED" else "READY",
                    availableCount = if (pick.completedToday || pick.film == null) 0 else 1,
                    periodStart = null,
                    nextRefreshAt = pick.nextRefreshAt,
                )
            )
            for (kind in PeriodKind.entries) {
                val w = PeriodWindow.current(kind, today)
                val result = store.periodPage(user.id, user.premium, w, 0, 0)
                val n=result.total
                val end=if(kind==PeriodKind.HOLIDAY) result.date?.plusDays(1) ?: w.next else w.next
                add(
                    CatalogSection(
                        key = kind.name,
                        state = if (n == 0L) "EXHAUSTED" else "READY",
                        availableCount = n,
                        periodStart = (result.date ?: w.start).toString(),
                        nextRefreshAt = end.atStartOfDay(PeriodWindow.zone).toInstant().toString(),
                        coverUrl = if(kind==PeriodKind.DAY) "/api/pack-covers/${type}_day.jpg" else result.cover?.let { "/api/pack-covers/$it" },
                        title=result.title
                    )
                )
            }
            add(
                CatalogSection(
                    key = "EDITORIAL",
                    state = if (packs.isEmpty()) "EXHAUSTED" else "READY",
                    availableCount = packs.size.toLong(),
                    periodStart = null,
                    nextRefreshAt = rec.nextRefreshAt,
                )
            )
        }
        val order = store.sectionOrder(type)
        val ordered = if (order.isEmpty()) sections else sections
            .mapIndexed { index, section -> section to (order[section.key] ?: (1000 + index)) }
            .sortedBy { it.second }
            .map { it.first }
        call.respondCatalog(
            accountId = user.id,
            packs = packs,
            recommendations = DeckSummary(deckState = rec.state, availableCount = rec.available, onboarding = rec.onboarding, nextRefreshAt = rec.nextRefreshAt, rewardAvailable = rec.rewardAvailable),
            type = type,
            sections = ordered,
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
        val cursor=call.request.queryParameters["cursor"]?.let {
            if(!it.startsWith(scope)) throw BadRequestException("Invalid cursor")
            it.removePrefix(scope).split('|').also { parts -> if(parts.size!=2) throw BadRequestException("Invalid cursor") }
        }
        val after=cursor?.let { it.last().toLongOrNull()?.takeIf { pos -> pos>0 } ?: throw BadRequestException("Invalid cursor") } ?: 0L
        val result=store.periodPage(user.id,user.premium,w,after,limit+1)
        val version=(result.date ?: w.start).toString()+":"+result.revision+":"+user.premium
        if(cursor!=null && cursor.first()!=version) return@get call.respond(HttpStatusCode.Conflict,ErrorResponse("DECK_CHANGED","Restart from the first page"))
        if(result.locked) return@get call.respond(HttpStatusCode.Forbidden,ErrorResponse("PREMIUM_REQUIRED","Premium access required"))
        val rows=result.items
        val page = rows.take(limit)
        call.respond(
            Cards(
                page.map { it.card.response(call) },
                if (rows.size > limit) scope + version + "|" + page.last().position else null
            )
        )
    }
}

