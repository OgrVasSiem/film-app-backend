package catalog.auth

data class NewSession(val token: String, val account: Account)

interface AuthStore {
    suspend fun start(): NewSession
    suspend fun protect(id: Long, password: String): Account?
    suspend fun rename(id: Long, login: String): Account?
    suspend fun available(login: String): Boolean
    suspend fun deleteAccount(id: Long)

    suspend fun register(login: String, password: String): Account?
    suspend fun signIn(login: String, password: String): Account?
    suspend fun createSession(accountId: Long): String
    suspend fun accountFor(token: String): Account?
    suspend fun endSession(token: String)
}
