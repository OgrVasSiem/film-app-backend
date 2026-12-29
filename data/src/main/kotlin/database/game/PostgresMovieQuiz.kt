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

private const val BASE_ROUND_MS = 30000L
private const val MIN_ROUND_MS = 10000L

// Every 5 correct answers shorten the round by 5s, down to 10s; hints stay 5 equal stages.
private fun quizRoundMs(solved: Int): Long =
    (BASE_ROUND_MS - 5000L * (solved / 5)).coerceAtLeast(MIN_ROUND_MS)

private data class QuizRound(
    val id: UUID, val game: Quiz, val question: Question, val deadline: Long,
    val seen: List<Long>, val score: Long, val best: Long,
    val selected: Int? = null, val earned: Int = 0,
    val lives: Int = 3, val solved: Int = 0, val roundMs: Long = BASE_ROUND_MS,
    val outcome: String = "PLAYING", val revived: Boolean = false
) {
    private fun baseState(now: Long) =
        if (outcome == "PLAYING" && now >= deadline) "TIMEOUT" else outcome

    private fun status(now: Long) = if (lives == 0) "FINISHED" else baseState(now)

    fun view(now: Long): QuizState {
        val state = status(now)
        val active = state == "PLAYING"
        val stage = if (active) stageAt(roundMs + now - deadline, roundMs / 5, roundMs) else 0
        return QuizState(
            state, id, question.type, question.prompt,
            if (active) question.hints.take(stage) else question.hints, question.choices,
            stage, if (active) (deadline - now).coerceAtLeast(0) else 0,
            if (active) (6 - stage) * 20 else 0,
            question.correct.takeUnless { active }, selected, earned, score, best,
            lives, solved, roundMs, revived
        )
    }

    fun answer(index: Int, now: Long): QuizRound {
        require(index in question.choices.indices)
        if (status(now) != "PLAYING") return this
        val win = index == question.correct
        val gain = if (win) view(now).points else 0
        return copy(selected = index, earned = gain,
            outcome = if (win) "CORRECT" else "WRONG",
            lives = if (win) lives else lives - 1,
            solved = if (win) solved + 1 else solved,
            score = score + gain, best = maxOf(best, score + gain))
    }
}

internal class PostgresMovieQuiz(private val source: DataSource) : MovieQuiz {
    override suspend fun quiz(viewer: Long, game: Quiz, action: QuizAction) = withContext(Dispatchers.IO) {
        source.connection.use { db ->
            db.autoCommit = false
            try {
                if (action != QuizAction.Read) {
                    db.read("SELECT id FROM public.accounts WHERE id=? FOR UPDATE",viewer) { it.getLong(1) }.single()
                }
                val loaded = db.loadQuiz(viewer, game)
                val now = System.currentTimeMillis()
                // Consume a timeout exactly once: persist it and drop a life.
                val old = loaded?.let {
                    if (it.outcome == "PLAYING" && now >= it.deadline) it.copy(outcome = "TIMEOUT", lives = it.lives - 1)
                    else it
                }
                val current = when (action) {
                    QuizAction.Read -> old
                    is QuizAction.Answer -> {
                        if (action.round != old?.id) throw GameError("STALE_ROUND")
                        old.answer(action.index, now)
                    }
                    is QuizAction.Revive -> {
                        if (old == null || old.lives != 0) throw GameError("REWARD_NOT_NEEDED")
                        if (old.revived) throw GameError("REVIVE_USED")
                        db.consumeRevive(viewer, game.name, action.eventId)
                        old.copy(lives = 1, revived = true)
                    }
                    is QuizAction.Next -> {
                        validatePrevious(action.previous, old?.id, action.restart)
                        val state = old?.view(now)?.state
                        when {
                            !action.restart && old != null && (action.previous == null || state == "PLAYING") -> old
                            else -> {
                                val fresh = action.restart || old == null || old.lives == 0
                                val continuing = old?.takeUnless { fresh }?.takeIf { it.outcome != "PLAYING" }
                                val solved = continuing?.solved ?: 0
                                val roundMs = quizRoundMs(solved)
                                val (q, seen) = buildQuizQuestion(db.quizFilms(viewer), continuing?.seen.orEmpty())
                                QuizRound(UUID.randomUUID(), game, q, System.currentTimeMillis() + roundMs,
                                    seen, continuing?.score ?: 0, old?.best ?: 0,
                                    lives = continuing?.lives ?: 3, solved = solved, roundMs = roundMs,
                                    revived = continuing?.revived ?: false)
                            }
                        }
                    }
                }
                if (current != null && current !== loaded) db.saveQuiz(viewer,current)
                db.commit()
                current?.view(System.currentTimeMillis()) ?: QuizState()
            } catch (e: Throwable) {
                db.rollback()
                throw e
            }
        }
    }
}

private fun ResultSet.strings(column: String) =
    (getArray(column).array as Array<*>).filterIsInstance<String>().filter { it.isNotBlank() }

private fun Connection.quizFilms(viewer: Long) =
    read("""SELECT DISTINCT ON (coalesce(f.poiskkino_id,-f.id))
        coalesce(f.poiskkino_id,-f.id) AS key, trim(f.title) AS title, f.release_year,
        f.director,f.actors,f.genres,f.description, coalesce(f.votes_kp,0) AS votes
        FROM public.films f WHERE trim(f.title)<>''
        AND EXISTS (SELECT FROM public.pack_films pf JOIN public.visible_film_packs p ON p.id=pf.pack_id
            JOIN public.accounts a ON a.id=? WHERE pf.film_id=f.id AND (NOT p.premium OR a.premium))
        ORDER BY coalesce(f.poiskkino_id,-f.id),f.id""",viewer) { row ->
        QuizFilm(row.getLong("key"),row.getString("title"),row.getObject("release_year",Int::class.javaObjectType),
            row.getString("director").orEmpty(),row.strings("actors"),row.strings("genres"),
            row.getString("description").orEmpty(),row.getLong("votes"))
    }

private fun Connection.loadQuiz(viewer: Long, game: Quiz) =
    read("SELECT * FROM public.movie_quizzes WHERE account_id=? AND game=?",viewer,game.name) { row ->
        val question = Question(row.getString("question_type"),row.getString("prompt"),
            row.strings("hints"),row.strings("choices"),row.getInt("correct"))
        QuizRound(row.getObject("round_id",UUID::class.java),game,question,row.getLong("deadline_ms"),
            (row.getArray("seen").array as Array<*>).map { it as Long },row.getLong("score"),row.getLong("best"),
            row.getObject("selected",Int::class.javaObjectType),row.getInt("earned"),
            row.getInt("lives"),row.getInt("solved"),row.getLong("round_ms"),row.getString("outcome"),
            row.getBoolean("revived"))
    }.singleOrNull()

private fun Connection.saveQuiz(viewer: Long, round: QuizRound) {
    val q = round.question
    exec("""INSERT INTO public.movie_quizzes
        (account_id,game,round_id,deadline_ms,question_type,prompt,hints,choices,correct,selected,earned,score,best,seen,lives,solved,round_ms,outcome,revived)
        VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
        ON CONFLICT(account_id,game) DO UPDATE SET
        round_id=excluded.round_id,deadline_ms=excluded.deadline_ms,question_type=excluded.question_type,
        prompt=excluded.prompt,hints=excluded.hints,choices=excluded.choices,correct=excluded.correct,
        selected=excluded.selected,earned=excluded.earned,score=excluded.score,best=excluded.best,seen=excluded.seen,
        lives=excluded.lives,solved=excluded.solved,round_ms=excluded.round_ms,outcome=excluded.outcome,revived=excluded.revived""",
        viewer,round.game.name,round.id,round.deadline,q.type,q.prompt,createArrayOf("text",q.hints.toTypedArray()),
        createArrayOf("text",q.choices.toTypedArray()),q.correct,round.selected,round.earned,round.score,round.best,
        createArrayOf("bigint",round.seen.toTypedArray()),round.lives,round.solved,round.roundMs,round.outcome,round.revived)
}
