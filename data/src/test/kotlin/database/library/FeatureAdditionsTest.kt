package database.library

import catalog.library.FilmStatus
import catalog.library.LibrarySort
import catalog.recommendations.PeriodKind
import catalog.recommendations.PeriodWindow
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import database.PostgresFilmStore
import database.auth.PostgresAuthStore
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FeatureAdditionsTest {
    private val postgres = PostgreSQLContainer(DockerImageName.parse("postgres:17"))
    private lateinit var pool: HikariDataSource
    private lateinit var store: PostgresFilmStore

    // (title, genres)
    private val catalogue = listOf(
        "Догони меня" to "{боевик,триллер}",
        "Улыбка весной" to "{комедия}",
        "Осень в сердце" to "{драма,мелодрама}",
        "Крепость на холме" to "{боевик,приключения}",
        "Соседи сверху" to "{комедия,семейный}",
    )
    private val filmIds = mutableListOf<Long>()
    private var packId: Long = 0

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
        seedPack()
    }

    @AfterAll
    fun tearDown() {
        if (::pool.isInitialized) pool.close()
        postgres.stop()
    }

    @Test
    fun laterStatusKeepsCardOutOfDecksAndShowsInLibrary() = runBlocking<Unit> {
        val account = PostgresAuthStore(pool).start().account
        assertTrue(store.setStatus(account, filmIds[0], FilmStatus.LATER))

        val overview = store.overview(account.id)
        assertEquals(1, overview.getValue(FilmStatus.LATER).totalCount)
        assertEquals(filmIds[0], overview.getValue(FilmStatus.LATER).films.single().id)
        assertEquals(0, overview.getValue(FilmStatus.WILL_WATCH).totalCount)

        // LATER считается решением (не NEEDS_SELECTION), но позитивным сигналом не является → EXHAUSTED.
        val rec = store.recommendations(account.id, 0, 0)
        assertEquals("EXHAUSTED", rec.state)

        assertTrue(store.setStatus(account, filmIds[1], FilmStatus.WILL_WATCH))
        val deck = store.recommendations(account.id, 0, 0)
        assertEquals("READY", deck.state)
        assertFalse(deck.films.any { it.id == filmIds[0] }, "отложенная карточка не выдаётся в колоде")
    }

    @Test
    fun ratingsAggregateAndViewerRating() = runBlocking<Unit> {
        val auth = PostgresAuthStore(pool)
        val first = auth.start().account
        val second = auth.start().account
        val film = filmIds[2]

        assertTrue(store.setRating(first.id, film, 4))
        assertTrue(store.setRating(second.id, film, 5))
        assertFalse(store.setRating(second.id, 987_654_321, 3), "оценка несуществующему фильму отклоняется")

        val card = requireNotNull(store.detail(first.id, film))
        assertEquals(4.5, card.fields.userRating?.value)
        assertEquals(2L, card.fields.userRating?.votes)
        assertEquals(4, card.fields.viewerRating)

        assertTrue(store.setRating(first.id, film, 2))
        assertEquals(3.5, requireNotNull(store.detail(second.id, film)).fields.userRating?.value)
        assertEquals(2, requireNotNull(store.detail(first.id, film)).fields.viewerRating)

        // viewerRating виден во всех списочных ответах (A2). Позитив — комедия, чтобы f5 попала в колоду.
        assertTrue(store.setRating(first.id, filmIds[1], 2))
        assertTrue(store.setRating(first.id, filmIds[4], 3))
        assertTrue(store.setStatus(first, filmIds[1], FilmStatus.WILL_WATCH))
        assertEquals(2, store.overview(first.id).getValue(FilmStatus.WILL_WATCH).films.single().fields.viewerRating)
        assertEquals(
            2,
            store.libraryPage(first.id, FilmStatus.WILL_WATCH, null, 10, null, LibrarySort.ADDED_DESC)
                .single().film.fields.viewerRating
        )
        val packPage = store.filmPage(packId, first.id, null, 10)
        assertEquals(3, packPage.first { it.film.id == filmIds[4] }.film.fields.viewerRating)
        assertNull(packPage.first { it.film.id == filmIds[0] }.film.fields.viewerRating)
        val deck = store.recommendations(first.id, 0, 10)
        assertEquals("READY", deck.state)
        assertEquals(3, deck.films.first { it.id == filmIds[4] }.fields.viewerRating)
        assertEquals(3, store.dailyPick(first.id, "FUNNY").film?.fields?.viewerRating)
        // Секционные страницы исполняются с новым join (DAY — snapshot, MONTH — manualPage).
        val day = store.periodPage(first.id, false, PeriodWindow.current(PeriodKind.DAY), 0, 10)
        assertEquals(3, day.items.first { it.card.id == filmIds[4] }.card.fields.viewerRating)
        store.periodPage(first.id, false, PeriodWindow.current(PeriodKind.MONTH), 0, 10)

        store.clearRating(first.id, film)
        val after = requireNotNull(store.detail(first.id, film))
        assertNull(after.fields.viewerRating)
        assertEquals(5.0, after.fields.userRating?.value)
        assertEquals(1L, after.fields.userRating?.votes)

        store.clearRating(second.id, film)
        assertNull(requireNotNull(store.detail(first.id, film)).fields.userRating)
    }

    @Test
    fun moodPickIsPinnedAndExplainsBecause() = runBlocking<Unit> {
        val account = PostgresAuthStore(pool).start().account
        // Позитивный сигнал по боевику → персонализация.
        assertTrue(store.setStatus(account, filmIds[0], FilmStatus.WILL_WATCH))

        val gripping = store.dailyPick(account.id, "GRIPPING")
        assertNotNull(gripping.film, "для настроения должен найтиться боевик")
        assertEquals(filmIds[3], gripping.film!!.id, "выбран второй боевик из пула")
        assertEquals("PERSONALIZED", gripping.source)
        assertEquals("GRIPPING", gripping.mood)
        assertEquals("Догони меня", gripping.becauseFilm)

        // Фиксация на сутки: повторный запрос возвращает ту же карточку.
        assertEquals(gripping.film!!.id, store.dailyPick(account.id, "GRIPPING").film?.id)

        val funny = store.dailyPick(account.id, "FUNNY")
        assertNotNull(funny.film)
        assertTrue(funny.film!!.id in listOf(filmIds[1], filmIds[4]))
        assertEquals("", store.dailyPick(account.id, "").mood)

        // Решение по карточке настроения отмечает её выполненной сегодня.
        assertTrue(store.setStatus(account, filmIds[3], FilmStatus.WATCHED))
        assertTrue(store.dailyPick(account.id, "GRIPPING").completedToday)
    }

    private fun seedPack() {
        pool.connection.use { db ->
            db.prepareStatement("INSERT INTO media_assets(path,mime_type,data) VALUES (?,'image/jpeg',?) ON CONFLICT DO NOTHING").use { q ->
                catalogue.indices.forEach { i ->
                    q.setString(1, posterPath(i)); q.setBytes(2, byteArrayOf(1)); q.addBatch()
                }
                q.setString(1, "/api/pack-covers/features.png"); q.setBytes(2, byteArrayOf(1)); q.addBatch()
                q.executeBatch()
            }
            db.prepareStatement(
                "INSERT INTO films(title,description,poster_url,release_year,genres) VALUES (?,'описание',?,2021,?::text[]) RETURNING id"
            ).use { q ->
                catalogue.forEachIndexed { index, (title, genres) ->
                    q.setString(1, title); q.setString(2, posterPath(index)); q.setString(3, genres)
                    q.executeQuery().use { rows -> rows.next(); filmIds += rows.getLong(1) }
                }
            }
            db.prepareStatement(
                "INSERT INTO film_packs(title,description,premium,is_published,cover_file) VALUES ('Фичи','',false,true,'features.png') RETURNING id"
            ).use { q ->
                q.executeQuery().use { rows ->
                    rows.next()
                    val pack = rows.getLong(1)
                    packId = pack
                    db.prepareStatement("INSERT INTO pack_films(pack_id,film_id,position) VALUES(?,?,?)").use { link ->
                        filmIds.forEachIndexed { index, film ->
                            link.setLong(1, pack); link.setLong(2, film); link.setInt(3, index + 1); link.addBatch()
                        }
                        link.executeBatch()
                    }
                }
            }
        }
    }

    private fun posterPath(i: Int) = "/api/posters/" + "%064x".format((i + 500).toBigInteger()) + ".jpg"
}
