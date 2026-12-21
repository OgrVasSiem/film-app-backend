package database

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import database.migration.DatabaseMigrator
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import kotlin.test.assertEquals

class RatingMigrationTest {
    @Test fun existingRatingsAndAveragesScaleOnce() {
        PostgreSQLContainer(DockerImageName.parse("postgres:17")).use { pg ->
            pg.start()
            HikariDataSource(HikariConfig().apply {
                jdbcUrl=pg.jdbcUrl
                username=pg.username
                password=pg.password
            }).use { pool ->
                Flyway.configure().dataSource(pool).target("37").load().migrate()
                pool.connection.use { db ->
                    db.createStatement().use { q ->
                        q.execute("INSERT INTO accounts(login) SELECT 'rating_'||n FROM generate_series(1,5) n")
                        for(s in listOf("public","series")) {
                            q.execute("""INSERT INTO $s.films(title,release_year,rating_kp) VALUES('Scale',2020,7.6);
                                INSERT INTO $s.film_ratings(account_id,film_id,rating)
                                SELECT a.id,f.id,right(a.login,1)::int FROM accounts a CROSS JOIN $s.films f
                                WHERE a.login LIKE 'rating_%' AND f.title='Scale'""")
                        }
                        repeat(2) { DatabaseMigrator(pool).migrate() }
                        for(s in listOf("public","series")) {
                            q.executeQuery("""SELECT string_agg(r.rating::text,',' ORDER BY r.rating),f.user_rating_avg,
                                f.user_rating_count,f.rating_kp FROM $s.film_ratings r JOIN $s.films f ON f.id=r.film_id
                                WHERE f.title='Scale' GROUP BY f.id""").use {
                                it.next()
                                assertEquals("2,4,6,8,10",it.getString(1))
                                assertEquals(6.0,it.getDouble(2))
                                assertEquals(5,it.getInt(3))
                                assertEquals(7.6,it.getDouble(4))
                            }
                        }
                    }
                }
            }
        }
    }
}
