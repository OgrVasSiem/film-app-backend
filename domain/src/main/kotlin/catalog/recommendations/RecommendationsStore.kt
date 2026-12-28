package catalog.recommendations

import catalog.film.CatalogCard

data class Recommendations(val state: String, val available: Long, val version: String, val films: List<CatalogCard>, val nextRefreshAt: String? = null, val onboarding: Boolean = false, val rewardAvailable: Boolean = false)
data class DailyPick(
    val film: CatalogCard?,
    val source: String,
    val completedToday: Boolean,
    val nextRefreshAt: String,
    val mood: String = "",
    // Заголовок просмотренной карточки, из-за которой предложена эта («потому что вы посмотрели …»).
    val becauseFilm: String? = null,
)

interface RecommendationsStore {
    suspend fun dailyPick(accountId: Long, mood: String = ""): DailyPick
    // open=true — явное открытие учебной колоды онбординга (кнопка «подобрать»); обычный peek её не создаёт.
    suspend fun recommendations(accountId: Long, offset: Int, limit: Int, open: Boolean = false): Recommendations
    // Разблокировать следующую free-колоду после показа rewarded-рекламы.
    suspend fun deckReward(accountId: Long, eventId: java.util.UUID)
}
