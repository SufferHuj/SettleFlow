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
            "SELECT \$\$INSERT INTO fake\$\$ AS label",
            "SELECT \$tag\$DELETE FROM merchant\$tag\$ AS label",
            "SELECT 1 AS \"DELETE\" FROM merchant",
            "SELECT E'it''s ok; DELETE FROM merchant' AS note",
            "/* /* nested */ outer */ SELECT count(*) FROM settlement_batch",
            "SELECT id FROM settlement_batch WHERE batch_key = \$1",
        ],
    )
    fun `allows safe read-only SELECT queries`(sql: String) {
        ReadOnlySqlGuard.validate(sql)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "",
            "   ",
            "-- only a comment",
            "/* only a block comment */",
            "/* unclosed comment SELECT 1",
            "/* /* nested unclosed */ SELECT 1",
            "SELECT 'unclosed literal",
            "SELECT E'unclosed\\",
            "SELECT \$\$unclosed",
            "SELECT \"unclosed",
            "DELETE FROM merchant",
            "INSERT INTO merchant (code) VALUES ('x')",
            "WITH d AS (DELETE FROM merchant RETURNING *) SELECT * FROM d",
            "WITH d AS (DELETE/**/FROM merchant RETURNING *) SELECT * FROM d",
            "SELECT * FROM merchant FOR/**/UPDATE",
            "SELECT id INTO/**/tmp FROM merchant",
            "SELECT id INTO tmp_copy FROM merchant",
            "SELECT * FROM settlement_batch FOR UPDATE",
            "SELECT * FROM settlement_batch FOR SHARE",
            "SELECT * FROM settlement_batch FOR NO KEY UPDATE",
            "SELECT * FROM settlement_batch FOR KEY SHARE",
            "SELECT 1; DROP TABLE merchant",
            "/* /* */ SELECT ' */ DELETE FROM merchant -- '",
            "SELECT \$\$'\$\$; DELETE FROM merchant -- '",
            "SELECT E'\\''; DELETE FROM merchant -- '",
            """SELECT 1 AS "'"; DELETE FROM merchant; SELECT 1 AS "'" """,
            """SELECT 1 AS "/*"; DELETE FROM merchant; -- */""",
            "SELECT set_config('default_transaction_read_only', 'off', false)",
            "SELECT pg_terminate_backend(123)",
            "SELECT \"pg_terminate_backend\"(123)",
            "SELECT pg_cancel_backend(123)",
            "SELECT lo_import('/etc/passwd')",
            "SELECT lo_export(1234, '/tmp/out')",
            "SELECT nextval('batch_audit_log_id_seq')",
            "SELECT setval('batch_audit_log_id_seq', 1)",
            "EXPLAIN SELECT * FROM merchant",
            "SET statement_timeout = 0",
            "COPY merchant TO '/tmp/x'",
            "LOCK TABLE merchant IN ACCESS EXCLUSIVE MODE",
            "LISTEN ch",
            "NOTIFY ch",
        ],
    )
    fun `rejects mutating stacked locking comment-bypass and side-effect SQL queries`(sql: String) {
        shouldThrow<IllegalArgumentException> {
            ReadOnlySqlGuard.validate(sql)
        }
    }
}
