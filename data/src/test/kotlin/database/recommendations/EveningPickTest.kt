package database.recommendations

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import database.auth.PostgresAuthStore
import database.migration.DatabaseMigrator
import kotlinx.coroutines.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.io.File
import kotlin.test.*

class EveningPickTest {
    private val moods = listOf("", "FUNNY", "COZY", "DARK", "SMART", "EPIC", "GRIPPING", "EMOTIONAL")
    private val poster = "/api/posters/" + "a".repeat(64) + ".jpg"

    private fun HikariDataSource.sql(query: String) = connection.use { db ->
        db.createStatement().use { it.execute(query) }
    }

    private fun database(test: suspend (List<HikariDataSource>) -> Unit) {
        PostgreSQLContainer(DockerImageName.parse("postgres:17")).use { pg ->
            pg.start()
            fun pool(schemaName: String) = HikariDataSource(HikariConfig().apply {
                jdbcUrl = pg.jdbcUrl
                username = pg.username
                password = pg.password
                connectionInitSql = "SET search_path TO $schemaName,public"
            })
            pool("public").use { films ->
                DatabaseMigrator(films).migrate()
                films.sql("""INSERT INTO media_assets(path,mime_type,data)
                    VALUES ('$poster','image/jpeg','x'),('/api/pack-covers/features.png','image/jpeg','x')""")
                pool("series").use { series ->
                    runBlocking { test(listOf(films, series)) }
                }
            }
        }
    }

    private fun HikariDataSource.publish() {
        sql("""INSERT INTO film_packs(title,description,premium,is_published,cover_file)
            VALUES ('basic','',false,true,'features.png'),('paid','',true,true,'features.png');
            INSERT INTO pack_films(pack_id,film_id,position)
            SELECT p.id,f.id,f.id FROM films f JOIN film_packs p ON p.premium=(f.title LIKE 'paid%')
            WHERE f.poster_url='$poster' AND p.title IN ('basic','paid')""")
    }

    private fun HikariDataSource.day(index: Int) {
        sql("CREATE OR REPLACE FUNCTION public.catalog_today() RETURNS date LANGUAGE sql STABLE AS 'SELECT make_date(2026,1,1)+$index'")
    }

    @Test
    fun concurrentPinsAndNextDay() = database { pools ->
        val viewer = PostgresAuthStore(pools.first()).start().account.id
        for ((index, pool) in pools.withIndex()) {
            pool.sql("""INSERT INTO films(title,description,poster_url,release_year,genres,poiskkino_id)
                SELECT '$index-'||n,'test','$poster',2021,
                ARRAY[(ARRAY['боевик','семейный','комедия','драма','ужасы','документальный','приключения','спорт'])[1+(n-1)%8]],
                1+(n-1)%80 FROM generate_series(1,160) n""")
            pool.publish()
        }
        val previous = mutableSetOf<String>()
        for (day in 0..1) {
            pools.first().day(day)
            for ((index, pool) in pools.withIndex()) {
                val store = PostgresRecommendations(pool)
                val results = coroutineScope {
                    (moods + moods.reversed()).map { async { store.dailyPick(viewer,it) } }.awaitAll()
                }
                assertEquals(results.take(8),results.takeLast(8).reversed())
                val keys = results.take(8).map {
                    val card = assertNotNull(it.film,"$day $index ${it.mood}")
                    assertTrue(card.fields.title.startsWith("$index-"))
                    "$index-" + (card.fields.title.substringAfter('-').toInt()-1)%80
                }
                assertEquals(8, keys.distinct().size)
                assertTrue(keys.none { it in previous })
                previous.addAll(keys)
                if (day == 1) {
                    val first = requireNotNull(results.first().film)
                    pool.sql("SELECT decide_and_complete_daily_pick($viewer, ${first.id+80}, 'WATCHED')")
                    assertTrue(store.dailyPick(viewer,"").completedToday)
                }
            }
        }
    }

    @Test
    fun scarceCatalogAndPremium() = database { pools ->
        val pool = pools.first()
        val auth = PostgresAuthStore(pool)
        val basic = auth.start().account.id
        val paid = auth.start().account.id
        pool.sql("""UPDATE accounts SET password_hash='test',premium=true WHERE id=$paid;
            INSERT INTO films(title,description,poster_url,release_year,genres)
            VALUES ('paid horror','test','$poster',2021,'{ужасы}'),('family','test','$poster',2020,'{семейный}')""")
        pool.publish()
        val store = PostgresRecommendations(pool)
        assertNull(store.dailyPick(basic,"DARK").film)
        assertEquals("family",store.dailyPick(basic,"COZY").film?.fields?.title)
        assertEquals("family",store.dailyPick(basic,"").film?.fields?.title)
        assertEquals("paid horror",store.dailyPick(paid,"DARK").film?.fields?.title)
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KINO_SIM_CATALOG", matches = ".+")
    fun catalogSimulation() = database { pools ->
        val json = File(System.getenv("KINO_SIM_CATALOG")).readText().removePrefix("\uFEFF")
        val auth = PostgresAuthStore(pools.first())
        val users = List(3) { auth.start().account.id }
        pools.first().sql("UPDATE accounts SET password_hash='test',premium=true WHERE id=${users.last()}")
        for ((index,pool) in pools.withIndex()) {
            val type = listOf("films","series")[index]
            pool.connection.use { db ->
                db.prepareStatement("""INSERT INTO films(title,description,poster_url,release_year,genres,poiskkino_id,director,actors,rating_kp,votes_kp)
                    SELECT (CASE WHEN premium THEN 'paid' ELSE 'free' END)||id,description,'$poster',release_year,genres,
                    poiskkino_id,director,actors,rating_kp,votes_kp FROM jsonb_to_recordset(?::jsonb)
                    x(content_type text,id bigint,description text,release_year int,genres text[],poiskkino_id bigint,
                      director text,actors text[],rating_kp numeric,votes_kp bigint,premium boolean)
                    WHERE content_type=? ORDER BY id""").use {
                    it.setString(1,json)
                    it.setString(2,type)
                    it.executeUpdate()
                }
            }
            pool.publish()
            for (user in users.drop(1)) {
                val divisor = if (user == users.last()) 4 else 2
                pool.sql("""INSERT INTO film_library(account_id,film_id,status,positive)
                    SELECT $user,id,(ARRAY['WILL_WATCH','WONT_WATCH','LATER','WATCHED'])[1+(id/$divisor)%4],(id/$divisor)%4=0
                    FROM films WHERE poster_url='$poster' AND id%$divisor=0 AND ($divisor=4 OR title LIKE 'free%');
                    INSERT INTO film_ratings(account_id,film_id,rating)
                    SELECT $user,film_id,CASE WHEN film_id%($divisor*8)=($divisor*3) THEN 10 ELSE 4 END
                    FROM film_library WHERE account_id=$user AND status='WATCHED'""")
            }
            val keys = pool.connection.use { db ->
                db.createStatement().executeQuery("SELECT id,coalesce(poiskkino_id,-id) FROM films").use {
                    buildMap { while(it.next()) put(it.getLong(1),it.getLong(2)) }
                }
            }
            val store = PostgresRecommendations(pool)
            for ((profile,user) in users.withIndex()) {
                val previous = mutableMapOf<Long,Int>()
                var filled = 0
                var repeats = 0
                var yesterday = 0
                var duplicates = 0
                var personalized = 0
                val first = mutableListOf<Long>()
                val cached = mutableListOf<Long>()
                for (day in 0..29) {
                    pool.day(day)
                    val today = mutableSetOf<Long>()
                    for (mood in moods) {
                        val start = System.nanoTime()
                        val result = store.dailyPick(user,mood)
                        (if (mood.isEmpty()) first else cached).add(System.nanoTime()-start)
                        val card = result.film ?: continue
                        if (profile < 2) assertFalse(card.fields.title.startsWith("paid"))
                        if (result.becauseFilm != null) personalized++
                        val key = keys.getValue(card.id)
                        if (!today.add(key)) duplicates++
                        if (previous[key] == day-1) yesterday++
                        if (day - (previous[key] ?: -100) <= 14) repeats++
                        filled++
                    }
                    today.forEach { previous[it] = day }
                }
                fun List<Long>.ms(p: Double) = sorted()[(size*p).toInt()] / 1000 / 1000.0
                println("SIM $type $profile filled=$filled distinct=${previous.size} repeats14=$repeats yesterday=$yesterday duplicates=$duplicates personalized=$personalized first=${first.ms(.5)}/${first.ms(.95)} cached=${cached.ms(.5)}/${cached.ms(.95)}")
                assertEquals(0,duplicates)
                assertEquals(240,filled)
                if (profile > 0) assertTrue(personalized > 0)
            }
        }
    }
}
