package database.importer

import catalog.packs.*
import database.jdbc.query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection
import java.time.LocalDate
import javax.sql.DataSource

internal class PostgresPackEditor(private val source:DataSource):PackEditor {
    override suspend fun editorPacks(jointOnly:Boolean?) = source.query("""SELECT coalesce(jsonb_agg(to_jsonb(p)-'items' ORDER BY id),'[]') FROM joint_editor p WHERE "jointOnly"=coalesce(nullif(?,'')::boolean,"jointOnly")""",jointOnly?.toString().orEmpty()){it.getString(1)}.single()
    override suspend fun editorPack(id:Long) = source.query("SELECT to_jsonb(p) FROM joint_editor p WHERE id=?",id){it.getString(1)}.singleOrNull()
    override suspend fun searchCards(query:String) = source.query("""SELECT coalesce(jsonb_agg(to_jsonb(c) ORDER BY title,id),'[]') FROM
        (SELECT id,title,release_year AS year FROM films WHERE strpos(lower(title),lower(?))>0 ORDER BY title,id LIMIT 50)c""",query){it.getString(1)}.single()
    override suspend fun coverNames() = source.query("""SELECT coalesce(jsonb_agg(substr(path,length('/api/pack-covers/')+1) ORDER BY path),'[]') FROM public.media_assets WHERE path LIKE '/api/pack-covers/%'"""){it.getString(1)}.single()
    override suspend fun deletePack(id:Long) = source.query("DELETE FROM film_packs WHERE id=? RETURNING id",id){true}.isNotEmpty()
    override suspend fun unpublish(id:Long) = source.query("UPDATE film_packs SET is_published=false WHERE id=? RETURNING id",id){true}.isNotEmpty()
    override suspend fun schedule() = source.query("""SELECT coalesce(jsonb_agg(jsonb_build_object('kind',kind,'date',starts,'packId',pack_id,'title',title) ORDER BY starts,kind),'[]')
        FROM deck_schedule JOIN film_packs ON id=pack_id"""){it.getString(1)}.single()
    override suspend fun assign(kind:String,date:LocalDate,id:Long?):Boolean {
        if(id==null) return source.query("DELETE FROM deck_schedule WHERE kind=? AND starts=? RETURNING pack_id",kind,date){true}.isNotEmpty()
        return source.query("""INSERT INTO deck_schedule(kind,starts,pack_id) SELECT ?,?,id FROM film_packs WHERE id=? AND NOT joint_only
            ON CONFLICT(kind,starts) DO UPDATE SET pack_id=excluded.pack_id RETURNING pack_id""",kind,date,id){true}.isNotEmpty()
    }

    private fun Connection.scalar(sql:String,vararg args:Any?):Long? = prepareStatement(sql).use { q ->
        args.forEachIndexed { index,value -> q.setObject(index+1,value) }
        q.executeQuery().use { if(it.next()) it.getLong(1) else null }
    }

    private fun Connection.resolve(item:DraftItem):Long {
        if(item.id!=null) return scalar("SELECT id FROM films WHERE id=? FOR KEY SHARE",item.id) ?: throw EditorInput("Unknown card id: "+item.id)
        val title=item.title!!.trim()
        scalar("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(lower(?)||?::text,0))",title,item.year)
        val matches=prepareStatement("SELECT id FROM films WHERE lower(trim(title))=lower(?) AND release_year=? ORDER BY id LIMIT 2 FOR KEY SHARE").use { q ->
            q.setString(1,title); q.setInt(2,item.year!!)
            q.executeQuery().use { r -> buildList { while(r.next()) add(r.getLong(1)) } }
        }
        if(matches.size>1) throw EditorInput("Multiple local matches for "+title+"; specify id")
        return matches.singleOrNull() ?: scalar("INSERT INTO films(title,release_year) VALUES (?,?) RETURNING id",title,item.year)!!
    }

    override suspend fun saveDraft(id:Long?,changes:DraftChanges):String? = withContext(Dispatchers.IO) {
        source.connection.use { db ->
            db.autoCommit=false
            try {
                val c=changes
                val pack=if(id==null) db.scalar("""INSERT INTO film_packs(title,description,premium,cover_file)
                    VALUES (?,coalesce(?,''),coalesce(?,false),coalesce(?,'default.png')) RETURNING id""",c.title,c.description,c.premium,c.cover)
                else db.scalar("""UPDATE film_packs SET title=coalesce(?,title),description=coalesce(?,description),
                    premium=coalesce(?,premium),cover_file=coalesce(?,cover_file) WHERE id=? RETURNING id""",c.title,c.description,c.premium,c.cover,id)
                if(pack==null){ db.rollback(); return@use null }
                c.isAuthor?.let { db.scalar("""UPDATE film_packs SET is_author=?,
                    cover_file=CASE WHEN ?=false AND cover_file='default.png' THEN 'genre-default.jpg' ELSE cover_file END
                    WHERE id=? RETURNING id""",it,it,pack) }
                c.jointOnly?.let { flag ->
                    if(flag && db.scalar("SELECT 1 FROM deck_schedule WHERE pack_id=?",pack)!=null) throw EditorInput("Remove schedule first")
                    db.scalar("UPDATE film_packs SET joint_only=? WHERE id=? RETURNING id",flag,pack)
                }
                c.items?.let { items ->
                    val ids=items.map { db.resolve(it) }
                    if(ids.distinct().size!=ids.size) throw EditorInput("Duplicate card in pack")
                    db.prepareStatement("DELETE FROM pack_films WHERE pack_id=?").use { q -> q.setLong(1,pack);q.executeUpdate() }
                    db.prepareStatement("INSERT INTO pack_films(pack_id,film_id,position) VALUES(?,?,?)").use { q ->
                        ids.forEachIndexed { index,card -> q.setLong(1,pack);q.setLong(2,card);q.setInt(3,index+1);q.addBatch() }
                        q.executeBatch()
                    }
                }
                val result=db.prepareStatement("SELECT to_jsonb(p) FROM joint_editor p WHERE id=?").use { q ->
                    q.setLong(1,pack);q.executeQuery().use { it.next();it.getString(1) }
                }
                db.commit()
                result
            } catch(e:Exception){db.rollback();throw e}
        }
    }
}
