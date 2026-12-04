package catalog.packs

data class ImportEvent(
    val filmId: Long,
    val title: String,
    val result: String
)

data class PackResult(
    val state: String,
    val events: List<ImportEvent> = emptyList()
)

interface PackAdmin : PackEditor {
    suspend fun clearDecisions(userId: Long): PackResult

    suspend fun backfill(packId: Long): PackResult

    suspend fun sync(packId: Long): PackResult

    suspend fun publish(packId: Long): PackResult

    suspend fun saveCover(
        file: String,
        bytes: ByteArray
    ): Boolean

    suspend fun deleteCover(file: String): Boolean
}