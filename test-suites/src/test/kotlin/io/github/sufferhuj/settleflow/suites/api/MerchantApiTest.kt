package io.github.sufferhuj.settleflow.suites.api

import io.github.sufferhuj.settleflow.clients.BatchesApiClient
import io.github.sufferhuj.settleflow.clients.ExportsApiClient
import io.github.sufferhuj.settleflow.clients.MerchantsApiClient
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
import io.github.sufferhuj.settleflow.suites.api.ApiTestSupport.createNeedsReviewBatch
import io.github.sufferhuj.settleflow.suites.assertions.assertProblem
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.inspectors.forAll
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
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
import java.util.UUID

@Epic(Epics.API_AND_GOVERNANCE)
@Owner(Owners.SETTLEFLOW_QA)
@Tag(SuiteTags.API)
class MerchantApiTest {
    @Test
    @DisplayName("Merchant CRUD lifecycle supports create, get, list, explicit delete, and idempotent FixtureScope")
    @Feature(Features.MERCHANTS_AND_PAGINATION)
    @Story(Stories.MERCHANT_LIFECYCLE)
    @Severity(SeverityLevel.CRITICAL)
    @Description(ApiDescriptions.MERCHANT_CRUD)
    fun merchantCrudLifecycleAndExplicitDelete() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val request = SettlementDataFactory.merchantRequest()
            val created = step("Create merchant via FixtureScope") { createMerchant(request) }
            val merchantUuid = UUID.fromString(created.id)

            step("Verify GET by id and RO DB persistence") {
                val fetched = MerchantsApiClient.getById(created.id).body()
                val dbCount = SuiteEnvironment.queries.countMerchantsById(merchantUuid)
                assertSoftly {
                    withClue("Fetched merchant id") { fetched.id shouldBe created.id }
                    withClue("Fetched merchant code") { fetched.code shouldBe request.code }
                    withClue("Fetched merchant currency") { fetched.currency shouldBe request.currency }
                    withClue("DB merchant count after create") { dbCount shouldBe 1 }
                }
            }

            step("Verify merchant appears in paginated list") {
                val page = MerchantsApiClient.list(page = 1, pageSize = MAX_PAGE_SIZE).body()
                withClue("Created merchant '${created.id}' must appear on page 1 (sorted newest first)") {
                    page.items.map { it.id } shouldContain created.id
                }
            }

            step("Explicitly delete merchant and confirm GET returns 404") {
                val deleteResp = MerchantsApiClient.delete(created.id)
                withClue("DELETE /api/v1/merchants/{id} HTTP status") {
                    deleteResp.status.value shouldBe HTTP_NO_CONTENT
                }
                val afterDelete = MerchantsApiClient.getById(created.id, expectedStatus = null)
                assertProblem(afterDelete, HTTP_NOT_FOUND, "MERCHANT_NOT_FOUND")
                withClue("DB merchant count after delete") {
                    SuiteEnvironment.queries.countMerchantsById(merchantUuid) shouldBe 0
                }
            }
        }

    @Test
    @DisplayName("Creating a merchant with a duplicate code returns 409 MERCHANT_EXISTS")
    @Feature(Features.MERCHANTS_AND_PAGINATION)
    @Story(Stories.NEGATIVE_ERRORS)
    @Severity(SeverityLevel.NORMAL)
    @Description(ApiDescriptions.MERCHANT_CRUD)
    fun duplicateMerchantCodeReturns409Conflict() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val existing = step("Create initial merchant") { createMerchant() }
            val duplicateResp =
                step("Attempt to create duplicate merchant with same code") {
                    MerchantsApiClient.create(
                        request = SettlementDataFactory.merchantRequest(code = existing.code),
                        expectedStatus = null,
                    )
                }
            step("Assert 409 MERCHANT_EXISTS") {
                assertProblem(duplicateResp, HTTP_CONFLICT, "MERCHANT_EXISTS")
            }
        }

    @Test
    @DisplayName("Pagination enforces page >= 1 and pageSize in 1..50 for merchants and batches")
    @Feature(Features.MERCHANTS_AND_PAGINATION)
    @Story(Stories.PAGINATION_BOUNDARIES)
    @Severity(SeverityLevel.NORMAL)
    @Description(ApiDescriptions.PAGINATION_AND_FILTERING)
    fun paginationBoundariesAndInvalidParams() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            step("Verify max allowed pagination boundary (page=1, pageSize=50)") {
                val merchants = MerchantsApiClient.list(page = 1, pageSize = MAX_PAGE_SIZE).body()
                val batches = BatchesApiClient.list(page = 1, pageSize = MAX_PAGE_SIZE).body()
                assertSoftly {
                    withClue("merchants page") { merchants.page shouldBe 1 }
                    withClue("merchants pageSize") { merchants.pageSize shouldBe MAX_PAGE_SIZE }
                    withClue("merchants items.size") { merchants.items.size shouldBeLessThanOrEqual MAX_PAGE_SIZE }
                    withClue("batches page") { batches.page shouldBe 1 }
                    withClue("batches pageSize") { batches.pageSize shouldBe MAX_PAGE_SIZE }
                    withClue("batches items.size") { batches.items.size shouldBeLessThanOrEqual MAX_PAGE_SIZE }
                }
            }

            val invalidPairs = listOf(0 to 10, 1 to 0, 1 to OVER_MAX_PAGE_SIZE)
            step("Verify invalid pagination parameters return 400 VALIDATION_ERROR") {
                invalidPairs.forAll { (page, pageSize) ->
                    val merchantResp =
                        MerchantsApiClient.list(page = page, pageSize = pageSize, expectedStatus = null)
                    assertProblem(merchantResp, HTTP_BAD_REQUEST, "VALIDATION_ERROR")

                    val batchResp =
                        BatchesApiClient.list(page = page, pageSize = pageSize, expectedStatus = null)
                    assertProblem(batchResp, HTTP_BAD_REQUEST, "VALIDATION_ERROR")
                }
            }
        }

    @Test
    @DisplayName("Batches list filters accurately by merchantId and status")
    @Feature(Features.MERCHANTS_AND_PAGINATION)
    @Story(Stories.PAGINATION_BOUNDARIES)
    @Severity(SeverityLevel.NORMAL)
    @Description(ApiDescriptions.PAGINATION_AND_FILTERING)
    fun batchesFilteringByMerchantIdAndStatus() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val (readyMerchant, readyBatch) =
                step("Create merchant A with READY_FOR_APPROVAL batch") { createMatchedReadyBatch() }
            val (reviewMerchant, reviewBatch) =
                step("Create merchant B with NEEDS_REVIEW batch") { createNeedsReviewBatch() }

            step("Filter batches by merchantId and status combinations") {
                val matchingReady =
                    BatchesApiClient
                        .list(
                            merchantId = readyMerchant.id,
                            status = BatchStatus.READY_FOR_APPROVAL,
                            page = 1,
                            pageSize = FILTER_PAGE_SIZE,
                        ).body()
                val mismatchStatus =
                    BatchesApiClient
                        .list(
                            merchantId = readyMerchant.id,
                            status = BatchStatus.APPROVED,
                            page = 1,
                            pageSize = FILTER_PAGE_SIZE,
                        ).body()
                val matchingReview =
                    BatchesApiClient
                        .list(
                            merchantId = reviewMerchant.id,
                            status = BatchStatus.NEEDS_REVIEW,
                            page = 1,
                            pageSize = FILTER_PAGE_SIZE,
                        ).body()

                assertSoftly {
                    withClue("merchant A READY_FOR_APPROVAL count") { matchingReady.items.shouldHaveSize(1) }
                    withClue("merchant A READY_FOR_APPROVAL batch id") {
                        matchingReady.items.first().id shouldBe readyBatch.id
                    }
                    withClue("merchant A APPROVED must be empty") { mismatchStatus.items.shouldBeEmpty() }
                    withClue("merchant A APPROVED totalElements") { mismatchStatus.totalElements shouldBe 0 }
                    withClue("merchant B NEEDS_REVIEW count") { matchingReview.items.shouldHaveSize(1) }
                    withClue("merchant B NEEDS_REVIEW batch id") {
                        matchingReview.items.first().id shouldBe reviewBatch.id
                    }
                }
            }
        }

    @Test
    @DisplayName("Invalid UUIDs return 400 VALIDATION_ERROR and unknown IDs return 404 resource errors")
    @Feature(Features.MERCHANTS_AND_PAGINATION)
    @Story(Stories.NEGATIVE_ERRORS)
    @Severity(SeverityLevel.NORMAL)
    @Description(ApiDescriptions.IDEMPOTENCY_AND_ERRORS)
    fun invalidUuidAndUnknownResourceIdsReturn400And404() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            step("Verify invalid UUID parameters return 400 VALIDATION_ERROR") {
                assertProblem(
                    MerchantsApiClient.getById(INVALID_UUID, expectedStatus = null),
                    HTTP_BAD_REQUEST,
                    "VALIDATION_ERROR",
                )
                assertProblem(
                    BatchesApiClient.getById(INVALID_UUID, expectedStatus = null),
                    HTTP_BAD_REQUEST,
                    "VALIDATION_ERROR",
                )
                assertProblem(
                    ExportsApiClient.getExportJob(INVALID_UUID, expectedStatus = null),
                    HTTP_BAD_REQUEST,
                    "VALIDATION_ERROR",
                )
                assertProblem(
                    BatchesApiClient.list(merchantId = INVALID_UUID, expectedStatus = null),
                    HTTP_BAD_REQUEST,
                    "VALIDATION_ERROR",
                )
            }

            val unknownMerchant = UUID.randomUUID().toString()
            val unknownBatch = UUID.randomUUID().toString()
            val unknownItem = UUID.randomUUID().toString()
            val unknownExport = UUID.randomUUID().toString()

            step("Verify unknown UUIDs return 404 with expected error codes") {
                assertProblem(
                    MerchantsApiClient.getById(unknownMerchant, expectedStatus = null),
                    HTTP_NOT_FOUND,
                    "MERCHANT_NOT_FOUND",
                )
                assertProblem(
                    BatchesApiClient.getById(unknownBatch, expectedStatus = null),
                    HTTP_NOT_FOUND,
                    "BATCH_NOT_FOUND",
                )
                assertProblem(
                    BatchesApiClient.getItem(unknownBatch, unknownItem, expectedStatus = null),
                    HTTP_NOT_FOUND,
                    "ITEM_NOT_FOUND",
                )
                assertProblem(
                    ExportsApiClient.getExportJob(unknownExport, expectedStatus = null),
                    HTTP_NOT_FOUND,
                    "EXPORT_NOT_FOUND",
                )
            }
        }

    private companion object {
        private const val HTTP_NO_CONTENT = 204
        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_CONFLICT = 409
        private const val FILTER_PAGE_SIZE = 10
        private const val MAX_PAGE_SIZE = 50
        private const val OVER_MAX_PAGE_SIZE = 51
        private const val INVALID_UUID = "not-a-uuid"
    }
}
