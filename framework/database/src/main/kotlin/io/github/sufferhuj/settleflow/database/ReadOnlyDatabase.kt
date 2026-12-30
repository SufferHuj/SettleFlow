package io.github.sufferhuj.settleflow.database

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.github.sufferhuj.settleflow.core.EnvConfig
import org.jooq.DSLContext
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.slf4j.LoggerFactory
import java.io.Closeable
import java.lang.ref.WeakReference
import java.sql.Connection
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Triple-enforced read-only PostgreSQL access:
 * 1. Database role `settleflow_ro` with `default_transaction_read_only = on` and SELECT-only grants.
 * 2. HikariCP pool configured with `isReadOnly = true`, pgjdbc `readOnly=true`, statement timeout,
 *    and `maximumPoolSize = 4`.
 * 3. `ReadOnlySqlGuard` PostgreSQL-aware lexical check before executing any custom SQL probe.
 */
class ReadOnlyDatabase(
    config: EnvConfig = EnvConfig.load(),
) : Closeable {
    private val dataSource: HikariDataSource =
        HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = config.postgresJdbcUrl
                username = config.postgresRoUser
                password = config.postgresRoPassword
                maximumPoolSize = MAX_POOL_SIZE
                minimumIdle = 1
                isReadOnly = true
                isAutoCommit = false
                connectionTimeout = CONNECTION_TIMEOUT_MS
                leakDetectionThreshold = LEAK_DETECTION_THRESHOLD_MS
                poolName = "settleflow-qa-ro-pool-${POOL_COUNTER.incrementAndGet()}"
                addDataSourceProperty("readOnly", "true")
                addDataSourceProperty("ApplicationName", "settleflow-qa-ro")
                addDataSourceProperty("options", "-c statement_timeout=$STATEMENT_TIMEOUT_MS")
            },
        ).also(::registerManagedPool)

    fun <T> read(block: (DSLContext) -> T): T =
        dataSource.connection.use { conn ->
            conn.isReadOnly = true
            withRollbackGuard(conn) {
                block(DSL.using(conn, SQLDialect.POSTGRES))
            }
        }

    fun executeRawBypassingGuardForNegativeTest(sql: String) {
        dataSource.connection.use { conn ->
            conn.isReadOnly = true
            withRollbackGuard(conn) {
                executeStatement(conn, sql)
            }
        }
    }

    /**
     * Executes a validated read-only query returning a single scalar `BIGINT`/`LONG` value,
     * preserving `null` when the query returns no rows or SQL `NULL`.
     */
    fun queryScalarLong(sql: String): Long? {
        ReadOnlySqlGuard.validate(sql)
        return read { dsl ->
            dsl.fetchOne(sql)?.get(0, Long::class.javaObjectType)
        }
    }

    fun queryCount(sql: String): Long = queryScalarLong(sql) ?: 0L

    private fun executeStatement(
        conn: Connection,
        sql: String,
    ) {
        conn.createStatement().use { stmt -> stmt.execute(sql) }
    }

    override fun close() {
        managedPools.removeIf { ref -> ref.get() === dataSource || ref.get() == null }
        dataSource.close()
    }

    companion object {
        private const val MAX_POOL_SIZE = 4
        private const val CONNECTION_TIMEOUT_MS = 10_000L
        private const val LEAK_DETECTION_THRESHOLD_MS = 30_000L
        private const val STATEMENT_TIMEOUT_MS = 15_000L
        private val logger = LoggerFactory.getLogger(ReadOnlyDatabase::class.java)
        private val POOL_COUNTER = AtomicInteger(0)
        private val managedPools = CopyOnWriteArrayList<WeakReference<HikariDataSource>>()

        init {
            Runtime.getRuntime().addShutdownHook(
                Thread(
                    {
                        managedPools.forEach { ref ->
                            ref.get()?.let(::closeQuietly)
                        }
                        managedPools.clear()
                    },
                    "settleflow-ro-pool-shutdown",
                ),
            )
        }

        private fun closeQuietly(pool: HikariDataSource) {
            try {
                pool.close()
            } catch (
                @Suppress("TooGenericExceptionCaught")
                ex: Exception,
            ) {
                logger.debug("Failed to close managed HikariDataSource during shutdown", ex)
            }
        }

        private fun registerManagedPool(pool: HikariDataSource) {
            managedPools.removeIf { ref -> ref.get() == null }
            managedPools.add(WeakReference(pool))
        }

        internal fun <T> withRollbackGuard(
            conn: Connection,
            block: () -> T,
        ): T {
            val outcome = runCatching(block)
            val rollbackError = runCatching { conn.rollback() }.exceptionOrNull()
            val primary = outcome.exceptionOrNull()
            if (primary != null) {
                if (rollbackError != null) {
                    primary.addSuppressed(rollbackError)
                }
                throw primary
            }
            if (rollbackError != null) {
                throw rollbackError
            }
            return outcome.getOrThrow()
        }
    }
}
