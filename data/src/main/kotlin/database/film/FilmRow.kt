package database.film

import catalog.film.*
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
    ).let { if (row.getString("content_type") == "series") Series(it) else Film(it) }

private fun textList(row: ResultSet, column: String): List<String> {
    val values = row.getArray(column)
    return try {
        (values.array as Array<*>).map { it as String }
    } finally {
        values.free()
    }
}
