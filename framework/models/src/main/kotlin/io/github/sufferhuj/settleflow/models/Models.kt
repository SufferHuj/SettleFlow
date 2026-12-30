package io.github.sufferhuj.settleflow.models

import com.fasterxml.jackson.databind.JsonNode
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

enum class Currency(
    val scale: Int,
) {
    USD(scale = 2),
    EUR(scale = 2),
    JPY(scale = 0),
}

enum class EventType {
    CAPTURE,
    REFUND,
    CHARGEBACK,
}

enum class LedgerStatus {
    POSTED,
    REVERSED,
}

enum class BatchStatus {
    INGESTING,
    GATE_FAILED,
    NEEDS_REVIEW,
    READY_FOR_APPROVAL,
    APPROVED,
    SETTLED,
}

enum class PayoutDecision {
    PAYOUT_SCHEDULED,
    CARRIED_FORWARD,
    DEBIT_REQUIRED,
}

enum class MatchStatus {
    MATCHED,
    AMOUNT_MISMATCH,
    TYPE_MISMATCH,
    ACQUIRER_ONLY,
    LEDGER_ONLY,
    ADJUSTED,
    WRITTEN_OFF,
}

enum class ResolutionAction {
    ADJUST,
    WRITE_OFF,
}

enum class CaseStatus {
    OPEN,
    CLOSED,
}

enum class ExportStatus {
    PENDING,
    READY,
    FAILED,
}

enum class ActorRole {
    FINANCE_ANALYST,
    FINANCE_APPROVER,
}

data class HealthDto(
    val status: String,
    val database: String,
    val kafkaConfigured: Boolean,
)

data class ErrorDto(
    val code: String,
    val message: String,
)

data class CreateMerchantDto(
    val code: String,
    val name: String,
    val currency: Currency,
    val interchangeBps: Int,
    val fixedFeeMinor: Long,
    val rollingReserveBps: Int,
    val payoutThreshold: String,
    val highValueThreshold: String,
)

data class MerchantDto(
    val id: String,
    val code: String,
    val name: String,
    val currency: Currency,
    val interchangeBps: Int,
    val fixedFeeMinor: Long,
    val rollingReserveBps: Int,
    val payoutThreshold: String,
    val highValueThreshold: String,
    val createdAt: String,
    val updatedAt: String,
)

data class PageDto<T>(
    val items: List<T>,
    val page: Int,
    val pageSize: Int,
    val totalElements: Int,
    val totalPages: Int,
)

data class BatchDto(
    val id: String,
    val batchKey: String,
    val merchantId: String,
    val settlementDate: String,
    val currency: Currency,
    val status: BatchStatus,
    val expectedEventCount: Int?,
    val receivedEventCount: Int,
    val grossCaptured: String,
    val totalRefunds: String,
    val totalChargebacks: String,
    val processingFees: String,
    val rollingReserve: String,
    val netPayout: String,
    val payoutDecision: PayoutDecision?,
    val lastAdjustedBy: String?,
    val approvedBy: String?,
    val approvedAt: String?,
    val settledAt: String?,
    val createdAt: String,
    val updatedAt: String,
)

data class ItemDto(
    val id: String,
    val batchId: String,
    val paymentRef: String,
    val eventType: EventType,
    val currency: Currency,
    val matchStatus: MatchStatus,
    val acquirerAmount: String?,
    val ledgerAmount: String?,
    val ledgerType: EventType?,
    val ledgerStatus: LedgerStatus?,
    val effectiveAmount: String?,
    val effectiveType: EventType?,
    val mismatchDetails: JsonNode,
    val includedInTotals: Boolean,
    val resolutionAction: ResolutionAction?,
    val resolvedBy: String?,
    val resolvedAt: String?,
    val createdAt: String,
    val updatedAt: String,
)

data class CreateCaseDto(
    val reasonCode: String,
    val notes: String = "",
)

data class CaseDto(
    val id: String,
    val batchId: String,
    val itemId: String,
    val reasonCode: String,
    val status: CaseStatus,
    val externalCaseId: String,
    val externalCaseUrl: String,
    val notes: String,
    val openedBy: String,
    val closedBy: String?,
    val createdAt: String,
    val closedAt: String?,
)

data class ResolveItemDto(
    val action: ResolutionAction,
    val adjustedAmount: String? = null,
    val notes: String = "",
)

data class ExportJobDto(
    val id: String,
    val batchId: String,
    val status: ExportStatus,
    val fileName: String,
    val contentType: String,
    val errorMessage: String?,
    val createdAt: String,
    val completedAt: String?,
)

data class AcquirerClearingMessage(
    val batchKey: String,
    val merchantId: String,
    val paymentRef: String,
    val eventType: EventType,
    val amount: BigDecimal,
    val currency: Currency,
    val occurredAt: Instant,
)

data class AcquirerBatchClosedMessage(
    val batchKey: String,
    val merchantId: String,
    val settlementDate: LocalDate,
    val expectedEventCount: Int,
    val status: String,
) {
    companion object {
        const val STATUS_SEALED = "SEALED"
        const val STATUS_ABORTED = "ABORTED"
    }
}

data class LedgerPostingMessage(
    val merchantId: String,
    val paymentRef: String,
    val postingType: EventType,
    val amount: BigDecimal,
    val currency: Currency,
    val status: LedgerStatus,
    val updatedAt: Instant,
)

object KafkaTopics {
    const val ACQUIRER_CLEARING = "settleflow.acquirer.clearing.v1"
    const val ACQUIRER_BATCH_CLOSED = "settleflow.acquirer.batch-closed.v1"
    const val LEDGER_POSTINGS = "settleflow.ledger.postings.v1"
}
