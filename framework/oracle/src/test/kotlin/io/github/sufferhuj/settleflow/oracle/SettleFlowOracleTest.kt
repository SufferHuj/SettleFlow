package io.github.sufferhuj.settleflow.oracle

import io.github.sufferhuj.settleflow.oracle.cli.evaluateScenarioJson
import io.kotest.assertions.assertSoftly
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

    @Test
    fun `matches all five discrepancy classes accurately`() {
        val result =
            MatchingOracle.reconcile(
                acquirerEvents =
                    listOf(
                        AcquirerLeg("P-MATCH", OracleEventType.CAPTURE, BigDecimal("100.00")),
                        AcquirerLeg("P-AMT", OracleEventType.CAPTURE, BigDecimal("100.01")),
                        AcquirerLeg("P-TYPE", OracleEventType.CAPTURE, BigDecimal("50.00")),
                        AcquirerLeg("P-ACQ", OracleEventType.CAPTURE, BigDecimal("25.00")),
                    ),
                ledgerPostings =
                    listOf(
                        LedgerLeg("P-MATCH", OracleEventType.CAPTURE, BigDecimal("100.00")),
                        LedgerLeg("P-AMT", OracleEventType.CAPTURE, BigDecimal("100.00")),
                        LedgerLeg("P-TYPE", OracleEventType.CAPTURE, BigDecimal("50.00"), OracleLedgerStatus.REVERSED),
                        LedgerLeg("P-LDG", OracleEventType.REFUND, BigDecimal("10.00")),
                    ),
            )
        val byRef = result.associateBy(MatchedItemExpectation::paymentRef)
        assertSoftly {
            byRef["P-MATCH"]?.matchStatus shouldBe OracleMatchStatus.MATCHED
            byRef["P-MATCH"]?.includedInTotals shouldBe true
            byRef["P-AMT"]?.matchStatus shouldBe OracleMatchStatus.AMOUNT_MISMATCH
            byRef["P-AMT"]?.delta?.compareTo(BigDecimal("0.01")) shouldBe 0
            byRef["P-TYPE"]?.matchStatus shouldBe OracleMatchStatus.TYPE_MISMATCH
            byRef["P-ACQ"]?.matchStatus shouldBe OracleMatchStatus.ACQUIRER_ONLY
            byRef["P-LDG"]?.matchStatus shouldBe OracleMatchStatus.LEDGER_ONLY
        }
    }

    @ParameterizedTest
    @CsvSource(
        "0.005, 0.00",
        "0.015, 0.02",
        "0.025, 0.02",
        "0.035, 0.04",
    )
    fun `applies bankers rounding HALF_EVEN consistently`(
        input: String,
        expected: String,
    ) {
        FeeAndReserveOracle.roundHalfEven(BigDecimal(input), 2) shouldBe BigDecimal(expected)
    }

    @Test
    fun `calculates USD settlement totals, rolling reserve, payout decision, and 4-eyes`() {
        val scenario =
            OracleScenarioInput(
                policy = usdPolicy,
                acquirerEvents =
                    listOf(
                        AcquirerLeg("C1", OracleEventType.CAPTURE, BigDecimal("1000.00")),
                        AcquirerLeg("R1", OracleEventType.REFUND, BigDecimal("200.00")),
                        AcquirerLeg("CB1", OracleEventType.CHARGEBACK, BigDecimal("50.00")),
                    ),
                ledgerPostings =
                    listOf(
                        LedgerLeg("C1", OracleEventType.CAPTURE, BigDecimal("1000.00")),
                        LedgerLeg("R1", OracleEventType.REFUND, BigDecimal("200.00")),
                        LedgerLeg("CB1", OracleEventType.CHARGEBACK, BigDecimal("50.00")),
                    ),
                lastAdjustedBy = "analyst-1",
                requestedApprover = "analyst-1",
            )
        val expectation = SettleFlowOracle.evaluate(scenario)
        assertSoftly {
            expectation.totals.grossCaptured shouldBe BigDecimal("1000.00")
            expectation.totals.totalRefunds shouldBe BigDecimal("200.00")
            expectation.totals.totalChargebacks shouldBe BigDecimal("50.00")
            // 1000 * 2.5% + 0.30 = 25.30
            expectation.totals.processingFees shouldBe BigDecimal("25.30")
            // (1000 - 200) * 5% = 40.00
            expectation.totals.rollingReserve shouldBe BigDecimal("40.00")
            // 1000 - 200 - 50 - 25.30 - 40.00 = 684.70
            expectation.totals.netPayout shouldBe BigDecimal("684.70")
            expectation.control.payoutDecision shouldBe OraclePayoutDecision.PAYOUT_SCHEDULED
            expectation.control.requiresDualControl shouldBe true
            expectation.control.canSelfApprove shouldBe false
            expectation.expectedBatchStatus shouldBe "READY_FOR_APPROVAL"
        }
    }

    @Test
    fun `handles JPY zero decimal scale and recalculates after ADJUST resolution`() {
        val jpyPolicy =
            MerchantPolicy(
                currency = OracleCurrency.JPY,
                interchangeBps = 300,
                fixedFeeMinor = 50,
                rollingReserveBps = 0,
                payoutThreshold = BigDecimal("5000"),
                highValueThreshold = BigDecimal("100000"),
            )
        val before =
            SettleFlowOracle.evaluate(
                OracleScenarioInput(
                    policy = jpyPolicy,
                    acquirerEvents = listOf(AcquirerLeg("J1", OracleEventType.CAPTURE, BigDecimal("10000"))),
                    ledgerPostings = listOf(LedgerLeg("J1", OracleEventType.CAPTURE, BigDecimal("9999"))),
                ),
            )
        before.expectedBatchStatus shouldBe "NEEDS_REVIEW"
        before.totals.netPayout shouldBe BigDecimal("0")

        val after =
            SettleFlowOracle.evaluate(
                OracleScenarioInput(
                    policy = jpyPolicy,
                    acquirerEvents = listOf(AcquirerLeg("J1", OracleEventType.CAPTURE, BigDecimal("10000"))),
                    ledgerPostings = listOf(LedgerLeg("J1", OracleEventType.CAPTURE, BigDecimal("9999"))),
                    resolutions =
                        mapOf(
                            "J1" to ItemResolution(OracleResolutionAction.ADJUST, BigDecimal("10000")),
                        ),
                ),
            )
        assertSoftly {
            after.expectedBatchStatus shouldBe "READY_FOR_APPROVAL"
            after.totals.grossCaptured shouldBe BigDecimal("10000")
            after.totals.processingFees shouldBe BigDecimal("350")
            after.totals.netPayout shouldBe BigDecimal("9650")
            after.control.payoutDecision shouldBe OraclePayoutDecision.PAYOUT_SCHEDULED
        }
    }

    @Test
    fun `evaluates JSON scenario through OracleCli entry point`() {
        val json =
            """
            {
              "policy": {
                "currency": "USD",
                "interchangeBps": 200,
                "fixedFeeMinor": 25,
                "rollingReserveBps": 0,
                "payoutThreshold": "50.00",
                "highValueThreshold": "1000.00"
              },
              "acquirerEvents": [
                {"paymentRef": "P-1", "eventType": "CAPTURE", "amount": 10.00}
              ],
              "ledgerPostings": [
                {"paymentRef": "P-1", "postingType": "CAPTURE", "amount": 10.00}
              ]
            }
            """.trimIndent()
        val output = evaluateScenarioJson(json)
        output shouldContain "CARRIED_FORWARD"
        output shouldContain "9.55"
    }
}
