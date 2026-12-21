package database.recommendations

import kotlin.math.*
import kotlin.random.Random

internal data class EveningCard(
    val id: Long, val provider: Long?, val genres: Set<String>, val actors: Set<String>,
    val directors: Set<String>, val year: Int?, val description: String,
    val rating: Double, val votes: Long, val age: Int
) {
    val key = provider ?: -id
}

internal data class MoodRule(val mood: String, val weights: Map<String,Double>, val keywords: List<String>) {
    fun fit(card: EveningCard): Double {
        if (mood.isEmpty()) return 1.0
        val hits = card.genres.mapNotNull(weights::get)
        val best = hits.maxOrNull() ?: return 0.0
        if (best <= 0) return 0.0
        val bonus = if (keywords.any { it in card.description }) 0.12 else 0.0
        return (best * 0.82 + (hits.filter { it > 0 }.sum() - best) * 0.2 +
            hits.filter { it < 0 }.sum() + bonus).coerceIn(0.0,1.0)
    }
}

internal data class Opinion(val card: EveningCard, val signal: Double)
internal data class EveningChoice(val card: EveningCard, val because: Long?, val score: Double)

private fun tier(age: Int) = when {
    age > 14 -> 0
    age > 7 -> 1
    age > 3 -> 2
    age > 1 -> 3
    else -> 4
}

internal fun eveningChoices(
    cards: List<EveningCard>, rules: List<MoodRule>, opinions: List<Opinion>,
    reserved: Set<Long> = emptySet(), random: Random = Random.Default,
    recent: List<EveningCard> = emptyList()
): Map<String,EveningChoice> {
    val unique = cards.distinctBy { it.key }
    val preferences = unique.associate { it.key to preference(it, opinions) }
    val diversity = unique.associate { card ->
        val overlap = recent.maxOfOrNull { similarity(card,it) } ?: 0.0
        card.key to (0.5 * (card.age / 15.0).coerceIn(0.0,1.0) + 0.5 * (1-overlap))
    }
    val ranked = rules.associate { rule ->
        val candidates = unique.mapNotNull { card ->
            val fit = rule.fit(card)
            if (fit <= 0) return@mapNotNull null
            val (taste, because) = preferences.getValue(card.key)
            val quality = quality(card)
            val novelty = diversity.getValue(card.key)
            val noise = random.nextDouble()
            val score = if (rule.mood.isEmpty()) 0.45*taste + 0.30*quality + 0.20*novelty + 0.05*noise
                else 0.45*fit + 0.25*taste + 0.15*quality + 0.10*novelty + 0.05*noise
            EveningChoice(card,because,score)
        }.sortedWith(compareBy<EveningChoice> { tier(it.card.age) }.thenByDescending { it.score })
        // Weighted sampling without replacement inside each tier's top eight.
        rule.mood to candidates.groupBy { tier(it.card.age) }.values.flatMap { group ->
            group.take(8).map { it to -ln(1-random.nextDouble()) / exp(24*it.score) }
                .sortedBy { it.second }.map { it.first } + group.drop(8)
        }
    }
    val order = ranked.keys.sortedWith(compareBy<String> { it.isEmpty() }.thenBy { mood ->
        ranked.getValue(mood).count { it.card.key !in reserved }
    }.thenBy { it })
    val assigned = mutableMapOf<String,EveningChoice>()
    val owner = mutableMapOf<Long,String>()
    // Augmenting paths move an earlier pick only if a free candidate cannot be used.
    fun assign(mood: String, level: Int, visited: MutableSet<String>): Boolean {
        if (!visited.add(mood)) return false
        val options = ranked.getValue(mood).filter { tier(it.card.age)<=level && it.card.key !in reserved }
        val pick = options.firstOrNull { it.card.key !in owner } ?: options.firstOrNull {
            assign(owner.getValue(it.card.key),level,visited)
        } ?: return false
        owner[pick.card.key] = mood
        assigned[mood] = pick
        return true
    }
    for (level in 0..4) {
        for (mood in order) if (mood !in assigned) assign(mood,level,mutableSetOf())
        if (assigned.size == order.size) break
    }
    for (mood in order) if (mood !in assigned) ranked.getValue(mood).firstOrNull()?.let { assigned[mood]=it }
    return assigned
}

