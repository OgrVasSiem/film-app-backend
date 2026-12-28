package database.library

import catalog.auth.Account
import catalog.library.*
import database.film.film
import database.jdbc.query
import javax.sql.DataSource

internal class PostgresLibraryStore(private val source: DataSource, private val type: String) : LibraryStore {
    override suspend fun removeJointMatch(accountId: Long, filmId: Long, groupKey: String?) {
        source.query("SELECT public.remove_joint_match(?,?,?,nullif(?,''))", accountId, type, filmId, groupKey.orEmpty()) { Unit }
    }

    override suspend fun clearJointMatches(accountId: Long) {
        source.query(
            """WITH cleared AS (
                   DELETE FROM public.joint_match_history WHERE account_id=? AND content_type=?
               ), cleared_groups AS (
                   DELETE FROM public.joint_match_groups WHERE account_id=? AND content_type=?
               )
               SELECT 1""", accountId, type, accountId, type
        ) { it.getInt(1) }
    }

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

    override suspend fun matchGroups(accountId:Long) = source.query(
        """SELECT md5(jsonb_build_array(g.account_id,g.partners,g.local_name)::text) group_key,
           CASE WHEN local_name<>'' THEN 'LOCAL' WHEN cardinality(partners)=0 THEN 'UNKNOWN'
                WHEN cardinality(partners)=1 THEN 'PAIR' ELSE 'COMPANY' END kind,
           CASE WHEN local_name<>'' THEN ARRAY[local_name] ELSE ARRAY(
               SELECT coalesce(a.login,'Удалённый профиль') FROM unnest(g.partners) x(pid)
               LEFT JOIN public.accounts a ON a.id=x.pid ORDER BY pid) END names,
           array_agg(g.film_id ORDER BY g.matched_at DESC,g.film_id) ids
           FROM public.joint_match_groups g JOIN films f ON f.id=g.film_id AND f.content_type=g.content_type
           WHERE g.account_id=? GROUP BY g.account_id,g.partners,g.local_name
           ORDER BY max(g.matched_at) DESC,group_key""",accountId
    ) { r -> MatchGroup(r.getString("group_key"),(r.getArray("names").array as Array<*>).map { it.toString() },
            (r.getArray("ids").array as Array<*>).map { it as Long },r.getString("kind")) }

    override suspend fun jointMatches(accountId: Long) = source.query(
        """SELECT f.*,viewer_status(h.account_id,f.id,f.poiskkino_id) AS viewer_status,r.rating AS viewer_rating
           FROM public.joint_match_history h
           JOIN films f ON f.id=h.film_id AND f.content_type=h.content_type
           LEFT JOIN film_ratings r ON r.account_id=h.account_id AND r.film_id=h.film_id
           WHERE h.account_id=?
           ORDER BY h.matched_at DESC,h.film_id""", accountId, map=::film
    )

    override suspend fun overview(accountId: Long): Map<FilmStatus, LibrarySection> {
        val rows = source.query(
            """WITH counts AS (SELECT status,count(*) total FROM film_library WHERE account_id=? GROUP BY status)
               SELECT c.status,c.status AS viewer_status,c.total,f.*,r.rating AS viewer_rating FROM counts c CROSS JOIN LATERAL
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
            """SELECT f.*,l.status AS viewer_status,l.updated_at,r.rating AS viewer_rating FROM film_library l JOIN films f ON f.id=l.film_id
               LEFT JOIN film_ratings r ON r.film_id=f.id AND r.account_id=l.account_id
               WHERE l.account_id=? AND l.status=? $filter $after ORDER BY $field $direction,f.id LIMIT ?""",
            *args.toTypedArray()
        ) { LibraryEntry(film(it),it.getTimestamp("updated_at").toInstant()) }
    }
}
