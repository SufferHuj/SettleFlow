package io.github.sufferhuj.settleflow.suites.api

import io.github.sufferhuj.settleflow.clients.BatchesApiClient
import io.github.sufferhuj.settleflow.clients.WorkflowApiClient
import io.github.sufferhuj.settleflow.models.ActorRole
import io.github.sufferhuj.settleflow.models.BatchDto
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.CreateMerchantDto
import io.github.sufferhuj.settleflow.models.Currency
import io.github.sufferhuj.settleflow.models.MerchantDto
import io.github.sufferhuj.settleflow.models.ResolutionAction
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.FixtureScope
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldNotBeEmpty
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
        publishClearing(
            SettlementDataFactory.acquirerClearingMessage(
                merchantId = merchant.id,
                batchKey = batchKey,
                paymentRef = paymentRef,
                currency = Currency.USD,
                amount = clearingAmount,
            ),
        )
        publishLedgerPosting(
            SettlementDataFactory.ledgerPostingMessage(
                merchantId = merchant.id,
                paymentRef = paymentRef,
                currency = Currency.USD,
                amount = ledgerAmount,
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
        val batchId = snapshot.id.toString()
        val items = BatchesApiClient.listItems(batchId).body().items
        withClue("Expected at least 1 discrepant item for batch '$batchKey'") {
            items.shouldNotBeEmpty()
        }
        val adjustedBatch =
            WorkflowApiClient
                .resolveItem(
                    batchId = batchId,
                    itemId = items.first().id,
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

    private const val DEFAULT_BATCH_AMOUNT = 200L
}
