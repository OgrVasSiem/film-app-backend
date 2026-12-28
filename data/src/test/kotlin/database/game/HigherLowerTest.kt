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

class HigherLowerTest {
    @Test fun game() = runBlocking<Unit> {
        PostgreSQLContainer(DockerImageName.parse("postgres:17")).use { pg ->
            pg.start()
            HikariDataSource(HikariConfig().apply {
                jdbcUrl=pg.jdbcUrl
                username=pg.username
                password=pg.password
            }).use { pool ->
                DatabaseMigrator(pool).migrate()
                val store=PostgresFilmStore(pool)
                val a=store.start().account.id
                val b=store.start().account.id
                fun sql(query:String) { pool.connection.use { it.createStatement().execute(query) } }
                val start=RatingAction.Next(null)
                suspend fun play(action:RatingAction)=store.higherLower(a,action)
                assertEquals("IDLE",play(RatingAction.Read).state)
                sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('/api/pack-covers/hl.jpg','image/jpeg','x');
                    INSERT INTO film_packs(id,title,description,is_published,premium,cover_file) OVERRIDING SYSTEM VALUE
                    VALUES(81001,'Game','demo',true,false,'hl.jpg')""")
                for(i in 1..5) {
                    val path="/api/posters/"+"%064x".format(i)+".jpg"
                    sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('$path','image/jpeg','x');
                        INSERT INTO films(id,title,description,poster_url,release_year,rating_kp) OVERRIDING SYSTEM VALUE
                        VALUES(81000+$i,'Film $i','demo','$path',2020,7.01);
                        INSERT INTO pack_films(pack_id,film_id,position) VALUES(81001,81000+$i,$i)""")
                }
                sql("UPDATE films SET rating_kp=7.04 WHERE id=81001")
                assertEquals("NOT_ENOUGH_MOVIES",assertFailsWith<GameError> { play(start) }.code)
                sql("UPDATE films SET rating_kp=id-80996 WHERE id BETWEEN 81001 AND 81005")
                var round=play(start)
                val titles=mutableSetOf(round.first!!.title)
                repeat(7) { index ->
                    assertEquals(round,play(start))
                    assertEquals(round,PostgresFilmStore(pool).higherLower(a,RatingAction.Read))
                    assertNull(round.second!!.rating)
                    assertNull(round.correctChoice)
                    if(index<4) assertTrue(titles.add(round.second!!.title))
                    val second=round.second!!.title.last().digitToInt()+4.0
                    val direction=if(second>round.first!!.rating!!) Direction.HIGHER else Direction.LOWER
                    val answer=RatingAction.Answer(round.roundId!!,direction)
                    assertFailsWith<GameError> { store.higherLower(b,answer) }
                    val results=List(2){async { play(answer) }}.awaitAll()
                    assertEquals(results.first(),results.last())
                    val result=results.first()
                    assertEquals("CORRECT",result.state)
                    assertEquals(3,result.lives)
                    assertEquals(index+1L,result.score)
                    assertEquals(second,result.second!!.rating)
                    round=play(RatingAction.Next(result.roundId))
                    assertEquals(result.second,round.first)
                    assertFailsWith<GameError> { play(answer) }
                }
                val second=round.second!!.title.last().digitToInt()+4.0
                val wrong=if(second>round.first!!.rating!!) Direction.LOWER else Direction.HIGHER
                sql("UPDATE films SET rating_kp=1 WHERE id BETWEEN 81001 AND 81005")
                val loss=play(RatingAction.Answer(round.roundId!!,wrong))
                assertEquals("WRONG",loss.state)
                assertEquals(2,loss.lives)
                assertEquals(second,loss.second!!.rating)
                sql("UPDATE films SET rating_kp=id-80996 WHERE id BETWEEN 81001 AND 81005")
                var last=loss
                repeat(2) {
                    val next=play(RatingAction.Next(last.roundId))
                    assertEquals(last.lives,next.lives)
                    val rating=next.second!!.title.last().digitToInt()+4.0
                    val miss=if(rating>next.first!!.rating!!) Direction.LOWER else Direction.HIGHER
                    last=play(RatingAction.Answer(next.roundId!!,miss))
                }
                assertEquals("FINISHED",last.state)
                assertEquals(0,last.lives)
                assertEquals(7L,last.bestScore)
                val again=play(RatingAction.Next(last.roundId))
                assertEquals("PLAYING",again.state)
                assertEquals(3,again.lives)
                assertEquals(0L,again.score)
                assertEquals(7L,again.bestScore)
                val restart=play(RatingAction.Next(again.roundId,true))
                assertEquals(0L,restart.score)
                assertEquals(7L,restart.bestScore)
                assertEquals(0L,store.higherLower(b,RatingAction.Read).bestScore)
                assertEquals(0,store.accountById(a)!!.totalDays)
            }
        }
    }
}
