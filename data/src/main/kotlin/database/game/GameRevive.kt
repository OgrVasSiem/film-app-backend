package database.game

import catalog.game.GameError
import database.jdbc.read
import java.sql.Connection
import java.util.UUID

// A rewarded-ad event restores a life only once across all games; premium revives for free.
internal fun Connection.consumeRevive(viewer: Long, game: String, eventId: UUID) {
    val premium = read("SELECT premium FROM public.accounts WHERE id=?", viewer) { it.getBoolean(1) }.single()
    if (premium) return
    if (read("SELECT 1 FROM public.streak_rewards WHERE reward_id=?", eventId) { true }.isNotEmpty())
        throw GameError("INVALID_EVENT")
    val accepted = read(
        "INSERT INTO public.game_revives(event_id,account_id,game) VALUES(?,?,?) ON CONFLICT DO NOTHING RETURNING 1",
        eventId, viewer, game
    ) { true }
    if (accepted.isEmpty()) throw GameError("INVALID_EVENT")
}
