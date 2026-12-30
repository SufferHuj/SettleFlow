package io.github.sufferhuj.settleflow.suites.kafka

import io.github.sufferhuj.settleflow.clients.BatchesApiClient
import io.github.sufferhuj.settleflow.clients.WorkflowApiClient
import io.github.sufferhuj.settleflow.core.step
import io.github.sufferhuj.settleflow.database.AuditLogRow
import io.github.sufferhuj.settleflow.database.BatchDbSnapshot
import io.github.sufferhuj.settleflow.messaging.awaitUntil
import io.github.sufferhuj.settleflow.models.AcquirerBatchClosedMessage
import io.github.sufferhuj.settleflow.models.ActorRole
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.suites.allure.Epics
import io.github.sufferhuj.settleflow.suites.allure.Features
import io.github.sufferhuj.settleflow.suites.allure.Layers
import io.github.sufferhuj.settleflow.suites.allure.Owners
import io.github.sufferhuj.settleflow.suites.allure.Stories
import io.github.sufferhuj.settleflow.suites.allure.SuiteTags
import io.github.sufferhuj.settleflow.suites.allure.descriptions.KafkaDescriptions
import io.github.sufferhuj.settleflow.suites.assertions.shouldEqualDecimal
import io.github.sufferhuj.settleflow.suites.assertions.shouldEqualDecimalString
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainAll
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
import java.util.UUID

@Epic(Epics.CLEARING_RECONCILIATION)
@Feature(Features.IMMUTABILITY_AND_AUDIT)
@Owner(Owners.SETTLEFLOW_QA)
@Tag(SuiteTags.KAFKA)
class KafkaImmutabilityTest {
    @Test
    @Story(Stories.SETTLED_IMMUTABILITY)
    @Severity(SeverityLevel.BLOCKER)
    @Description(KafkaDescriptions.SETTLED_IMMUTABILITY)
    fun `late Kafka clearing batch-closed and ledger events do not mutate SETTLED batch and write audit log`() =
        SuiteEnvironment.runE2eTest(layer = Layers.KAFKA) {
            val merchant = createKafkaMerchant()
            val batchKey = SettlementDataFactory.uniqueToken("settled-imm")
            val ref = SettlementDataFactory.uniqueToken("settled-p1")
            val lateRef = SettlementDataFactory.uniqueToken("settled-late")
            val ledgers = listOf(kafkaLedger(merchant, ref, "100.00"))
            val clearings = listOf(kafkaClearing(merchant, batchKey, ref, "100.00"))
            val ready = seedMatchedBatch(merchant, batchKey, ledgers, clearings, BatchStatus.READY_FOR_APPROVAL)
            val settledDb = approveAndSettleBatch(ready.db.id, batchKey)
            step("Publish late clearing, ABORTED batch-closed, and ledger update for SETTLED batch") {
                publishClearing(kafkaClearing(merchant, batchKey, lateRef, "999.00"))
                publishBatchClosed(
                    kafkaBatchClosed(
                        merchant = merchant,
                        batchKey = batchKey,
                        expectedCount = 99,
                        status = AcquirerBatchClosedMessage.STATUS_ABORTED,
                    ),
                )
                publishLedgerPosting(kafkaLedger(merchant, ref, "555.00", updatedAt = Instant.now().plusSeconds(60)))
            }
            val auditLogs = awaitIgnoredAuditEvents(settledDb.id)
            assertBatchUnchanged(batchKey, settledDb)
            assertAuditDetails(auditLogs, lateRef, ref)
        }

    private suspend fun approveAndSettleBatch(
        batchId: UUID,
        batchKey: String,
    ): BatchDbSnapshot =
        step("Approve and settle batch $batchKey") {
            val id = batchId.toString()
            WorkflowApiClient.approveBatch(
                batchId = id,
                actorId = APPROVER,
                role = ActorRole.FINANCE_APPROVER,
                idempotencyKey = SettlementDataFactory.idempotencyKey("apr"),
            )
            WorkflowApiClient.settleBatch(id, APPROVER, ActorRole.FINANCE_APPROVER)
            SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.SETTLED)
        }

    private suspend fun awaitIgnoredAuditEvents(batchId: UUID): List<AuditLogRow> {
        val expectedTypes =
            listOf(
                EVENT_ACQUIRER_IGNORED,
                EVENT_BATCH_CLOSED_IGNORED,
                EVENT_LEDGER_IGNORED,
            )
        return awaitUntil(
            description = "all 3 ignored-settled audit log entries for batch '$batchId'",
            timeout = SuiteEnvironment.defaultAwaitTimeout,
            interval = SuiteEnvironment.defaultPollInterval,
            producer = { SuiteEnvironment.queries.listAuditLogs(batchId) },
            predicate = { rows -> rows.map(AuditLogRow::eventType).containsAll(expectedTypes) },
        )
    }

    private suspend fun assertBatchUnchanged(
        batchKey: String,
        settled: BatchDbSnapshot,
    ) {
        val afterDb =
            withClue("Expected settlement_batch snapshot for '$batchKey'") {
                SuiteEnvironment.queries.findBatchSnapshot(batchKey).shouldNotBeNull()
            }
        val afterApi = BatchesApiClient.getById(settled.id.toString()).body()
        assertSoftly {
            withClue("DB status remains SETTLED") { afterDb.status shouldBe BatchStatus.SETTLED.name }
            withClue("API status remains SETTLED") { afterApi.status shouldBe BatchStatus.SETTLED }
            withClue("DB expectedEventCount unchanged") {
                afterDb.expectedEventCount shouldBe settled.expectedEventCount
            }
            withClue("DB receivedEventCount unchanged") {
                afterDb.receivedEventCount shouldBe settled.receivedEventCount
            }
            afterDb.grossCaptured.shouldEqualDecimal(settled.grossCaptured, "DB grossCaptured unchanged")
            afterDb.processingFees.shouldEqualDecimal(settled.processingFees, "DB processingFees unchanged")
            afterDb.rollingReserve.shouldEqualDecimal(settled.rollingReserve, "DB rollingReserve unchanged")
            afterDb.netPayout.shouldEqualDecimal(settled.netPayout, "DB netPayout unchanged")
            afterApi.grossCaptured.shouldEqualDecimalString(settled.grossCaptured, "API grossCaptured unchanged")
            afterApi.netPayout.shouldEqualDecimalString(settled.netPayout, "API netPayout unchanged")
        }
    }

    private fun assertAuditDetails(
        auditLogs: List<AuditLogRow>,
        lateRef: String,
        ledgerRef: String,
    ) {
        val byType = auditLogs.groupBy(AuditLogRow::eventType)
        val requiredEvents =
            listOf(
                "BATCH_APPROVED",
                "BATCH_SETTLED",
                EVENT_ACQUIRER_IGNORED,
                EVENT_BATCH_CLOSED_IGNORED,
                EVENT_LEDGER_IGNORED,
            )
        assertSoftly {
            withClue("Audit log must contain lifecycle and ignored events") {
                byType.keys shouldContainAll requiredEvents
            }
            withClue("Acquirer ignored audit row") {
                val row = byType[EVENT_ACQUIRER_IGNORED]?.single().shouldNotBeNull()
                row.fromStatus shouldBe BatchStatus.SETTLED.name
                row.toStatus shouldBe BatchStatus.SETTLED.name
                row.details.path("paymentRef").asText() shouldBe lateRef
            }
            withClue("BatchClosed ignored audit row") {
                val row = byType[EVENT_BATCH_CLOSED_IGNORED]?.single().shouldNotBeNull()
                row.fromStatus shouldBe BatchStatus.SETTLED.name
                row.toStatus shouldBe BatchStatus.SETTLED.name
                row.details.path("status").asText() shouldBe AcquirerBatchClosedMessage.STATUS_ABORTED
                row.details.path("expectedEventCount").asInt() shouldBe 99
            }
            withClue("Ledger ignored audit row") {
                val row = byType[EVENT_LEDGER_IGNORED]?.single().shouldNotBeNull()
                row.fromStatus shouldBe BatchStatus.SETTLED.name
                row.toStatus shouldBe BatchStatus.SETTLED.name
                row.details.path("paymentRef").asText() shouldBe ledgerRef
                row.details
                    .path("amount")
                    .asText()
                    .shouldEqualDecimalString(BigDecimal("555.00"), "audit ledger amount")
            }
        }
    }

    private companion object {
        private const val APPROVER = "approver-imm"
        private const val EVENT_ACQUIRER_IGNORED = "ACQUIRER_EVENT_IGNORED_SETTLED"
        private const val EVENT_BATCH_CLOSED_IGNORED = "BATCH_CLOSED_IGNORED_SETTLED"
        private const val EVENT_LEDGER_IGNORED = "LEDGER_UPDATE_IGNORED_SETTLED"
    }
}
