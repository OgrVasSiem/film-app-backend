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
        val owner = ownerOf(purchaseId)
        if (owner != null && owner != accountId) return "PURCHASE_TAKEN"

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
        upsert(accountId, purchaseId, productId, status, expiry, sandbox)
        return "OK"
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
                return "PROVIDER_ERROR"
            } ?: return "PURCHASE_NOT_FOUND"
            expiry = subscription.expiryMillis
            status = statusOf(subscription.cancelReason, expiry)
        } else if (devMode && row.sandbox) {
            expiry = row.expiration
            status = if (expiry <= System.currentTimeMillis()) "EXPIRED" else row.status
        } else {
            return "KEY_MISSING"
        }
        upsert(accountId, purchaseId, row.productId, status, expiry, row.sandbox)
        return "OK"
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

    private suspend fun ownerOf(purchaseId: String): Long? = source.query(
        "SELECT account_id FROM account_subscriptions WHERE purchase_id=?", purchaseId
    ) { it.getLong(1) }.singleOrNull()

    private data class Row(val accountId: Long, val productId: String, val status: String, val expiration: Long, val sandbox: Boolean)

    private suspend fun find(purchaseId: String): Row? = source.query(
        "SELECT account_id, product_id, status, expiration_date, sandbox FROM account_subscriptions WHERE purchase_id=?", purchaseId
    ) {
        Row(it.getLong(1), it.getString(2), it.getString(3), it.getTimestamp(4).time, it.getBoolean(5))
    }.singleOrNull()

    private suspend fun upsert(accountId: Long, purchaseId: String, productId: String, status: String, expiryMillis: Long, sandbox: Boolean) {
        source.query(
            """INSERT INTO account_subscriptions(purchase_id, account_id, product_id, status, expiration_date, sandbox, updated_at)
               VALUES (?,?,?,?,?,?,now())
               ON CONFLICT (purchase_id) DO UPDATE SET
                 product_id=excluded.product_id, status=excluded.status, expiration_date=excluded.expiration_date,
                 sandbox=excluded.sandbox, updated_at=now()
               RETURNING purchase_id""",
            purchaseId, accountId, productId, status, java.sql.Timestamp(expiryMillis), sandbox
        ) { it.getString(1) }
    }
}
