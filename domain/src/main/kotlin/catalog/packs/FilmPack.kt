package catalog.packs

data class FilmPack(
    val id: Long,
    val title: String,
    val description: String,
    val premium: Boolean,
    val coverFile: String,
    val isCompleted: Boolean,
    val availableCount: Long,
    val isAuthor:Boolean=true, val likesCount:Long=0, val likedByMe:Boolean=false,
    val totalCount:Long=0, val preview:List<Preview> = emptyList()
)

data class Preview(val id:Long,val title:String,val posterUrl:String,val year:Int)
