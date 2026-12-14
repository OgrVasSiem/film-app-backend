package database.recommendations

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import database.PostgresFilmStore
import database.migration.DatabaseMigrator
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PersonalDeckCooldownTest {
    private val postgres = PostgreSQLContainer(DockerImageName.parse("postgres:17"))
    private lateinit var pool: HikariDataSource
    private lateinit var store: PostgresFilmStore

    @BeforeAll
    fun setUp() {
        postgres.start()
        pool = HikariDataSource(HikariConfig().apply {
            jdbcUrl = postgres.jdbcUrl
            username = postgres.username
            password = postgres.password
        })
        DatabaseMigrator(pool).migrate()
        store = PostgresFilmStore(pool)
        seedPack(12)
    }

    @AfterAll
    fun tearDown() {
        if (::pool.isInitialized) pool.close()
        postgres.stop()
    }

    @Test
    fun freeKeepsFiveMinuteWaitAndPremiumFlipsInstantly() = runBlocking {
        val session = store.start()
        val id = session.account.id
        val films = filmIds()
        decide(id, films[0], "WILL_WATCH")

        val first = store.recommendations(id, 0, 0)
        assertEquals("READY", first.state)
        assertEquals(10, first.available)
        assertNull(first.nextRefreshAt)

        // Decide every deck member; the 12th film stays outside the free deck of 10.
        films.drop(1).take(10).forEach { decide(id, it, "WONT_WATCH") }
        val waiting = store.recommendations(id, 0, 0)
        assertEquals("EXHAUSTED", waiting.state)
        assertEquals(0, waiting.available)
        assertNotNull(waiting.nextRefreshAt, "free account must keep the cooldown timer")

        makePremium(id, "deck-purchase")
        val flipped = store.recommendations(id, 0, 0)
        assertEquals("READY", flipped.state)
        assertEquals(1, flipped.available)
        assertNull(flipped.nextRefreshAt)

        decide(id, films[11], "WONT_WATCH")
        val exhausted = store.recommendations(id, 0, 0)
        assertEquals("EXHAUSTED", exhausted.state)
        assertNull(exhausted.nextRefreshAt, "premium exhaustion must not carry a refresh date")
    }

    @Test
    fun premiumNeverEntersCooldown() = runBlocking {
        val session = store.start()
        val id = session.account.id
        makePremium(id, "premium-direct")
        val films = filmIds()
        decide(id, films[0], "WILL_WATCH")

        val first = store.recommendations(id, 0, 0)
        assertEquals("READY", first.state)
        assertEquals(11, first.available)

        films.drop(1).forEach { decide(id, it, "WONT_WATCH") }
        val after = store.recommendations(id, 0, 0)
        assertEquals("EXHAUSTED", after.state)
        assertNull(after.nextRefreshAt)
        assertTrue(cooldownStamp(id) == null, "premium deck must not get refresh_at")
    }

    @Test
    fun undoReopensCoolingDeck() = runBlocking {
        val session = store.start()
        val id = session.account.id
        val films = filmIds()
        decide(id, films[0], "WILL_WATCH")
        store.recommendations(id, 0, 0)
        decide(id, films[1], "WONT_WATCH")
        decide(id, films[2], "WONT_WATCH")
        // Deck members are films[1..10]; decide the rest to exhaust it.
        films.drop(3).take(8).forEach { decide(id, it, "WONT_WATCH") }
        val waiting = store.recommendations(id, 0, 0)
        assertEquals("EXHAUSTED", waiting.state)
        assertNotNull(waiting.nextRefreshAt)

        decide(id, films[2], null)
        val reopened = store.recommendations(id, 0, 0)
        assertEquals("READY", reopened.state)
        assertEquals(1, reopened.available)
        assertNull(reopened.nextRefreshAt)
    }

    private fun seedPack(count: Int) {
        pool.connection.use { db ->
            db.prepareStatement("INSERT INTO media_assets(path,mime_type,data) VALUES (?,'image/jpeg',?) ON CONFLICT DO NOTHING").use { q ->
                for (i in 1..count) {
                    q.setString(1, posterPath(i)); q.setBytes(2, byteArrayOf(1)); q.addBatch()
                }
                q.setString(1, "/api/pack-covers/cover.png"); q.setBytes(2, byteArrayOf(1)); q.addBatch()
                q.executeBatch()
            }
            val ids = mutableListOf<Long>()
            db.prepareStatement(
                "INSERT INTO films(title,description,poster_url,release_year,genres) VALUES (?,'описание',?,2020,'{драма}') RETURNING id"
            ).use { q ->
                for (i in 1..count) {
                    q.setString(1, "Фильм $i"); q.setString(2, posterPath(i))
                    q.executeQuery().use { rows -> rows.next(); ids += rows.getLong(1) }
                }
            }
            db.prepareStatement(
                "INSERT INTO film_packs(title,description,premium,is_published,cover_file) VALUES ('Тест','',false,true,'cover.png') RETURNING id"
            ).use { q ->
                q.executeQuery().use { rows ->
                    rows.next()
                    val pack = rows.getLong(1)
                    db.prepareStatement("INSERT INTO pack_films(pack_id,film_id,position) VALUES(?,?,?)").use { link ->
                        ids.forEachIndexed { index, film ->
                            link.setLong(1, pack); link.setLong(2, film); link.setInt(3, index + 1); link.addBatch()
                        }
                        link.executeBatch()
                    }
                }
            }
        }
    }

    private fun posterPath(i: Int) = "/api/posters/" + "%064x".format(i.toBigInteger()) + ".jpg"

    private fun filmIds(): List<Long> = pool.connection.use { db ->
        db.createStatement().useQuery(
            """SELECT f.id FROM films f JOIN pack_films pf ON pf.film_id=f.id
               JOIN film_packs p ON p.id=pf.pack_id WHERE p.title='Тест' ORDER BY f.id"""
        )
    }

    private fun decide(viewer: Long, film: Long, status: String?) {
        pool.connection.use { db ->
            db.prepareStatement("SELECT change_decision(?,?,?)").use { q ->
                q.setLong(1, viewer); q.setLong(2, film)
                if (status == null) q.setNull(3, java.sql.Types.VARCHAR) else q.setString(3, status)
                q.executeQuery().use { rows -> rows.next() }
            }
        }
    }

    private fun makePremium(id: Long, purchaseId: String) {
        pool.connection.use { db ->
            db.prepareStatement("UPDATE accounts SET password_hash='test' WHERE id=?").use { q ->
                q.setLong(1, id); q.executeUpdate()
            }
            db.prepareStatement(
                "INSERT INTO account_subscriptions(purchase_id,account_id,product_id,status,expiration_date,sandbox) VALUES (?,?, 'month','ACTIVE',now()+interval '30 days',false)"
            ).use { q ->
                q.setString(1, purchaseId); q.setLong(2, id); q.executeUpdate()
            }
        }
    }

    private fun cooldownStamp(id: Long): java.sql.Timestamp? = pool.connection.use { db ->
        db.prepareStatement("SELECT refresh_at FROM personal_decks WHERE account_id=? AND premium").use { q ->
            q.setLong(1, id)
            q.executeQuery().use { rows -> if (rows.next()) rows.getTimestamp(1) else null }
        }
    }
}

private fun java.sql.Statement.useQuery(sql: String): List<Long> = executeQuery(sql).use { rows ->
    buildList { while (rows.next()) add(rows.getLong(1)) }
}
