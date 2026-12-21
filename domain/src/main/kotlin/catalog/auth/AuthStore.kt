package catalog.auth

data class NewSession(val token: String, val account: Account)

interface AuthStore {
    suspend fun changeAvatar(user:Long, preset:String?, image:ByteArray?):Account?
    suspend fun avatar(user:Long,id:String):catalog.MediaAsset?
    suspend fun start(): NewSession
    suspend fun protect(id: Long, password: String): Account?
    suspend fun changePassword(id: Long, current: String, replacement: String, keepToken: String? = null): Boolean
    suspend fun rename(id: Long, login: String): Account?
    suspend fun available(login: String): Boolean
    suspend fun deleteAccount(id: Long)

    suspend fun signIn(login: String, password: String): Account?
    suspend fun createSession(accountId: Long): String
    suspend fun accountFor(token: String): Account?
    suspend fun accountById(id: Long): Account?
    suspend fun endSession(token: String)
    suspend fun purgeExpiredSessions()
    suspend fun purgeInactiveAccounts(days: Int): Int
}
