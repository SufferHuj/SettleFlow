package io.github.sufferhuj.settleflow.suites.api

import io.github.sufferhuj.settleflow.clients.BatchesApiClient
import io.github.sufferhuj.settleflow.clients.ExportsApiClient
import io.github.sufferhuj.settleflow.clients.MerchantsApiClient
import io.github.sufferhuj.settleflow.clients.OpenApiContractValidator
import io.github.sufferhuj.settleflow.clients.WorkflowApiClient
import io.github.sufferhuj.settleflow.core.JsonMapper
import io.github.sufferhuj.settleflow.core.step
import io.github.sufferhuj.settleflow.models.ActorRole
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.MatchStatus
import io.github.sufferhuj.settleflow.models.ResolutionAction
import io.github.sufferhuj.settleflow.suites.allure.Epics
import io.github.sufferhuj.settleflow.suites.allure.Features
import io.github.sufferhuj.settleflow.suites.allure.Layers
import io.github.sufferhuj.settleflow.suites.allure.Owners
import io.github.sufferhuj.settleflow.suites.allure.Stories
import io.github.sufferhuj.settleflow.suites.allure.SuiteTags
import io.github.sufferhuj.settleflow.suites.allure.descriptions.ApiDescriptions
import io.github.sufferhuj.settleflow.suites.api.ApiTestSupport.createMatchedReadyBatch
import io.github.sufferhuj.settleflow.suites.api.ApiTestSupport.createNeedsReviewBatch
import io.github.sufferhuj.settleflow.suites.assertions.assertProblem
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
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
import java.util.UUID

@Epic(Epics.API_AND_GOVERNANCE)
@Owner(Owners.SETTLEFLOW_QA)
@Tag(SuiteTags.API)
class OpenApiContractTest {
    @Test
    @DisplayName("Merchant and batch CRUD HTTP exchanges conform to OpenAPI 3.0.3 contract")
    @Feature(Features.OPENAPI_CONTRACT)
    @Story(Stories.SCHEMA_CONFORMANCE)
    @Severity(SeverityLevel.CRITICAL)
    @Description(ApiDescriptions.OPENAPI_CONTRACT)
    fun merchantAndBatchCrudExchangesMatchOpenApiSchema() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val validator = step("Load cached OpenAPI validator") { SuiteEnvironment.openApiValidator() }
            val merchantReq = SettlementDataFactory.merchantRequest()

            val createMerchantResp =
                step("Validate POST /api/v1/merchants (201) exchange") {
                    val resp = MerchantsApiClient.create(merchantReq)
                    val merchantId = resp.body().id
                    onCleanup {
                        val cleanupResp = MerchantsApiClient.delete(merchantId, expectedStatus = null)
                        withClue("Cleanup DELETE /api/v1/merchants/$merchantId must return 204 or 404") {
                            CLEANUP_STATUSES shouldContain cleanupResp.status.value
                        }
                    }
                    validator.assertExchangeValid(
                        method = "POST",
                        path = "/api/v1/merchants",
                        response = resp,
                        requestContentType = "application/json",
                        requestBody = JsonMapper.shared.writeValueAsString(merchantReq),
                    )
                    resp
                }
            val createdMerchantId = createMerchantResp.body().id

            step("Validate GET merchants list and GET by id exchanges") {
                val listResp = MerchantsApiClient.list(page = 1, pageSize = CONTRACT_PAGE_SIZE)
                validator.assertExchangeValid("GET", "/api/v1/merchants?page=1&pageSize=$CONTRACT_PAGE_SIZE", listResp)
                val getResp = MerchantsApiClient.getById(createdMerchantId)
                validator.assertExchangeValid("GET", "/api/v1/merchants/$createdMerchantId", getResp)
            }

            val (batchMerchant, batch) =
                step("Create isolated merchant and READY_FOR_APPROVAL batch") { createMatchedReadyBatch() }

            step("Validate batch list, get, delete, and merchant delete exchanges") {
                val batchListResp =
                    BatchesApiClient.list(
                        merchantId = batchMerchant.id,
                        status = BatchStatus.READY_FOR_APPROVAL,
                        page = 1,
                        pageSize = CONTRACT_PAGE_SIZE,
                    )
                validator.assertExchangeValid(
                    method = "GET",
                    path =
                        "/api/v1/batches?merchantId=${batchMerchant.id}" +
                            "&status=READY_FOR_APPROVAL&page=1&pageSize=$CONTRACT_PAGE_SIZE",
                    response = batchListResp,
                )
                val batchGetResp = BatchesApiClient.getById(batch.id)
                validator.assertExchangeValid("GET", "/api/v1/batches/${batch.id}", batchGetResp)

                val batchDeleteResp = BatchesApiClient.delete(batch.id)
                validator.assertExchangeValid("DELETE", "/api/v1/batches/${batch.id}", batchDeleteResp)

                val merchantDeleteResp = MerchantsApiClient.delete(createdMerchantId)
                validator.assertExchangeValid("DELETE", "/api/v1/merchants/$createdMerchantId", merchantDeleteResp)
            }
        }

    @Test
    @DisplayName("Item, case, resolve, approve (200/403/409), and settle exchanges conform to OpenAPI 3.0.3")
    @Feature(Features.OPENAPI_CONTRACT)
    @Story(Stories.SCHEMA_CONFORMANCE)
    @Severity(SeverityLevel.CRITICAL)
    @Description(ApiDescriptions.OPENAPI_CONTRACT)
    fun workflowAndItemExchangesMatchOpenApiSchema() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val validator = step("Load cached OpenAPI validator") { SuiteEnvironment.openApiValidator() }
            val (_, batch) = step("Create isolated NEEDS_REVIEW batch") { createNeedsReviewBatch() }

            val item =
                step("Validate GET items (filtered) and GET item detail exchanges") {
                    validateItemReadExchanges(validator, batch.id)
                }

            step("Validate POST cases (201) and GET cases (200) exchanges") {
                validateCaseExchanges(validator, batch.id, item.id)
            }

            step("Validate approve 409, resolve 200, approve 403/200, and settle 200 exchanges") {
                validateApproveError(validator, batch.id, APPROVER_ID, ActorRole.FINANCE_APPROVER, HTTP_CONFLICT)
                validateResolveExchange(validator, batch.id, item.id)
                validateApproveError(validator, batch.id, ANALYST_ID, ActorRole.FINANCE_ANALYST, HTTP_FORBIDDEN)
                validateApproveAndSettleExchanges(validator, batch.id)
            }
        }

    @Test
    @DisplayName("Negative 400 and 404 API responses conform to OpenAPI 3.0.3 ErrorResponse schema")
    @Feature(Features.OPENAPI_CONTRACT)
    @Story(Stories.SCHEMA_CONFORMANCE)
    @Severity(SeverityLevel.NORMAL)
    @Description(ApiDescriptions.OPENAPI_CONTRACT)
    fun negativeErrorResponsesMatchOpenApiSchema() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val validator = step("Load cached OpenAPI validator") { SuiteEnvironment.openApiValidator() }
            val unknownId = UUID.randomUUID().toString()
            val unknownItemId = UUID.randomUUID().toString()

            step("Validate 400 VALIDATION_ERROR responses against OpenAPI schema") {
                val badMerchantPage =
                    MerchantsApiClient.list(page = 0, pageSize = CONTRACT_PAGE_SIZE, expectedStatus = null)
                assertProblem(badMerchantPage, HTTP_BAD_REQUEST, "VALIDATION_ERROR")
                validator.assertResponseValid(
                    "GET",
                    "/api/v1/merchants?page=0&pageSize=$CONTRACT_PAGE_SIZE",
                    badMerchantPage,
                )

                val badBatchPage =
                    BatchesApiClient.list(page = 1, pageSize = OVER_MAX_PAGE_SIZE, expectedStatus = null)
                assertProblem(badBatchPage, HTTP_BAD_REQUEST, "VALIDATION_ERROR")
                validator.assertResponseValid(
                    "GET",
                    "/api/v1/batches?page=1&pageSize=$OVER_MAX_PAGE_SIZE",
                    badBatchPage,
                )

                val badUuid = MerchantsApiClient.getById("not-a-uuid", expectedStatus = null)
                assertProblem(badUuid, HTTP_BAD_REQUEST, "VALIDATION_ERROR")
                validator.assertResponseValid("GET", "/api/v1/merchants/not-a-uuid", badUuid)
            }

            step("Validate 404 NOT_FOUND responses against OpenAPI schema") {
                val missingMerchant = MerchantsApiClient.getById(unknownId, expectedStatus = null)
                assertProblem(missingMerchant, HTTP_NOT_FOUND, "MERCHANT_NOT_FOUND")
                validator.assertResponseValid("GET", "/api/v1/merchants/$unknownId", missingMerchant)

                val missingBatch = BatchesApiClient.getById(unknownId, expectedStatus = null)
                assertProblem(missingBatch, HTTP_NOT_FOUND, "BATCH_NOT_FOUND")
                validator.assertResponseValid("GET", "/api/v1/batches/$unknownId", missingBatch)

                val missingItem = BatchesApiClient.getItem(unknownId, unknownItemId, expectedStatus = null)
                assertProblem(missingItem, HTTP_NOT_FOUND, "ITEM_NOT_FOUND")
                validator.assertResponseValid("GET", "/api/v1/batches/$unknownId/items/$unknownItemId", missingItem)

                val missingExport = ExportsApiClient.getExportJob(unknownId, expectedStatus = null)
                assertProblem(missingExport, HTTP_NOT_FOUND, "EXPORT_NOT_FOUND")
                validator.assertResponseValid("GET", "/api/v1/exports/$unknownId", missingExport)
            }
        }

    private suspend fun validateItemReadExchanges(
        validator: OpenApiContractValidator,
        batchId: String,
    ) = BatchesApiClient
        .listItems(batchId, page = 1, pageSize = CONTRACT_PAGE_SIZE)
        .let { listResp ->
            validator.assertExchangeValid(
                method = "GET",
                path = "/api/v1/batches/$batchId/items?page=1&pageSize=$CONTRACT_PAGE_SIZE",
                response = listResp,
            )
            val item =
                withClue("Expected 1 item in NEEDS_REVIEW batch '$batchId'") {
                    listResp
                        .body()
                        .items
                        .singleOrNull()
                        .shouldNotBeNull()
                }
            val filteredResp =
                BatchesApiClient.listItems(
                    batchId = batchId,
                    matchStatus = MatchStatus.ACQUIRER_ONLY,
                    paymentRef = item.paymentRef,
                    page = 1,
                    pageSize = CONTRACT_PAGE_SIZE,
                )
            validator.assertExchangeValid(
                method = "GET",
                path =
                    "/api/v1/batches/$batchId/items?matchStatus=ACQUIRER_ONLY" +
                        "&paymentRef=${item.paymentRef}&page=1&pageSize=$CONTRACT_PAGE_SIZE",
                response = filteredResp,
            )
            val detailResp = BatchesApiClient.getItem(batchId, item.id)
            validator.assertExchangeValid("GET", "/api/v1/batches/$batchId/items/${item.id}", detailResp)
            item
        }

    private suspend fun validateCaseExchanges(
        validator: OpenApiContractValidator,
        batchId: String,
        itemId: String,
    ) {
        val caseReq = SettlementDataFactory.createCaseRequest()
        val createCaseResp = WorkflowApiClient.openCase(batchId, itemId, ANALYST_ID, caseReq)
        validator.assertExchangeValid(
            method = "POST",
            path = "/api/v1/batches/$batchId/items/$itemId/cases",
            response = createCaseResp,
            requestHeaders = mapOf("X-Actor-Id" to ANALYST_ID),
            requestContentType = "application/json",
            requestBody = JsonMapper.shared.writeValueAsString(caseReq),
        )
        val listCasesResp = BatchesApiClient.listCases(batchId)
        validator.assertExchangeValid("GET", "/api/v1/batches/$batchId/cases", listCasesResp)
    }

    private suspend fun validateApproveError(
        validator: OpenApiContractValidator,
        batchId: String,
        actorId: String,
        role: ActorRole,
        expectedStatus: Int,
    ) {
        val expectedCode = if (expectedStatus == HTTP_FORBIDDEN) "FORBIDDEN" else "INVALID_BATCH_STATE"
        val idempotencyKey = SettlementDataFactory.idempotencyKey("contract-$expectedStatus")
        val response =
            WorkflowApiClient.approveBatch(
                batchId = batchId,
                actorId = actorId,
                role = role,
                idempotencyKey = idempotencyKey,
                expectedStatus = null,
            )
        assertProblem(response, expectedStatus, expectedCode)
        validator.assertExchangeValid(
            method = "POST",
            path = "/api/v1/batches/$batchId/approve",
            response = response,
            requestHeaders = approveHeaders(actorId, role, idempotencyKey),
        )
    }

    private suspend fun validateResolveExchange(
        validator: OpenApiContractValidator,
        batchId: String,
        itemId: String,
    ) {
        val resolveReq =
            SettlementDataFactory.resolveItemRequest(
                action = ResolutionAction.ADJUST,
                adjustedAmount = CONTRACT_ADJUST_AMOUNT,
                notes = "Contract verification adjustment",
            )
        val resolveResp =
            WorkflowApiClient.resolveItem(batchId, itemId, ANALYST_ID, ActorRole.FINANCE_ANALYST, resolveReq)
        validator.assertExchangeValid(
            method = "POST",
            path = "/api/v1/batches/$batchId/items/$itemId/resolve",
            response = resolveResp,
            requestHeaders = actorHeaders(ANALYST_ID, ActorRole.FINANCE_ANALYST),
            requestContentType = "application/json",
            requestBody = JsonMapper.shared.writeValueAsString(resolveReq),
        )
    }

    private suspend fun validateApproveAndSettleExchanges(
        validator: OpenApiContractValidator,
        batchId: String,
    ) {
        val approveKey = SettlementDataFactory.idempotencyKey("contract-200")
        val approveResp =
            WorkflowApiClient.approveBatch(batchId, APPROVER_ID, ActorRole.FINANCE_APPROVER, approveKey)
        validator.assertExchangeValid(
            method = "POST",
            path = "/api/v1/batches/$batchId/approve",
            response = approveResp,
            requestHeaders = approveHeaders(APPROVER_ID, ActorRole.FINANCE_APPROVER, approveKey),
        )

        val settleResp = WorkflowApiClient.settleBatch(batchId, APPROVER_ID, ActorRole.FINANCE_APPROVER)
        validator.assertExchangeValid(
            method = "POST",
            path = "/api/v1/batches/$batchId/settle",
            response = settleResp,
            requestHeaders = actorHeaders(APPROVER_ID, ActorRole.FINANCE_APPROVER),
        )
    }

    private fun actorHeaders(
        actorId: String,
        role: ActorRole,
    ): Map<String, String> = mapOf("X-Actor-Id" to actorId, "X-Actor-Role" to role.name)

    private fun approveHeaders(
        actorId: String,
        role: ActorRole,
        idempotencyKey: String,
    ): Map<String, String> = actorHeaders(actorId, role) + ("Idempotency-Key" to idempotencyKey)

    private companion object {
        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_CONFLICT = 409
        private const val HTTP_NO_CONTENT = 204
        private const val CONTRACT_PAGE_SIZE = 10
        private const val OVER_MAX_PAGE_SIZE = 51
        private const val ANALYST_ID = "contract-analyst"
        private const val APPROVER_ID = "contract-approver"
        private const val CONTRACT_ADJUST_AMOUNT = "200.00"
        private val CLEANUP_STATUSES = setOf(HTTP_NO_CONTENT, HTTP_NOT_FOUND)
    }
}
