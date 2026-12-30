package io.github.sufferhuj.settleflow.sut.repo

import io.github.sufferhuj.settleflow.sut.domain.CaseRecord
import io.github.sufferhuj.settleflow.sut.domain.CaseResponse
import io.github.sufferhuj.settleflow.sut.domain.CaseStatus
import io.github.sufferhuj.settleflow.sut.domain.ExportJobRecord
import io.github.sufferhuj.settleflow.sut.domain.ExportJobResponse
import io.github.sufferhuj.settleflow.sut.domain.ExportStatus
import java.sql.Connection
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

object CaseAndExportRepository {
    fun insertCase(
        conn: Connection,
        record: CaseRecord,
    ): CaseRecord {
        val sql =
            """
            INSERT INTO discrepancy_case (
                id, batch_id, item_id, reason_code, status,
                external_case_id, external_case_url, notes, opened_by, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent()
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(
                record.id,
                record.batchId,
                record.itemId,
                record.reasonCode,
                record.status,
                record.externalCaseId,
                record.externalCaseUrl,
                record.notes,
                record.openedBy,
                record.createdAt,
            )
            stmt.executeUpdate()
        }
        return record
    }

    fun hasOpenCase(
        conn: Connection,
        itemId: UUID,
        reasonCode: String? = null,
    ): Boolean {
        val sql =
            if (reasonCode == null) {
                "SELECT 1 FROM discrepancy_case WHERE item_id = ? AND status = 'OPEN' LIMIT 1"
            } else {
                "SELECT 1 FROM discrepancy_case WHERE item_id = ? AND reason_code = ? AND status = 'OPEN' LIMIT 1"
            }
        return conn.prepareStatement(sql).use { stmt ->
            if (reasonCode == null) stmt.bind(itemId) else stmt.bind(itemId, reasonCode)
            stmt.executeQuery().use { rs -> rs.next() }
        }
    }

    fun findOpenItemIdsForBatch(
        conn: Connection,
        batchId: UUID,
    ): Set<UUID> {
        val sql = "SELECT DISTINCT item_id FROM discrepancy_case WHERE batch_id = ? AND status = 'OPEN'"
        return conn.prepareStatement(sql).use { stmt ->
            stmt.bind(batchId)
            stmt.executeQuery().use { rs ->
                buildSet {
                    while (rs.next()) {
                        add(rs.getObject("item_id", UUID::class.java))
                    }
                }
            }
        }
    }

    fun closeOpenCasesForItem(
        conn: Connection,
        itemId: UUID,
        actorId: String,
    ) {
        val sql =
            """
            UPDATE discrepancy_case
            SET status = 'CLOSED', closed_by = ?, closed_at = NOW()
            WHERE item_id = ? AND status = 'OPEN'
            """.trimIndent()
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(actorId, itemId)
            stmt.executeUpdate()
        }
    }

    fun listCasesForBatch(
        conn: Connection,
        batchId: UUID,
    ): List<CaseResponse> {
        val sql =
            """
            SELECT id, batch_id, item_id, reason_code, status, external_case_id,
                   external_case_url, notes, opened_by, closed_by, created_at, closed_at
            FROM discrepancy_case WHERE batch_id = ? ORDER BY created_at DESC
            """.trimIndent()
        return conn.prepareStatement(sql).use { stmt ->
            stmt.bind(batchId)
            stmt.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(mapCase(rs).toResponse())
                    }
                }
            }
        }
    }

    fun insertExportJob(
        conn: Connection,
        job: ExportJobRecord,
    ): ExportJobRecord {
        val sql =
            """
            INSERT INTO export_job (id, batch_id, status, file_name, content_type, created_at)
            VALUES (?, ?, ?, ?, ?, ?)
            """.trimIndent()
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(job.id, job.batchId, job.status, job.fileName, job.contentType, job.createdAt)
            stmt.executeUpdate()
        }
        return job
    }

    fun completeExportJob(
        conn: Connection,
        jobId: UUID,
        payload: ByteArray,
    ) {
        val sql = "UPDATE export_job SET status = 'READY', payload = ?, completed_at = ? WHERE id = ?"
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(payload, Instant.now(), jobId)
            stmt.executeUpdate()
        }
    }

    fun failExportJob(
        conn: Connection,
        jobId: UUID,
        errorMessage: String,
    ) {
        val sql = "UPDATE export_job SET status = 'FAILED', error_message = ?, completed_at = ? WHERE id = ?"
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(errorMessage, Instant.now(), jobId)
            stmt.executeUpdate()
        }
    }

    fun findExportJob(
        conn: Connection,
        jobId: UUID,
    ): ExportJobRecord? {
        val sql =
            """
            SELECT id, batch_id, status, file_name, content_type, payload, error_message, created_at, completed_at
            FROM export_job WHERE id = ?
            """.trimIndent()
        return conn.prepareStatement(sql).use { stmt ->
            stmt.bind(jobId)
            stmt.executeQuery().use { rs -> if (rs.next()) mapExport(rs) else null }
        }
    }

    private fun mapCase(rs: ResultSet): CaseRecord =
        CaseRecord(
            id = rs.getObject("id", UUID::class.java),
            batchId = rs.getObject("batch_id", UUID::class.java),
            itemId = rs.getObject("item_id", UUID::class.java),
            reasonCode = rs.getString("reason_code"),
            status = CaseStatus.valueOf(rs.getString("status")),
            externalCaseId = rs.getString("external_case_id"),
            externalCaseUrl = rs.getString("external_case_url"),
            notes = rs.getString("notes"),
            openedBy = rs.getString("opened_by"),
            closedBy = rs.getString("closed_by"),
            createdAt = rs.getTimestamp("created_at").toInstant(),
            closedAt = rs.getTimestamp("closed_at")?.toInstant(),
        )

    private fun mapExport(rs: ResultSet): ExportJobRecord =
        ExportJobRecord(
            id = rs.getObject("id", UUID::class.java),
            batchId = rs.getObject("batch_id", UUID::class.java),
            status = ExportStatus.valueOf(rs.getString("status")),
            fileName = rs.getString("file_name"),
            contentType = rs.getString("content_type"),
            payload = rs.getBytes("payload"),
            errorMessage = rs.getString("error_message"),
            createdAt = rs.getTimestamp("created_at").toInstant(),
            completedAt = rs.getTimestamp("completed_at")?.toInstant(),
        )
}

fun CaseRecord.toResponse(): CaseResponse =
    CaseResponse(
        id = id.toString(),
        batchId = batchId.toString(),
        itemId = itemId.toString(),
        reasonCode = reasonCode,
        status = status,
        externalCaseId = externalCaseId,
        externalCaseUrl = externalCaseUrl,
        notes = notes,
        openedBy = openedBy,
        closedBy = closedBy,
        createdAt = createdAt.toString(),
        closedAt = closedAt?.toString(),
    )

fun ExportJobRecord.toResponse(): ExportJobResponse =
    ExportJobResponse(
        id = id.toString(),
        batchId = batchId.toString(),
        status = status,
        fileName = fileName,
        contentType = contentType,
        errorMessage = errorMessage,
        createdAt = createdAt.toString(),
        completedAt = completedAt?.toString(),
    )
