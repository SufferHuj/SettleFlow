package io.github.sufferhuj.settleflow.database

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.SQLException

class ReadOnlyDatabaseTest {
    private fun connectionThatFailsRollback(error: SQLException): Connection =
        Proxy.newProxyInstance(
            Connection::class.java.classLoader,
            arrayOf(Connection::class.java),
        ) { _, method, _ ->
            if (method.name == "rollback") {
                throw error
            }
            null
        } as Connection

    @Test
    fun `withRollbackGuard preserves primary failure and attaches rollback failure as suppressed`() {
        val rollbackError = SQLException("broken socket on rollback")
        val conn = connectionThatFailsRollback(rollbackError)

        val primary =
            shouldThrow<AssertionError> {
                ReadOnlyDatabase.withRollbackGuard(conn) {
                    throw AssertionError("primary assertion failure")
                }
            }
        primary.message shouldBe "primary assertion failure"
        primary.suppressed.toList().shouldHaveSize(1)
        primary.suppressed[0] shouldBe rollbackError
    }

    @Test
    fun `withRollbackGuard rethrows rollback failure when block succeeds`() {
        val rollbackError = SQLException("rollback failed")
        val conn = connectionThatFailsRollback(rollbackError)

        val thrown =
            shouldThrow<SQLException> {
                ReadOnlyDatabase.withRollbackGuard(conn) {
                    "ok"
                }
            }
        thrown shouldBe rollbackError
    }
}
