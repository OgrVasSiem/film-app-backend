package api.routes

import api.film.posterRoutes
import api.auth.authRoutes
import api.packs.packCoverRoutes
import api.premium.premiumRoutes
import api.profile.profileRoutes
import catalog.FilmStore
import catalog.premium.PremiumStore
import io.ktor.server.routing.*

fun Route.filmRoutes(store: FilmStore, premium: PremiumStore) = route("/api") {
    posterRoutes(store)
    packCoverRoutes(store)
    authRoutes(store)
    jointRoutes(store)
    posterGameRoutes(store)
    higherLowerRoutes(store)
    movieQuizRoutes(store)
    timelineRoutes(store)
    profileRoutes(store)
    premiumRoutes(store, premium)
}
