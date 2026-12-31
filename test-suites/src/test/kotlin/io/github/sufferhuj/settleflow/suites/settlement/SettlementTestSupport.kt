package io.github.sufferhuj.settleflow.suites.settlement

import io.github.sufferhuj.settleflow.clients.BatchesApiClient
import io.github.sufferhuj.settleflow.core.step
import io.github.sufferhuj.settleflow.database.BatchDbSnapshot
import io.github.sufferhuj.settleflow.models.AcquirerBatchClosedMessage
import io.github.sufferhuj.settleflow.models.AcquirerClearingMessage
import io.github.sufferhuj.settleflow.models.BatchDto
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.EventType
import io.github.sufferhuj.settleflow.models.ItemDto
import io.github.sufferhuj.settleflow.models.LedgerPostingMessage
import io.github.sufferhuj.settleflow.models.MerchantDto
import io.github.sufferhuj.settleflow.oracle.ItemResolution
import io.github.sufferhuj.settleflow.oracle.OracleBatchExpectation
import io.github.sufferhuj.settleflow.oracle.OracleBatchStatus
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

internal const val SETTLEMENT_ITEM_PAGE_SIZE = 50

internal data class SettlementBatchState(
    val db: BatchDbSnapshot,
    val api: BatchDto,
    val items: List<ItemDto>,
)

internal fun settlementLedger(
    merchant: MerchantDto,
    ref: String,
    amount: String,
    type: EventType = EventType.CAPTURE,
    updatedAt: Instant = Instant.now(),
): LedgerPostingMessage =
    SettlementDataFactory.ledgerPostingMessage(
        merchantId = merchant.id,
        paymentRef = ref,
        postingType = type,
        currency = merchant.currency,
        amount = BigDecimal(amount),
        updatedAt = updatedAt,
    )

internal fun settlementClearing(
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

internal suspend fun FixtureScope.ingestAndAwaitBatch(
    merchant: MerchantDto,
    batchKey: String,
    ledgerPostings: List<LedgerPostingMessage>,
    clearingEvents: List<AcquirerClearingMessage>,
    expectedStatus: BatchStatus,
): SettlementBatchState =
    step("Ingest settlement batch $batchKey and await $expectedStatus") {
        ledgerPostings.forEach { publishLedgerPosting(it) }
        ledgerPostings.forEach { SuiteEnvironment.awaitLedgerAmount(it.paymentRef, it.amount) }
        clearingEvents.forEach { publishClearing(it) }
        SuiteEnvironment.awaitAcquirerEventCount(batchKey, clearingEvents.size)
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
        loadSettlementState(batchKey)
    }

internal suspend fun loadSettlementState(batchKey: String): SettlementBatchState {
    val db =
        withClue("Expected settlement_batch row for batchKey='$batchKey'") {
            SuiteEnvironment.queries.findBatchSnapshot(batchKey).shouldNotBeNull()
        }
    val api = BatchesApiClient.getById(db.id.toString()).body()
    val items =
        BatchesApiClient
            .listItems(db.id.toString(), pageSize = SETTLEMENT_ITEM_PAGE_SIZE)
            .body()
            .items
    return SettlementBatchState(db = db, api = api, items = items)
}

internal fun evaluateSettlementOracle(
    merchant: MerchantDto,
    clearingEvents: List<AcquirerClearingMessage>,
    ledgerPostings: List<LedgerPostingMessage>,
    openCaseRefs: Set<String> = emptySet(),
    resolutions: Map<String, ItemResolution> = emptyMap(),
    previousBatchStatus: OracleBatchStatus? = null,
    previousNetPayout: BigDecimal? = null,
): OracleBatchExpectation =
    SettleFlowOracle.evaluate(
        OracleScenarioInput(
            policy = merchant.toMerchantPolicy(),
            acquirerEvents = clearingEvents.map(AcquirerClearingMessage::toAcquirerLeg),
            ledgerPostings = ledgerPostings.map(LedgerPostingMessage::toLedgerLeg),
            openCaseRefs = openCaseRefs,
            resolutions = resolutions,
            previousBatchStatus = previousBatchStatus,
            previousNetPayout = previousNetPayout,
        ),
    )
