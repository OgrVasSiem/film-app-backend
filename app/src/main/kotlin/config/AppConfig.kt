package config

import database.DatabaseConfig
import database.RuStoreConfig
import java.time.Period
import java.time.ZoneId

data class ServerConfig(
    val host: String,
    val port: Int
) {
    init {
        require(host.isNotBlank()) {
            "SERVER_HOST must not be blank"
        }
        require(port in 1..65535) {
            "SERVER_PORT must be between 1 and 65535"
        }
    }
}

class AppConfig(
    val server: ServerConfig,
    val database: DatabaseConfig,
    val publicBaseUrl: String?,
    val adminKey: String,
    val poiskkinoKey: String,
    val poiskkinoRegion: String?,
    val catalogZone: ZoneId,
    val rustore: RuStoreConfig
) {
    init {
        require(publicBaseUrl == null || publicBaseUrl.matches(Regex("https?://[^\\s/]+"))) {
            "PUBLIC_BASE_URL must be an http(s) origin without trailing slash"
        }
    }

    companion object {
        fun fromEnvironment(): AppConfig {
            return AppConfig(
                server = ServerConfig(
                    host = System.getenv("SERVER_HOST") ?: "127.0.0.1",
                    port = intEnvironment("SERVER_PORT", default = 8080)
                ),
                database = DatabaseConfig(
                    url = requiredEnvironment("DB_URL"),
                    user = requiredEnvironment("DB_USER"),
                    password = requiredEnvironment("DB_PASSWORD"),
                    maximumPoolSize = intEnvironment(
                        "DB_POOL_SIZE",
                        default = 5
                    ),
                    minimumIdle = intEnvironment(
                        "DB_MIN_IDLE",
                        default = 1
                    )
                ),
                publicBaseUrl = System.getenv("PUBLIC_BASE_URL")?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() },
                adminKey = System.getenv("CATALOG_ADMIN_KEY").orEmpty(),
                poiskkinoKey = System.getenv("POISKKINO_API_KEY").orEmpty(),
                poiskkinoRegion = System.getenv("POISKKINO_REGION")?.trim()?.takeIf { it.isNotEmpty() },
                catalogZone = zoneEnvironment("CATALOG_TIME_ZONE", default = "Europe/Moscow"),
                rustore = RuStoreConfig(
                    keyId = System.getenv("RUSTORE_KEY_ID")?.trim()?.takeIf { it.isNotEmpty() },
                    privateKey = System.getenv("RUSTORE_SERVICE_KEY")?.trim()?.takeIf { it.isNotEmpty() },
                    packageName = System.getenv("RUSTORE_PACKAGE_NAME")?.trim()?.takeIf { it.isNotEmpty() } ?: "com.example.film_app_mobile",
                    products = mapOf(
                        "RUSTORE_PRODUCT_MONTH" to Period.ofMonths(1),
                        "RUSTORE_PRODUCT_QUARTER" to Period.ofMonths(3),
                        "RUSTORE_PRODUCT_YEAR" to Period.ofYears(1)
                    ).mapNotNull { (name, period) ->
                        System.getenv(name)?.trim()?.takeIf { it.isNotEmpty() }?.let { it to period }
                    }.toMap(),
                    devMode = System.getenv("RUSTORE_DEV_MODE")?.trim().toBoolean(),
                    baseUrl = System.getenv("RUSTORE_API_BASE")?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: "https://public-api-m.rustore.ru"
                )
            )
        }
    }
}

private fun zoneEnvironment(name: String, default: String): ZoneId {
    val value = System.getenv(name)?.takeIf { it.isNotBlank() } ?: default
    return try {
        ZoneId.of(value)
    } catch (error: java.time.DateTimeException) {
        error("$name is not a valid time zone: $value")
    }
}

private fun requiredEnvironment(name: String): String {
    return System.getenv(name)
        ?.takeIf { it.isNotBlank() }
        ?: error("$name is not set or is blank")
}

private fun intEnvironment(name: String, default: Int): Int {
    val value = System.getenv(name) ?: return default

    return value.toIntOrNull()
        ?: error("$name must be an integer")
}