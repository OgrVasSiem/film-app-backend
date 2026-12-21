package database

import catalog.*
import catalog.JointAction.*
import com.zaxxer.hikari.*
import database.auth.PostgresAuthStore
import database.migration.DatabaseMigrator
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.*
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JointHistoryTest {
    private val pg=PostgreSQLContainer(DockerImageName.parse("postgres:17"))
    private lateinit var pool:HikariDataSource
    private lateinit var series:HikariDataSource
    private val store get()=PostgresFilmStore(pool)
    private val auth get()=PostgresAuthStore(pool)
    private fun db(schema:String)=HikariDataSource(HikariConfig().apply {
        jdbcUrl=pg.jdbcUrl
        username=pg.username
        password=pg.password
        connectionInitSql="SET search_path TO $schema,public"
    })
    private fun sql(s:String) { pool.connection.use { it.createStatement().execute(s) } }
    private fun scalar(s:String)=pool.connection.use { db ->
        db.createStatement().executeQuery(s).use { it.next(); it.getLong(1) }
    }
    private suspend fun user()=auth.start().account.id
    private suspend fun call(u:Long,q:JointRequest)=store.joint(u,q)
    private fun JointResult.field(key:String)=Json.parseToJsonElement(json).jsonObject.getValue(key).jsonPrimitive.content
    private fun JointResult.key()=field("roomId").toLong()
    private fun JointResult.join()=JointRequest(JOIN,code=field("code"))
    private suspend fun error(code:String,u:Long,q:JointRequest) {
        assertEquals(code,assertFailsWith<JointError> { call(u,q) }.code)
    }
    private fun used(u:Long,n:Int) = sql("INSERT INTO joint_sessions_used(account_id,day,used) VALUES($u,catalog_today(),$n)")
    private fun premium(u:Long,on:Boolean)=sql("UPDATE accounts SET password_hash='test',premium=$on WHERE id=$u")
    private fun vote(room:Long,round:Int=1,card:Long=90001,yes:Boolean=true)=JointRequest(
        VOTE,room,round=round,filmId=card,decision=if(yes) "WILL_WATCH" else "WONT_WATCH")
    private fun timestamp(u:Long)=scalar("SELECT (extract(epoch FROM matched_at)*1000000)::bigint FROM joint_match_history WHERE account_id=$u AND film_id=90001 AND content_type='films'")

    @BeforeAll fun setup()=runBlocking<Unit> {
        pg.start()
        pool=db("public")
        Flyway.configure().dataSource(pool).target("36").load().migrate()
        // Аккаунты сеются прямым SQL: auth-запросы используют функции свежих миграций (V43+),
        // а схема здесь намеренно остановлена на V36 ради проверки бэкфилла V37.
        val a=scalar("INSERT INTO accounts(login) VALUES('joint_seed_a') RETURNING id")
        val b=scalar("INSERT INTO accounts(login) VALUES('joint_seed_b') RETURNING id")
        val path="/api/posters/"+"a".repeat(64)+".jpg"
        sql("INSERT INTO media_assets(path,mime_type,data) VALUES ('$path','image/jpeg','x'),('/api/pack-covers/demo.jpg','image/jpeg','x')")
        for(s in listOf("public","series")) {
            sql("""INSERT INTO $s.films(id,title,description,release_year,poster_url) OVERRIDING SYSTEM VALUE
                SELECT n,'Item '||n,'demo',2023,'$path' FROM generate_series(90001,90009) n;
                INSERT INTO $s.film_packs(id,title,description,cover_file,is_published,premium,joint_only) OVERRIDING SYSTEM VALUE
                SELECT n,'Pack '||n,'demo','demo.jpg',true,n=90002,true FROM generate_series(90001,90009) n;
                INSERT INTO $s.pack_films(pack_id,film_id,position) SELECT n,n,1 FROM generate_series(90001,90009) n""")
        }
        sql("""INSERT INTO joint_rooms(code,creator_id,guest_id,content_type) VALUES('TEST22',$a,$b,'films');
            INSERT INTO joint_decks(room_id,members,seed,round) SELECT id,ARRAY(SELECT generate_series(90001,90009)),'old',1 FROM joint_rooms;
            INSERT INTO joint_decisions(room_id,round,account_id,film_id,decision)
            SELECT id,1,member,n,CASE WHEN member=$b AND n=90003 THEN 'WONT_WATCH' ELSE 'WILL_WATCH' END
            FROM joint_rooms CROSS JOIN unnest(ARRAY[$a,$b]) member CROSS JOIN generate_series(90001,90009) n
            WHERE n<>90004 OR member=$a""")
        DatabaseMigrator(pool).migrate()
        series=db("series")
        sql("DELETE FROM joint_rooms WHERE code='TEST22'")
        for(u in listOf(a,b)) assertEquals(listOf(90001L,90002L,90005L,90006L,90007L,90008L,90009L),store.jointMatches(u).map { it.id })
    }
    @AfterAll fun stop() {
        if(::series.isInitialized) series.close()
        if(::pool.isInitialized) pool.close()
        pg.stop()
    }

    @Test fun hostBudgetAndIdempotentRetry()=runBlocking<Unit> {
        val a=user(); val b=user()
        used(b,1)
        val r=call(a,JointRequest(CREATE,packId=90001))
        val key=r.key()
        assertEquals("1",call(a,JointRequest(CATALOG)).field("sessionsRemaining"))
        coroutineScope { List(3){ async { call(b,r.join()) } }.awaitAll() }
        for(u in listOf(a,b)) assertEquals("0",call(u,JointRequest(CATALOG)).field("sessionsRemaining"))
        call(b,vote(key))
        assertTrue(store.jointMatches(b).isEmpty())
        call(a,vote(key))
        val time=timestamp(a)
        call(a,vote(key))
        assertEquals(time,timestamp(a))
        val next=JointRequest(NEXT,key,round=1)
        error("LIMIT_REACHED",a,next)
        val reward=JointRequest(REWARD,eventId=UUID.randomUUID().toString())
        repeat(2){call(a,reward)}
        call(a,next)
        error("STALE_ROUND",a,next)
        coroutineScope { listOf(a,b).map { async { call(it,vote(key,2)) } }.awaitAll() }
        assertTrue(timestamp(a)>time)
        assertEquals(timestamp(a),timestamp(b))
        call(a,JointRequest(LEAVE,key))
        assertTrue(store.jointMatches(user()).isEmpty())
        for(u in listOf(a,b)) {
            val other=auth.accountFor(auth.createSession(u))!!
            assertEquals(listOf(90001L),store.jointMatches(other.id).map { it.id })
            assertTrue(store.overview(u).values.all { it.totalCount==0L })
        }
        auth.deleteAccount(b)
        assertEquals(1,store.jointMatches(a).size)
        assertTrue(store.jointMatches(b).isEmpty())
    }

    @Test fun hostPremiumAndFrozenDeck()=runBlocking<Unit> {
        val a=user(); val b=user()
        used(b,1); premium(a,true)
        val r=call(a,JointRequest(CREATE,packId=90002))
        val key=r.key()
        premium(a,false)
        error("PREMIUM_REQUIRED",b,r.join())
        premium(a,true)
        call(b,r.join())
        val catalog=call(b,JointRequest(CATALOG))
        for(field in listOf("adsEnabled","unlimited")) assertEquals("true",catalog.field(field))
        assertEquals("0",catalog.field("sessionsRemaining"))
        for(u in listOf(a,b)) call(u,vote(key,card=90002))
        call(a,JointRequest(NEXT,key,round=1))
        premium(a,false)
        for(u in listOf(a,b)) {
            assertEquals(90002L,call(u,JointRequest(STATE,key)).cards.single().id)
            call(u,vote(key,2,90002))
            assertEquals(1,call(u,JointRequest(MATCHES,key)).cards.size)
        }
        error("PREMIUM_REQUIRED",a,JointRequest(NEXT,key,round=2))
        call(a,JointRequest(LEAVE,key))
        premium(b,true)
        error("PREMIUM_REQUIRED",a,JointRequest(CREATE,packId=90002))
        val mix=call(a,JointRequest(CREATE))
        call(b,mix.join())
        assertEquals("false",call(b,JointRequest(CATALOG)).field("unlimited"))
        assertTrue(call(b,JointRequest(STATE,mix.key())).cards.none { it.id==90002L })
        assertEquals("0",call(a,JointRequest(CATALOG)).field("sessionsRemaining"))
    }

    @Test fun atomicMoveAndTypedHistory()=runBlocking<Unit> {
        val a=user(); val b=user(); val c=user(); val d=user()
        val old=call(a,JointRequest(CREATE,packId=90001))
        call(b,old.join())
        for(u in listOf(a,b)) call(u,vote(old.key()))
        val target=call(c,JointRequest(CREATE,type="series",packId=90001))
        used(c,1)
        error("PARTNER_LIMIT_REACHED",a,target.join())
        error("NOT_FOUND",a,JointRequest(JOIN,code="000000"))
        error("FULL",c,old.join())
        assertEquals("COMPLETED",call(b,JointRequest(STATE,old.key())).field("status"))
        premium(c,true)
        call(a,target.join())
        error("NOT_FOUND",b,JointRequest(STATE,old.key()))
        for(u in listOf(c,a)) call(u,vote(target.key()))
        sql("UPDATE joint_rooms SET host_seen=now()-interval '25 hours',guest_seen=now()-interval '25 hours' WHERE id=${target.key()}")
        error("NOT_FOUND",d,target.join())
        val tv=PostgresFilmStore(series,"series")
        assertEquals("series",tv.jointMatches(a).single().contentType)
        assertEquals("films",store.jointMatches(a).single().contentType)
        assertTrue(tv.jointMatches(b).isEmpty())
        assertTrue(store.jointMatches(c).isEmpty())
        premium(a,true)
        val rooms=listOf(a,b,c).associateWith { call(it,JointRequest(CREATE)) }
        val race=coroutineScope { listOf(a,b).map { u->async {
            u to runCatching { call(u,rooms.getValue(c).join()) }.exceptionOrNull()
        } }.awaitAll() }
        val loser=race.single { it.second!=null }
        assertEquals("FULL",(loser.second as JointError).code)
        assertEquals("WAITING",call(loser.first,JointRequest(STATE,rooms.getValue(loser.first).key())).field("status"))
    }

    @Test fun clearHistoryIsPersonalTypedAndIdempotent()=runBlocking<Unit> {
        val a=user(); val b=user()
        val room=call(a,JointRequest(CREATE,packId=90001))
        call(b,room.join())
        for(u in listOf(a,b)) call(u,vote(room.key()))
        val tv=PostgresFilmStore(series,"series")
        sql("INSERT INTO joint_match_history VALUES ($a,'series',90001,now())")
        sql("INSERT INTO joint_match_groups VALUES ($a,'series',90001,ARRAY[$b]::bigint[],'',now())")
        assertEquals(1,store.matchGroups(a).size)
        repeat(2) { store.clearJointMatches(a) }
        assertTrue(store.jointMatches(a).isEmpty())
        assertTrue(store.matchGroups(a).isEmpty())
        assertEquals(1,store.jointMatches(b).size)
        assertEquals(1,store.matchGroups(b).size)
        assertEquals(1,call(a,JointRequest(MATCHES,room.key())).cards.size)
        assertEquals(1,tv.jointMatches(a).size)
        assertEquals(1,tv.matchGroups(a).size)
        tv.clearJointMatches(a)
        assertTrue(tv.jointMatches(a).isEmpty())
        assertTrue(tv.matchGroups(a).isEmpty())
    }

    @Test fun companyRequiresEveryoneAndKeepsPartnerGroups()=runBlocking<Unit> {
        val a=user(); val b=user(); val c=user()
        val party=call(a,JointRequest(CREATE,capacity=3,packId=90001))
        val k=party.key()
        assertEquals("WAITING",call(b,party.join()).field("status"))
        error("WAITING",a,vote(k))
        assertEquals("1",call(a,JointRequest(CATALOG)).field("sessionsRemaining"))
        assertEquals("ACTIVE",call(c,party.join()).field("status"))
        assertEquals("1",call(c,JointRequest(CATALOG)).field("sessionsRemaining"))
        assertEquals("0",call(a,JointRequest(CATALOG)).field("sessionsRemaining"))
        call(a,vote(k)); call(b,vote(k))
        assertTrue(call(c,JointRequest(MATCHES,k)).cards.isEmpty())
        assertTrue(store.matchGroups(a).isEmpty())
        assertEquals("false",call(c,vote(k,yes=false)).field("match"))
        error("LIMIT_REACHED",a,JointRequest(NEXT,k,round=1))
        call(a,JointRequest(REWARD,eventId=UUID.randomUUID().toString()))
        call(a,JointRequest(NEXT,k,round=1))
        coroutineScope { listOf(a,b,c).map { async { call(it,vote(k,2)) } }.awaitAll() }
        for(u in listOf(a,b,c)) {
            assertEquals(2,store.matchGroups(u).single().names.size)
            assertEquals(1,call(u,JointRequest(MATCHES,k)).cards.size)
        }
        call(c,JointRequest(LEAVE,k))
        val pair=call(b,JointRequest(CREATE,packId=90001))
        call(a,pair.join())
        for(u in listOf(a,b)) call(u,vote(pair.key()))
        assertEquals(setOf("PAIR","COMPANY"),store.matchGroups(a).map { it.kind }.toSet())
        assertEquals(1,store.jointMatches(a).size)
    }

    @Test fun localHandoffIsBlind()=runBlocking<Unit> {
        val a=user()
        val r=call(a,JointRequest(CREATE,localName="Саша",packId=90001))
        assertEquals("LOCAL",r.field("mode"))
        val k=r.key()
        val first=vote(k).copy(seat=1)
        val second=first.copy(seat=2)
        error("WRONG_TURN",a,second)
        error("INVALID_SEAT",a,vote(k))
        call(a,first)
        val state=call(a,JointRequest(STATE,k))
        assertEquals("2",state.field("activeSeat"))
        assertTrue("WILL_WATCH" !in state.json)
        assertEquals("true",call(a,second).field("match"))
        assertEquals("COMPLETED",call(a,JointRequest(STATE,k)).field("status"))
        assertEquals(listOf("Саша"),store.matchGroups(a).single().names)
        error("LIMIT_REACHED",a,JointRequest(NEXT,k,round=1))
        call(a,JointRequest(LEAVE,k))
        error("LIMIT_REACHED",a,JointRequest(CREATE,localName="Guest"))
    }
}

