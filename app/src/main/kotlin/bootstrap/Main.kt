package bootstrap

import api.plugins.configureAuthRateLimit
import api.plugins.configureErrorHandling
import api.plugins.configurePublicOrigin
import api.plugins.configureRequestLogging
import api.plugins.configureSerialization
import api.routes.configureRouting
import catalog.recommendations.PeriodWindow
import config.AppConfig
import database.Database
import io.ktor.server.application.ApplicationStarted
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.engine.addShutdownHook
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.sql.SQLException
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import org.slf4j.LoggerFactory
import api.plugins.configureRequestId

private val logger = LoggerFactory.getLogger("Application")

fun main() {
    val config = AppConfig.fromEnvironment()
    PeriodWindow.zone = config.catalogZone
    val database = Database(config.database, config.poiskkinoKey, config.poiskkinoRegion, config.rustore)
    val maintenance = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    try {
        database.checkConnection()
        database.migrate()

        val server = embeddedServer(
            factory = Netty,
            host = config.server.host,
            port = config.server.port
        ) {
            configureRequestLogging()
            configureSerialization()
            configurePublicOrigin(config.publicBaseUrl)
            configureAuthRateLimit()
            configureRouting(database.filmStore, database.seriesStore, database.packAdmin, database.seriesAdmin, config.adminKey, database.premiumStore)
            routing {
                get("/health/ready") {
                    val ready = withContext(Dispatchers.IO) {
                        try {
                            database.checkConnection()
                            true
                        } catch (_: SQLException) {
                            false
                        }
                    }
                    call.respond(if (ready) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable)
                }
            }
            configureRequestId()
            configureErrorHandling()
        }

        server.monitor.subscribe(ApplicationStarted) {
            logger.info(
                "Server started on {}:{}",
                config.server.host,
                config.server.port
            )
        }

        maintenance.launch {
            while (isActive) {
                delay(1.hours)
                try {
                    database.filmStore.purgeExpiredSessions()
                } catch (error: SQLException) {
                    logger.warn("Session purge failed", error)
                }
            }
        }
        maintenance.launch {
            while (isActive) {
                delay(1.minutes)
                try {
                    database.premiumStore.expireOverdue()
                } catch (error: SQLException) {
                    logger.warn("Subscription expiry sweep failed", error)
                }
            }
        }
        maintenance.launch {
            while (isActive) {
                delay(6.hours)
                try {
                    val removed = database.filmStore.purgeInactiveAccounts(days = 21)
                    if (removed > 0) logger.info("Purged {} inactive anonymous accounts", removed)
                } catch (error: SQLException) {
                    logger.warn("Inactive account purge failed", error)
                }
            }
        }

        server.monitor.subscribe(ApplicationStopped) {
            maintenance.cancel()
            database.close()
            logger.info("Server stopped. Database pool closed.")
        }

        server.addShutdownHook {
            server.stop(
                gracePeriodMillis = 1_000,
                timeoutMillis = 5_000
            )
        }

        server.start(wait = true)
    } catch (error: Throwable) {
        maintenance.cancel()
        database.close()
        throw error
    }
}
