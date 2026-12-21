package database

import catalog.*
import catalog.JointAction.*
import catalog.packs.DraftChanges
import com.zaxxer.hikari.*
import database.auth.PostgresAuthStore
import database.importer.PostgresPackEditor
import database.migration.DatabaseMigrator
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.util.UUID
import kotlin.test.*

class JointTest {
    @Test fun sandbox() = runBlocking<Unit> {
        PostgreSQLContainer(DockerImageName.parse("postgres:17")).use { pg ->
            pg.start()
            HikariDataSource(HikariConfig().apply {
                jdbcUrl=pg.jdbcUrl
                username=pg.username
                password=pg.password
            }).use { pool ->
                DatabaseMigrator(pool).migrate()
                val auth=PostgresAuthStore(pool)
                val a=auth.start().account.id
                val b=auth.start().account.id
                val c=auth.start().account.id
                val store=PostgresFilmStore(pool)
                fun sql(s:String)=pool.connection.use { it.createStatement().execute(s) }
                val path="/api/posters/"+"f".repeat(64)+".jpg"
                sql("""INSERT INTO media_assets(path,mime_type,data) VALUES ('$path','image/jpeg','x'),('/api/pack-covers/test.jpg','image/jpeg','x')""")
                for(s in listOf("public","series")) {
                    sql("""INSERT INTO $s.films(title,description,release_year,poster_url,poiskkino_id)
                        VALUES('Test','demo',2024,'$path',123456),('Copy','demo',2024,'$path',123456);
                        INSERT INTO $s.film_packs(title,description,cover_file,is_published,premium,joint_only)
                        VALUES('Joint','demo','test.jpg',true,false,true);
                        INSERT INTO $s.pack_films(pack_id,film_id,position)
                        SELECT p.id,f.id,f.id FROM $s.film_packs p CROSS JOIN $s.films f WHERE p.title='Joint' AND f.poster_url='$path'""")
                }
                val editor=PostgresPackEditor(pool)
                val pack=Json.parseToJsonElement(editor.editorPacks(true)).jsonArray.single().jsonObject["id"]!!.jsonPrimitive.long
                assertNull(store.pack(pack,a))
                editor.saveDraft(pack,DraftChanges(null,null,null,null,null,false))
                assertNotNull(store.pack(pack,a))
                editor.saveDraft(pack,DraftChanges(null,null,null,null,null,true))
                assertNull(store.pack(pack,a))
                suspend fun call(u:Long,q:JointRequest)=store.joint(u,q)
                fun JointResult.field(k:String)=Json.parseToJsonElement(json).jsonObject.getValue(k).jsonPrimitive.content
                suspend fun errorIs(code:String,u:Long,q:JointRequest) {
                    assertEquals(code,assertFailsWith<JointError>{call(u,q)}.code)
                }
                val room=call(a,JointRequest(CREATE,packId=pack))
                val key=room.field("roomId").toLong()
                val join=JointRequest(JOIN,code=room.field("code"))
                val state=JointRequest(STATE,key)
                errorIs("SELF_JOIN",a,join)
                errorIs("WAITING",a,JointRequest(VOTE,key))
                errorIs("NOT_FOUND",c,state)
                call(b,join)
                errorIs("FULL",c,join)
                val first=call(a,state)
                assertTrue(call(a,state.copy(etag=first.tag)).json.isEmpty())
                val card=first.cards.single().id
                sql("INSERT INTO film_library(account_id,film_id,status) VALUES($a,$card,'WATCHED')")
                sql("UPDATE joint_rooms SET guest_seen=now()-interval '1 minute' WHERE id=$key")
                val yes=JointRequest(VOTE,key,filmId=card,decision="WILL_WATCH",round=1)
                errorIs("PARTNER_OFFLINE",a,yes)
                call(b,state)
                errorIs("CARD_NOT_FOUND",a,yes.copy(filmId=999999))
                call(a,yes)
                errorIs("ALREADY_DECIDED",a,yes.copy(decision="WONT_WATCH"))
                assertFalse(call(b,state).json.contains("WILL_WATCH"))
                assertEquals("true",call(b,yes).field("match"))
                assertTrue(call(b,state).json.contains("partnerYes"))
                assertEquals(card,call(a,JointRequest(MATCHES,key)).cards.single().id)
                for(round in 2..3) {
                    call(a,JointRequest(REWARD,eventId=UUID.randomUUID().toString()))
                    call(a,JointRequest(NEXT,key,round=round-1))
                    errorIs("STALE_ROUND",b,yes)
                    coroutineScope { listOf(a,b).map { async { call(it,yes.copy(round=round)) } }.awaitAll() }
                    assertEquals("COMPLETED",call(b,state).field("status"))
                }
                val next=JointRequest(NEXT,key,round=3)
                errorIs("LIMIT_REACHED",a,next)
                val reward=JointRequest(REWARD,eventId=UUID.randomUUID().toString())
                repeat(2) { assertEquals("1",call(a,reward).field("sessionsRemaining")) }
                assertEquals("1",call(b,JointRequest(CATALOG)).field("sessionsRemaining"))
                call(a,next)
                assertEquals(listOf(card),store.jointMatches(b).map { it.id })
                sql("DELETE FROM films WHERE id=$card")
                assertEquals("COMPLETED",call(a,state).field("status"))
                call(b,JointRequest(LEAVE,key))
                errorIs("NOT_FOUND",a,state)
                assertTrue(store.overview(b).values.all { it.totalCount==0L })
                sql("UPDATE accounts SET password_hash='test',premium=true WHERE id=$a")
                val series=call(b,JointRequest(CREATE,type="series"))
                call(a,JointRequest(JOIN,code=series.field("code")))
                assertEquals("series",call(b,state.copy(roomId=series.field("roomId").toLong())).cards.single().contentType)
            }
        }
    }
}
