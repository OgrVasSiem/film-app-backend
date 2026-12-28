package database.recommendations

import catalog.recommendations.*
import database.film.film
import database.jdbc.query
import java.sql.Connection
import javax.sql.DataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class PostgresPeriods(private val source: DataSource, private val type: String) : SystemStore {
    private fun deckSize(premium: Boolean) = if (premium) 25 else 5

    override suspend fun detail(viewer: Long, id: Long) = source.query(
        """SELECT f.*,viewer_status(?,f.id,f.poiskkino_id) AS viewer_status,r.rating AS viewer_rating FROM films f
           LEFT JOIN film_ratings r ON r.film_id=f.id AND r.account_id=?
           WHERE f.id=? AND (EXISTS(SELECT 1 FROM film_library WHERE account_id=? AND film_id=f.id)
           OR EXISTS(SELECT FROM public.joint_match_history WHERE account_id=? AND content_type=f.content_type AND film_id=f.id)
           OR EXISTS(SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id JOIN accounts a ON a.id=?
           WHERE pf.film_id=f.id AND (NOT p.premium OR a.premium)))""", viewer,viewer,id,viewer,viewer,viewer,map=::film).singleOrNull()

    // Positive keys represent provider IDs, negative keys represent local-only records.
    private val candidates = """SELECT DISTINCT ON (coalesce(f.poiskkino_id,-f.id)) coalesce(f.poiskkino_id,-f.id) identity,f.*
        FROM films f WHERE EXISTS(SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id
        WHERE pf.film_id=f.id AND (NOT p.premium OR ?)) ORDER BY coalesce(f.poiskkino_id,-f.id),f.id"""

    override suspend fun catalogVersion(viewer: Long,premium: Boolean) = source.query(
        """SELECT md5(coalesce(string_agg(to_jsonb(c)::text,',' ORDER BY id),'')) FROM ($candidates) c
           WHERE NOT film_is_decided(?,(SELECT f FROM films f WHERE f.id=c.id))""",premium,viewer
    ) { it.getString(1) }.single()

    private fun snapshot(db: Connection, w: PeriodWindow, premium: Boolean) {
        val size = deckSize(premium)
        val key = type+"|"+w.kind+"|"+premium
        db.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?,0))").use { q ->
            q.setString(1,key); q.execute()
        }
        db.prepareStatement("""INSERT INTO public.catalog_periods(content_type,kind,premium,starts,members)
            SELECT ?,?,?,?, ARRAY(SELECT identity FROM ($candidates) c
            ORDER BY coalesce(identity=ANY((SELECT members FROM public.catalog_periods WHERE content_type=? AND kind=?
                AND premium=? AND starts<? ORDER BY starts DESC LIMIT 1)::bigint[]),false),
                md5(identity::text || ?),identity LIMIT ?)
            WHERE NOT EXISTS(SELECT 1 FROM public.catalog_periods WHERE content_type=? AND kind=? AND premium=? AND starts=?)""").use { q ->
            val scope = listOf(type,w.kind.name,premium,w.start)
            (scope + premium + scope + (key+w.start) + size + scope).forEachIndexed { i,v -> q.setObject(i+1,v) }
            q.executeUpdate()
        }
    }

    override suspend fun periodPage(viewer: Long,premium: Boolean,window: PeriodWindow,after: Long,limit: Int): SystemPage =
        if(window.kind != PeriodKind.DAY) manualPage(viewer,premium,window,after,limit) else withContext(Dispatchers.IO) { source.connection.use { db ->
            db.autoCommit=false
            try {
                val w = window
                val params = mutableListOf<Any>(premium)
                snapshot(db,w,premium)
                params.addAll(listOf(type,w.kind.name,premium,w.start))
                val selection = """SELECT c.id,m.pos FROM candidates c JOIN
                    (SELECT unnest(members) identity,generate_subscripts(members,1)::bigint pos FROM public.catalog_periods
                     WHERE content_type=? AND kind=? AND premium=? AND starts=?) m USING(identity)"""
                params.addAll(listOf(viewer,after,limit))
                val result = db.prepareStatement("""WITH candidates AS ($candidates), selected AS ($selection),
                    available AS (SELECT s.pos,f.* FROM selected s JOIN films f USING(id) WHERE NOT film_is_decided(?,f)),
                    page AS (SELECT * FROM available WHERE pos>? ORDER BY pos LIMIT ?)
                    SELECT stats.n,page.*,NULL::text AS viewer_status,r.rating AS viewer_rating FROM (SELECT count(*) n FROM available) stats
                    LEFT JOIN page ON true
                    LEFT JOIN film_ratings r ON r.film_id=page.id AND r.account_id=? ORDER BY pos""").use { q ->
                    (params + viewer).forEachIndexed { i,v -> q.setObject(i+1,v) }
                    q.executeQuery().use { r ->
                        val items = mutableListOf<SystemItem>()
                        var total = 0L
                        while (r.next()) {
                            total=r.getLong("n")
                            if (r.getObject("id")!=null) items.add(SystemItem(r.getLong("pos"),film(r)))
                        }
                        SystemPage(total,items)
                    }
                }
                db.commit()
                result
            } catch (e: Exception) { db.rollback(); throw e }
        } }

    private suspend fun manualPage(viewer:Long,premium:Boolean,w:PeriodWindow,after:Long,limit:Int):SystemPage {
        val rows = source.query("""WITH assignment AS (
            SELECT * FROM active_deck(?,?)
        ), pack AS (
            SELECT p.*,a.starts,p.xmin::text AS publication FROM assignment a JOIN film_packs p ON p.id=a.pack_id
            JOIN ready_packs v ON v.id=p.id
        ), members AS (
            SELECT f.*,pf.position FROM pack_films pf JOIN pack p ON p.id=pf.pack_id JOIN films f ON f.id=pf.film_id
        ), unique_cards AS (
            SELECT DISTINCT ON(coalesce(poiskkino_id,-id)) * FROM members ORDER BY coalesce(poiskkino_id,-id),position,id
        ), numbered AS (
            SELECT id,row_number() OVER(ORDER BY position,id) pos FROM unique_cards ORDER BY position,id LIMIT ?
        ), available AS (
            SELECT n.pos,f.* FROM numbered n JOIN films f USING(id) WHERE NOT film_is_decided(?,f)
            AND EXISTS(SELECT 1 FROM pack WHERE NOT premium OR ?)
        ), summary AS (
            SELECT (SELECT count(*) FROM available) n,
            md5(coalesce((SELECT to_jsonb(p)::text FROM pack p),'') ||
                coalesce((SELECT string_agg(to_jsonb(m)::text,',' ORDER BY position,id) FROM members m),'')) rev
        )
        SELECT s.*,p.title pack_title,p.cover_file,p.starts,p.premium,page.*,NULL::text AS viewer_status,r.rating AS viewer_rating FROM summary s LEFT JOIN pack p ON true
        LEFT JOIN (SELECT * FROM available WHERE pos>? ORDER BY pos LIMIT ?) page ON true
        LEFT JOIN film_ratings r ON r.film_id=page.id AND r.account_id=? ORDER BY page.pos""",
            w.kind.name,w.start,deckSize(premium),viewer,premium,after,limit,viewer) { r ->
            val summary=SystemPage(r.getLong("n"),emptyList(),r.getString("pack_title"),r.getString("cover_file"),
                r.getDate("starts")?.toLocalDate(),r.getString("rev"),r.getBoolean("premium") && !premium)
            summary to r.getObject("id")?.let { SystemItem(r.getLong("pos"),film(r)) }
        }
        return rows.first().first.copy(items=rows.mapNotNull { it.second })
    }
}
