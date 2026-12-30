package io.github.sufferhuj.settleflow.database

import io.github.sufferhuj.settleflow.db.generated.tables.references.ACQUIRER_EVENT
import io.github.sufferhuj.settleflow.db.generated.tables.references.BATCH_AUDIT_LOG
import io.github.sufferhuj.settleflow.db.generated.tables.references.DISCREPANCY_CASE
import io.github.sufferhuj.settleflow.db.generated.tables.references.LEDGER_POSTING
import io.github.sufferhuj.settleflow.db.generated.tables.references.MERCHANT
import io.github.sufferhuj.settleflow.db.generated.tables.references.RECONCILIATION_ITEM
import io.github.sufferhuj.settleflow.db.generated.tables.references.SETTLEMENT_BATCH
import org.jooq.impl.DSL
import java.math.BigDecimal
import java.util.UUID

data class BatchDbSnapshot(
    val id: UUID,
    val status: String,
    val receivedEventCount: Int,
    val grossCaptured: BigDecimal,
    val processingFees: BigDecimal,
    val rollingReserve: BigDecimal,
    val netPayout: BigDecimal,
    val payoutDecision: String?,
)

data class AuditLogRow(
    val eventType: String,
    val fromStatus: String?,
    val toStatus: String?,
    val actorId: String,
)

class SettlementQueries(
    private val db: ReadOnlyDatabase,
) {
    fun countMerchantsById(merchantId: UUID): Int =
        db.read { dsl ->
            dsl
                .selectCount()
                .from(MERCHANT)
                .where(MERCHANT.ID.eq(merchantId))
                .fetchOne(0, Int::class.java) ?: 0
        }

    fun findBatchSnapshot(batchKey: String): BatchDbSnapshot? =
        db.read { dsl ->
            dsl
                .select(
                    SETTLEMENT_BATCH.ID,
                    SETTLEMENT_BATCH.STATUS,
                    SETTLEMENT_BATCH.RECEIVED_EVENT_COUNT,
                    SETTLEMENT_BATCH.GROSS_CAPTURED,
                    SETTLEMENT_BATCH.PROCESSING_FEES,
                    SETTLEMENT_BATCH.ROLLING_RESERVE,
                    SETTLEMENT_BATCH.NET_PAYOUT,
                    SETTLEMENT_BATCH.PAYOUT_DECISION,
                ).from(SETTLEMENT_BATCH)
                .where(SETTLEMENT_BATCH.BATCH_KEY.eq(batchKey))
                .fetchOne { record ->
                    BatchDbSnapshot(
                        id = record.getValue(SETTLEMENT_BATCH.ID) ?: error("batch.id is null"),
                        status = record.getValue(SETTLEMENT_BATCH.STATUS) ?: error("batch.status is null"),
                        receivedEventCount = record.getValue(SETTLEMENT_BATCH.RECEIVED_EVENT_COUNT) ?: 0,
                        grossCaptured = record.getValue(SETTLEMENT_BATCH.GROSS_CAPTURED) ?: BigDecimal.ZERO,
                        processingFees = record.getValue(SETTLEMENT_BATCH.PROCESSING_FEES) ?: BigDecimal.ZERO,
                        rollingReserve = record.getValue(SETTLEMENT_BATCH.ROLLING_RESERVE) ?: BigDecimal.ZERO,
                        netPayout = record.getValue(SETTLEMENT_BATCH.NET_PAYOUT) ?: BigDecimal.ZERO,
                        payoutDecision = record.getValue(SETTLEMENT_BATCH.PAYOUT_DECISION),
                    )
                }
        }

    fun countAcquirerEvents(batchKey: String): Int =
        db.read { dsl ->
            dsl
                .selectCount()
                .from(ACQUIRER_EVENT)
                .where(ACQUIRER_EVENT.BATCH_KEY.eq(batchKey))
                .fetchOne(0, Int::class.java) ?: 0
        }

    fun findLedgerAmount(paymentRef: String): BigDecimal? =
        db.read { dsl ->
            dsl
                .select(LEDGER_POSTING.AMOUNT)
                .from(LEDGER_POSTING)
                .where(LEDGER_POSTING.PAYMENT_REF.eq(paymentRef))
                .fetchOne(LEDGER_POSTING.AMOUNT)
        }

    fun countDiscrepancyCases(
        batchId: UUID,
        status: String? = null,
    ): Int =
        db.read { dsl ->
            val condition =
                if (status != null) {
                    DISCREPANCY_CASE.BATCH_ID.eq(batchId).and(DISCREPANCY_CASE.STATUS.eq(status))
                } else {
                    DISCREPANCY_CASE.BATCH_ID.eq(batchId)
                }
            dsl
                .selectCount()
                .from(DISCREPANCY_CASE)
                .where(condition)
                .fetchOne(0, Int::class.java) ?: 0
        }

    fun findMismatchDetailsJson(
        batchId: UUID,
        paymentRef: String,
    ): String? =
        db.read { dsl ->
            dsl
                .select(RECONCILIATION_ITEM.MISMATCH_DETAILS)
                .from(RECONCILIATION_ITEM)
                .where(
                    RECONCILIATION_ITEM.BATCH_ID
                        .eq(batchId)
                        .and(RECONCILIATION_ITEM.PAYMENT_REF.eq(paymentRef)),
                ).limit(1)
                .fetchOne(RECONCILIATION_ITEM.MISMATCH_DETAILS)
                ?.data()
        }

    fun listAuditLogs(
        batchId: UUID,
        limit: Int = DEFAULT_AUDIT_LIMIT,
    ): List<AuditLogRow> =
        db.read { dsl ->
            dsl
                .select(
                    BATCH_AUDIT_LOG.EVENT_TYPE,
                    BATCH_AUDIT_LOG.FROM_STATUS,
                    BATCH_AUDIT_LOG.TO_STATUS,
                    BATCH_AUDIT_LOG.ACTOR_ID,
                ).from(BATCH_AUDIT_LOG)
                .where(BATCH_AUDIT_LOG.BATCH_ID.eq(batchId))
                .orderBy(BATCH_AUDIT_LOG.ID.asc())
                .limit(limit)
                .fetch { row ->
                    AuditLogRow(
                        eventType = row.getValue(BATCH_AUDIT_LOG.EVENT_TYPE).orEmpty(),
                        fromStatus = row.getValue(BATCH_AUDIT_LOG.FROM_STATUS),
                        toStatus = row.getValue(BATCH_AUDIT_LOG.TO_STATUS),
                        actorId = row.getValue(BATCH_AUDIT_LOG.ACTOR_ID).orEmpty(),
                    )
                }
        }

    fun countRowsByMerchant(merchantId: UUID): Int =
        db.read { dsl ->
            dsl
                .select(DSL.count())
                .from(SETTLEMENT_BATCH)
                .where(SETTLEMENT_BATCH.MERCHANT_ID.eq(merchantId))
                .fetchOne(0, Int::class.java) ?: 0
        }

    companion object {
        private const val DEFAULT_AUDIT_LIMIT = 100
    }
}
