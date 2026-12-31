package io.github.sufferhuj.settleflow.suites.concurrency

import io.github.sufferhuj.settleflow.clients.BatchesApiClient
import io.github.sufferhuj.settleflow.clients.WireMockAdminClient
import io.github.sufferhuj.settleflow.clients.WorkflowApiClient
import io.github.sufferhuj.settleflow.core.ApiResponse
import io.github.sufferhuj.settleflow.core.step
import io.github.sufferhuj.settleflow.database.BatchDbSnapshot
import io.github.sufferhuj.settleflow.messaging.awaitUntil
import io.github.sufferhuj.settleflow.models.ActorRole
import io.github.sufferhuj.settleflow.models.BatchDto
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.CaseDto
import io.github.sufferhuj.settleflow.models.CaseStatus
import io.github.sufferhuj.settleflow.models.ItemDto
import io.github.sufferhuj.settleflow.models.MerchantDto
import io.github.sufferhuj.settleflow.oracle.OracleBatchExpectation
import io.github.sufferhuj.settleflow.oracle.OracleScenarioInput
import io.github.sufferhuj.settleflow.oracle.SettleFlowOracle
import io.github.sufferhuj.settleflow.suites.allure.Epics
import io.github.sufferhuj.settleflow.suites.allure.Features
import io.github.sufferhuj.settleflow.suites.allure.Layers
import io.github.sufferhuj.settleflow.suites.allure.Owners
import io.github.sufferhuj.settleflow.suites.allure.Stories
import io.github.sufferhuj.settleflow.suites.allure.SuiteTags
import io.github.sufferhuj.settleflow.suites.allure.descriptions.ConcurrencyDescriptions
import io.github.sufferhuj.settleflow.suites.assertions.assertBatchMatchesOracle
import io.github.sufferhuj.settleflow.suites.assertions.assertItemsMatchOracle
import io.github.sufferhuj.settleflow.suites.assertions.assertProblem
import io.github.sufferhuj.settleflow.suites.assertions.shouldEqualDecimal
import io.github.sufferhuj.settleflow.suites.assertions.shouldEqualDecimalString
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.suites.support.toAcquirerLeg
import io.github.sufferhuj.settleflow.suites.support.toLedgerLeg
import io.github.sufferhuj.settleflow.suites.support.toMerchantPolicy
import io.github.sufferhuj.settleflow.testdata.FixtureScope
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.inspectors.forAll
import io.kotest.matchers.collections.shouldBeIn
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldMatch
import io.ktor.http.HttpStatusCode
import io.qameta.allure.Description
import io.qameta.allure.Epic
import io.qameta.allure.Feature
import io.qameta.allure.Owner
import io.qameta.allure.Severity
import io.qameta.allure.SeverityLevel
import io.qameta.allure.Story
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.apache.kafka.clients.producer.RecordMetadata
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Tag(SuiteTags.CONCURRENCY)
@Epic(Epics.RESILIENCE_CONCURRENCY)
@Feature(Features.CONCURRENCY_BARRIERS)
@Owner(Owners.SETTLEFLOW_QA)
class ConcurrencyRaceTest {
    @Test
    @Story(Stories.CASE_RACE)
    @Severity(SeverityLevel.CRITICAL)
    @Description(ConcurrencyDescriptions.CONCURRENT_CASE_CREATION)
    fun parallelCaseCreationAllowsExactlyOneCreatedAndNineConflicts() =
        SuiteEnvironment.runE2eTest(layer = Layers.CONCURRENCY) {
            val ctx = step("Prepare discrepant item for concurrent POST /cases") { prepareDiscrepantItem() }
            val request =
                SettlementDataFactory.createCaseRequest(
                    reasonCode = REASON_RACE_TEST,
                    notes = "Concurrent duplicate case creation race",
                )

            val responses =
                step("Release $CASE_RACE_COUNT parallel POST /cases calls on barrier") {
                    runWithBarrier(CASE_RACE_COUNT) { index ->
                        WorkflowApiClient.openCase(
                            batchId = ctx.batchId,
                            itemId = ctx.itemId,
                            actorId = "race-analyst-$index",
                            request = request,
                            expectedStatus = null,
                        )
                    }
                }

            step("Verify exactly 1x 201, 9x 409 DUPLICATE_CASE, and 1 OPEN row in DB") {
                assertCaseRaceOutcome(ctx, responses)
            }
        }

    @Test
    @Story(Stories.KAFKA_STORM)
    @Severity(SeverityLevel.CRITICAL)
    @Description(ConcurrencyDescriptions.DUPLICATE_KAFKA_STORM)
    fun parallelDuplicateKafkaStormDeduplicatesToSingleEventAndExactTotals() =
        SuiteEnvironment.runE2eTest(layer = Layers.CONCURRENCY) {
            val merchant = step("Create isolated merchant") { createMerchant() }
            val sentinelMerchant = step("Create sentinel merchant for clearing watermark") { createMerchant() }
            val batchKey = SettlementDataFactory.uniqueToken("kstorm")
            val paymentRef = SettlementDataFactory.uniqueToken("pay-storm")
            val eventAmount = SettlementDataFactory.defaultAmount(STORM_AMOUNT_UNITS, merchant.currency)
            val ledger =
                SettlementDataFactory.ledgerPostingMessage(
                    merchantId = merchant.id,
                    paymentRef = paymentRef,
                    currency = merchant.currency,
                    amount = eventAmount,
                )
            val clearing =
                SettlementDataFactory.acquirerClearingMessage(
                    merchantId = merchant.id,
                    batchKey = batchKey,
                    paymentRef = paymentRef,
                    currency = merchant.currency,
                    amount = eventAmount,
                )
            val oracle =
                SettleFlowOracle.evaluate(
                    OracleScenarioInput(
                        policy = merchant.toMerchantPolicy(),
                        acquirerEvents = listOf(clearing.toAcquirerLeg()),
                        ledgerPostings = listOf(ledger.toLedgerLeg()),
                    ),
                )

            step("Publish matching ledger posting and await persistence") {
                publishLedgerPosting(ledger)
                SuiteEnvironment.awaitLedgerAmount(paymentRef, eventAmount)
            }

            val targetMetadata =
                step("Release $KAFKA_STORM_COUNT duplicate clearing publishes on barrier") {
                    val metadata = runWithBarrier(KAFKA_STORM_COUNT) { publishClearing(clearing) }
                    withClue("All $KAFKA_STORM_COUNT duplicate Kafka publishes must be acked") {
                        metadata shouldHaveSize KAFKA_STORM_COUNT
                    }
                    metadata
                }

            step("Publish sentinel clearing on same partition and seal batch") {
                publishSentinelAndSealBatch(merchant.id, batchKey, sentinelMerchant, targetMetadata)
            }

            step("Verify deduplicated event count and 1x oracle totals") {
                assertKafkaStormOutcome(batchKey, eventAmount, oracle)
            }
        }

    private suspend fun FixtureScope.publishSentinelAndSealBatch(
        merchantId: String,
        batchKey: String,
        sentinelMerchant: MerchantDto,
        targetMetadata: List<RecordMetadata>,
    ) {
        val sentinelBatchKey = SettlementDataFactory.uniqueToken("kstorm-wm")
        val sentinelRef = SettlementDataFactory.uniqueToken("pay-storm-wm")
        val sentinelMeta =
            publishClearing(
                SettlementDataFactory.acquirerClearingMessage(
                    merchantId = sentinelMerchant.id,
                    batchKey = sentinelBatchKey,
                    paymentRef = sentinelRef,
                    currency = sentinelMerchant.currency,
                    amount = SettlementDataFactory.defaultAmount(SENTINEL_AMOUNT_UNITS, sentinelMerchant.currency),
                ),
            )
        withClue("Sentinel clearing must share partition with all duplicate target publishes") {
            targetMetadata.forAll { meta -> meta.partition() shouldBe sentinelMeta.partition() }
        }
        publishBatchClosed(
            SettlementDataFactory.acquirerBatchClosedMessage(
                merchantId = merchantId,
                batchKey = batchKey,
                expectedEventCount = 1,
            ),
        )
        SuiteEnvironment.awaitAcquirerEventCount(sentinelBatchKey, 1)
    }

    @Test
    @Story(Stories.APPROVE_RACE)
    @Severity(SeverityLevel.CRITICAL)
    @Description(ConcurrencyDescriptions.CONCURRENT_APPROVAL_RACE)
    fun parallelApprovalSerializesToSingleApprovedAuditEntry() =
        SuiteEnvironment.runE2eTest(layer = Layers.CONCURRENCY) {
            val ctx = step("Prepare READY_FOR_APPROVAL batch") { prepareReadyBatch() }
            val approverPrefix = SettlementDataFactory.uniqueToken("approver")
            val callerIds = (0 until APPROVE_RACE_COUNT).map { index -> "$approverPrefix-$index" }

            val responses =
                step("Release $APPROVE_RACE_COUNT parallel POST /approve calls with distinct Idempotency-Keys") {
                    runWithBarrier(APPROVE_RACE_COUNT) { index ->
                        WorkflowApiClient.approveBatch(
                            batchId = ctx.batchId,
                            actorId = callerIds[index],
                            role = ActorRole.FINANCE_APPROVER,
                            idempotencyKey = SettlementDataFactory.idempotencyKey("apr-race-$index"),
                            expectedStatus = null,
                        )
                    }
                }

            step("Verify 1x 200, 7x 409 INVALID_BATCH_STATE, oracle totals, and 1 BATCH_APPROVED audit row") {
                assertApprovalRaceOutcome(ctx, callerIds, responses)
            }
        }

    @Test
    @Story(Stories.APPROVE_RACE)
    @Severity(SeverityLevel.CRITICAL)
    @Description(ConcurrencyDescriptions.CONCURRENT_APPROVAL_RACE)
    fun parallelApprovalWithSameIdempotencyKeyReplaysIdenticalResponse() =
        SuiteEnvironment.runE2eTest(layer = Layers.CONCURRENCY) {
            val ctx = step("Prepare READY_FOR_APPROVAL batch") { prepareReadyBatch() }
            val approverId = SettlementDataFactory.uniqueToken("approver-idem")
            val sharedKey = SettlementDataFactory.idempotencyKey("apr-same")

            val responses =
                step("Release $APPROVE_RACE_COUNT parallel POST /approve calls with identical Idempotency-Key") {
                    runWithBarrier(APPROVE_RACE_COUNT) {
                        WorkflowApiClient.approveBatch(
                            batchId = ctx.batchId,
                            actorId = approverId,
                            role = ActorRole.FINANCE_APPROVER,
                            idempotencyKey = sharedKey,
                            expectedStatus = null,
                        )
                    }
                }

            step("Verify 8x 200 identical replays, APPROVED state, oracle totals, and 1 BATCH_APPROVED audit row") {
                assertSameKeyApprovalRaceOutcome(ctx, approverId, responses)
            }
        }

    private suspend fun assertCaseRaceOutcome(
        ctx: BatchItemContext,
        responses: List<ApiResponse<CaseDto>>,
    ) {
        val created = responses.filter { it.status == HttpStatusCode.Created }
        val conflicts = responses.filter { it.status == HttpStatusCode.Conflict }
        val auditLogs = SuiteEnvironment.queries.listAuditLogs(ctx.batchUuid)
        val trackerCalls = awaitCaseTrackerCallCount(ctx.batchKey, ctx.paymentRef, expectedCount = 1)

        assertSoftly {
            withClue("Total responses received") { responses shouldHaveSize CASE_RACE_COUNT }
            withClue("Expected exactly 1 HTTP 201 response") { created shouldHaveSize 1 }
            withClue("Expected exactly ${CASE_RACE_COUNT - 1} HTTP 409 responses") {
                conflicts shouldHaveSize (CASE_RACE_COUNT - 1)
            }
            conflicts.forAll { resp ->
                assertProblem(resp, HttpStatusCode.Conflict.value, CODE_DUPLICATE_CASE)
            }
            val winner = created.singleOrNull()?.body()
            withClue("Winner 201 case response must be present") { winner.shouldNotBeNull() }
            if (winner != null) {
                withClue("Winner case status must be OPEN") { winner.status shouldBe CaseStatus.OPEN }
                withClue("Winner externalCaseId format") { winner.externalCaseId shouldMatch EXTERNAL_CASE_ID_REGEX }
                withClue("Winner externalCaseUrl must match externalCaseId") {
                    winner.externalCaseUrl shouldEndWith "/cases/${winner.externalCaseId}"
                }
            }
            withClue("DB OPEN discrepancy_case count") {
                SuiteEnvironment.queries.countDiscrepancyCases(ctx.batchUuid, CaseStatus.OPEN.name) shouldBe 1
            }
            withClue("DB total discrepancy_case count") {
                SuiteEnvironment.queries.countDiscrepancyCases(ctx.batchUuid) shouldBe 1
            }
            withClue("Row lock must prevent losing callers from hitting WireMock") { trackerCalls shouldBe 1 }
            withClue("Audit log must record exactly 1 CASE_OPENED event") {
                auditLogs.count { it.eventType == AUDIT_CASE_OPENED } shouldBe 1
            }
        }
    }

    private suspend fun assertKafkaStormOutcome(
        batchKey: String,
        eventAmount: BigDecimal,
        oracle: OracleBatchExpectation,
    ) {
        val db = SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.READY_FOR_APPROVAL)
        val batchId = db.id.toString()
        val batch = BatchesApiClient.getById(batchId).body()
        val items = BatchesApiClient.listItems(batchId).body().items

        assertSoftly {
            withClue("DB acquirer_event count must be deduplicated to 1") {
                SuiteEnvironment.queries.countAcquirerEvents(batchKey) shouldBe 1
            }
            withClue("DB receivedEventCount") { db.receivedEventCount shouldBe 1 }
            withClue("API receivedEventCount") { batch.receivedEventCount shouldBe 1 }
            batch.grossCaptured.shouldEqualDecimalString(eventAmount, "API grossCaptured (1x, not 10x)")
            db.grossCaptured.shouldEqualDecimal(eventAmount, "DB grossCaptured (1x, not 10x)")
            assertBatchMatchesOracle(batch, db, oracle)
            assertItemsMatchOracle(items, oracle)
        }
    }

    private suspend fun assertApprovalRaceOutcome(
        ctx: BatchContext,
        callerIds: List<String>,
        responses: List<ApiResponse<BatchDto>>,
    ) {
        val approvedResponses = responses.filter { it.status == HttpStatusCode.OK }
        val conflictResponses = responses.filter { it.status == HttpStatusCode.Conflict }
        val apiBatch = BatchesApiClient.getById(ctx.batchId).body()
        val items = BatchesApiClient.listItems(ctx.batchId).body().items
        val dbBatch =
            withClue("DB snapshot must exist for batchKey='${ctx.batchKey}'") {
                SuiteEnvironment.queries.findBatchSnapshot(ctx.batchKey).shouldNotBeNull()
            }
        val approveAudits =
            SuiteEnvironment.queries
                .listAuditLogs(ctx.batchUuid)
                .filter { it.eventType == AUDIT_BATCH_APPROVED }

        assertSoftly {
            withClue("Total responses received") { responses shouldHaveSize APPROVE_RACE_COUNT }
            withClue("Expected exactly 1 HTTP 200 response") { approvedResponses shouldHaveSize 1 }
            withClue("Expected exactly ${APPROVE_RACE_COUNT - 1} HTTP 409 responses") {
                conflictResponses shouldHaveSize (APPROVE_RACE_COUNT - 1)
            }
            conflictResponses.forAll { resp ->
                assertProblem(resp, HttpStatusCode.Conflict.value, CODE_INVALID_BATCH_STATE)
            }
            val winnerBatch = approvedResponses.singleOrNull()?.body()
            withClue("Winner 200 batch response must be present") { winnerBatch.shouldNotBeNull() }
            val expectedActor = winnerBatch?.approvedBy
            if (winnerBatch != null) {
                withClue("Winner response status") { winnerBatch.status shouldBe BatchStatus.APPROVED }
                withClue("Winner approvedBy must match one of the racing callers") {
                    winnerBatch.approvedBy.shouldNotBeNull() shouldBeIn callerIds
                }
            }
            assertApprovedBatchAndTotals(apiBatch, dbBatch, items, ctx.oracle, expectedActor)
            withClue("Audit log must contain exactly 1 BATCH_APPROVED entry") { approveAudits shouldHaveSize 1 }
            val auditRow = approveAudits.singleOrNull()
            if (auditRow != null) {
                withClue("BATCH_APPROVED fromStatus") {
                    auditRow.fromStatus shouldBe BatchStatus.READY_FOR_APPROVAL.name
                }
                withClue("BATCH_APPROVED toStatus") {
                    auditRow.toStatus shouldBe BatchStatus.APPROVED.name
                }
                withClue("BATCH_APPROVED actorId") { auditRow.actorId shouldBe expectedActor }
            }
        }
    }

    private suspend fun assertSameKeyApprovalRaceOutcome(
        ctx: BatchContext,
        approverId: String,
        responses: List<ApiResponse<BatchDto>>,
    ) {
        val okResponses = responses.filter { it.status == HttpStatusCode.OK }
        val apiBatch = BatchesApiClient.getById(ctx.batchId).body()
        val items = BatchesApiClient.listItems(ctx.batchId).body().items
        val dbBatch =
            withClue("DB snapshot must exist for batchKey='${ctx.batchKey}'") {
                SuiteEnvironment.queries.findBatchSnapshot(ctx.batchKey).shouldNotBeNull()
            }
        val approveAudits =
            SuiteEnvironment.queries
                .listAuditLogs(ctx.batchUuid)
                .filter { it.eventType == AUDIT_BATCH_APPROVED }

        assertSoftly {
            withClue("Total responses received") { responses shouldHaveSize APPROVE_RACE_COUNT }
            withClue("Expected all $APPROVE_RACE_COUNT same-key retries to return HTTP 200") {
                okResponses shouldHaveSize APPROVE_RACE_COUNT
            }
            val firstBody = okResponses.firstOrNull()?.body()
            withClue("First 200 replay body must be present") { firstBody.shouldNotBeNull() }
            if (firstBody != null) {
                withClue("First replay status") { firstBody.status shouldBe BatchStatus.APPROVED }
                withClue("First replay approvedBy") { firstBody.approvedBy shouldBe approverId }
                okResponses.forAll { resp ->
                    withClue("Idempotent replay body must match first response") { resp.body() shouldBe firstBody }
                }
            }
            assertApprovedBatchAndTotals(apiBatch, dbBatch, items, ctx.oracle, approverId)
            withClue("Audit log must contain exactly 1 BATCH_APPROVED entry") { approveAudits shouldHaveSize 1 }
            val auditRow = approveAudits.singleOrNull()
            if (auditRow != null) {
                withClue("BATCH_APPROVED fromStatus") {
                    auditRow.fromStatus shouldBe BatchStatus.READY_FOR_APPROVAL.name
                }
                withClue("BATCH_APPROVED toStatus") {
                    auditRow.toStatus shouldBe BatchStatus.APPROVED.name
                }
                withClue("BATCH_APPROVED actorId") { auditRow.actorId shouldBe approverId }
            }
        }
    }

    private fun assertApprovedBatchAndTotals(
        apiBatch: BatchDto,
        dbBatch: BatchDbSnapshot,
        items: List<ItemDto>,
        oracle: OracleBatchExpectation,
        expectedApprover: String?,
    ) {
        withClue("API batch status") { apiBatch.status shouldBe BatchStatus.APPROVED }
        withClue("API approvedBy") { apiBatch.approvedBy shouldBe expectedApprover }
        withClue("DB batch status") { dbBatch.status shouldBe BatchStatus.APPROVED.name }
        withClue("DB approvedBy") { dbBatch.approvedBy shouldBe expectedApprover }
        apiBatch.grossCaptured.shouldEqualDecimalString(oracle.totals.grossCaptured, "API grossCaptured")
        apiBatch.totalRefunds.shouldEqualDecimalString(oracle.totals.totalRefunds, "API totalRefunds")
        apiBatch.totalChargebacks.shouldEqualDecimalString(oracle.totals.totalChargebacks, "API totalChargebacks")
        apiBatch.processingFees.shouldEqualDecimalString(oracle.totals.processingFees, "API processingFees")
        apiBatch.rollingReserve.shouldEqualDecimalString(oracle.totals.rollingReserve, "API rollingReserve")
        apiBatch.netPayout.shouldEqualDecimalString(oracle.totals.netPayout, "API netPayout")
        dbBatch.grossCaptured.shouldEqualDecimal(oracle.totals.grossCaptured, "DB grossCaptured")
        dbBatch.totalRefunds.shouldEqualDecimal(oracle.totals.totalRefunds, "DB totalRefunds")
        dbBatch.totalChargebacks.shouldEqualDecimal(oracle.totals.totalChargebacks, "DB totalChargebacks")
        dbBatch.processingFees.shouldEqualDecimal(oracle.totals.processingFees, "DB processingFees")
        dbBatch.rollingReserve.shouldEqualDecimal(oracle.totals.rollingReserve, "DB rollingReserve")
        dbBatch.netPayout.shouldEqualDecimal(oracle.totals.netPayout, "DB netPayout")
        withClue("API payoutDecision") { apiBatch.payoutDecision?.name shouldBe oracle.control.payoutDecision.name }
        withClue("DB payoutDecision") { dbBatch.payoutDecision shouldBe oracle.control.payoutDecision.name }
        assertItemsMatchOracle(items, oracle)
    }

    private suspend fun awaitCaseTrackerCallCount(
        batchKey: String,
        paymentRef: String,
        expectedCount: Int,
    ): Int =
        awaitUntil(
            description = "WireMock call count for batchKey='$batchKey', paymentRef='$paymentRef' == $expectedCount",
            timeout = CALL_JOURNAL_TIMEOUT,
            interval = CALL_JOURNAL_POLL_INTERVAL,
            producer = { WireMockAdminClient.countCaseTrackerCalls(batchKey, paymentRef) },
            predicate = { it == expectedCount },
        )

    private suspend fun FixtureScope.prepareDiscrepantItem(): BatchItemContext {
        val merchant = createMerchant()
        val batchKey = SettlementDataFactory.uniqueToken("crace")
        val paymentRef = SettlementDataFactory.uniqueToken("pay-crace")
        publishClearing(
            SettlementDataFactory.acquirerClearingMessage(
                merchantId = merchant.id,
                batchKey = batchKey,
                paymentRef = paymentRef,
                currency = merchant.currency,
            ),
        )
        publishBatchClosed(
            SettlementDataFactory.acquirerBatchClosedMessage(
                merchantId = merchant.id,
                batchKey = batchKey,
                expectedEventCount = 1,
            ),
        )
        val db = SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.NEEDS_REVIEW)
        val batchId = db.id.toString()
        val items = BatchesApiClient.listItems(batchId, paymentRef = paymentRef).body().items
        items shouldHaveSize 1
        val item = items.singleOrNull().shouldNotBeNull()
        return BatchItemContext(
            batchKey = batchKey,
            batchId = batchId,
            batchUuid = db.id,
            itemId = item.id,
            paymentRef = paymentRef,
        )
    }

    private suspend fun FixtureScope.prepareReadyBatch(): BatchContext {
        val merchant = createMerchant()
        val batchKey = SettlementDataFactory.uniqueToken("arace")
        val paymentRef = SettlementDataFactory.uniqueToken("pay-arace")
        val amount = SettlementDataFactory.defaultAmount(APPROVE_AMOUNT_UNITS, merchant.currency)
        val ledger =
            SettlementDataFactory.ledgerPostingMessage(
                merchantId = merchant.id,
                paymentRef = paymentRef,
                currency = merchant.currency,
                amount = amount,
            )
        val clearing =
            SettlementDataFactory.acquirerClearingMessage(
                merchantId = merchant.id,
                batchKey = batchKey,
                paymentRef = paymentRef,
                currency = merchant.currency,
                amount = amount,
            )
        val oracle =
            SettleFlowOracle.evaluate(
                OracleScenarioInput(
                    policy = merchant.toMerchantPolicy(),
                    acquirerEvents = listOf(clearing.toAcquirerLeg()),
                    ledgerPostings = listOf(ledger.toLedgerLeg()),
                ),
            )
        publishLedgerPosting(ledger)
        SuiteEnvironment.awaitLedgerAmount(paymentRef, amount)
        publishClearing(clearing)
        publishBatchClosed(
            SettlementDataFactory.acquirerBatchClosedMessage(
                merchantId = merchant.id,
                batchKey = batchKey,
                expectedEventCount = 1,
            ),
        )
        val db = SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.READY_FOR_APPROVAL)
        return BatchContext(
            batchKey = batchKey,
            batchId = db.id.toString(),
            batchUuid = db.id,
            oracle = oracle,
        )
    }

    private suspend fun <T> runWithBarrier(
        concurrency: Int,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        block: suspend (index: Int) -> T,
    ): List<T> =
        coroutineScope {
            val gate = CompletableDeferred<Unit>()
            val ready = AtomicInteger(0)
            val allReady = CompletableDeferred<Unit>()
            val jobs =
                (0 until concurrency).map { index ->
                    async(dispatcher) {
                        if (ready.incrementAndGet() == concurrency) {
                            allReady.complete(Unit)
                        }
                        gate.await()
                        block(index)
                    }
                }
            allReady.await()
            gate.complete(Unit)
            jobs.awaitAll()
        }

    private data class BatchItemContext(
        val batchKey: String,
        val batchId: String,
        val batchUuid: UUID,
        val itemId: String,
        val paymentRef: String,
    )

    private data class BatchContext(
        val batchKey: String,
        val batchId: String,
        val batchUuid: UUID,
        val oracle: OracleBatchExpectation,
    )

    companion object {
        private const val CASE_RACE_COUNT = 10
        private const val KAFKA_STORM_COUNT = 10
        private const val APPROVE_RACE_COUNT = 8
        private const val STORM_AMOUNT_UNITS = 250L
        private const val SENTINEL_AMOUNT_UNITS = 10L
        private const val APPROVE_AMOUNT_UNITS = 100L
        private const val REASON_RACE_TEST = "CONCURRENT_DUPLICATE_CHECK"
        private const val CODE_DUPLICATE_CASE = "DUPLICATE_CASE"
        private const val CODE_INVALID_BATCH_STATE = "INVALID_BATCH_STATE"
        private const val AUDIT_CASE_OPENED = "CASE_OPENED"
        private const val AUDIT_BATCH_APPROVED = "BATCH_APPROVED"
        private val EXTERNAL_CASE_ID_REGEX = Regex("^SF-[A-Z0-9]+$")
        private val CALL_JOURNAL_TIMEOUT = 6.seconds
        private val CALL_JOURNAL_POLL_INTERVAL = 100.milliseconds
    }
}
