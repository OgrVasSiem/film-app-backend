package api.routes

import api.admin.packAdminRoutes
import api.admin.sectionAdminRoutes
import catalog.FilmStore
import io.ktor.server.application.Application
import io.ktor.server.routing.*

fun Application.configureRouting(filmStore: FilmStore, seriesStore: FilmStore, admin: catalog.packs.PackAdmin, seriesAdmin: catalog.packs.PackAdmin, adminKey: String, premium: catalog.premium.PremiumStore) {
    routing {
        filmRoutes(filmStore, premium)
        typedRoutes("films",filmStore)
        typedRoutes("series",seriesStore)
        packAdminRoutes(seriesAdmin,adminKey,"/admin/series/packs")
        packAdminRoutes(admin, adminKey)
        sectionAdminRoutes(filmStore, adminKey)
    }
}
