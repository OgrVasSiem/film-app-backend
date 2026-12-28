package database.recommendations

import catalog.recommendations.DailyPick
import catalog.recommendations.PeriodWindow
import database.film.film
import database.jdbc.read
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.sql.Connection
import java.sql.ResultSet
import java.time.LocalDate
import javax.sql.DataSource

private fun ResultSet.card() = EveningCard(
    getLong("id"), getObject("poiskkino_id") as Long?, words("genres"),words("actors"), directorSet(),
    getObject("release_year") as Int?, getString("description").lowercase(),
    getDouble("rating_kp"),getLong("votes_kp"),getInt("age")
)

private fun Connection.generate(viewer: Long, day: LocalDate) {
    val pinned = read("""SELECT mood,coalesce(provider_id,-film_id) FROM daily_recommendations
        WHERE account_id=? AND day=?""",viewer,day) { it.getString(1) to it.getLong(2) }.toMap()
    val rules = read("SELECT * FROM public.evening_moods") { row ->
        val weights = Json.parseToJsonElement(row.getString("genre_weights")).jsonObject.mapValues { it.value.jsonPrimitive.double }
        MoodRule(row.getString("mood"),weights,row.words("keywords").toList())
    } + MoodRule("",emptyMap(),emptyList())
    val cards = read("""WITH history AS (
        SELECT coalesce(provider_id,-film_id) identity_key,max(day) last_day
        FROM daily_recommendations WHERE account_id=? AND day<? GROUP BY 1
    )
    SELECT DISTINCT ON (coalesce(f.poiskkino_id,-f.id)) f.id,f.poiskkino_id,f.genres,f.actors,f.director,
           f.description,f.release_year,f.rating_kp,f.votes_kp,coalesce(?::date-h.last_day,100000) age
    FROM films f LEFT JOIN history h ON h.identity_key=coalesce(f.poiskkino_id,-f.id)
    WHERE coalesce(f.poiskkino_id,-f.id) NOT IN (
        SELECT coalesce(chosen.poiskkino_id,-chosen.id) FROM film_library l
        JOIN films chosen ON chosen.id=l.film_id WHERE l.account_id=?
    ) AND EXISTS (
        SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id
        JOIN public.accounts a ON a.id=? WHERE pf.film_id=f.id AND (NOT p.premium OR a.premium))
    ORDER BY coalesce(f.poiskkino_id,-f.id),f.id""",viewer,day,day,viewer,viewer) { it.card() }
    val opinions = read("""SELECT f.id,f.poiskkino_id,f.genres,f.actors,f.director,f.release_year,
        '' description,0 rating_kp,0 votes_kp,0 age,
        CASE WHEN r.rating <> 6 THEN (r.rating-6)*0.625
             WHEN l.status='WONT_WATCH' THEN -1 WHEN l.status='LATER' THEN 0.35
             WHEN l.positive OR l.status='WILL_WATCH' THEN 1 ELSE 0 END signal
        FROM (SELECT film_id,status,positive FROM film_library WHERE account_id=?) l
        FULL JOIN (SELECT film_id,rating FROM film_ratings WHERE account_id=?) r USING(film_id)
        JOIN films f ON f.id=coalesce(l.film_id,r.film_id)""",viewer,viewer) {
        Opinion(it.card(),it.getDouble("signal"))
    }.filter { it.signal != 0.0 }.distinctBy { it.card.key }
    val recent = read("""SELECT DISTINCT f.id,f.poiskkino_id,f.genres,f.actors,f.director,f.release_year,
        '' description,0 rating_kp,0 votes_kp,0 age
        FROM daily_recommendations d JOIN films f ON f.id=d.film_id
        WHERE d.account_id=? AND d.day BETWEEN ?::date-7 AND ?::date-1""",viewer,day,day) { it.card() }
    val picks = eveningChoices(cards,rules.filterNot { it.mood in pinned },opinions,pinned.values.toSet(), recent = recent)
    prepareStatement("""INSERT INTO daily_recommendations(account_id,day,mood,film_id,provider_id,source,because_film_id)
        VALUES(?,?,?,?,?,?,?)""").use { q ->
        for ((mood,pick) in picks) {
            q.setLong(1,viewer)
            q.setObject(2,day)
            q.setString(3,mood)
            q.setLong(4,pick.card.id)
            q.setObject(5,pick.card.provider)
            q.setString(6,if (pick.because==null) "DISCOVERY" else "PERSONALIZED")
            q.setObject(7,pick.because)
            q.addBatch()
        }
        q.executeBatch()
    }
}

internal suspend fun DataSource.eveningPick(viewer: Long, mood: String): DailyPick = withContext(Dispatchers.IO) {
    connection.use { db ->
        db.autoCommit = false
        try {
            val (day,ready) = db.read("SELECT public.catalog_today(), EXISTS (SELECT 1 FROM public.evening_batches " +
                "WHERE account_id=? AND catalog=current_schema() AND day=public.catalog_today())",viewer) {
                it.getDate(1).toLocalDate() to it.getBoolean(2)
            }.single()
            if (!ready) {
                db.read("SELECT id FROM public.accounts WHERE id=? FOR UPDATE",viewer) { it.getLong(1) }.single()
                val claimed = db.read("""INSERT INTO public.evening_batches VALUES (?,current_schema(),?)
                    ON CONFLICT DO NOTHING RETURNING 1""",viewer,day) { true }
                if (claimed.isNotEmpty()) db.generate(viewer,day)
            }
            val refresh = day.plusDays(1).atStartOfDay(PeriodWindow.zone).toInstant().toString()
            val result = db.read("""SELECT d.source,d.completed,f.*,viewer_status(d.account_id,f.id,f.poiskkino_id) AS viewer_status,b.title because_title,r.rating viewer_rating
                FROM daily_recommendations d LEFT JOIN films f ON f.id=d.film_id
                LEFT JOIN films b ON b.id=d.because_film_id
                LEFT JOIN film_ratings r ON r.account_id=d.account_id AND r.film_id=d.film_id
                WHERE d.account_id=? AND d.day=? AND d.mood=? AND (f.id IS NULL OR EXISTS(
                   SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id
                   JOIN public.accounts a ON a.id=d.account_id
                   WHERE pf.film_id=f.id AND (NOT p.premium OR a.premium)))""",viewer,day,mood) { row ->
                DailyPick(row.getObject("id")?.let { film(row) },row.getString("source"),row.getBoolean("completed"),
                    refresh,mood,row.getString("because_title"))
            }.singleOrNull() ?: DailyPick(null,"EXHAUSTED",false,refresh,mood,null)
            db.commit()
            result
        } catch (error: Throwable) {
            db.rollback()
            throw error
        }
    }
}

