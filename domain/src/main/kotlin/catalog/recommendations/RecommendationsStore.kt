package catalog.recommendations

import catalog.film.CatalogCard

data class Recommendations(val state: String, val available: Long, val version: String, val films: List<CatalogCard>, val nextRefreshAt: String? = null)
data class DailyPick(val film: CatalogCard?, val source: String, val completedToday: Boolean, val nextRefreshAt: String)

interface RecommendationsStore {
    suspend fun dailyPick(accountId: Long): DailyPick
    suspend fun recommendations(accountId: Long, offset: Int, limit: Int): Recommendations
}
