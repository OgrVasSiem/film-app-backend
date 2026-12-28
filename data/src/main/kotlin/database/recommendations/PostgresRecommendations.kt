package database.recommendations

import catalog.recommendations.*
import database.film.film
import database.jdbc.read
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Timestamp
import javax.sql.DataSource
import kotlin.random.Random

internal class PostgresRecommendations(private val source: DataSource) : RecommendationsStore {
    override suspend fun dailyPick(accountId: Long, mood: String): DailyPick = source.eveningPick(accountId, mood)

    override suspend fun recommendations(accountId: Long, offset: Int, limit: Int, open: Boolean): Recommendations =
        withContext(Dispatchers.IO) {
            source.connection.use { db ->
                db.autoCommit = false
                try {
                    val openDeck = open && limit > 0
                    val window = db.personalDeckWindow(accountId, openDeck, Random.Default)
                    val rows = db.read(
                        """WITH slot AS MATERIALIZED (SELECT ?::timestamptz AS starts,?::bigint[] AS members,?::boolean AS paid,?::timestamptz AS refresh_at,?::boolean AS onboarding),
                           visible_slot AS (
                               SELECT w.*, (? OR NOT w.onboarding OR EXISTS (
                                   SELECT FROM films chosen WHERE chosen.id=ANY(w.members)
                                     AND film_is_decided(?,chosen)
                               )) AS show_cards FROM slot w
                           ),
                           pool AS (SELECT f.id AS film_id, m.pos FROM visible_slot w
                               CROSS JOIN LATERAL unnest(w.members) WITH ORDINALITY m(id,pos)
                               JOIN films f ON f.id=m.id WHERE w.show_cards AND NOT film_is_decided(?,f)
                               AND EXISTS(SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id
                                          WHERE pf.film_id=f.id AND (NOT p.premium OR w.paid))),
                           stats AS (SELECT count(*) n, coalesce(string_agg(film_id::text,',' ORDER BY pos),'') ids FROM pool),

                           page AS (SELECT * FROM pool ORDER BY pos LIMIT ? OFFSET ?)
                           SELECT CASE WHEN w.onboarding AND n=0 THEN 'NEEDS_SELECTION' WHEN n=0 THEN 'EXHAUSTED' ELSE 'READY' END state,
                                  n, md5(w.starts::text || w.paid::text || ids) version,
                                  w.refresh_at, w.onboarding, f.*, NULL::text AS viewer_status, r.rating AS viewer_rating
                           FROM slot w CROSS JOIN stats LEFT JOIN page ON true
                           LEFT JOIN films f ON f.id=page.film_id
                           LEFT JOIN film_ratings r ON r.film_id=page.film_id AND r.account_id=? ORDER BY page.pos""",
                        Timestamp.from(window.starts), window.members.toTypedArray(), window.paid,
                        null, window.onboarding,
                        openDeck, accountId, accountId, limit, offset, accountId
                    ) { r ->
                        val summary = Recommendations(
                            r.getString("state"), r.getLong("n"), r.getString("version"), emptyList(),
                            null, r.getBoolean("onboarding"), window.rewardAvailable
                        )
                        summary to r.getObject("id")?.let { film(r) }
                    }
                    db.commit()
                    rows.first().first.copy(films = rows.mapNotNull { it.second })
                } catch (error: Throwable) {
                    db.rollback()
                    throw error
                } finally {
                    db.autoCommit = true
                }
            }
        }

    override suspend fun deckReward(accountId: Long, eventId: java.util.UUID) = withContext(Dispatchers.IO) {
        source.connection.use { db ->
            db.autoCommit = false
            try {
                db.unlockDeckReward(accountId, eventId)
                db.commit()
            } catch (error: Throwable) {
                db.rollback()
                throw error
            } finally {
                db.autoCommit = true
            }
        }
    }
}
