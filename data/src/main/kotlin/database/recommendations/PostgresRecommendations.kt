package database.recommendations

import catalog.recommendations.*
import database.film.film
import database.jdbc.query
import javax.sql.DataSource

internal class PostgresRecommendations(private val source: DataSource) : RecommendationsStore {
    override suspend fun dailyPick(accountId: Long): DailyPick = source.query(
        """SELECT d.source,d.completed,coalesce(d.day,public.catalog_today()) AS pick_day,f.*
           FROM (VALUES (1)) seed(n)
           LEFT JOIN LATERAL daily_pick(?) d ON true
           LEFT JOIN films f ON f.id=d.film_id""", accountId
    ) { row ->
        val card = row.getObject("id")?.let { film(row) }
        val refresh = row.getDate("pick_day").toLocalDate().plusDays(1)
            .atStartOfDay(PeriodWindow.zone).toInstant().toString()
        DailyPick(card, row.getString("source") ?: "EXHAUSTED", row.getBoolean("completed"), refresh)
    }.single()

    override suspend fun recommendations(accountId: Long, offset: Int, limit: Int): Recommendations {
        val rows = source.query(
            """WITH pool AS MATERIALIZED (SELECT * FROM recommendation_pool(?)),
               stats AS (SELECT count(*) FILTER(WHERE score>0) n,
                 md5(coalesce(string_agg(film_id::text,',' ORDER BY score DESC,film_id)
                     FILTER(WHERE score>0),'')) version FROM pool),
               profile AS (SELECT count(*) votes FROM film_library WHERE account_id=?),
               page AS (SELECT * FROM pool WHERE score>0 ORDER BY score DESC,film_id LIMIT ? OFFSET ?)
               SELECT CASE WHEN votes=0 THEN 'NEEDS_SELECTION'
                 WHEN n=0 THEN 'EXHAUSTED' ELSE 'READY' END state,n,version,f.*
               FROM stats CROSS JOIN profile LEFT JOIN page ON true LEFT JOIN films f ON f.id=page.film_id
               ORDER BY page.score DESC,page.film_id""",
            accountId,accountId,limit,offset
        ) { r ->
            val summary = Recommendations(r.getString("state"), r.getLong("n"), r.getString("version"), emptyList())
            summary to r.getObject("id")?.let { film(r) }
        }
        return rows.first().first.copy(films = rows.mapNotNull { it.second })
    }
}
