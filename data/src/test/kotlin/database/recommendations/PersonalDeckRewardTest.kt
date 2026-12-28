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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PersonalDeckRewardTest {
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
        seedPack(30)
    }

    @AfterAll
    fun tearDown() {
        if (::pool.isInitialized) pool.close()
        postgres.stop()
    }

    @Test
    fun freeDeckUnlocksViaReward() = runBlocking {
        val id = store.start().account.id
        val films = filmIds()
        decide(id, films[0], "WILL_WATCH")

        val first = store.recommendations(id, 0, 20)
        assertEquals("READY", first.state)
        assertEquals(20, first.available)
        assertNull(first.nextRefreshAt, "таймера ожидания больше нет")
        assertFalse(first.rewardAvailable)

        first.films.map { it.id }.forEach { decide(id, it, "WONT_WATCH") }
        val exhausted = store.recommendations(id, 0, 0)
        assertEquals("EXHAUSTED", exhausted.state)
        assertNull(exhausted.nextRefreshAt)
        assertTrue(exhausted.rewardAvailable, "free предлагается rewarded-реклама, пока есть кандидаты")

        // Без награды колода не пересобирается.
        assertEquals("EXHAUSTED", store.recommendations(id, 0, 20).state)

        store.deckReward(id, java.util.UUID.randomUUID())
        val unlocked = store.recommendations(id, 0, 20)
        assertEquals("READY", unlocked.state)
        assertEquals(9, unlocked.available)

        // Награда сгорела: следующая колода снова за рекламу (кандидатов уже нет).
        unlocked.films.map { it.id }.forEach { decide(id, it, "WONT_WATCH") }
        val done = store.recommendations(id, 0, 0)
        assertEquals("EXHAUSTED", done.state)
        assertFalse(done.rewardAvailable, "без кандидатов реклама не предлагается")
    }

    @Test
    fun premiumRefillsInstantlyUntilExhausted() = runBlocking {
        val id = store.start().account.id
        makePremium(id, "premium-direct")
        val films = filmIds()
        decide(id, films[0], "WILL_WATCH")

        val first = store.recommendations(id, 0, 25)
        assertEquals("READY", first.state)
        assertEquals(25, first.available)
        first.films.map { it.id }.forEach { decide(id, it, "WONT_WATCH") }

        val refilled = store.recommendations(id, 0, 0)
        assertEquals("READY", refilled.state, "premium пополняется сразу, без рекламы")
        assertEquals(4, refilled.available)
        assertFalse(refilled.rewardAvailable)

        store.recommendations(id, 0, 10).films.map { it.id }.forEach { decide(id, it, "WONT_WATCH") }
        val done = store.recommendations(id, 0, 0)
        assertEquals("EXHAUSTED", done.state)
        assertNull(done.nextRefreshAt)
        assertFalse(done.rewardAvailable)
        assertTrue(cooldownStamp(id) == null, "premium deck must not get refresh_at")
    }

    @Test
    fun undoReopensExhaustedDeck() = runBlocking {
        val id = store.start().account.id
        val films = filmIds()
        decide(id, films[0], "WILL_WATCH")
        val deck = store.recommendations(id, 0, 20)
        val members = deck.films.map { it.id }
        members.forEach { decide(id, it, "WONT_WATCH") }
        val exhausted = store.recommendations(id, 0, 0)
        assertEquals("EXHAUSTED", exhausted.state)
        assertTrue(exhausted.rewardAvailable)

        decide(id, members.first(), null)
        val reopened = store.recommendations(id, 0, 0)
        assertEquals("READY", reopened.state)
        assertEquals(1, reopened.available)
        assertFalse(reopened.rewardAvailable)
    }

    @Test
    fun starterIsLazyStableAndUnlocksViaReward() = runBlocking {
        val id = store.start().account.id
        val empty = store.recommendations(id, 0, 0)
        assertEquals("NEEDS_SELECTION", empty.state)
        assertTrue(empty.onboarding)
        assertEquals(0, empty.available)
        val first = store.recommendations(id, 0, 10, open = true)
        val ids = first.films.map { it.id }
        assertEquals(10, ids.distinct().size)
        assertTrue(first.onboarding)
        assertEquals("READY", first.state)
        assertEquals(ids, store.recommendations(id, 0, 10, open = true).films.map { it.id })
        decide(id, ids.first(), "WILL_WATCH")
        val progress = store.recommendations(id, 0, 0)
        assertEquals("READY", progress.state)
        assertEquals(9, progress.available)
        val resumed = store.recommendations(id, 0, 10, open = true)
        assertTrue(resumed.onboarding)
        assertEquals(ids.drop(1), resumed.films.map { it.id })
        ids.drop(1).forEach { decide(id, it, "WONT_WATCH") }
        val waiting = store.recommendations(id, 0, 10, open = true)
        assertEquals("EXHAUSTED", waiting.state)
        assertNull(waiting.nextRefreshAt, "после учебных свайпов таймер не включается")
        assertTrue(waiting.films.isEmpty())
        assertTrue(waiting.rewardAvailable)
        store.deckReward(id, java.util.UUID.randomUUID())
        val personal = store.recommendations(id, 0, 20)
        assertEquals("READY", personal.state)
        assertFalse(personal.onboarding)
        assertEquals(20, personal.films.size)
    }

    @Test
    fun premiumStarterAndAllNegativeVotes() = runBlocking {
        val id = store.start().account.id
        makePremium(id, "training-paid")
        val first = store.recommendations(id, 0, 25, open = true)
        assertEquals(10, first.films.size)
        first.films.forEach { decide(id, it.id, "WONT_WATCH") }
        val remaining = store.recommendations(id, 0, 10, open = true)
        assertEquals(10, remaining.films.size)
        assertFalse(remaining.onboarding)
        assertEquals(20, remaining.available)
        assertFalse(remaining.rewardAvailable)
        remaining.films.forEach { decide(id, it.id, "WONT_WATCH") }
        val third = store.recommendations(id, 0, 10, open = true)
        assertEquals(10, third.films.size)
        third.films.forEach { decide(id, it.id, "WONT_WATCH") }
        assertEquals("EXHAUSTED", store.recommendations(id, 0, 0).state)
    }

    @Test
    fun openingWithoutVotingDoesNotRevealPostersInCatalog() = runBlocking {
        val id = store.start().account.id
        val cards = store.recommendations(id, 0, 10, open = true).films.map { it.id }
        assertEquals(10, cards.size)
        fun assertEmpty(summary: catalog.recommendations.Recommendations) {
            assertEquals("NEEDS_SELECTION", summary.state)
            assertEquals(0, summary.available)
            assertTrue(summary.onboarding)
            assertNull(summary.nextRefreshAt)
        }
        assertEmpty(store.recommendations(id, 0, 0))
        decide(id, filmIds().first { it !in cards }, "WONT_WATCH")
        assertEmpty(store.recommendations(id, 0, 0))
        assertEquals(cards, store.recommendations(id, 0, 10, open = true).films.map { it.id })
        decide(id, cards.first(), "WONT_WATCH")
        assertEquals(9, store.recommendations(id, 0, 0).available)
        decide(id, cards.first(), null)
        assertEmpty(store.recommendations(id, 0, 0))
    }

    @Test
    fun rewardWithoutDeckIsNoop() = runBlocking {
        val id = store.start().account.id
        store.deckReward(id, java.util.UUID.randomUUID())
        assertEquals("NEEDS_SELECTION", store.recommendations(id, 0, 0).state)
    }

    @Test
    fun trainingEndsForEveryDecisionAndRewardCannotBeReplayed() = runBlocking {
        for (decision in listOf("WONT_WATCH", "WATCHED", "LATER", "WILL_WATCH")) {
            val id = store.start().account.id
            val first = store.recommendations(id, 0, 10, open = true)
            assertEquals(10, first.films.size)
            store.deckReward(id, java.util.UUID.randomUUID()) // too early
            first.films.forEach { decide(id, it.id, decision) }
            for (open in listOf(false, true)) {
                val closed = store.recommendations(id, 0, 10, open = open)
                assertEquals("EXHAUSTED", closed.state, decision)
                assertFalse(closed.onboarding)
                assertTrue(closed.rewardAvailable)
                assertTrue(closed.films.isEmpty())
            }
            val event = java.util.UUID.randomUUID()
            store.deckReward(id, event)
            val next = store.recommendations(id, 0, 20)
            assertFalse(next.onboarding)
            assertEquals(20, next.films.size)
            val unseen = next.films.first().id
            next.films.forEach { decide(id, it.id, "WATCHED") }
            assertFalse(store.recommendations(id, 0, 0).rewardAvailable)
            decide(id, first.films.first().id, null)
            store.deckReward(id, event)
            val locked = store.recommendations(id, 0, 20)
            assertTrue(locked.rewardAvailable)
            assertEquals("EXHAUSTED", locked.state)
            assertTrue(locked.films.none { it.id == unseen })
        }
    }

    @Test
    fun premiumAfterNegativeTrainingDoesNotRestartIt() = runBlocking {
        val id = store.start().account.id
        val first = store.recommendations(id, 0, 10, open = true)
        first.films.forEach { decide(id, it.id, "WATCHED") }
        makePremium(id, "training-switch")
        val next = store.recommendations(id, 0, 25)
        assertFalse(next.onboarding)
        assertFalse(next.rewardAvailable)
        assertEquals(20, next.available)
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
