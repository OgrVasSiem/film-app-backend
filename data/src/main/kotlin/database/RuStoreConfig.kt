package database

import java.time.Period

class RuStoreConfig(
    val keyId: String?,
    val privateKey: String?,
    val packageName: String,
    val products: Map<String, Period>,
    val devMode: Boolean,
    val baseUrl: String
) {
    val enabled: Boolean get() = !keyId.isNullOrBlank() && !privateKey.isNullOrBlank()

    init {
        require(packageName.isNotBlank()) { "RUSTORE_PACKAGE_NAME must not be blank" }
        require(baseUrl.matches(Regex("https?://[^\\s/]+"))) { "RUSTORE_API_BASE must be an http(s) origin without trailing slash" }
    }
}
