package catalog.packs

data class DraftItem(val id:Long?,val title:String?,val year:Int?)
data class DraftChanges(val title:String?,val description:String?,val premium:Boolean?,val cover:String?,val items:List<DraftItem>?,val jointOnly:Boolean?=null,val isAuthor:Boolean?=null)
class EditorInput(message:String):RuntimeException(message)
interface PackEditor {
    suspend fun editorPacks(jointOnly:Boolean?=null):String
    suspend fun editorPack(id:Long):String?
    suspend fun searchCards(query:String):String
    suspend fun saveDraft(id:Long?, changes:DraftChanges):String?
    suspend fun deletePack(id:Long):Boolean
    suspend fun unpublish(id:Long):Boolean
    suspend fun schedule():String
    suspend fun assign(kind:String,date:java.time.LocalDate,id:Long?):Boolean
    suspend fun coverNames():String
}
