package api.film

import io.ktor.server.plugins.NotFoundException
import io.ktor.server.response.respondFile
import io.ktor.server.routing.*
import java.io.File

internal fun Route.posterRoutes() {
    val directory = File(System.getenv("POSTER_DIR") ?: "media/posters")
    get("/posters/{file}") {
        val name = call.parameters["file"].orEmpty()
        if (!Regex("[a-f0-9]{64}\\.jpg").matches(name)) throw NotFoundException()
        val file = File(directory,name)
        if (!file.isFile) throw NotFoundException()
        call.response.headers.append("Cache-Control","public, max-age=31536000, immutable")
        call.respondFile(file)
    }
}
