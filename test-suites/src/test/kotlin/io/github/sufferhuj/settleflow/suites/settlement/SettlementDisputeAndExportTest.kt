package io.github.sufferhuj.settleflow.suites.settlement

import io.github.sufferhuj.settleflow.clients.BatchesApiClient
import io.github.sufferhuj.settleflow.clients.ExportsApiClient
import io.github.sufferhuj.settleflow.clients.WorkflowApiClient
import io.github.sufferhuj.settleflow.core.step
import io.github.sufferhuj.settleflow.models.AcquirerClearingMessage
import io.github.sufferhuj.settleflow.models.ActorRole
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.CaseStatus
import io.github.sufferhuj.settleflow.models.Currency
import io.github.sufferhuj.settleflow.models.EventType
import io.github.sufferhuj.settleflow.models.LedgerPostingMessage
import io.github.sufferhuj.settleflow.models.MatchStatus
import io.github.sufferhuj.settleflow.models.MerchantDto
import io.github.sufferhuj.settleflow.models.ResolutionAction
import io.github.sufferhuj.settleflow.oracle.ItemResolution
import io.github.sufferhuj.settleflow.oracle.OracleBatchExpectation
import io.github.sufferhuj.settleflow.oracle.OracleBatchStatus
import io.github.sufferhuj.settleflow.oracle.OracleResolutionAction
import io.github.sufferhuj.settleflow.suites.allure.Epics
import io.github.sufferhuj.settleflow.suites.allure.Features
import io.github.sufferhuj.settleflow.suites.allure.Layers
import io.github.sufferhuj.settleflow.suites.allure.Owners
import io.github.sufferhuj.settleflow.suites.allure.Stories
import io.github.sufferhuj.settleflow.suites.allure.SuiteTags
import io.github.sufferhuj.settleflow.suites.allure.descriptions.SettlementDescriptions
import io.github.sufferhuj.settleflow.suites.assertions.assertBatchMatchesOracle
import io.github.sufferhuj.settleflow.suites.assertions.assertCsvMatchesOracle
import io.github.sufferhuj.settleflow.suites.assertions.assertItemsMatchOracle
import io.github.sufferhuj.settleflow.suites.assertions.assertXlsxMatchesOracle
import io.github.sufferhuj.settleflow.suites.assertions.shouldEqualDecimalString
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.FixtureScope
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.qameta.allure.Description
import io.qameta.allure.Epic
import io.qameta.allure.Feature
import io.qameta.allure.Owner
import io.qameta.allure.Severity
import io.qameta.allure.SeverityLevel
import io.qameta.allure.Story
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.math.BigDecimal

@Epic(Epics.SETTLEMENT_LEDGER)
@Owner(Owners.SETTLEFLOW_QA)
@Tag(SuiteTags.SETTLEMENT)
class SettlementDisputeAndExportTest {
    @Test
    @Feature(Features.DISPUTES_AND_RECALCULATION)
    @Story(Stories.CASE_EXCLUSION_RESOLUTION)
    @Severity(SeverityLevel.CRITICAL)
    @Description(SettlementDescriptions.DISPUTE_RECALCULATION)
    fun `dispute case excludes item and ADJUST plus WRITE_OFF drive batch to SETTLED`() =
        SuiteEnvironment.runE2eTest(layer = Layers.SETTLEMENT) {
            val fx = seedDisputeBatch()
            verifyAdjustThenOpenCaseExcludes(fx)
            verifyFinalResolutionAndSettle(fx)
        }

    @Test
    @Feature(Features.DISPUTES_AND_RECALCULATION)
    @Story(Stories.CASE_EXCLUSION_RESOLUTION)
    @Severity(SeverityLevel.CRITICAL)
    @Description(SettlementDescriptions.DISPUTE_RECALCULATION)
    fun `re-resolving an item with changed netPayout rolls APPROVED batch back to READY_FOR_APPROVAL`() =
        SuiteEnvironment.runE2eTest(layer = Layers.SETTLEMENT) {
            val merchant = createUsdMerchant()
            val batchKey = SettlementDataFactory.uniqueToken("apr-rollback")
            val matchRef = SettlementDataFactory.uniqueToken("rb-match")
            val amtRef = SettlementDataFactory.uniqueToken("rb-amt")
            val ledgers =
                listOf(
                    settlementLedger(merchant, matchRef, "100.00"),
                    settlementLedger(merchant, amtRef, "75.00"),
                )
            val clearings =
                listOf(
                    settlementClearing(merchant, batchKey, matchRef, "100.00"),
                    settlementClearing(merchant, batchKey, amtRef, "80.00"),
                )
            val initial = ingestAndAwaitBatch(merchant, batchKey, ledgers, clearings, BatchStatus.NEEDS_REVIEW)
            val batchId = initial.db.id.toString()
            val amtItem = initial.items.first { it.matchStatus == MatchStatus.AMOUNT_MISMATCH }
            val approved =
                step("Resolve item to 80.00 and approve batch") {
                    resolveAdjust(batchId, amtItem.id, "80.00")
                    val idemKey = SettlementDataFactory.idempotencyKey("rb-apr")
                    WorkflowApiClient.approveBatch(batchId, APPROVER, ActorRole.FINANCE_APPROVER, idemKey).body()
                }
            assertSoftly {
                withClue("Pre-rollback status") { approved.status shouldBe BatchStatus.APPROVED }
                withClue("Pre-rollback approvedBy") { approved.approvedBy shouldBe APPROVER }
            }
            val rolledBackApi =
                step("Re-resolve item to 90.00 altering netPayout") {
                    resolveAdjust(batchId, amtItem.id, "90.00")
                }
            val rolledBackDb = loadSettlementState(batchKey).db
            val resolution = ItemResolution(OracleResolutionAction.ADJUST, BigDecimal("90.00"))
            val oracle =
                evaluateSettlementOracle(
                    merchant = merchant,
                    clearingEvents = clearings,
                    ledgerPostings = ledgers,
                    resolutions = mapOf("$amtRef:CAPTURE" to resolution),
                    previousBatchStatus = OracleBatchStatus.APPROVED,
                    previousNetPayout = approved.netPayout.toBigDecimal(),
                )
            assertSoftly {
                assertBatchMatchesOracle(rolledBackApi, rolledBackDb, oracle)
                withClue("API approvedBy cleared on rollback") { rolledBackApi.approvedBy.shouldBeNull() }
                withClue("DB approvedBy cleared on rollback") { rolledBackDb.approvedBy.shouldBeNull() }
            }
        }

    @Test
    @Feature(Features.REPORT_EXPORTS)
    @Story(Stories.XLSX_AND_CSV_EXPORTS)
    @Severity(SeverityLevel.CRITICAL)
    @Description(SettlementDescriptions.EXPORTS_XLSX_AND_CSV)
    fun `async XLSX export and sync CSV summary match oracle and satisfy OpenAPI contract`() =
        SuiteEnvironment.runE2eTest(layer = Layers.SETTLEMENT) {
            val merchant = createUsdMerchant()
            val batchKey = SettlementDataFactory.uniqueToken("export-batch")
            val matchRef = SettlementDataFactory.uniqueToken("ex-match")
            val refundRef = SettlementDataFactory.uniqueToken("ex-ref")
            val mismatchRef = SettlementDataFactory.uniqueToken("ex-mis")
            val ledgers =
                listOf(
                    settlementLedger(merchant, matchRef, "100.00"),
                    settlementLedger(merchant, refundRef, "15.00", EventType.REFUND),
                    settlementLedger(merchant, mismatchRef, "38.00"),
                )
            val clearings =
                listOf(
                    settlementClearing(merchant, batchKey, matchRef, "100.00"),
                    settlementClearing(merchant, batchKey, refundRef, "15.00", EventType.REFUND),
                    settlementClearing(merchant, batchKey, mismatchRef, "40.00"),
                )
            val state = ingestAndAwaitBatch(merchant, batchKey, ledgers, clearings, BatchStatus.NEEDS_REVIEW)
            val oracle = evaluateSettlementOracle(merchant, clearings, ledgers)
            verifyBatchAndExportContracts(state.db.id.toString(), batchKey, oracle)
        }

    private suspend fun FixtureScope.createUsdMerchant(): MerchantDto =
        createMerchant(SettlementDataFactory.merchantRequest(currency = Currency.USD, payoutThreshold = "50.00"))

    private suspend fun FixtureScope.seedDisputeBatch(): DisputeFixture {
        val merchant = createUsdMerchant()
        val batchKey = SettlementDataFactory.uniqueToken("dispute-life")
        val matchRef = SettlementDataFactory.uniqueToken("dl-match")
        val adjustRef = SettlementDataFactory.uniqueToken("dl-adj")
        val writeOffRef = SettlementDataFactory.uniqueToken("dl-wo")
        val ledgers =
            listOf(
                settlementLedger(merchant, matchRef, "100.00"),
                settlementLedger(merchant, adjustRef, "75.00"),
            )
        val clearings =
            listOf(
                settlementClearing(merchant, batchKey, matchRef, "100.00"),
                settlementClearing(merchant, batchKey, adjustRef, "80.00"),
                settlementClearing(merchant, batchKey, writeOffRef, "20.00"),
            )
        val initial = ingestAndAwaitBatch(merchant, batchKey, ledgers, clearings, BatchStatus.NEEDS_REVIEW)
        return DisputeFixture(
            merchant = merchant,
            batchKey = batchKey,
            batchId = initial.db.id.toString(),
            adjustRef = adjustRef,
            writeOffRef = writeOffRef,
            adjustItemId = initial.items.first { it.paymentRef == adjustRef }.id,
            writeOffItemId = initial.items.first { it.paymentRef == writeOffRef }.id,
            ledgers = ledgers,
            clearings = clearings,
        )
    }

    private suspend fun verifyAdjustThenOpenCaseExcludes(fx: DisputeFixture) {
        step("Adjust discrepant item to 75.00 and verify inclusion in totals") {
            val adjustedBatch = resolveAdjust(fx.batchId, fx.adjustItemId, "75.00")
            val resolution = ItemResolution(OracleResolutionAction.ADJUST, BigDecimal("75.00"))
            val oracle =
                evaluateSettlementOracle(
                    fx.merchant,
                    fx.clearings,
                    fx.ledgers,
                    mapOf("${fx.adjustRef}:CAPTURE" to resolution),
                )
            assertBatchMatchesOracle(adjustedBatch, loadSettlementState(fx.batchKey).db, oracle)
        }
        step("Open discrepancy case on ADJUSTED item and verify exclusion drops grossCaptured back to 100.00") {
            val req = SettlementDataFactory.createCaseRequest("REOPENED_VARIANCE")
            val createdCase = WorkflowApiClient.openCase(fx.batchId, fx.adjustItemId, ANALYST, req).body()
            val afterCase = loadSettlementState(fx.batchKey)
            assertSoftly {
                withClue("Case status") { createdCase.status shouldBe CaseStatus.OPEN }
                withClue("Open case count") {
                    SuiteEnvironment.queries.countDiscrepancyCases(afterCase.db.id, "OPEN") shouldBe 1
                }
                withClue("Batch status with open case") { afterCase.api.status shouldBe BatchStatus.NEEDS_REVIEW }
                withClue("Item with open case excluded") {
                    afterCase.items.first { it.id == fx.adjustItemId }.includedInTotals shouldBe false
                }
                afterCase.api.grossCaptured.shouldEqualDecimalString(
                    BigDecimal("100.00"),
                    "grossCaptured excluding open case",
                )
            }
        }
    }

    private suspend fun verifyFinalResolutionAndSettle(fx: DisputeFixture) {
        step("Resolve ADJUST to 80.00 and WRITE_OFF acquirer-only item, verify READY_FOR_APPROVAL") {
            resolveAdjust(fx.batchId, fx.adjustItemId, "80.00")
            val writeOffReq = SettlementDataFactory.resolveItemRequest(ResolutionAction.WRITE_OFF)
            WorkflowApiClient.resolveItem(
                batchId = fx.batchId,
                itemId = fx.writeOffItemId,
                actorId = ANALYST,
                role = ActorRole.FINANCE_ANALYST,
                request = writeOffReq,
            )
            val ready = loadSettlementState(fx.batchKey)
            val resolutions =
                mapOf(
                    "${fx.adjustRef}:CAPTURE" to ItemResolution(OracleResolutionAction.ADJUST, BigDecimal("80.00")),
                    "${fx.writeOffRef}:CAPTURE" to ItemResolution(OracleResolutionAction.WRITE_OFF),
                )
            val finalOracle = evaluateSettlementOracle(fx.merchant, fx.clearings, fx.ledgers, resolutions)
            assertSoftly {
                withClue("Open cases auto-closed on resolve") {
                    SuiteEnvironment.queries.countDiscrepancyCases(ready.db.id, "OPEN") shouldBe 0
                }
                assertBatchMatchesOracle(ready.api, ready.db, finalOracle)
                assertItemsMatchOracle(ready.items, finalOracle)
            }
        }
        step("Approve and settle batch") {
            val idemKey = SettlementDataFactory.idempotencyKey("dl-apr")
            val approved =
                WorkflowApiClient
                    .approveBatch(fx.batchId, APPROVER, ActorRole.FINANCE_APPROVER, idemKey)
                    .body()
            val settled = WorkflowApiClient.settleBatch(fx.batchId, APPROVER, ActorRole.FINANCE_APPROVER).body()
            assertSoftly {
                withClue("Approved status") { approved.status shouldBe BatchStatus.APPROVED }
                withClue("Settled status") { settled.status shouldBe BatchStatus.SETTLED }
                settled.netPayout.shouldEqualDecimalString(
                    approved.netPayout.toBigDecimal(),
                    "SETTLED netPayout matches APPROVED",
                )
            }
        }
    }

    private suspend fun verifyBatchAndExportContracts(
        batchId: String,
        batchKey: String,
        oracle: OracleBatchExpectation,
    ) {
        val validator = SuiteEnvironment.openApiValidator()
        step("Validate batch and items endpoints against OpenAPI contract") {
            val batchResp = BatchesApiClient.getById(batchId)
            val itemsResp = BatchesApiClient.listItems(batchId, pageSize = SETTLEMENT_ITEM_PAGE_SIZE)
            validator.assertResponseValid("GET", "/api/v1/batches/$batchId", batchResp)
            validator.assertResponseValid(
                "GET",
                "/api/v1/batches/$batchId/items?pageSize=$SETTLEMENT_ITEM_PAGE_SIZE",
                itemsResp,
            )
        }
        step("Trigger, poll, contract-check, and verify async XLSX export with Apache POI") {
            val triggerResp = ExportsApiClient.triggerXlsxExport(batchId)
            validator.assertResponseValid("POST", "/api/v1/batches/$batchId/exports", triggerResp)
            val exportId = triggerResp.body().id
            val readyJob = SuiteEnvironment.awaitExportReady(exportId)
            val jobResp = ExportsApiClient.getExportJob(readyJob.id)
            validator.assertResponseValid("GET", "/api/v1/exports/$exportId", jobResp)
            val downloadResp = ExportsApiClient.downloadExport(exportId)
            validator.assertResponseValid("GET", "/api/v1/exports/$exportId/download", downloadResp)
            withClue("XLSX download content-type") { downloadResp.contentType.shouldNotBeNull() }
            assertXlsxMatchesOracle(downloadResp.body(), batchKey, oracle)
        }
        step("Download, contract-check, and verify synchronous CSV summary") {
            val csvResp = ExportsApiClient.downloadSummaryCsv(batchId)
            validator.assertResponseValid("GET", "/api/v1/batches/$batchId/summary.csv", csvResp)
            assertCsvMatchesOracle(csvResp.body(), batchKey, oracle)
        }
    }

    private suspend fun resolveAdjust(
        batchId: String,
        itemId: String,
        amount: String,
    ) = WorkflowApiClient
        .resolveItem(
            batchId = batchId,
            itemId = itemId,
            actorId = ANALYST,
            role = ActorRole.FINANCE_ANALYST,
            request = SettlementDataFactory.resolveItemRequest(ResolutionAction.ADJUST, amount),
        ).body()

    private data class DisputeFixture(
        val merchant: MerchantDto,
        val batchKey: String,
        val batchId: String,
        val adjustRef: String,
        val writeOffRef: String,
        val adjustItemId: String,
        val writeOffItemId: String,
        val ledgers: List<LedgerPostingMessage>,
        val clearings: List<AcquirerClearingMessage>,
    )

    private companion object {
        private const val ANALYST = "qa-analyst-settlement"
        private const val APPROVER = "qa-approver-settlement"
    }
}
