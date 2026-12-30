package io.github.sufferhuj.settleflow.oracle

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal

class SettleFlowOracleTest {
    private val usdPolicy =
        MerchantPolicy(
            currency = OracleCurrency.USD,
            interchangeBps = 250,
            fixedFeeMinor = 30,
            rollingReserveBps = 500,
            payoutThreshold = BigDecimal("100.00"),
            highValueThreshold = BigDecimal("500.00"),
        )

    private val eurPolicy =
        MerchantPolicy(
            currency = OracleCurrency.EUR,
            interchangeBps = 180,
            fixedFeeMinor = 20,
            rollingReserveBps = 200,
            payoutThreshold = BigDecimal("50.00"),
            highValueThreshold = BigDecimal("500.00"),
        )

    private val jpyPolicy =
        MerchantPolicy(
            currency = OracleCurrency.JPY,
            interchangeBps = 300,
            fixedFeeMinor = 50,
            rollingReserveBps = 0,
            payoutThreshold = BigDecimal("5000"),
            highValueThreshold = BigDecimal("100000"),
        )

    @Test
    fun `matches all five discrepancy classes and normalizes delta`() {
        val result =
            MatchingOracle.reconcile(
                acquirerEvents =
                    listOf(
                        AcquirerLeg("P-MATCH", OracleEventType.CAPTURE, BigDecimal("100.0")),
                        AcquirerLeg("P-AMT", OracleEventType.CAPTURE, BigDecimal("100.10")),
                        AcquirerLeg("P-NEG", OracleEventType.CAPTURE, BigDecimal("99.50")),
                        AcquirerLeg("P-TYPE-REV", OracleEventType.CAPTURE, BigDecimal("50.00")),
                        AcquirerLeg("P-TYPE-DIFF", OracleEventType.CAPTURE, BigDecimal("75.00")),
                        AcquirerLeg("P-ACQ", OracleEventType.CAPTURE, BigDecimal("25.00")),
                    ),
                ledgerPostings =
                    listOf(
                        LedgerLeg("P-MATCH", OracleEventType.CAPTURE, BigDecimal("100.00")),
                        LedgerLeg("P-AMT", OracleEventType.CAPTURE, BigDecimal("100.00")),
                        LedgerLeg("P-NEG", OracleEventType.CAPTURE, BigDecimal("100.00")),
                        LedgerLeg(
                            "P-TYPE-REV",
                            OracleEventType.CAPTURE,
                            BigDecimal("49.00"),
                            OracleLedgerStatus.REVERSED,
                        ),
                        LedgerLeg(
                            "P-TYPE-DIFF",
                            OracleEventType.REFUND,
                            BigDecimal("70.00"),
                            OracleLedgerStatus.POSTED,
                        ),
                        LedgerLeg("P-LDG", OracleEventType.REFUND, BigDecimal("10.00")),
                    ),
            )
        val byRef = result.associateBy(MatchedItemExpectation::paymentRef)
        assertSoftly {
            byRef["P-MATCH"]?.matchStatus shouldBe OracleMatchStatus.MATCHED
            byRef["P-MATCH"]?.includedInTotals shouldBe true
            byRef["P-AMT"]?.matchStatus shouldBe OracleMatchStatus.AMOUNT_MISMATCH
            byRef["P-AMT"]?.delta?.toPlainString() shouldBe "0.1"
            byRef["P-NEG"]?.matchStatus shouldBe OracleMatchStatus.AMOUNT_MISMATCH
            byRef["P-NEG"]?.delta?.toPlainString() shouldBe "-0.5"
            byRef["P-TYPE-REV"]?.matchStatus shouldBe OracleMatchStatus.TYPE_MISMATCH
            byRef["P-TYPE-REV"]?.delta.shouldBeNull()
            byRef["P-TYPE-DIFF"]?.matchStatus shouldBe OracleMatchStatus.TYPE_MISMATCH
            byRef["P-TYPE-DIFF"]?.delta.shouldBeNull()
            byRef["P-ACQ"]?.matchStatus shouldBe OracleMatchStatus.ACQUIRER_ONLY
            byRef["P-LDG"]?.matchStatus shouldBe OracleMatchStatus.LEDGER_ONLY
        }
    }

    @Test
    fun `deduplicates acquirer events keeping first and ledger postings emitting one LEDGER_ONLY`() {
        val result =
            MatchingOracle.reconcile(
                acquirerEvents =
                    listOf(
                        AcquirerLeg("P-DUP-ACQ", OracleEventType.CAPTURE, BigDecimal("100.00")),
                        AcquirerLeg("P-DUP-ACQ", OracleEventType.CAPTURE, BigDecimal("999.00")),
                    ),
                ledgerPostings =
                    listOf(
                        LedgerLeg("P-DUP-ACQ", OracleEventType.CAPTURE, BigDecimal("100.00")),
                        LedgerLeg("P-DUP-LDG", OracleEventType.REFUND, BigDecimal("10.00")),
                        LedgerLeg("P-DUP-LDG", OracleEventType.REFUND, BigDecimal("20.00")),
                    ),
            )
        assertSoftly {
            result.size shouldBe 2
            result[0].paymentRef shouldBe "P-DUP-ACQ"
            result[0].matchStatus shouldBe OracleMatchStatus.MATCHED
            result[0].effectiveAmount shouldBe BigDecimal("100.00")
            result[1].paymentRef shouldBe "P-DUP-LDG"
            result[1].matchStatus shouldBe OracleMatchStatus.LEDGER_ONLY
        }
    }

    @Test
    fun `sorts composite keys by paymentRef and eventType and isolates openCaseRefs and resolutions`() {
        val input =
            OracleScenarioInput(
                policy = usdPolicy,
                acquirerEvents =
                    listOf(
                        AcquirerLeg("P-1", OracleEventType.REFUND, BigDecimal("20.00")),
                        AcquirerLeg("P-1", OracleEventType.CAPTURE, BigDecimal("100.00")),
                    ),
                ledgerPostings =
                    listOf(
                        LedgerLeg("P-1", OracleEventType.CAPTURE, BigDecimal("100.00")),
                    ),
                openCaseRefs = setOf("P-1:REFUND"),
                resolutions = mapOf("P-1:REFUND" to ItemResolution(OracleResolutionAction.WRITE_OFF)),
            )
        val result = SettleFlowOracle.evaluate(input)
        assertSoftly {
            result.items.map { it.paymentRef to it.eventType } shouldBe
                listOf("P-1" to OracleEventType.CAPTURE, "P-1" to OracleEventType.REFUND)
            result.items[0].matchStatus shouldBe OracleMatchStatus.MATCHED
            result.items[0].includedInTotals shouldBe true
            result.items[1].matchStatus shouldBe OracleMatchStatus.WRITTEN_OFF
            result.items[1].includedInTotals shouldBe false
            result.items[1].hasOpenCase shouldBe false
            result.expectedBatchStatus shouldBe OracleBatchStatus.READY_FOR_APPROVAL
            result.totals.grossCaptured shouldBe BigDecimal("100.00")
        }
    }

    @Test
    fun `rejects ambiguous plain paymentRef when multiple eventTypes exist`() {
        val acq =
            listOf(
                AcquirerLeg("P-1", OracleEventType.CAPTURE, BigDecimal("100.00")),
                AcquirerLeg("P-1", OracleEventType.REFUND, BigDecimal("20.00")),
            )
        val ledger = listOf(LedgerLeg("P-1", OracleEventType.CAPTURE, BigDecimal("100.00")))

        shouldThrow<IllegalArgumentException> {
            MatchingOracle.reconcile(acq, ledger, openCaseRefs = setOf("P-1"))
        }.message shouldContain "P-1:CAPTURE"

        val matched = MatchingOracle.reconcile(acq, ledger)
        shouldThrow<IllegalArgumentException> {
            DiscrepancyRecalculationOracle.applyResolutions(
                matched,
                mapOf("P-1" to ItemResolution(OracleResolutionAction.WRITE_OFF)),
            )
        }.message shouldContain "P-1:CAPTURE"
    }

    @Test
    fun `rejects invalid resolutions for MATCHED, non-positive or missing ADJUST, unknown and duplicate keys`() {
        val items =
            MatchingOracle.reconcile(
                acquirerEvents =
                    listOf(
                        AcquirerLeg("M1", OracleEventType.CAPTURE, BigDecimal("50.00")),
                        AcquirerLeg("A1", OracleEventType.CAPTURE, BigDecimal("50.00")),
                    ),
                ledgerPostings =
                    listOf(
                        LedgerLeg("M1", OracleEventType.CAPTURE, BigDecimal("50.00")),
                        LedgerLeg("A1", OracleEventType.CAPTURE, BigDecimal("49.00")),
                    ),
            )
        shouldThrow<IllegalArgumentException> {
            DiscrepancyRecalculationOracle.applyResolutions(
                items,
                mapOf("M1" to ItemResolution(OracleResolutionAction.WRITE_OFF)),
            )
        }.message shouldContain "MATCHED"
        shouldThrow<IllegalArgumentException> {
            DiscrepancyRecalculationOracle.applyResolutions(
                items,
                mapOf("A1" to ItemResolution(OracleResolutionAction.ADJUST, null)),
            )
        }
        shouldThrow<IllegalArgumentException> {
            DiscrepancyRecalculationOracle.applyResolutions(
                items,
                mapOf("A1" to ItemResolution(OracleResolutionAction.ADJUST, BigDecimal.ZERO)),
            )
        }
        shouldThrow<IllegalArgumentException> {
            DiscrepancyRecalculationOracle.applyResolutions(
                items,
                mapOf("A1" to ItemResolution(OracleResolutionAction.ADJUST, BigDecimal("-5.00"))),
            )
        }
        shouldThrow<IllegalArgumentException> {
            DiscrepancyRecalculationOracle.applyResolutions(
                items,
                mapOf("UNKNOWN" to ItemResolution(OracleResolutionAction.WRITE_OFF)),
            )
        }.message shouldContain "UNKNOWN"
        shouldThrow<IllegalArgumentException> {
            DiscrepancyRecalculationOracle.applyResolutions(
                items,
                mapOf(
                    "A1" to ItemResolution(OracleResolutionAction.WRITE_OFF),
                    "A1:CAPTURE" to ItemResolution(OracleResolutionAction.WRITE_OFF),
                ),
            )
        }.message shouldContain "Duplicate"
    }

    @ParameterizedTest
    @CsvSource(
        "0.005, 2, 0.00",
        "0.015, 2, 0.02",
        "0.025, 2, 0.02",
        "0.035, 2, 0.04",
        "375.5, 0, 376",
        "10644.5, 0, 10644",
    )
    fun `applies bankers rounding HALF_EVEN consistently`(
        input: String,
        scale: Int,
        expected: String,
    ) {
        FeeAndReserveOracle.roundHalfEven(BigDecimal(input), scale) shouldBe BigDecimal(expected)
    }

    @Test
    fun `aggregates at scale 6 and computes netPayout from unrounded intermediates`() {
        val policy =
            MerchantPolicy(
                currency = OracleCurrency.USD,
                interchangeBps = 40,
                fixedFeeMinor = 0,
                rollingReserveBps = 40,
                payoutThreshold = BigDecimal("1.00"),
                highValueThreshold = BigDecimal("500.00"),
            )
        val singleCapture =
            listOf(
                MatchedItemExpectation(
                    paymentRef = "S1",
                    eventType = OracleEventType.CAPTURE,
                    matchStatus = OracleMatchStatus.MATCHED,
                    effectiveAmount = BigDecimal("1.00"),
                    delta = null,
                    includedInTotals = true,
                    hasOpenCase = false,
                ),
            )
        val singleTotals = FeeAndReserveOracle.calculate(policy, singleCapture)
        val threeTotals =
            FeeAndReserveOracle.calculate(
                policy,
                listOf("S1", "S2", "S3").map { ref -> singleCapture.first().copy(paymentRef = ref) },
            )
        assertSoftly {
            // 1.00 * 0.40% = 0.004 -> rounds to 0.00; netPayout = 1.00 - 0.004 - 0.004 = 0.992 -> 0.99
            singleTotals.processingFees shouldBe BigDecimal("0.00")
            singleTotals.rollingReserve shouldBe BigDecimal("0.00")
            singleTotals.netPayout shouldBe BigDecimal("0.99")
            // 3 * 0.004 = 0.012 -> rounds to 0.01 (not 3 * 0.00 = 0.00)
            threeTotals.processingFees shouldBe BigDecimal("0.01")
            threeTotals.rollingReserve shouldBe BigDecimal("0.01")
            threeTotals.netPayout shouldBe BigDecimal("2.98")
        }
    }

    @Test
    fun `clamps rolling reserve to zero when refunds exceed gross captures`() {
        val scenario =
            OracleScenarioInput(
                policy = usdPolicy,
                acquirerEvents =
                    listOf(
                        AcquirerLeg("C1", OracleEventType.CAPTURE, BigDecimal("100.00")),
                        AcquirerLeg("R1", OracleEventType.REFUND, BigDecimal("150.00")),
                        AcquirerLeg("CB1", OracleEventType.CHARGEBACK, BigDecimal("10.00")),
                    ),
                ledgerPostings =
                    listOf(
                        LedgerLeg("C1", OracleEventType.CAPTURE, BigDecimal("100.00")),
                        LedgerLeg("R1", OracleEventType.REFUND, BigDecimal("150.00")),
                        LedgerLeg("CB1", OracleEventType.CHARGEBACK, BigDecimal("10.00")),
                    ),
            )
        val result = SettleFlowOracle.evaluate(scenario)
        assertSoftly {
            result.totals.rollingReserve shouldBe BigDecimal("0.00")
            result.totals.processingFees shouldBe BigDecimal("2.80")
            result.totals.netPayout shouldBe BigDecimal("-62.80")
            result.control.payoutDecision shouldBe OraclePayoutDecision.DEBIT_REQUIRED
        }
    }

    @ParameterizedTest
    @CsvSource(
        "-0.01, 100.00, DEBIT_REQUIRED",
        "0.00, 100.00, CARRIED_FORWARD",
        "0.00, 0.00, PAYOUT_SCHEDULED",
        "99.99, 100.00, CARRIED_FORWARD",
        "100.00, 100.00, PAYOUT_SCHEDULED",
    )
    fun `evaluates payout decision boundaries accurately`(
        netPayout: String,
        threshold: String,
        expected: OraclePayoutDecision,
    ) {
        val policy = usdPolicy.copy(payoutThreshold = BigDecimal(threshold))
        val totals = zeroTotals(BigDecimal(netPayout))
        PayoutAndControlOracle.evaluate(policy, totals).payoutDecision shouldBe expected
    }

    @Test
    fun `evaluates dual-control and actor role boundaries accurately`() {
        val exactThreshold =
            PayoutAndControlOracle.evaluate(
                usdPolicy,
                zeroTotals(BigDecimal("500.00")),
                lastAdjustedBy = "a1",
                requestedApprover = "a1",
                requestedApproverRole = OracleActorRole.FINANCE_APPROVER,
            )
        val negativeHighSame =
            PayoutAndControlOracle.evaluate(
                usdPolicy,
                zeroTotals(BigDecimal("-500.01")),
                lastAdjustedBy = "a1",
                requestedApprover = "a1",
                requestedApproverRole = OracleActorRole.FINANCE_APPROVER,
            )
        val highDistinct =
            PayoutAndControlOracle.evaluate(
                usdPolicy,
                zeroTotals(BigDecimal("600.00")),
                lastAdjustedBy = "a1",
                requestedApprover = "a2",
                requestedApproverRole = OracleActorRole.FINANCE_APPROVER,
            )
        val lowAnalyst =
            PayoutAndControlOracle.evaluate(
                usdPolicy,
                zeroTotals(BigDecimal("100.00")),
                lastAdjustedBy = "a1",
                requestedApprover = "a1",
                requestedApproverRole = OracleActorRole.FINANCE_ANALYST,
            )
        assertSoftly {
            exactThreshold.requiresDualControl shouldBe false
            exactThreshold.canSelfApprove shouldBe true
            exactThreshold.approvalAllowed shouldBe true

            negativeHighSame.requiresDualControl shouldBe true
            negativeHighSame.canSelfApprove shouldBe false
            negativeHighSame.approvalAllowed shouldBe false

            highDistinct.requiresDualControl shouldBe true
            highDistinct.canSelfApprove shouldBe false
            highDistinct.approvalAllowed shouldBe true

            lowAnalyst.requiresDualControl shouldBe false
            lowAnalyst.canSelfApprove shouldBe true
            lowAnalyst.approvalAllowed shouldBe false
        }
    }

    @Test
    fun `handles openCaseRefs on MATCHED item, empty batch, EUR, and APPROVED rollback rules`() {
        val openOnMatched =
            SettleFlowOracle.evaluate(
                OracleScenarioInput(
                    policy = eurPolicy,
                    acquirerEvents = listOf(AcquirerLeg("E1", OracleEventType.CAPTURE, BigDecimal("100.00"))),
                    ledgerPostings = listOf(LedgerLeg("E1", OracleEventType.CAPTURE, BigDecimal("100.00"))),
                    openCaseRefs = setOf("E1"),
                ),
            )
        val emptyBatch = SettleFlowOracle.evaluate(OracleScenarioInput(eurPolicy, emptyList(), emptyList()))
        val baseEur =
            OracleScenarioInput(
                policy = eurPolicy,
                acquirerEvents = listOf(AcquirerLeg("E1", OracleEventType.CAPTURE, BigDecimal("100.00"))),
                ledgerPostings = listOf(LedgerLeg("E1", OracleEventType.CAPTURE, BigDecimal("100.00"))),
            )
        // 100 - (1.80 + 0.20) - 2.00 = 96.00
        val retained =
            SettleFlowOracle.evaluate(
                baseEur.copy(
                    previousBatchStatus = OracleBatchStatus.APPROVED,
                    previousNetPayout = BigDecimal("96.0"),
                ),
            )
        val revokedByAmount =
            SettleFlowOracle.evaluate(
                baseEur.copy(
                    previousBatchStatus = OracleBatchStatus.APPROVED,
                    previousNetPayout = BigDecimal("95.99"),
                ),
            )
        val revokedNoPrevious =
            SettleFlowOracle.evaluate(baseEur.copy(previousBatchStatus = OracleBatchStatus.APPROVED))
        val revokedByOpenCase =
            SettleFlowOracle.evaluate(
                baseEur.copy(
                    openCaseRefs = setOf("E1"),
                    previousBatchStatus = OracleBatchStatus.APPROVED,
                    previousNetPayout = BigDecimal("96.00"),
                ),
            )
        assertSoftly {
            openOnMatched.expectedBatchStatus shouldBe OracleBatchStatus.NEEDS_REVIEW
            openOnMatched.totals.netPayout shouldBe BigDecimal("0.00")
            emptyBatch.expectedBatchStatus shouldBe OracleBatchStatus.READY_FOR_APPROVAL
            emptyBatch.totals.netPayout shouldBe BigDecimal("0.00")
            emptyBatch.control.payoutDecision shouldBe OraclePayoutDecision.CARRIED_FORWARD
            retained.expectedBatchStatus shouldBe OracleBatchStatus.APPROVED
            revokedByAmount.expectedBatchStatus shouldBe OracleBatchStatus.READY_FOR_APPROVAL
            revokedNoPrevious.expectedBatchStatus shouldBe OracleBatchStatus.READY_FOR_APPROVAL
            revokedByOpenCase.expectedBatchStatus shouldBe OracleBatchStatus.NEEDS_REVIEW
        }
        shouldThrow<IllegalArgumentException> {
            SettleFlowOracle.evaluate(baseEur.copy(previousBatchStatus = OracleBatchStatus.SETTLED))
        }.message shouldContain "SETTLED"
    }

    @Test
    fun `handles JPY scale 0 and recalculates after ADJUST resolution`() {
        val before =
            SettleFlowOracle.evaluate(
                OracleScenarioInput(
                    policy = jpyPolicy,
                    acquirerEvents = listOf(AcquirerLeg("J1", OracleEventType.CAPTURE, BigDecimal("10000"))),
                    ledgerPostings = listOf(LedgerLeg("J1", OracleEventType.CAPTURE, BigDecimal("9999"))),
                ),
            )
        val after =
            SettleFlowOracle.evaluate(
                OracleScenarioInput(
                    policy = jpyPolicy,
                    acquirerEvents = listOf(AcquirerLeg("J1", OracleEventType.CAPTURE, BigDecimal("10000"))),
                    ledgerPostings = listOf(LedgerLeg("J1", OracleEventType.CAPTURE, BigDecimal("9999"))),
                    resolutions =
                        mapOf(
                            "J1:CAPTURE" to
                                ItemResolution(OracleResolutionAction.ADJUST, BigDecimal("10000")),
                        ),
                ),
            )
        assertSoftly {
            before.expectedBatchStatus shouldBe OracleBatchStatus.NEEDS_REVIEW
            before.totals.netPayout shouldBe BigDecimal("0")
            after.expectedBatchStatus shouldBe OracleBatchStatus.READY_FOR_APPROVAL
            after.totals.grossCaptured shouldBe BigDecimal("10000")
            after.totals.processingFees shouldBe BigDecimal("350")
            after.totals.netPayout shouldBe BigDecimal("9650")
            after.control.payoutDecision shouldBe OraclePayoutDecision.PAYOUT_SCHEDULED
        }
    }

    private fun zeroTotals(netPayout: BigDecimal): TotalsExpectation =
        TotalsExpectation(
            grossCaptured = BigDecimal.ZERO,
            totalRefunds = BigDecimal.ZERO,
            totalChargebacks = BigDecimal.ZERO,
            processingFees = BigDecimal.ZERO,
            rollingReserve = BigDecimal.ZERO,
            netPayout = netPayout,
        )
}
