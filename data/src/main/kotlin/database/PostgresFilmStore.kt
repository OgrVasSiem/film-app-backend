package database

import catalog.FilmStore
import catalog.auth.AuthStore
import catalog.library.LibraryStore
import catalog.packs.PackStore
import database.auth.PostgresAuthStore
import database.library.PostgresLibraryStore
import database.packs.PostgresPackStore
import javax.sql.DataSource

internal class PostgresFilmStore(private val source: DataSource, type: String = "films") :
    FilmStore,
    catalog.recommendations.SystemStore by database.recommendations.PostgresPeriods(source,type),
    catalog.recommendations.RecommendationsStore by database.recommendations.PostgresRecommendations(source),
    AuthStore by PostgresAuthStore(source),
    PackStore by PostgresPackStore(source),
    LibraryStore by PostgresLibraryStore(source) {
    override suspend fun media(paths: List<String>): Map<String,catalog.MediaAsset> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        source.connection.use { connection ->
            connection.prepareStatement("SELECT path,mime_type,data FROM public.media_assets WHERE path=ANY(?)").use { q ->
                q.setArray(1,connection.createArrayOf("text",paths.toTypedArray()))
                q.executeQuery().use { rows -> buildMap {
                    while(rows.next()) put(rows.getString(1),catalog.MediaAsset(rows.getString(2),rows.getBytes(3)))
                } }
            }
        }
    }
}
