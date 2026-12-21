package api.admin

import api.dto.ErrorResponse
import api.routes.positiveId
import catalog.packs.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.plugins.*
import io.ktor.server.request.receive
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import java.time.LocalDate

@Serializable private data class Item(val id:Long?=null,val title:String?=null,val year:Int?=null)
@Serializable private data class Form(val title:String?=null,val description:String?=null,val premium:Boolean?=null,val coverFile:String?=null,val items:List<Item>?=null,val jointOnly:Boolean?=null,val isAuthor:Boolean?=null)
@Serializable private data class Assignment(val packId:Long)

private suspend fun ApplicationCall.editor(secret:String,action:suspend ()->Unit) {
    if(!hasAdminKey(secret)) {
        respond(HttpStatusCode.Unauthorized,ErrorResponse("UNAUTHORIZED","Admin key required"))
        return
    }
    try { action() } catch(e:EditorInput){respond(HttpStatusCode.BadRequest,ErrorResponse("INVALID_EDIT",e.message.orEmpty()))}
}
private suspend fun ApplicationCall.save(store:PackEditor,id:Long?) {
    val f=receive<Form>()
    if((id==null && f.title==null) || f.title?.isBlank()==true) throw EditorInput("Title required")
    if(f.coverFile!=null && !Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,154}\\.(png|jpg|jpeg|webp)").matches(f.coverFile)) throw EditorInput("Invalid cover filename")
    val items=f.items?.map {
        if(it.id!=null && (it.id<=0 || it.title!=null || it.year!=null) ||
            it.id==null && (it.title.isNullOrBlank() || it.year==null || it.year !in 1..9999)) throw EditorInput("Use id or title and year")
        DraftItem(it.id,it.title,it.year)
    }
    val result=store.saveDraft(id,DraftChanges(f.title?.trim(),f.description,f.premium,f.coverFile,items,f.jointOnly,f.isAuthor)) ?: throw NotFoundException()
    respondText(result,ContentType.Application.Json,if(id==null) HttpStatusCode.Created else HttpStatusCode.OK)
}
private fun ApplicationCall.slot():Pair<String,LocalDate>{
    val kind=parameters["kind"]
    val date=runCatching { LocalDate.parse(parameters["date"]) }.getOrNull() ?: throw EditorInput("Use YYYY-MM-DD")
    if(kind!="HOLIDAY" && kind!="MONTH" || kind=="MONTH" && date.dayOfMonth!=1) throw EditorInput("Use HOLIDAY or MONTH (first day of month)")
    return kind!! to date
}
internal fun Route.editorRoutes(store:PackEditor,secret:String,path:String){
    if(path=="/admin/packs") get("/admin/pack-covers"){call.editor(secret){call.respondText(store.coverNames(),ContentType.Application.Json)}}
    route(path){
        get { call.editor(secret){call.respondText(store.editorPacks(call.request.queryParameters["jointOnly"]?.let { it.toBooleanStrictOrNull() ?: throw EditorInput("Invalid jointOnly") }),ContentType.Application.Json)} }
        post { call.editor(secret){call.save(store,null)} }
        get("/{id}") { call.editor(secret){call.respondText(store.editorPack(call.positiveId()) ?: throw NotFoundException(),ContentType.Application.Json)} }
        delete("/{id}"){call.editor(secret){if(!store.deletePack(call.positiveId())) throw NotFoundException();call.respond(HttpStatusCode.NoContent)}}
        patch("/{id}") { call.editor(secret){call.save(store,call.positiveId())} }
        post("/{id}/unpublish"){call.editor(secret){if(!store.unpublish(call.positiveId())) throw NotFoundException();call.respond(HttpStatusCode.NoContent)}}
        get("/cards"){call.editor(secret){call.respondText(store.searchCards(call.request.queryParameters["q"].orEmpty()),ContentType.Application.Json)}}
        get("/schedule"){call.editor(secret){call.respondText(store.schedule(),ContentType.Application.Json)}}
        put("/schedule/{kind}/{date}"){call.editor(secret){
            val (kind,date)=call.slot()
            if(!store.assign(kind,date,call.receive<Assignment>().packId)) throw NotFoundException()
            call.respond(HttpStatusCode.NoContent)
        }}
        delete("/schedule/{kind}/{date}"){call.editor(secret){
            val (kind,date)=call.slot()
            if(!store.assign(kind,date,null)) throw NotFoundException()
            call.respond(HttpStatusCode.NoContent)
        }}
    }
}
