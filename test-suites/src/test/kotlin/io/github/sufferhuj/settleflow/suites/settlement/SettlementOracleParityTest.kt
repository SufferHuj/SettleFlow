package io.github.sufferhuj.settleflow.suites.settlement

import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.Currency
import io.github.sufferhuj.settleflow.models.EventType
import io.github.sufferhuj.settleflow.oracle.OraclePayoutDecision
import io.github.sufferhuj.settleflow.suites.allure.Epics
import io.github.sufferhuj.settleflow.suites.allure.Features
import io.github.sufferhuj.settleflow.suites.allure.Layers
import io.github.sufferhuj.settleflow.suites.allure.Owners
import io.github.sufferhuj.settleflow.suites.allure.Stories
import io.github.sufferhuj.settleflow.suites.allure.SuiteTags
import io.github.sufferhuj.settleflow.suites.allure.descriptions.SettlementDescriptions
import io.github.sufferhuj.settleflow.suites.assertions.assertBatchMatchesOracle
import io.github.sufferhuj.settleflow.suites.assertions.assertItemsMatchOracle
import io.github.sufferhuj.settleflow.suites.assertions.shouldEqualDecimal
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.FixtureScope
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.qameta.allure.Description
import io.qameta.allure.Epic
import io.qameta.allure.Feature
import io.qameta.allure.Owner
import io.qameta.allure.Severity
import io.qameta.allure.SeverityLevel
import io.qameta.allure.Story
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.math.BigDecimal

@Epic(Epics.SETTLEMENT_LEDGER)
@Feature(Features.MULTI_CURRENCY_CALCULATION)
@Owner(Owners.SETTLEFLOW_QA)
@Tag(SuiteTags.SETTLEMENT)
class SettlementOracleParityTest {
    @Test
    @Story(Stories.CURRENCY_ROUNDING)
    @Severity(SeverityLevel.CRITICAL)
    @Description(SettlementDescriptions.MULTI_CURRENCY_ORACLE)
    fun `USD scale 2 mixed capture refund chargeback matches oracle with HALF_EVEN rounding`() =
        SuiteEnvironment.runE2eTest(layer = Layers.SETTLEMENT) {
            val merchant =
                createMerchant(
                    SettlementDataFactory.merchantRequest(
                        currency = Currency.USD,
                        interchangeBps = 250,
                        fixedFeeMinor = 30,
                        rollingReserveBps = 500,
                        payoutThreshold = "50.00",
                        highValueThreshold = "500.00",
                    ),
                )
            val batchKey = SettlementDataFactory.uniqueToken("usd-oracle")
            val legs =
                listOf(
                    Triple(SettlementDataFactory.uniqueToken("usd-c"), EventType.CAPTURE, "101.00"),
                    Triple(SettlementDataFactory.uniqueToken("usd-r"), EventType.REFUND, "15.00"),
                    Triple(SettlementDataFactory.uniqueToken("usd-cb"), EventType.CHARGEBACK, "5.00"),
                )
            val ledgers = legs.map { (ref, type, amt) -> settlementLedger(merchant, ref, amt, type) }
            val clearings = legs.map { (ref, type, amt) -> settlementClearing(merchant, batchKey, ref, amt, type) }
            val state = ingestAndAwaitBatch(merchant, batchKey, ledgers, clearings, BatchStatus.READY_FOR_APPROVAL)
            val oracle = evaluateSettlementOracle(merchant, clearings, ledgers)
            assertBatchMatchesOracle(state.api, state.db, oracle)
            assertItemsMatchOracle(state.items, oracle)
            assertSoftly {
                // 101.00 * 2.50% + 0.30 = 2.825 -> HALF_EVEN 2.82; net = 73.875 -> 73.88
                oracle.totals.processingFees.shouldEqualDecimal(BigDecimal("2.82"), "USD HALF_EVEN fee")
                oracle.totals.netPayout.shouldEqualDecimal(BigDecimal("73.88"), "USD HALF_EVEN netPayout")
            }
        }

    @Test
    @Story(Stories.CURRENCY_ROUNDING)
    @Severity(SeverityLevel.CRITICAL)
    @Description(SettlementDescriptions.MULTI_CURRENCY_ORACLE)
    fun `EUR scale 2 aggregates unrounded scale-6 intermediates across multiple items`() =
        SuiteEnvironment.runE2eTest(layer = Layers.SETTLEMENT) {
            val merchant =
                createMerchant(
                    SettlementDataFactory.merchantRequest(
                        currency = Currency.EUR,
                        interchangeBps = 40,
                        fixedFeeMinor = 0,
                        rollingReserveBps = 40,
                        payoutThreshold = "1.00",
                        highValueThreshold = "500.00",
                    ),
                )
            val batchKey = SettlementDataFactory.uniqueToken("eur-agg")
            val refs = (1..3).map { idx -> SettlementDataFactory.uniqueToken("eur-c$idx") }
            val ledgers = refs.map { ref -> settlementLedger(merchant, ref, "1.00") }
            val clearings = refs.map { ref -> settlementClearing(merchant, batchKey, ref, "1.00") }
            val state = ingestAndAwaitBatch(merchant, batchKey, ledgers, clearings, BatchStatus.READY_FOR_APPROVAL)
            val oracle = evaluateSettlementOracle(merchant, clearings, ledgers)
            assertBatchMatchesOracle(state.api, state.db, oracle)
            assertItemsMatchOracle(state.items, oracle)
            assertSoftly {
                // 3 * (1.00 * 0.40% = 0.004) = 0.012 -> 0.01 (differs from 3 * 0.00 = 0.00)
                oracle.totals.processingFees.shouldEqualDecimal(BigDecimal("0.01"), "EUR aggregate fee")
                oracle.totals.rollingReserve.shouldEqualDecimal(BigDecimal("0.01"), "EUR aggregate reserve")
                oracle.totals.netPayout.shouldEqualDecimal(BigDecimal("2.98"), "EUR aggregate netPayout")
            }
        }

    @Test
    @Story(Stories.CURRENCY_ROUNDING)
    @Severity(SeverityLevel.CRITICAL)
    @Description(SettlementDescriptions.MULTI_CURRENCY_ORACLE)
    fun `JPY scale 0 scales fixedFeeMinor directly and applies HALF_EVEN on _5 tie`() =
        SuiteEnvironment.runE2eTest(layer = Layers.SETTLEMENT) {
            val merchant =
                createMerchant(
                    SettlementDataFactory.merchantRequest(
                        currency = Currency.JPY,
                        interchangeBps = 250,
                        fixedFeeMinor = 50,
                        rollingReserveBps = 100,
                        payoutThreshold = "1000",
                        highValueThreshold = "100000",
                    ),
                )
            val batchKey = SettlementDataFactory.uniqueToken("jpy-tie")
            val capRef = SettlementDataFactory.uniqueToken("jpy-cap")
            val refundRef = SettlementDataFactory.uniqueToken("jpy-ref")
            val ledgers =
                listOf(
                    settlementLedger(merchant, capRef, "10020", EventType.CAPTURE),
                    settlementLedger(merchant, refundRef, "500", EventType.REFUND),
                )
            val clearings =
                listOf(
                    settlementClearing(merchant, batchKey, capRef, "10020", EventType.CAPTURE),
                    settlementClearing(merchant, batchKey, refundRef, "500", EventType.REFUND),
                )
            val state = ingestAndAwaitBatch(merchant, batchKey, ledgers, clearings, BatchStatus.READY_FOR_APPROVAL)
            val oracle = evaluateSettlementOracle(merchant, clearings, ledgers)
            assertBatchMatchesOracle(state.api, state.db, oracle)
            assertItemsMatchOracle(state.items, oracle)
            assertSoftly {
                // 10020 * 2.5% = 250.5 + 50 = 300.5 -> HALF_EVEN 300 (HALF_UP would yield 301)
                oracle.totals.processingFees.shouldEqualDecimal(BigDecimal("300"), "JPY HALF_EVEN fee")
                oracle.totals.rollingReserve.shouldEqualDecimal(BigDecimal("95"), "JPY rolling reserve")
                oracle.totals.netPayout.shouldEqualDecimal(BigDecimal("9124"), "JPY netPayout")
            }
        }

    @Test
    @Story(Stories.FEE_RESERVE_PAYOUT)
    @Severity(SeverityLevel.CRITICAL)
    @Description(SettlementDescriptions.PAYOUT_DECISIONS)
    fun `schedules payout when netPayout equals payoutThreshold exactly`() =
        SuiteEnvironment.runE2eTest(layer = Layers.SETTLEMENT) {
            verifySimplePayoutDecision(
                captureAmount = "100.00",
                payoutThreshold = "100.00",
                expectedDecision = OraclePayoutDecision.PAYOUT_SCHEDULED,
            )
        }

    @Test
    @Story(Stories.FEE_RESERVE_PAYOUT)
    @Severity(SeverityLevel.CRITICAL)
    @Description(SettlementDescriptions.PAYOUT_DECISIONS)
    fun `carries forward payout when netPayout is non-negative but below threshold`() =
        SuiteEnvironment.runE2eTest(layer = Layers.SETTLEMENT) {
            verifySimplePayoutDecision(
                captureAmount = "99.99",
                payoutThreshold = "100.00",
                expectedDecision = OraclePayoutDecision.CARRIED_FORWARD,
            )
        }

    @Test
    @Story(Stories.FEE_RESERVE_PAYOUT)
    @Severity(SeverityLevel.NORMAL)
    @Description(SettlementDescriptions.PAYOUT_DECISIONS)
    fun `carries forward payout when netPayout is exactly zero`() =
        SuiteEnvironment.runE2eTest(layer = Layers.SETTLEMENT) {
            val merchant =
                createMerchant(
                    SettlementDataFactory.merchantRequest(
                        currency = Currency.USD,
                        interchangeBps = 0,
                        fixedFeeMinor = 0,
                        rollingReserveBps = 0,
                        payoutThreshold = "10.00",
                        highValueThreshold = "500.00",
                    ),
                )
            val batchKey = SettlementDataFactory.uniqueToken("payout-zero")
            val capRef = SettlementDataFactory.uniqueToken("zero-cap")
            val refundRef = SettlementDataFactory.uniqueToken("zero-ref")
            val ledgers =
                listOf(
                    settlementLedger(merchant, capRef, "50.00", EventType.CAPTURE),
                    settlementLedger(merchant, refundRef, "50.00", EventType.REFUND),
                )
            val clearings =
                listOf(
                    settlementClearing(merchant, batchKey, capRef, "50.00", EventType.CAPTURE),
                    settlementClearing(merchant, batchKey, refundRef, "50.00", EventType.REFUND),
                )
            val state = ingestAndAwaitBatch(merchant, batchKey, ledgers, clearings, BatchStatus.READY_FOR_APPROVAL)
            val oracle = evaluateSettlementOracle(merchant, clearings, ledgers)
            assertBatchMatchesOracle(state.api, state.db, oracle)
            assertSoftly {
                oracle.totals.netPayout.shouldEqualDecimal(BigDecimal.ZERO, "zero netPayout")
                withClue("Zero netPayout decision") {
                    oracle.control.payoutDecision shouldBe OraclePayoutDecision.CARRIED_FORWARD
                }
            }
        }

    @Test
    @Story(Stories.FEE_RESERVE_PAYOUT)
    @Severity(SeverityLevel.CRITICAL)
    @Description(SettlementDescriptions.PAYOUT_DECISIONS)
    fun `marks DEBIT_REQUIRED and clamps rolling reserve at zero when refunds exceed gross`() =
        SuiteEnvironment.runE2eTest(layer = Layers.SETTLEMENT) {
            val merchant =
                createMerchant(
                    SettlementDataFactory.merchantRequest(
                        currency = Currency.USD,
                        interchangeBps = 250,
                        fixedFeeMinor = 30,
                        rollingReserveBps = 500,
                        payoutThreshold = "100.00",
                        highValueThreshold = "500.00",
                    ),
                )
            val batchKey = SettlementDataFactory.uniqueToken("usd-debit")
            val legs =
                listOf(
                    Triple(SettlementDataFactory.uniqueToken("deb-c"), EventType.CAPTURE, "100.00"),
                    Triple(SettlementDataFactory.uniqueToken("deb-r"), EventType.REFUND, "150.00"),
                    Triple(SettlementDataFactory.uniqueToken("deb-cb"), EventType.CHARGEBACK, "10.00"),
                )
            val ledgers = legs.map { (ref, type, amt) -> settlementLedger(merchant, ref, amt, type) }
            val clearings = legs.map { (ref, type, amt) -> settlementClearing(merchant, batchKey, ref, amt, type) }
            val state = ingestAndAwaitBatch(merchant, batchKey, ledgers, clearings, BatchStatus.READY_FOR_APPROVAL)
            val oracle = evaluateSettlementOracle(merchant, clearings, ledgers)
            assertBatchMatchesOracle(state.api, state.db, oracle)
            assertSoftly {
                oracle.totals.rollingReserve.shouldEqualDecimal(BigDecimal.ZERO, "clamped rollingReserve")
                oracle.totals.netPayout.shouldEqualDecimal(BigDecimal("-62.80"), "negative netPayout")
                withClue("Expected DEBIT_REQUIRED") {
                    oracle.control.payoutDecision shouldBe OraclePayoutDecision.DEBIT_REQUIRED
                }
            }
        }

    private suspend fun FixtureScope.verifySimplePayoutDecision(
        captureAmount: String,
        payoutThreshold: String,
        expectedDecision: OraclePayoutDecision,
    ) {
        val merchant =
            createMerchant(
                SettlementDataFactory.merchantRequest(
                    currency = Currency.USD,
                    interchangeBps = 0,
                    fixedFeeMinor = 0,
                    rollingReserveBps = 0,
                    payoutThreshold = payoutThreshold,
                    highValueThreshold = "500.00",
                ),
            )
        val suffix = expectedDecision.name.lowercase().take(6)
        val batchKey = SettlementDataFactory.uniqueToken("payout-$suffix")
        val ref = SettlementDataFactory.uniqueToken("payout-p")
        val ledgers = listOf(settlementLedger(merchant, ref, captureAmount))
        val clearings = listOf(settlementClearing(merchant, batchKey, ref, captureAmount))
        val state = ingestAndAwaitBatch(merchant, batchKey, ledgers, clearings, BatchStatus.READY_FOR_APPROVAL)
        val oracle = evaluateSettlementOracle(merchant, clearings, ledgers)
        assertBatchMatchesOracle(state.api, state.db, oracle)
        withClue("Payout decision boundary") { oracle.control.payoutDecision shouldBe expectedDecision }
    }
}
