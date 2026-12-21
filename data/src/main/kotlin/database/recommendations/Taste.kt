package database.recommendations

import java.sql.ResultSet
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tanh

// Общая вкусовая модель «Что смотрим вечером?» и колоды «Для вас»: сходство карточек,
// предпочтение по мнениям и априорное качество по рейтингу КП с уверенностью по голосам.

internal fun ResultSet.words(column: String) =
    (getArray(column).array as Array<*>).map { it.toString().lowercase().trim() }.toSet()

internal fun ResultSet.directorSet(): Set<String> =
    getString("director").orEmpty().split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

internal fun similarity(a: EveningCard, b: EveningCard): Double {
    val genre = a.genres.count { it in b.genres }.toDouble() / maxOf(1, a.genres.size, b.genres.size)
    val director = if (a.directors.any { it in b.directors }) 0.3 else 0.0
    val actor = if (a.actors.any { it in b.actors }) 0.2 else 0.0
    val year = if (a.year != null && b.year != null) 0.1 / (1 + abs(a.year - b.year) / 5.0) else 0.0
    return 0.4 * genre + director + actor + if (genre + director + actor > 0) year else 0.0
}

internal fun preference(card: EveningCard, opinions: List<Opinion>): Pair<Double, Long?> {
    var strongest = 0.0
    var reason: Long? = null
    var total = 0.0
    for ((other, signal) in opinions) {
        if (other.key == card.key) continue
        val match = signal * similarity(card, other)
        total += match
        if (match > strongest) {
            strongest = match
            reason = other.id
        }
    }
    val scaled = tanh(total / sqrt(maxOf(1, opinions.size).toDouble()))
    return (0.5 + scaled * 0.5) to reason.takeIf { total > 0 }
}

internal fun quality(card: EveningCard): Double {
    val confidence = card.votes / (card.votes + 1000.0)
    return (0.6 + confidence * (card.rating / 10 - 0.6)).coerceIn(0.0, 1.0)
}
