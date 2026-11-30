package api.film

import io.ktor.server.plugins.NotFoundException
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.*
import io.ktor.http.ContentType

internal fun Route.posterRoutes(store: catalog.FilmStore) {
    get("/posters/{file}") {
        val name = call.parameters["file"].orEmpty()
        if (!Regex("[a-f0-9]{64}\\.jpg").matches(name)) throw NotFoundException()
        val path = "/api/v1/posters/$name"
        val image = store.media(listOf(path))[path] ?: throw NotFoundException()
        call.response.headers.append("Cache-Control","public, max-age=31536000, immutable")
        call.respondBytes(image.bytes,ContentType.parse(image.mime))
    }
}
