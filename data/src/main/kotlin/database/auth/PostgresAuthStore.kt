package database.auth

import catalog.auth.Account
import catalog.auth.AuthStore
import database.jdbc.query
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.ResultSet
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.sql.DataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class PostgresAuthStore(private val source: DataSource) : AuthStore {
    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    private val dinosaurs = listOf("triceratops", "stegosaurus", "diplodocus", "velociraptor",
        "allosaurus", "ankylosaurus", "brachiosaurus", "tyrannosaurus")

    override suspend fun start(): catalog.auth.NewSession {
        repeat(5) {
            val token = encoder.encodeToString(ByteArray(32).also(random::nextBytes))
            val account = source.query(
                """WITH created AS (
                     INSERT INTO accounts(login) VALUES (? || '_' || nextval('dinosaur_login_number'))
                     ON CONFLICT(login) DO NOTHING RETURNING *,account_streak(id) AS streak_days,account_active_week(id) AS active_days
                   ), issued AS (
                     INSERT INTO sessions(token_hash,account_id,expires_at)
                     SELECT ?,id,'infinity'::timestamptz FROM created
                   ) SELECT * FROM created""",
                dinosaurs[random.nextInt(dinosaurs.size)],tokenHash(token),map=::account
            ).singleOrNull()
            if (account != null) return catalog.auth.NewSession(token,account)
        }
        error("Could not allocate an anonymous login")
    }

    override suspend fun protect(id: Long,password: String) = source.query(
        "UPDATE accounts SET password_hash=? WHERE id=? AND password_hash IS NULL AND login_chosen RETURNING *,account_streak(id) AS streak_days,account_active_week(id) AS active_days",
        storedHash(password),id,map=::account
    ).singleOrNull()

    override suspend fun available(login: String) = source.query(
        "SELECT NOT EXISTS(SELECT 1 FROM accounts WHERE login=?)",login
    ) { it.getBoolean(1) }.single()

    override suspend fun rename(id: Long,login: String): Account? = try {
        source.query("UPDATE accounts SET login_chosen=true, login=? WHERE id=? RETURNING *,account_streak(id) AS streak_days,account_active_week(id) AS active_days",login,id,map=::account).singleOrNull()
    } catch (error: java.sql.SQLException) {
        if (error.sqlState != "23505") throw error
        null
    }

    override suspend fun deleteAccount(id: Long) {
        source.query("DELETE FROM accounts WHERE id=? RETURNING id",id) { it.getLong(1) }
    }

    private suspend fun storedHash(password: String): String {
        val salt = ByteArray(16).also(random::nextBytes)
        val hash = withContext(Dispatchers.Default) { passwordHash(password, salt) }
        return "${encoder.encodeToString(salt)}.${encoder.encodeToString(hash)}"
    }

    override suspend fun signIn(login: String, password: String): Account? {
        val entry = source.query("SELECT *,account_streak(id) AS streak_days,account_active_week(id) AS active_days FROM accounts WHERE login = ?", login) {
            account(it) to it.getString("password_hash")
        }.singleOrNull()
        return if (matches(password,entry?.second)) entry?.first else null
    }

    override suspend fun changePassword(id: Long,current: String,replacement: String,keepToken: String?): Boolean {
        val hash = source.query("SELECT password_hash FROM accounts WHERE id=?",id) { it.getString(1) }.singleOrNull()
        if (!matches(current,hash)) return false
        val updated = source.query("UPDATE accounts SET password_hash=? WHERE id=? AND password_hash=? RETURNING id",
            storedHash(replacement),id,hash!!) { it.getLong(1) }.isNotEmpty()
        if (updated) {
            if (keepToken == null) {
                source.query("DELETE FROM sessions WHERE account_id=? RETURNING account_id",id) { it.getLong(1) }
            } else {
                source.query("DELETE FROM sessions WHERE account_id=? AND token_hash<>? RETURNING account_id",
                    id,tokenHash(keepToken)) { it.getLong(1) }
            }
        }
        return updated
    }

    private suspend fun matches(password: String, hash: String?): Boolean {
        val stored = hash?.split('.')?.takeIf { it.size == 2 }
            ?.let { parts -> runCatching { decoder.decode(parts[0]) to decoder.decode(parts[1]) }.getOrNull() }
        val salt = stored?.first ?: ByteArray(16)
        val expected = stored?.second ?: ByteArray(32)
        val actual = withContext(Dispatchers.Default) { passwordHash(password, salt) }
        return stored != null && MessageDigest.isEqual(expected, actual)
    }

    override suspend fun createSession(accountId: Long): String {
        val token = encoder.encodeToString(ByteArray(32).also(random::nextBytes))
        source.query(
            """WITH expired AS (DELETE FROM sessions WHERE expires_at <= now())
               INSERT INTO sessions (token_hash, account_id, expires_at)
               VALUES (?, ?, now() + interval '30 days') RETURNING account_id""",
            tokenHash(token), accountId
        ) { it.getLong(1) }
        return token
    }

    override suspend fun accountFor(token: String): Account? = source.query(
        """WITH s AS MATERIALIZED (SELECT account_id FROM sessions WHERE token_hash = ? AND expires_at > now()),
           touch AS (UPDATE accounts a SET last_seen_at=now() FROM s
                     WHERE a.id=s.account_id AND a.last_seen_at < now() - interval '1 hour' RETURNING a.id)
           SELECT a.*,account_streak(a.id) AS streak_days,account_active_week(a.id) AS active_days
           FROM s JOIN accounts a ON a.id = s.account_id LEFT JOIN LATERAL (SELECT 1 FROM touch) t(x) ON true""",
        tokenHash(token), map = ::account
    ).singleOrNull()

    override suspend fun accountById(id: Long): Account? = source.query(
        "SELECT *,account_streak(id) AS streak_days,account_active_week(id) AS active_days FROM accounts WHERE id=?",
        id, map = ::account
    ).singleOrNull()

    override suspend fun endSession(token: String) {
        source.query("DELETE FROM sessions WHERE token_hash = ? RETURNING account_id", tokenHash(token)) { it.getLong(1) }
    }

    override suspend fun purgeExpiredSessions() {
        source.query("DELETE FROM sessions WHERE expires_at <= now() RETURNING account_id") { it.getLong(1) }
    }

    // Only anonymous (password-less) non-premium accounts are purged; protected and paying
    // profiles are kept regardless of inactivity. Cascade removes sessions, library, decks, activity.
    override suspend fun purgeInactiveAccounts(days: Int): Int = source.query(
        "DELETE FROM accounts WHERE NOT premium AND password_hash IS NULL AND last_seen_at < now() - make_interval(days => ?) RETURNING id",
        days
    ) { it.getLong(1) }.size

    @Suppress("UNCHECKED_CAST")
    private fun account(row: ResultSet) =
        Account(row.getLong("id"), row.getString("login"), row.getBoolean("premium"), row.getString("password_hash") != null, row.getInt("streak_days"), !row.getBoolean("login_chosen"),
            (row.getArray("active_days").array as Array<String>).toList())

    private fun tokenHash(token: String): String =
        encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(token.toByteArray()))

    private fun passwordHash(password: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, 600_000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
