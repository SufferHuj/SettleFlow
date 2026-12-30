package io.github.sufferhuj.settleflow.suites.faults

import com.fasterxml.jackson.databind.JsonNode
import io.github.sufferhuj.settleflow.clients.BatchesApiClient
import io.github.sufferhuj.settleflow.clients.WireMockAdminClient
import io.github.sufferhuj.settleflow.clients.WorkflowApiClient
import io.github.sufferhuj.settleflow.core.step
import io.github.sufferhuj.settleflow.database.DiscrepancyCaseDbRow
import io.github.sufferhuj.settleflow.messaging.awaitUntil
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.CaseDto
import io.github.sufferhuj.settleflow.models.CaseStatus
import io.github.sufferhuj.settleflow.models.CreateCaseDto
import io.github.sufferhuj.settleflow.suites.allure.Epics
import io.github.sufferhuj.settleflow.suites.allure.Features
import io.github.sufferhuj.settleflow.suites.allure.Layers
import io.github.sufferhuj.settleflow.suites.allure.Owners
import io.github.sufferhuj.settleflow.suites.allure.Stories
import io.github.sufferhuj.settleflow.suites.allure.SuiteTags
import io.github.sufferhuj.settleflow.suites.allure.descriptions.FaultsDescriptions
import io.github.sufferhuj.settleflow.suites.assertions.assertProblem
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.FixtureScope
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.inspectors.forAll
import io.kotest.matchers.collections.shouldBeEmpty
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
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Tag(SuiteTags.FAULTS)
@Epic(Epics.RESILIENCE_CONCURRENCY)
@Feature(Features.CASE_TRACKER_FAULTS)
@Owner(Owners.SETTLEFLOW_QA)
class CaseTrackerFaultsTest {
    @Test
    @Story(Stories.UPSTREAM_ROLLBACK)
    @Severity(SeverityLevel.CRITICAL)
    @Description(FaultsDescriptions.CASE_TRACKER_SUCCESS)
    fun caseTrackerHappyPathSendsExpectedPayloadAndStoresExternalCaseId() =
        SuiteEnvironment.runE2eTest(layer = Layers.FAULTS) {
            val ctx = step("Prepare discrepant item in NEEDS_REVIEW batch") { prepareDiscrepantItem("happy") }
            val analystId = SettlementDataFactory.uniqueToken("analyst")
            val request =
                SettlementDataFactory.createCaseRequest(
                    reasonCode = REASON_ACQUIRER_ONLY,
                    notes = "Happy path external tracker verification",
                )

            val created =
                step("Open discrepancy case via POST /cases") {
                    WorkflowApiClient.openCase(ctx.batchId, ctx.itemId, analystId, request).body()
                }

            step("Verify externalCaseId persistence and WireMock outgoing payload") {
                val listedCases = BatchesApiClient.listCases(ctx.batchId).body()
                val dbCases = SuiteEnvironment.queries.listDiscrepancyCases(ctx.batchUuid)
                val auditLogs = SuiteEnvironment.queries.listAuditLogs(ctx.batchUuid)
                val recordedCount = awaitCaseTrackerCallCount(ctx.batchKey, ctx.paymentRef, expectedCount = 1)
                val recordedPayloads = WireMockAdminClient.findCaseTrackerRequests(ctx.batchKey, ctx.paymentRef)

                assertSoftly {
                    assertExternalCaseIdentity(created)
                    withClue("Created case status must be OPEN") { created.status shouldBe CaseStatus.OPEN }
                    withClue("DB discrepancy_case count") {
                        SuiteEnvironment.queries.countDiscrepancyCases(ctx.batchUuid) shouldBe 1
                    }
                    withClue("DB OPEN discrepancy_case count") {
                        SuiteEnvironment.queries.countDiscrepancyCases(ctx.batchUuid, CaseStatus.OPEN.name) shouldBe 1
                    }
                    assertDbCaseMatches(dbCases, ctx, request.reasonCode, created)
                    assertListedCaseMatches(listedCases, created)
                    withClue("Audit log must record exactly 1 CASE_OPENED event") {
                        auditLogs.count { it.eventType == AUDIT_CASE_OPENED } shouldBe 1
                    }
                    withClue("Scoped WireMock call count") { recordedCount shouldBe 1 }
                    recordedPayloads shouldHaveSize 1
                    val recordedPayload = recordedPayloads.singleOrNull()
                    if (recordedPayload != null) {
                        assertPayloadMatchesRequest(
                            payload = recordedPayload,
                            batchKey = ctx.batchKey,
                            paymentRef = ctx.paymentRef,
                            reasonCode = request.reasonCode,
                            notes = request.notes,
                        )
                    }
                }
            }
        }

    @Test
    @Story(Stories.UPSTREAM_ROLLBACK)
    @Severity(SeverityLevel.CRITICAL)
    @Description(FaultsDescriptions.UPSTREAM_FAILURE_ROLLBACK)
    fun caseTracker502RollsBackDatabaseAndRecoversAfterStubRemoval() =
        SuiteEnvironment.runE2eTest(layer = Layers.FAULTS) {
            verifyFaultRollbackAndRecovery(
                label = "502",
                fault = FaultInjection.HttpError(HttpStatusCode.BadGateway.value, "Simulated 502 Bad Gateway"),
            )
        }

    @Test
    @Story(Stories.UPSTREAM_ROLLBACK)
    @Severity(SeverityLevel.CRITICAL)
    @Description(FaultsDescriptions.UPSTREAM_FAILURE_ROLLBACK)
    fun caseTracker503RollsBackDatabaseAndRecoversAfterStubRemoval() =
        SuiteEnvironment.runE2eTest(layer = Layers.FAULTS) {
            verifyFaultRollbackAndRecovery(
                label = "503",
                fault =
                    FaultInjection.HttpError(
                        HttpStatusCode.ServiceUnavailable.value,
                        "Simulated 503 Service Unavailable",
                    ),
            )
        }

    @Test
    @Story(Stories.UPSTREAM_ROLLBACK)
    @Severity(SeverityLevel.CRITICAL)
    @Description(FaultsDescriptions.UPSTREAM_FAILURE_ROLLBACK)
    fun caseTrackerTimeoutRollsBackDatabaseAndRecoversAfterStubRemoval() =
        SuiteEnvironment.runE2eTest(layer = Layers.FAULTS) {
            verifyFaultRollbackAndRecovery(
                label = "timeout-${CASE_TRACKER_TIMEOUT_DELAY_MS}ms",
                fault = FaultInjection.Delay(CASE_TRACKER_TIMEOUT_DELAY_MS),
            )
        }

    private suspend fun FixtureScope.verifyFaultRollbackAndRecovery(
        label: String,
        fault: FaultInjection,
    ) {
        val ctx = step("Prepare discrepant item for $label fault") { prepareDiscrepantItem(label) }
        val analystId = SettlementDataFactory.uniqueToken("analyst")
        val request =
            SettlementDataFactory.createCaseRequest(
                reasonCode = REASON_ACQUIRER_ONLY,
                notes = "Fault injection verification: $label",
            )

        val stubId =
            step("Register scoped WireMock fault stub ($label)") {
                registerFaultStub(ctx, fault)
            }
        step("Trigger POST /cases under $label fault and verify 502 + DB rollback") {
            verifyFaultRollback(ctx, analystId, request, label)
        }
        step("Remove scoped WireMock fault stub") {
            WireMockAdminClient.deleteStub(stubId)
        }
        step("Retry POST /cases and verify recovery persisted exactly one case") {
            verifyRecoveryAfterFault(ctx, analystId, request)
        }
    }

    private suspend fun FixtureScope.registerFaultStub(
        ctx: DiscrepantBatchContext,
        fault: FaultInjection,
    ): String =
        when (fault) {
            is FaultInjection.HttpError ->
                stubCaseTrackerError(
                    statusCode = fault.statusCode,
                    message = fault.message,
                    batchKey = ctx.batchKey,
                    paymentRef = ctx.paymentRef,
                )
            is FaultInjection.Delay ->
                stubCaseTrackerDelay(
                    delayMs = fault.delayMs,
                    batchKey = ctx.batchKey,
                    paymentRef = ctx.paymentRef,
                )
        }

    private suspend fun verifyFaultRollback(
        ctx: DiscrepantBatchContext,
        analystId: String,
        request: CreateCaseDto,
        label: String,
    ) {
        val faultResponse =
            WorkflowApiClient.openCase(
                batchId = ctx.batchId,
                itemId = ctx.itemId,
                actorId = analystId,
                request = request,
                expectedStatus = null,
            )
        assertProblem(faultResponse, HttpStatusCode.BadGateway.value, CODE_UPSTREAM_UNAVAILABLE)
        val listedCases = BatchesApiClient.listCases(ctx.batchId).body()
        val auditLogs = SuiteEnvironment.queries.listAuditLogs(ctx.batchUuid)
        val callsAfterFault = awaitCaseTrackerCallCount(ctx.batchKey, ctx.paymentRef, expectedCount = 1)
        assertSoftly {
            withClue("PostgreSQL must roll back discrepancy_case row after $label fault") {
                SuiteEnvironment.queries.countDiscrepancyCases(ctx.batchUuid) shouldBe 0
            }
            withClue("GET /cases must be empty after $label rollback") {
                listedCases.shouldBeEmpty()
            }
            withClue("Audit log must contain 0 CASE_OPENED rows after $label rollback") {
                auditLogs.count { it.eventType == AUDIT_CASE_OPENED } shouldBe 0
            }
            withClue("Scoped WireMock call count after fault attempt") {
                callsAfterFault shouldBe 1
            }
        }
    }

    private suspend fun verifyRecoveryAfterFault(
        ctx: DiscrepantBatchContext,
        analystId: String,
        request: CreateCaseDto,
    ) {
        val recovered = WorkflowApiClient.openCase(ctx.batchId, ctx.itemId, analystId, request).body()
        val listedCases = BatchesApiClient.listCases(ctx.batchId).body()
        val dbCases = SuiteEnvironment.queries.listDiscrepancyCases(ctx.batchUuid)
        val auditLogs = SuiteEnvironment.queries.listAuditLogs(ctx.batchUuid)
        val callsAfterRecovery = awaitCaseTrackerCallCount(ctx.batchKey, ctx.paymentRef, expectedCount = 2)
        val recordedPayloads = WireMockAdminClient.findCaseTrackerRequests(ctx.batchKey, ctx.paymentRef)

        assertSoftly {
            assertExternalCaseIdentity(recovered)
            withClue("Recovered case status must be OPEN") { recovered.status shouldBe CaseStatus.OPEN }
            withClue("DB discrepancy_case count after recovery") {
                SuiteEnvironment.queries.countDiscrepancyCases(ctx.batchUuid) shouldBe 1
            }
            withClue("DB OPEN discrepancy_case count after recovery") {
                SuiteEnvironment.queries.countDiscrepancyCases(ctx.batchUuid, CaseStatus.OPEN.name) shouldBe 1
            }
            assertDbCaseMatches(dbCases, ctx, request.reasonCode, recovered)
            assertListedCaseMatches(listedCases, recovered)
            withClue("Audit log must contain exactly 1 CASE_OPENED row after recovery") {
                auditLogs.count { it.eventType == AUDIT_CASE_OPENED } shouldBe 1
            }
            withClue("Scoped WireMock call count must increment cleanly to 2") {
                callsAfterRecovery shouldBe 2
            }
            recordedPayloads shouldHaveSize 2
            recordedPayloads.forAll { payload ->
                assertPayloadMatchesRequest(
                    payload = payload,
                    batchKey = ctx.batchKey,
                    paymentRef = ctx.paymentRef,
                    reasonCode = request.reasonCode,
                    notes = request.notes,
                )
            }
        }
    }

    private fun assertDbCaseMatches(
        dbCases: List<DiscrepancyCaseDbRow>,
        ctx: DiscrepantBatchContext,
        expectedReasonCode: String,
        expectedCase: CaseDto,
    ) {
        withClue("DB discrepancy_case list size") { dbCases shouldHaveSize 1 }
        val dbCase = dbCases.singleOrNull()
        if (dbCase != null) {
            withClue("DB discrepancy_case.itemId") { dbCase.itemId.toString() shouldBe ctx.itemId }
            withClue("DB discrepancy_case.reasonCode") { dbCase.reasonCode shouldBe expectedReasonCode }
            withClue("DB discrepancy_case.status") { dbCase.status shouldBe CaseStatus.OPEN.name }
            withClue("DB discrepancy_case.externalCaseId") {
                dbCase.externalCaseId shouldBe expectedCase.externalCaseId
            }
            withClue("DB discrepancy_case.externalCaseUrl") {
                dbCase.externalCaseUrl shouldBe expectedCase.externalCaseUrl
            }
        }
    }

    private fun assertListedCaseMatches(
        listedCases: List<CaseDto>,
        expectedCase: CaseDto,
    ) {
        withClue("GET /cases list size") { listedCases shouldHaveSize 1 }
        val listedCase = listedCases.singleOrNull()
        if (listedCase != null) {
            withClue("GET /cases status must be OPEN") { listedCase.status shouldBe CaseStatus.OPEN }
            withClue("GET /cases externalCaseId must match POST response") {
                listedCase.externalCaseId shouldBe expectedCase.externalCaseId
            }
            withClue("GET /cases externalCaseUrl must match POST response") {
                listedCase.externalCaseUrl shouldBe expectedCase.externalCaseUrl
            }
        }
    }

    private suspend fun FixtureScope.prepareDiscrepantItem(label: String): DiscrepantBatchContext {
        val merchant = createMerchant()
        val batchKey = SettlementDataFactory.uniqueToken("flt-$label")
        val paymentRef = SettlementDataFactory.uniqueToken("pay-$label")
        val clearing =
            SettlementDataFactory.acquirerClearingMessage(
                merchantId = merchant.id,
                batchKey = batchKey,
                paymentRef = paymentRef,
                currency = merchant.currency,
            )
        publishClearing(clearing)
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
        return DiscrepantBatchContext(
            batchKey = batchKey,
            batchId = batchId,
            batchUuid = db.id,
            itemId = item.id,
            paymentRef = paymentRef,
        )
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

    private fun assertExternalCaseIdentity(caseDto: CaseDto) {
        withClue("externalCaseId must match SF-* format, got '${caseDto.externalCaseId}'") {
            caseDto.externalCaseId shouldMatch EXTERNAL_CASE_ID_REGEX
        }
        withClue("externalCaseUrl must embed the same externalCaseId '${caseDto.externalCaseId}'") {
            caseDto.externalCaseUrl shouldEndWith "/cases/${caseDto.externalCaseId}"
        }
    }

    private fun assertPayloadMatchesRequest(
        payload: JsonNode,
        batchKey: String,
        paymentRef: String,
        reasonCode: String,
        notes: String,
    ) {
        withClue("WireMock payload batchKey") { payload.path("batchKey").asText() shouldBe batchKey }
        withClue("WireMock payload paymentRef") { payload.path("paymentRef").asText() shouldBe paymentRef }
        withClue("WireMock payload reasonCode") { payload.path("reasonCode").asText() shouldBe reasonCode }
        withClue("WireMock payload notes") { payload.path("notes").asText() shouldBe notes }
    }

    private sealed interface FaultInjection {
        data class HttpError(
            val statusCode: Int,
            val message: String,
        ) : FaultInjection

        data class Delay(
            val delayMs: Int,
        ) : FaultInjection
    }

    private data class DiscrepantBatchContext(
        val batchKey: String,
        val batchId: String,
        val batchUuid: UUID,
        val itemId: String,
        val paymentRef: String,
    )

    companion object {
        private const val REASON_ACQUIRER_ONLY = "ACQUIRER_ONLY_INVESTIGATION"
        private const val CODE_UPSTREAM_UNAVAILABLE = "UPSTREAM_UNAVAILABLE"
        private const val AUDIT_CASE_OPENED = "CASE_OPENED"
        private const val CASE_TRACKER_TIMEOUT_DELAY_MS = 4_000
        private val EXTERNAL_CASE_ID_REGEX = Regex("^SF-[A-Z0-9]+$")
        private val CALL_JOURNAL_TIMEOUT = 6.seconds
        private val CALL_JOURNAL_POLL_INTERVAL = 100.milliseconds
    }
}
