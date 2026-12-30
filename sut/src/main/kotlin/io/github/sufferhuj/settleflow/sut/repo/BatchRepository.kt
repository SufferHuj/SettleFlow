package io.github.sufferhuj.settleflow.sut.repo

import io.github.sufferhuj.settleflow.sut.domain.BatchRecord
import io.github.sufferhuj.settleflow.sut.domain.BatchResponse
import io.github.sufferhuj.settleflow.sut.domain.BatchStatus
import io.github.sufferhuj.settleflow.sut.domain.Currency
import io.github.sufferhuj.settleflow.sut.domain.PageResponse
import io.github.sufferhuj.settleflow.sut.domain.PayoutDecision
import io.github.sufferhuj.settleflow.sut.domain.SettlementCalculator
import io.github.sufferhuj.settleflow.sut.domain.SettlementTotals
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

object BatchRepository {
    private const val SELECT_COLS =
        "id, batch_key, merchant_id, settlement_date, currency, status, expected_event_count, " +
            "received_event_count, gross_captured, total_refunds, total_chargebacks, processing_fees, " +
            "rolling_reserve, net_payout, payout_decision, last_adjusted_by, approved_by, approved_at, " +
            "settled_at, created_at, updated_at"

    fun findOrCreate(
        conn: Connection,
        batchKey: String,
        merchantId: UUID,
        settlementDate: LocalDate,
        currency: Currency,
    ): BatchRecord {
        findByKey(conn, batchKey)?.let { return it }
        val now = Instant.now()
        val sql =
            """
            INSERT INTO settlement_batch (
                id, batch_key, merchant_id, settlement_date, currency, status, created_at, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (batch_key) DO NOTHING
            """.trimIndent()
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(
                UUID.randomUUID(),
                batchKey,
                merchantId,
                settlementDate,
                currency,
                BatchStatus.INGESTING,
                now,
                now,
            )
            stmt.executeUpdate()
        }
        return checkNotNull(findByKey(conn, batchKey)) { "Failed to load batch $batchKey after upsert" }
    }

    fun findById(
        conn: Connection,
        id: UUID,
        forUpdate: Boolean = false,
    ): BatchRecord? {
        val lock = if (forUpdate) " FOR UPDATE" else ""
        return conn.prepareStatement("SELECT $SELECT_COLS FROM settlement_batch WHERE id = ?$lock").use { stmt ->
            stmt.bind(id)
            stmt.executeQuery().use { rs -> if (rs.next()) mapRow(rs) else null }
        }
    }

    fun findByKey(
        conn: Connection,
        batchKey: String,
        forUpdate: Boolean = false,
    ): BatchRecord? {
        val lock = if (forUpdate) " FOR UPDATE" else ""
        return conn.prepareStatement("SELECT $SELECT_COLS FROM settlement_batch WHERE batch_key = ?$lock").use { stmt ->
            stmt.bind(batchKey)
            stmt.executeQuery().use { rs -> if (rs.next()) mapRow(rs) else null }
        }
    }

    fun updateTotalsAndStatus(
        conn: Connection,
        batchId: UUID,
        status: BatchStatus,
        expectedCount: Int?,
        receivedCount: Int,
        totals: SettlementTotals,
    ) {
        val sql =
            """
            UPDATE settlement_batch
            SET status = ?, expected_event_count = ?, received_event_count = ?,
                gross_captured = ?, total_refunds = ?, total_chargebacks = ?,
                processing_fees = ?, rolling_reserve = ?, net_payout = ?,
                payout_decision = ?, updated_at = NOW()
            WHERE id = ?
            """.trimIndent()
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(
                status,
                NullableSqlValue(expectedCount, Types.INTEGER),
                receivedCount,
                totals.grossCaptured,
                totals.totalRefunds,
                totals.totalChargebacks,
                totals.processingFees,
                totals.rollingReserve,
                totals.netPayout,
                totals.payoutDecision,
                batchId,
            )
            stmt.executeUpdate()
        }
    }

    fun updateStatus(
        conn: Connection,
        batchId: UUID,
        status: BatchStatus,
        expectedCount: Int? = null,
        receivedCount: Int? = null,
    ) {
        val sql =
            """
            UPDATE settlement_batch
            SET status = ?,
                expected_event_count = COALESCE(?, expected_event_count),
                received_event_count = COALESCE(?, received_event_count),
                updated_at = NOW()
            WHERE id = ?
            """.trimIndent()
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(
                status,
                NullableSqlValue(expectedCount, Types.INTEGER),
                NullableSqlValue(receivedCount, Types.INTEGER),
                batchId,
            )
            stmt.executeUpdate()
        }
    }

    fun setLastAdjustedBy(
        conn: Connection,
        batchId: UUID,
        actorId: String,
    ) {
        val sql = "UPDATE settlement_batch SET last_adjusted_by = ?, updated_at = NOW() WHERE id = ?"
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(actorId, batchId)
            stmt.executeUpdate()
        }
    }

    fun clearApproval(
        conn: Connection,
        batchId: UUID,
    ) {
        val sql = "UPDATE settlement_batch SET approved_by = NULL, approved_at = NULL, updated_at = NOW() WHERE id = ?"
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(batchId)
            stmt.executeUpdate()
        }
    }

    fun markApproved(
        conn: Connection,
        batchId: UUID,
        actorId: String,
        approvedAt: Instant,
    ) {
        val sql =
            """
            UPDATE settlement_batch
            SET status = ?, approved_by = ?, approved_at = ?, updated_at = NOW()
            WHERE id = ?
            """.trimIndent()
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(BatchStatus.APPROVED, actorId, approvedAt, batchId)
            stmt.executeUpdate()
        }
    }

    fun markSettled(
        conn: Connection,
        batchId: UUID,
        settledAt: Instant,
    ) {
        val sql = "UPDATE settlement_batch SET status = ?, settled_at = ?, updated_at = NOW() WHERE id = ?"
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(BatchStatus.SETTLED, settledAt, batchId)
            stmt.executeUpdate()
        }
    }

    fun list(
        conn: Connection,
        merchantId: UUID?,
        status: BatchStatus?,
        page: Int,
        pageSize: Int,
    ): PageResponse<BatchResponse> {
        val clauses = mutableListOf<String>()
        val params = mutableListOf<Any?>()
        if (merchantId != null) {
            clauses.add("merchant_id = ?")
            params.add(merchantId)
        }
        if (status != null) {
            clauses.add("status = ?")
            params.add(status.name)
        }
        val where = if (clauses.isEmpty()) "" else " WHERE ${clauses.joinToString(" AND ")}"
        val total = countRows(conn, "SELECT COUNT(*) FROM settlement_batch$where", params)
        val offset = (page - 1) * pageSize
        val sql =
            "SELECT $SELECT_COLS FROM settlement_batch$where " +
                "ORDER BY settlement_date DESC, created_at DESC LIMIT ? OFFSET ?"
        val items =
            conn.prepareStatement(sql).use { stmt ->
                stmt.bindList(params + listOf(pageSize, offset))
                stmt.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(mapRow(rs).toResponse())
                        }
                    }
                }
            }
        val totalPages = if (total == 0) 0 else (total + pageSize - 1) / pageSize
        return PageResponse(items, page, pageSize, total, totalPages)
    }

    fun deleteById(
        conn: Connection,
        id: UUID,
    ): Boolean {
        conn.prepareStatement("DELETE FROM idempotency_record WHERE scope = ?").use { stmt ->
            stmt.bind("approve:$id")
            stmt.executeUpdate()
        }
        return conn.prepareStatement("DELETE FROM settlement_batch WHERE id = ?").use { stmt ->
            stmt.bind(id)
            stmt.executeUpdate() > 0
        }
    }

    private fun countRows(
        conn: Connection,
        sql: String,
        params: List<Any?>,
    ): Int =
        conn.prepareStatement(sql).use { stmt ->
            stmt.bindList(params)
            stmt.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }

    private fun mapRow(rs: ResultSet): BatchRecord =
        BatchRecord(
            id = rs.getObject("id", UUID::class.java),
            batchKey = rs.getString("batch_key"),
            merchantId = rs.getObject("merchant_id", UUID::class.java),
            settlementDate = rs.getObject("settlement_date", LocalDate::class.java),
            currency = Currency.valueOf(rs.getString("currency")),
            status = BatchStatus.valueOf(rs.getString("status")),
            expectedEventCount = rs.getInt("expected_event_count").takeUnless { rs.wasNull() },
            receivedEventCount = rs.getInt("received_event_count"),
            grossCaptured = rs.getBigDecimal("gross_captured"),
            totalRefunds = rs.getBigDecimal("total_refunds"),
            totalChargebacks = rs.getBigDecimal("total_chargebacks"),
            processingFees = rs.getBigDecimal("processing_fees"),
            rollingReserve = rs.getBigDecimal("rolling_reserve"),
            netPayout = rs.getBigDecimal("net_payout"),
            payoutDecision = rs.getString("payout_decision")?.let(PayoutDecision::valueOf),
            lastAdjustedBy = rs.getString("last_adjusted_by"),
            approvedBy = rs.getString("approved_by"),
            approvedAt = rs.getTimestamp("approved_at")?.toInstant(),
            settledAt = rs.getTimestamp("settled_at")?.toInstant(),
            createdAt = rs.getTimestamp("created_at").toInstant(),
            updatedAt = rs.getTimestamp("updated_at").toInstant(),
        )
}

fun BatchRecord.toResponse(): BatchResponse {
    val scale = currency.scale
    return BatchResponse(
        id = id.toString(),
        batchKey = batchKey,
        merchantId = merchantId.toString(),
        settlementDate = settlementDate.toString(),
        currency = currency,
        status = status,
        expectedEventCount = expectedEventCount,
        receivedEventCount = receivedEventCount,
        grossCaptured = SettlementCalculator.format(grossCaptured, scale),
        totalRefunds = SettlementCalculator.format(totalRefunds, scale),
        totalChargebacks = SettlementCalculator.format(totalChargebacks, scale),
        processingFees = SettlementCalculator.format(processingFees, scale),
        rollingReserve = SettlementCalculator.format(rollingReserve, scale),
        netPayout = SettlementCalculator.format(netPayout, scale),
        payoutDecision = payoutDecision,
        lastAdjustedBy = lastAdjustedBy,
        approvedBy = approvedBy,
        approvedAt = approvedAt?.toString(),
        settledAt = settledAt?.toString(),
        createdAt = createdAt.toString(),
        updatedAt = updatedAt.toString(),
    )
}
