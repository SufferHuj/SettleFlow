package io.github.sufferhuj.settleflow.suites.api

import io.github.sufferhuj.settleflow.clients.WorkflowApiClient
import io.github.sufferhuj.settleflow.core.step
import io.github.sufferhuj.settleflow.models.ActorRole
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.EventType
import io.github.sufferhuj.settleflow.suites.allure.Epics
import io.github.sufferhuj.settleflow.suites.allure.Features
import io.github.sufferhuj.settleflow.suites.allure.Layers
import io.github.sufferhuj.settleflow.suites.allure.Owners
import io.github.sufferhuj.settleflow.suites.allure.Stories
import io.github.sufferhuj.settleflow.suites.allure.SuiteTags
import io.github.sufferhuj.settleflow.suites.allure.descriptions.ApiDescriptions
import io.github.sufferhuj.settleflow.suites.api.ApiTestSupport.createHighValueBatchAdjustedBy
import io.github.sufferhuj.settleflow.suites.api.ApiTestSupport.createMatchedReadyBatch
import io.github.sufferhuj.settleflow.suites.api.ApiTestSupport.createNeedsReviewBatch
import io.github.sufferhuj.settleflow.suites.assertions.assertProblem
import io.github.sufferhuj.settleflow.suites.assertions.shouldEqualDecimalString
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.inspectors.forAll
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.qameta.allure.Description
import io.qameta.allure.Epic
import io.qameta.allure.Feature
import io.qameta.allure.Owner
import io.qameta.allure.Severity
import io.qameta.allure.SeverityLevel
import io.qameta.allure.Story
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.UUID

@Epic(Epics.API_AND_GOVERNANCE)
@Owner(Owners.SETTLEFLOW_QA)
@Tag(SuiteTags.API)
class BatchGovernanceApiTest {
    @Test
    @DisplayName("POST /approve enforces FINANCE_APPROVER role and required actor/idempotency headers")
    @Feature(Features.RBAC_AND_DUAL_CONTROL)
    @Story(Stories.ROLE_ENFORCEMENT)
    @Severity(SeverityLevel.CRITICAL)
    @Description(ApiDescriptions.RBAC_AND_DUAL_CONTROL)
    fun approveRejectsFinanceAnalystAndInvalidHeaders() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val (_, batch) = step("Prepare READY_FOR_APPROVAL batch") { createMatchedReadyBatch() }
            val key = SettlementDataFactory.idempotencyKey("rbac")

            step("Reject FINANCE_ANALYST role with 403 FORBIDDEN") {
                val resp =
                    WorkflowApiClient.approveBatch(
                        batchId = batch.id,
                        actorId = ANALYST_ID,
                        role = ActorRole.FINANCE_ANALYST,
                        idempotencyKey = key,
                        expectedStatus = null,
                    )
                assertProblem(resp, HTTP_FORBIDDEN, "FORBIDDEN")
            }

            step("Reject missing or invalid headers with 400 VALIDATION_ERROR") {
                val invalidHeaders =
                    listOf(
                        Triple(null, ActorRole.FINANCE_APPROVER.name, key),
                        Triple(APPROVER_ID, null, key),
                        Triple(APPROVER_ID, "SUPER_ADMIN", key),
                        Triple(APPROVER_ID, ActorRole.FINANCE_APPROVER.name, null),
                    )
                invalidHeaders.forAll { (actorId, role, idemKey) ->
                    val resp =
                        WorkflowApiClient.approveBatchWithHeaders(
                            batchId = batch.id,
                            actorId = actorId,
                            role = role,
                            idempotencyKey = idemKey,
                            expectedStatus = null,
                        )
                    assertProblem(resp, HTTP_BAD_REQUEST, "VALIDATION_ERROR")
                }
            }

            step("Confirm batch remains READY_FOR_APPROVAL in DB") {
                val db =
                    withClue("Expected DB snapshot for batch '${batch.batchKey}'") {
                        SuiteEnvironment.queries.findBatchSnapshot(batch.batchKey).shouldNotBeNull()
                    }
                withClue("Batch status must remain READY_FOR_APPROVAL") {
                    db.status shouldBe BatchStatus.READY_FOR_APPROVAL.name
                }
            }
        }

    @Test
    @DisplayName("High-value batch adjusted by analyst-1 rejects self-approval and accepts approver-2")
    @Feature(Features.RBAC_AND_DUAL_CONTROL)
    @Story(Stories.DUAL_CONTROL_SELF_APPROVAL)
    @Severity(SeverityLevel.BLOCKER)
    @Description(ApiDescriptions.RBAC_AND_DUAL_CONTROL)
    fun highValueBatchEnforcesDualControlFourEyes() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val (_, batch) =
                step("Create high-value batch adjusted by analyst-1") {
                    createHighValueBatchAdjustedBy(
                        adjusterId = ANALYST_ID,
                        clearingAmount = BigDecimal("1000.00"),
                        ledgerAmount = BigDecimal("950.00"),
                        highValueThreshold = BigDecimal("500.00"),
                    )
                }

            step("Reject analyst-1 self-approval even with FINANCE_APPROVER role") {
                val selfApproveResp =
                    WorkflowApiClient.approveBatch(
                        batchId = batch.id,
                        actorId = ANALYST_ID,
                        role = ActorRole.FINANCE_APPROVER,
                        idempotencyKey = SettlementDataFactory.idempotencyKey("self"),
                        expectedStatus = null,
                    )
                assertProblem(selfApproveResp, HTTP_FORBIDDEN, "DUAL_CONTROL_VIOLATION")
            }

            step("Allow distinct approver-2 to approve batch") {
                val approved =
                    WorkflowApiClient
                        .approveBatch(
                            batchId = batch.id,
                            actorId = SECOND_APPROVER_ID,
                            role = ActorRole.FINANCE_APPROVER,
                            idempotencyKey = SettlementDataFactory.idempotencyKey("four-eyes"),
                        ).body()
                val db =
                    withClue("Expected DB snapshot for batch '${batch.batchKey}'") {
                        SuiteEnvironment.queries.findBatchSnapshot(batch.batchKey).shouldNotBeNull()
                    }
                assertSoftly {
                    withClue("approved.status") { approved.status shouldBe BatchStatus.APPROVED }
                    withClue("approved.approvedBy") { approved.approvedBy shouldBe SECOND_APPROVER_ID }
                    withClue("db.status") { db.status shouldBe BatchStatus.APPROVED.name }
                    withClue("db.lastAdjustedBy") { db.lastAdjustedBy shouldBe ANALYST_ID }
                    withClue("db.approvedBy") { db.approvedBy shouldBe SECOND_APPROVER_ID }
                }
            }
        }

    @Test
    @DisplayName("Batch with abs(netPayout) equal to highValueThreshold allows adjuster self-approval")
    @Feature(Features.RBAC_AND_DUAL_CONTROL)
    @Story(Stories.DUAL_CONTROL_SELF_APPROVAL)
    @Severity(SeverityLevel.CRITICAL)
    @Description(ApiDescriptions.RBAC_AND_DUAL_CONTROL)
    fun highValueBatchAtExactThresholdAllowsSelfApproval() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val threshold = BigDecimal("500.00")
            val (_, batch) =
                step("Create adjusted batch with netPayout equal to highValueThreshold") {
                    createHighValueBatchAdjustedBy(
                        adjusterId = ANALYST_ID,
                        clearingAmount = threshold,
                        ledgerAmount = BigDecimal("450.00"),
                        highValueThreshold = threshold,
                    )
                }

            step("Allow adjuster with FINANCE_APPROVER role to self-approve at exact threshold") {
                batch.netPayout.shouldEqualDecimalString(threshold, "batch.netPayout")
                val approved =
                    WorkflowApiClient
                        .approveBatch(
                            batchId = batch.id,
                            actorId = ANALYST_ID,
                            role = ActorRole.FINANCE_APPROVER,
                            idempotencyKey = SettlementDataFactory.idempotencyKey("exact-threshold"),
                        ).body()
                val db =
                    withClue("Expected DB snapshot for batch '${batch.batchKey}'") {
                        SuiteEnvironment.queries.findBatchSnapshot(batch.batchKey).shouldNotBeNull()
                    }
                assertSoftly {
                    withClue("approved.status") { approved.status shouldBe BatchStatus.APPROVED }
                    withClue("approved.approvedBy") { approved.approvedBy shouldBe ANALYST_ID }
                    withClue("db.status") { db.status shouldBe BatchStatus.APPROVED.name }
                    withClue("db.lastAdjustedBy") { db.lastAdjustedBy shouldBe ANALYST_ID }
                    withClue("db.approvedBy") { db.approvedBy shouldBe ANALYST_ID }
                }
            }
        }

    @Test
    @DisplayName("Negative netPayout with abs > highValueThreshold enforces dual control")
    @Feature(Features.RBAC_AND_DUAL_CONTROL)
    @Story(Stories.DUAL_CONTROL_SELF_APPROVAL)
    @Severity(SeverityLevel.CRITICAL)
    @Description(ApiDescriptions.RBAC_AND_DUAL_CONTROL)
    fun negativeNetPayoutAboveThresholdEnforcesDualControl() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val (_, batch) =
                step("Create refund batch with netPayout=-600.00 adjusted by analyst-1") {
                    createHighValueBatchAdjustedBy(
                        adjusterId = ANALYST_ID,
                        clearingAmount = BigDecimal("600.00"),
                        ledgerAmount = BigDecimal("550.00"),
                        highValueThreshold = BigDecimal("500.00"),
                        eventType = EventType.REFUND,
                    )
                }

            step("Reject analyst-1 self-approval on negative high-value netPayout") {
                batch.netPayout.shouldEqualDecimalString(BigDecimal("-600.00"), "batch.netPayout")
                val selfApproveResp =
                    WorkflowApiClient.approveBatch(
                        batchId = batch.id,
                        actorId = ANALYST_ID,
                        role = ActorRole.FINANCE_APPROVER,
                        idempotencyKey = SettlementDataFactory.idempotencyKey("neg-self"),
                        expectedStatus = null,
                    )
                assertProblem(selfApproveResp, HTTP_FORBIDDEN, "DUAL_CONTROL_VIOLATION")
            }

            step("Allow distinct approver-2 to approve negative high-value batch") {
                val approved =
                    WorkflowApiClient
                        .approveBatch(
                            batchId = batch.id,
                            actorId = SECOND_APPROVER_ID,
                            role = ActorRole.FINANCE_APPROVER,
                            idempotencyKey = SettlementDataFactory.idempotencyKey("neg-four-eyes"),
                        ).body()
                val db =
                    withClue("Expected DB snapshot for batch '${batch.batchKey}'") {
                        SuiteEnvironment.queries.findBatchSnapshot(batch.batchKey).shouldNotBeNull()
                    }
                assertSoftly {
                    withClue("approved.status") { approved.status shouldBe BatchStatus.APPROVED }
                    withClue("approved.approvedBy") { approved.approvedBy shouldBe SECOND_APPROVER_ID }
                    withClue("db.status") { db.status shouldBe BatchStatus.APPROVED.name }
                    withClue("db.lastAdjustedBy") { db.lastAdjustedBy shouldBe ANALYST_ID }
                    withClue("db.approvedBy") { db.approvedBy shouldBe SECOND_APPROVER_ID }
                }
            }
        }

    @Test
    @DisplayName("Idempotency-Key replays identical approval without duplicate audit log and rejects conflicts")
    @Feature(Features.IDEMPOTENCY)
    @Story(Stories.IDEMPOTENCY_REPLAY)
    @Severity(SeverityLevel.CRITICAL)
    @Description(ApiDescriptions.IDEMPOTENCY_AND_ERRORS)
    fun approveIdempotencyReplayAndConflict() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val (_, batch) = step("Prepare READY_FOR_APPROVAL batch") { createMatchedReadyBatch() }
            val batchUuid = UUID.fromString(batch.id)
            val idempotencyKey = SettlementDataFactory.idempotencyKey("approve")

            val first =
                step("Approve batch with fresh Idempotency-Key") {
                    WorkflowApiClient.approveBatch(
                        batchId = batch.id,
                        actorId = APPROVER_ID,
                        role = ActorRole.FINANCE_APPROVER,
                        idempotencyKey = idempotencyKey,
                    )
                }

            val replay =
                step("Replay approval with identical key, actor, and role") {
                    WorkflowApiClient.approveBatch(
                        batchId = batch.id,
                        actorId = APPROVER_ID,
                        role = ActorRole.FINANCE_APPROVER,
                        idempotencyKey = idempotencyKey,
                    )
                }

            step("Verify replay identity and single BATCH_APPROVED audit log entry") {
                val approvedAudits =
                    SuiteEnvironment.queries
                        .listAuditLogs(batchUuid)
                        .count { it.eventType == "BATCH_APPROVED" }
                assertSoftly {
                    withClue("replay HTTP status") { replay.status.value shouldBe HTTP_OK }
                    withClue("replay DTO must match first response") { replay.body() shouldBe first.body() }
                    withClue("replay rawBody must match first response") { replay.rawBody shouldBe first.rawBody }
                    withClue("BATCH_APPROVED audit count must stay 1") { approvedAudits shouldBe 1 }
                }
            }

            step("Reject key reuse with different actorId (409) and different role (403 RBAC precedes idempotency)") {
                val diffActorResp =
                    WorkflowApiClient.approveBatch(
                        batchId = batch.id,
                        actorId = SECOND_APPROVER_ID,
                        role = ActorRole.FINANCE_APPROVER,
                        idempotencyKey = idempotencyKey,
                        expectedStatus = null,
                    )
                assertProblem(diffActorResp, HTTP_CONFLICT, "IDEMPOTENCY_CONFLICT")

                val diffRoleResp =
                    WorkflowApiClient.approveBatch(
                        batchId = batch.id,
                        actorId = APPROVER_ID,
                        role = ActorRole.FINANCE_ANALYST,
                        idempotencyKey = idempotencyKey,
                        expectedStatus = null,
                    )
                assertProblem(diffRoleResp, HTTP_FORBIDDEN, "FORBIDDEN")
            }
        }

    @Test
    @DisplayName("POST /settle on unapproved READY_FOR_APPROVAL batch returns 409 INVALID_BATCH_STATE")
    @Feature(Features.RBAC_AND_DUAL_CONTROL)
    @Story(Stories.NEGATIVE_ERRORS)
    @Severity(SeverityLevel.NORMAL)
    @Description(ApiDescriptions.IDEMPOTENCY_AND_ERRORS)
    fun settleUnapprovedBatchReturns409Conflict() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val (_, batch) = step("Prepare READY_FOR_APPROVAL batch") { createMatchedReadyBatch() }
            val resp =
                step("Attempt to settle unapproved batch") {
                    WorkflowApiClient.settleBatch(
                        batchId = batch.id,
                        actorId = APPROVER_ID,
                        role = ActorRole.FINANCE_APPROVER,
                        expectedStatus = null,
                    )
                }
            step("Verify 409 INVALID_BATCH_STATE and unchanged DB status") {
                assertProblem(resp, HTTP_CONFLICT, "INVALID_BATCH_STATE")
                val db =
                    withClue("Expected DB snapshot for batch '${batch.batchKey}'") {
                        SuiteEnvironment.queries.findBatchSnapshot(batch.batchKey).shouldNotBeNull()
                    }
                withClue("Batch must stay READY_FOR_APPROVAL after failed settle") {
                    db.status shouldBe BatchStatus.READY_FOR_APPROVAL.name
                }
            }
        }

    @Test
    @DisplayName("POST /settle enforces FINANCE_APPROVER role and required actor headers")
    @Feature(Features.RBAC_AND_DUAL_CONTROL)
    @Story(Stories.ROLE_ENFORCEMENT)
    @Severity(SeverityLevel.CRITICAL)
    @Description(ApiDescriptions.RBAC_AND_DUAL_CONTROL)
    fun settleRejectsFinanceAnalystAndInvalidHeaders() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val (_, batch) = step("Prepare READY_FOR_APPROVAL batch") { createMatchedReadyBatch() }

            step("Reject FINANCE_ANALYST role with 403 FORBIDDEN") {
                val resp =
                    WorkflowApiClient.settleBatch(
                        batchId = batch.id,
                        actorId = ANALYST_ID,
                        role = ActorRole.FINANCE_ANALYST,
                        expectedStatus = null,
                    )
                assertProblem(resp, HTTP_FORBIDDEN, "FORBIDDEN")
            }

            step("Reject missing or invalid headers with 400 VALIDATION_ERROR") {
                val invalidHeaders =
                    listOf(
                        null to ActorRole.FINANCE_APPROVER.name,
                        APPROVER_ID to null,
                        APPROVER_ID to "SUPER_ADMIN",
                    )
                invalidHeaders.forAll { (actorId, role) ->
                    val resp =
                        WorkflowApiClient.settleBatchWithHeaders(
                            batchId = batch.id,
                            actorId = actorId,
                            role = role,
                            expectedStatus = null,
                        )
                    assertProblem(resp, HTTP_BAD_REQUEST, "VALIDATION_ERROR")
                }
            }
        }

    @Test
    @DisplayName("POST /approve rejects NEEDS_REVIEW batch (409) and unknown batchId (404)")
    @Feature(Features.RBAC_AND_DUAL_CONTROL)
    @Story(Stories.NEGATIVE_ERRORS)
    @Severity(SeverityLevel.NORMAL)
    @Description(ApiDescriptions.IDEMPOTENCY_AND_ERRORS)
    fun approveNeedsReviewReturns409AndUnknownBatchReturns404() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val (_, reviewBatch) = step("Prepare NEEDS_REVIEW batch") { createNeedsReviewBatch() }

            step("Reject approving NEEDS_REVIEW batch with 409 INVALID_BATCH_STATE") {
                val resp =
                    WorkflowApiClient.approveBatch(
                        batchId = reviewBatch.id,
                        actorId = APPROVER_ID,
                        role = ActorRole.FINANCE_APPROVER,
                        idempotencyKey = SettlementDataFactory.idempotencyKey("review-approve"),
                        expectedStatus = null,
                    )
                assertProblem(resp, HTTP_CONFLICT, "INVALID_BATCH_STATE")
                val db =
                    withClue("Expected DB snapshot for batch '${reviewBatch.batchKey}'") {
                        SuiteEnvironment.queries.findBatchSnapshot(reviewBatch.batchKey).shouldNotBeNull()
                    }
                withClue("Batch must remain NEEDS_REVIEW after rejected approve") {
                    db.status shouldBe BatchStatus.NEEDS_REVIEW.name
                }
            }

            step("Reject approving unknown batchId with 404 BATCH_NOT_FOUND") {
                val resp =
                    WorkflowApiClient.approveBatch(
                        batchId = UUID.randomUUID().toString(),
                        actorId = APPROVER_ID,
                        role = ActorRole.FINANCE_APPROVER,
                        idempotencyKey = SettlementDataFactory.idempotencyKey("unknown-approve"),
                        expectedStatus = null,
                    )
                assertProblem(resp, HTTP_NOT_FOUND, "BATCH_NOT_FOUND")
            }
        }

    private companion object {
        private const val HTTP_OK = 200
        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_CONFLICT = 409
        private const val ANALYST_ID = "analyst-1"
        private const val APPROVER_ID = "approver-1"
        private const val SECOND_APPROVER_ID = "approver-2"
    }
}
