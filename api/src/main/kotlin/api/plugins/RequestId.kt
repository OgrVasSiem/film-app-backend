package api.plugins

import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.callid.CallId
import java.util.UUID

fun Application.configureRequestId() {
    install(CallId) {
        generate {
            UUID.randomUUID().toString()
        }

        verify { id ->
            id.length in 1..64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }
        }

        replyToHeader("X-Request-Id")
    }
}