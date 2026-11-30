package api.packs

import catalog.FilmStore
import io.ktor.server.plugins.NotFoundException
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.http.ContentType

private val coverName = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,154}\\.(png|jpg|jpeg|webp)")

internal fun Route.packCoverRoutes(store: FilmStore) {
    get("/pack-covers/{file}") {
        val name = call.parameters["file"] ?: throw NotFoundException()
        if (!coverName.matches(name)) throw NotFoundException()
        val path = "/api/v1/pack-covers/$name"
        val image = store.media(listOf(path))[path] ?: throw NotFoundException()
        call.respondBytes(image.bytes,ContentType.parse(image.mime))
    }
}
