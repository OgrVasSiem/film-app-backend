package database.importer

import kotlinx.serialization.json.*
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.time.Duration
import java.util.Locale

internal data class Details(
    val id: Long, val poster: String?, val description: String?, val minutes: Int?,
    val director: String?, val actors: List<String>, val genres: List<String>,
    val rating: Double?, val votes: Long?, val premiere: java.time.LocalDate?, val status: String?, val providerTitle: String?, val releaseYear: Int?,
    val countries: List<String> = emptyList(), val ageRating: String? = null,
    val watchOnline: List<catalog.film.WatchOnline> = emptyList(),
    val personPhotos: Map<String,String> = emptyMap()
)

private fun JsonObject.field(name: String) = this[name]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
private fun JsonObject.objects(name: String) =
    (this[name] as? JsonArray).orEmpty().map { it.jsonObject }
private fun normalize(value: String) = value.trim().lowercase(Locale.ROOT).replace('ё','е')
    .replace(Regex("\\s+"), " ")

internal class PoiskKino(private val key: String, private val series: Boolean, region: String? = null) {
    private val apiHost = when (region) {
        "EU" -> "eu-api.poiskkino.dev"
        else -> "api.poiskkino.dev"
    }
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build()

    internal fun accepts(item: JsonObject): Boolean {
        val isSeries = when (item.field("type")) {
            "movie", "cartoon" -> false
            "tv-series", "animated-series" -> true
            "anime" -> item.field("isSeries")?.toBooleanStrictOrNull() ?: return false
            else -> return false
        }
        return isSeries == series
    }

    private fun get(db: Connection, path: String): JsonObject {
        if (key.isBlank()) throw ImportStopped("KEY_MISSING")
        val request = HttpRequest.newBuilder(URI.create("https://$apiHost/v1.5/$path"))
            .header("X-API-KEY", key).timeout(Duration.ofSeconds(20)).GET().build()
        db.recordRequest()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        when (val code = response.statusCode()) {
            200 -> return Json.parseToJsonElement(response.body()).jsonObject
            403, 429 -> throw ImportStopped("PROVIDER_PAUSED_$code")
            else -> throw ImportStopped("PROVIDER_HTTP_$code")
        }
    }

    fun matches(db: Connection, title: String, year: Int): Set<Long> {
        val query = URLEncoder.encode(title, StandardCharsets.UTF_8)
        val ids = mutableSetOf<Long>()
        var page = 1
        var seen = 0
        do {
            val data = get(db, "movie/search?query=$query&limit=250&page=$page")
            val docs = data.getValue("docs").jsonArray
            val total = data.getValue("total").jsonPrimitive.int
            val pages = data.getValue("pages").jsonPrimitive.int
            check(total >= 0 && pages >= 0 && data.getValue("page").jsonPrimitive.int == page)
            for (item in docs) {
                val film = item.jsonObject
                val names = listOfNotNull(film.field("name"), film.field("alternativeName"), film.field("enName")) +
                    film.objects("names").mapNotNull { it.field("name") }
                if (accepts(film) && film.field("year")?.toIntOrNull() == year && names.any { normalize(it) == normalize(title) }) {
                    ids += film.getValue("id").jsonPrimitive.long
                }
            }
            seen += docs.size
            if (ids.size > 1) break
            if (page >= pages) {
                check(seen >= total) { "Incomplete search" }
                break
            }
            check(docs.isNotEmpty())
            page++
        } while (true)
        return ids
    }

    fun details(db: Connection, id: Long): Details {
        return parseDetails(id,get(db,"movie/$id"))
    }

    internal fun parseDetails(id: Long,film: JsonObject): Details {
        check(film.getValue("id").jsonPrimitive.long == id)
        if (!accepts(film)) throw ImportStopped("TYPE_MISMATCH")
        val persons = film.objects("persons")
        fun names(role: String) = persons.filter { it.field("enProfession") == role }
            .mapNotNull { it.field("name") ?: it.field("enName") }.distinct()
        return Details(id, (film["poster"] as? JsonObject)?.field("url"),
            film.field("shortDescription") ?: film.field("description"),
            film.field(if (series) "seriesLength" else "movieLength")?.toIntOrNull()?.takeIf { it > 0 },
            names("director").joinToString(", ").ifBlank { null }, names("actor").take(5),
            film.objects("genres").mapNotNull { it.field("name") }.distinct(),
            (film["rating"] as? JsonObject)?.field("kp")?.toDoubleOrNull()?.takeIf { it > 0 && it <= 10 },
            (film["votes"] as? JsonObject)?.field("kp")?.toLongOrNull(),
            (film["premiere"] as? JsonObject)?.field("world")?.let { runCatching { java.time.LocalDate.parse(it.substringBefore('T')) }.getOrNull() }, film.field("status"),
            film.field("name") ?: film.field("alternativeName"), film.field("year")?.toIntOrNull(),
            film.objects("countries").mapNotNull { it.field("name") }.distinct(),
            film.field("ageRating") ?: (film["ratingAgeLimits"] as? JsonObject)?.field("value")
                ?.let { if (it.endsWith("+")) it else "$it+" },
            ((film["watchability"] as? JsonObject)?.get("online") as? JsonArray).orEmpty()
                .map { it.jsonObject }
                .mapNotNull { o -> o.field("name")?.let { catalog.film.WatchOnline(it, o.field("url"), o.field("logo")) } },
            persons.filter { person ->
                val name = person.field("name") ?: person.field("enName")
                person.field("enProfession") == "director" || (person.field("enProfession") == "actor" && name in names("actor").take(5))
            }.mapNotNull { p ->
                val name = p.field("name") ?: p.field("enName") ?: return@mapNotNull null
                p.field("photo")?.takeIf { it.startsWith("https://") }?.let { name to it }
            }.toMap())
    }
}
