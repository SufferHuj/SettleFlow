package io.github.sufferhuj.settleflow.oracle

/**
 * Composite facade uniting all four SettleFlow domain sub-oracles.
 * Pure Kotlin BigDecimal calculation: zero LLM calls, zero I/O, deterministic across JVM runs.
 */
object SettleFlowOracle {
    fun evaluate(input: OracleScenarioInput): OracleBatchExpectation {
        require(input.previousBatchStatus != OracleBatchStatus.SETTLED) {
            "SETTLED batches are immutable and cannot be recalculated"
        }
        val matched = MatchingOracle.reconcile(input.acquirerEvents, input.ledgerPostings, input.openCaseRefs)
        val afterResolutions = DiscrepancyRecalculationOracle.applyResolutions(matched, input.resolutions)
        val totals = FeeAndReserveOracle.calculate(input.policy, afterResolutions)
        val control =
            PayoutAndControlOracle.evaluate(
                policy = input.policy,
                totals = totals,
                lastAdjustedBy = input.lastAdjustedBy,
                requestedApprover = input.requestedApprover,
                requestedApproverRole = input.requestedApproverRole,
            )
        val hasUnresolved = DiscrepancyRecalculationOracle.hasUnresolved(afterResolutions)
        val status =
            DiscrepancyRecalculationOracle.resolveNextBatchStatus(
                hasUnresolved = hasUnresolved,
                newNetPayout = totals.netPayout,
                previousBatchStatus = input.previousBatchStatus,
                previousNetPayout = input.previousNetPayout,
            )
        return OracleBatchExpectation(
            items = afterResolutions,
            totals = totals,
            control = control,
            hasUnresolvedItems = hasUnresolved,
            expectedBatchStatus = status,
        )
    }
}
