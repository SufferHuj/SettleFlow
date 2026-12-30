package io.github.sufferhuj.settleflow.suites.kafka

import io.github.sufferhuj.settleflow.core.step
import io.github.sufferhuj.settleflow.models.AcquirerBatchClosedMessage
import io.github.sufferhuj.settleflow.models.AcquirerClearingMessage
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.Currency
import io.github.sufferhuj.settleflow.models.EventType
import io.github.sufferhuj.settleflow.models.LedgerPostingMessage
import io.github.sufferhuj.settleflow.models.LedgerStatus
import io.github.sufferhuj.settleflow.models.MatchStatus
import io.github.sufferhuj.settleflow.models.MerchantDto
import io.github.sufferhuj.settleflow.suites.allure.Epics
import io.github.sufferhuj.settleflow.suites.allure.Features
import io.github.sufferhuj.settleflow.suites.allure.Layers
import io.github.sufferhuj.settleflow.suites.allure.Owners
import io.github.sufferhuj.settleflow.suites.allure.Stories
import io.github.sufferhuj.settleflow.suites.allure.SuiteTags
import io.github.sufferhuj.settleflow.suites.allure.descriptions.KafkaDescriptions
import io.github.sufferhuj.settleflow.suites.assertions.assertBatchMatchesOracle
import io.github.sufferhuj.settleflow.suites.assertions.assertItemsMatchOracle
import io.github.sufferhuj.settleflow.suites.assertions.shouldEqualDecimal
import io.github.sufferhuj.settleflow.suites.assertions.shouldEqualDecimalString
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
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
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

@Epic(Epics.CLEARING_RECONCILIATION)
@Feature(Features.MATCHING_ENGINE)
@Owner(Owners.SETTLEFLOW_QA)
@Tag(SuiteTags.KAFKA)
class KafkaMatchingAndDedupTest {
    @Test
    @Story(Stories.FIVE_MATCH_OUTCOMES)
    @Severity(SeverityLevel.CRITICAL)
    @Description(KafkaDescriptions.FIVE_MATCH_OUTCOMES)
    fun `reconciles all five match outcomes including 0_01 USD boundary and JSONB mismatch details`() =
        SuiteEnvironment.runE2eTest(layer = Layers.KAFKA) {
            val merchant = createKafkaMerchant(Currency.USD)
            val batchKey = SettlementDataFactory.uniqueToken("five-usd")
            val fixture = buildFiveOutcomesFixture(merchant, batchKey)
            val state =
                seedMatchedBatch(merchant, batchKey, fixture.ledgers, fixture.clearings, BatchStatus.NEEDS_REVIEW)
            val oracle = evaluateKafkaOracle(merchant, fixture.clearings, fixture.ledgers)
            assertBatchMatchesOracle(state.api, state.db, oracle)
            assertItemsMatchOracle(state.items, oracle)
            assertFiveOutcomesJsonb(state.db.id, fixture.refs)
        }

    @Test
    @Story(Stories.FIVE_MATCH_OUTCOMES)
    @Severity(SeverityLevel.NORMAL)
    @Description(KafkaDescriptions.FIVE_MATCH_OUTCOMES)
    fun `detects exact 1 JPY minor-unit amount mismatch and stores delta in JSONB`() =
        SuiteEnvironment.runE2eTest(layer = Layers.KAFKA) {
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
            val batchKey = SettlementDataFactory.uniqueToken("jpy-1-delta")
            val matchRef = SettlementDataFactory.uniqueToken("jpy-match")
            val diffRef = SettlementDataFactory.uniqueToken("jpy-diff")
            val ledgers = listOf(kafkaLedger(merchant, matchRef, "1000"), kafkaLedger(merchant, diffRef, "1000"))
            val clearings =
                listOf(
                    kafkaClearing(merchant, batchKey, matchRef, "1000"),
                    kafkaClearing(merchant, batchKey, diffRef, "1001"),
                )
            val state = seedMatchedBatch(merchant, batchKey, ledgers, clearings, BatchStatus.NEEDS_REVIEW)
            val oracle = evaluateKafkaOracle(merchant, clearings, ledgers)
            assertBatchMatchesOracle(state.api, state.db, oracle)
            assertItemsMatchOracle(state.items, oracle)
            val details = SuiteEnvironment.queries.findMismatchDetails(state.db.id, diffRef, EventType.CAPTURE.name)
            withClue("JSONB delta for 1 JPY mismatch") {
                details
                    .shouldNotBeNull()
                    .path("delta")
                    .asText()
                    .shouldEqualDecimalString(BigDecimal("1"), "JPY delta")
            }
        }

    @Test
    @Story(Stories.DEDUP_AND_UPSERT)
    @Severity(SeverityLevel.CRITICAL)
    @Description(KafkaDescriptions.DEDUP_AND_UPSERT)
    fun `deduplicates identical clearing events keeping one acquirer_event and one reconciliation item`() =
        SuiteEnvironment.runE2eTest(layer = Layers.KAFKA) {
            val merchant = createKafkaMerchant()
            val sentinelMerchant = createKafkaMerchant()
            val batchKey = SettlementDataFactory.uniqueToken("dedup-batch")
            val ref = SettlementDataFactory.uniqueToken("dedup-p1")
            val sentinelBatchKey = SettlementDataFactory.uniqueToken("dedup-wm")
            val sentinelRef = SettlementDataFactory.uniqueToken("dedup-wmp")
            val ledger = kafkaLedger(merchant, ref, "100.00")
            val clearing = kafkaClearing(merchant, batchKey, ref, "100.00")
            step("Publish ledger posting and duplicate identical clearing events") {
                publishLedgersAndAwait(listOf(ledger))
                publishClearing(clearing)
                publishClearing(clearing)
                publishBatchClosed(kafkaBatchClosed(merchant, batchKey, expectedCount = 1))
                SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.READY_FOR_APPROVAL)
            }
            step("Publish sentinel clearing on isolated merchant to flush Kafka consumer offset") {
                publishClearing(kafkaClearing(sentinelMerchant, sentinelBatchKey, sentinelRef, "10.00"))
                SuiteEnvironment.awaitAcquirerEventCount(sentinelBatchKey, 1)
            }
            val state = loadBatchState(batchKey)
            val acquirerCount = SuiteEnvironment.queries.countAcquirerEvents(batchKey)
            val oracle = evaluateKafkaOracle(merchant, listOf(clearing), listOf(ledger))
            assertSoftly {
                withClue("acquirer_event count must remain 1 after duplicate message") { acquirerCount shouldBe 1 }
                withClue("reconciliation_item list must contain exactly 1 item") { state.items shouldHaveSize 1 }
                assertBatchMatchesOracle(state.api, state.db, oracle)
                assertItemsMatchOracle(state.items, oracle)
            }
        }

    @Test
    @Story(Stories.DEDUP_AND_UPSERT)
    @Severity(SeverityLevel.CRITICAL)
    @Description(KafkaDescriptions.DEDUP_AND_UPSERT)
    fun `ledger upsert applies newer sourceUpdatedAt and ignores stale older message`() =
        SuiteEnvironment.runE2eTest(layer = Layers.KAFKA) {
            val merchant = createKafkaMerchant()
            val sentinelMerchant = createKafkaMerchant()
            val ref = SettlementDataFactory.uniqueToken("upsert-ref")
            val sentinelRef = SettlementDataFactory.uniqueToken("upsert-wm")
            val baseTime = Instant.now().truncatedTo(ChronoUnit.SECONDS)
            step("Publish initial ledger posting and newer update") {
                publishLedgerPosting(kafkaLedger(merchant, ref, "100.00", updatedAt = baseTime.plusSeconds(10)))
                SuiteEnvironment.awaitLedgerAmount(ref, BigDecimal("100.00"))
                publishLedgerPosting(kafkaLedger(merchant, ref, "125.50", updatedAt = baseTime.plusSeconds(20)))
                SuiteEnvironment.awaitLedgerAmount(ref, BigDecimal("125.50"))
            }
            step("Publish stale older ledger posting followed by sentinel watermark") {
                publishLedgerPosting(kafkaLedger(merchant, ref, "50.00", updatedAt = baseTime.plusSeconds(5)))
                val sentinel = kafkaLedger(sentinelMerchant, sentinelRef, "77.00", updatedAt = baseTime.plusSeconds(25))
                publishLedgerPosting(sentinel)
                SuiteEnvironment.awaitLedgerAmount(sentinelRef, BigDecimal("77.00"))
            }
            val currentLedger =
                withClue("Expected ledger_posting amount for '$ref'") {
                    SuiteEnvironment.queries.findLedgerAmount(ref).shouldNotBeNull()
                }
            currentLedger.shouldEqualDecimal(BigDecimal("125.50"), "ledger_posting.amount after stale event")
            val batchKey = SettlementDataFactory.uniqueToken("upsert-batch")
            val clearing = kafkaClearing(merchant, batchKey, ref, "125.50")
            publishClearingsAndAwait(batchKey, listOf(clearing))
            publishBatchClosed(
                AcquirerBatchClosedMessage(
                    batchKey = batchKey,
                    merchantId = merchant.id,
                    settlementDate = clearing.occurredAt.atOffset(ZoneOffset.UTC).toLocalDate(),
                    expectedEventCount = 1,
                    status = AcquirerBatchClosedMessage.STATUS_SEALED,
                ),
            )
            SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.READY_FOR_APPROVAL)
            withClue("Reconciled item must match latest ledger amount 125.50") {
                loadBatchState(batchKey).items.single().matchStatus shouldBe MatchStatus.MATCHED
            }
        }

    private fun buildFiveOutcomesFixture(
        merchant: MerchantDto,
        batchKey: String,
    ): FiveOutcomesFixture {
        val refs =
            FiveOutcomeRefs(
                matchRef = SettlementDataFactory.uniqueToken("f-match"),
                amtPlusRef = SettlementDataFactory.uniqueToken("f-plus"),
                amtMinusRef = SettlementDataFactory.uniqueToken("f-minus"),
                typeWrongRef = SettlementDataFactory.uniqueToken("f-type"),
                typeReversedRef = SettlementDataFactory.uniqueToken("f-rev"),
                acqOnlyRef = SettlementDataFactory.uniqueToken("f-acq"),
                ledgerOnlyRef = SettlementDataFactory.uniqueToken("f-ldg"),
            )
        val ledgers =
            listOf(
                kafkaLedger(merchant, refs.matchRef, "100.00"),
                kafkaLedger(merchant, refs.amtPlusRef, "100.00"),
                kafkaLedger(merchant, refs.amtMinusRef, "100.00"),
                kafkaLedger(merchant, refs.typeWrongRef, "50.00", EventType.REFUND, LedgerStatus.POSTED),
                kafkaLedger(merchant, refs.typeReversedRef, "75.00", EventType.CAPTURE, LedgerStatus.REVERSED),
                kafkaLedger(merchant, refs.ledgerOnlyRef, "15.00", EventType.REFUND),
            )
        val clearings =
            listOf(
                kafkaClearing(merchant, batchKey, refs.matchRef, "100.00"),
                kafkaClearing(merchant, batchKey, refs.amtPlusRef, "100.01"),
                kafkaClearing(merchant, batchKey, refs.amtMinusRef, "99.99"),
                kafkaClearing(merchant, batchKey, refs.typeWrongRef, "50.00"),
                kafkaClearing(merchant, batchKey, refs.typeReversedRef, "75.00"),
                kafkaClearing(merchant, batchKey, refs.acqOnlyRef, "25.00"),
            )
        return FiveOutcomesFixture(refs, ledgers, clearings)
    }

    private fun assertFiveOutcomesJsonb(
        batchId: UUID,
        refs: FiveOutcomeRefs,
    ) {
        val queries = SuiteEnvironment.queries
        val cap = EventType.CAPTURE.name
        val plusJson = queries.findMismatchDetails(batchId, refs.amtPlusRef, cap).shouldNotBeNull()
        val minusJson = queries.findMismatchDetails(batchId, refs.amtMinusRef, cap).shouldNotBeNull()
        val wrongJson = queries.findMismatchDetails(batchId, refs.typeWrongRef, cap).shouldNotBeNull()
        val revJson = queries.findMismatchDetails(batchId, refs.typeReversedRef, cap).shouldNotBeNull()
        val acqJson = queries.findMismatchDetails(batchId, refs.acqOnlyRef, cap).shouldNotBeNull()
        val ldgJson = queries.findMismatchDetails(batchId, refs.ledgerOnlyRef, EventType.REFUND.name).shouldNotBeNull()
        assertSoftly {
            plusJson.path("delta").asText().shouldEqualDecimalString(BigDecimal("0.01"), "+0.01 USD delta")
            minusJson.path("delta").asText().shouldEqualDecimalString(BigDecimal("-0.01"), "-0.01 USD delta")
            withClue("TYPE_MISMATCH wrong posting type") {
                wrongJson.path("acquirerType").asText() shouldBe EventType.CAPTURE.name
                wrongJson.path("ledgerType").asText() shouldBe EventType.REFUND.name
                wrongJson.path("ledgerStatus").asText() shouldBe LedgerStatus.POSTED.name
            }
            withClue("TYPE_MISMATCH REVERSED precedence") {
                revJson.path("ledgerStatus").asText() shouldBe LedgerStatus.REVERSED.name
            }
            withClue("ACQUIRER_ONLY reason") { acqJson.path("reason").asText() shouldBe "MISSING_IN_LEDGER" }
            withClue("LEDGER_ONLY reason") { ldgJson.path("reason").asText() shouldBe "MISSING_IN_ACQUIRER" }
        }
    }

    private data class FiveOutcomeRefs(
        val matchRef: String,
        val amtPlusRef: String,
        val amtMinusRef: String,
        val typeWrongRef: String,
        val typeReversedRef: String,
        val acqOnlyRef: String,
        val ledgerOnlyRef: String,
    )

    private data class FiveOutcomesFixture(
        val refs: FiveOutcomeRefs,
        val ledgers: List<LedgerPostingMessage>,
        val clearings: List<AcquirerClearingMessage>,
    )
}
