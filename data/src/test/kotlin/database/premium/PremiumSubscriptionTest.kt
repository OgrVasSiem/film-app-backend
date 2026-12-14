package database.premium

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import catalog.auth.Account
import database.auth.PostgresAuthStore
import database.migration.DatabaseMigrator
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant
import java.time.OffsetDateTime
import java.time.Period
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PremiumSubscriptionTest {
    private val postgres = PostgreSQLContainer(DockerImageName.parse("postgres:17"))
    private lateinit var pool: HikariDataSource
    private lateinit var mock: HttpServer
    private lateinit var rustore: RuStoreApi
    private val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val invoices = ConcurrentHashMap<String, InvoiceStub>()
    private val subscriptions = ConcurrentHashMap<String, SubStub>()
    private val products = mapOf("month" to Period.ofMonths(1), "quarter" to Period.ofMonths(3), "year" to Period.ofYears(1))
    private val packageName = "com.kinozavr.app"

    private data class InvoiceStub(val purchaseId: String, val status: String, val itemCode: String)
    private data class SubStub(val expiryMillis: Long, val autoRenewing: Boolean = true, val cancelReason: Int? = null)

    @BeforeAll
    fun setUp() {
        postgres.start()
        pool = HikariDataSource(HikariConfig().apply {
            jdbcUrl = postgres.jdbcUrl
            username = postgres.username
            password = postgres.password
        })
        DatabaseMigrator(pool).migrate()

        mock = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        mock.createContext("/") { exchange -> handle(exchange) }
        mock.start()
        val privateKeyPem = "-----BEGIN PRIVATE KEY-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(keyPair.private.encoded) +
            "\n-----END PRIVATE KEY-----"
        rustore = HttpRuStoreApi("http://127.0.0.1:${mock.address.port}", "test-key", privateKeyPem, packageName)
    }

    @AfterAll
    fun tearDown() {
        mock.stop(0)
        if (::pool.isInitialized) pool.close()
        postgres.stop()
    }

    @Test
    fun providerOutageUsesConfirmedExpiry() = runBlocking {
        val account = protectedAccount("cached_subscription")
        val id = "cached-purchase"
        val expiry = System.currentTimeMillis() + 3600000
        invoices["cached-invoice"] = InvoiceStub(id, "CONFIRMED", "month")
        subscriptions[id] = SubStub(expiry)
        assertEquals("OK", store().validate(account.id,id,"month","cached-invoice",false))
        val offline = object : RuStoreApi {
            override suspend fun subscription(productId: String,purchaseId: String,sandbox: Boolean): RuSubscription? =
                throw RuStoreException("unavailable")
            override suspend fun invoice(invoiceId: String,sandbox: Boolean): RuInvoice? =
                throw RuStoreException("unavailable")
        }
        val cache = PostgresPremiumStore(pool,offline,products,false)
        repeat(2) { assertEquals("OK",cache.sync(account.id,id,"month",Long.MAX_VALUE,false)) }
        assertEquals("OK",cache.validate(account.id,id,"month","cached-invoice",false))
        assertEquals(expiry,subscriptionExpiry(id))
        assertTrue(PostgresAuthStore(pool).accountById(account.id)!!.premium)
        forceExpiry(id,Instant.now().minusSeconds(1).toEpochMilli())
        assertEquals("PROVIDER_ERROR",cache.sync(account.id,id,"month",Long.MAX_VALUE,false))
        assertTrue(!PostgresAuthStore(pool).accountById(account.id)!!.premium)
    }

    @Test
    fun validPurchaseGrantsPremiumUntilExpiry() = runBlocking {
        val account = protectedAccount("premium_valid")
        val expiry = Instant.now().plus(Period.ofDays(30)).toEpochMilli()
        invoices["inv-1"] = InvoiceStub("p-1", "CONFIRMED", "month")
        subscriptions["p-1"] = SubStub(expiry)

        assertEquals("OK", store().validate(account.id, "p-1", "month", "inv-1", sandbox = false))
        val updated = PostgresAuthStore(pool).accountById(account.id)!!
        assertTrue(updated.premium)
        assertEquals("ACTIVE", subscriptionStatus("p-1"))
        assertEquals(expiry, subscriptionExpiry("p-1"))
    }

    @Test
    fun repeatedValidateIsIdempotent() = runBlocking {
        val account = protectedAccount("premium_repeat")
        invoices["inv-2"] = InvoiceStub("p-2", "CONFIRMED", "month")
        subscriptions["p-2"] = SubStub(Instant.now().plus(Period.ofDays(30)).toEpochMilli())
        val store = store()

        assertEquals("OK", store.validate(account.id, "p-2", "month", "inv-2", sandbox = false))
        assertEquals("OK", store.validate(account.id, "p-2", "month", "inv-2", sandbox = false))
        assertEquals(1, subscriptionRows("p-2"))
        assertTrue(PostgresAuthStore(pool).accountById(account.id)!!.premium)
    }

    @Test
    fun foreignPurchaseIsRejected() = runBlocking {
        val owner = protectedAccount("premium_owner")
        val stranger = protectedAccount("premium_stranger")
        invoices["inv-3"] = InvoiceStub("p-3", "CONFIRMED", "month")
        subscriptions["p-3"] = SubStub(Instant.now().plus(Period.ofDays(30)).toEpochMilli())
        val store = store()

        assertEquals("OK", store.validate(owner.id, "p-3", "month", "inv-3", sandbox = false))
        assertEquals("PURCHASE_TAKEN", store.validate(stranger.id, "p-3", "month", "inv-3", sandbox = false))
        assertEquals("PURCHASE_TAKEN", store.sync(stranger.id, "p-3", "month", null, sandbox = false))
        assertTrue(PostgresAuthStore(pool).accountById(owner.id)!!.premium)
        assertTrue(!PostgresAuthStore(pool).accountById(stranger.id)!!.premium)
    }

    @Test
    fun expiredPurchaseDoesNotGrantPremium() = runBlocking {
        val account = protectedAccount("premium_expired")
        invoices["inv-4"] = InvoiceStub("p-4", "CONFIRMED", "month")
        subscriptions["p-4"] = SubStub(Instant.now().minus(Period.ofDays(1)).toEpochMilli())

        assertEquals("OK", store().validate(account.id, "p-4", "month", "inv-4", sandbox = false))
        assertTrue(!PostgresAuthStore(pool).accountById(account.id)!!.premium)
        assertEquals("EXPIRED", subscriptionStatus("p-4"))
    }

    @Test
    fun syncTracksCancellationRenewalAndExpiry() = runBlocking {
        val account = protectedAccount("premium_sync")
        val store = store()
        val future = Instant.now().plus(Period.ofDays(30)).toEpochMilli()
        invoices["inv-5"] = InvoiceStub("p-5", "CONFIRMED", "month")
        subscriptions["p-5"] = SubStub(future)
        assertEquals("OK", store.validate(account.id, "p-5", "month", "inv-5", sandbox = false))

        // Cancellation stops renewal but keeps Premium until the paid period ends.
        subscriptions["p-5"] = SubStub(future, autoRenewing = false, cancelReason = 0)
        assertEquals("OK", store.sync(account.id, "p-5", "month", null, sandbox = false))
        assertEquals("CANCELLED", subscriptionStatus("p-5"))
        assertTrue(PostgresAuthStore(pool).accountById(account.id)!!.premium)

        // Expiry removes Premium.
        subscriptions["p-5"] = SubStub(Instant.now().minus(Period.ofDays(1)).toEpochMilli(), autoRenewing = false, cancelReason = 0)
        assertEquals("OK", store.sync(account.id, "p-5", "month", null, sandbox = false))
        assertEquals("EXPIRED", subscriptionStatus("p-5"))
        assertTrue(!PostgresAuthStore(pool).accountById(account.id)!!.premium)

        // Renewal restores Premium.
        subscriptions["p-5"] = SubStub(Instant.now().plus(Period.ofDays(30)).toEpochMilli())
        assertEquals("OK", store.sync(account.id, "p-5", "month", null, sandbox = false))
        assertEquals("ACTIVE", subscriptionStatus("p-5"))
        assertTrue(PostgresAuthStore(pool).accountById(account.id)!!.premium)
    }

    @Test
    fun syncRejectsUnknownAndMismatchedPurchases() = runBlocking {
        val account = protectedAccount("premium_sync_bad")
        val store = store()
        assertEquals("PURCHASE_NOT_FOUND", store.sync(account.id, "p-unknown", "month", null, sandbox = false))

        invoices["inv-6"] = InvoiceStub("p-6", "CONFIRMED", "month")
        subscriptions["p-6"] = SubStub(Instant.now().plus(Period.ofDays(30)).toEpochMilli())
        assertEquals("OK", store.validate(account.id, "p-6", "month", "inv-6", sandbox = false))
        assertEquals("PRODUCT_MISMATCH", store.sync(account.id, "p-6", "year", null, sandbox = false))
    }

    @Test
    fun invalidInvoiceOrProductIsRejected() = runBlocking {
        val account = protectedAccount("premium_invalid")
        val store = store()
        subscriptions["p-7"] = SubStub(Instant.now().plus(Period.ofDays(30)).toEpochMilli())

        invoices["inv-7"] = InvoiceStub("p-other", "CONFIRMED", "month")
        assertEquals("INVALID_PURCHASE", store.validate(account.id, "p-7", "month", "inv-7", sandbox = false))

        invoices["inv-7"] = InvoiceStub("p-7", "EXECUTED", "month")
        assertEquals("INVALID_PURCHASE", store.validate(account.id, "p-7", "month", "inv-7", sandbox = false))

        invoices["inv-7"] = InvoiceStub("p-7", "CONFIRMED", "year")
        assertEquals("PRODUCT_MISMATCH", store.validate(account.id, "p-7", "month", "inv-7", sandbox = false))

        assertEquals("PRODUCT_MISMATCH", store.validate(account.id, "p-7", "unknown", "inv-7", sandbox = false))
        assertNull(subscriptionStatus("p-7"))
    }

    @Test
    fun anonymousAccountCannotPurchase() = runBlocking {
        val anonymous = PostgresAuthStore(pool).start().account
        invoices["inv-8"] = InvoiceStub("p-8", "CONFIRMED", "month")
        subscriptions["p-8"] = SubStub(Instant.now().plus(Period.ofDays(30)).toEpochMilli())
        assertEquals("PASSWORD_REQUIRED", store().validate(anonymous.id, "p-8", "month", "inv-8", sandbox = false))
        assertNull(subscriptionStatus("p-8"))
    }

    @Test
    fun devModeAcceptsSandboxWithoutKey() = runBlocking {
        val account = protectedAccount("premium_dev")
        val devStore = PostgresPremiumStore(pool, rustore = null, products = products, devMode = true)

        assertEquals("KEY_MISSING", devStore.validate(account.id, "p-dev", "month", "inv-dev", sandbox = false))
        assertEquals("OK", devStore.validate(account.id, "p-dev", "month", "inv-dev", sandbox = true))
        assertTrue(PostgresAuthStore(pool).accountById(account.id)!!.premium)
        val expiry = subscriptionExpiry("p-dev")!!
        assertTrue(expiry > Instant.now().plus(Period.ofDays(27)).toEpochMilli())
        assertTrue(expiry < Instant.now().plus(Period.ofDays(32)).toEpochMilli())

        assertEquals("OK", devStore.sync(account.id, "p-dev", "month", null, sandbox = true))
        assertTrue(PostgresAuthStore(pool).accountById(account.id)!!.premium)

        val strictStore = PostgresPremiumStore(pool, rustore = null, products = products, devMode = false)
        assertEquals("SANDBOX_NOT_ALLOWED", strictStore.validate(account.id, "p-dev2", "month", "inv-dev2", sandbox = true))
        assertEquals("KEY_MISSING", strictStore.validate(account.id, "p-dev2", "month", "inv-dev2", sandbox = false))
    }

    @Test
    fun expirySweepRemovesPremium() = runBlocking {
        val account = protectedAccount("premium_sweep")
        invoices["inv-9"] = InvoiceStub("p-9", "CONFIRMED", "month")
        subscriptions["p-9"] = SubStub(Instant.now().plus(Period.ofDays(30)).toEpochMilli())
        val store = store()
        assertEquals("OK", store.validate(account.id, "p-9", "month", "inv-9", sandbox = false))
        assertTrue(PostgresAuthStore(pool).accountById(account.id)!!.premium)

        forceExpiry("p-9", Instant.now().minus(Period.ofDays(1)).toEpochMilli())
        assertTrue(!PostgresAuthStore(pool).accountById(account.id)!!.premium)
        assertTrue(store.expireOverdue() >= 1)
        assertEquals("EXPIRED", subscriptionStatus("p-9"))
    }

    @Test
    fun sandboxFlagSelectsSandboxApi() = runBlocking {
        val account = protectedAccount("premium_sandbox_api")
        invoices["inv-s"] = InvoiceStub("p-s", "CONFIRMED", "month")
        subscriptions["p-s"] = SubStub(Instant.now().plus(Period.ofDays(30)).toEpochMilli())
        sandboxInvoiceHits = 0
        sandboxSubscriptionHits = 0

        assertEquals("OK", store().validate(account.id, "p-s", "month", "inv-s", sandbox = true))
        assertEquals(1, sandboxInvoiceHits)
        assertEquals(1, sandboxSubscriptionHits)
        assertEquals("OK", store().sync(account.id, "p-s", "month", null, sandbox = true))
        assertEquals(2, sandboxSubscriptionHits)
    }

    @Volatile private var sandboxInvoiceHits = 0
    @Volatile private var sandboxSubscriptionHits = 0

    private fun store() = PostgresPremiumStore(pool, rustore, products, devMode = false)

    private fun protectedAccount(login: String): Account = runBlocking {
        val auth = PostgresAuthStore(pool)
        val session = auth.start()
        auth.rename(session.account.id, login)
        assertNotNull(auth.protect(session.account.id, "Passw0rd123"))
    }

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        try {
            when {
                path.trimEnd('/') == "/public/auth" -> handleAuth(exchange)
                path.startsWith("/public/v2/invoices/") || path.startsWith("/public/sandbox/v2/invoices/") -> {
                    if (path.startsWith("/public/sandbox/")) sandboxInvoiceHits++
                    requireToken(exchange)
                    val stub = invoices[path.substringAfterLast('/')]
                    if (stub == null) respond(exchange, 404, error("Purchase not found"))
                    else respond(exchange, 200, ok(buildJsonObject {
                        put("invoiceId", 1)
                        put("invoiceStatus", stub.status)
                        put("purchaseId", stub.purchaseId)
                        put("appId", 1)
                        put("ownerCode", 1)
                        put("acknowledgementState", "ACKNOWLEDGED")
                        putJsonObject("order") {
                            put("orderId", "order-1")
                            put("visualName", "Premium")
                            put("amountCreate", 29900)
                            put("amountCurrent", 29900)
                            put("currency", "RUB")
                            put("itemCode", stub.itemCode)
                            put("description", "Premium subscription")
                            put("language", "ru-RU")
                        }
                    }))
                }
                path.contains("/v5/subscription/") -> {
                    if (path.startsWith("/public/sandbox/")) sandboxSubscriptionHits++
                    requireToken(exchange)
                    val stub = subscriptions[path.substringAfterLast('/')]
                    if (stub == null) respond(exchange, 404, error("Purchase not found"))
                    else respond(exchange, 200, ok(buildJsonObject {
                        put("startTimeMillis", (stub.expiryMillis - 2_592_000_000L).toString())
                        put("expiryTimeMillis", stub.expiryMillis.toString())
                        put("autoRenewing", stub.autoRenewing)
                        put("priceCurrencyCode", "RUB")
                        put("priceAmountMicros", "299000000")
                        put("countryCode", "RU")
                        put("orderId", "order-1")
                        put("acknowledgementState", "ACKNOWLEDGED")
                        put("kind", "androidpublisher#subscriptionPurchase")
                        stub.cancelReason?.let { put("cancelReason", it) }
                    }))
                }
                else -> respond(exchange, 404, error("Not found"))
            }
        } finally {
            exchange.close()
        }
    }

    private fun handleAuth(exchange: HttpExchange) {
        val body = Json.parseToJsonElement(exchange.requestBody.readBytes().decodeToString()).jsonObject
        val keyId = body.getValue("keyId").jsonPrimitive.content
        val timestamp = body.getValue("timestamp").jsonPrimitive.content
        val signature = Base64.getDecoder().decode(body.getValue("signature").jsonPrimitive.content)
        val verifier = Signature.getInstance("SHA512withRSA").apply {
            initVerify(keyPair.public)
            update((keyId + timestamp).toByteArray())
        }
        val fresh = java.time.Duration.between(OffsetDateTime.parse(timestamp), OffsetDateTime.now()).abs().seconds < 60
        if (keyId != "test-key" || !verifier.verify(signature) || !fresh) {
            respond(exchange, 400, error("Signature encode error"))
            return
        }
        respond(exchange, 200, ok(buildJsonObject {
            put("jwe", "mock-jwe")
            put("ttl", 900)
        }))
    }

    private fun requireToken(exchange: HttpExchange) {
        assertEquals("mock-jwe", exchange.requestHeaders.getFirst("Public-Token"))
    }

    private fun ok(body: JsonElement) = buildJsonObject {
        put("code", "OK")
        put("message", "Successful result")
        put("body", body)
        put("timestamp", Instant.now().toString())
    }.toString()

    private fun error(message: String) = buildJsonObject {
        put("code", "ERROR")
        put("message", message)
        put("body", JsonNull)
        put("timestamp", Instant.now().toString())
    }.toString()

    private fun respond(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun subscriptionStatus(purchaseId: String): String? = pool.connection.use { connection ->
        connection.prepareStatement("SELECT status FROM account_subscriptions WHERE purchase_id=?").use { statement ->
            statement.setString(1, purchaseId)
            statement.executeQuery().use { rows -> if (rows.next()) rows.getString(1) else null }
        }
    }

    private fun subscriptionExpiry(purchaseId: String): Long? = pool.connection.use { connection ->
        connection.prepareStatement("SELECT expiration_date FROM account_subscriptions WHERE purchase_id=?").use { statement ->
            statement.setString(1, purchaseId)
            statement.executeQuery().use { rows -> if (rows.next()) rows.getTimestamp(1).time else null }
        }
    }

    private fun subscriptionRows(purchaseId: String): Int = pool.connection.use { connection ->
        connection.prepareStatement("SELECT count(*) FROM account_subscriptions WHERE purchase_id=?").use { statement ->
            statement.setString(1, purchaseId)
            statement.executeQuery().use { rows -> rows.next(); rows.getInt(1) }
        }
    }

    private fun forceExpiry(purchaseId: String, millis: Long) {
        pool.connection.use { connection ->
            connection.prepareStatement("UPDATE account_subscriptions SET expiration_date=? WHERE purchase_id=?").use { statement ->
                statement.setTimestamp(1, java.sql.Timestamp(millis))
                statement.setString(2, purchaseId)
                statement.executeUpdate()
            }
        }
    }
}
