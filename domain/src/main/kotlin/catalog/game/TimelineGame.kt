package catalog.game

import java.util.UUID

interface TimelineGame {
    suspend fun timeline(viewer: Long, action: TimelineAction): TimelineState
}

sealed interface TimelineAction {
    data object Read : TimelineAction
    data class Next(val previous: UUID?, val restart: Boolean = false) : TimelineAction
    data class Answer(val round: UUID, val gap: Int) : TimelineAction
    data class Revive(val eventId: UUID) : TimelineAction
}

data class TimelineCard(val title: String, val posterPath: String, val year: Int?)

data class TimelineState(
    val state: String = "IDLE",
    val roundId: UUID? = null,
    val timeline: List<TimelineCard> = emptyList(),
    val movie: TimelineCard? = null,
    val selectedGap: Int? = null,
    val correctGap: Int? = null,
    val mistakes: Int = 0,
    val score: Int = 0,
    val bestScore: Int = 0,
    val revived: Boolean = false
)
