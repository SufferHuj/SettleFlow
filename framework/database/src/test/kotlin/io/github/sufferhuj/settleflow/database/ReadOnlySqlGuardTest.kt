package io.github.sufferhuj.settleflow.database

import io.kotest.assertions.throwables.shouldThrow
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class ReadOnlySqlGuardTest {
    @ParameterizedTest
    @ValueSource(
        strings = [
            "SELECT * FROM settlement_batch LIMIT 10",
            "WITH cte AS (SELECT id FROM merchant) SELECT id FROM cte LIMIT 1",
            "SELECT 'INSERT INTO fake' AS label -- DROP TABLE merchant",
        ],
    )
    fun `allows safe read-only SELECT queries`(sql: String) {
        ReadOnlySqlGuard.validate(sql)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "DELETE FROM merchant",
            "INSERT INTO merchant (code) VALUES ('x')",
            "WITH d AS (DELETE FROM merchant RETURNING *) SELECT * FROM d",
            "SELECT id INTO tmp_copy FROM merchant",
            "SELECT * FROM settlement_batch FOR UPDATE",
            "SELECT 1; DROP TABLE merchant",
        ],
    )
    fun `rejects mutating, stacked, and locking SQL queries`(sql: String) {
        shouldThrow<IllegalArgumentException> {
            ReadOnlySqlGuard.validate(sql)
        }
    }
}
