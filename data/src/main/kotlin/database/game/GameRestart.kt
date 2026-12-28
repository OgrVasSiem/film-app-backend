package database.game

import catalog.game.GameError
import java.util.UUID

// Called under the account lock, before drawing any cards or modifying the game.
internal fun validatePrevious(previous: UUID?, current: UUID?, restart: Boolean) {
    if (previous == null && restart || previous != null && previous != current) {
        throw GameError("STALE_ROUND")
    }
}
