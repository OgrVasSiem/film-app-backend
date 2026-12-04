package api.packs

import kotlinx.serialization.Serializable

@Serializable internal data class CatalogSection(
    val key: String,
    val state: String,
    val availableCount: Long,
    val periodStart: String?,
    val nextRefreshAt: String?,
    val coverUrl: String? = null, val title: String? = null
)
