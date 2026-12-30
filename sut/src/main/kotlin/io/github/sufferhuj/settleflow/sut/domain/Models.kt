package io.github.sufferhuj.settleflow.sut.domain

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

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

class ApiException(
    val httpStatus: Int,
    val code: String,
    override val message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

fun apiRequire(
    condition: Boolean,
    httpStatus: Int,
    code: String,
    message: String,
) {
    if (!condition) {
        throw ApiException(httpStatus, code, message)
    }
}

data class HealthResponse(
    val status: String,
    val database: String,
    val kafkaConfigured: Boolean,
)

data class ErrorResponse(
    val code: String,
    val message: String,
)

data class CreateMerchantRequest(
    val code: String,
    val name: String,
    val currency: Currency,
    val interchangeBps: Int,
    val fixedFeeMinor: Long,
    val rollingReserveBps: Int,
    val payoutThreshold: String,
    val highValueThreshold: String,
)

data class MerchantRecord(
    val id: UUID,
    val code: String,
    val name: String,
    val currency: Currency,
    val interchangeBps: Int,
    val fixedFeeMinor: Long,
    val rollingReserveBps: Int,
    val payoutThreshold: BigDecimal,
    val highValueThreshold: BigDecimal,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class MerchantResponse(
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

data class PageResponse<T>(
    val items: List<T>,
    val page: Int,
    val pageSize: Int,
    val totalElements: Int,
    val totalPages: Int,
)

data class BatchRecord(
    val id: UUID,
    val batchKey: String,
    val merchantId: UUID,
    val settlementDate: LocalDate,
    val currency: Currency,
    val status: BatchStatus,
    val expectedEventCount: Int?,
    val receivedEventCount: Int,
    val grossCaptured: BigDecimal,
    val totalRefunds: BigDecimal,
    val totalChargebacks: BigDecimal,
    val processingFees: BigDecimal,
    val rollingReserve: BigDecimal,
    val netPayout: BigDecimal,
    val payoutDecision: PayoutDecision?,
    val lastAdjustedBy: String?,
    val approvedBy: String?,
    val approvedAt: Instant?,
    val settledAt: Instant?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class BatchResponse(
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

data class ItemRecord(
    val id: UUID,
    val batchId: UUID,
    val paymentRef: String,
    val eventType: EventType,
    val currency: Currency,
    val matchStatus: MatchStatus,
    val acquirerAmount: BigDecimal?,
    val ledgerAmount: BigDecimal?,
    val ledgerType: EventType?,
    val ledgerStatus: LedgerStatus?,
    val effectiveAmount: BigDecimal?,
    val effectiveType: EventType?,
    val mismatchDetailsJson: String,
    val includedInTotals: Boolean,
    val resolutionAction: ResolutionAction?,
    val resolvedBy: String?,
    val resolvedAt: Instant?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class ItemResponse(
    val id: String,
    val batchId: String,
    val paymentRef: String,
    val eventType: EventType,
    val currency: Currency,
    val matchStatus: MatchStatus,
    val acquirerAmount: String?,
    val ledgerAmount: String?,
    val ledgerType: String?,
    val ledgerStatus: String?,
    val effectiveAmount: String?,
    val effectiveType: String?,
    val mismatchDetails: Map<String, Any?>,
    val includedInTotals: Boolean,
    val resolutionAction: String?,
    val resolvedBy: String?,
    val resolvedAt: String?,
    val createdAt: String,
    val updatedAt: String,
)

data class CreateCaseRequest(
    val reasonCode: String,
    val notes: String = "",
)

data class CaseRecord(
    val id: UUID,
    val batchId: UUID,
    val itemId: UUID,
    val reasonCode: String,
    val status: CaseStatus,
    val externalCaseId: String,
    val externalCaseUrl: String,
    val notes: String,
    val openedBy: String,
    val closedBy: String?,
    val createdAt: Instant,
    val closedAt: Instant?,
)

data class CaseResponse(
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

data class ResolveItemRequest(
    val action: ResolutionAction,
    val adjustedAmount: String? = null,
    val notes: String = "",
)

data class ExportJobRecord(
    val id: UUID,
    val batchId: UUID,
    val status: ExportStatus,
    val fileName: String,
    val contentType: String,
    val payload: ByteArray?,
    val errorMessage: String?,
    val createdAt: Instant,
    val completedAt: Instant?,
)

data class ExportJobResponse(
    val id: String,
    val batchId: String,
    val status: ExportStatus,
    val fileName: String,
    val contentType: String,
    val errorMessage: String?,
    val createdAt: String,
    val completedAt: String?,
)

data class AcquirerClearingEvent(
    val batchKey: String,
    val merchantId: String,
    val paymentRef: String,
    val eventType: EventType,
    val amount: BigDecimal,
    val currency: Currency,
    val occurredAt: Instant,
)

data class AcquirerBatchClosedEvent(
    val batchKey: String,
    val merchantId: String,
    val settlementDate: LocalDate,
    val expectedEventCount: Int,
    val status: String,
)

data class LedgerPostingEvent(
    val merchantId: String,
    val paymentRef: String,
    val postingType: EventType,
    val amount: BigDecimal,
    val currency: Currency,
    val status: LedgerStatus,
    val updatedAt: Instant,
)

data class AcquirerEventRow(
    val batchKey: String,
    val merchantId: UUID,
    val paymentRef: String,
    val eventType: EventType,
    val amount: BigDecimal,
    val currency: Currency,
    val occurredAt: Instant,
)

data class LedgerPostingRow(
    val merchantId: UUID,
    val paymentRef: String,
    val postingType: EventType,
    val amount: BigDecimal,
    val currency: Currency,
    val status: LedgerStatus,
    val sourceUpdatedAt: Instant,
)
