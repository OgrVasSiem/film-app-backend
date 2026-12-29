package catalog.game

import java.util.UUID

interface PosterGame {
    suspend fun posterGame(viewer: Long, action: PosterAction): PosterState
}

sealed interface PosterAction {
    data object Read : PosterAction
    data class Next(val previous: UUID?, val restart: Boolean = false) : PosterAction
    data class Answer(val round: UUID, val choice: Int) : PosterAction
    data class Revive(val eventId: UUID) : PosterAction
}

class GameError(val code: String) : RuntimeException(code)

data class PosterState(
    val state: String,
    val roundId: UUID? = null,
    val choices: List<String> = emptyList(),
    val jpeg: ByteArray? = null,
    val stage: Int = 0,
    val remainingMs: Long = 0,
    val points: Int = 0,
    val correctIndex: Int? = null,
    val selectedIndex: Int? = null,
    val earned: Int = 0,
    val score: Long = 0,
    val bestScore: Long = 0,
    val solved: Int = 0,
    val lives: Int = 3,
    val revived: Boolean = false,
)
