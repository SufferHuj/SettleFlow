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
import io.github.sufferhuj.settleflow.models.ItemDto
import io.github.sufferhuj.settleflow.models.ResolutionAction
import io.github.sufferhuj.settleflow.suites.allure.Epics
import io.github.sufferhuj.settleflow.suites.allure.Features
import io.github.sufferhuj.settleflow.suites.allure.Layers
import io.github.sufferhuj.settleflow.suites.allure.Owners
import io.github.sufferhuj.settleflow.suites.allure.Stories
import io.github.sufferhuj.settleflow.suites.allure.SuiteTags
import io.github.sufferhuj.settleflow.suites.allure.descriptions.KafkaDescriptions
import io.github.sufferhuj.settleflow.suites.assertions.assertProblem
import io.github.sufferhuj.settleflow.suites.assertions.shouldEqualDecimal
import io.github.sufferhuj.settleflow.suites.assertions.shouldEqualDecimalString
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode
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
            val settledItems =
                BatchesApiClient.listItems(settledDb.id.toString(), pageSize = ITEM_LIST_PAGE_SIZE).body().items
            settledItems shouldHaveSize 1
            val settledItemId = settledItems.singleOrNull().shouldNotBeNull().id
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
            assertApiMutationsRejectedOnSettled(settledDb.id.toString(), settledItemId)
            assertBatchUnchanged(batchKey, settledDb, settledItems)
            assertAuditDetails(auditLogs, lateRef, ref)
        }

    private suspend fun assertApiMutationsRejectedOnSettled(
        batchId: String,
        itemId: String,
    ) = step("Verify API mutations against SETTLED batch return 409 INVALID_BATCH_STATE") {
        val caseResp =
            WorkflowApiClient.openCase(
                batchId = batchId,
                itemId = itemId,
                actorId = ANALYST,
                request = SettlementDataFactory.createCaseRequest("LATE_CASE_ON_SETTLED"),
                expectedStatus = null,
            )
        val resolveResp =
            WorkflowApiClient.resolveItem(
                batchId = batchId,
                itemId = itemId,
                actorId = ANALYST,
                role = ActorRole.FINANCE_ANALYST,
                request = SettlementDataFactory.resolveItemRequest(ResolutionAction.WRITE_OFF),
                expectedStatus = null,
            )
        val approveResp =
            WorkflowApiClient.approveBatch(
                batchId = batchId,
                actorId = APPROVER,
                role = ActorRole.FINANCE_APPROVER,
                idempotencyKey = SettlementDataFactory.idempotencyKey("apr-settled"),
                expectedStatus = null,
            )
        val settleResp =
            WorkflowApiClient.settleBatch(
                batchId = batchId,
                actorId = APPROVER,
                role = ActorRole.FINANCE_APPROVER,
                expectedStatus = null,
            )
        assertSoftly {
            withClue("POST /cases on SETTLED batch") {
                assertProblem(caseResp, HttpStatusCode.Conflict.value, CODE_INVALID_BATCH_STATE)
            }
            withClue("POST /resolve on SETTLED batch") {
                assertProblem(resolveResp, HttpStatusCode.Conflict.value, CODE_INVALID_BATCH_STATE)
            }
            withClue("POST /approve on SETTLED batch") {
                assertProblem(approveResp, HttpStatusCode.Conflict.value, CODE_INVALID_BATCH_STATE)
            }
            withClue("POST /settle on SETTLED batch") {
                assertProblem(settleResp, HttpStatusCode.Conflict.value, CODE_INVALID_BATCH_STATE)
            }
        }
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
        expectedItems: List<ItemDto>,
    ) {
        val afterDb =
            withClue("Expected settlement_batch snapshot for '$batchKey'") {
                SuiteEnvironment.queries.findBatchSnapshot(batchKey).shouldNotBeNull()
            }
        val afterApi = BatchesApiClient.getById(settled.id.toString()).body()
        val afterItems = BatchesApiClient.listItems(settled.id.toString(), pageSize = ITEM_LIST_PAGE_SIZE).body().items
        val acquirerEventCount = SuiteEnvironment.queries.countAcquirerEvents(batchKey)
        assertSoftly {
            withClue("DB acquirer_event count unchanged") { acquirerEventCount shouldBe 1 }
            withClue("reconciliation_item list unchanged") { afterItems shouldBe expectedItems }
            withClue("DB status remains SETTLED") { afterDb.status shouldBe BatchStatus.SETTLED.name }
            withClue("API status remains SETTLED") { afterApi.status shouldBe BatchStatus.SETTLED }
            withClue("DB expectedEventCount unchanged") {
                afterDb.expectedEventCount shouldBe settled.expectedEventCount
            }
            withClue("API expectedEventCount unchanged") {
                afterApi.expectedEventCount shouldBe settled.expectedEventCount
            }
            withClue("DB receivedEventCount unchanged") {
                afterDb.receivedEventCount shouldBe settled.receivedEventCount
            }
            withClue("API receivedEventCount unchanged") {
                afterApi.receivedEventCount shouldBe settled.receivedEventCount
            }
            withClue("DB payoutDecision unchanged") { afterDb.payoutDecision shouldBe settled.payoutDecision }
            withClue("API payoutDecision unchanged") { afterApi.payoutDecision?.name shouldBe settled.payoutDecision }
            afterDb.grossCaptured.shouldEqualDecimal(settled.grossCaptured, "DB grossCaptured unchanged")
            afterDb.totalRefunds.shouldEqualDecimal(settled.totalRefunds, "DB totalRefunds unchanged")
            afterDb.totalChargebacks.shouldEqualDecimal(settled.totalChargebacks, "DB totalChargebacks unchanged")
            afterDb.processingFees.shouldEqualDecimal(settled.processingFees, "DB processingFees unchanged")
            afterDb.rollingReserve.shouldEqualDecimal(settled.rollingReserve, "DB rollingReserve unchanged")
            afterDb.netPayout.shouldEqualDecimal(settled.netPayout, "DB netPayout unchanged")
            listOf(
                Triple("grossCaptured", afterApi.grossCaptured, settled.grossCaptured),
                Triple("totalRefunds", afterApi.totalRefunds, settled.totalRefunds),
                Triple("totalChargebacks", afterApi.totalChargebacks, settled.totalChargebacks),
                Triple("processingFees", afterApi.processingFees, settled.processingFees),
                Triple("rollingReserve", afterApi.rollingReserve, settled.rollingReserve),
                Triple("netPayout", afterApi.netPayout, settled.netPayout),
            ).forEach { (label, actual, expected) ->
                actual.shouldEqualDecimalString(expected, "API $label unchanged", checkScale = false)
            }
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
                val rows = byType[EVENT_ACQUIRER_IGNORED].orEmpty()
                rows shouldHaveSize 1
                val row = rows.singleOrNull()
                if (row != null) {
                    row.fromStatus shouldBe BatchStatus.SETTLED.name
                    row.toStatus shouldBe BatchStatus.SETTLED.name
                    row.details.path("paymentRef").asText() shouldBe lateRef
                }
            }
            withClue("BatchClosed ignored audit row") {
                val rows = byType[EVENT_BATCH_CLOSED_IGNORED].orEmpty()
                rows shouldHaveSize 1
                val row = rows.singleOrNull()
                if (row != null) {
                    row.fromStatus shouldBe BatchStatus.SETTLED.name
                    row.toStatus shouldBe BatchStatus.SETTLED.name
                    row.details.path("status").asText() shouldBe AcquirerBatchClosedMessage.STATUS_ABORTED
                    row.details.path("expectedEventCount").asInt() shouldBe 99
                }
            }
            withClue("Ledger ignored audit row") {
                val rows = byType[EVENT_LEDGER_IGNORED].orEmpty()
                rows shouldHaveSize 1
                val row = rows.singleOrNull()
                if (row != null) {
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
    }

    private companion object {
        private const val ANALYST = "analyst-imm"
        private const val APPROVER = "approver-imm"
        private const val CODE_INVALID_BATCH_STATE = "INVALID_BATCH_STATE"
        private const val EVENT_ACQUIRER_IGNORED = "ACQUIRER_EVENT_IGNORED_SETTLED"
        private const val EVENT_BATCH_CLOSED_IGNORED = "BATCH_CLOSED_IGNORED_SETTLED"
        private const val EVENT_LEDGER_IGNORED = "LEDGER_UPDATE_IGNORED_SETTLED"
    }
}
