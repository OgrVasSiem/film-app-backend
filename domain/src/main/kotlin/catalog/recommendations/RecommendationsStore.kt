package catalog.recommendations

import catalog.film.CatalogCard

data class Recommendations(val state: String, val available: Long, val version: String, val films: List<CatalogCard>)
interface RecommendationsStore {
    suspend fun recommendations(accountId: Long, offset: Int, limit: Int, discovery: Boolean): Recommendations
}
