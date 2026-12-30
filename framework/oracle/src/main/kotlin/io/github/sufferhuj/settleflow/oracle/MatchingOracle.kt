package io.github.sufferhuj.settleflow.oracle

/**
 * Sub-oracle 1: deterministic matching between acquirer clearing legs and core ledger postings.
 */
object MatchingOracle {
    fun reconcile(
        acquirerEvents: List<AcquirerLeg>,
        ledgerPostings: List<LedgerLeg>,
        openCaseRefs: Set<String> = emptySet(),
    ): List<MatchedItemExpectation> {
        val ledgerByRef = ledgerPostings.associateBy(LedgerLeg::paymentRef)
        val seenRefs = mutableSetOf<String>()

        val acquirerMatched =
            acquirerEvents
                .distinctBy { it.paymentRef to it.eventType }
                .map { acq ->
                    seenRefs.add(acq.paymentRef)
                    val ledger = ledgerByRef[acq.paymentRef]
                    val hasOpenCase = acq.paymentRef in openCaseRefs
                    classifyAcquirerLeg(acq, ledger, hasOpenCase)
                }

        val ledgerOnly =
            ledgerPostings
                .filter { posting -> posting.paymentRef !in seenRefs }
                .map { posting ->
                    MatchedItemExpectation(
                        paymentRef = posting.paymentRef,
                        eventType = posting.postingType,
                        matchStatus = OracleMatchStatus.LEDGER_ONLY,
                        effectiveAmount = null,
                        delta = null,
                        includedInTotals = false,
                        hasOpenCase = posting.paymentRef in openCaseRefs,
                    )
                }

        return (acquirerMatched + ledgerOnly).sortedBy(MatchedItemExpectation::paymentRef)
    }

    private fun classifyAcquirerLeg(
        acq: AcquirerLeg,
        ledger: LedgerLeg?,
        hasOpenCase: Boolean,
    ): MatchedItemExpectation =
        when {
            ledger == null ->
                MatchedItemExpectation(
                    paymentRef = acq.paymentRef,
                    eventType = acq.eventType,
                    matchStatus = OracleMatchStatus.ACQUIRER_ONLY,
                    effectiveAmount = null,
                    delta = null,
                    includedInTotals = false,
                    hasOpenCase = hasOpenCase,
                )
            ledger.postingType != acq.eventType || ledger.status == OracleLedgerStatus.REVERSED ->
                MatchedItemExpectation(
                    paymentRef = acq.paymentRef,
                    eventType = acq.eventType,
                    matchStatus = OracleMatchStatus.TYPE_MISMATCH,
                    effectiveAmount = null,
                    delta = null,
                    includedInTotals = false,
                    hasOpenCase = hasOpenCase,
                )
            acq.amount.compareTo(ledger.amount) != 0 ->
                MatchedItemExpectation(
                    paymentRef = acq.paymentRef,
                    eventType = acq.eventType,
                    matchStatus = OracleMatchStatus.AMOUNT_MISMATCH,
                    effectiveAmount = null,
                    delta = acq.amount.subtract(ledger.amount),
                    includedInTotals = false,
                    hasOpenCase = hasOpenCase,
                )
            else ->
                MatchedItemExpectation(
                    paymentRef = acq.paymentRef,
                    eventType = acq.eventType,
                    matchStatus = OracleMatchStatus.MATCHED,
                    effectiveAmount = acq.amount,
                    delta = null,
                    includedInTotals = !hasOpenCase,
                    hasOpenCase = hasOpenCase,
                )
        }
}
