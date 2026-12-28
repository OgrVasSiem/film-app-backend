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
    FilmStore, catalog.game.TimelineGame by database.game.PostgresTimeline(source),
    catalog.game.MovieQuiz by database.game.PostgresMovieQuiz(source),
    catalog.game.HigherLowerGame by database.game.PostgresHigherLower(source),
    catalog.game.PosterGame by database.game.PostgresPosterGame(source), catalog.JointStore by PostgresJointStore(source),
    SystemStore by PostgresPeriods(source = source, type = type),
    RecommendationsStore by PostgresRecommendations(source = source),
    AuthStore by PostgresAuthStore(source = source),
    PackStore by PostgresPackStore(source = source),
    LibraryStore by PostgresLibraryStore(source = source, type = type) {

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

    override suspend fun sectionOrder(contentType: String): Map<String, Int> = withContext(Dispatchers.IO) {
        source.connection.use { connection ->
            connection.prepareStatement(
                "SELECT key,position FROM public.section_order WHERE content_type=? ORDER BY position,key"
            ).use { q ->
                q.setString(1, contentType)
                q.executeQuery().use { rows ->
                    buildMap { while (rows.next()) put(rows.getString(1), rows.getInt(2)) }
                }
            }
        }
    }

    override suspend fun setSectionOrder(contentType: String, keys: List<String>) = withContext(Dispatchers.IO) {
        source.connection.use { connection ->
            connection.autoCommit = false
            try {
                connection.prepareStatement("DELETE FROM public.section_order WHERE content_type=?").use { q ->
                    q.setString(1, contentType)
                    q.executeUpdate()
                }
                connection.prepareStatement(
                    "INSERT INTO public.section_order(content_type,key,position) VALUES(?,?,?)"
                ).use { q ->
                    keys.forEachIndexed { index, key ->
                        q.setString(1, contentType)
                        q.setString(2, key)
                        q.setInt(3, index)
                        q.addBatch()
                    }
                    q.executeBatch()
                }
                connection.commit()
            } catch (error: Exception) {
                connection.rollback()
                throw error
            } finally {
                connection.autoCommit = true
            }
        }
    }
}
