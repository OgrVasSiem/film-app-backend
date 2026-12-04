package database

import catalog.FilmStore
import catalog.MediaAsset
import catalog.auth.AuthStore
import catalog.library.LibraryStore
import catalog.packs.PackStore
import catalog.recommendations.RecommendationsStore
import catalog.recommendations.SystemStore
import database.auth.PostgresAuthStore
import database.library.PostgresLibraryStore
import database.packs.PostgresPackStore
import database.recommendations.PostgresPeriods
import database.recommendations.PostgresRecommendations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.sql.DataSource

internal class PostgresFilmStore(private val source: DataSource, type: String = "films") :
    FilmStore,
    SystemStore by PostgresPeriods(source = source, type = type),
    RecommendationsStore by PostgresRecommendations(source = source),
    AuthStore by PostgresAuthStore(source = source),
    PackStore by PostgresPackStore(source = source),
    LibraryStore by PostgresLibraryStore(source = source) {

    override suspend fun media(paths: List<String>): Map<String, MediaAsset> = withContext(Dispatchers.IO) {
        source.connection.use { connection ->
            connection.prepareStatement("SELECT path,mime_type,data FROM public.media_assets WHERE path=ANY(?)")
                .use { q ->
                    q.setArray(1, connection.createArrayOf("text", paths.toTypedArray()))

                    q.executeQuery().use { rows ->
                        buildMap {
                            while (rows.next())
                                put(
                                    rows.getString(1),
                                    MediaAsset(
                                        mime = rows.getString(2),
                                        bytes = rows.getBytes(3)
                                    )
                                )
                        }
                    }
                }
        }
    }
}
