package database.importer

import catalog.packs.ImportEvent
import catalog.packs.PackAdmin
import catalog.packs.PackResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.put
import kotlin.coroutines.cancellation.CancellationException
import org.slf4j.LoggerFactory
import java.io.IOException
import java.sql.Connection
import javax.imageio.ImageIO
import javax.sql.DataSource

private data class Pending(
    val id: Long,
    val title: String,
    val year: Int?,
    val external: Long?
)

private const val IMPORT_LOCK = 8925601421L

internal class PostgresPackAdmin(
    private val source: DataSource,
    key: String,
    series: Boolean = false,
    region: String? = null
) : PackAdmin, catalog.packs.PackEditor by PostgresPackEditor(source) {
    private val posters = PosterArchive()
    private val provider = PoiskKino(key, series, region)
    private val log = LoggerFactory.getLogger("CatalogImport")

    override suspend fun sync(packId: Long) = process(packId, false)

    override suspend fun backfill(packId: Long) = process(packId, true)

    private suspend fun process(packId: Long, metadataOnly: Boolean): PackResult = withContext(Dispatchers.IO) {
        source.connection.use { db ->
            if (!db.flag("SELECT pg_try_advisory_lock(?)", IMPORT_LOCK)) return@use PackResult("BUSY")
            try {
                if (!db.flag("SELECT EXISTS(SELECT 1 FROM film_packs WHERE id=?)", packId))
                    return@use PackResult("NOT_FOUND")
                val pending = db.prepareStatement(
                    """SELECT f.id, f.title, f.release_year,f.poiskkino_id FROM films f JOIN pack_films pf ON pf.film_id=f.id
                       WHERE pf.pack_id=? AND ${if (metadataOnly) "f.poiskkino_id IS NOT NULL AND (f.metadata_checked_at IS NULL OR f.person_photos IS NULL)" else "f.poiskkino_id IS NULL"} ORDER BY pf.position,f.id"""
                ).use { q ->
                    q.setLong(1, packId)
                    q.executeQuery().use { rows ->
                        buildList {
                            while (rows.next()) add(
                                Pending(
                                    rows.getLong(1),
                                    rows.getString(2),
                                    rows.getObject(3, Int::class.javaObjectType),
                                    rows.getObject(4, Long::class.javaObjectType)
                                )
                            )
                        }
                    }
                }
                val events = mutableListOf<ImportEvent>()
                var state = "DONE"
                val processed = mutableSetOf<Long>()
                for (film in pending) {
                    if (film.external != null && !processed.add(film.external)) continue
                    val result = try {
                        importFilm(db, packId, film)
                    } catch (e: ImportStopped) {
                        if (e.reason == "TYPE_MISMATCH") e.reason else {
                            state = e.reason; "PENDING"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log.warn("Import paused pack={} film={} cause={}", packId, film.id, e.javaClass.simpleName)
                        state = "IMPORT_ERROR"
                        "PENDING"
                    }
                    events += ImportEvent(film.id, film.title, result)
                    log.info("Import pack={} film={} title={} result={}", packId, film.id, film.title, result)
                    if (state != "DONE") break
                }
                if (metadataOnly) return@use PackResult(state, events)
                val remote = db.prepareStatement(
                    """SELECT f.id, f.title, f.poster_url FROM films f JOIN pack_films pf ON pf.film_id=f.id
                       WHERE pf.pack_id=? AND f.poster_url LIKE 'https://%'"""
                ).use { q ->
                    q.setLong(1, packId)
                    q.executeQuery().use { rows ->
                        buildList {
                            while (rows.next()) add(Triple(rows.getLong(1), rows.getString(2), rows.getString(3)))
                        }
                    }
                }
                for ((id, title, url) in remote) {
                    try {
                        val local = posters.save(db, url)
                        db.prepareStatement("UPDATE films SET poster_url=? WHERE id=? AND poster_url=?").use { q ->
                            q.setString(1, local); q.setLong(2, id); q.setString(3, url); q.executeUpdate()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        events += ImportEvent(id, title, "POSTER_PENDING")
                        if (state == "DONE") state = "POSTER_PENDING"
                        log.warn("Poster pending film={} cause={}", id, e.javaClass.simpleName)
                    }
                }
                log.info("Import pack={} state={} processed={}", packId, state, events.size)
                PackResult(state, events)
            } finally {
                db.flag("SELECT pg_advisory_unlock(?)", IMPORT_LOCK)
            }
        }
    }

    private fun archivePhotos(db: Connection, details: Details): String? {
        val photos = mutableMapOf<String,kotlinx.serialization.json.JsonElement>()
        var failed = false
        for ((name, url) in details.personPhotos) {
            try {
                photos[name] = kotlinx.serialization.json.JsonPrimitive(posters.save(db,url))
            } catch (e: IOException) {
                failed = true
                log.warn("Person photo pending for provider film {}",details.id)
            } catch (e: IllegalStateException) {
                failed = true
            } catch (e: IllegalArgumentException) {
                failed = true
            }
        }
        return if (failed) null else kotlinx.serialization.json.JsonObject(photos).toString()
    }

    private fun importFilm(db: Connection, packId: Long, film: Pending): String {
        film.external?.let { external ->
            val details = provider.details(db, external)
            db.prepareStatement(
                """UPDATE films SET rating_kp=coalesce(?,rating_kp),votes_kp=coalesce(?,votes_kp),
                premiere_world=coalesce(?,premiere_world),provider_status=coalesce(?,provider_status),
                countries=coalesce(?::text[],countries),age_rating=coalesce(?,age_rating),watch_online=coalesce(?::jsonb,watch_online),
                person_photos=?::jsonb,metadata_checked_at=now()
                WHERE poiskkino_id=?"""
            ).use { q ->
                q.setObject(1, details.rating); q.setObject(2, details.votes); q.setObject(3, details.premiere)
                q.setString(4, details.status)
                q.setArray(5, db.textArrayOrNull(details.countries)); q.setString(6, details.ageRating)
                q.setString(7, watchJson(details.watchOnline))
                q.setString(8, archivePhotos(db, details)); q.setLong(9, external); q.executeUpdate()
            }
            return "METADATA_CHECKED"
        }
        val year = film.year ?: return "YEAR_REQUIRED"
        if (film.title.isBlank()) return "TITLE_REQUIRED"
        val reused = db.prepareStatement(
            """UPDATE films target SET poiskkino_id=cached.poiskkino_id, poster_url=cached.poster_url,
               description=cached.description, duration_minutes=cached.duration_minutes,
               rating_kp=cached.rating_kp,votes_kp=cached.votes_kp,premiere_world=cached.premiere_world,provider_status=cached.provider_status,metadata_checked_at=cached.metadata_checked_at,
               countries=cached.countries,age_rating=cached.age_rating,watch_online=cached.watch_online,
               person_photos=cached.person_photos,director=cached.director, actors=cached.actors, genres=cached.genres
               FROM (SELECT * FROM films WHERE lower(trim(title))=lower(trim(?)) AND release_year=?
                     AND poiskkino_id IS NOT NULL AND poster_url LIKE '/api/posters/%'
                     ORDER BY id LIMIT 1) cached
               WHERE target.id=? AND target.title=? AND target.release_year=? AND target.poiskkino_id IS NULL
                 AND EXISTS (SELECT 1 FROM pack_films WHERE pack_id=? AND film_id=target.id)"""
        ).use { q ->
            q.setString(1, film.title)
            q.setInt(2, year)
            q.setLong(3, film.id)
            q.setString(4, film.title)
            q.setInt(5, year)
            q.setLong(6, packId)
            q.executeUpdate() > 0
        }
        if (reused) return "REUSED_LOCAL"
        val matches = provider.matches(db, film.title, year)
        val details = matches.singleOrNull()?.let { provider.details(db, it) }
        val guard = """ WHERE id=? AND title=? AND release_year=? AND poiskkino_id IS NULL
            AND EXISTS(SELECT 1 FROM pack_films WHERE film_id=films.id AND pack_id=?)"""
        // Unmatched films are only deleted when no other pack or user library references them.
        val deleteGuard = guard + """ AND NOT EXISTS(SELECT 1 FROM pack_films WHERE film_id=films.id AND pack_id<>?)
            AND NOT EXISTS(SELECT 1 FROM film_library WHERE film_id=films.id)"""
        val sql = if (details == null) "DELETE FROM films" + deleteGuard else
            """UPDATE films SET poiskkino_id=?, poster_url=coalesce(?,poster_url),
               description=coalesce(?,description), duration_minutes=coalesce(?,duration_minutes),
               director=coalesce(?,director),rating_kp=coalesce(?,rating_kp),votes_kp=coalesce(?,votes_kp),
               premiere_world=coalesce(?,premiere_world),provider_status=coalesce(?,provider_status),metadata_checked_at=now(),
               actors=coalesce(?::text[],actors), genres=coalesce(?::text[],genres),
               countries=coalesce(?::text[],countries), age_rating=coalesce(?,age_rating), watch_online=coalesce(?::jsonb,watch_online), person_photos=?::jsonb""" + guard
        return db.prepareStatement(sql).use { q ->
            var i = 1
            if (details != null) {
                q.setLong(i++, details.id)
                q.setString(i++, details.poster)
                q.setString(i++, details.description)
                q.setObject(i++, details.minutes)
                q.setString(i++, details.director)
                q.setObject(i++, details.rating); q.setObject(i++, details.votes); q.setObject(
                    i++,
                    details.premiere
                ); q.setString(i++, details.status)
                for (list in listOf(details.actors, details.genres, details.countries)) {
                    q.setArray(
                        i++,
                        list.takeIf { it.isNotEmpty() }?.let { db.createArrayOf("text", it.toTypedArray()) })
                }
                q.setString(i++, details.ageRating)
                q.setString(i++, watchJson(details.watchOnline))
                q.setString(i++, archivePhotos(db, details))
            }
            q.setLong(i++, film.id)
            q.setString(i++, film.title)
            q.setInt(i++, year)
            q.setLong(i++, packId)
            if (details == null) q.setLong(i, packId)
            val affected = q.executeUpdate()
            when {
                affected > 0 && details != null -> "IMPORTED"
                affected > 0 && matches.isEmpty() -> "DELETED_NO_MATCH"
                affected > 0 -> "DELETED_AMBIGUOUS"
                details != null -> "CHANGED_DURING_SYNC"
                else -> if (db.flag("SELECT EXISTS(SELECT 1 FROM films WHERE id=?)", film.id)) "KEPT_SHARED" else "CHANGED_DURING_SYNC"
            }
        }
    }

    override suspend fun clearDecisions(userId: Long): PackResult = withContext(Dispatchers.IO) {
        source.connection.use { db ->
            PackResult(if (db.flag("SELECT clear_user_decisions(?)", userId)) "DONE" else "NOT_FOUND")
        }
    }

    override suspend fun publish(packId: Long): PackResult = withContext(Dispatchers.IO) {
        source.connection.use { db ->
            val updated = db.prepareStatement(
                """UPDATE film_packs SET is_published=true WHERE id=?
                   AND EXISTS(SELECT 1 FROM pack_films WHERE pack_id=film_packs.id)
                   AND NOT EXISTS(SELECT 1 FROM incomplete_pack_films WHERE pack_id=film_packs.id)"""
            ).use { q -> q.setLong(1, packId); q.executeUpdate() }
            if (updated > 0) return@use PackResult("PUBLISHED")
            if (!db.flag("SELECT EXISTS(SELECT 1 FROM film_packs WHERE id=?)", packId))
                return@use PackResult("NOT_FOUND")
            val issues = db.prepareStatement(
                """SELECT i.film_id,i.title,concat_ws(', ',
                    CASE WHEN trim(f.title)='' THEN 'title' END,
                    CASE WHEN release_year IS NULL THEN 'release_year' END,
                    CASE WHEN coalesce(poster_url,'') NOT LIKE '/api/posters/%' OR NOT EXISTS(SELECT 1 FROM public.media_assets m WHERE m.path=f.poster_url) THEN 'poster_url' END,
                    CASE WHEN NOT EXISTS(SELECT 1 FROM film_packs p JOIN public.media_assets m ON m.path='/api/pack-covers/'||p.cover_file WHERE p.id=i.pack_id) THEN 'cover_file' END,
                    CASE WHEN trim(description)='' THEN 'description' END)
                   FROM incomplete_pack_films i JOIN films f ON f.id=i.film_id WHERE i.pack_id=?"""
            ).use { q ->
                q.setLong(1, packId)
                q.executeQuery().use { rows ->
                    buildList {
                        while (rows.next()) add(ImportEvent(rows.getLong(1), rows.getString(2), rows.getString(3)))
                    }
                }
            }
            PackResult(if (issues.isEmpty()) "EMPTY" else "INCOMPLETE", issues)
        }
    }

    private val covers = CoverArchive(source)

    override suspend fun saveCover(
        file: String,
        bytes: ByteArray
    ): Boolean = covers.save(file, bytes)

    override suspend fun deleteCover(
        file: String
    ): Boolean = covers.delete(file)

    private fun Connection.flag(sql: String, id: Long): Boolean = prepareStatement(sql).use { q ->
        q.setLong(1, id)
        q.executeQuery().use { rows -> rows.next() && rows.getBoolean(1) }
    }
}

private fun Connection.textArrayOrNull(values: List<String>) =
    values.takeIf { it.isNotEmpty() }?.let { createArrayOf("text", it.toTypedArray()) }

private fun watchJson(list: List<catalog.film.WatchOnline>): String? =
    list.takeIf { it.isNotEmpty() }?.let { options ->
        kotlinx.serialization.json.JsonArray(options.map { o ->
            kotlinx.serialization.json.buildJsonObject {
                put("name", o.name as String?)
                put("url", o.url)
                put("logo", o.logoUrl)
            }
        }).toString()
    }
