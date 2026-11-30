package catalog.packs

data class FilmPack(
    val id: Long,
    val title: String,
    val description: String,
    val premium: Boolean,
    val coverFile: String,
    val isCompleted: Boolean,
    val availableCount: Long
)
