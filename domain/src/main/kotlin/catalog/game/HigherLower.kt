package catalog.game

import java.util.UUID

interface HigherLowerGame {
    suspend fun higherLower(viewer: Long, action: RatingAction): RatingState
}

enum class Direction { HIGHER, LOWER }

sealed interface RatingAction {
    data object Read : RatingAction
    data class Next(val previous: UUID?, val restart: Boolean = false) : RatingAction
    data class Answer(val round: UUID, val choice: Direction) : RatingAction
    data class Revive(val eventId: UUID) : RatingAction
}

data class RatingMovie(val title: String, val year: Int?, val posterPath: String, val rating: Double?)

data class RatingState(
    val state: String = "IDLE",
    val roundId: UUID? = null,
    val first: RatingMovie? = null,
    val second: RatingMovie? = null,
    val choice: Direction? = null,
    val correctChoice: Direction? = null,
    val score: Long = 0,
    val bestScore: Long = 0,
    val lives: Int = 3,
    val revived: Boolean = false
)
