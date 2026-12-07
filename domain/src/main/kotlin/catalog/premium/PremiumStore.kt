package catalog.premium

interface PremiumStore {
    suspend fun validate(accountId: Long, purchaseId: String, productId: String, invoiceId: String, sandbox: Boolean): String
    suspend fun sync(accountId: Long, purchaseId: String, productId: String, expirationMillis: Long?, sandbox: Boolean): String
    suspend fun expireOverdue(): Int
}
