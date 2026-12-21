package database.film

import catalog.film.*
import kotlinx.serialization.json.*
import java.sql.ResultSet

internal fun film(row: ResultSet) =
    CardFields(
        id = row.getLong("id"),
        title = row.getString("title"),
        description = row.getString("description"),
        posterUrl = row.getString("poster_url"),
        year = row.getObject("release_year", Int::class.javaObjectType),
        director = row.getString("director"),
        actors = textList(row, "actors").take(5),
        durationMinutes = row.getObject("duration_minutes", Int::class.javaObjectType),
        rating = row.getObject("rating_kp", Double::class.javaObjectType)?.let { catalog.film.Rating(it, row.getObject("votes_kp", Long::class.javaObjectType)) },
        premiereDate = row.getDate("premiere_world")?.toString(),
        genres = textList(row, "genres"),
        countries = textList(row, "countries"),
        ageRating = row.getString("age_rating"),
        watchOnline = watchList(row.getString("watch_online")),
        userRating = row.getObject("user_rating_avg", Double::class.javaObjectType)
            ?.let { CommunityRating(it, row.getLong("user_rating_count")) },
        viewerRating = viewerRating(row),
        personPhotos = row.getString("person_photos")?.let { raw ->
            Json.parseToJsonElement(raw).jsonObject.mapValues { it.value.jsonPrimitive.content }
        }.orEmpty(),
    ).let { if (row.getString("content_type") == "series") Series(it) else Film(it) }

// Колонка есть только в detail-запросе; в списках карточек оценка зрителя не выдаётся.
private fun viewerRating(row: ResultSet): Int? = try {
    row.findColumn("viewer_rating")
    row.getObject("viewer_rating", Int::class.javaObjectType)
} catch (error: java.sql.SQLException) {
    null
}

private fun textList(row: ResultSet, column: String): List<String> {
    val values = row.getArray(column)
    return try {
        (values.array as Array<*>).map { it as String }
    } finally {
        values.free()
    }
}

private fun watchList(raw: String?): List<WatchOnline> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        Json.parseToJsonElement(raw).jsonArray.mapNotNull { element ->
            val item = element.jsonObject
            val name = item.field("name") ?: return@mapNotNull null
            WatchOnline(name, item.field("url"), item.field("logo"))
        }
    }.getOrDefault(emptyList())
}

private fun JsonObject.field(name: String) = this[name]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
