package catalog.packs

import catalog.film.CatalogCard

data class FilmCursor(val position: Int, val filmId: Long)
data class PositionedFilm(val film: CatalogCard, val position: Int)

interface PackStore {
    suspend fun filmPage(
        packId: Long,
        accountId: Long,
        cursor: FilmCursor?,
        fetch: Int,
        includeDecided:Boolean=false
    ): List<PositionedFilm>
    suspend fun likePack(id:Long, accountId:Long, like:Boolean):Boolean
    suspend fun packs(accountId: Long): List<FilmPack>
    suspend fun pack(id: Long, accountId: Long): FilmPack?
}
