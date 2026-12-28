package database.game

import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

// Weighted sampling without replacement (key = U^(1/w), biggest keys first):
// well-known films surface far more often than obscure ones, but nothing is banned.
internal fun <T> List<T>.popularShuffle(votes: (T) -> Long): List<T> =
    map { it to Random.nextDouble().pow(1.0 / sqrt(votes(it).toDouble() + 1000.0)) }
        .sortedByDescending { it.second }
        .map { it.first }
