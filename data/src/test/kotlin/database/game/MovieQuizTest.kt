package database.game

import catalog.game.*
import com.zaxxer.hikari.*
import database.PostgresFilmStore
import database.migration.DatabaseMigrator
import kotlinx.coroutines.*
import org.junit.jupiter.api.Test
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import kotlin.test.*

class MovieQuizTest {
    @Test fun games() = runBlocking<Unit> {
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
                val b = store.start().account.id
                fun sql(query: String) { pool.connection.use { it.createStatement().execute(query) } }
                fun value(column: String, game: Quiz) = pool.connection.use {
                    it.createStatement().executeQuery("SELECT $column FROM movie_quizzes WHERE game='$game'").use { r ->
                        assertTrue(r.next())
                        r.getLong(1)
                    }
                }
                val start = QuizAction.Next(null)
                suspend fun hints(action: QuizAction) = store.quiz(a,Quiz.HINTS,action)
                assertEquals("IDLE",hints(QuizAction.Read).state)
                sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('/api/pack-covers/q.jpg','image/jpeg','x');
                    INSERT INTO film_packs(id,title,description,is_published,premium,cover_file) OVERRIDING SYSTEM VALUE
                    VALUES(81001,'Game','demo',true,true,'q.jpg')""")
                for (i in 1..8) {
                    val path = "/api/posters/"+"%064x".format(i)+".jpg"
                    sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('$path','image/jpeg','x');
                        INSERT INTO films(id,title,description,poster_url,release_year,director,actors,genres)
                        OVERRIDING SYSTEM VALUE VALUES(81000+$i,'Film $i','This is a long synopsis about Film $i',
                        '$path',2000+$i,'Director $i',ARRAY['Actor $i'],ARRAY['Comedy']);
                        INSERT INTO pack_films(pack_id,film_id,position) VALUES(81001,81000+$i,$i)""")
                }
                assertEquals("NOT_ENOUGH_MOVIES",assertFailsWith<GameError> { hints(start) }.code)
                sql("UPDATE film_packs SET premium=false WHERE id=81001")
                val first = hints(start)
                assertEquals(4,first.choices.distinct().size)
                assertNull(first.correctIndex)
                assertEquals(1,first.hints.size)
                assertEquals(first.roundId,hints(QuizAction.Next(first.roundId)).roundId)
                val choice = value("correct",Quiz.HINTS).toInt()
                val answer = QuizAction.Answer(first.roundId!!,choice)
                assertFailsWith<GameError> { store.quiz(b,Quiz.HINTS,answer) }
                val results = List(2) { async { hints(answer) } }.awaitAll()
                assertEquals(results.first(),results.last())
                assertEquals(100L,results.first().score)
                val next = hints(QuizAction.Next(first.roundId))
                assertFailsWith<GameError> { hints(answer) }
                val wrong = (value("correct",Quiz.HINTS).toInt()+1)%4
                val missed = hints(QuizAction.Answer(next.roundId!!,wrong))
                assertEquals("WRONG",missed.state)
                assertEquals(2,missed.lives)
                val continued = hints(QuizAction.Next(next.roundId))
                assertEquals(100L,continued.score)
                assertEquals(100L,continued.bestScore)
                assertEquals(2,continued.lives)
                sql("UPDATE movie_quizzes SET deadline_ms=0")
                val expired = hints(QuizAction.Answer(continued.roundId!!,0))
                assertEquals("TIMEOUT",expired.state)
                assertEquals(1,expired.lives)
            }
        }
    }
}
