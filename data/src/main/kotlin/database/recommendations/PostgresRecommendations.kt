package database.recommendations

import catalog.recommendations.*
import database.film.film
import database.jdbc.query
import javax.sql.DataSource

internal class PostgresRecommendations(private val source: DataSource) : RecommendationsStore {
    override suspend fun recommendations(accountId: Long, offset: Int, limit: Int, discovery: Boolean): Recommendations {
        val rows = source.query(
            """WITH pool AS MATERIALIZED (SELECT * FROM recommendation_pool(?)),
               stats AS (SELECT count(*) FILTER(WHERE score>0) n,
                 md5(coalesce(string_agg(film_id::text,',' ORDER BY score DESC,film_id)
                     FILTER(WHERE score>0),'')) version FROM pool),
               profile AS (SELECT count(*) votes,count(*) FILTER(WHERE cardinality(normalized_genres(f.genres))>0) usable
                 FROM film_library l JOIN films f ON f.id=l.film_id WHERE account_id=? AND positive),
               page AS (SELECT * FROM pool WHERE score>0 OR ? ORDER BY score DESC,film_id LIMIT ? OFFSET ?)
               SELECT CASE WHEN votes=0 THEN 'NEEDS_SELECTION' WHEN usable=0 THEN 'NEEDS_GENRES'
                 WHEN n=0 THEN 'EXHAUSTED' ELSE 'READY' END state,n,version,f.*
               FROM stats CROSS JOIN profile LEFT JOIN page ON true LEFT JOIN films f ON f.id=page.film_id
               ORDER BY page.score DESC,page.film_id""",
            accountId,accountId,discovery,limit,offset
        ) { r ->
            val summary = Recommendations(r.getString("state"), r.getLong("n"), r.getString("version"), emptyList())
            summary to r.getObject("id")?.let { film(r) }
        }
        return rows.first().first.copy(films = rows.mapNotNull { it.second })
    }
}
