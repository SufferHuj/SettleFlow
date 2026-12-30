package io.github.sufferhuj.settleflow.database

import com.fasterxml.jackson.databind.JsonNode
import io.github.sufferhuj.settleflow.core.JsonMapper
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
    val expectedEventCount: Int?,
    val receivedEventCount: Int,
    val grossCaptured: BigDecimal,
    val totalRefunds: BigDecimal,
    val totalChargebacks: BigDecimal,
    val processingFees: BigDecimal,
    val rollingReserve: BigDecimal,
    val netPayout: BigDecimal,
    val payoutDecision: String?,
    val lastAdjustedBy: String?,
    val approvedBy: String?,
)

data class AuditLogRow(
    val eventType: String,
    val fromStatus: String?,
    val toStatus: String?,
    val actorId: String,
    val details: JsonNode,
)

data class DiscrepancyCaseDbRow(
    val id: UUID,
    val itemId: UUID,
    val reasonCode: String,
    val status: String,
    val externalCaseId: String,
    val externalCaseUrl: String,
)

data class RoleSecurityInfo(
    val currentUser: String,
    val canInsertMerchant: Boolean,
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
                .selectFrom(SETTLEMENT_BATCH)
                .where(SETTLEMENT_BATCH.BATCH_KEY.eq(batchKey))
                .fetchOne { record ->
                    BatchDbSnapshot(
                        id = record.id,
                        status = record.status,
                        expectedEventCount = record.expectedEventCount,
                        receivedEventCount = record.receivedEventCount ?: 0,
                        grossCaptured = record.grossCaptured ?: BigDecimal.ZERO,
                        totalRefunds = record.totalRefunds ?: BigDecimal.ZERO,
                        totalChargebacks = record.totalChargebacks ?: BigDecimal.ZERO,
                        processingFees = record.processingFees ?: BigDecimal.ZERO,
                        rollingReserve = record.rollingReserve ?: BigDecimal.ZERO,
                        netPayout = record.netPayout ?: BigDecimal.ZERO,
                        payoutDecision = record.payoutDecision,
                        lastAdjustedBy = record.lastAdjustedBy,
                        approvedBy = record.approvedBy,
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
        eventType: String? = null,
    ): String? =
        db.read { dsl ->
            val baseCondition =
                RECONCILIATION_ITEM.BATCH_ID
                    .eq(batchId)
                    .and(RECONCILIATION_ITEM.PAYMENT_REF.eq(paymentRef))
            val condition =
                if (eventType != null) {
                    baseCondition.and(RECONCILIATION_ITEM.EVENT_TYPE.eq(eventType))
                } else {
                    baseCondition
                }
            dsl
                .select(RECONCILIATION_ITEM.MISMATCH_DETAILS)
                .from(RECONCILIATION_ITEM)
                .where(condition)
                .orderBy(RECONCILIATION_ITEM.EVENT_TYPE.asc(), RECONCILIATION_ITEM.ID.asc())
                .limit(1)
                .fetchOne(RECONCILIATION_ITEM.MISMATCH_DETAILS)
                ?.data()
        }

    fun findMismatchDetails(
        batchId: UUID,
        paymentRef: String,
        eventType: String? = null,
    ): JsonNode? = findMismatchDetailsJson(batchId, paymentRef, eventType)?.let(JsonMapper.shared::readTree)

    fun listAuditLogs(
        batchId: UUID,
        limit: Int = DEFAULT_AUDIT_LIMIT,
    ): List<AuditLogRow> =
        db.read { dsl ->
            dsl
                .selectFrom(BATCH_AUDIT_LOG)
                .where(BATCH_AUDIT_LOG.BATCH_ID.eq(batchId))
                .orderBy(BATCH_AUDIT_LOG.CREATED_AT.asc(), BATCH_AUDIT_LOG.ID.asc())
                .limit(limit)
                .fetch { row ->
                    AuditLogRow(
                        eventType = row.eventType,
                        fromStatus = row.fromStatus,
                        toStatus = row.toStatus,
                        actorId = row.actorId,
                        details = parseJsonOrEmpty(row.details?.data()),
                    )
                }
        }

    fun listDiscrepancyCases(batchId: UUID): List<DiscrepancyCaseDbRow> =
        db.read { dsl ->
            dsl
                .selectFrom(DISCREPANCY_CASE)
                .where(DISCREPANCY_CASE.BATCH_ID.eq(batchId))
                .orderBy(DISCREPANCY_CASE.CREATED_AT.asc(), DISCREPANCY_CASE.ID.asc())
                .fetch { row ->
                    DiscrepancyCaseDbRow(
                        id = row.id,
                        itemId = row.itemId,
                        reasonCode = row.reasonCode,
                        status = row.status,
                        externalCaseId = row.externalCaseId,
                        externalCaseUrl = row.externalCaseUrl,
                    )
                }
        }

    fun readRoleSecurityInfo(): RoleSecurityInfo =
        db.read { dsl ->
            ReadOnlySqlGuard.validate(ROLE_SECURITY_SQL)
            val record =
                checkNotNull(dsl.fetchOne(ROLE_SECURITY_SQL)) {
                    "PostgreSQL role security probe returned no rows"
                }
            RoleSecurityInfo(
                currentUser = record.get(0, String::class.java).orEmpty(),
                canInsertMerchant = record.get(1, Boolean::class.javaObjectType) ?: false,
            )
        }

    fun countBatchesByMerchant(merchantId: UUID): Int =
        db.read { dsl ->
            dsl
                .select(DSL.count())
                .from(SETTLEMENT_BATCH)
                .where(SETTLEMENT_BATCH.MERCHANT_ID.eq(merchantId))
                .fetchOne(0, Int::class.java) ?: 0
        }

    private fun parseJsonOrEmpty(raw: String?): JsonNode =
        if (raw.isNullOrBlank()) {
            JsonMapper.shared.createObjectNode()
        } else {
            JsonMapper.shared.readTree(raw)
        }

    companion object {
        private const val DEFAULT_AUDIT_LIMIT = 100
        private const val ROLE_SECURITY_SQL =
            "SELECT current_user, has_table_privilege(current_user, 'merchant', 'INSERT')"
    }
}
