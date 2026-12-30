package io.github.sufferhuj.settleflow.suites.kafka

import io.github.sufferhuj.settleflow.core.step
import io.github.sufferhuj.settleflow.models.AcquirerBatchClosedMessage
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.suites.allure.Epics
import io.github.sufferhuj.settleflow.suites.allure.Features
import io.github.sufferhuj.settleflow.suites.allure.Layers
import io.github.sufferhuj.settleflow.suites.allure.Owners
import io.github.sufferhuj.settleflow.suites.allure.Stories
import io.github.sufferhuj.settleflow.suites.allure.SuiteTags
import io.github.sufferhuj.settleflow.suites.allure.descriptions.KafkaDescriptions
import io.github.sufferhuj.settleflow.suites.assertions.assertBatchMatchesOracle
import io.github.sufferhuj.settleflow.suites.assertions.assertItemsMatchOracle
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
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

@Epic(Epics.CLEARING_RECONCILIATION)
@Feature(Features.INGESTION_AND_GATE)
@Owner(Owners.SETTLEFLOW_QA)
@Tag(SuiteTags.KAFKA)
class KafkaGateAndOrderTest {
    @Test
    @Story(Stories.OUT_OF_ORDER_GATE)
    @Severity(SeverityLevel.CRITICAL)
    @Description(KafkaDescriptions.OUT_OF_ORDER_GATE)
    fun `batch closed before clearing events reconciles cleanly once all events arrive`() =
        SuiteEnvironment.runE2eTest(layer = Layers.KAFKA) {
            val merchant = createKafkaMerchant()
            val batchKey = SettlementDataFactory.uniqueToken("ooo-batch")
            val refOne = SettlementDataFactory.uniqueToken("ooo-p1")
            val refTwo = SettlementDataFactory.uniqueToken("ooo-p2")
            val ledgers = listOf(kafkaLedger(merchant, refOne, "100.00"), kafkaLedger(merchant, refTwo, "50.00"))
            val clearingOne = kafkaClearing(merchant, batchKey, refOne, "100.00")
            val clearingTwo = kafkaClearing(merchant, batchKey, refTwo, "50.00")
            val clearings = listOf(clearingOne, clearingTwo)
            val earlyGate =
                step("Publish SEALED BatchClosed before any clearing events") {
                    publishBatchClosed(kafkaBatchClosed(merchant, batchKey, expectedCount = 2))
                    SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.GATE_FAILED)
                }
            assertSoftly {
                withClue("Early SEALED expectedEventCount") { earlyGate.expectedEventCount shouldBe 2 }
                withClue("Early SEALED receivedEventCount") { earlyGate.receivedEventCount shouldBe 0 }
            }
            step("Publish ledger postings and first clearing event (still incomplete)") {
                publishLedgersAndAwait(ledgers)
                publishClearing(clearingOne)
                SuiteEnvironment.awaitAcquirerEventCount(batchKey, 1)
                val partial =
                    SuiteEnvironment.awaitBatchSnapshot(
                        description = "batch '$batchKey' receivedEventCount to reach 1",
                        batchKey = batchKey,
                        predicate = { it.receivedEventCount == 1 },
                    )
                withClue("Partial batch must remain GATE_FAILED") {
                    partial.status shouldBe BatchStatus.GATE_FAILED.name
                }
            }
            val state =
                step("Publish final clearing event and verify reconciliation completes") {
                    publishClearing(clearingTwo)
                    SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.READY_FOR_APPROVAL)
                    loadBatchState(batchKey)
                }
            val oracle = evaluateKafkaOracle(merchant, clearings, ledgers)
            assertBatchMatchesOracle(state.api, state.db, oracle)
            assertItemsMatchOracle(state.items, oracle)
        }

    @Test
    @Story(Stories.GATE_FAILURE_RECOVERY)
    @Severity(SeverityLevel.CRITICAL)
    @Description(KafkaDescriptions.GATE_FAILURE_RECOVERY)
    fun `count mismatch triggers GATE_FAILED and recovers on valid SEALED re-seal`() =
        SuiteEnvironment.runE2eTest(layer = Layers.KAFKA) {
            val merchant = createKafkaMerchant()
            val batchKey = SettlementDataFactory.uniqueToken("gate-cnt")
            val ref = SettlementDataFactory.uniqueToken("gate-p")
            val ledgers = listOf(kafkaLedger(merchant, ref, "120.00"))
            val clearings = listOf(kafkaClearing(merchant, batchKey, ref, "120.00"))
            step("Ingest single clearing event and observe INGESTING status") {
                publishLedgersAndAwait(ledgers)
                publishClearingsAndAwait(batchKey, clearings)
                val ingesting = SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.INGESTING)
                assertSoftly {
                    withClue("expectedEventCount before BatchClosed") { ingesting.expectedEventCount.shouldBeNull() }
                    withClue("receivedEventCount before BatchClosed") { ingesting.receivedEventCount shouldBe 1 }
                }
            }
            val failed =
                step("Publish SEALED with mismatched expectedEventCount=2") {
                    publishBatchClosed(kafkaBatchClosed(merchant, batchKey, expectedCount = 2))
                    SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.GATE_FAILED)
                }
            assertSoftly {
                withClue("GATE_FAILED expectedEventCount") { failed.expectedEventCount shouldBe 2 }
                withClue("GATE_FAILED receivedEventCount") { failed.receivedEventCount shouldBe 1 }
                val logs = SuiteEnvironment.queries.listAuditLogs(failed.id)
                val gateAudit = logs.filter { it.eventType == GATE_FAILED_EVENT }
                withClue("Expected exactly 1 GATE_CHECK_FAILED audit log") { gateAudit shouldHaveSize 1 }
                val gateRow = gateAudit.singleOrNull()
                if (gateRow != null) {
                    withClue("GATE_CHECK_FAILED fromStatus") {
                        gateRow.fromStatus shouldBe BatchStatus.INGESTING.name
                    }
                    withClue("GATE_CHECK_FAILED toStatus") {
                        gateRow.toStatus shouldBe BatchStatus.GATE_FAILED.name
                    }
                    withClue("GATE_CHECK_FAILED signal") {
                        gateRow.details.path("signal").asText() shouldBe AcquirerBatchClosedMessage.STATUS_SEALED
                    }
                    withClue("GATE_CHECK_FAILED expected") { gateRow.details.path("expected").asInt() shouldBe 2 }
                    withClue("GATE_CHECK_FAILED received") { gateRow.details.path("received").asInt() shouldBe 1 }
                }
            }
            val recovered =
                step("Recover with valid SEALED matching exact count 1") {
                    publishBatchClosed(kafkaBatchClosed(merchant, batchKey, expectedCount = 1))
                    SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.READY_FOR_APPROVAL)
                    loadBatchState(batchKey)
                }
            val oracle = evaluateKafkaOracle(merchant, clearings, ledgers)
            assertBatchMatchesOracle(recovered.api, recovered.db, oracle)
            assertItemsMatchOracle(recovered.items, oracle)
        }

    @Test
    @Story(Stories.GATE_FAILURE_RECOVERY)
    @Severity(SeverityLevel.NORMAL)
    @Description(KafkaDescriptions.GATE_FAILURE_RECOVERY)
    fun `ABORTED batch close triggers GATE_FAILED and recovers on valid SEALED`() =
        SuiteEnvironment.runE2eTest(layer = Layers.KAFKA) {
            val merchant = createKafkaMerchant()
            val batchKey = SettlementDataFactory.uniqueToken("gate-abort")
            val ref = SettlementDataFactory.uniqueToken("abort-p")
            val ledgers = listOf(kafkaLedger(merchant, ref, "80.00"))
            val clearings = listOf(kafkaClearing(merchant, batchKey, ref, "80.00"))
            step("Ingest matching ledger and clearing event") {
                publishLedgersAndAwait(ledgers)
                publishClearingsAndAwait(batchKey, clearings)
            }
            val failed =
                step("Publish ABORTED BatchClosed signal") {
                    publishBatchClosed(
                        kafkaBatchClosed(
                            merchant = merchant,
                            batchKey = batchKey,
                            expectedCount = 1,
                            status = AcquirerBatchClosedMessage.STATUS_ABORTED,
                        ),
                    )
                    SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.GATE_FAILED)
                }
            val gateLogs =
                SuiteEnvironment.queries
                    .listAuditLogs(failed.id)
                    .filter { it.eventType == GATE_FAILED_EVENT }
            assertSoftly {
                withClue("Expected exactly 1 GATE_CHECK_FAILED audit log for ABORTED signal") {
                    gateLogs shouldHaveSize 1
                }
                val gateRow = gateLogs.singleOrNull()
                if (gateRow != null) {
                    withClue("ABORTED GATE_CHECK_FAILED fromStatus") {
                        gateRow.fromStatus shouldBe BatchStatus.INGESTING.name
                    }
                    withClue("ABORTED GATE_CHECK_FAILED toStatus") {
                        gateRow.toStatus shouldBe BatchStatus.GATE_FAILED.name
                    }
                    withClue("Audit log signal detail") {
                        gateRow.details.path("signal").asText() shouldBe AcquirerBatchClosedMessage.STATUS_ABORTED
                    }
                    withClue("Audit log expected count detail") {
                        gateRow.details.path("expected").asInt() shouldBe 1
                    }
                    withClue("Audit log received count detail") {
                        gateRow.details.path("received").asInt() shouldBe 1
                    }
                }
            }
            val recovered =
                step("Recover by publishing valid SEALED BatchClosed with exact count 1") {
                    publishBatchClosed(kafkaBatchClosed(merchant, batchKey, expectedCount = 1))
                    SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.READY_FOR_APPROVAL)
                    loadBatchState(batchKey)
                }
            val oracle = evaluateKafkaOracle(merchant, clearings, ledgers)
            assertBatchMatchesOracle(recovered.api, recovered.db, oracle)
            assertItemsMatchOracle(recovered.items, oracle)
        }

    private companion object {
        private const val GATE_FAILED_EVENT = "GATE_CHECK_FAILED"
    }
}
