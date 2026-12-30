package io.github.sufferhuj.settleflow.sut.repo

import com.fasterxml.jackson.core.type.TypeReference
import io.github.sufferhuj.settleflow.sut.domain.AcquirerEventRow
import io.github.sufferhuj.settleflow.sut.domain.Currency
import io.github.sufferhuj.settleflow.sut.domain.EventType
import io.github.sufferhuj.settleflow.sut.domain.ItemRecord
import io.github.sufferhuj.settleflow.sut.domain.ItemResponse
import io.github.sufferhuj.settleflow.sut.domain.JsonSupport
import io.github.sufferhuj.settleflow.sut.domain.LedgerPostingRow
import io.github.sufferhuj.settleflow.sut.domain.LedgerStatus
import io.github.sufferhuj.settleflow.sut.domain.MatchStatus
import io.github.sufferhuj.settleflow.sut.domain.PageResponse
import io.github.sufferhuj.settleflow.sut.domain.ResolutionAction
import java.math.BigDecimal
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Types
import java.util.UUID

data class ItemResolutionUpdate(
    val itemId: UUID,
    val status: MatchStatus,
    val action: ResolutionAction,
    val effectiveAmount: BigDecimal?,
    val effectiveType: EventType?,
    val includedInTotals: Boolean,
    val actorId: String,
)

object EventAndItemRepository {
    private const val ITEM_COLS =
        "id, batch_id, payment_ref, event_type, currency, match_status, acquirer_amount, " +
            "ledger_amount, ledger_type, ledger_status, effective_amount, effective_type, " +
            "mismatch_details::text AS mismatch_details_text, included_in_totals, resolution_action, resolved_by, " +
            "resolved_at, created_at, updated_at"

    fun insertAcquirerEventIfAbsent(
        conn: Connection,
        event: AcquirerEventRow,
    ): Boolean {
        val sql =
            """
            INSERT INTO acquirer_event (
                id, batch_key, merchant_id, payment_ref, event_type, amount, currency, occurred_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (batch_key, payment_ref, event_type) DO NOTHING
            """.trimIndent()
        return conn.prepareStatement(sql).use { stmt ->
            stmt.bind(
                UUID.randomUUID(),
                event.batchKey,
                event.merchantId,
                event.paymentRef,
                event.eventType,
                event.amount,
                event.currency,
                event.occurredAt,
            )
            stmt.executeUpdate() > 0
        }
    }

    fun countAcquirerEvents(
        conn: Connection,
        batchKey: String,
    ): Int =
        conn.prepareStatement("SELECT COUNT(*) FROM acquirer_event WHERE batch_key = ?").use { stmt ->
            stmt.bind(batchKey)
            stmt.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }

    fun listAcquirerEvents(
        conn: Connection,
        batchKey: String,
    ): List<AcquirerEventRow> {
        val sql =
            """
            SELECT batch_key, merchant_id, payment_ref, event_type, amount, currency, occurred_at
            FROM acquirer_event WHERE batch_key = ? ORDER BY occurred_at ASC, payment_ref ASC
            """.trimIndent()
        return conn.prepareStatement(sql).use { stmt ->
            stmt.bind(batchKey)
            stmt.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(
                            AcquirerEventRow(
                                batchKey = rs.getString("batch_key"),
                                merchantId = rs.getObject("merchant_id", UUID::class.java),
                                paymentRef = rs.getString("payment_ref"),
                                eventType = EventType.valueOf(rs.getString("event_type")),
                                amount = rs.getBigDecimal("amount"),
                                currency = Currency.valueOf(rs.getString("currency")),
                                occurredAt = rs.getTimestamp("occurred_at").toInstant(),
                            ),
                        )
                    }
                }
            }
        }
    }

    fun upsertLedgerPosting(
        conn: Connection,
        row: LedgerPostingRow,
    ): Boolean {
        val sql =
            """
            INSERT INTO ledger_posting (
                id, merchant_id, payment_ref, posting_type, amount, currency, status, source_updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (payment_ref) DO UPDATE SET
                posting_type = EXCLUDED.posting_type,
                amount = EXCLUDED.amount,
                currency = EXCLUDED.currency,
                status = EXCLUDED.status,
                source_updated_at = EXCLUDED.source_updated_at,
                ingested_at = NOW()
            WHERE EXCLUDED.source_updated_at >= ledger_posting.source_updated_at
            """.trimIndent()
        return conn.prepareStatement(sql).use { stmt ->
            stmt.bind(
                UUID.randomUUID(),
                row.merchantId,
                row.paymentRef,
                row.postingType,
                row.amount,
                row.currency,
                row.status,
                row.sourceUpdatedAt,
            )
            stmt.executeUpdate() > 0
        }
    }

    fun listLedgerPostingsForMerchant(
        conn: Connection,
        merchantId: UUID,
    ): Map<String, LedgerPostingRow> {
        val sql =
            """
            SELECT merchant_id, payment_ref, posting_type, amount, currency, status, source_updated_at
            FROM ledger_posting WHERE merchant_id = ?
            """.trimIndent()
        return conn.prepareStatement(sql).use { stmt ->
            stmt.bind(merchantId)
            stmt.executeQuery().use { rs ->
                buildMap {
                    while (rs.next()) {
                        val row =
                            LedgerPostingRow(
                                merchantId = rs.getObject("merchant_id", UUID::class.java),
                                paymentRef = rs.getString("payment_ref"),
                                postingType = EventType.valueOf(rs.getString("posting_type")),
                                amount = rs.getBigDecimal("amount"),
                                currency = Currency.valueOf(rs.getString("currency")),
                                status = LedgerStatus.valueOf(rs.getString("status")),
                                sourceUpdatedAt = rs.getTimestamp("source_updated_at").toInstant(),
                            )
                        put(row.paymentRef, row)
                    }
                }
            }
        }
    }

    fun findBatchesForMerchantPayment(
        conn: Connection,
        merchantId: UUID,
        paymentRef: String,
    ): List<UUID> {
        val sql =
            """
            SELECT DISTINCT batch_id FROM reconciliation_item
            WHERE payment_ref = ?
              AND batch_id IN (SELECT id FROM settlement_batch WHERE merchant_id = ?)
            """.trimIndent()
        return conn.prepareStatement(sql).use { stmt ->
            stmt.bind(paymentRef, merchantId)
            stmt.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(rs.getObject("batch_id", UUID::class.java))
                    }
                }
            }
        }
    }

    fun upsertItem(
        conn: Connection,
        item: ItemRecord,
    ) {
        val sql =
            """
            INSERT INTO reconciliation_item (
                id, batch_id, payment_ref, event_type, currency, match_status,
                acquirer_amount, ledger_amount, ledger_type, ledger_status,
                effective_amount, effective_type, mismatch_details, included_in_totals,
                created_at, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), NOW())
            ON CONFLICT (batch_id, payment_ref, event_type) DO UPDATE SET
                match_status = EXCLUDED.match_status,
                acquirer_amount = EXCLUDED.acquirer_amount,
                ledger_amount = EXCLUDED.ledger_amount,
                ledger_type = EXCLUDED.ledger_type,
                ledger_status = EXCLUDED.ledger_status,
                effective_amount = EXCLUDED.effective_amount,
                effective_type = EXCLUDED.effective_type,
                mismatch_details = EXCLUDED.mismatch_details,
                included_in_totals = EXCLUDED.included_in_totals,
                updated_at = NOW()
            WHERE reconciliation_item.resolution_action IS NULL
            """.trimIndent()
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(
                item.id,
                item.batchId,
                item.paymentRef,
                item.eventType,
                item.currency,
                item.matchStatus,
                NullableSqlValue(item.acquirerAmount, Types.NUMERIC),
                NullableSqlValue(item.ledgerAmount, Types.NUMERIC),
                NullableSqlValue(item.ledgerType, Types.VARCHAR),
                NullableSqlValue(item.ledgerStatus, Types.VARCHAR),
                NullableSqlValue(item.effectiveAmount, Types.NUMERIC),
                NullableSqlValue(item.effectiveType, Types.VARCHAR),
                JsonbValue(item.mismatchDetailsJson),
                item.includedInTotals,
            )
            stmt.executeUpdate()
        }
    }

    fun applyResolution(
        conn: Connection,
        update: ItemResolutionUpdate,
    ) {
        val sql =
            """
            UPDATE reconciliation_item
            SET match_status = ?, resolution_action = ?, effective_amount = ?,
                effective_type = ?, included_in_totals = ?, resolved_by = ?,
                resolved_at = NOW(), updated_at = NOW()
            WHERE id = ?
            """.trimIndent()
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(
                update.status,
                update.action,
                NullableSqlValue(update.effectiveAmount, Types.NUMERIC),
                NullableSqlValue(update.effectiveType, Types.VARCHAR),
                update.includedInTotals,
                update.actorId,
                update.itemId,
            )
            stmt.executeUpdate()
        }
    }

    fun setIncludedInTotals(
        conn: Connection,
        itemId: UUID,
        included: Boolean,
    ) {
        val sql = "UPDATE reconciliation_item SET included_in_totals = ?, updated_at = NOW() WHERE id = ?"
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(included, itemId)
            stmt.executeUpdate()
        }
    }

    fun findItemById(
        conn: Connection,
        batchId: UUID,
        itemId: UUID,
    ): ItemRecord? =
        conn.prepareStatement("SELECT $ITEM_COLS FROM reconciliation_item WHERE batch_id = ? AND id = ?").use { stmt ->
            stmt.bind(batchId, itemId)
            stmt.executeQuery().use { rs -> if (rs.next()) mapItem(rs) else null }
        }

    fun listAllItemsForBatch(
        conn: Connection,
        batchId: UUID,
    ): List<ItemRecord> {
        val sql = "SELECT $ITEM_COLS FROM reconciliation_item WHERE batch_id = ? ORDER BY payment_ref ASC"
        return conn.prepareStatement(sql).use { stmt ->
            stmt.bind(batchId)
            stmt.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) {
                        add(mapItem(rs))
                    }
                }
            }
        }
    }

    fun listItemsPaged(
        conn: Connection,
        batchId: UUID,
        matchStatus: MatchStatus?,
        paymentRef: String?,
        page: Int,
        pageSize: Int,
    ): PageResponse<ItemResponse> {
        val clauses = mutableListOf("batch_id = ?")
        val params = mutableListOf<Any?>(batchId)
        if (matchStatus != null) {
            clauses.add("match_status = ?")
            params.add(matchStatus.name)
        }
        if (!paymentRef.isNullOrBlank()) {
            clauses.add("payment_ref = ?")
            params.add(paymentRef)
        }
        val where = " WHERE ${clauses.joinToString(" AND ")}"
        val total =
            conn.prepareStatement("SELECT COUNT(*) FROM reconciliation_item$where").use { stmt ->
                stmt.bindList(params)
                stmt.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
            }
        val offset = (page - 1) * pageSize
        val sql = "SELECT $ITEM_COLS FROM reconciliation_item$where ORDER BY payment_ref ASC LIMIT ? OFFSET ?"
        val items =
            conn.prepareStatement(sql).use { stmt ->
                stmt.bindList(params + listOf(pageSize, offset))
                stmt.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(mapItem(rs).toItemResponse())
                        }
                    }
                }
            }
        val totalPages = if (total == 0) 0 else (total + pageSize - 1) / pageSize
        return PageResponse(items, page, pageSize, total, totalPages)
    }

    private fun mapItem(rs: ResultSet): ItemRecord =
        ItemRecord(
            id = rs.getObject("id", UUID::class.java),
            batchId = rs.getObject("batch_id", UUID::class.java),
            paymentRef = rs.getString("payment_ref"),
            eventType = EventType.valueOf(rs.getString("event_type")),
            currency = Currency.valueOf(rs.getString("currency")),
            matchStatus = MatchStatus.valueOf(rs.getString("match_status")),
            acquirerAmount = rs.getBigDecimal("acquirer_amount"),
            ledgerAmount = rs.getBigDecimal("ledger_amount"),
            ledgerType = rs.getString("ledger_type")?.let(EventType::valueOf),
            ledgerStatus = rs.getString("ledger_status")?.let(LedgerStatus::valueOf),
            effectiveAmount = rs.getBigDecimal("effective_amount"),
            effectiveType = rs.getString("effective_type")?.let(EventType::valueOf),
            mismatchDetailsJson = rs.getString("mismatch_details_text"),
            includedInTotals = rs.getBoolean("included_in_totals"),
            resolutionAction = rs.getString("resolution_action")?.let(ResolutionAction::valueOf),
            resolvedBy = rs.getString("resolved_by"),
            resolvedAt = rs.getTimestamp("resolved_at")?.toInstant(),
            createdAt = rs.getTimestamp("created_at").toInstant(),
            updatedAt = rs.getTimestamp("updated_at").toInstant(),
        )
}

fun ItemRecord.toItemResponse(): ItemResponse {
    val mapType = object : TypeReference<Map<String, Any?>>() {}
    return ItemResponse(
        id = id.toString(),
        batchId = batchId.toString(),
        paymentRef = paymentRef,
        eventType = eventType,
        currency = currency,
        matchStatus = matchStatus,
        acquirerAmount = acquirerAmount?.stripTrailingZeros()?.toPlainString(),
        ledgerAmount = ledgerAmount?.stripTrailingZeros()?.toPlainString(),
        ledgerType = ledgerType?.name,
        ledgerStatus = ledgerStatus?.name,
        effectiveAmount = effectiveAmount?.stripTrailingZeros()?.toPlainString(),
        effectiveType = effectiveType?.name,
        mismatchDetails = JsonSupport.mapper.readValue(mismatchDetailsJson, mapType),
        includedInTotals = includedInTotals,
        resolutionAction = resolutionAction?.name,
        resolvedBy = resolvedBy,
        resolvedAt = resolvedAt?.toString(),
        createdAt = createdAt.toString(),
        updatedAt = updatedAt.toString(),
    )
}
