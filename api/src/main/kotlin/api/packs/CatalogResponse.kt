package api.packs

import api.recommendations.DeckSummary
import catalog.packs.FilmPack
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.HexFormat

@Serializable
internal data class PackResponse(
    val id: Long,
    val title: String,
    val description: String,
    val premium: Boolean,
    val locked: Boolean,
    val coverUrl: String,
    val isCompleted: Boolean,
    val availableCount: Long
)

internal fun FilmPack.response(hasPremium: Boolean) =
    PackResponse(
        id = id,
        title = title,
        description = description,
        premium = this.premium,
        locked = premium && !hasPremium,
        coverUrl = "/api/v1/pack-covers/$coverFile",
        isCompleted = isCompleted,
        availableCount = if (premium && !hasPremium) {
            0
        } else {
            availableCount
        }
    )

@Serializable
private data class Catalog(
    val packs: List<PackResponse>,
    val recommendations: DeckSummary,
    val contentType: String,
    val sections: List<CatalogSection>
)

private fun digest(bytes: ByteArray): String =
    HexFormat.of().formatHex(
        MessageDigest.getInstance("SHA-256").digest(bytes)
    )

internal suspend fun ApplicationCall.respondCatalog(
    accountId: Long,
    packs: List<PackResponse>,
    recommendations: DeckSummary,
    type: String = "films",
    sections: List<CatalogSection> = emptyList(),
    version: String = ""
) {
    val catalog = Catalog(
        packs = packs,
        recommendations = recommendations,
        contentType = type,
        sections = sections
    )

    val manifest = buildString {
        appendLine("catalog-v3:$accountId:$type:$version")
        appendLine(Json.encodeToString(catalog))
    }

    val tag = "\"${digest(manifest.toByteArray())}\""

    response.headers.append("ETag", tag)
    response.headers.append("Cache-Control", "private, no-cache")
    response.headers.append("Vary", "Authorization")

    val matches = request.headers["If-None-Match"]
        .orEmpty()
        .split(',')
        .any {
            it.trim().removePrefix("W/") == tag ||
                    it.trim() == "*"
        }

    if (matches) {
        respond(HttpStatusCode.NotModified)
        return
    }

    respond(catalog)
}