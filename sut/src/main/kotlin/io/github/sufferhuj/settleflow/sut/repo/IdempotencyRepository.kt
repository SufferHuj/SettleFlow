package io.github.sufferhuj.settleflow.sut.repo

import java.sql.Connection

data class StoredIdempotency(
    val requestHash: String,
    val responseStatus: Int,
    val responseBodyJson: String,
)

object IdempotencyRepository {
    fun find(
        conn: Connection,
        scope: String,
        key: String,
    ): StoredIdempotency? {
        val sql =
            """
            SELECT request_hash, response_status, response_body::text AS response_body_text
            FROM idempotency_record
            WHERE scope = ? AND idempotency_key = ?
            """.trimIndent()
        return conn.prepareStatement(sql).use { stmt ->
            stmt.bind(scope, key)
            stmt.executeQuery().use { rs ->
                if (!rs.next()) {
                    null
                } else {
                    StoredIdempotency(
                        requestHash = rs.getString("request_hash"),
                        responseStatus = rs.getInt("response_status"),
                        responseBodyJson = rs.getString("response_body_text"),
                    )
                }
            }
        }
    }

    fun insert(
        conn: Connection,
        scope: String,
        key: String,
        requestHash: String,
        responseStatus: Int,
        responseBodyJson: String,
    ) {
        val sql =
            """
            INSERT INTO idempotency_record (scope, idempotency_key, request_hash, response_status, response_body)
            VALUES (?, ?, ?, ?, ?)
            """.trimIndent()
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(scope, key, requestHash, responseStatus, JsonbValue(responseBodyJson))
            stmt.executeUpdate()
        }
    }
}
