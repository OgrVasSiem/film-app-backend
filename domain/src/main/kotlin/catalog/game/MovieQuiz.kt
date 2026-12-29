package catalog.game

import java.util.UUID

enum class Quiz { HINTS }

sealed interface QuizAction {
    data object Read : QuizAction
    data class Next(val previous: UUID?, val restart: Boolean = false) : QuizAction
    data class Answer(val round: UUID, val index: Int) : QuizAction
    data class Revive(val eventId: UUID) : QuizAction
}

interface MovieQuiz {
    suspend fun quiz(viewer: Long, game: Quiz, action: QuizAction): QuizState
}

data class QuizState(
    val state: String = "IDLE",
    val roundId: UUID? = null,
    val questionType: String? = null,
    val prompt: String? = null,
    val hints: List<String> = emptyList(),
    val choices: List<String> = emptyList(),
    val stage: Int = 0,
    val remainingMs: Long = 0,
    val points: Int = 0,
    val correctIndex: Int? = null,
    val selectedIndex: Int? = null,
    val earned: Int = 0,
    val score: Long = 0,
    val bestScore: Long = 0,
    val lives: Int = 3,
    val solved: Int = 0,
    val roundMs: Long = 30000,
    val revived: Boolean = false
)
