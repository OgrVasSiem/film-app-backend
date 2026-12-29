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
        assertTrue(revived.revived)
        round = hints(QuizAction.Answer(round.roundId!!, (correct()+1)%4))
        assertEquals("FINISHED", round.state)
        assertTrue(round.revived)
        assertEquals("REVIVE_USED", assertFailsWith<GameError> { hints(QuizAction.Revive(event)) }.code)
        assertEquals("REVIVE_USED", assertFailsWith<GameError> { hints(QuizAction.Revive(UUID.randomUUID())) }.code)
        round = hints(QuizAction.Next(round.roundId, restart = true))
        assertEquals("PLAYING", round.state)
        assertEquals(3, round.lives)
        assertFalse(round.revived)
        repeat(3) {
            round = hints(QuizAction.Answer(round.roundId!!, (correct()+1)%4))
            if (it < 2) round = hints(QuizAction.Next(round.roundId))
        }
        assertEquals("FINISHED", round.state)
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
        assertEquals("REVIVE_USED", assertFailsWith<GameError> { hints(QuizAction.Revive(event)) }.code)
        round = hints(QuizAction.Next(round.roundId, restart = true))
        repeat(3) {
            round = hints(QuizAction.Answer(round.roundId!!, (correct()+1)%4))
            if (it < 2) round = hints(QuizAction.Next(round.roundId))
        }
        assertEquals("FINISHED", round.state)
        assertEquals(1, hints(QuizAction.Revive(event)).lives)
    }

    private fun ratingFilms(pool: DataSource) {
        fun sql(q: String) = pool.connection.use { it.createStatement().execute(q) }
        sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('/api/pack-covers/hl.jpg','image/jpeg','x');
            INSERT INTO film_packs(id,title,description,is_published,premium,cover_file) OVERRIDING SYSTEM VALUE
            VALUES(81001,'Game','demo',true,false,'hl.jpg')""")
        for (i in 1..5) {
            val path = "/api/posters/"+"%064x".format(i)+".jpg"
            sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('$path','image/jpeg','x');
                INSERT INTO films(id,title,description,poster_url,release_year,rating_kp) OVERRIDING SYSTEM VALUE
                VALUES(81000+$i,'Film $i','demo','$path',2020,${i + 4}.0);
                INSERT INTO pack_films(pack_id,film_id,position) VALUES(81001,81000+$i,$i)""")
        }
    }

    @Test fun higherLowerLivesAndRevive() = withStore { store, pool, a ->
        ratingFilms(pool)
        suspend fun play(action: RatingAction) = store.higherLower(a, action)
        fun miss(round: RatingState): Direction {
            val second = round.second!!.title.last().digitToInt() + 4.0
            return if (second > round.first!!.rating!!) Direction.LOWER else Direction.HIGHER
        }
        var round = play(RatingAction.Next(null))
        assertEquals(3, round.lives)
        assertFalse(round.revived)
        assertEquals("REWARD_NOT_NEEDED", assertFailsWith<GameError> { play(RatingAction.Revive(UUID.randomUUID())) }.code)
        repeat(3) {
            round = play(RatingAction.Answer(round.roundId!!, miss(round)))
            if (it < 2) round = play(RatingAction.Next(round.roundId))
        }
        assertEquals("FINISHED", round.state)
        assertEquals(0, round.lives)
        val scoreBefore = round.score
        val revived = play(RatingAction.Revive(UUID.randomUUID()))
        assertEquals(1, revived.lives)
        assertTrue(revived.revived)
        assertEquals(scoreBefore, revived.score)
        assertNotEquals("FINISHED", revived.state)
        round = play(RatingAction.Next(revived.roundId))
        assertEquals("PLAYING", round.state)
        assertEquals(1, round.lives)
        assertTrue(round.revived)
        round = play(RatingAction.Answer(round.roundId!!, miss(round)))
        assertEquals("FINISHED", round.state)
        assertEquals("REVIVE_USED", assertFailsWith<GameError> { play(RatingAction.Revive(UUID.randomUUID())) }.code)
        round = play(RatingAction.Next(round.roundId, restart = true))
        assertEquals("PLAYING", round.state)
        assertEquals(3, round.lives)
        assertFalse(round.revived)
        assertEquals(0L, round.score)
    }

    private fun timelineFilms(pool: DataSource) {
        fun sql(q: String) = pool.connection.use { it.createStatement().execute(q) }
        sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('/api/pack-covers/tl.jpg','image/jpeg','x');
            INSERT INTO film_packs(id,title,description,is_published,premium,cover_file) OVERRIDING SYSTEM VALUE
            VALUES(81001,'Game','demo',true,false,'tl.jpg')""")
        for (i in 1..7) {
            val path = "/api/posters/"+"%064x".format(i)+".jpg"
            sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('$path','image/jpeg','x');
                INSERT INTO films(id,title,description,poster_url,release_year) OVERRIDING SYSTEM VALUE
                VALUES(81000+$i,'Film $i','demo','$path',2000+$i);
                INSERT INTO pack_films(pack_id,film_id,position) VALUES(81001,81000+$i,$i)""")
        }
    }

    @Test fun timelineLivesAndRevive() = withStore { store, pool, a ->
        timelineFilms(pool)
        suspend fun play(action: TimelineAction) = store.timeline(a, action)
        fun year(round: TimelineState) = 2000 + round.movie!!.title.last().digitToInt()
        fun wrongGap(round: TimelineState) =
            (round.timeline.count { it.year!! < year(round) } + 1) % (round.timeline.size + 1)
        var round = play(TimelineAction.Next(null))
        assertEquals(0, round.mistakes)
        assertFalse(round.revived)
        assertEquals("REWARD_NOT_NEEDED", assertFailsWith<GameError> { play(TimelineAction.Revive(UUID.randomUUID())) }.code)
        repeat(3) {
            round = play(TimelineAction.Answer(round.roundId!!, wrongGap(round)))
            if (it < 2) round = play(TimelineAction.Next(round.roundId))
        }
        assertEquals("FINISHED", round.state)
        assertEquals(3, round.mistakes)
        val scoreBefore = round.score
        val revived = play(TimelineAction.Revive(UUID.randomUUID()))
        assertEquals(2, revived.mistakes)
        assertTrue(revived.revived)
        // Прощённая ошибка возвращает и жизнь, и очко (счёт = размещено − 2 − ошибки).
        assertEquals(scoreBefore + 1, revived.score)
        assertEquals("WRONG", revived.state)
        round = play(TimelineAction.Next(revived.roundId))
        assertEquals("PLAYING", round.state)
        assertEquals(2, round.mistakes)
        assertTrue(round.revived)
        round = play(TimelineAction.Answer(round.roundId!!, wrongGap(round)))
        assertEquals("FINISHED", round.state)
        assertEquals("REVIVE_USED", assertFailsWith<GameError> { play(TimelineAction.Revive(UUID.randomUUID())) }.code)
        round = play(TimelineAction.Next(round.roundId, restart = true))
        assertEquals("PLAYING", round.state)
        assertEquals(0, round.mistakes)
        assertFalse(round.revived)
    }
}
