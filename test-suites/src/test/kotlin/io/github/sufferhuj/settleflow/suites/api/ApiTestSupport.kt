package io.github.sufferhuj.settleflow.suites.api

import io.github.sufferhuj.settleflow.clients.BatchesApiClient
import io.github.sufferhuj.settleflow.clients.SettleFlowApiBase
import io.github.sufferhuj.settleflow.clients.WorkflowApiClient
import io.github.sufferhuj.settleflow.core.ApiResponse
import io.github.sufferhuj.settleflow.models.ActorRole
import io.github.sufferhuj.settleflow.models.BatchDto
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.CreateMerchantDto
import io.github.sufferhuj.settleflow.models.Currency
import io.github.sufferhuj.settleflow.models.EventType
import io.github.sufferhuj.settleflow.models.MatchStatus
import io.github.sufferhuj.settleflow.models.MerchantDto
import io.github.sufferhuj.settleflow.models.ResolutionAction
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.FixtureScope
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.request.parameter
import java.math.BigDecimal

internal object ApiTestSupport {
    suspend fun FixtureScope.createMatchedReadyBatch(
        amount: BigDecimal = SettlementDataFactory.defaultAmount(DEFAULT_BATCH_AMOUNT, Currency.USD),
        merchantRequest: CreateMerchantDto = SettlementDataFactory.merchantRequest(currency = Currency.USD),
    ): Pair<MerchantDto, BatchDto> {
        val merchant = createMerchant(merchantRequest)
        val batchKey = SettlementDataFactory.uniqueToken("api-batch")
        val paymentRef = SettlementDataFactory.uniqueToken("api-pay")
        publishClearing(
            SettlementDataFactory.acquirerClearingMessage(
                merchantId = merchant.id,
                batchKey = batchKey,
                paymentRef = paymentRef,
                currency = merchant.currency,
                amount = amount,
            ),
        )
        publishLedgerPosting(
            SettlementDataFactory.ledgerPostingMessage(
                merchantId = merchant.id,
                paymentRef = paymentRef,
                currency = merchant.currency,
                amount = amount,
            ),
        )
        publishBatchClosed(
            SettlementDataFactory.acquirerBatchClosedMessage(
                merchantId = merchant.id,
                batchKey = batchKey,
                expectedEventCount = 1,
            ),
        )
        val snapshot = SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.READY_FOR_APPROVAL)
        val batch = BatchesApiClient.getById(snapshot.id.toString()).body()
        return merchant to batch
    }

    suspend fun FixtureScope.createNeedsReviewBatch(
        amount: BigDecimal = SettlementDataFactory.defaultAmount(DEFAULT_BATCH_AMOUNT, Currency.USD),
        merchantRequest: CreateMerchantDto = SettlementDataFactory.merchantRequest(currency = Currency.USD),
    ): Pair<MerchantDto, BatchDto> {
        val merchant = createMerchant(merchantRequest)
        val batchKey = SettlementDataFactory.uniqueToken("api-review")
        val paymentRef = SettlementDataFactory.uniqueToken("api-pay")
        publishClearing(
            SettlementDataFactory.acquirerClearingMessage(
                merchantId = merchant.id,
                batchKey = batchKey,
                paymentRef = paymentRef,
                currency = merchant.currency,
                amount = amount,
            ),
        )
        publishBatchClosed(
            SettlementDataFactory.acquirerBatchClosedMessage(
                merchantId = merchant.id,
                batchKey = batchKey,
                expectedEventCount = 1,
            ),
        )
        val snapshot = SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.NEEDS_REVIEW)
        val batch = BatchesApiClient.getById(snapshot.id.toString()).body()
        return merchant to batch
    }

    suspend fun FixtureScope.createHighValueBatchAdjustedBy(
        adjusterId: String,
        clearingAmount: BigDecimal,
        ledgerAmount: BigDecimal,
        highValueThreshold: BigDecimal,
        eventType: EventType = EventType.CAPTURE,
    ): Pair<MerchantDto, BatchDto> {
        val merchant =
            createMerchant(
                SettlementDataFactory.merchantRequest(
                    currency = Currency.USD,
                    interchangeBps = 0,
                    fixedFeeMinor = 0L,
                    rollingReserveBps = 0,
                    payoutThreshold = "0.00",
                    highValueThreshold = highValueThreshold.toPlainString(),
                ),
            )
        val batchKey = SettlementDataFactory.uniqueToken("api-hv")
        val paymentRef = SettlementDataFactory.uniqueToken("api-pay")
        publishClearingAndLedgerBeforeClose(
            merchant = merchant,
            batchKey = batchKey,
            paymentRef = paymentRef,
            eventType = eventType,
            clearingAmount = clearingAmount,
            ledgerAmount = ledgerAmount,
        )
        val snapshot = SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.NEEDS_REVIEW)
        val batchId = snapshot.id.toString()
        val item =
            withClue("Expected exactly 1 discrepant item for batch '$batchKey'") {
                BatchesApiClient
                    .listItems(batchId)
                    .body()
                    .items
                    .singleOrNull()
                    .shouldNotBeNull()
            }
        withClue("Expected AMOUNT_MISMATCH before resolving item '${item.id}' in batch '$batchKey'") {
            item.matchStatus shouldBe MatchStatus.AMOUNT_MISMATCH
        }
        val adjustedBatch =
            WorkflowApiClient
                .resolveItem(
                    batchId = batchId,
                    itemId = item.id,
                    actorId = adjusterId,
                    role = ActorRole.FINANCE_ANALYST,
                    request =
                        SettlementDataFactory.resolveItemRequest(
                            action = ResolutionAction.ADJUST,
                            adjustedAmount = clearingAmount.toPlainString(),
                            notes = "High-value dual-control adjustment",
                        ),
                ).body()
        return merchant to adjustedBatch
    }

    suspend fun FixtureScope.createThreeItemBatch(): Pair<BatchDto, List<String>> {
        val merchant = createMerchant(SettlementDataFactory.merchantRequest(currency = Currency.USD))
        val batchKey = SettlementDataFactory.uniqueToken("api-items")
        val refs = listOf("pay-a", "pay-b", "pay-c").map { SettlementDataFactory.uniqueToken(it) }
        val amount = SettlementDataFactory.defaultAmount(DEFAULT_ITEM_AMOUNT, Currency.USD)
        refs.forEach { ref ->
            publishClearing(
                SettlementDataFactory.acquirerClearingMessage(
                    merchantId = merchant.id,
                    batchKey = batchKey,
                    paymentRef = ref,
                    currency = merchant.currency,
                    amount = amount,
                ),
            )
        }
        refs.take(MATCHED_ITEM_COUNT).forEach { ref ->
            publishLedgerPosting(
                SettlementDataFactory.ledgerPostingMessage(
                    merchantId = merchant.id,
                    paymentRef = ref,
                    currency = merchant.currency,
                    amount = amount,
                ),
            )
        }
        refs.take(MATCHED_ITEM_COUNT).forEach { ref ->
            SuiteEnvironment.awaitLedgerAmount(ref, amount)
        }
        publishBatchClosed(
            SettlementDataFactory.acquirerBatchClosedMessage(
                merchantId = merchant.id,
                batchKey = batchKey,
                expectedEventCount = refs.size,
            ),
        )
        val snapshot = SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.NEEDS_REVIEW)
        return BatchesApiClient.getById(snapshot.id.toString()).body() to refs
    }

    suspend fun getWithRawQueryParams(
        segments: List<String>,
        queryParams: Map<String, String>,
    ): ApiResponse<String> = RawApiClient.getRaw(segments, queryParams)

    private suspend fun FixtureScope.publishClearingAndLedgerBeforeClose(
        merchant: MerchantDto,
        batchKey: String,
        paymentRef: String,
        eventType: EventType,
        clearingAmount: BigDecimal,
        ledgerAmount: BigDecimal,
    ) {
        publishClearing(
            SettlementDataFactory.acquirerClearingMessage(
                merchantId = merchant.id,
                batchKey = batchKey,
                paymentRef = paymentRef,
                eventType = eventType,
                currency = Currency.USD,
                amount = clearingAmount,
            ),
        )
        publishLedgerPosting(
            SettlementDataFactory.ledgerPostingMessage(
                merchantId = merchant.id,
                paymentRef = paymentRef,
                postingType = eventType,
                currency = Currency.USD,
                amount = ledgerAmount,
            ),
        )
        SuiteEnvironment.awaitLedgerAmount(paymentRef, ledgerAmount)
        publishBatchClosed(
            SettlementDataFactory.acquirerBatchClosedMessage(
                merchantId = merchant.id,
                batchKey = batchKey,
                expectedEventCount = 1,
            ),
        )
    }

    private object RawApiClient : SettleFlowApiBase() {
        suspend fun getRaw(
            segments: List<String>,
            queryParams: Map<String, String>,
        ): ApiResponse<String> =
            executeGet(expectedStatus = null) {
                url { appendEncodedSegments(*segments.toTypedArray()) }
                queryParams.forEach { (key, value) -> parameter(key, value) }
            }
    }

    private const val DEFAULT_BATCH_AMOUNT = 200L
    private const val DEFAULT_ITEM_AMOUNT = 100L
    private const val MATCHED_ITEM_COUNT = 2
}
