package database.premium

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal class RuStoreException(message: String) : RuntimeException(message)

internal data class RuSubscription(val expiryMillis: Long, val autoRenewing: Boolean, val cancelReason: Int?)
internal data class RuInvoice(val purchaseId: String, val status: String, val itemCode: String)

internal interface RuStoreApi {
    suspend fun subscription(productId: String, purchaseId: String, sandbox: Boolean): RuSubscription?
    suspend fun invoice(invoiceId: String, sandbox: Boolean): RuInvoice?
}

internal class HttpRuStoreApi(
    private val baseUrl: String,
    private val keyId: String,
    privateKey: String,
    private val packageName: String
) : RuStoreApi {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build()
    private val key = parsePrivateKey(privateKey)
    private val encoder = Base64.getEncoder()
    @Volatile private var token: String? = null
    @Volatile private var tokenExpires: Instant = Instant.EPOCH

    override suspend fun subscription(productId: String, purchaseId: String, sandbox: Boolean): RuSubscription? =
        providerCall {
            val prefix = if (sandbox) "/public/sandbox" else "/public"
            val body = get("$prefix/v5/subscription/$packageName/$productId/$purchaseId") ?: return@providerCall null
            RuSubscription(
                expiryMillis = body.getValue("expiryTimeMillis").jsonPrimitive.content.toLong(),
                autoRenewing = body["autoRenewing"]?.jsonPrimitive?.booleanOrNull ?: false,
                cancelReason = body["cancelReason"]?.jsonPrimitive?.intOrNull
            )
        }

    override suspend fun invoice(invoiceId: String, sandbox: Boolean): RuInvoice? =
        providerCall {
            val prefix = if (sandbox) "/public/sandbox" else "/public"
            val body = get("$prefix/v2/invoices/$invoiceId") ?: return@providerCall null
            RuInvoice(
                purchaseId = body.getValue("purchaseId").jsonPrimitive.content,
                status = body.getValue("invoiceStatus").jsonPrimitive.content,
                itemCode = body.getValue("order").jsonObject.getValue("itemCode").jsonPrimitive.content
            )
        }

    private suspend fun <T> providerCall(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            org.slf4j.LoggerFactory.getLogger("RuStore").warn("RuStore request failed: {}", e.javaClass.simpleName)
            throw RuStoreException("Provider unavailable or invalid response")
        }
    }

    private fun get(path: String): JsonObject? {
        repeat(2) { attempt ->
            val request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Public-Token", currentToken())
                .timeout(Duration.ofSeconds(20)).GET().build()
            val response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
            if (response.statusCode() == 429 || response.statusCode() >= 500) {
                org.slf4j.LoggerFactory.getLogger("RuStore").warn("RuStore HTTP {}", response.statusCode())
                throw RuStoreException("Provider unavailable")
            }
            if (response.statusCode() == 404) return null
            val json = Json.parseToJsonElement(response.body()).jsonObject
            if (response.statusCode() == 200 && json["code"]?.jsonPrimitive?.content == "OK")
                return json["body"]?.jsonObject
            val message = json["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (attempt == 0 && message.contains("expired", ignoreCase = true)) {
                tokenExpires = Instant.EPOCH
                return@repeat
            }
            if (message.contains("not found", ignoreCase = true)) return null
            throw RuStoreException("RuStore API error: $message (HTTP ${response.statusCode()})")
        }
        throw RuStoreException("RuStore API error: token expired")
    }

    private fun currentToken(): String {
        val cached = token
        if (cached != null && Instant.now().isBefore(tokenExpires)) return cached
        synchronized(this) {
            val again = token
            if (again != null && Instant.now().isBefore(tokenExpires)) return again
            return fetchToken()
        }
    }

    private fun fetchToken(): String {
        val timestamp = OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        val signature = Signature.getInstance("SHA512withRSA").apply {
            initSign(key)
            update((keyId + timestamp).toByteArray(StandardCharsets.UTF_8))
        }.sign()
        val body = buildJsonObject {
            put("keyId", keyId)
            put("timestamp", timestamp)
            put("signature", encoder.encodeToString(signature))
        }.toString()
        val request = HttpRequest.newBuilder(URI.create("$baseUrl/public/auth/"))
            .header("Content-Type", "application/json")
            .timeout(Duration.ofSeconds(20))
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        val json = runCatching { Json.parseToJsonElement(response.body()).jsonObject }.getOrNull()
        if (response.statusCode() != 200 || json?.get("code")?.jsonPrimitive?.content != "OK")
            throw RuStoreException("RuStore auth failed: ${json?.get("message")?.jsonPrimitive?.contentOrNull ?: "HTTP ${response.statusCode()}"}")
        val auth = json.getValue("body").jsonObject
        token = auth.getValue("jwe").jsonPrimitive.content
        tokenExpires = Instant.now().plusSeconds(auth["ttl"]?.jsonPrimitive?.longOrNull ?: 900).minusSeconds(60)
        return token!!
    }

    private fun parsePrivateKey(value: String): PrivateKey {
        val base64 = value
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replace("\\n", "")
            .replace(Regex("\\s"), "")
        val bytes = Base64.getDecoder().decode(base64)
        return KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(bytes))
    }
}
