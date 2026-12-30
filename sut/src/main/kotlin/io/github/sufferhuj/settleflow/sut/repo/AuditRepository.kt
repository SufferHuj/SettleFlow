package io.github.sufferhuj.settleflow.sut.repo

import io.github.sufferhuj.settleflow.sut.domain.BatchStatus
import io.github.sufferhuj.settleflow.sut.domain.JsonSupport
import java.sql.Connection
import java.util.UUID

object AuditRepository {
    fun append(
        conn: Connection,
        batchId: UUID,
        eventType: String,
        fromStatus: BatchStatus?,
        toStatus: BatchStatus?,
        actorId: String,
        details: Map<String, Any?> = emptyMap(),
    ) {
        val sql =
            """
            INSERT INTO batch_audit_log (batch_id, event_type, from_status, to_status, actor_id, details)
            VALUES (?, ?, ?, ?, ?, ?)
            """.trimIndent()
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(
                batchId,
                eventType,
                fromStatus?.name,
                toStatus?.name,
                actorId,
                JsonbValue(JsonSupport.mapper.writeValueAsString(details)),
            )
            stmt.executeUpdate()
        }
    }
}
