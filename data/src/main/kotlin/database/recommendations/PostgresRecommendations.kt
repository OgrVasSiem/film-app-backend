package database.recommendations

import catalog.recommendations.*
import database.film.film
import database.jdbc.query
import javax.sql.DataSource

internal class PostgresRecommendations(private val source: DataSource) : RecommendationsStore {
    override suspend fun dailyPick(accountId: Long, mood: String): DailyPick = source.query(
        """SELECT d.source,d.completed,d.mood,d.day,coalesce(d.day,public.catalog_today()) AS pick_day,f.*,b.title AS because_title,r.rating AS viewer_rating
           FROM (VALUES (1)) seed(n)
           LEFT JOIN LATERAL daily_pick(?,?) d ON true
           LEFT JOIN films f ON f.id=d.film_id
           LEFT JOIN films b ON b.id=d.because_film_id
           LEFT JOIN film_ratings r ON r.film_id=d.film_id AND r.account_id=?""", accountId, mood, accountId
    ) { row ->
        val card = row.getObject("id")?.let { film(row) }
        val refresh = row.getDate("pick_day").toLocalDate().plusDays(1)
            .atStartOfDay(PeriodWindow.zone).toInstant().toString()
        DailyPick(card, row.getString("source") ?: "EXHAUSTED", row.getBoolean("completed"), refresh,
            row.getString("mood").orEmpty(), row.getString("because_title"))
    }.single()

    override suspend fun recommendations(accountId: Long, offset: Int, limit: Int): Recommendations {
        val rows = source.query(
            """WITH slot AS MATERIALIZED (SELECT * FROM public.personal_window(?)),
               pool AS (SELECT f.id AS film_id, m.pos FROM slot w
                   CROSS JOIN LATERAL unnest(w.members) WITH ORDINALITY m(id,pos)
                   JOIN films f ON f.id=m.id WHERE NOT film_is_decided(?,f)
                   AND EXISTS(SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id
                              WHERE pf.film_id=f.id AND (NOT p.premium OR w.paid))),
               stats AS (SELECT count(*) n, coalesce(string_agg(film_id::text,',' ORDER BY pos),'') ids FROM pool),
               profile AS (SELECT count(*) votes FROM film_library WHERE account_id=?),
               page AS (SELECT * FROM pool ORDER BY pos LIMIT ? OFFSET ?)
               SELECT CASE WHEN votes=0 THEN 'NEEDS_SELECTION' WHEN n=0 THEN 'EXHAUSTED' ELSE 'READY' END state,
                      n, md5(w.starts::text || w.paid::text || ids) version,
                      w.refresh_at, f.*, r.rating AS viewer_rating
               FROM slot w CROSS JOIN stats CROSS JOIN profile LEFT JOIN page ON true
               LEFT JOIN films f ON f.id=page.film_id
               LEFT JOIN film_ratings r ON r.film_id=page.film_id AND r.account_id=? ORDER BY page.pos""",
            accountId,accountId,accountId,limit,offset,accountId
        ) { r ->
            val summary = Recommendations(r.getString("state"), r.getLong("n"), r.getString("version"), emptyList(), r.getTimestamp("refresh_at")?.toInstant()?.toString())
            summary to r.getObject("id")?.let { film(r) }
        }
        return rows.first().first.copy(films = rows.mapNotNull { it.second })
    }
}
