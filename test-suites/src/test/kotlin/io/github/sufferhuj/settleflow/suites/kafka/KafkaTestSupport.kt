package io.github.sufferhuj.settleflow.suites.kafka

import io.github.sufferhuj.settleflow.clients.BatchesApiClient
import io.github.sufferhuj.settleflow.core.step
import io.github.sufferhuj.settleflow.database.BatchDbSnapshot
import io.github.sufferhuj.settleflow.models.AcquirerBatchClosedMessage
import io.github.sufferhuj.settleflow.models.AcquirerClearingMessage
import io.github.sufferhuj.settleflow.models.BatchDto
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.Currency
import io.github.sufferhuj.settleflow.models.EventType
import io.github.sufferhuj.settleflow.models.ItemDto
import io.github.sufferhuj.settleflow.models.LedgerPostingMessage
import io.github.sufferhuj.settleflow.models.LedgerStatus
import io.github.sufferhuj.settleflow.models.MerchantDto
import io.github.sufferhuj.settleflow.oracle.OracleBatchExpectation
import io.github.sufferhuj.settleflow.oracle.OracleScenarioInput
import io.github.sufferhuj.settleflow.oracle.SettleFlowOracle
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.suites.support.toAcquirerLeg
import io.github.sufferhuj.settleflow.suites.support.toLedgerLeg
import io.github.sufferhuj.settleflow.suites.support.toMerchantPolicy
import io.github.sufferhuj.settleflow.testdata.FixtureScope
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset

internal const val ITEM_LIST_PAGE_SIZE = 50

internal data class ReconciledBatchState(
    val db: BatchDbSnapshot,
    val api: BatchDto,
    val items: List<ItemDto>,
)

internal fun kafkaLedger(
    merchant: MerchantDto,
    ref: String,
    amount: String,
    type: EventType = EventType.CAPTURE,
    status: LedgerStatus = LedgerStatus.POSTED,
    updatedAt: Instant = Instant.now(),
): LedgerPostingMessage =
    SettlementDataFactory.ledgerPostingMessage(
        merchantId = merchant.id,
        paymentRef = ref,
        postingType = type,
        currency = merchant.currency,
        amount = BigDecimal(amount),
        status = status,
        updatedAt = updatedAt,
    )

internal fun kafkaClearing(
    merchant: MerchantDto,
    batchKey: String,
    ref: String,
    amount: String,
    type: EventType = EventType.CAPTURE,
): AcquirerClearingMessage =
    SettlementDataFactory.acquirerClearingMessage(
        merchantId = merchant.id,
        batchKey = batchKey,
        paymentRef = ref,
        eventType = type,
        currency = merchant.currency,
        amount = BigDecimal(amount),
    )

internal fun kafkaBatchClosed(
    merchant: MerchantDto,
    batchKey: String,
    expectedCount: Int,
    status: String = AcquirerBatchClosedMessage.STATUS_SEALED,
): AcquirerBatchClosedMessage =
    SettlementDataFactory.acquirerBatchClosedMessage(
        merchantId = merchant.id,
        batchKey = batchKey,
        expectedEventCount = expectedCount,
        status = status,
    )

internal suspend fun FixtureScope.createKafkaMerchant(currency: Currency = Currency.USD): MerchantDto =
    createMerchant(SettlementDataFactory.merchantRequest(currency = currency))

internal suspend fun FixtureScope.publishLedgersAndAwait(postings: List<LedgerPostingMessage>) {
    postings.forEach { posting -> publishLedgerPosting(posting) }
    postings.forEach { posting ->
        SuiteEnvironment.awaitLedgerAmount(posting.paymentRef, posting.amount)
    }
}

internal suspend fun FixtureScope.publishClearingsAndAwait(
    batchKey: String,
    events: List<AcquirerClearingMessage>,
) {
    events.forEach { event -> publishClearing(event) }
    SuiteEnvironment.awaitAcquirerEventCount(batchKey, events.size)
}

internal suspend fun loadBatchState(batchKey: String): ReconciledBatchState {
    val db =
        withClue("Expected settlement_batch row for batchKey='$batchKey'") {
            SuiteEnvironment.queries.findBatchSnapshot(batchKey).shouldNotBeNull()
        }
    val api = BatchesApiClient.getById(db.id.toString()).body()
    val items =
        BatchesApiClient
            .listItems(db.id.toString(), pageSize = ITEM_LIST_PAGE_SIZE)
            .body()
            .items
    return ReconciledBatchState(db = db, api = api, items = items)
}

internal fun evaluateKafkaOracle(
    merchant: MerchantDto,
    acquirerEvents: List<AcquirerClearingMessage>,
    ledgerPostings: List<LedgerPostingMessage>,
): OracleBatchExpectation =
    SettleFlowOracle.evaluate(
        OracleScenarioInput(
            policy = merchant.toMerchantPolicy(),
            acquirerEvents = acquirerEvents.map(AcquirerClearingMessage::toAcquirerLeg),
            ledgerPostings = ledgerPostings.map(LedgerPostingMessage::toLedgerLeg),
        ),
    )

internal suspend fun FixtureScope.seedMatchedBatch(
    merchant: MerchantDto,
    batchKey: String,
    ledgerPostings: List<LedgerPostingMessage>,
    clearingEvents: List<AcquirerClearingMessage>,
    expectedStatus: BatchStatus,
): ReconciledBatchState =
    step("Seed batch $batchKey via Kafka and await $expectedStatus") {
        publishLedgersAndAwait(ledgerPostings)
        publishClearingsAndAwait(batchKey, clearingEvents)
        val settlementDate =
            withClue("clearingEvents must not be empty for batchKey='$batchKey'") {
                clearingEvents.firstOrNull().shouldNotBeNull()
            }.occurredAt
                .atOffset(ZoneOffset.UTC)
                .toLocalDate()
        publishBatchClosed(
            AcquirerBatchClosedMessage(
                batchKey = batchKey,
                merchantId = merchant.id,
                settlementDate = settlementDate,
                expectedEventCount = clearingEvents.size,
                status = AcquirerBatchClosedMessage.STATUS_SEALED,
            ),
        )
        SuiteEnvironment.awaitBatchStatus(batchKey, expectedStatus)
        loadBatchState(batchKey)
    }
