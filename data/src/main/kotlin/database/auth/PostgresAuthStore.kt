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
        val token = encoder.encodeToString(ByteArray(32).also(random::nextBytes))
        while (true) {
            val account = source.query(
                """WITH created AS (
                     INSERT INTO accounts(login) VALUES (? || '_' || nextval('dinosaur_login_number'))
                     ON CONFLICT(login) DO NOTHING RETURNING *,account_streak(id) AS streak_days
                   ), issued AS (
                     INSERT INTO sessions(token_hash,account_id,expires_at)
                     SELECT ?,id,'infinity'::timestamptz FROM created
                   ) SELECT * FROM created""",
                dinosaurs[random.nextInt(dinosaurs.size)],tokenHash(token),map=::account
            ).singleOrNull()
            if (account != null) return catalog.auth.NewSession(token,account)
        }
    }

    override suspend fun protect(id: Long,password: String) = source.query(
        "UPDATE accounts SET password_hash=? WHERE id=? AND password_hash IS NULL RETURNING *,account_streak(id) AS streak_days",
        storedHash(password),id,map=::account
    ).singleOrNull()

    override suspend fun available(login: String) = source.query(
        "SELECT NOT EXISTS(SELECT 1 FROM accounts WHERE login=?)",login
    ) { it.getBoolean(1) }.single()

    override suspend fun rename(id: Long,login: String): Account? = try {
        source.query("UPDATE accounts SET login=? WHERE id=? RETURNING *,account_streak(id) AS streak_days",login,id,map=::account).singleOrNull()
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

    override suspend fun register(login: String, password: String): Account? {
        val stored = storedHash(password)
        return source.query(
            """INSERT INTO accounts (login, password_hash) VALUES (?, ?)
               ON CONFLICT (login) DO NOTHING RETURNING *,account_streak(id) AS streak_days""",
            login, stored, map = ::account
        ).singleOrNull()
    }

    override suspend fun signIn(login: String, password: String): Account? {
        val entry = source.query("SELECT *,account_streak(id) AS streak_days FROM accounts WHERE login = ?", login) {
            account(it) to it.getString("password_hash")
        }.singleOrNull()
        val stored = entry?.second?.split('.')
        val salt = stored?.let { decoder.decode(it[0]) } ?: ByteArray(16)
        val expected = stored?.let { decoder.decode(it[1]) } ?: ByteArray(32)
        val actual = withContext(Dispatchers.Default) { passwordHash(password, salt) }
        return if (MessageDigest.isEqual(expected, actual) && stored != null) entry?.first else null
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
        """SELECT a.*,account_streak(a.id) AS streak_days FROM sessions s JOIN accounts a ON a.id = s.account_id
           WHERE s.token_hash = ? AND s.expires_at > now()""",
        tokenHash(token), map = ::account
    ).singleOrNull()

    override suspend fun endSession(token: String) {
        source.query("DELETE FROM sessions WHERE token_hash = ? RETURNING account_id", tokenHash(token)) { it.getLong(1) }
    }

    private fun account(row: ResultSet) =
        Account(row.getLong("id"), row.getString("login"), row.getBoolean("premium"), row.getString("password_hash") != null, row.getInt("streak_days"))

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
