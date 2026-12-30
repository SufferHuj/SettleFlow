package io.github.sufferhuj.settleflow.oracle

import java.math.BigDecimal

/**
 * Sub-oracle 3: payout routing decision and dual-control (4-eyes) approval check.
 */
object PayoutAndControlOracle {
    fun evaluate(
        policy: MerchantPolicy,
        totals: TotalsExpectation,
        lastAdjustedBy: String? = null,
        requestedApprover: String? = null,
        requestedApproverRole: OracleActorRole? = null,
    ): ControlExpectation {
        val decision =
            when {
                totals.netPayout >= policy.payoutThreshold -> OraclePayoutDecision.PAYOUT_SCHEDULED
                totals.netPayout >= BigDecimal.ZERO -> OraclePayoutDecision.CARRIED_FORWARD
                else -> OraclePayoutDecision.DEBIT_REQUIRED
            }
        val requiresDualControl = totals.netPayout.abs() > policy.highValueThreshold
        val sameActor =
            lastAdjustedBy != null && requestedApprover != null && lastAdjustedBy == requestedApprover
        val roleAllowed =
            requestedApproverRole == null || requestedApproverRole == OracleActorRole.FINANCE_APPROVER
        return ControlExpectation(
            payoutDecision = decision,
            requiresDualControl = requiresDualControl,
            canSelfApprove = !requiresDualControl,
            approvalAllowed = roleAllowed && !(requiresDualControl && sameActor),
        )
    }
}
