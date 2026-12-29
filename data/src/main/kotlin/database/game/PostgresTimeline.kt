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

private data class Entry(val title: String, val path: String, val year: Int) {
    fun card(reveal: Boolean) = TimelineCard(title, path, year.takeIf { reveal })
}

// The first two cards are anchors. The cursor always points to the current question,
// even when the player has answered and the movie is already in the visible row.
private data class Timeline(
    val deck: List<Entry>, val best: Int, val id: UUID = UUID.randomUUID(),
    val cursor: Int = 2, val selected: Int? = null, val mistakes: Int = 0,
    val revived: Boolean = false
) {
    private val movie get() = deck[cursor]
    private val gap get() = deck.take(cursor).count { it.year < movie.year }
    private val visible get() = cursor + if (selected == null) 0 else 1
    private val score get() = visible - 2 - mistakes
    val over get() = mistakes == 3 || visible == deck.size

    fun answer(index: Int): Timeline {
        if (selected != null) return this
        if (index !in 0..cursor) throw GameError("INVALID_GAP")
        val result = copy(selected = index, mistakes = mistakes + if (index == gap) 0 else 1)
        return result.copy(best = maxOf(best, result.score))
    }

    fun view(): TimelineState {
        val state = when {
            selected == null -> "PLAYING"
            mistakes == 3 -> "FINISHED"
            over -> "EXHAUSTED"
            selected == gap -> "CORRECT"
            else -> "WRONG"
        }
        return TimelineState(state, id, deck.take(visible).sortedBy { it.year }.map { it.card(true) },
            movie.card(selected != null), selected, if (selected == null) null else gap,
            mistakes, score, best, revived)
    }
}

internal class PostgresTimeline(private val source: DataSource) : TimelineGame {
    override suspend fun timeline(viewer: Long, action: TimelineAction) = withContext(Dispatchers.IO) {
        source.connection.use { db ->
            db.autoCommit = false
            try {
                if (action != TimelineAction.Read) {
                    db.read("SELECT id FROM public.accounts WHERE id=? FOR UPDATE", viewer) { it.getLong(1) }.single()
                }
                val old = db.loadTimeline(viewer)
                val current = when (action) {
                    TimelineAction.Read -> old
                    is TimelineAction.Answer -> {
                        if (old?.id != action.round) throw GameError("STALE_ROUND")
                        old.answer(action.gap)
                    }
                    is TimelineAction.Revive -> {
                        if (old == null || old.mistakes != 3) throw GameError("REWARD_NOT_NEEDED")
                        if (old.revived) throw GameError("REVIVE_USED")
                        db.consumeRevive(viewer, "TIMELINE", action.eventId)
                        old.copy(mistakes = 2, revived = true)
                    }
                    is TimelineAction.Next -> {
                        validatePrevious(action.previous, old?.id, action.restart)
                        when {
                            !action.restart && old != null && (action.previous == null || old.selected == null) -> old
                            action.restart || old == null || old.over -> Timeline(db.timelineDeck(viewer), old?.best ?: 0)
                            else -> old.copy(id = UUID.randomUUID(), cursor = old.cursor + 1, selected = null)
                        }
                    }
                }
                if (current != null && current !== old) {
                    if (old == null || old.deck !== current.deck) db.startTimeline(viewer, current)
                    else db.exec("""UPDATE public.timeline_game SET round_id=?, cursor_index=?,
                        selected_gap=?, mistakes=?, best=?, revived=? WHERE account_id=?""",
                        current.id, current.cursor, current.selected, current.mistakes, current.best, current.revived, viewer)
                }
                db.commit()
                current?.view() ?: TimelineState()
            } catch (e: Throwable) {
                db.rollback()
                throw e
            }
        }
    }
}

private fun Connection.timelineDeck(viewer: Long): List<Entry> {
    val films = read("""SELECT DISTINCT ON (coalesce(f.poiskkino_id,-f.id))
            trim(f.title),f.poster_url,f.release_year,coalesce(f.votes_kp,0)
        FROM public.films f JOIN public.media_assets m ON m.path=f.poster_url
        WHERE f.release_year IS NOT NULL AND trim(f.title)<>'' AND f.poster_url LIKE '/api/posters/%'
          AND EXISTS (SELECT FROM public.pack_films pf JOIN public.visible_film_packs p ON p.id=pf.pack_id
                      JOIN public.accounts a ON a.id=? WHERE pf.film_id=f.id AND (NOT p.premium OR a.premium))
        ORDER BY coalesce(f.poiskkino_id,-f.id), f.id""", viewer) {
        Entry(it.getString(1), it.getString(2), it.getInt(3)) to it.getLong(4)
    }
    val deck = films.popularShuffle { it.second }.map { it.first }.distinctBy { it.year }.shuffled()
    if (deck.size < 3) throw GameError("NOT_ENOUGH_MOVIES")
    return deck
}

private fun ResultSet.valuesOf(name: String) = getArray(name).array as Array<*>

private fun Connection.loadTimeline(viewer: Long) =
    read("SELECT * FROM public.timeline_game WHERE account_id=?", viewer) { row ->
        val titles = row.valuesOf("titles")
        val paths = row.valuesOf("paths")
        val years = row.valuesOf("years")
        val deck = years.indices.map { Entry(titles[it] as String, paths[it] as String, years[it] as Int) }
        Timeline(deck, row.getInt("best"), row.getObject("round_id", UUID::class.java),
            row.getInt("cursor_index"), row.getObject("selected_gap", Int::class.javaObjectType),
            row.getInt("mistakes"), row.getBoolean("revived"))
    }.singleOrNull()

private fun Connection.startTimeline(viewer: Long, game: Timeline) {
    exec("""INSERT INTO public.timeline_game
        (account_id,round_id,titles,paths,years,cursor_index,selected_gap,mistakes,best,revived)
        VALUES(?,?,?,?,?,2,NULL,0,?,false)
        ON CONFLICT(account_id) DO UPDATE SET round_id=excluded.round_id, titles=excluded.titles,
        paths=excluded.paths, years=excluded.years, cursor_index=2, selected_gap=NULL, mistakes=0, revived=false""",
        viewer, game.id, createArrayOf("text", game.deck.map { it.title }.toTypedArray()),
        createArrayOf("text", game.deck.map { it.path }.toTypedArray()),
        createArrayOf("integer", game.deck.map { it.year }.toTypedArray()), game.best)
}
