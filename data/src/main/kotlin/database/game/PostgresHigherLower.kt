package database.game

import catalog.game.*
import database.jdbc.exec
import database.jdbc.read
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection
import java.sql.ResultSet
import java.util.UUID
import javax.sql.DataSource

private data class Rated(val key: Long, val title: String, val year: Int?, val path: String, val tenths: Int, val votes: Long) {
    fun card(hidden: Boolean) = RatingMovie(title,year,path,if (hidden) null else tenths / 10.0)
    fun canCompare(other: Rated) = key != other.key && tenths != other.tenths &&
        path != other.path && !title.equals(other.title,ignoreCase=true)
}

private data class Comparison(
    val id: UUID, val first: Rated, val second: Rated, val choice: Direction?,
    val score: Long, val best: Long, val seen: List<Long>, val lives: Int, val revived: Boolean = false
) {
    val answer get() = if (second.tenths > first.tenths) Direction.HIGHER else Direction.LOWER
    fun state() = RatingState(
        when { choice == null -> "PLAYING"; lives == 0 -> "FINISHED"; choice == answer -> "CORRECT"; else -> "WRONG" },
        id, first.card(false), second.card(choice == null), choice, answer.takeIf { choice != null }, score, best, lives, revived
    )
}

internal class PostgresHigherLower(private val source: DataSource) : HigherLowerGame {
    override suspend fun higherLower(viewer: Long, action: RatingAction) = withContext(Dispatchers.IO) {
        source.connection.use { db ->
            db.autoCommit = false
            try {
                // Serialize starts even when this account doesn't have a game row yet.
                if (action != RatingAction.Read) {
                    db.read("SELECT id FROM public.accounts WHERE id=? FOR UPDATE",viewer) { it.getLong(1) }.single()
                }
                val old = db.comparison(viewer)
                val current = when (action) {
                    RatingAction.Read -> old
                    is RatingAction.Next -> {
                        validatePrevious(action.previous, old?.id, action.restart)
                        when {
                            old == null || action.restart -> db.newPair(viewer, old, action.restart)
                            old.choice == null || action.previous == null -> old
                            old.lives == 0 -> db.newPair(viewer, old, true)
                            else -> db.newPair(viewer,old)
                        }
                    }
                    is RatingAction.Answer -> {
                        if (old?.id != action.round) throw GameError("STALE_ROUND")
                        if (old.choice != null) old else {
                            val win = action.choice == old.answer
                            val score = old.score + if (win) 1 else 0
                            old.copy(choice=action.choice,lives=if (win) old.lives else old.lives-1,
                                score=score,best=maxOf(score,old.best))
                        }
                    }
                    is RatingAction.Revive -> {
                        if (old == null || old.lives != 0) throw GameError("REWARD_NOT_NEEDED")
                        if (old.revived) throw GameError("REVIVE_USED")
                        db.consumeRevive(viewer, "HIGHER_LOWER", action.eventId)
                        old.copy(lives = 1, revived = true)
                    }
                }
                if (current != null && current !== old) db.saveComparison(viewer,current)
                db.commit()
                current?.state() ?: RatingState()
            } catch (e: Throwable) {
                db.rollback()
                throw e
            }
        }
    }
}

private fun ResultSet.rated(prefix: String, votes: Long = 0) = Rated(
    getLong(prefix+"key"),getString(prefix+"title"),getObject(prefix+"year",Int::class.javaObjectType),
    getString(prefix+"path"),getInt(prefix+"tenths"),votes
)

private fun Connection.comparison(viewer: Long) =
    read("SELECT * FROM public.higher_lower_game WHERE account_id=?",viewer) { row ->
        Comparison(row.getObject("round_id",UUID::class.java), row.rated("left_"), row.rated("right_"),
            row.getString("choice")?.let(Direction::valueOf),row.getLong("score"),row.getLong("best"),
            (row.getArray("seen").array as Array<*>).map { it as Long },row.getInt("lives"),row.getBoolean("revived"))
    }.singleOrNull()

private fun Connection.newPair(viewer: Long, old: Comparison?, restart: Boolean = false): Comparison {
    val shuffled = read("""SELECT DISTINCT ON (coalesce(f.poiskkino_id,-f.id))
            coalesce(f.poiskkino_id,-f.id) AS key,trim(f.title) AS title,f.release_year AS year,
            f.poster_url AS path,round(f.rating_kp::numeric * 10)::int AS tenths,coalesce(f.votes_kp,0) AS votes
        FROM public.films f JOIN public.media_assets m ON m.path=f.poster_url
        WHERE f.rating_kp BETWEEN 0.1 AND 10 AND trim(f.title)<>'' AND f.poster_url LIKE '/api/posters/%'
          AND EXISTS (SELECT FROM public.pack_films pf JOIN public.visible_film_packs p ON p.id=pf.pack_id
                      JOIN public.accounts a ON a.id=? WHERE pf.film_id=f.id AND (NOT p.premium OR a.premium))
        ORDER BY coalesce(f.poiskkino_id,-f.id), f.id""",viewer) { it.rated("",it.getLong("votes")) }.popularShuffle { it.votes }
    // Prefer two fresh films. Small catalogs may only have one comparable pair.
    val pool = if (restart && old != null) shuffled.sortedBy {
        when (it.key) {
            old.second.key -> 2
            old.first.key -> 1
            else -> 0
        }
    } else shuffled
    // A miss costs a life but keeps the run (score and seen) alive while lives remain.
    val continuing = old?.takeUnless { restart }?.takeIf { it.lives > 0 }
    val win = continuing?.takeIf { it.choice == it.answer }
    val carried = win?.second?.takeIf { card -> pool.any { it.key == card.key && it.path == card.path } }
    val left = carried?.takeIf { pool.any(it::canCompare) }
        ?: pool.firstOrNull { movie -> pool.any(movie::canCompare) }
        ?: throw GameError("NOT_ENOUGH_MOVIES")
    val candidates = pool.filter(left::canCompare)
    val used = continuing?.seen.orEmpty().toSet() + left.key
    // Prefer unseen titles. If none are comparable, avoid immediately reversing the last pair.
    val fresh = candidates.firstOrNull { it.key !in used }
    val right = fresh ?: candidates.firstOrNull { it.key != old?.first?.key } ?: candidates.first()
    val seen = if (fresh == null) listOf(left.key,right.key) else used.toList()+right.key
    return Comparison(UUID.randomUUID(),left,right,null,continuing?.score ?: 0,old?.best ?: 0,seen,
        if (restart) 3 else old?.lives ?: 3, continuing?.revived ?: false)
}

private fun Connection.saveComparison(viewer: Long, pair: Comparison) {
    val a = pair.first
    val b = pair.second
    exec("""INSERT INTO public.higher_lower_game
        (account_id,round_id,left_key,left_title,left_year,left_path,left_tenths,
         right_key,right_title,right_year,right_path,right_tenths,choice,score,best,seen,lives,revived)
        VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
        ON CONFLICT(account_id) DO UPDATE SET
          round_id=excluded.round_id, left_key=excluded.left_key,left_title=excluded.left_title,
          left_year=excluded.left_year,left_path=excluded.left_path,left_tenths=excluded.left_tenths,
          right_key=excluded.right_key,right_title=excluded.right_title,right_year=excluded.right_year,
          right_path=excluded.right_path,right_tenths=excluded.right_tenths,
          choice=excluded.choice,score=excluded.score,best=excluded.best,seen=excluded.seen,lives=excluded.lives,
          revived=excluded.revived""",
        viewer,pair.id,a.key,a.title,a.year,a.path,a.tenths,b.key,b.title,b.year,b.path,b.tenths,
        pair.choice?.name,pair.score,pair.best,createArrayOf("bigint",pair.seen.toTypedArray()),pair.lives,pair.revived)
}
