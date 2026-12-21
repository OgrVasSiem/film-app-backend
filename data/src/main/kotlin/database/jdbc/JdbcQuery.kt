package database.jdbc

import java.sql.Connection
import java.sql.ResultSet
import javax.sql.DataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun <T> DataSource.query(
    sql: String,
    vararg parameters: Any,
    map: (ResultSet) -> T
): List<T> = withContext(Dispatchers.IO) {
    connection.use { connection ->
        connection.prepareStatement(sql).use { statement ->
            statement.queryTimeout = 5
            parameters.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
            statement.executeQuery().use { rows ->
                buildList { while (rows.next()) add(map(rows)) }
            }
        }
    }
}

private fun java.sql.PreparedStatement.bind(args: Array<out Any?>) {
    queryTimeout = 10
    args.forEachIndexed { index, value ->
        if (value == null) setNull(index + 1, java.sql.Types.NULL) else setObject(index + 1, value)
    }
}

internal fun <T> Connection.read(sql: String, vararg args: Any?, map: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { statement ->
        statement.bind(args)
        statement.executeQuery().use { rows ->
            buildList { while (rows.next()) add(map(rows)) }
        }
    }

internal fun Connection.exec(sql: String, vararg args: Any?) {
    prepareStatement(sql).use { statement ->
        statement.bind(args)
        statement.executeUpdate()
    }
}
