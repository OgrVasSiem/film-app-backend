package api.plugins

import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.util.AttributeKey

val PublicOriginKey = AttributeKey<String>("PublicOrigin")

// Resolved once per call; PUBLIC_BASE_URL wins over the client-supplied Host header.
fun Application.configurePublicOrigin(baseUrl: String?) {
    intercept(ApplicationCallPipeline.Plugins) {
        val origin = baseUrl
            ?: (call.request.local.scheme + "://" + (call.request.headers["Host"] ?: call.request.local.remoteHost))
        call.attributes.put(PublicOriginKey, origin)
    }
}
