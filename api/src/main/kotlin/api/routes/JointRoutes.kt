package api.routes

import api.auth.requireAccount
import api.dto.ErrorResponse
import api.film.response
import catalog.*
import catalog.JointAction.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable private data class CreateRoom(val contentType:String="films",val packId:Long?=null,val capacity:Int=2,val localName:String?=null)
@Serializable private data class JoinRoom(val code:String)
@Serializable private data class Swipe(val decision:String,val round:Int,val seat:Int?=null)
@Serializable private data class NextRound(val round:Int)
@Serializable private data class Reward(val type:String,val eventId:String)

private val joinLimiter=api.plugins.SlidingWindowLimiter(15,60_000)

private suspend fun ApplicationCall.executeJoint(store:FilmStore, command:suspend ApplicationCall.()->JointRequest) {
    val account=requireAccount(store) ?: return
    response.header(HttpHeaders.CacheControl,"private, no-cache")
    try {
        val req=command()
        if(req.action==JOIN && !joinLimiter.allow(account.id.toString())) throw JointError("RATE_LIMITED")
        val result=store.joint(account.id,req)
        result.tag?.let { response.header(HttpHeaders.ETag,it) }
        if(result.json.isEmpty()) return respond(HttpStatusCode.NotModified)
        if(req.action==LEAVE) return respond(HttpStatusCode.NoContent)
        val body=Json.parseToJsonElement(result.json).jsonObject
        if(req.action==STATE || req.action==MATCHES) {
            val cards=JsonArray(result.cards.map { Json.encodeToJsonElement(it.response(this)) })
            respond(JsonObject(body+("cards" to cards)))
        } else respond(body)
    } catch(e:JointError) {
        val status=when(e.code) {
            "NOT_FOUND","CARD_NOT_FOUND" -> HttpStatusCode.NotFound
            "HOST_ONLY","PREMIUM_REQUIRED" -> HttpStatusCode.Forbidden
            "RATE_LIMITED","LIMIT_REACHED","PARTNER_LIMIT_REACHED" -> HttpStatusCode.TooManyRequests
            "INVALID_SEAT","INVALID_ROOM","INVALID_TYPE","INVALID_DECISION","INVALID_EVENT","INVALID_PAGE" -> HttpStatusCode.BadRequest
            else -> HttpStatusCode.Conflict
        }
        respond(status,ErrorResponse(e.code,e.code))
    }
}

private fun ApplicationCall.page(action:JointAction):JointRequest {
    fun number(key:String,default:Int,range:IntRange)=request.queryParameters[key]?.let {
        it.toIntOrNull()?.takeIf { n->n in range } ?: throw JointError("INVALID_PAGE")
    } ?: default
    return JointRequest(action,positiveId(),offset=number("offset",0,0..1000000),limit=number("limit",40,1..40),
        etag=request.headers[HttpHeaders.IfNoneMatch])
}
internal fun Route.jointRoutes(store:FilmStore) {
    route("/joint") {
        get("/catalog") { call.executeJoint(store) { JointRequest(CATALOG,type=request.queryParameters["contentType"] ?: "films") } }
        post("/rooms") { call.executeJoint(store) {
            val form=receive<CreateRoom>()
            JointRequest(CREATE,type=form.contentType,packId=form.packId,capacity=form.capacity,localName=form.localName)
        } }
        post("/rooms/join") { call.executeJoint(store) {
            val code = receive<JoinRoom>().code.trim().uppercase()
            if (!code.matches(Regex("[A-Z0-9]{6}"))) throw JointError("NOT_FOUND")
            JointRequest(JOIN, code=code)
        } }
        post("/reward") { call.executeJoint(store) {
            val reward=receive<Reward>()
            if(reward.type!="EXTRA_SESSION") throw JointError("INVALID_EVENT")
            JointRequest(REWARD,eventId=reward.eventId)
        } }
        route("/rooms/{id}") {
            get("/state") { call.executeJoint(store) { page(STATE) } }
            get("/matches") { call.executeJoint(store) { page(MATCHES) } }
            put("/cards/{filmId}") { call.executeJoint(store) {
                val body=receive<Swipe>()
                val card=parameters["filmId"]?.toLongOrNull() ?: throw JointError("CARD_NOT_FOUND")
                JointRequest(VOTE,positiveId(),filmId=card,decision=body.decision,round=body.round,seat=body.seat)
            } }
            post("/new-round") { call.executeJoint(store) { JointRequest(NEXT,positiveId(),round=receive<NextRound>().round) } }
            delete { call.executeJoint(store) { JointRequest(LEAVE,positiveId()) } }
        }
    }
}
