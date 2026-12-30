package io.github.sufferhuj.settleflow.oracle

/**
 * Sub-oracle 4: applies OPEN case exclusions and manual ADJUST / WRITE_OFF resolutions.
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
    ): List<MatchedItemExpectation> =
        items.map { item ->
            val resolution = resolutions[item.paymentRef]
            if (resolution == null) {
                item
            } else {
                when (resolution.action) {
                    OracleResolutionAction.ADJUST -> {
                        val adjusted =
                            requireNotNull(resolution.adjustedAmount) {
                                "ADJUST resolution for ${item.paymentRef} requires adjustedAmount"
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

    fun hasUnresolved(items: List<MatchedItemExpectation>): Boolean =
        items.any { item -> item.matchStatus in UNRESOLVED || item.hasOpenCase }
}
