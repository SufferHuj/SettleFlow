package io.github.sufferhuj.settleflow.oracle

import java.math.BigDecimal

enum class OracleCurrency(
    val scale: Int,
) {
    USD(scale = 2),
    EUR(scale = 2),
    JPY(scale = 0),
}

enum class OracleEventType {
    CAPTURE,
    REFUND,
    CHARGEBACK,
}

enum class OracleLedgerStatus {
    POSTED,
    REVERSED,
}

enum class OracleMatchStatus {
    MATCHED,
    AMOUNT_MISMATCH,
    TYPE_MISMATCH,
    ACQUIRER_ONLY,
    LEDGER_ONLY,
    ADJUSTED,
    WRITTEN_OFF,
}

enum class OracleBatchStatus {
    INGESTING,
    GATE_FAILED,
    NEEDS_REVIEW,
    READY_FOR_APPROVAL,
    APPROVED,
    SETTLED,
}

enum class OracleActorRole {
    FINANCE_ANALYST,
    FINANCE_APPROVER,
}

enum class OraclePayoutDecision {
    PAYOUT_SCHEDULED,
    CARRIED_FORWARD,
    DEBIT_REQUIRED,
}

enum class OracleResolutionAction {
    ADJUST,
    WRITE_OFF,
}

data class MerchantPolicy(
    val currency: OracleCurrency,
    val interchangeBps: Int,
    val fixedFeeMinor: Long,
    val rollingReserveBps: Int,
    val payoutThreshold: BigDecimal,
    val highValueThreshold: BigDecimal,
)

data class AcquirerLeg(
    val paymentRef: String,
    val eventType: OracleEventType,
    val amount: BigDecimal,
)

data class LedgerLeg(
    val paymentRef: String,
    val postingType: OracleEventType,
    val amount: BigDecimal,
    val status: OracleLedgerStatus = OracleLedgerStatus.POSTED,
)

data class ItemResolution(
    val action: OracleResolutionAction,
    val adjustedAmount: BigDecimal? = null,
)

data class MatchedItemExpectation(
    val paymentRef: String,
    val eventType: OracleEventType,
    val matchStatus: OracleMatchStatus,
    val effectiveAmount: BigDecimal?,
    val delta: BigDecimal?,
    val includedInTotals: Boolean,
    val hasOpenCase: Boolean,
)

data class TotalsExpectation(
    val grossCaptured: BigDecimal,
    val totalRefunds: BigDecimal,
    val totalChargebacks: BigDecimal,
    val processingFees: BigDecimal,
    val rollingReserve: BigDecimal,
    val netPayout: BigDecimal,
)

data class ControlExpectation(
    val payoutDecision: OraclePayoutDecision,
    val requiresDualControl: Boolean,
    val canSelfApprove: Boolean,
    val approvalAllowed: Boolean,
)

data class OracleScenarioInput(
    val policy: MerchantPolicy,
    val acquirerEvents: List<AcquirerLeg>,
    val ledgerPostings: List<LedgerLeg>,
    val openCaseRefs: Set<String> = emptySet(),
    val resolutions: Map<String, ItemResolution> = emptyMap(),
    val lastAdjustedBy: String? = null,
    val requestedApprover: String? = null,
    val requestedApproverRole: OracleActorRole? = null,
    val previousBatchStatus: OracleBatchStatus? = null,
    val previousNetPayout: BigDecimal? = null,
)

data class OracleBatchExpectation(
    val items: List<MatchedItemExpectation>,
    val totals: TotalsExpectation,
    val control: ControlExpectation,
    val hasUnresolvedItems: Boolean,
    val expectedBatchStatus: OracleBatchStatus,
)

internal fun itemKey(
    paymentRef: String,
    eventType: OracleEventType,
): String = "$paymentRef:${eventType.name}"
