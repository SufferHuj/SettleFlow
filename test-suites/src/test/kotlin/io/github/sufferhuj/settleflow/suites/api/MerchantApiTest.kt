package io.github.sufferhuj.settleflow.suites.api

import io.github.sufferhuj.settleflow.clients.BatchesApiClient
import io.github.sufferhuj.settleflow.clients.ExportsApiClient
import io.github.sufferhuj.settleflow.clients.MerchantsApiClient
import io.github.sufferhuj.settleflow.core.step
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.MatchStatus
import io.github.sufferhuj.settleflow.models.MerchantDto
import io.github.sufferhuj.settleflow.suites.allure.Epics
import io.github.sufferhuj.settleflow.suites.allure.Features
import io.github.sufferhuj.settleflow.suites.allure.Layers
import io.github.sufferhuj.settleflow.suites.allure.Owners
import io.github.sufferhuj.settleflow.suites.allure.Stories
import io.github.sufferhuj.settleflow.suites.allure.SuiteTags
import io.github.sufferhuj.settleflow.suites.allure.descriptions.ApiDescriptions
import io.github.sufferhuj.settleflow.suites.api.ApiTestSupport.createMatchedReadyBatch
import io.github.sufferhuj.settleflow.suites.api.ApiTestSupport.createNeedsReviewBatch
import io.github.sufferhuj.settleflow.suites.api.ApiTestSupport.createThreeItemBatch
import io.github.sufferhuj.settleflow.suites.assertions.assertProblem
import io.github.sufferhuj.settleflow.suites.assertions.shouldEqualDecimalString
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.inspectors.forAll
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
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
import java.time.Instant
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
                    withClue("Fetched merchant name") { fetched.name shouldBe request.name }
                    withClue("Fetched merchant currency") { fetched.currency shouldBe request.currency }
                    withClue("Fetched merchant interchangeBps") {
                        fetched.interchangeBps shouldBe request.interchangeBps
                    }
                    withClue("Fetched merchant fixedFeeMinor") {
                        fetched.fixedFeeMinor shouldBe request.fixedFeeMinor
                    }
                    withClue("Fetched merchant rollingReserveBps") {
                        fetched.rollingReserveBps shouldBe request.rollingReserveBps
                    }
                    fetched.payoutThreshold.shouldEqualDecimalString(
                        BigDecimal(request.payoutThreshold),
                        "Fetched merchant payoutThreshold",
                    )
                    fetched.highValueThreshold.shouldEqualDecimalString(
                        BigDecimal(request.highValueThreshold),
                        "Fetched merchant highValueThreshold",
                    )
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
    @DisplayName("Invalid POST /merchants payloads return 400 VALIDATION_ERROR")
    @Feature(Features.MERCHANTS_AND_PAGINATION)
    @Story(Stories.NEGATIVE_ERRORS)
    @Severity(SeverityLevel.NORMAL)
    @Description(ApiDescriptions.MERCHANT_CRUD)
    fun invalidMerchantPayloadReturns400ValidationError() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val invalidPayloads =
                listOf(
                    SettlementDataFactory.merchantRequest(code = "   "),
                    SettlementDataFactory.merchantRequest().copy(name = ""),
                    SettlementDataFactory.merchantRequest(interchangeBps = -1),
                    SettlementDataFactory.merchantRequest(interchangeBps = OVER_MAX_BPS),
                    SettlementDataFactory.merchantRequest(rollingReserveBps = OVER_MAX_BPS),
                    SettlementDataFactory.merchantRequest(fixedFeeMinor = -1L),
                    SettlementDataFactory.merchantRequest(payoutThreshold = "not-a-decimal"),
                    SettlementDataFactory.merchantRequest(highValueThreshold = "-1.00"),
                )
            step("Reject invalid merchant tariff and identity fields with 400 VALIDATION_ERROR") {
                invalidPayloads.forAll { payload ->
                    val resp = MerchantsApiClient.create(request = payload, expectedStatus = null)
                    assertProblem(resp, HTTP_BAD_REQUEST, "VALIDATION_ERROR")
                }
            }
        }

    @Test
    @DisplayName("Pagination enforces page >= 1, pageSize in 1..50, slicing, and sort order")
    @Feature(Features.MERCHANTS_AND_PAGINATION)
    @Story(Stories.PAGINATION_BOUNDARIES)
    @Severity(SeverityLevel.NORMAL)
    @Description(ApiDescriptions.PAGINATION_AND_FILTERING)
    fun paginationBoundariesAndInvalidParams() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val seededIds = step("Seed 3 merchants for pagination slicing") { List(3) { createMerchant().id } }

            step("Verify merchant pageSize=1 slicing, page=2, totals, and createdAt DESC/code ASC order") {
                assertMerchantPaginationAndSort(seededIds)
            }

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
                    assertProblem(
                        MerchantsApiClient.list(page = page, pageSize = pageSize, expectedStatus = null),
                        HTTP_BAD_REQUEST,
                        "VALIDATION_ERROR",
                    )
                    assertProblem(
                        BatchesApiClient.list(page = page, pageSize = pageSize, expectedStatus = null),
                        HTTP_BAD_REQUEST,
                        "VALIDATION_ERROR",
                    )
                }
            }
        }

    @Test
    @DisplayName("Batch items support pagination bounds, sorting, matchStatus/paymentRef filters, and enum validation")
    @Feature(Features.MERCHANTS_AND_PAGINATION)
    @Story(Stories.PAGINATION_BOUNDARIES)
    @Severity(SeverityLevel.NORMAL)
    @Description(ApiDescriptions.PAGINATION_AND_FILTERING)
    fun batchItemsPaginationFilteringAndInvalidEnums() =
        SuiteEnvironment.runE2eTest(layer = Layers.API) {
            val (batch, refs) = step("Seed batch with 2 MATCHED and 1 ACQUIRER_ONLY items") { createThreeItemBatch() }

            step("Verify item pageSize=1 slicing, totalElements/totalPages, and ascending paymentRef order") {
                assertItemPaginationAndSort(batch.id, refs)
            }

            step("Verify item filtering by matchStatus and paymentRef") {
                assertItemFiltering(batch.id, refs)
            }

            step("Verify invalid item pagination bounds and invalid enum query params return 400") {
                listOf(0 to 10, 1 to 0, 1 to OVER_MAX_PAGE_SIZE).forAll { (page, pageSize) ->
                    assertProblem(
                        BatchesApiClient.listItems(batch.id, page = page, pageSize = pageSize, expectedStatus = null),
                        HTTP_BAD_REQUEST,
                        "VALIDATION_ERROR",
                    )
                }
                assertProblem(
                    ApiTestSupport.getWithRawQueryParams(
                        listOf("api", "v1", "batches"),
                        mapOf("status" to "INVALID_STATUS"),
                    ),
                    HTTP_BAD_REQUEST,
                    "VALIDATION_ERROR",
                )
                assertProblem(
                    ApiTestSupport.getWithRawQueryParams(
                        listOf("api", "v1", "batches", batch.id, "items"),
                        mapOf("matchStatus" to "INVALID_MATCH_STATUS"),
                    ),
                    HTTP_BAD_REQUEST,
                    "VALIDATION_ERROR",
                )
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

                val readyItem =
                    withClue("merchant A READY_FOR_APPROVAL must contain exactly 1 batch") {
                        matchingReady.items.shouldHaveSize(1)
                        matchingReady.items.singleOrNull().shouldNotBeNull()
                    }
                val reviewItem =
                    withClue("merchant B NEEDS_REVIEW must contain exactly 1 batch") {
                        matchingReview.items.shouldHaveSize(1)
                        matchingReview.items.singleOrNull().shouldNotBeNull()
                    }

                assertSoftly {
                    withClue("merchant A READY_FOR_APPROVAL batch id") { readyItem.id shouldBe readyBatch.id }
                    withClue("merchant A APPROVED must be empty") { mismatchStatus.items.shouldBeEmpty() }
                    withClue("merchant A APPROVED totalElements") { mismatchStatus.totalElements shouldBe 0 }
                    withClue("merchant B NEEDS_REVIEW batch id") { reviewItem.id shouldBe reviewBatch.id }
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

    private suspend fun assertMerchantPaginationAndSort(seededIds: List<String>) {
        val page1 = MerchantsApiClient.list(page = 1, pageSize = 1).body()
        val page2 = MerchantsApiClient.list(page = 2, pageSize = 1).body()
        val page3 = MerchantsApiClient.list(page = 3, pageSize = 1).body()
        val firstItem = withClue("page 1 must have 1 merchant") { page1.items.singleOrNull().shouldNotBeNull() }
        val secondItem = withClue("page 2 must have 1 merchant") { page2.items.singleOrNull().shouldNotBeNull() }
        val thirdItem = withClue("page 3 must have 1 merchant") { page3.items.singleOrNull().shouldNotBeNull() }
        val allOnPageOne = MerchantsApiClient.list(page = 1, pageSize = MAX_PAGE_SIZE).body()

        assertSoftly {
            withClue("totalElements >= 3") { page1.totalElements shouldBeGreaterThanOrEqual MIN_SEEDED_COUNT }
            withClue("totalPages matches totalElements when pageSize=1") {
                page1.totalPages shouldBe page1.totalElements
            }
            withClue("page 2 index") { page2.page shouldBe 2 }
            withClue("page 3 index") { page3.page shouldBe 3 }
            withClue("pages 1..3 must return distinct merchants") {
                listOf(firstItem.id, secondItem.id, thirdItem.id).distinct().shouldHaveSize(MIN_SEEDED_COUNT)
            }
            withClue("all seeded merchants appear on page 1") {
                allOnPageOne.items.map { it.id }.shouldContainAll(seededIds)
            }
            withClue("merchants must be sorted by createdAt DESC, code ASC") {
                assertMerchantsSorted(allOnPageOne.items)
            }
        }
    }

    private fun assertMerchantsSorted(items: List<MerchantDto>) {
        items.zipWithNext().forAll { (prev, next) ->
            val prevTime = Instant.parse(prev.createdAt)
            val nextTime = Instant.parse(next.createdAt)
            val ordered = prevTime > nextTime || (prevTime == nextTime && prev.code <= next.code)
            val orderClue =
                "Out-of-order merchants: (${prev.createdAt}, ${prev.code}) before (${next.createdAt}, ${next.code})"
            withClue(orderClue) {
                ordered shouldBe true
            }
        }
    }

    private suspend fun assertItemPaginationAndSort(
        batchId: String,
        refs: List<String>,
    ) {
        val page1 = BatchesApiClient.listItems(batchId, page = 1, pageSize = 1).body()
        val page2 = BatchesApiClient.listItems(batchId, page = 2, pageSize = 1).body()
        val page3 = BatchesApiClient.listItems(batchId, page = 3, pageSize = 1).body()
        val first = withClue("items page 1 must have 1 row") { page1.items.singleOrNull().shouldNotBeNull() }
        val second = withClue("items page 2 must have 1 row") { page2.items.singleOrNull().shouldNotBeNull() }
        val third = withClue("items page 3 must have 1 row") { page3.items.singleOrNull().shouldNotBeNull() }
        val all = BatchesApiClient.listItems(batchId, page = 1, pageSize = MAX_PAGE_SIZE).body()

        assertSoftly {
            withClue("items totalElements") { page1.totalElements shouldBe MIN_SEEDED_COUNT }
            withClue("items totalPages with pageSize=1") { page1.totalPages shouldBe MIN_SEEDED_COUNT }
            withClue("items page 2 index") { page2.page shouldBe 2 }
            withClue("items pages 1..3 sorted by paymentRef ASC") {
                listOf(first.paymentRef, second.paymentRef, third.paymentRef) shouldBe refs
            }
            withClue("items pageSize=50 returns all 3 in paymentRef ASC order") {
                all.items.map { it.paymentRef } shouldBe refs
            }
        }
    }

    private suspend fun assertItemFiltering(
        batchId: String,
        refs: List<String>,
    ) {
        val matched = BatchesApiClient.listItems(batchId, matchStatus = MatchStatus.MATCHED).body()
        val acquirerOnly = BatchesApiClient.listItems(batchId, matchStatus = MatchStatus.ACQUIRER_ONLY).body()
        val ledgerOnly = BatchesApiClient.listItems(batchId, matchStatus = MatchStatus.LEDGER_ONLY).body()
        val byPaymentRef = BatchesApiClient.listItems(batchId, paymentRef = refs[1]).body()
        val emptyCombo =
            BatchesApiClient
                .listItems(batchId, matchStatus = MatchStatus.MATCHED, paymentRef = refs[2])
                .body()

        val acquirerOnlyItem =
            withClue("ACQUIRER_ONLY filter must return 1 item") {
                acquirerOnly.items.shouldHaveSize(1)
                acquirerOnly.items.singleOrNull().shouldNotBeNull()
            }
        val refItem =
            withClue("paymentRef filter must return 1 item") {
                byPaymentRef.items.shouldHaveSize(1)
                byPaymentRef.items.singleOrNull().shouldNotBeNull()
            }

        assertSoftly {
            withClue("MATCHED items") { matched.items.map { it.paymentRef } shouldBe refs.take(2) }
            withClue("MATCHED totalElements") { matched.totalElements shouldBe 2 }
            withClue("ACQUIRER_ONLY paymentRef") { acquirerOnlyItem.paymentRef shouldBe refs[2] }
            withClue("LEDGER_ONLY items must be empty") { ledgerOnly.items.shouldBeEmpty() }
            withClue("paymentRef filter match") { refItem.paymentRef shouldBe refs[1] }
            withClue("mismatched filter combo must be empty") { emptyCombo.items.shouldBeEmpty() }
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
        private const val OVER_MAX_BPS = 10_001
        private const val MIN_SEEDED_COUNT = 3
        private const val INVALID_UUID = "not-a-uuid"
    }
}
