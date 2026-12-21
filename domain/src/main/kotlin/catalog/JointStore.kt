package catalog

import catalog.film.CatalogCard

class JointError(val code:String): RuntimeException(code)
enum class JointAction { CATALOG, CREATE, JOIN, STATE, VOTE, MATCHES, NEXT, LEAVE, REWARD }
data class JointRequest(
    val action:JointAction, val roomId:Long=0, val type:String="films", val packId:Long?=null,
    val code:String="", val filmId:Long=0, val decision:String="", val round:Int=0,
    val eventId:String="", val offset:Int=0, val limit:Int=40, val etag:String?=null,
    val capacity:Int=2, val localName:String?=null, val seat:Int?=null
)
data class JointResult(val json:String, val cards:List<CatalogCard> = emptyList(), val tag:String?=null)
interface JointStore {
    suspend fun joint(user:Long, request:JointRequest):JointResult = throw JointError("UNAVAILABLE")
}
