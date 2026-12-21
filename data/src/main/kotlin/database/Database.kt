package database

import catalog.recommendations.PeriodWindow
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import database.migration.DatabaseMigrator
import org.slf4j.LoggerFactory
import java.io.Closeable

class Database(
    config: DatabaseConfig,
    poiskkinoKey: String,
    poiskkinoRegion: String?,
    rustore: RuStoreConfig
) : Closeable {
    private val logger = LoggerFactory.getLogger(Database::class.java)

    private val pool = HikariDataSource(
        HikariConfig().apply {
            jdbcUrl = config.url
            addDataSourceProperty("options", "-c film.catalog_zone=" + PeriodWindow.zone.id)
            username = config.user
            password = config.password

            maximumPoolSize = config.maximumPoolSize
            minimumIdle = config.minimumIdle
            connectionTimeout = 5_000
            validationTimeout = 2_000

            poolName = "DatabasePool"
        }
    )

    private val seriesPool = HikariDataSource(HikariConfig().apply {
        jdbcUrl = config.url
        addDataSourceProperty("options", "-c film.catalog_zone=" + PeriodWindow.zone.id)
        username = config.user
        password = config.password
        maximumPoolSize = config.maximumPoolSize
        minimumIdle = 0
        connectionInitSql = "SET search_path TO series,public"
        poolName = "SeriesPool"
    })
    val seriesStore: catalog.FilmStore = PostgresFilmStore(seriesPool, "series")
    val seriesAdmin: catalog.packs.PackAdmin = database.importer.PostgresPackAdmin(seriesPool, poiskkinoKey, true, poiskkinoRegion)
    val filmStore: catalog.FilmStore = PostgresFilmStore(pool)
    val packAdmin: catalog.packs.PackAdmin = database.importer.PostgresPackAdmin(pool, poiskkinoKey, region = poiskkinoRegion)
    val premiumStore: catalog.premium.PremiumStore = database.premium.PostgresPremiumStore(
        source = pool,
        rustore = if (rustore.enabled) database.premium.HttpRuStoreApi(rustore.baseUrl, rustore.keyId!!, rustore.privateKey!!, rustore.packageName) else null,
        products = rustore.products,
        devMode = rustore.devMode
    )

    fun migrate() {
        DatabaseMigrator(pool).migrate()
        installCatalogMedia(pool)
    }

    fun checkConnection() {
        pool.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.queryTimeout = 5

                statement.executeQuery("SELECT 1").use { result ->
                    check(result.next() && result.getInt(1) == 1)
                    logger.debug("PostgreSQL connection OK")
                }
            }
        }
    }

    override fun close() {
        seriesPool.close()
        pool.close()
    }
}
