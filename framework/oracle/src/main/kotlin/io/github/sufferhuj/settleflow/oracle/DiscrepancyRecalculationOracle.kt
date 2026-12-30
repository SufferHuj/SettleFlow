package io.github.sufferhuj.settleflow.oracle

import java.math.BigDecimal

/**
 * Sub-oracle 4: applies OPEN case exclusions, manual ADJUST / WRITE_OFF resolutions,
 * and batch status transitions including APPROVED rollback on netPayout change.
 */
object DiscrepancyRecalculationOracle {
    private val UNRESOLVED =
        setOf(
            OracleMatchStatus.AMOUNT_MISMATCH,
            OracleMatchStatus.TYPE_MISMATCH,
            OracleMatchStatus.ACQUIRER_ONLY,
            OracleMatchStatus.LEDGER_ONLY,
        )

    fun applyResolutions(
        items: List<MatchedItemExpectation>,
        resolutions: Map<String, ItemResolution>,
    ): List<MatchedItemExpectation> {
        val refCounts = items.groupingBy(MatchedItemExpectation::paymentRef).eachCount()
        val consumedKeys = mutableSetOf<String>()
        val updated =
            items.map { item ->
                val resolution = findResolution(item, resolutions, refCounts, consumedKeys)
                if (resolution == null) item else applyResolution(item, resolution)
            }
        val unknownKeys = resolutions.keys - consumedKeys
        require(unknownKeys.isEmpty()) {
            "Unknown resolution keys: ${unknownKeys.sorted().joinToString(", ")}"
        }
        return updated
    }

    fun hasUnresolved(items: List<MatchedItemExpectation>): Boolean =
        items.any { item -> item.matchStatus in UNRESOLVED || item.hasOpenCase }

    fun resolveNextBatchStatus(
        hasUnresolved: Boolean,
        newNetPayout: BigDecimal,
        previousBatchStatus: OracleBatchStatus? = null,
        previousNetPayout: BigDecimal? = null,
    ): OracleBatchStatus =
        when {
            hasUnresolved -> OracleBatchStatus.NEEDS_REVIEW
            previousBatchStatus == OracleBatchStatus.APPROVED &&
                previousNetPayout != null &&
                previousNetPayout.compareTo(newNetPayout) == 0 ->
                OracleBatchStatus.APPROVED
            else -> OracleBatchStatus.READY_FOR_APPROVAL
        }

    private fun findResolution(
        item: MatchedItemExpectation,
        resolutions: Map<String, ItemResolution>,
        refCounts: Map<String, Int>,
        consumedKeys: MutableSet<String>,
    ): ItemResolution? {
        val compositeKey = itemKey(item.paymentRef, item.eventType)
        val hasComposite = compositeKey in resolutions
        val hasPlain = item.paymentRef in resolutions
        require(!(hasPlain && (refCounts[item.paymentRef] ?: 0) > 1)) {
            "Ambiguous resolution key '${item.paymentRef}': multiple event types exist; use '$compositeKey'"
        }
        require(!(hasComposite && hasPlain)) {
            "Duplicate resolution keys for ${item.paymentRef}: specify either '$compositeKey' or '${item.paymentRef}'"
        }
        return when {
            hasComposite -> {
                consumedKeys.add(compositeKey)
                resolutions[compositeKey]
            }
            hasPlain -> {
                consumedKeys.add(item.paymentRef)
                resolutions[item.paymentRef]
            }
            else -> null
        }
    }

    private fun applyResolution(
        item: MatchedItemExpectation,
        resolution: ItemResolution,
    ): MatchedItemExpectation {
        val key = itemKey(item.paymentRef, item.eventType)
        require(item.matchStatus != OracleMatchStatus.MATCHED) {
            "Cannot resolve already MATCHED item $key"
        }
        return when (resolution.action) {
            OracleResolutionAction.ADJUST -> {
                val adjusted =
                    requireNotNull(resolution.adjustedAmount) {
                        "ADJUST resolution for $key requires adjustedAmount"
                    }
                require(adjusted > BigDecimal.ZERO) {
                    "ADJUST resolution for $key requires positive adjustedAmount"
                }
                item.copy(
                    matchStatus = OracleMatchStatus.ADJUSTED,
                    effectiveAmount = adjusted,
                    includedInTotals = true,
                    hasOpenCase = false,
                )
            }
            OracleResolutionAction.WRITE_OFF ->
                item.copy(
                    matchStatus = OracleMatchStatus.WRITTEN_OFF,
                    effectiveAmount = null,
                    includedInTotals = false,
                    hasOpenCase = false,
                )
        }
    }
}
