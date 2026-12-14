package database.library

import catalog.auth.Account
import catalog.library.*
import database.film.film
import database.jdbc.query
import javax.sql.DataSource

internal class PostgresLibraryStore(private val source: DataSource) : LibraryStore {
    override suspend fun setStatus(account: Account, filmId: Long, status: FilmStatus) =
        source.query("SELECT decide_and_complete_daily_pick(?,?,?)",account.id,filmId,status.name) { it.getBoolean(1) }.single()

    override suspend fun clearStatus(accountId: Long, filmId: Long) {
        source.query("SELECT change_decision(?,?,NULL)",accountId,filmId) { it.getBoolean(1) }
    }

    override suspend fun setRating(accountId: Long, filmId: Long, rating: Int): Boolean =
        source.query(
            """INSERT INTO film_ratings(account_id,film_id,rating)
               SELECT ?,?,? WHERE EXISTS(SELECT 1 FROM films WHERE id=?)
               ON CONFLICT(account_id,film_id) DO UPDATE SET rating=excluded.rating,updated_at=now()
               RETURNING rating""", accountId, filmId, rating, filmId
        ) { it.getInt(1) }.isNotEmpty()

    override suspend fun clearRating(accountId: Long, filmId: Long) {
        source.query("DELETE FROM film_ratings WHERE account_id=? AND film_id=? RETURNING film_id",accountId,filmId) { it.getLong(1) }
    }

    override suspend fun overview(accountId: Long): Map<FilmStatus, LibrarySection> {
        val rows = source.query(
            """WITH counts AS (SELECT status,count(*) total FROM film_library WHERE account_id=? GROUP BY status)
               SELECT c.status,c.total,f.*,r.rating AS viewer_rating FROM counts c CROSS JOIN LATERAL
               (SELECT film_id,updated_at,account_id FROM film_library WHERE account_id=? AND status=c.status
                ORDER BY updated_at DESC,film_id LIMIT 5) l JOIN films f ON f.id=l.film_id
               LEFT JOIN film_ratings r ON r.film_id=f.id AND r.account_id=l.account_id
               ORDER BY c.status,l.updated_at DESC,f.id""",accountId,accountId
        ) { Triple(FilmStatus.valueOf(it.getString("status")),it.getLong("total"),film(it)) }
        return FilmStatus.entries.associateWith { status ->
            val section = rows.filter { it.first == status }
            LibrarySection(section.firstOrNull()?.second ?: 0, section.map { it.third })
        }
    }

    override suspend fun libraryPage(accountId: Long,status: FilmStatus, cursor: LibraryCursor?,fetch: Int,genre: String?,sort: LibrarySort): List<LibraryEntry> {
        val byYear = sort in setOf(LibrarySort.YEAR_ASC, LibrarySort.YEAR_DESC)
        val asc = sort in setOf(LibrarySort.ADDED_ASC, LibrarySort.YEAR_ASC)
        val missingYear = if (asc) 10000 else 0
        val field = if (byYear) "coalesce(f.release_year,$missingYear)" else "l.updated_at"
        val direction = if (asc) "ASC" else "DESC"
        val cmp = if (asc) ">" else "<"
        val after = if (cursor == null) "" else "AND ($field $cmp ? OR ($field = ? AND f.id > ?))"
        val filter = if (genre == null) "" else "AND EXISTS (SELECT 1 FROM unnest(f.genres) g WHERE lower(g)=lower(?))"
        val args = mutableListOf<Any>(accountId,status.name)
        if (genre != null) args.add(genre)
        if (cursor != null) {
            val instant: Any = if (byYear) cursor.year ?: missingYear else java.time.OffsetDateTime.ofInstant(cursor.time,java.time.ZoneOffset.UTC)
            args.addAll(listOf(instant,instant,cursor.id))
        }
        args.add(fetch)
        return source.query(
            """SELECT f.*,l.updated_at,r.rating AS viewer_rating FROM film_library l JOIN films f ON f.id=l.film_id
               LEFT JOIN film_ratings r ON r.film_id=f.id AND r.account_id=l.account_id
               WHERE l.account_id=? AND l.status=? $filter $after ORDER BY $field $direction,f.id LIMIT ?""",
            *args.toTypedArray()
        ) { LibraryEntry(film(it),it.getTimestamp("updated_at").toInstant()) }
    }
}
