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

class TimelineTest {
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
                val start=TimelineAction.Next(null)
                suspend fun play(action:TimelineAction)=store.timeline(a,action)
                assertEquals("IDLE",play(TimelineAction.Read).state)
                sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('/api/pack-covers/hl.jpg','image/jpeg','x');
                    INSERT INTO film_packs(id,title,description,is_published,premium,cover_file) OVERRIDING SYSTEM VALUE
                    VALUES(81001,'Game','demo',true,false,'hl.jpg')""")
                for(i in 1..7) {
                    val path="/api/posters/"+"%064x".format(i)+".jpg"
                    sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('$path','image/jpeg','x');
                        INSERT INTO films(id,title,description,poster_url,release_year,rating_kp) OVERRIDING SYSTEM VALUE
                        VALUES(81000+$i,'Film $i','demo','$path',2020,7.01);
                        INSERT INTO pack_films(pack_id,film_id,position) VALUES(81001,81000+$i,$i)""")
                }
                assertEquals("NOT_ENOUGH_MOVIES",assertFailsWith<GameError> { play(start) }.code)
                sql("UPDATE films SET release_year=2000+least(id-81000,6) WHERE id BETWEEN 81001 AND 81007")
                var round = play(start)
                assertEquals(2,round.timeline.size)
                assertEquals(round,play(TimelineAction.Next(round.roundId)))
                assertEquals("INVALID_GAP",assertFailsWith<GameError> {
                    play(TimelineAction.Answer(round.roundId!!,3))
                }.code)
                fun year() = 2000 + minOf(6,round.movie!!.title.last().digitToInt())
                fun correct() = round.timeline.count { it.year!! < year() }
                repeat(4) { i ->
                    assertNull(round.movie!!.year)
                    assertNull(round.correctGap)
                    val gap = correct()
                    val answer = TimelineAction.Answer(round.roundId!!,
                        if (i==0) gap else (gap+1) % (round.timeline.size+1))
                    assertFailsWith<GameError> { store.timeline(b,answer) }
                    val results = List(2) { async { play(answer) } }.awaitAll()
                    val result = results.first()
                    assertEquals(result,results.last())
                    assertEquals(listOf("CORRECT","WRONG","WRONG","FINISHED")[i],result.state)
                    assertEquals(1,result.score)
                    assertEquals(i,result.mistakes)
                    assertEquals(i+3,result.timeline.size)
                    assertEquals(year(),result.timeline[gap].year)
                    assertEquals(result.movie,result.timeline[gap])
                    assertEquals(result.timeline.map { it.year }.distinct().sortedBy { it },result.timeline.map { it.year })
                    assertEquals(result,PostgresFilmStore(pool).timeline(a,TimelineAction.Read))
                    round = play(TimelineAction.Next(result.roundId))
                    assertFailsWith<GameError> { play(answer) }
                }
                assertEquals(1,round.bestScore)
                assertEquals(0,round.score)
                assertEquals(0,round.mistakes)
                repeat(4) { i ->
                    val result = play(TimelineAction.Answer(round.roundId!!,correct()))
                    assertEquals(i+1,result.bestScore)
                    assertEquals(if (i==3) "EXHAUSTED" else "CORRECT",result.state)
                    round = play(TimelineAction.Next(result.roundId))
                }
                assertEquals(4,round.bestScore)
                assertEquals(0,store.timeline(b,TimelineAction.Read).bestScore)
            }
        }
    }
}