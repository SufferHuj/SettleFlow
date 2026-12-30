package io.github.sufferhuj.settleflow.sut.db

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.github.sufferhuj.settleflow.sut.config.SutConfig
import org.flywaydb.core.Flyway
import org.slf4j.LoggerFactory
import java.io.Closeable
import java.sql.Connection
import javax.sql.DataSource

class DatabaseFactory(
    config: SutConfig,
) : Closeable {
    private val logger = LoggerFactory.getLogger(DatabaseFactory::class.java)

    val dataSource: HikariDataSource =
        HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = config.jdbcUrl
                username = config.dbUser
                password = config.dbPassword
                maximumPoolSize = MAX_POOL_SIZE
                minimumIdle = MIN_IDLE
                isAutoCommit = false
                poolName = "settleflow-app-pool"
            },
        )

    fun migrate() {
        val result =
            Flyway
                .configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate()
        logger.info("Flyway migration completed: {} migrations executed", result.migrationsExecuted)
    }

    fun isHealthy(): Boolean =
        dataSource.connection.use { conn ->
            conn.prepareStatement("SELECT 1").use { stmt ->
                stmt.executeQuery().use { rs -> rs.next() }
            }
        }

    fun <T> inTransaction(block: (Connection) -> T): T =
        dataSource.connection.use { conn ->
            var committed = false
            try {
                val result = block(conn)
                conn.commit()
                committed = true
                result
            } finally {
                if (!committed) {
                    conn.rollback()
                }
            }
        }

    override fun close() {
        dataSource.close()
    }

    companion object {
        private const val MAX_POOL_SIZE = 10
        private const val MIN_IDLE = 2

        fun fromDataSource(dataSource: DataSource): Connection = dataSource.connection
    }
}
