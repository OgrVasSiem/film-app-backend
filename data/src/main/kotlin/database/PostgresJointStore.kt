package database

import catalog.*
import catalog.JointAction.*
import database.film.film
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.security.SecureRandom
import java.sql.Connection
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

internal class PostgresJointStore(private val source:DataSource):JointStore {
    override suspend fun joint(user:Long, request:JointRequest) = withContext(Dispatchers.IO) {
        source.connection.use { db ->
            db.autoCommit=false
            try {
                JointTransaction(db,user,request).run().also { db.commit() }
            } catch(e:Throwable) { db.rollback(); throw e }
        }
    }
}

private val random = SecureRandom()
private fun fail(code:String):Nothing = throw JointError(code)
private fun schema(type:String) = when(type) {
    "films" -> "public"
    "series" -> "series"
    else -> fail("INVALID_TYPE")
}
private data class Room(val id:Long,val code:String,val host:Long,val guest:Long?,val type:String,val pack:Long?,
    val round:Int,val status:String,val version:Long,val hostSeen:Instant,val guestSeen:Instant?,
    val capacity:Int,val local:String?) {
    val shared get()=local!=null
}
private data class Player(val id:Long,val name:String,val seen:Instant,val avatar:String="dino-1") {
    val online=seen.isAfter(Instant.now().minusSeconds(20))
    fun json(user:Long)=buildJsonObject {
        put("avatarUrl","/api/avatars/$avatar"); put("login",name); put("me",id==user); put("lastSeen",seen.toString()); put("online",online)
    }
}
private data class Ballot(val id:Long,val answers:Map<Long,String> = emptyMap()) {
    fun match(size:Int)=answers.size==size && answers.values.all { it=="WILL_WATCH" }
    fun json(actor:Long,players:List<Player>,hide:Boolean)=buildJsonObject {
        put("filmId",id)
        answers[actor]?.let { own ->
            put("decision",own)
            if(!hide && answers.size==players.size) {
                put("match",match(players.size))
                if(players.size==2) put("partnerDecision",answers.getValue(players.single { it.id!=actor }.id))
                put("answers",JsonArray(players.map { JsonPrimitive(answers.getValue(it.id)) }))
            }
        }
    }
}
private class JointTransaction(val db:Connection,val user:Long,val req:JointRequest) {
    private fun <T> rows(sql:String,vararg args:Any?,read:(ResultSet)->T) = db.prepareStatement(sql).use { q ->
        q.queryTimeout=8
        args.forEachIndexed { i,v -> q.setObject(i+1,v) }
        q.executeQuery().use { r -> buildList { while(r.next()) add(read(r)) } }
    }
    private fun id(sql:String,vararg args:Any?) = rows(sql,*args){it.getLong(1)}.firstOrNull()
    private fun result(block:JsonObjectBuilder.()->Unit) = JointResult(buildJsonObject(block).toString())
    private fun room(where:String,arg:Any,lock:Boolean=true):Room? {
        val suffix=if(lock) " FOR UPDATE" else ""
        return rows("""SELECT * FROM joint_rooms WHERE $where AND
            greatest(host_seen,guest_seen,last_activity)>now()-interval '24 hours' $suffix""",arg) {
            Room(it.getLong("id"),it.getString("code"),it.getLong("creator_id"),it.getObject("guest_id") as Long?,
                it.getString("content_type"),it.getObject("pack_id") as Long?,it.getInt("round"),it.getString("status"),
                it.getLong("version"),it.getTimestamp("host_seen").toInstant(),it.getTimestamp("guest_seen")?.toInstant(),it.getInt("capacity"),it.getString("local_name"))
        }.singleOrNull()
    }
    private fun own()=room("? IN (SELECT creator_id UNION ALL SELECT guest_id UNION ALL SELECT account_id FROM joint_guests WHERE room_id=joint_rooms.id)",user,false)
    private fun players(r:Room):List<Player> {
        val registered=rows("""SELECT a.id,a.login,a.avatar_id,coalesce(g.seen,CASE WHEN a.id=? THEN ?::timestamptz ELSE ?::timestamptz END)
            FROM accounts a LEFT JOIN joint_guests g ON g.account_id=a.id AND g.room_id=?
            WHERE a.id IN (?,?) OR g.account_id IS NOT NULL ORDER BY (a.id=?) DESC,a.id""",
            r.host,java.sql.Timestamp.from(r.hostSeen),r.guestSeen?.let(java.sql.Timestamp::from),r.id,r.host,r.guest,r.host) {
            Player(it.getLong(1),it.getString(2),it.getTimestamp(4).toInstant(),it.getString(3))
        }
        return if(r.local==null) registered else registered+Player(0,r.local,r.hostSeen)
    }
    private fun Room.summary()=buildJsonObject {
        put("roomId",id); put("capacity",capacity)
        put("mode",when { shared -> "LOCAL"; capacity>2 -> "COMPANY"; else -> "SWIPES" })
        if(!shared) { put("code",code); put("inviteUrl","kinozavr://join?code=$code") }
        put("creator",host==user); put("contentType",type); put("packId",pack)
        put("round",round); put("status",status); put("version",version)
    }
    private fun paid(account:Long)=id("SELECT 1 FROM accounts WHERE id=? AND premium",account)!=null
    private fun remaining(account:Long) = id("""SELECT greatest(0,1+legacy_credit+extra-used) FROM joint_sessions_used
        WHERE account_id=? AND day=catalog_today()""",account) ?: 1L

    private fun catalog():JointResult {
        val s=schema(req.type)
        val premium=paid(user)
        val current=own()
        val packs=rows("""SELECT * FROM $s.joint_packs ORDER BY joint_only DESC,editorial_position NULLS LAST,id""") { r ->
            buildJsonObject {
                put("id",r.getLong("id")); put("title",r.getString("title")); put("description",r.getString("description"))
                put("coverUrl","/api/pack-covers/"+r.getString("cover_file"))
                put("premium",r.getBoolean("premium")); put("jointOnly",r.getBoolean("joint_only"))
            }
        }
        return result {
            put("contentType",req.type); put("packs",JsonArray(packs)); put("adsEnabled",!premium)
            put("dailyFreeRounds",1)
            put("sessionsRemaining",if(premium) null else remaining(user))
            put("unlimited",current?.let { paid(it.host) } ?: premium)
            put("room",current?.summary() ?: JsonNull)
        }
    }
    private fun reward():JointResult {
        val event=runCatching { UUID.fromString(req.eventId) }.getOrNull() ?: fail("INVALID_EVENT")
        id("SELECT id FROM accounts WHERE id=? FOR UPDATE",user)
        if(id("SELECT 1 FROM public.streak_rewards WHERE reward_id=?",event)!=null) fail("INVALID_EVENT")
        if(id("SELECT 1 FROM joint_rewards WHERE account_id=? AND event_id=?",user,event)==null) {
            if(paid(user) || remaining(user)>0) fail("REWARD_NOT_NEEDED")
            id("INSERT INTO joint_rewards(account_id,event_id) VALUES(?,?) RETURNING 1",user,event)
            id("UPDATE joint_sessions_used SET extra=extra+1 WHERE account_id=? AND day=catalog_today() RETURNING 1",user)
        }
        return result { put("sessionsRemaining",remaining(user)) }
    }
    private fun pool(type:String,pack:Long?,premium:Boolean,seed:String):List<Long> {
        val s=schema(type)
        if(pack!=null) {
            val locked=rows("SELECT premium FROM $s.joint_packs WHERE id=?",pack){it.getBoolean(1)}.singleOrNull()
                ?: fail("NOT_FOUND")
            if(locked && !premium) fail("PREMIUM_REQUIRED")
        }
        return rows("""WITH candidates AS (
            SELECT coalesce(f.poiskkino_id,-f.id) k,min(f.id) fid
            FROM $s.joint_packs p JOIN $s.pack_films pf ON pf.pack_id=p.id JOIN $s.films f ON f.id=pf.film_id
            WHERE (NOT p.premium OR ?) AND p.id=coalesce(?::bigint,p.id) GROUP BY 1)
            SELECT fid FROM candidates ORDER BY md5(k::text || ?),k LIMIT 40""",premium,pack,seed){it.getLong(1)}
            .ifEmpty { fail("EMPTY_DECK") }
    }
    private fun create():JointResult {
        id("SELECT id FROM accounts WHERE id=? FOR UPDATE",user)
        if(own()!=null) fail("ALREADY_IN_ROOM")
        pool(req.type,req.packId,paid(user),"preview")
        val name=req.localName?.trim()
        if(req.capacity !in 2..8 || name!=null && (req.capacity!=2 || name.length !in 1..32 || name.any { it.isISOControl() })) fail("INVALID_ROOM")
        val alphabet="ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        repeat(8) {
            val code=List(6){alphabet[random.nextInt(alphabet.length)]}.joinToString("")
            val key=id("""INSERT INTO joint_rooms(creator_id,code,content_type,pack_id,capacity,local_name,mode)
                VALUES(?,?,?,?,?,?,?) ON CONFLICT DO NOTHING RETURNING id""",user,code,req.type,req.packId,req.capacity,name,
                if(name!=null) "LOCAL" else if(req.capacity>2) "COMPANY" else "SWIPES")
            if(key!=null) {
                val created=room("id=?",key)!!
                return if(created.shared) start(created) else JointResult(created.summary().toString())
            }
        }
        fail("BUSY")
    }
    private fun join():JointResult {
        val previous=own()
        val target=room("code=?",req.code.trim().uppercase(),false) ?: fail("NOT_FOUND")
        // Lock the old and new room in the same order even for reciprocal invitations.
        val locked=listOfNotNull(previous?.id,target.id).distinct().sorted().associateWith {
            room("id=?",it)
        }
        val current=locked[target.id] ?: fail("NOT_FOUND")
        return start(current,previous?.let { locked[it.id] })
    }

    private fun start(r:Room, previous:Room?=null):JointResult {
        val joining=req.action==JOIN
        val members=players(r)
        if(joining) {
            if(r.shared) fail("NOT_FOUND")
            if(r.host==user) fail("SELF_JOIN")
            if(members.any { it.id==user }) return JointResult(r.summary().toString())
            if(members.size>=r.capacity) fail("FULL")
        } else if(req.action==NEXT) {
            if(user!=r.host) fail("HOST_ONLY")
            if(r.round!=req.round) fail("STALE_ROUND")
            if(r.status!="COMPLETED") fail("NOT_FINISHED")
            if(!r.shared && members.any { it.id!=user && !it.online }) fail("PARTNER_OFFLINE")
        }
        val participants=((members+previous?.let(::players).orEmpty()).map { it.id }+user).filter { it>0 }.distinct()
        val plans=rows("SELECT id,premium FROM accounts WHERE id=ANY(?) ORDER BY id FOR UPDATE",
            db.createArrayOf("bigint",participants.toTypedArray())) { it.getLong(1) to it.getBoolean(2) }.toMap()
        val premium=plans[r.host] ?: fail("NOT_FOUND")
        if(user !in plans) fail("NOT_FOUND")
        if(joining && own()?.id!=previous?.id) fail("BUSY")
        val round=r.round+1
        val seed="${r.id}:$round:"+rows("SELECT catalog_today()"){it.getString(1)}.single()
        val cards=pool(r.type,r.pack,premium,seed)
        if(!premium && remaining(r.host)<=0) fail(if(joining) "PARTNER_LIMIT_REACHED" else "LIMIT_REACHED")
        if(previous!=null) id("DELETE FROM joint_rooms WHERE id=? RETURNING id",previous.id)
        if(joining) {
            if(r.guest==null) id("UPDATE joint_rooms SET guest_id=?,guest_seen=now(),version=version+1 WHERE id=? RETURNING id",user,r.id)
            else {
                id("INSERT INTO joint_guests(account_id,room_id) VALUES(?,?) RETURNING 1",user,r.id)
                id("UPDATE joint_rooms SET last_activity=now(),version=version+1 WHERE id=? RETURNING id",r.id)
            }
            if(members.size+1<r.capacity) return JointResult(room("id=?",r.id)!!.summary().toString())
        }
        if(!premium) id("""INSERT INTO joint_sessions_used(account_id,day,used) VALUES(?,catalog_today(),1)
            ON CONFLICT(account_id,day) DO UPDATE SET used=joint_sessions_used.used+1 RETURNING 1""",r.host)
        id("INSERT INTO joint_decks(room_id,members,seed,round) VALUES(?,?,?,?) RETURNING id",
            r.id,db.createArrayOf("bigint",cards.toTypedArray()),seed,round)
        id("UPDATE joint_rooms SET status='ACTIVE',round=?,version=version+1 WHERE id=? RETURNING id",round,r.id)
        return JointResult(room("id=?",r.id)!!.summary().toString())
    }
    private fun votes(r:Room):List<Ballot> {
        val answers=linkedMapOf<Long,MutableMap<Long,String>>()
        rows("""SELECT f,v.account_id,v.decision FROM joint_decks d
            CROSS JOIN LATERAL unnest(d.members) WITH ORDINALITY AS x(f,pos)
            LEFT JOIN joint_decisions v ON v.room_id=d.room_id AND v.round=d.round AND v.film_id=f
            WHERE d.room_id=? AND d.round=? ORDER BY pos""",r.id,r.round) {
            val ballot=answers.getOrPut(it.getLong(1)) { mutableMapOf() }
            val choice=it.getString(3)
            if(choice!=null) ballot[it.getLong(2)]=choice
        }
        return answers.map { Ballot(it.key,it.value) }
    }

    private fun saveMatch(r:Room,players:List<Player>) {
        val ids=players.map { it.id }.filter { it>0 }.sorted()
        id("""WITH winners AS (
            INSERT INTO public.joint_match_history(account_id,content_type,film_id,matched_at)
            SELECT member,?,?,statement_timestamp() FROM unnest(?::bigint[]) member ORDER BY member
            ON CONFLICT(account_id,content_type,film_id) DO UPDATE SET matched_at=excluded.matched_at
            RETURNING *)
            INSERT INTO public.joint_match_groups(account_id,content_type,film_id,matched_at,partners,local_name)
            SELECT account_id,content_type,film_id,matched_at,array_remove(?::bigint[],account_id),? FROM winners
            ON CONFLICT(account_id,content_type,film_id,partners,local_name)
            DO UPDATE SET matched_at=excluded.matched_at RETURNING 1""",r.type,req.filmId,
            db.createArrayOf("bigint",ids.toTypedArray()),db.createArrayOf("bigint",ids.toTypedArray()),r.local.orEmpty())
    }

    private fun vote(r:Room):JointResult {
        if(r.status=="WAITING") fail("WAITING")
        if(req.round!=r.round) fail("STALE_ROUND")
        if(req.decision !in listOf("WILL_WATCH","WONT_WATCH")) fail("INVALID_DECISION")
        val members=players(r)
        val all=votes(r)
        val actor=if(!r.shared) user else when(req.seat) {
            1 -> r.host
            2 -> 0L // Local guest has no account. Never persist 0 in profile history.
            else -> fail("INVALID_SEAT")
        }
        val old=all.singleOrNull { it.id==req.filmId } ?: fail("CARD_NOT_FOUND")
        if(r.shared && r.status!="COMPLETED" && (actor==r.host)!=all.any { r.host !in it.answers }) {
            if(old.answers[actor]==req.decision) return result { put("filmId",old.id); put("decision",req.decision) }
            fail("WRONG_TURN")
        }
        if(actor in old.answers) {
            if(old.answers[actor]!=req.decision) fail("ALREADY_DECIDED")
            return JointResult(old.json(actor,members,r.shared && r.status!="COMPLETED").toString())
        }
        if(!r.shared && members.any { it.id!=user && !it.online }) fail("PARTNER_OFFLINE")
        id("INSERT INTO joint_decisions(room_id,round,account_id,film_id,decision) VALUES(?,?,?,?,?) RETURNING 1",
            r.id,r.round,actor,req.filmId,req.decision)
        val updated=old.copy(answers=old.answers+(actor to req.decision))
        if(updated.match(r.capacity)) saveMatch(r,members)
        val done=all.sumOf { it.answers.size }+1==all.size*r.capacity
        id("UPDATE joint_rooms SET version=version+1,status=? WHERE id=? RETURNING id",
            if(done) "COMPLETED" else "ACTIVE",r.id)
        return JointResult(updated.json(actor,members,r.shared && !done).toString())
    }

    private fun state(r:Room):JointResult {
        val members=players(r)
        val matches=req.action==MATCHES
        val ads=!paid(user)
        val presence=members.map { listOf(it.name,it.avatar,it.seen.epochSecond,it.online) }.hashCode()
        val all=votes(r)
        val hide=r.shared && r.status!="COMPLETED"
        val actor=if(hide && all.all { user in it.answers }) 0L else user
        val ids=if(!matches) all.map { it.id } else rows("""SELECT DISTINCT film_id FROM joint_decisions
            WHERE room_id=? AND round<=? GROUP BY round,film_id
            HAVING count(*)=? AND bool_and(decision='WILL_WATCH') ORDER BY film_id""",
            r.id,if(hide) r.round-1 else r.round,r.capacity){it.getLong(1)}
        val page=ids.drop(req.offset).take(req.limit)
        // During local handoff actor=0: the guest has no personal library.
        val catalog = schema(r.type)
        val cards = if (page.isEmpty()) emptyList() else rows(
            """SELECT f.*, $catalog.viewer_status(?,f.id,f.poiskkino_id) AS viewer_status,
                      rating.rating AS viewer_rating
               FROM unnest(?::bigint[]) WITH ORDINALITY x(fid,pos)
               JOIN $catalog.films f ON f.id=x.fid
               LEFT JOIN $catalog.film_ratings rating ON rating.film_id=f.id AND rating.account_id=?
               ORDER BY pos""", actor, db.createArrayOf("bigint",page.toTypedArray()), actor
        ) { film(it) }
        val personal=cards.joinToString("-") { "${it.id}.${it.fields.viewerStatus}.${it.fields.viewerRating}" }
        val digest=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(personal.toByteArray()))
        val tag="\"joint-$ads-${r.id}-$user-${r.version}-$presence-${req.offset}-${req.limit}-$digest\""
        if(!matches && req.etag==tag) return JointResult("",tag=tag)
        val body=buildJsonObject {
            r.summary().forEach { (k,v)->put(k,v) }
            put("players",JsonArray(members.map { it.json(user) }))
            if(r.shared) put("activeSeat",if(actor==0L) 2 else 1)
            if(!r.shared && r.capacity==2) members.find { it.id!=user }?.let { put("partner",it.json(user)) }
            put("total",ids.size); put("nextOffset",(req.offset+page.size).takeIf { it<ids.size })
            put("decisions",JsonArray(all.map { it.json(actor,members,hide) }))
            put("matches",JsonArray(all.filter { !hide && it.match(r.capacity) }.map { JsonPrimitive(it.id) }))
            put("showInterstitialOnExit",r.status=="COMPLETED" && ads)
            if(r.status=="COMPLETED") putJsonObject("stats") {
                fun yes(id:Long)=all.count { it.answers[id]=="WILL_WATCH" }
                put("myYes",yes(user)); put("myNo",all.size-yes(user))
                if(r.capacity==2) {
                    val count=yes(members.single { it.id!=user }.id)
                    put("partnerYes",count); put("partnerNo",all.size-count)
                }
                put("yesByPlayer",JsonArray(members.map { JsonPrimitive(yes(it.id)) }))
                put("matches",all.count { it.match(r.capacity) })
            }
        }
        return JointResult(body.toString(),cards,tag.takeUnless { matches })
    }
    fun run():JointResult {
        if(req.action in listOf(CREATE,JOIN)) {
            id("DELETE FROM joint_rooms WHERE greatest(host_seen,guest_seen,last_activity)<=now()-interval '24 hours' RETURNING id")
        }
        when(req.action) {
            CATALOG -> return catalog()
            REWARD -> return reward()
            CREATE -> return create()
            JOIN -> return join()
            else -> Unit
        }
        val r=room("id=?",req.roomId) ?: fail("NOT_FOUND")
        val extra=user!=r.host && user!=r.guest
        if(extra && id("SELECT 1 FROM joint_guests WHERE room_id=? AND account_id=?",r.id,user)==null) fail("NOT_FOUND")
        if(req.action==LEAVE) {
            id("DELETE FROM joint_rooms WHERE id=? RETURNING 1",r.id)
            return JointResult("{}")
        }
        // Membership grants access to the frozen deck. Only a new start checks the plan.
        val seen=if(user==r.host) "host_seen" else if(extra) "last_activity" else "guest_seen"
        if(extra) id("UPDATE joint_guests SET seen=now() WHERE account_id=? AND seen<now()-interval '5 seconds' RETURNING 1",user)
        id("UPDATE joint_rooms SET $seen=now() WHERE id=? AND ($seen IS NULL OR $seen<now()-interval '5 seconds') RETURNING 1",r.id)
        return when(req.action) {
            NEXT -> start(r)
            VOTE -> vote(r)
            STATE,MATCHES -> state(r)
            else -> fail("INVALID_ACTION")
        }
    }
}
