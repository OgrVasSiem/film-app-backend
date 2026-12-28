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
import javax.sql.DataSource
import kotlin.test.*

class GameLivesTest {
    private fun quizFilms(pool: DataSource) {
        fun sql(q: String) = pool.connection.use { it.createStatement().execute(q) }
        sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('/api/pack-covers/q.jpg','image/jpeg','x');
            INSERT INTO film_packs(id,title,description,is_published,premium,cover_file) OVERRIDING SYSTEM VALUE
            VALUES(81001,'Game','demo',true,false,'q.jpg')""")
        for (i in 1..8) {
            val path = "/api/posters/"+"%064x".format(i)+".jpg"
            sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('$path','image/jpeg','x');
                INSERT INTO films(id,title,description,poster_url,release_year,director,actors,genres)
                OVERRIDING SYSTEM VALUE VALUES(81000+$i,'Film $i','This is a long synopsis about Film $i',
                '$path',2000+$i,'Director $i',ARRAY['Actor $i'],ARRAY['Comedy']);
                INSERT INTO pack_films(pack_id,film_id,position) VALUES(81001,81000+$i,$i)""")
        }
    }

    private fun posterFilms(pool: DataSource) {
        fun sql(q: String) = pool.connection.use { it.createStatement().execute(q) }
        val poster = BufferedImage(240,360,BufferedImage.TYPE_INT_RGB)
        for (x in 0..239) for (y in 0..359) poster.setRGB(x,y,if ((x/12+y/12)%2==0) 0xffffff else 0)
        val hex = java.util.HexFormat.of().formatHex(ByteArrayOutputStream().also { ImageIO.write(poster,"jpg",it) }.toByteArray())
        sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('/api/pack-covers/game.jpg','image/jpeg','x');
            INSERT INTO film_packs(id,title,description,is_published,premium,cover_file) OVERRIDING SYSTEM VALUE
            VALUES(80001,'Game','demo',true,false,'game.jpg')""")
        for (i in 1..5) {
            val path = "/api/posters/"+"%064x".format(i)+".jpg"
            sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('$path','image/jpeg',decode('$hex','hex'));
                INSERT INTO films(id,title,description,poster_url,release_year) OVERRIDING SYSTEM VALUE
                VALUES(80000+$i,'Film $i','demo','$path',2020);
                INSERT INTO pack_films VALUES(80001,80000+$i,$i)""")
        }
    }

    private fun <T> withStore(block: suspend (PostgresFilmStore, DataSource, Long) -> T) = runBlocking {
        PostgreSQLContainer(DockerImageName.parse("postgres:17")).use { pg ->
            pg.start()
            HikariDataSource(HikariConfig().apply {
                jdbcUrl = pg.jdbcUrl; username = pg.username; password = pg.password
            }).use { pool ->
                DatabaseMigrator(pool).migrate()
                val store = PostgresFilmStore(pool)
                block(store, pool, store.start().account.id)
            }
        }
    }

    @Test fun hintsLivesReviveAndShrinkingTime() = withStore { store, pool, a ->
        quizFilms(pool)
        fun correct() = pool.connection.use { db ->
            db.createStatement().executeQuery("SELECT correct FROM movie_quizzes WHERE game='HINTS'").use { it.next(); it.getInt(1) }
        }
        suspend fun hints(action: QuizAction) = store.quiz(a, Quiz.HINTS, action)
        var round = hints(QuizAction.Next(null))
        assertEquals(3, round.lives)
        assertEquals(30000L, round.roundMs)
        repeat(5) {
            round = hints(QuizAction.Answer(round.roundId!!, correct()))
            assertEquals("CORRECT", round.state)
            round = hints(QuizAction.Next(round.roundId))
        }
        assertEquals(5, round.solved)
        assertEquals(25000L, round.roundMs)
        val scoreBefore = round.score
        assertTrue(scoreBefore > 0)
        round = hints(QuizAction.Answer(round.roundId!!, (correct()+1)%4))
        assertEquals("WRONG", round.state)
        assertEquals(2, round.lives)
        assertEquals("REWARD_NOT_NEEDED", assertFailsWith<GameError> { hints(QuizAction.Revive(UUID.randomUUID())) }.code)
        repeat(2) {
            round = hints(QuizAction.Next(round.roundId))
            round = hints(QuizAction.Answer(round.roundId!!, (correct()+1)%4))
        }
        assertEquals("FINISHED", round.state)
        assertEquals(0, round.lives)
        assertEquals(scoreBefore, round.score)
        val event = UUID.randomUUID()
        val revived = hints(QuizAction.Revive(event))
        assertEquals(1, revived.lives)
        assertEquals(scoreBefore, revived.score)
        assertNotEquals("FINISHED", revived.state)
        round = hints(QuizAction.Next(revived.roundId))
        assertEquals("PLAYING", round.state)
        assertEquals(scoreBefore, round.score)
        assertEquals(1, round.lives)
        round = hints(QuizAction.Answer(round.roundId!!, (correct()+1)%4))
        assertEquals("FINISHED", round.state)
        assertEquals("INVALID_EVENT", assertFailsWith<GameError> { hints(QuizAction.Revive(event)) }.code)
        assertEquals(1, hints(QuizAction.Revive(UUID.randomUUID())).lives)
    }

    @Test fun posterLivesAndRevive() = withStore { store, pool, a ->
        posterFilms(pool)
        fun correct() = pool.connection.use { db ->
            db.createStatement().executeQuery("SELECT correct FROM poster_game").use { it.next(); it.getInt(1) }
        }
        suspend fun poster(action: PosterAction) = store.posterGame(a, action)
        var round = poster(PosterAction.Next(null))
        assertEquals(3, round.lives)
        repeat(3) {
            round = poster(PosterAction.Answer(round.roundId!!, (correct()+1)%4))
            if (it < 2) round = poster(PosterAction.Next(round.roundId))
        }
        assertEquals("FINISHED", round.state)
        assertEquals(0, round.lives)
        val revived = poster(PosterAction.Revive(UUID.randomUUID()))
        assertEquals(1, revived.lives)
        assertNotEquals("FINISHED", revived.state)
        round = poster(PosterAction.Next(revived.roundId))
        assertEquals("PLAYING", round.state)
        assertEquals(1, round.lives)
    }

    @Test fun premiumRevivesFree() = withStore { store, pool, a ->
        quizFilms(pool)
        pool.connection.use { it.createStatement().execute("UPDATE accounts SET password_hash='test',premium=true WHERE id=$a") }
        fun correct() = pool.connection.use { db ->
            db.createStatement().executeQuery("SELECT correct FROM movie_quizzes WHERE game='HINTS'").use { it.next(); it.getInt(1) }
        }
        suspend fun hints(action: QuizAction) = store.quiz(a, Quiz.HINTS, action)
        var round = hints(QuizAction.Next(null))
        repeat(3) {
            round = hints(QuizAction.Answer(round.roundId!!, (correct()+1)%4))
            if (it < 2) round = hints(QuizAction.Next(round.roundId))
        }
        assertEquals("FINISHED", round.state)
        val event = UUID.randomUUID()
        val first = hints(QuizAction.Revive(event))
        assertEquals(1, first.lives)
        round = hints(QuizAction.Next(first.roundId))
        round = hints(QuizAction.Answer(round.roundId!!, (correct()+1)%4))
        assertEquals("FINISHED", round.state)
        assertEquals(1, hints(QuizAction.Revive(event)).lives)
    }
}
