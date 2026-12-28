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

private const val ROUND_MS = 30000L
private const val HINT_STEP_MS = 6000L

private data class QuizRound(
    val id: UUID, val game: Quiz, val question: Question, val deadline: Long,
    val seen: List<Long>, val score: Long, val best: Long,
    val selected: Int? = null, val earned: Int = 0
) {
    private fun status(now: Long) = when {
        selected != null -> if (selected == question.correct) "CORRECT" else "WRONG"
        now >= deadline -> "TIMEOUT"
        else -> "PLAYING"
    }

    fun view(now: Long): QuizState {
        val state = status(now)
        val active = state == "PLAYING"
        val stage = if (active) stageAt(ROUND_MS + now - deadline, HINT_STEP_MS, ROUND_MS) else 0
        return QuizState(
            state, id, question.type, question.prompt,
            if (active) question.hints.take(stage) else question.hints, question.choices,
            stage, if (active) (deadline - now).coerceAtLeast(0) else 0,
            if (active) (6 - stage) * 20 else 0,
            question.correct.takeUnless { active }, selected, earned, score, best
        )
    }

    fun answer(index: Int, now: Long): QuizRound {
        require(index in question.choices.indices)
        if (status(now) != "PLAYING") return this
        val gain = if (index == question.correct) view(now).points else 0
        return copy(selected = index, earned = gain, score = score + gain, best = maxOf(best, score + gain))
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
                val old = db.loadQuiz(viewer, game)
                val now = System.currentTimeMillis()
                val current = when (action) {
                    QuizAction.Read -> old
                    is QuizAction.Answer -> {
                        if (action.round != old?.id) throw GameError("STALE_ROUND")
                        old.answer(action.index, now)
                    }
                    is QuizAction.Next -> {
                        validatePrevious(action.previous, old?.id, action.restart)
                        val state = old?.view(now)?.state
                        when {
                            !action.restart && old != null && (action.previous == null || state == "PLAYING") -> old
                            else -> {
                                val prior = old?.takeIf { state == "CORRECT" && !action.restart }
                                val (q, seen) = buildQuizQuestion(db.quizFilms(viewer), prior?.seen.orEmpty())
                                QuizRound(UUID.randomUUID(), game, q, System.currentTimeMillis() + ROUND_MS,
                                    seen, prior?.score ?: 0, old?.best ?: 0)
                            }
                        }
                    }
                }
                if (current != null && current !== old) db.saveQuiz(viewer,current)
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
            row.getObject("selected",Int::class.javaObjectType),row.getInt("earned"))
    }.singleOrNull()

private fun Connection.saveQuiz(viewer: Long, round: QuizRound) {
    val q = round.question
    exec("""INSERT INTO public.movie_quizzes
        (account_id,game,round_id,deadline_ms,question_type,prompt,hints,choices,correct,selected,earned,score,best,seen)
        VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
        ON CONFLICT(account_id,game) DO UPDATE SET
        round_id=excluded.round_id,deadline_ms=excluded.deadline_ms,question_type=excluded.question_type,
        prompt=excluded.prompt,hints=excluded.hints,choices=excluded.choices,correct=excluded.correct,
        selected=excluded.selected,earned=excluded.earned,score=excluded.score,best=excluded.best,seen=excluded.seen""",
        viewer,round.game.name,round.id,round.deadline,q.type,q.prompt,createArrayOf("text",q.hints.toTypedArray()),
        createArrayOf("text",q.choices.toTypedArray()),q.correct,round.selected,round.earned,round.score,round.best,
        createArrayOf("bigint",round.seen.toTypedArray()))
}
