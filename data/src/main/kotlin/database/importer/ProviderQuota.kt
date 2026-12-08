package database.importer

import java.sql.Connection

internal class ImportStopped(val reason: String) : RuntimeException(reason)

// Diagnostic history only. The provider decides whether the request is allowed.
internal fun Connection.recordRequest() {
    createStatement().use { sql ->
        sql.executeUpdate("DELETE FROM poiskkino_requests WHERE requested_at <= clock_timestamp() - interval '24 hours'")
        sql.executeUpdate("INSERT INTO poiskkino_requests DEFAULT VALUES")
    }
}
