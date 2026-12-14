package database.premium

import catalog.premium.PremiumStore
import database.jdbc.query
import java.time.Instant
import java.time.Period
import java.time.ZonedDateTime
import javax.sql.DataSource

internal class PostgresPremiumStore(
    private val source: DataSource,
    private val rustore: RuStoreApi?,
    private val products: Map<String, Period>,
    private val devMode: Boolean
) : PremiumStore {

    override suspend fun validate(accountId: Long, purchaseId: String, productId: String, invoiceId: String, sandbox: Boolean): String {
        val period = products[productId] ?: return "PRODUCT_MISMATCH"
        if (!hasPassword(accountId)) return "PASSWORD_REQUIRED"
        val existing = find(purchaseId)
        if (existing != null && existing.accountId != accountId) return "PURCHASE_TAKEN"

        if (existing != null && existing.productId == productId && existing.sandbox == sandbox && existing.isPaid()) return "OK"

        val expiry: Long
        val status: String
        if (rustore != null) {
            val invoice = try {
                rustore.invoice(invoiceId, sandbox)
            } catch (error: RuStoreException) {
                return "PROVIDER_ERROR"
            } ?: return "INVALID_PURCHASE"
            if (!invoice.purchaseId.equals(purchaseId, ignoreCase = true)) return "INVALID_PURCHASE"
            if (invoice.itemCode != productId) return "PRODUCT_MISMATCH"
            if (!invoice.status.equals("CONFIRMED", ignoreCase = true)) return "INVALID_PURCHASE"
            val subscription = try {
                rustore.subscription(productId, purchaseId, sandbox)
            } catch (error: RuStoreException) {
                return "PROVIDER_ERROR"
            } ?: return "INVALID_PURCHASE"
            expiry = subscription.expiryMillis
            status = statusOf(subscription.cancelReason, expiry)
        } else if (devMode && sandbox) {
            expiry = ZonedDateTime.now().plus(period).toInstant().toEpochMilli()
            status = "ACTIVE"
        } else {
            return if (sandbox) "SANDBOX_NOT_ALLOWED" else "KEY_MISSING"
        }
        return if (upsert(accountId, purchaseId, productId, status, expiry, sandbox)) "OK" else "PURCHASE_TAKEN"
    }

    override suspend fun sync(accountId: Long, purchaseId: String, productId: String, expirationMillis: Long?, sandbox: Boolean): String {
        val row = find(purchaseId) ?: return "PURCHASE_NOT_FOUND"
        if (row.accountId != accountId) return "PURCHASE_TAKEN"
        if (row.productId != productId || productId !in products) return "PRODUCT_MISMATCH"

        val expiry: Long
        val status: String
        if (rustore != null) {
            val subscription = try {
                rustore.subscription(row.productId, purchaseId, row.sandbox)
            } catch (error: RuStoreException) {
                return if (row.isPaid()) "OK" else "PROVIDER_ERROR"
            } ?: return if (row.isPaid()) "OK" else "PURCHASE_NOT_FOUND"
            expiry = subscription.expiryMillis
            status = statusOf(subscription.cancelReason, expiry)
        } else if (devMode && row.sandbox) {
            expiry = row.expiration
            status = if (expiry <= System.currentTimeMillis()) "EXPIRED" else row.status
        } else {
            return "KEY_MISSING"
        }
        return if (upsert(accountId, purchaseId, row.productId, status, expiry, row.sandbox)) "OK" else "PURCHASE_TAKEN"
    }

    override suspend fun expireOverdue(): Int = source.query(
        "UPDATE account_subscriptions SET status='EXPIRED', updated_at=now() WHERE status IN ('ACTIVE','CANCELLED') AND expiration_date <= now() RETURNING purchase_id"
    ) { it.getString(1) }.size

    private fun statusOf(cancelReason: Int?, expiryMillis: Long): String = when {
        expiryMillis <= System.currentTimeMillis() -> "EXPIRED"
        cancelReason != null -> "CANCELLED"
        else -> "ACTIVE"
    }

    private suspend fun hasPassword(accountId: Long): Boolean = source.query(
        "SELECT password_hash IS NOT NULL FROM accounts WHERE id=?", accountId
    ) { it.getBoolean(1) }.singleOrNull() ?: false

    private data class Row(val accountId: Long, val productId: String, val status: String, val expiration: Long, val sandbox: Boolean) {
        fun isPaid() = status in setOf("ACTIVE","CANCELLED") && expiration > System.currentTimeMillis()
    }

    private suspend fun find(purchaseId: String): Row? = source.query(
        "SELECT account_id, product_id, status, expiration_date, sandbox FROM account_subscriptions WHERE purchase_id=?", purchaseId
    ) {
        Row(it.getLong(1), it.getString(2), it.getString(3), it.getTimestamp(4).time, it.getBoolean(5))
    }.singleOrNull()

    private suspend fun upsert(accountId: Long, purchaseId: String, productId: String, status: String, expiryMillis: Long, sandbox: Boolean): Boolean =
        source.query(
            """INSERT INTO account_subscriptions(purchase_id, account_id, product_id, status, expiration_date, sandbox, updated_at)
               VALUES (?,?,?,?,?,?,now())
               ON CONFLICT (purchase_id) DO UPDATE SET
                 product_id=excluded.product_id, status=excluded.status, expiration_date=excluded.expiration_date,
                 sandbox=excluded.sandbox, updated_at=now()
               WHERE account_subscriptions.account_id=excluded.account_id AND account_subscriptions.product_id=excluded.product_id
                 AND account_subscriptions.sandbox=excluded.sandbox
               RETURNING purchase_id""",
            purchaseId, accountId, productId, status, java.sql.Timestamp(expiryMillis), sandbox
        ) { it.getString(1) }.isNotEmpty()
}
