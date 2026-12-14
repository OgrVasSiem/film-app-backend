package database.auth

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
class MaintenanceTest {
    private val postgres = PostgreSQLContainer(DockerImageName.parse("postgres:17"))
    private lateinit var pool: HikariDataSource

    @BeforeAll
    fun setUp() {
        postgres.start()
        pool = HikariDataSource(HikariConfig().apply {
            jdbcUrl = postgres.jdbcUrl
            username = postgres.username
            password = postgres.password
        })
        DatabaseMigrator(pool).migrate()
    }

    @AfterAll
    fun tearDown() {
        if (::pool.isInitialized) pool.close()
        postgres.stop()
    }

    @Test
    fun purgeRemovesOnlyStaleAnonymousAccounts() = runBlocking<Unit> {
        val store = PostgresAuthStore(pool)
        val staleGuest = store.start().account.id
        val freshGuest = store.start().account.id
        val protectedAccount = store.start().account.id
        val premiumAccount = store.start().account.id

        age(staleGuest, days = 30)
        age(freshGuest, days = 0)
        age(protectedAccount, days = 30)
        age(premiumAccount, days = 30)
        exec("UPDATE accounts SET password_hash='x' WHERE id IN (?,?)", protectedAccount, premiumAccount)
        exec(
            "INSERT INTO account_subscriptions(purchase_id,account_id,product_id,status,expiration_date,sandbox) VALUES ('maint-1',?,'month','ACTIVE',now()+interval '30 days',false)",
            premiumAccount
        )

        val removed = store.purgeInactiveAccounts(21)
        assertEquals(1, removed)
        assertNull(store.accountById(staleGuest))
        assertEquals(0, count("SELECT count(*) FROM sessions WHERE account_id=?", staleGuest))
        assertNotNull(store.accountById(freshGuest))
        assertNotNull(store.accountById(protectedAccount))
        assertNotNull(store.accountById(premiumAccount))
    }

    @Test
    fun accountForRefreshesLastSeen() = runBlocking {
        val store = PostgresAuthStore(pool)
        val session = store.start()
        exec("UPDATE accounts SET last_seen_at=now()-interval '2 hours' WHERE id=?", session.account.id)
        assertNotNull(store.accountFor(session.token))
        val fresh = queryLong("SELECT count(*) FROM accounts WHERE id=? AND last_seen_at > now()-interval '5 minutes'", session.account.id)
        assertEquals(1, fresh)
    }

    @Test
    fun lastSeenTouchIsThrottled() = runBlocking {
        val store = PostgresAuthStore(pool)
        val session = store.start()
        exec("UPDATE accounts SET last_seen_at=now()-interval '10 minutes' WHERE id=?", session.account.id)
        assertNotNull(store.accountFor(session.token))
        val untouched = queryLong("SELECT count(*) FROM accounts WHERE id=? AND last_seen_at < now()-interval '5 minutes'", session.account.id)
        assertEquals(1, untouched)
    }

    @Test
    fun sectionOrderRoundTrip() = runBlocking {
        val store = PostgresFilmStore(pool)
        assertTrue(store.sectionOrder("films").isEmpty())
        store.setSectionOrder("films", listOf("EDITORIAL", "FOR_YOU", "DAY"))
        assertEquals(mapOf("EDITORIAL" to 0, "FOR_YOU" to 1, "DAY" to 2), store.sectionOrder("films"))
        assertTrue(store.sectionOrder("series").isEmpty())
        store.setSectionOrder("films", listOf("FOR_YOU"))
        assertEquals(mapOf("FOR_YOU" to 0), store.sectionOrder("films"))
        store.setSectionOrder("films", emptyList())
        assertTrue(store.sectionOrder("films").isEmpty())
    }

    private fun age(accountId: Long, days: Int) {
        if (days == 0) return
        exec("UPDATE accounts SET last_seen_at=now()-make_interval(days => ?) WHERE id=?", days, accountId)
    }

    private fun exec(sql: String, vararg params: Any) {
        pool.connection.use { db ->
            db.prepareStatement(sql).use { q ->
                params.forEachIndexed { index, value ->
                    when (value) {
                        is Long -> q.setLong(index + 1, value)
                        is Int -> q.setInt(index + 1, value)
                        else -> q.setString(index + 1, value.toString())
                    }
                }
                q.executeUpdate()
            }
        }
    }

    private fun count(sql: String, accountId: Long): Long = queryLong(sql, accountId)

    private fun queryLong(sql: String, vararg params: Any): Long {
        pool.connection.use { db ->
            db.prepareStatement(sql).use { q ->
                params.forEachIndexed { index, value ->
                    when (value) {
                        is Long -> q.setLong(index + 1, value)
                        is Int -> q.setInt(index + 1, value)
                        else -> q.setString(index + 1, value.toString())
                    }
                }
                q.executeQuery().use { rows ->
                    rows.next()
                    return rows.getLong(1)
                }
            }
        }
    }
}
