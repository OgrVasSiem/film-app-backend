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
                        INSERT INTO $schema.films(title,release_year,description,poster_url,genres)
                        SELECT 'Cat '||n,2021,'example','$poster','{комедия}' FROM generate_series(1,12) n;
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
            }
        }
    }
}
