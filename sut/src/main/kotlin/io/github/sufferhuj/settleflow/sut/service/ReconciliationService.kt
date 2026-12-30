package io.github.sufferhuj.settleflow.sut.service

import io.github.sufferhuj.settleflow.sut.domain.AcquirerBatchClosedEvent
import io.github.sufferhuj.settleflow.sut.domain.AcquirerClearingEvent
import io.github.sufferhuj.settleflow.sut.domain.AcquirerEventRow
import io.github.sufferhuj.settleflow.sut.domain.BatchRecord
import io.github.sufferhuj.settleflow.sut.domain.BatchStatus
import io.github.sufferhuj.settleflow.sut.domain.ItemRecord
import io.github.sufferhuj.settleflow.sut.domain.JsonSupport
import io.github.sufferhuj.settleflow.sut.domain.LedgerPostingEvent
import io.github.sufferhuj.settleflow.sut.domain.LedgerPostingRow
import io.github.sufferhuj.settleflow.sut.domain.LedgerStatus
import io.github.sufferhuj.settleflow.sut.domain.MatchStatus
import io.github.sufferhuj.settleflow.sut.domain.MerchantRecord
import io.github.sufferhuj.settleflow.sut.domain.SettlementCalculator
import io.github.sufferhuj.settleflow.sut.repo.AuditRepository
import io.github.sufferhuj.settleflow.sut.repo.BatchRepository
import io.github.sufferhuj.settleflow.sut.repo.CaseAndExportRepository
import io.github.sufferhuj.settleflow.sut.repo.EventAndItemRepository
import io.github.sufferhuj.settleflow.sut.repo.MerchantRepository
import java.math.BigDecimal
import java.sql.Connection
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class ReconciliationService {
    fun handleAcquirerEvent(
        conn: Connection,
        event: AcquirerClearingEvent,
    ) {
        val merchant = MerchantRepository.findById(conn, UUID.fromString(event.merchantId)) ?: return
        val settlementDate = event.occurredAt.atOffset(ZoneOffset.UTC).toLocalDate()
        val batch = BatchRepository.findOrCreate(conn, event.batchKey, merchant.id, settlementDate, merchant.currency)
        val locked = BatchRepository.findById(conn, batch.id, forUpdate = true) ?: return

        if (locked.status == BatchStatus.SETTLED) {
            appendIgnoredAudit(
                conn,
                locked,
                "ACQUIRER_EVENT_IGNORED_SETTLED",
                mapOf("paymentRef" to event.paymentRef, "eventType" to event.eventType.name),
            )
        } else {
            ingestActiveAcquirerEvent(conn, locked, merchant, event)
        }
    }

    fun handleBatchClosed(
        conn: Connection,
        event: AcquirerBatchClosedEvent,
    ) {
        val merchant = MerchantRepository.findById(conn, UUID.fromString(event.merchantId)) ?: return
        val batch =
            BatchRepository.findOrCreate(conn, event.batchKey, merchant.id, event.settlementDate, merchant.currency)
        val locked = BatchRepository.findById(conn, batch.id, forUpdate = true) ?: return

        if (locked.status == BatchStatus.SETTLED) {
            appendIgnoredAudit(
                conn,
                locked,
                "BATCH_CLOSED_IGNORED_SETTLED",
                mapOf("status" to event.status, "expectedEventCount" to event.expectedEventCount),
            )
        } else {
            evaluateGate(conn, locked, merchant, event)
        }
    }

    fun handleLedgerPosting(
        conn: Connection,
        event: LedgerPostingEvent,
    ) {
        val merchant = MerchantRepository.findById(conn, UUID.fromString(event.merchantId)) ?: return
        val updated =
            EventAndItemRepository.upsertLedgerPosting(
                conn,
                LedgerPostingRow(
                    merchantId = merchant.id,
                    paymentRef = event.paymentRef,
                    postingType = event.postingType,
                    amount = event.amount,
                    currency = event.currency,
                    status = event.status,
                    sourceUpdatedAt = event.updatedAt,
                ),
            )
        if (!updated) return

        val candidateBatchIds =
            EventAndItemRepository.findBatchesForMerchantPayment(conn, merchant.id, event.paymentRef)
        for (batchId in candidateBatchIds) {
            val batch = BatchRepository.findById(conn, batchId, forUpdate = true) ?: continue
            if (batch.status == BatchStatus.SETTLED) {
                appendIgnoredAudit(
                    conn,
                    batch,
                    "LEDGER_UPDATE_IGNORED_SETTLED",
                    mapOf("paymentRef" to event.paymentRef, "amount" to event.amount.toPlainString()),
                )
            } else if (batch.expectedEventCount != null && batch.receivedEventCount == batch.expectedEventCount) {
                reconcileBatch(conn, batch, merchant, batch.expectedEventCount, batch.receivedEventCount)
            }
        }
    }

    fun recalculateExistingBatch(
        conn: Connection,
        batch: BatchRecord,
        merchant: MerchantRecord,
    ) {
        val openItemIds = CaseAndExportRepository.findOpenItemIdsForBatch(conn, batch.id)
        val items = EventAndItemRepository.listAllItemsForBatch(conn, batch.id)
        val eligible =
            items.filter { item ->
                val isOpen = item.id in openItemIds
                val isEligibleStatus =
                    item.matchStatus == MatchStatus.MATCHED || item.matchStatus == MatchStatus.ADJUSTED
                val shouldInclude = isEligibleStatus && !isOpen
                if (item.includedInTotals != shouldInclude) {
                    EventAndItemRepository.setIncludedInTotals(conn, item.id, shouldInclude)
                }
                shouldInclude
            }
        val totals = SettlementCalculator.calculate(merchant, eligible)
        val hasUnresolved = items.any { it.matchStatus in UNRESOLVED_STATUSES || it.id in openItemIds }
        val nextStatus = resolveNextStatus(batch, hasUnresolved, totals.netPayout)
        if (batch.status == BatchStatus.APPROVED && nextStatus != BatchStatus.APPROVED) {
            BatchRepository.clearApproval(conn, batch.id)
        }
        BatchRepository.updateTotalsAndStatus(
            conn = conn,
            batchId = batch.id,
            status = nextStatus,
            expectedCount = batch.expectedEventCount,
            receivedCount = batch.receivedEventCount,
            totals = totals,
        )
        if (nextStatus != batch.status) {
            AuditRepository.append(
                conn = conn,
                batchId = batch.id,
                eventType = "BATCH_STATUS_CHANGED",
                fromStatus = batch.status,
                toStatus = nextStatus,
                actorId = KAFKA_ACTOR,
                details = mapOf("netPayout" to totals.netPayout.toPlainString()),
            )
        }
    }

    private fun ingestActiveAcquirerEvent(
        conn: Connection,
        locked: BatchRecord,
        merchant: MerchantRecord,
        event: AcquirerClearingEvent,
    ) {
        val inserted =
            EventAndItemRepository.insertAcquirerEventIfAbsent(
                conn,
                AcquirerEventRow(
                    batchKey = event.batchKey,
                    merchantId = merchant.id,
                    paymentRef = event.paymentRef,
                    eventType = event.eventType,
                    amount = event.amount,
                    currency = event.currency,
                    occurredAt = event.occurredAt,
                ),
            )
        if (!inserted) return

        val received = EventAndItemRepository.countAcquirerEvents(conn, locked.batchKey)
        if (locked.expectedEventCount != null && received == locked.expectedEventCount) {
            reconcileBatch(conn, locked, merchant, locked.expectedEventCount, received)
        } else {
            val nextStatus = if (locked.expectedEventCount != null) BatchStatus.GATE_FAILED else locked.status
            BatchRepository.updateStatus(conn, locked.id, nextStatus, locked.expectedEventCount, received)
        }
    }

    private fun evaluateGate(
        conn: Connection,
        locked: BatchRecord,
        merchant: MerchantRecord,
        event: AcquirerBatchClosedEvent,
    ) {
        val received = EventAndItemRepository.countAcquirerEvents(conn, locked.batchKey)
        if (event.status == STATUS_SEALED && received == event.expectedEventCount) {
            reconcileBatch(conn, locked, merchant, event.expectedEventCount, received)
        } else {
            BatchRepository.updateStatus(conn, locked.id, BatchStatus.GATE_FAILED, event.expectedEventCount, received)
            AuditRepository.append(
                conn = conn,
                batchId = locked.id,
                eventType = "GATE_CHECK_FAILED",
                fromStatus = locked.status,
                toStatus = BatchStatus.GATE_FAILED,
                actorId = KAFKA_ACTOR,
                details =
                    mapOf(
                        "signal" to event.status,
                        "expected" to event.expectedEventCount,
                        "received" to received,
                    ),
            )
        }
    }

    private fun appendIgnoredAudit(
        conn: Connection,
        batch: BatchRecord,
        eventType: String,
        details: Map<String, Any?>,
    ) {
        AuditRepository.append(
            conn = conn,
            batchId = batch.id,
            eventType = eventType,
            fromStatus = batch.status,
            toStatus = batch.status,
            actorId = KAFKA_ACTOR,
            details = details,
        )
    }

    private fun reconcileBatch(
        conn: Connection,
        batch: BatchRecord,
        merchant: MerchantRecord,
        expectedCount: Int,
        receivedCount: Int,
    ) {
        val acquirerEvents = EventAndItemRepository.listAcquirerEvents(conn, batch.batchKey)
        val ledgerMap = EventAndItemRepository.listLedgerPostingsForMerchant(conn, merchant.id)
        val matchedRefs = mutableSetOf<String>()

        for (event in acquirerEvents) {
            matchedRefs.add(event.paymentRef)
            val ledger = ledgerMap[event.paymentRef]
            EventAndItemRepository.upsertItem(conn, buildAcquirerItem(batch.id, event, ledger))
        }

        for ((ref, ledger) in ledgerMap) {
            if (ref !in matchedRefs) {
                EventAndItemRepository.upsertItem(conn, buildLedgerOnlyItem(batch.id, ledger))
            }
        }

        recalculateExistingBatch(
            conn,
            batch.copy(expectedEventCount = expectedCount, receivedEventCount = receivedCount),
            merchant,
        )
    }

    private fun buildAcquirerItem(
        batchId: UUID,
        event: AcquirerEventRow,
        ledger: LedgerPostingRow?,
    ): ItemRecord {
        val now = Instant.now()
        val outcome = classify(event, ledger)
        return ItemRecord(
            id = UUID.randomUUID(),
            batchId = batchId,
            paymentRef = event.paymentRef,
            eventType = event.eventType,
            currency = event.currency,
            matchStatus = outcome.status,
            acquirerAmount = event.amount,
            ledgerAmount = ledger?.amount,
            ledgerType = ledger?.postingType,
            ledgerStatus = ledger?.status,
            effectiveAmount = if (outcome.status == MatchStatus.MATCHED) event.amount else null,
            effectiveType = if (outcome.status == MatchStatus.MATCHED) event.eventType else null,
            mismatchDetailsJson = JsonSupport.mapper.writeValueAsString(outcome.details),
            includedInTotals = outcome.status == MatchStatus.MATCHED,
            resolutionAction = null,
            resolvedBy = null,
            resolvedAt = null,
            createdAt = now,
            updatedAt = now,
        )
    }

    private fun buildLedgerOnlyItem(
        batchId: UUID,
        ledger: LedgerPostingRow,
    ): ItemRecord {
        val now = Instant.now()
        return ItemRecord(
            id = UUID.randomUUID(),
            batchId = batchId,
            paymentRef = ledger.paymentRef,
            eventType = ledger.postingType,
            currency = ledger.currency,
            matchStatus = MatchStatus.LEDGER_ONLY,
            acquirerAmount = null,
            ledgerAmount = ledger.amount,
            ledgerType = ledger.postingType,
            ledgerStatus = ledger.status,
            effectiveAmount = null,
            effectiveType = null,
            mismatchDetailsJson = JsonSupport.mapper.writeValueAsString(mapOf("reason" to "MISSING_IN_ACQUIRER")),
            includedInTotals = false,
            resolutionAction = null,
            resolvedBy = null,
            resolvedAt = null,
            createdAt = now,
            updatedAt = now,
        )
    }

    private fun classify(
        event: AcquirerEventRow,
        ledger: LedgerPostingRow?,
    ): MatchOutcome =
        when {
            ledger == null -> MatchOutcome(MatchStatus.ACQUIRER_ONLY, mapOf("reason" to "MISSING_IN_LEDGER"))
            ledger.postingType != event.eventType || ledger.status == LedgerStatus.REVERSED ->
                MatchOutcome(
                    MatchStatus.TYPE_MISMATCH,
                    mapOf(
                        "acquirerType" to event.eventType.name,
                        "ledgerType" to ledger.postingType.name,
                        "ledgerStatus" to ledger.status.name,
                    ),
                )
            event.amount.compareTo(ledger.amount) != 0 ->
                MatchOutcome(
                    MatchStatus.AMOUNT_MISMATCH,
                    mapOf(
                        "acquirerAmount" to event.amount.stripTrailingZeros().toPlainString(),
                        "ledgerAmount" to ledger.amount.stripTrailingZeros().toPlainString(),
                        "delta" to
                            event.amount
                                .subtract(ledger.amount)
                                .stripTrailingZeros()
                                .toPlainString(),
                    ),
                )
            else -> MatchOutcome(MatchStatus.MATCHED, emptyMap())
        }

    private fun resolveNextStatus(
        batch: BatchRecord,
        hasUnresolved: Boolean,
        newNetPayout: BigDecimal,
    ): BatchStatus =
        when {
            hasUnresolved -> BatchStatus.NEEDS_REVIEW
            batch.status == BatchStatus.APPROVED && batch.netPayout.compareTo(newNetPayout) == 0 ->
                BatchStatus.APPROVED
            else -> BatchStatus.READY_FOR_APPROVAL
        }

    private data class MatchOutcome(
        val status: MatchStatus,
        val details: Map<String, String>,
    )

    companion object {
        private const val KAFKA_ACTOR = "system:reconciler"
        private const val STATUS_SEALED = "SEALED"
        private val UNRESOLVED_STATUSES =
            setOf(
                MatchStatus.AMOUNT_MISMATCH,
                MatchStatus.TYPE_MISMATCH,
                MatchStatus.ACQUIRER_ONLY,
                MatchStatus.LEDGER_ONLY,
            )
    }
}
