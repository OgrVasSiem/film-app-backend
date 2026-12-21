package api.library

import api.auth.requireAccount
import api.film.FilmResponse
import api.film.response
import api.recommendations.pageLimit
import catalog.FilmStore
import catalog.library.*
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import java.time.Instant

@Serializable private data class Section(val totalCount: Long,val items: List<FilmResponse>)
@Serializable private data class Group(val key:String,val names:List<String>,val filmIds:List<Long>,val kind:String)
@Serializable private data class Overview(val sections: Map<String,Section>, val jointMatches: List<FilmResponse>, val jointGroups:List<Group>)
@Serializable private data class Page(val items: List<FilmResponse>,val nextCursor: String?)

internal fun Route.libraryPageRoutes(store: FilmStore, prefix: String = "") {
    get("/library/overview") {
        val user = call.requireAccount(store) ?: return@get
        val sections = store.overview(user.id).map { (status,s) ->
            status.name to Section(s.totalCount,s.films.map { it.response(call) })
        }.toMap()
        val matches = store.jointMatches(user.id).map { it.response(call) }
        val groups=store.matchGroups(user.id).map { Group(it.key,it.names,it.filmIds,it.kind) }
        call.respond(Overview(sections, matches, groups))
    }
    get("/library/page") {
        val user = call.requireAccount(store) ?: return@get
        val params = call.request.queryParameters
        val status = FilmStatus.entries.find { it.name == params["status"] } ?: throw BadRequestException("Invalid status")
        val limit = call.pageLimit()
        val genre = params["genre"]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val sort = params["sort"]?.let { raw -> LibrarySort.entries.find { it.name == raw }
            ?: throw BadRequestException("Invalid sort") } ?: LibrarySort.ADDED_DESC
        val scope = if (genre == null && sort == LibrarySort.ADDED_DESC) prefix else {
            val filter = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(genre.orEmpty().toByteArray())
            prefix + sort.name + "|" + filter + "|"
        }
        val byYear = sort == LibrarySort.YEAR_ASC || sort == LibrarySort.YEAR_DESC
        val cursor = params["cursor"]?.let {
            if (!it.startsWith(scope)) throw BadRequestException("Invalid cursor")
            val parts = it.removePrefix(scope).split('|')
            if (parts.size != (if (byYear) 4 else 3) || parts[0] != status.name) throw BadRequestException("Invalid cursor")
            val time = runCatching { Instant.parse(parts[1]) }.getOrNull() ?: throw BadRequestException("Invalid cursor")
            if (time.epochSecond !in 0..253402300799L) throw BadRequestException("Invalid cursor")
            val year = if (byYear && parts[3] != "null") parts[3].toIntOrNull()?.takeIf { y -> y in 1..9999 } ?: throw BadRequestException("Invalid cursor") else null
            LibraryCursor(time,parts[2].toLongOrNull()?.takeIf { id -> id>0 } ?: throw BadRequestException("Invalid cursor"),year)
        }
        val rows = store.libraryPage(user.id,status,cursor,limit+1,genre,sort)
        val page = rows.take(limit)
        call.respond(Page(page.map { it.film.response(call) },if(rows.size>limit) page.last().let {
            "${scope}${status.name}|${it.time}|${it.film.id}" + if (byYear) "|${it.film.fields.year}" else ""
        } else null))
    }
}
