package catalog

import catalog.auth.AuthStore
import catalog.library.LibraryStore
import catalog.packs.PackStore
import catalog.recommendations.RecommendationsStore
import catalog.recommendations.SystemStore

interface FilmStore : catalog.game.TimelineGame, catalog.game.MovieQuiz, catalog.game.HigherLowerGame, catalog.game.PosterGame, JointStore, SystemStore, RecommendationsStore, AuthStore, PackStore, LibraryStore {
    suspend fun media(paths: List<String>): Map<String, MediaAsset>
    suspend fun sectionOrder(contentType: String): Map<String, Int>
    suspend fun setSectionOrder(contentType: String, keys: List<String>)
}

class MediaAsset(val mime: String, val bytes: ByteArray)
