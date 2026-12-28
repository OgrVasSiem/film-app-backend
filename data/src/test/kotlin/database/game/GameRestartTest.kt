package database.game

import catalog.game.*
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import database.PostgresFilmStore
import database.migration.DatabaseMigrator
import kotlinx.coroutines.*
import org.junit.jupiter.api.Test
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.test.*

class GameRestartTest {
    private data class Snapshot(val id: UUID?, val state: String, val score: Long, val best: Long)

    private suspend fun exercise(
        next: suspend (UUID?, Boolean) -> Snapshot,
        read: suspend () -> Snapshot,
        answer: suspend (UUID, Boolean) -> Snapshot,
        publish: (Boolean) -> Unit,
        expire: (() -> Unit)? = null,
        timeline: Boolean = false
    ) = coroutineScope {
        var current = next(null, false)
        assertEquals(current, next(current.id, false))
        assertEquals("STALE_ROUND", assertFailsWith<GameError> { next(null, true) }.code)
        suspend fun restart() {
            val old = current
            val attempts = List(2) { async { runCatching { next(old.id, true) } } }.awaitAll()
            assertEquals("STALE_ROUND", (attempts.single { it.isFailure }.exceptionOrNull() as GameError).code)
            current = attempts.single { it.isSuccess }.getOrThrow()
            assertNotEquals(old.id, current.id)
            assertEquals(Snapshot(current.id, "PLAYING", 0, old.best), current)
            assertEquals("STALE_ROUND", assertFailsWith<GameError> { next(old.id, true) }.code)
            assertEquals("STALE_ROUND", assertFailsWith<GameError> { answer(old.id!!, true) }.code)
            assertEquals(current, read())
        }
        restart()
        current = answer(current.id!!, true)
        assertEquals("CORRECT", current.state)
        assertTrue(current.best > 0)
        current = next(current.id, false)
        assertTrue(current.score > 0)
        restart()
        current = answer(current.id!!, true)
        restart()
        current = answer(current.id!!, false)
        assertEquals("WRONG", current.state)
        restart()
        if (expire != null) {
            expire()
            current = read()
            assertTrue(current.state in listOf("TIMEOUT","FINISHED"))
            restart()
        }
        if (timeline) {
            for (correct in listOf(false,true)) {
                while (current.state == "PLAYING") {
                    current = answer(current.id!!, correct)
                    if (current.state in listOf("CORRECT","WRONG")) current = next(current.id, false)
                }
                assertEquals(if (correct) "EXHAUSTED" else "FINISHED", current.state)
                restart()
            }
        }
        publish(false)
        try {
            assertEquals("NOT_ENOUGH_MOVIES", assertFailsWith<GameError> { next(current.id,true) }.code)
            assertEquals(current, read())
        } finally {
            publish(true)
        }
    }

    @Test fun restartAllGames() = runBlocking<Unit> {
        PostgreSQLContainer(DockerImageName.parse("postgres:17")).use { pg ->
            pg.start()
            HikariDataSource(HikariConfig().apply {
                jdbcUrl = pg.jdbcUrl
                username = pg.username
                password = pg.password
            }).use { pool ->
                DatabaseMigrator(pool).migrate()
                val store = PostgresFilmStore(pool)
                val a = store.start().account.id
                fun sql(text: String) { pool.connection.use { it.createStatement().execute(text) } }
                fun number(query: String) = pool.connection.use { db ->
                    db.createStatement().executeQuery(query).use { check(it.next()); it.getInt(1) }
                }
                fun publish(value: Boolean) = sql("UPDATE film_packs SET is_published=$value WHERE id=81001")
                val bytes = ByteArrayOutputStream().also {
                    ImageIO.write(BufferedImage(240,360,BufferedImage.TYPE_INT_RGB),"jpg",it)
                }
                val hex = java.util.HexFormat.of().formatHex(bytes.toByteArray())
                sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('/api/pack-covers/q.jpg','image/jpeg','x');
                    INSERT INTO film_packs(id,title,description,is_published,premium,cover_file) OVERRIDING SYSTEM VALUE
                    VALUES(81001,'Game','demo',true,false,'q.jpg')""")
                for (i in 1..8) {
                    val path = "/api/posters/"+"%064x".format(i)+".jpg"
                    sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('$path','image/jpeg',decode('$hex','hex'));
                        INSERT INTO films(id,title,description,poster_url,release_year,director,actors,genres,rating_kp)
                        OVERRIDING SYSTEM VALUE VALUES(81000+$i,'Film $i','This is a long synopsis about Film $i',
                        '$path',2000+$i,'Director $i',ARRAY['Actor $i'],ARRAY['Comedy'],$i);
                        INSERT INTO pack_films(pack_id,film_id,position) VALUES(81001,81000+$i,$i)""")
                }
                suspend fun poster(action: PosterAction): Snapshot {
                    val s = store.posterGame(a,action)
                    if (action is PosterAction.Next && action.restart) {
                        assertEquals(1,s.stage)
                        assertEquals(15000L,s.remainingMs)
                        assertNull(s.selectedIndex)
                        assertNull(s.correctIndex)
                        assertEquals(0,s.solved + s.earned)
                        assertEquals(1,number("SELECT cardinality(seen) FROM poster_game"))
                    }
                    return Snapshot(s.roundId,s.state,s.score,s.bestScore)
                }
                exercise({ id,r -> poster(PosterAction.Next(id,r)) }, { poster(PosterAction.Read) },
                    { id,hit ->
                        val correct = number("SELECT correct FROM poster_game")
                        poster(PosterAction.Answer(id, if (hit) correct else (correct+1)%4))
                    }, ::publish, { sql("UPDATE poster_game SET started_ms=0") })
                for (game in Quiz.entries) {
                    val where = "FROM movie_quizzes WHERE game='$game'"
                    suspend fun quiz(action: QuizAction): Snapshot {
                        val s = store.quiz(a,game,action)
                        if (action is QuizAction.Next && action.restart) {
                            assertTrue(s.remainingMs in 28000..30000)
                            assertEquals(1,s.stage)
                            assertNull(s.selectedIndex)
                            assertNull(s.correctIndex)
                            assertEquals(0,s.earned)
                            assertEquals(1,number("SELECT cardinality(seen) $where"))
                        }
                        return Snapshot(s.roundId,s.state,s.score,s.bestScore)
                    }
                    exercise({ id,r -> quiz(QuizAction.Next(id,r)) }, { quiz(QuizAction.Read) },
                        { id,hit ->
                            val correct = number("SELECT correct $where")
                            quiz(QuizAction.Answer(id, if (hit) correct else (correct+1)%4))
                        }, ::publish, { sql("UPDATE movie_quizzes SET deadline_ms=0 WHERE game='$game'") })
                }
                suspend fun pair(action: RatingAction): Snapshot {
                    val old = store.higherLower(a,RatingAction.Read)
                    val s = store.higherLower(a,action)
                    if (action is RatingAction.Next && action.restart) {
                        assertNull(s.choice)
                        assertNull(s.correctChoice)
                        assertNull(s.second!!.rating)
                        assertEquals(4, setOf(old.first!!.title, old.second!!.title, s.first!!.title, s.second!!.title).size)
                        assertEquals(2,number("SELECT cardinality(seen) FROM higher_lower_game"))
                    }
                    return Snapshot(s.roundId,s.state,s.score,s.bestScore)
                }
                exercise({ id,r -> pair(RatingAction.Next(id,r)) }, { pair(RatingAction.Read) },
                    { id,hit ->
                        val higher = number("SELECT (right_tenths>left_tenths)::int FROM higher_lower_game")==1
                        pair(RatingAction.Answer(id,if (higher==hit) Direction.HIGHER else Direction.LOWER))
                    }, ::publish)
                suspend fun line(action: TimelineAction): Snapshot {
                    val s = store.timeline(a,action)
                    if (action is TimelineAction.Next && action.restart) {
                        assertEquals(2,s.timeline.size)
                        assertEquals(0,s.mistakes)
                        assertNull(s.movie!!.year)
                        assertNull(s.correctGap)
                        assertNull(s.selectedGap)
                    }
                    return Snapshot(s.roundId,s.state,s.score.toLong(),s.bestScore.toLong())
                }
                exercise({ id,r -> line(TimelineAction.Next(id,r)) }, { line(TimelineAction.Read) },
                    { id,hit ->
                        val s = store.timeline(a,TimelineAction.Read)
                        val year = 2000+s.movie!!.title.last().digitToInt()
                        val correct = s.timeline.count { it.year!! < year }
                        line(TimelineAction.Answer(id,if (hit) correct else (correct+1)%3))
                    }, ::publish, timeline=true)
                assertEquals(0,store.accountById(a)!!.totalDays)
            }
        }
    }
}
