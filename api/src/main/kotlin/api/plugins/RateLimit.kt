package api.plugins

import api.dto.ErrorResponse
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import java.util.concurrent.ConcurrentHashMap

internal class SlidingWindowLimiter(private val limit: Int, private val windowMillis: Long) {
    private val hits = ConcurrentHashMap<String, ArrayDeque<Long>>()

    fun allow(key: String): Boolean {
        val now = System.currentTimeMillis()
        if (hits.size > 10_000) {
            hits.entries.removeIf { (_, queue) -> queue.isEmpty() || now - queue.last() >= windowMillis }
        }
        var allowed = false
        hits.compute(key) { _, queue ->
            val window = queue ?: ArrayDeque()
            while (window.isNotEmpty() && now - window.first() >= windowMillis) window.removeFirst()
            if (window.size < limit) {
                window.addLast(now)
                allowed = true
            }
            if (window.isEmpty()) null else window
        }
        return allowed
    }
}

// Second line of defence behind the edge nginx limit_req. Behind the proxy all
// clients share one remote address, so this cap must stay above the aggregate
// legitimate auth traffic; per-login throttling in authRoutes stops brute force.
fun Application.configureAuthRateLimit() {
    val perAddress = SlidingWindowLimiter(limit = 240, windowMillis = 60_000)
    intercept(ApplicationCallPipeline.Plugins) {
        val path = call.request.path()
        if (call.request.httpMethod == HttpMethod.Post && (path == "/api/auth/start" || path == "/api/auth/login")) {
            if (!perAddress.allow(call.request.local.remoteAddress)) {
                call.response.header("Retry-After", "60")
                call.respond(HttpStatusCode.TooManyRequests, ErrorResponse("RATE_LIMITED", "Too many requests, try again later"))
                finish()
            }
        }
    }
}
