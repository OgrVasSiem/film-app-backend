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
import javax.imageio.ImageIO
import kotlin.test.*

class PosterGameTest {
    @Test fun boundaries() {
        assertEquals(listOf(1,1,2,3,4,5,5,0),listOf(0L,2999,3000,6000,9000,12000,14999,15000).map(::stageAt))
    }

    @Test fun rounds() = runBlocking<Unit> {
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
                fun sql(text:String) = pool.connection.use { it.createStatement().execute(text) }
                fun correct()=pool.connection.use { db ->
                    db.createStatement().executeQuery("SELECT correct FROM poster_game WHERE account_id=$a").use {
                        it.next(); it.getInt(1)
                    }
                }
                fun age(ms:Int) = sql("UPDATE poster_game SET started_ms=floor(extract(epoch from clock_timestamp())*1000)-$ms WHERE account_id=$a")
                val next=PosterAction.Next(null)
                assertEquals("IDLE",store.posterGame(a,PosterAction.Read).state)
                assertEquals("NOT_ENOUGH_MOVIES",assertFailsWith<GameError> { store.posterGame(a,next) }.code)
                val poster=BufferedImage(240,360,BufferedImage.TYPE_INT_RGB)
                for(x in 0..239) for(y in 0..359) poster.setRGB(x,y,if((x/12+y/12)%2==0) 0xffffff else 0)
                val bytes=ByteArrayOutputStream().also { ImageIO.write(poster,"jpg",it) }.toByteArray()
                val hex=java.util.HexFormat.of().formatHex(bytes)
                sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('/api/pack-covers/game.jpg','image/jpeg','x');
                    INSERT INTO film_packs(id,title,description,is_published,premium,cover_file) OVERRIDING SYSTEM VALUE
                    VALUES(80001,'Game','demo',true,false,'game.jpg')""")
                for(i in 1..5) {
                    val path="/api/posters/"+"%064x".format(i)+".jpg"
                    sql("""INSERT INTO media_assets(path,mime_type,data) VALUES('$path','image/jpeg',decode('$hex','hex'));
                        INSERT INTO films(id,title,description,poster_url,release_year) OVERRIDING SYSTEM VALUE
                        VALUES(80000+$i,'Film $i','demo','$path',2020);
                        INSERT INTO pack_films VALUES(80001,80000+$i,$i)""")
                }
                var round=store.posterGame(a,next)
                assertEquals(round.roundId,store.posterGame(a,next).roundId)
                assertNull(round.correctIndex)
                assertEquals(4,round.choices.distinct().size)
                assertFailsWith<GameError> { store.posterGame(b,PosterAction.Answer(round.roundId!!,0)) }
                val seen=mutableSetOf<String>()
                val images=mutableSetOf<Int>()
                for(i in 1..5) {
                    age((i-1)*3000)
                    val stage=store.posterGame(a,PosterAction.Read)
                    assertEquals(i,stage.stage)
                    assertEquals((6-i)*20,stage.points)
                    images.add(stage.jpeg!!.contentHashCode())
                    val answer=PosterAction.Answer(round.roundId!!,correct())
                    val results=List(2){async { store.posterGame(a,answer) }}.awaitAll()
                    assertEquals(results.first().score,results.last().score)
                    val result=results.first()
                    assertEquals(i,result.solved)
                    assertEquals(stage.points,result.earned)
                    assertTrue(seen.add(result.choices[result.correctIndex!!]))
                    round=store.posterGame(a,PosterAction.Next(result.roundId))
                    assertFailsWith<GameError> { store.posterGame(a,answer) }
                }
                assertEquals(5,images.size)
                val wrong=store.posterGame(a,PosterAction.Answer(round.roundId!!,(correct()+1)%4))
                assertEquals("WRONG",wrong.state)
                assertEquals(300L,wrong.score)
                assertEquals(0,wrong.earned)
                assertEquals(2,wrong.lives)
                val continued=PostgresFilmStore(pool).posterGame(a,PosterAction.Next(wrong.roundId))
                assertEquals(300L,continued.score)
                assertEquals(300L,continued.bestScore)
                assertEquals(2,continued.lives)
                age(15001)
                val expired=store.posterGame(a,PosterAction.Answer(continued.roundId!!,correct()))
                assertEquals("TIMEOUT",expired.state)
                assertEquals(0,expired.earned)
                assertEquals(1,expired.lives)
                assertEquals(0,store.accountById(a)!!.totalDays)
            }
        }
    }
}
