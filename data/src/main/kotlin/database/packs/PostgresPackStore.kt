package database.packs

import catalog.packs.FilmPack
import catalog.packs.Preview
import kotlinx.serialization.json.*
import catalog.packs.FilmCursor
import catalog.packs.PositionedFilm
import catalog.packs.PackStore
import database.film.film
import database.jdbc.query
import java.sql.ResultSet
import javax.sql.DataSource

internal class PostgresPackStore(private val source: DataSource) : PackStore {
    private val catalog = """
        SELECT v.*, ordered.is_author, ordered.editorial_position,
            CASE WHEN ordered.is_author THEN (SELECT count(*) FROM pack_likes WHERE pack_id=v.id) ELSE 0 END AS likes,
            ordered.is_author AND EXISTS(SELECT 1 FROM pack_likes WHERE pack_id=v.id AND account_id=?) AS liked,
            (SELECT count(DISTINCT coalesce(f.poiskkino_id,-f.id)) FROM pack_films pf JOIN films f ON f.id=pf.film_id WHERE pf.pack_id=v.id) total,
            CASE WHEN NOT ordered.is_author AND (NOT v.premium OR (SELECT premium FROM public.accounts WHERE id=?))
            THEN (SELECT json_agg(x ORDER BY x.position,x.id) FROM (
                SELECT id,title,poster_url,release_year,position FROM (
                    SELECT DISTINCT ON (coalesce(f.poiskkino_id,-f.id)) f.id,f.title,f.poster_url,f.release_year,pf.position
                    FROM pack_films pf JOIN films f ON f.id=pf.film_id WHERE pf.pack_id=v.id AND NOT film_is_decided(?,f)
                    ORDER BY coalesce(f.poiskkino_id,-f.id),pf.position,f.id
                ) unique_cards ORDER BY position,id LIMIT 10
            ) x) END AS preview, (
            SELECT count(DISTINCT coalesce(f.poiskkino_id,-f.id)) FROM pack_films pf JOIN films f ON f.id=pf.film_id
            WHERE pf.pack_id=v.id AND NOT film_is_decided(?,f)
        ) AS remaining
        FROM editorial_packs v JOIN film_packs ordered ON ordered.id=v.id
    """.trimIndent()

    override suspend fun packs(accountId: Long) =
        source.query(
            "$catalog ORDER BY ordered.is_author DESC, likes DESC, ordered.editorial_position NULLS LAST, v.id",
            accountId,accountId,accountId,accountId,
            map = ::filmPack
        )

    override suspend fun pack(id: Long, accountId: Long) =
        source.query("$catalog WHERE v.id=?", accountId, accountId, accountId, accountId, id, map = ::filmPack).singleOrNull()

    override suspend fun likePack(id:Long, accountId:Long, like:Boolean):Boolean {
        val target=pack(id,accountId) ?: return false
        if(!target.isAuthor) return false
        val sql=if(like) "INSERT INTO pack_likes(pack_id,account_id) VALUES(?,?) ON CONFLICT DO NOTHING RETURNING 1"
            else "DELETE FROM pack_likes WHERE pack_id=? AND account_id=? RETURNING 1"
        source.query(sql,id,accountId){it.getInt(1)}
        return true
    }

    override suspend fun filmPage(packId: Long, accountId: Long, cursor: FilmCursor?, fetch: Int, includeDecided:Boolean): List<PositionedFilm> {
        val after = if (cursor == null) "" else "AND (p.position, f.id) > (?, ?)"
        val parameters = mutableListOf<Any>(accountId, accountId, packId, includeDecided, accountId)
        if (cursor != null) {
            parameters.add(cursor.position)
            parameters.add(cursor.filmId)
        }
        parameters.add(fetch)
        return source.query(
            """SELECT f.*, viewer_status(?,f.id,f.poiskkino_id) AS viewer_status, p.position, r.rating AS viewer_rating FROM pack_films p JOIN films f ON f.id=p.film_id
               JOIN editorial_packs v ON v.id=p.pack_id
               LEFT JOIN film_ratings r ON r.film_id=f.id AND r.account_id=?
               WHERE p.pack_id=? AND NOT EXISTS(SELECT 1 FROM pack_films other JOIN films alias ON alias.id=other.film_id
            WHERE other.pack_id=p.pack_id AND alias.poiskkino_id=f.poiskkino_id AND (other.position,alias.id)<(p.position,f.id))
           AND ((? AND EXISTS(SELECT FROM film_packs WHERE id=p.pack_id AND is_author)) OR NOT film_is_decided(?,f)) $after
               ORDER BY p.position,f.id LIMIT ?""",
            *parameters.toTypedArray()
        ) { row -> PositionedFilm(film(row), row.getInt("position")) }
    }

    private fun filmPack(row: ResultSet) = FilmPack(
        row.getLong("id"), row.getString("title"), row.getString("description"),
        row.getBoolean("premium"), row.getString("cover_file"), row.getLong("remaining")==0L,row.getLong("remaining"),
        row.getBoolean("is_author"),row.getLong("likes"),row.getBoolean("liked"),row.getLong("total"),
        row.getString("preview")?.let { raw -> Json.parseToJsonElement(raw).jsonArray.map { entry ->
            val p=entry.jsonObject
            Preview(p.getValue("id").jsonPrimitive.long,p.getValue("title").jsonPrimitive.content,
                p.getValue("poster_url").jsonPrimitive.content,p.getValue("release_year").jsonPrimitive.int)
        } }.orEmpty()
    )
}
