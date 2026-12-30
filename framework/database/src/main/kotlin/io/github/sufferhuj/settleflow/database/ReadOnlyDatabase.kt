package io.github.sufferhuj.settleflow.database

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.github.sufferhuj.settleflow.core.EnvConfig
import org.jooq.DSLContext
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import java.io.Closeable
import java.sql.Connection

/**
 * Triple-enforced read-only PostgreSQL access:
 * 1. Database role `settleflow_ro` with `default_transaction_read_only = on` and SELECT-only grants.
 * 2. HikariCP pool configured with `isReadOnly = true` and `maximumPoolSize = 4`.
 * 3. `ReadOnlySqlGuard` lexical check before executing any custom SQL probe.
 */
class ReadOnlyDatabase(
    config: EnvConfig = EnvConfig.load(),
) : Closeable {
    val dataSource: HikariDataSource =
        HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = config.postgresJdbcUrl
                username = config.postgresRoUser
                password = config.postgresRoPassword
                maximumPoolSize = MAX_POOL_SIZE
                minimumIdle = 1
                isReadOnly = true
                isAutoCommit = false
                poolName = "settleflow-qa-ro-pool"
            },
        )

    fun <T> read(block: (DSLContext) -> T): T =
        dataSource.connection.use { conn ->
            conn.isReadOnly = true
            try {
                block(DSL.using(conn, SQLDialect.POSTGRES))
            } finally {
                conn.rollback()
            }
        }

    fun executeRawBypassingGuardForNegativeTest(sql: String) {
        dataSource.connection.use { conn ->
            try {
                executeStatement(conn, sql)
            } finally {
                conn.rollback()
            }
        }
    }

    fun queryScalarLong(sql: String): Long {
        ReadOnlySqlGuard.validate(sql)
        return read { dsl ->
            dsl.fetchOne(sql)?.get(0, Long::class.java) ?: 0L
        }
    }

    private fun executeStatement(
        conn: Connection,
        sql: String,
    ) {
        conn.createStatement().use { stmt -> stmt.execute(sql) }
    }

    override fun close() {
        dataSource.close()
    }

    companion object {
        private const val MAX_POOL_SIZE = 4
    }
}
