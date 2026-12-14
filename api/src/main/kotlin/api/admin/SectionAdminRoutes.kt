package api.admin

import catalog.FilmStore
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable

@Serializable internal data class SectionOrderRequest(val keys: List<String>)

private val knownSections = setOf("FOR_YOU", "SINGLE", "DAY", "HOLIDAY", "MONTH", "EDITORIAL")

fun Route.sectionAdminRoutes(store: FilmStore, secret: String) {
    get("/admin/sections/{type}") {
        if (!call.hasAdminKey(secret)) return@get call.respond(HttpStatusCode.Unauthorized)
        val type = call.parameters["type"]
        if (type != "films" && type != "series") return@get call.respond(HttpStatusCode.BadRequest)
        val order = store.sectionOrder(type).entries.sortedBy { it.value }.map { it.key }
        call.respond(SectionOrderRequest(order))
    }
    put("/admin/sections/{type}") {
        if (!call.hasAdminKey(secret)) return@put call.respond(HttpStatusCode.Unauthorized)
        val type = call.parameters["type"]
        if (type != "films" && type != "series") return@put call.respond(HttpStatusCode.BadRequest)
        val request = runCatching { call.receive<SectionOrderRequest>() }.getOrNull()
            ?: return@put call.respond(HttpStatusCode.BadRequest)
        val keys = request.keys
        if (keys.size != keys.distinct().size || keys.any { it !in knownSections })
            return@put call.respond(HttpStatusCode.BadRequest)
        store.setSectionOrder(type, keys)
        call.respond(HttpStatusCode.NoContent)
    }
}
