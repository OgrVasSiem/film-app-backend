package api.routes

import api.admin.packAdminRoutes
import catalog.FilmStore
import io.ktor.server.application.Application
import io.ktor.server.routing.*

fun Application.configureRouting(filmStore: FilmStore, seriesStore: FilmStore, admin: catalog.packs.PackAdmin, seriesAdmin: catalog.packs.PackAdmin, adminKey: String) {
    routing {
        filmRoutes(filmStore)
        typedRoutes("films",filmStore)
        typedRoutes("series",seriesStore)
        packAdminRoutes(seriesAdmin,adminKey,"/admin/series/packs")
        packAdminRoutes(admin, adminKey)
    }
}
