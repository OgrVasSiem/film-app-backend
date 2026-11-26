package database.library

import catalog.auth.Account
import catalog.library.*
import database.film.film
import database.jdbc.query
import javax.sql.DataSource

internal class PostgresLibraryStore(private val source: DataSource) : LibraryStore {
    override suspend fun library(accountId: Long, status: FilmStatus) = source.query(
        """SELECT f.* FROM film_library l JOIN films f ON f.id=l.film_id
           WHERE account_id=? AND status=? ORDER BY updated_at DESC,f.id""",
        accountId,status.name,map=::film
    )

    override suspend fun setStatus(account: Account, filmId: Long, status: FilmStatus) =
        source.query("SELECT change_decision(?,?,?)",account.id,filmId,status.name) { it.getBoolean(1) }.single()

    override suspend fun clearStatus(accountId: Long, filmId: Long) {
        source.query("SELECT change_decision(?,?,NULL)",accountId,filmId) { it.getBoolean(1) }
    }

    override suspend fun overview(accountId: Long): Map<FilmStatus, LibrarySection> {
        val rows = source.query(
            """WITH counts AS (SELECT status,count(*) total FROM film_library WHERE account_id=? GROUP BY status)
               SELECT c.status,c.total,f.* FROM counts c CROSS JOIN LATERAL
               (SELECT film_id,updated_at FROM film_library WHERE account_id=? AND status=c.status
                ORDER BY updated_at DESC,film_id LIMIT 5) l JOIN films f ON f.id=l.film_id
               ORDER BY c.status,l.updated_at DESC,f.id""",accountId,accountId
        ) { Triple(FilmStatus.valueOf(it.getString("status")),it.getLong("total"),film(it)) }
        return FilmStatus.entries.associateWith { status ->
            val section = rows.filter { it.first == status }
            LibrarySection(section.firstOrNull()?.second ?: 0, section.map { it.third })
        }
    }

    override suspend fun libraryPage(accountId: Long,status: FilmStatus, cursor: LibraryCursor?,fetch: Int): List<LibraryEntry> {
        val after = if (cursor == null) "" else "AND (l.updated_at < ? OR (l.updated_at = ? AND f.id > ?))"
        val args = mutableListOf<Any>(accountId,status.name)
        if (cursor != null) {
            val instant = java.time.OffsetDateTime.ofInstant(cursor.time,java.time.ZoneOffset.UTC)
            args.addAll(listOf(instant,instant,cursor.id))
        }
        args.add(fetch)
        return source.query(
            """SELECT f.*,l.updated_at FROM film_library l JOIN films f ON f.id=l.film_id
               WHERE account_id=? AND status=? $after ORDER BY updated_at DESC,f.id LIMIT ?""",
            *args.toTypedArray()
        ) { LibraryEntry(film(it),it.getTimestamp("updated_at").toInstant()) }
    }
}
