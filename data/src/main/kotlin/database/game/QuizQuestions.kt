package database.game

import catalog.game.GameError

internal data class QuizFilm(
    val key: Long, val title: String, val year: Int?, val director: String,
    val actors: List<String>, val genres: List<String>, val description: String, val votes: Long
)

internal data class Question(
    val type: String, val prompt: String, val hints: List<String>,
    val choices: List<String>, val correct: Int
)

private val whitespace = Regex("\\s+")
private fun String.normalized() = trim().lowercase().replace('ё','е').replace(whitespace," ")

private fun QuizFilm.synopsis(): String {
    val safe = description.replace(whitespace," ").trim()
        .replace(title,"…",ignoreCase=true)
    return safe.take(180).let { if (safe.length>180) it.substringBeforeLast(' ',it)+"…" else it }
}

private fun QuizFilm.clues() = listOf(
    "Жанры: "+genres.take(3).joinToString(),
    "Год: $year",
    "Режиссёр: $director",
    "В ролях: "+actors.first(),
    synopsis()
)

internal fun buildQuizQuestion(catalog: List<QuizFilm>, seen: List<Long>): Pair<Question,List<Long>> {
    val pool = catalog.distinctBy { it.title.normalized() }
    if (pool.size < 4) throw GameError("NOT_ENOUGH_MOVIES")
    val used = seen.toHashSet()
    val candidates = pool.popularShuffle { it.votes }
        .sortedBy { if (it.key==seen.lastOrNull()) 2 else if (it.key in used) 1 else 0 }
    for (film in candidates) {
        if (film.year==null || film.director.isBlank() || film.actors.isEmpty() ||
            film.genres.isEmpty() || film.synopsis().length<15) continue
        val wrong = pool.filter { it.key!=film.key }.popularShuffle { it.votes }
            .map { it.title }.filter { it.isNotBlank() && it.normalized()!=film.title.normalized() }
            .distinctBy { it.normalized() }.take(3)
        if (wrong.size != 3) continue
        val options = (wrong+film.title).shuffled()
        val nextSeen = if (film.key in used) listOf(film.key) else seen + film.key
        return Question("HINTS","Угадай фильм",film.clues(),options,options.indexOf(film.title)) to nextSeen
    }
    throw GameError("NOT_ENOUGH_MOVIES")
}
