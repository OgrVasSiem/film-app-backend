package api.admin

import api.routes.positiveId
import catalog.packs.PackAdmin
import catalog.packs.PackResult
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import io.ktor.utils.io.readRemaining
import kotlinx.io.IOException
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable
import java.security.MessageDigest

@Serializable private data class Event(val filmId: Long, val title: String, val result: String)
@Serializable private data class Report(val state: String, val events: List<Event>)

fun Route.packAdminRoutes(
    admin: PackAdmin,
    secret: String,
    path: String = "/admin/packs"
) {
    if (path == "/admin/packs") {

        packCoverAdminRoutes(
            admin = admin,
            secret = secret
        )

        delete("/admin/users/{id}/decisions") {
            call.runAdmin(secret, admin::clearDecisions)
        }
    }

    route("$path/{id}") {
        post("/sync") {
            call.runAdmin(secret, admin::sync)
        }

        post("/metadata") {
            call.runAdmin(secret, admin::backfill)
        }

        post("/publish") {
            call.runAdmin(secret, admin::publish)
        }
    }
}

private fun Route.packCoverAdminRoutes(
    admin: PackAdmin,
    secret: String
) {
    put("/admin/pack-covers/{file}") {

        val provided = call.request.headers["X-Admin-Key"].orEmpty()

        if (
            secret.isEmpty() ||
            !MessageDigest.isEqual(
                secret.toByteArray(),
                provided.toByteArray()
            )
        ) {
            call.respond(HttpStatusCode.Unauthorized)
            return@put
        }

        val file = call.parameters["file"]

        if (file.isNullOrBlank()) {
            call.respond(HttpStatusCode.BadRequest)
            return@put
        }

        val maxSize = 5 * 1024 * 1024L

        var bytes: ByteArray? = null
        var invalid = false

        try {
            val multipart = call.receiveMultipart(
                formFieldLimit = maxSize
            )

            multipart.forEachPart { part ->
                try {
                    if (part is PartData.FileItem && part.name == "cover") {
                        if (bytes != null) {
                            invalid = true
                        } else {
                            bytes = part.provider()
                                .readRemaining(maxSize + 1)
                                .readByteArray()
                        }
                    }
                } finally {
                    part.dispose()
                }
            }
        } catch (_: IOException) {
            call.respond(
                HttpStatusCode.BadRequest,
                "Invalid multipart data or file too large"
            )
            return@put
        }

        val image = bytes

        if (
            invalid ||
            image == null ||
            image.isEmpty() ||
            image.size.toLong() > maxSize
        ) {
            call.respond(
                HttpStatusCode.BadRequest,
                "Invalid cover"
            )
            return@put
        }

        if (!admin.saveCover(file, image)) {
            call.respond(
                HttpStatusCode.BadRequest,
                "Invalid image or filename"
            )
            return@put
        }

        call.respond(
            HttpStatusCode.OK,
            CoverUploadResponse(
                coverUrl = "/api/v1/pack-covers/$file"
            )
        )
    }

    delete("/admin/pack-covers/{file}") {
        val provided = call.request.headers["X-Admin-Key"].orEmpty()

        if (
            secret.isEmpty() ||
            !MessageDigest.isEqual(
                secret.toByteArray(),
                provided.toByteArray()
            )
        ) {
            call.respond(HttpStatusCode.Unauthorized)
            return@delete
        }

        val file = call.parameters["file"]

        if (
            file == null ||
            !file.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,154}\\.(png|jpg|jpeg|webp)"))
        ) {
            call.respond(HttpStatusCode.BadRequest)
            return@delete
        }

        val deleted = admin.deleteCover(file)

        call.respond(
            if (deleted) HttpStatusCode.NoContent
            else HttpStatusCode.NotFound
        )
    }
}

@Serializable
private data class CoverUploadResponse(
    val coverUrl: String
)

private suspend fun ApplicationCall.runAdmin(secret: String, action: suspend (Long) -> PackResult) {
    val provided = request.headers["X-Admin-Key"].orEmpty()
    if (secret.isEmpty() || !MessageDigest.isEqual(secret.toByteArray(), provided.toByteArray())) {
        respond(HttpStatusCode.Unauthorized, Report("UNAUTHORIZED", emptyList()))
        return
    }
    val report = action(positiveId())
    val status = when (report.state) {
        "DONE", "PUBLISHED" -> HttpStatusCode.OK
        "NOT_FOUND" -> HttpStatusCode.NotFound
        "BUSY", "INCOMPLETE", "EMPTY" -> HttpStatusCode.Conflict
        "QUOTA_PAUSED" -> HttpStatusCode.TooManyRequests
        else -> HttpStatusCode.ServiceUnavailable
    }
    respond(status, Report(report.state, report.events.map { Event(it.filmId, it.title, it.result) }))
}
