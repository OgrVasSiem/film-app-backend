package database.game

import catalog.game.*
import database.jdbc.exec
import database.jdbc.read
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection
import java.util.UUID
import javax.sql.DataSource
import kotlin.math.abs

internal class PostgresPosterGame(private val source: DataSource) : PosterGame {
    override suspend fun posterGame(viewer: Long, action: PosterAction) = withContext(Dispatchers.IO) {
        source.connection.use { db ->
            db.autoCommit = false
            try {
                val state = db.play(viewer, action)
                db.commit()
                state
            } catch (e: Throwable) {
                db.rollback()
                throw e
            }
        }
    }
}

private data class Round(
    val id: UUID, val path: String, val choices: List<String>, val correct: Int,
    val started: Long, val seen: List<Long>, val outcome: String = "PLAYING",
    val selected: Int? = null, val earned: Int = 0, val score: Long = 0,
    val best: Long = 0, val solved: Int = 0, val lives: Int = 3, val revived: Boolean = false
)

private fun Connection.nowMs() =
    read("SELECT floor(extract(epoch FROM clock_timestamp())*1000)::bigint") { it.getLong(1) }.single()

private fun Connection.load(viewer: Long) =
    read("SELECT * FROM public.poster_game WHERE account_id=?", viewer) { r ->
        Round(r.getObject("round_id", UUID::class.java), r.getString("poster_path"),
            (r.getArray("choices").array as Array<*>).map { it.toString() }, r.getInt("correct"),
            r.getLong("started_ms"), (r.getArray("seen").array as Array<*>).map { it as Long },
            r.getString("outcome"), r.getObject("selected")?.let { (it as Number).toInt() },
            r.getInt("awarded"), r.getLong("score"), r.getLong("best"), r.getInt("solved"), r.getInt("lives"),
            r.getBoolean("revived"))
    }.singleOrNull()

private fun Connection.save(viewer: Long, r: Round) {
    exec("""INSERT INTO public.poster_game
        (account_id,round_id,poster_path,choices,correct,started_ms,outcome,selected,awarded,score,best,solved,seen,lives,revived)
        VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
        ON CONFLICT(account_id) DO UPDATE SET
        round_id=excluded.round_id,poster_path=excluded.poster_path,choices=excluded.choices,
        correct=excluded.correct,started_ms=excluded.started_ms,outcome=excluded.outcome,
        selected=excluded.selected,awarded=excluded.awarded,score=excluded.score,
        best=excluded.best,solved=excluded.solved,seen=excluded.seen,lives=excluded.lives,revived=excluded.revived""",
        viewer,r.id,r.path,createArrayOf("text",r.choices.toTypedArray()),r.correct,r.started,
        r.outcome,r.selected,r.earned,r.score,r.best,r.solved,createArrayOf("bigint",r.seen.toTypedArray()),r.lives,r.revived)
}

private data class Movie(val key: Long, val title: String, val path: String, val year: Int, val genres: Set<String>, val votes: Long)

private fun Connection.picture(path: String, stage: Int) =
    read("SELECT data FROM public.media_assets WHERE path=?",path) { it.getBytes(1) }
        .singleOrNull()?.let { posterJpeg(it,stage) }

private fun Connection.newRound(viewer: Long, previous: Round?, restart: Boolean): Pair<Round, ByteArray> {
    val movies = read("""SELECT DISTINCT ON (coalesce(f.poiskkino_id,-f.id))
        coalesce(f.poiskkino_id,-f.id), trim(f.title), f.poster_url, f.release_year, f.genres, coalesce(f.votes_kp,0)
        FROM public.films f JOIN public.media_assets m ON m.path=f.poster_url
        WHERE m.mime_type IN ('image/jpeg','image/png') AND trim(f.title)<>''
          AND EXISTS (SELECT FROM public.pack_films pf JOIN public.visible_film_packs p ON p.id=pf.pack_id
                      JOIN public.accounts a ON a.id=? WHERE pf.film_id=f.id AND (NOT p.premium OR a.premium))
        ORDER BY coalesce(f.poiskkino_id,-f.id), f.id""",viewer) {
        Movie(it.getLong(1),it.getString(2),it.getString(3),it.getInt(4),
            (it.getArray(5).array as Array<*>).map { g -> g.toString().lowercase() }.toSet(),it.getLong(6))
    }.distinctBy { it.title.lowercase().replace('ё','е').replace(Regex("\\s+")," ") }.distinctBy { it.path }
    if (movies.size < 4) throw GameError("NOT_ENOUGH_MOVIES")
    // A miss costs a life but keeps the run (score, solved, seen) alive while lives remain.
    val fresh = restart || previous == null || previous.lives == 0
    val continuing = previous?.takeUnless { fresh }?.takeIf { it.outcome != "PLAYING" }
    val seen = continuing?.seen.orEmpty()
    val last = seen.lastOrNull()
    val used = seen.toHashSet()
    val candidates = movies.popularShuffle { it.votes }.filter { it.key != last }.sortedBy { it.key in used }
    for (movie in candidates) {
        val image = picture(movie.path,1) ?: continue
        val others = movies.filter { it != movie }.shuffled().sortedByDescending {
            it.genres.intersect(movie.genres).size + if (abs(it.year-movie.year)<=7) 1 else 0
        }
        val choices = (others.take(2) + others.drop(2).random() + movie).shuffled()
        val round = Round(UUID.randomUUID(),movie.path,choices.map { it.title },choices.indexOf(movie),
            nowMs(), if (movie.key in used) listOf(movie.key) else seen+movie.key,
            score=continuing?.score ?: 0, solved=continuing?.solved ?: 0, best=previous?.best ?: 0,
            lives=continuing?.lives ?: 3, revived=continuing?.revived ?: false)
        return round to image
    }
    throw GameError("NOT_ENOUGH_MOVIES")
}

internal fun stageAt(elapsed: Long, step: Long = 3000, total: Long = 15000): Int =
    if (elapsed >= total) 0 else 1 + (elapsed.coerceAtLeast(0)/step).toInt()

private fun Connection.play(viewer: Long, action: PosterAction): PosterState {
    // Serialize concurrent taps and simultaneous starts from multiple devices.
    read("SELECT id FROM public.accounts WHERE id=? FOR UPDATE",viewer) { it.getLong(1) }.single()
    val prev = load(viewer)
    val now = nowMs()
    if (action is PosterAction.Answer && action.round != prev?.id) throw GameError("STALE_ROUND")
    if (action is PosterAction.Next) validatePrevious(action.previous, prev?.id, action.restart)
    if (action is PosterAction.Revive && (prev == null || prev.lives != 0)) throw GameError("REWARD_NOT_NEEDED")
    if (action is PosterAction.Revive && prev!!.revived) throw GameError("REVIVE_USED")
    var image: ByteArray? = null
    var r = when {
        action is PosterAction.Revive -> {
            consumeRevive(viewer, "POSTER", action.eventId)
            prev!!.copy(lives = 1, revived = true)
        }
        action is PosterAction.Next && (action.restart || prev == null ||
            (prev.outcome != "PLAYING" && action.previous == prev.id)) -> {
            val (next, first) = newRound(viewer, prev, action.restart)
            image = first
            next
        }
        else -> prev ?: return PosterState("IDLE")
    }

    val elapsed = (now-r.started).coerceAtLeast(0)
    val stage = stageAt(elapsed)
    if (r.outcome == "PLAYING") {
        if (stage == 0) r = r.copy(outcome="TIMEOUT", lives=r.lives-1)
        else if (action is PosterAction.Answer) {
            val win = action.choice == r.correct
            val earned = if (win) (6-stage)*20 else 0
            r = r.copy(outcome=if (win) "CORRECT" else "WRONG", selected=action.choice,
                earned=earned,score=r.score+earned,best=maxOf(r.best,r.score+earned),
                solved=r.solved+if (win) 1 else 0, lives=if (win) r.lives else r.lives-1)
        }
    }
    val playing = r.outcome=="PLAYING"
    if (image == null) image = picture(r.path,if (playing) stage else 0)
    if (playing && image == null) r = r.copy(outcome="VOID")
    if (r!=prev) save(viewer,r)
    val active = r.outcome=="PLAYING"
    val state = if (r.lives==0) "FINISHED" else r.outcome
    return PosterState(state,r.id,r.choices,image,
        if (active) stage else 0,if (active) 15000-elapsed else 0,
        if (active) (6-stage)*20 else 0,r.correct.takeUnless { active },r.selected,r.earned,r.score,r.best,r.solved,r.lives,r.revived)
}
