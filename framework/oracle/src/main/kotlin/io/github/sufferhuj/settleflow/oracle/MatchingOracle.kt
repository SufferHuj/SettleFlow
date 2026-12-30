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
        val acquirerDeduped = acquirerEvents.distinctBy { it.paymentRef to it.eventType }
        val seenRefs = acquirerDeduped.mapTo(mutableSetOf(), AcquirerLeg::paymentRef)
        val ledgerOnlyLegs = ledgerByRef.values.filter { posting -> posting.paymentRef !in seenRefs }

        val refCounts =
            buildMap<String, Int> {
                acquirerDeduped.forEach { put(it.paymentRef, (get(it.paymentRef) ?: 0) + 1) }
                ledgerOnlyLegs.forEach { put(it.paymentRef, (get(it.paymentRef) ?: 0) + 1) }
            }

        val acquirerMatched =
            acquirerDeduped.map { acq ->
                val ledger = ledgerByRef[acq.paymentRef]
                val hasOpenCase = hasOpenCaseForItem(acq.paymentRef, acq.eventType, openCaseRefs, refCounts)
                classifyAcquirerLeg(acq, ledger, hasOpenCase)
            }

        val ledgerOnly =
            ledgerOnlyLegs.map { posting ->
                val hasOpenCase = hasOpenCaseForItem(posting.paymentRef, posting.postingType, openCaseRefs, refCounts)
                MatchedItemExpectation(
                    paymentRef = posting.paymentRef,
                    eventType = posting.postingType,
                    matchStatus = OracleMatchStatus.LEDGER_ONLY,
                    effectiveAmount = null,
                    delta = null,
                    includedInTotals = false,
                    hasOpenCase = hasOpenCase,
                )
            }

        return (acquirerMatched + ledgerOnly).sortedWith(
            compareBy(MatchedItemExpectation::paymentRef, MatchedItemExpectation::eventType),
        )
    }

    private fun hasOpenCaseForItem(
        paymentRef: String,
        eventType: OracleEventType,
        openCaseRefs: Set<String>,
        refCounts: Map<String, Int>,
    ): Boolean {
        val compositeKey = itemKey(paymentRef, eventType)
        val hasPlain = paymentRef in openCaseRefs
        require(!(hasPlain && (refCounts[paymentRef] ?: 0) > 1)) {
            "Ambiguous openCaseRef '$paymentRef': multiple event types exist; use '$compositeKey'"
        }
        return compositeKey in openCaseRefs || hasPlain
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
                    delta = acq.amount.subtract(ledger.amount).stripTrailingZeros(),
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
