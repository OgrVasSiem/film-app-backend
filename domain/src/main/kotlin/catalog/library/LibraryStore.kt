package catalog.library

import catalog.auth.Account
import catalog.film.CatalogCard

data class LibrarySection(val totalCount: Long,val films: List<CatalogCard>)
enum class LibrarySort { ADDED_DESC, ADDED_ASC, YEAR_DESC, YEAR_ASC }
data class LibraryCursor(val time: java.time.Instant,val id: Long,val year: Int? = null)
data class LibraryEntry(val film: CatalogCard,val time: java.time.Instant)

data class MatchGroup(val key:String,val names:List<String>,val filmIds:List<Long>,val kind:String)

interface LibraryStore {
    suspend fun matchGroups(accountId:Long): List<MatchGroup>
    suspend fun removeJointMatch(accountId: Long, filmId: Long, groupKey: String?)
    suspend fun clearJointMatches(accountId: Long)
    suspend fun jointMatches(accountId: Long): List<CatalogCard>
    suspend fun overview(accountId: Long): Map<FilmStatus,LibrarySection>
    suspend fun libraryPage(accountId: Long,status: FilmStatus,cursor: LibraryCursor?,fetch: Int,genre: String?,sort: LibrarySort): List<LibraryEntry>
    suspend fun setStatus(account: Account, filmId: Long, status: FilmStatus): Boolean
    suspend fun clearStatus(accountId: Long, filmId: Long)
    suspend fun setRating(accountId: Long, filmId: Long, rating: Int): Boolean
    suspend fun clearRating(accountId: Long, filmId: Long)
}
