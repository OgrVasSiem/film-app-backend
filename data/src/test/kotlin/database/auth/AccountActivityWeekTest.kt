package database.auth

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import database.migration.DatabaseMigrator
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import javax.sql.DataSource
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AccountActivityWeekTest {
    private val postgres = PostgreSQLContainer(DockerImageName.parse("postgres:17"))
    private lateinit var pool: HikariDataSource

    @BeforeAll
    fun setUp() {
        postgres.start()
        pool = zonePool(null)
        DatabaseMigrator(pool).migrate()
    }

    @AfterAll
    fun tearDown() {
        if (::pool.isInitialized) pool.close()
        postgres.stop()
    }

    @Test
    fun weekRunsMondayToSunday() {
        val viewer = newAccount("week_boundary")
        activity(viewer,
            LocalDate.of(2026, 12, 4),
            LocalDate.of(2026, 12, 5),
            LocalDate.of(2026, 12, 6),
            LocalDate.of(2026, 12, 7),
            LocalDate.of(2026, 12, 13),
            LocalDate.of(2026, 12, 14))

        // Sunday still belongs to the week that started on Monday Nov 30.
        assertContentEquals(listOf("2026-12-04", "2026-12-05", "2026-12-06"),
            activeWeek(pool, viewer, LocalDate.of(2026, 12, 6)))
        // Monday opens a new week.
        assertContentEquals(listOf("2026-12-07", "2026-12-13"),
            activeWeek(pool, viewer, LocalDate.of(2026, 12, 7)))
        // Any day inside the week gives the same window.
        assertContentEquals(listOf("2026-12-07", "2026-12-13"),
            activeWeek(pool, viewer, LocalDate.of(2026, 12, 9)))
    }

    @Test
    fun emptyWeekGivesEmptyList() {
        val viewer = newAccount("week_empty")
        assertContentEquals(emptyList(), activeWeek(pool, viewer, LocalDate.of(2026, 12, 9)))
        activity(viewer, LocalDate.of(2026, 12, 6))
        assertContentEquals(emptyList(), activeWeek(pool, viewer, LocalDate.of(2026, 12, 9)))
    }

    @Test
    fun weekFollowsCatalogZone() {
        val viewer = newAccount("week_zone")
        // Kiritimati (UTC+14) and Midway (UTC-11) are 25 hours apart, so their catalog days always differ.
        zonePool("Pacific/Kiritimati").use { east ->
            zonePool("Pacific/Midway").use { west ->
                val todayEast = catalogToday(east)
                val todayWest = catalogToday(west)
                assertNotEquals(todayEast, todayWest)

                val days = (-9..1).map { todayEast.plusDays(it.toLong()) }
                days.forEach { activity(viewer, it) }

                listOf(east to todayEast, west to todayWest).forEach { (source, today) ->
                    val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    val expected = days.filter { !it.isBefore(monday) && it.isBefore(monday.plusDays(7)) }.map { it.toString() }
                    assertContentEquals(expected, activeWeek(source, viewer))
                }
            }
        }
    }

    @Test
    fun accountQueriesCarryActiveDays() = runBlocking {
        zonePool("Pacific/Kiritimati").use { source ->
            val store = PostgresAuthStore(source)
            val session = store.start()
            assertContentEquals(emptyList(), session.account.activeDays)
            assertEquals(0, session.account.totalDays)

            val today = catalogToday(source)
            activity(source, session.account.id, today, today.minusDays(9), today.minusDays(4))
            val expectedWeek = if (today.dayOfWeek.value >= 5)
                listOf(today.minusDays(4).toString(), today.toString()) else listOf(today.toString())
            val carried = store.accountFor(session.token)
            assertEquals(expectedWeek, carried?.activeDays)
            assertEquals(3, carried?.totalDays, "суммарный счётчик учитывает и дни вне текущей серии")

            store.rename(session.account.id, "week_zone_rex")
            store.protect(session.account.id, "Passw0rd123")
            val signedIn = store.signIn("week_zone_rex", "Passw0rd123")
            assertEquals(expectedWeek, signedIn?.activeDays)
            assertEquals(3, signedIn?.totalDays)
        }
    }

    private fun zonePool(zone: String?): HikariDataSource = HikariDataSource(HikariConfig().apply {
        jdbcUrl = postgres.jdbcUrl
        username = postgres.username
        password = postgres.password
        if (zone != null) addDataSourceProperty("options", "-c film.catalog_zone=$zone")
    })

    private fun newAccount(login: String): Long {
        pool.connection.use { connection ->
            connection.prepareStatement("INSERT INTO accounts(login) VALUES (?) RETURNING id").use { statement ->
                statement.setString(1, login)
                statement.executeQuery().use { rows ->
                    rows.next()
                    return rows.getLong(1)
                }
            }
        }
    }

    private fun activity(viewer: Long, vararg days: LocalDate) = activity(pool, viewer, *days)

    private fun activity(source: DataSource, viewer: Long, vararg days: LocalDate) {
        source.connection.use { connection ->
            connection.prepareStatement("INSERT INTO account_activity_days VALUES (?, ?) ON CONFLICT DO NOTHING").use { statement ->
                days.forEach { day ->
                    statement.setLong(1, viewer)
                    statement.setObject(2, day)
                    statement.executeUpdate()
                }
            }
        }
    }

    private fun catalogToday(source: DataSource): LocalDate {
        source.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT public.catalog_today()").use { rows ->
                    rows.next()
                    return rows.getObject(1, LocalDate::class.java)
                }
            }
        }
    }

    private fun activeWeek(source: DataSource, viewer: Long, reference: LocalDate? = null): List<String> {
        val sql = if (reference == null) "SELECT account_active_week(?)" else "SELECT account_active_week(?, ?)"
        source.connection.use { connection ->
            connection.prepareStatement(sql).use { statement ->
                statement.setLong(1, viewer)
                if (reference != null) statement.setObject(2, reference)
                statement.executeQuery().use { rows ->
                    rows.next()
                    @Suppress("UNCHECKED_CAST")
                    return (rows.getArray(1).array as Array<String>).toList()
                }
            }
        }
    }
}
