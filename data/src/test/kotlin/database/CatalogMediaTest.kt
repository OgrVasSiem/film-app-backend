package database

import catalog.library.FilmStatus
import com.zaxxer.hikari.*
import database.migration.DatabaseMigrator
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import kotlin.test.*

class CatalogMediaTest {
    @Test fun catalogAndProfile() = runBlocking<Unit> {
        PostgreSQLContainer(DockerImageName.parse("postgres:17")).use { pg ->
            pg.start()
            HikariDataSource(HikariConfig().apply {
                jdbcUrl=pg.jdbcUrl
                username=pg.username
                password=pg.password
            }).use { pool ->
                DatabaseMigrator(pool).migrate()
                installCatalogMedia(pool)
                val store=PostgresFilmStore(pool)
                val a=store.start().account
                val b=store.start().account
                val preset=assertNotNull(store.avatar(a.id,"dino-4"))
                assertNull(store.changeAvatar(a.id,null,byteArrayOf(1)))
                val photo=assertNotNull(store.changeAvatar(a.id,null,preset.bytes))
                assertNotNull(store.avatar(a.id,photo.avatarId))
                assertNull(store.avatar(b.id,photo.avatarId))
                assertEquals("dino-2",store.changeAvatar(a.id,"dino-2",null)?.avatarId)
                assertNull(store.avatar(a.id,photo.avatarId))
                val poster="/api/posters/"+"a".repeat(64)+".jpg"
                for(schema in listOf("public","series")) pool.connection.use { db ->
                    db.createStatement().execute("""INSERT INTO media_assets(path,mime_type,data)
                        SELECT '$poster','image/jpeg',data FROM media_assets WHERE path='/api/avatars/dino-4' ON CONFLICT DO NOTHING;
                        INSERT INTO media_assets(path,mime_type,data) VALUES('/api/pack-covers/example.jpg','image/jpeg','x') ON CONFLICT DO NOTHING;
                        INSERT INTO $schema.films(id,title,release_year,description,poster_url,genres) OVERRIDING SYSTEM VALUE
                        SELECT 90000+n, 'Cat '||n,2021,'example','$poster','{комедия}' FROM generate_series(1,12) n;
                        INSERT INTO $schema.film_packs(title,description,is_published,premium,cover_file)
                        VALUES('First','',true,false,'example.jpg'),('Second','',true,false,'example.jpg');
                        INSERT INTO $schema.pack_films(pack_id,film_id,position)
                        SELECT p.id,f.id,f.id FROM $schema.film_packs p CROSS JOIN $schema.films f
                        WHERE p.cover_file='example.jpg' AND f.poster_url='$poster'""")
                }
                repeat(2){installCatalogMedia(pool)}
                val packs=store.packs(a.id)
                val genre=packs.single { !it.isAuthor }
                assertEquals(12L,genre.totalCount)
                assertEquals(10,genre.preview.size)
                assertFalse(store.likePack(genre.id,a.id,true))
                val pack=packs.single { it.title=="Second" }
                assertTrue(pack.coverFile.startsWith("collage-"))
                repeat(2){assertTrue(store.likePack(pack.id,a.id,true))}
                val top=store.packs(b.id).first()
                assertEquals(pack.id,top.id)
                assertEquals(1L,top.likesCount)
                assertFalse(top.likedByMe)
                assertTrue(store.pack(pack.id,a.id)!!.likedByMe)
                repeat(2){assertTrue(store.likePack(pack.id,a.id,false))}
                assertEquals(0L,store.pack(pack.id,a.id)!!.likesCount)
                val first=store.filmPage(pack.id,a.id,null,1).single()
                assertTrue(store.setStatus(a,first.film.id,FilmStatus.WATCHED))
                assertEquals(11,store.filmPage(pack.id,a.id,null,30).size)
                assertEquals(12,store.filmPage(pack.id,a.id,null,30,true).size)
                HikariDataSource(HikariConfig().apply {
                    jdbcUrl=pg.jdbcUrl
                    username=pg.username
                    password=pg.password
                    connectionInitSql="SET search_path TO series,public"
                }).use { seriesPool ->
                    val tv=PostgresFilmStore(seriesPool,"series")
                    val id=first.film.id
                    val duplicate=store.filmPage(genre.id,a.id,null,1).single().film.id
                    pool.connection.use { db -> db.createStatement().execute(
                        "UPDATE films SET poiskkino_id=654321 WHERE id IN ($id,$duplicate)") }
                    val original=store.catalogVersion(b.id,false)
                    for (status in FilmStatus.entries) {
                        assertTrue(store.setStatus(a,id,status))
                        assertEquals(status.name,store.detail(a.id,duplicate)!!.fields.viewerStatus)
                        assertEquals(null,tv.detail(a.id,id)!!.fields.viewerStatus)
                        assertEquals(null,store.detail(b.id,id)!!.fields.viewerStatus)
                        assertTrue(store.pack(genre.id,a.id)!!.preview.none { it.id==id || it.id==duplicate })
                        assertEquals(10,store.filmPage(genre.id,a.id,null,30,true).size)
                        assertNotEquals(original,store.catalogVersion(a.id,false))
                    }
                    val head=store.filmPage(genre.id,a.id,null,3)
                    val tail=store.filmPage(genre.id,a.id,catalog.packs.FilmCursor(head.last().position,head.last().film.id),30)
                    assertEquals(10,(head+tail).distinctBy { it.film.id }.size)
                    for(item in head+tail) assertTrue(store.setStatus(a,item.film.id,FilmStatus.LATER))
                    assertTrue(store.pack(genre.id,a.id)!!.preview.isEmpty())
                assertTrue(store.filmPage(genre.id,a.id,null,1).isEmpty())
                }
            }
        }
    }
}
