package io.github.sufferhuj.settleflow.suites.api

import io.github.sufferhuj.settleflow.clients.BatchesApiClient
import io.github.sufferhuj.settleflow.clients.ExportsApiClient
import io.github.sufferhuj.settleflow.clients.MerchantsApiClient
import io.github.sufferhuj.settleflow.core.JsonMapper
import io.github.sufferhuj.settleflow.core.step
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.suites.allure.Epics
import io.github.sufferhuj.settleflow.suites.allure.Features
import io.github.sufferhuj.settleflow.suites.allure.Layers
import io.github.sufferhuj.settleflow.suites.allure.Owners
import io.github.sufferhuj.settleflow.suites.allure.Stories
import io.github.sufferhuj.settleflow.suites.allure.SuiteTags
import io.github.sufferhuj.settleflow.suites.allure.descriptions.ApiDescriptions
import io.github.sufferhuj.settleflow.suites.api.ApiTestSupport.createMatchedReadyBatch
import io.github.sufferhuj.settleflow.suites.assertions.assertProblem
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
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
            val validator = SuiteEnvironment.openApiValidator()
            val merchantReq = SettlementDataFactory.merchantRequest()

            val createMerchantResp =
                step("Validate POST /api/v1/merchants (201) exchange") {
                    val resp = MerchantsApiClient.create(merchantReq)
                    val merchantId = resp.body().id
                    onCleanup {
                        MerchantsApiClient.delete(merchantId, expectedStatus = null)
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
    @DisplayName("Negative 400 and 404 API responses conform to OpenAPI 3.0.3 ErrorResponse schema")
    @Feature(Features.OPENAPI_CONTRACT)
    @Story(Stories.SCHEMA_CONFORMANCE)
    @Severity(SeverityLevel.NORMAL)
    @Description(ApiDescriptions.OPENAPI_CONTRACT)
    fun negativeErrorResponsesMatchOpenApiSchema() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val validator = SuiteEnvironment.openApiValidator()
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

    private companion object {
        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_NOT_FOUND = 404
        private const val CONTRACT_PAGE_SIZE = 10
        private const val OVER_MAX_PAGE_SIZE = 51
    }
}
