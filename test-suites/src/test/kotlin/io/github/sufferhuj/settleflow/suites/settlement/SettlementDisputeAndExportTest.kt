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
import io.github.sufferhuj.settleflow.oracle.OracleMatchStatus
import io.github.sufferhuj.settleflow.oracle.OraclePayoutDecision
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
import io.github.sufferhuj.settleflow.suites.assertions.shouldEqualDecimal
import io.github.sufferhuj.settleflow.suites.assertions.shouldEqualDecimalString
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.github.sufferhuj.settleflow.testdata.FixtureScope
import io.github.sufferhuj.settleflow.testdata.SettlementDataFactory
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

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
            val amtItem =
                withClue("Expected AMOUNT_MISMATCH item in batch '$batchKey'") {
                    initial.items.singleOrNull { it.matchStatus == MatchStatus.AMOUNT_MISMATCH }.shouldNotBeNull()
                }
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
            val reResolveCtx =
                ReResolveContext(
                    merchant = merchant,
                    batchKey = batchKey,
                    batchId = batchId,
                    amtItemId = amtItem.id,
                    amtRef = amtRef,
                    clearings = clearings,
                    ledgers = ledgers,
                    approvedNetPayout = approved.netPayout.toBigDecimal(),
                )
            verifyReResolveOutcome(reResolveCtx, "80.00", APPROVER, "unchanged 80.00")
            verifyReResolveOutcome(reResolveCtx, "90.00", null, "changed 90.00")
        }

    private suspend fun verifyReResolveOutcome(
        ctx: ReResolveContext,
        adjustedAmount: String,
        expectedApprovedBy: String?,
        label: String,
    ) {
        val updatedApi =
            step("Re-resolve item to $label") {
                resolveAdjust(ctx.batchId, ctx.amtItemId, adjustedAmount)
            }
        val updatedDb = loadSettlementState(ctx.batchKey).db
        val oracle =
            evaluateSettlementOracle(
                merchant = ctx.merchant,
                clearingEvents = ctx.clearings,
                ledgerPostings = ctx.ledgers,
                resolutions =
                    mapOf(
                        "${ctx.amtRef}:CAPTURE" to
                            ItemResolution(OracleResolutionAction.ADJUST, BigDecimal(adjustedAmount)),
                    ),
                previousBatchStatus = OracleBatchStatus.APPROVED,
                previousNetPayout = ctx.approvedNetPayout,
            )
        assertSoftly {
            assertBatchMatchesOracle(updatedApi, updatedDb, oracle)
            if (expectedApprovedBy == null) {
                withClue("API approvedBy cleared on rollback") { updatedApi.approvedBy.shouldBeNull() }
                withClue("DB approvedBy cleared on rollback") { updatedDb.approvedBy.shouldBeNull() }
            } else {
                withClue("API approvedBy retained when netPayout unchanged") {
                    updatedApi.approvedBy shouldBe expectedApprovedBy
                }
                withClue("DB approvedBy retained when netPayout unchanged") {
                    updatedDb.approvedBy shouldBe expectedApprovedBy
                }
            }
        }
    }

    @Test
    @Feature(Features.DISPUTES_AND_RECALCULATION)
    @Story(Stories.CASE_EXCLUSION_RESOLUTION)
    @Severity(SeverityLevel.CRITICAL)
    @Description(SettlementDescriptions.DISPUTE_RECALCULATION)
    fun `corrective Kafka ledger posting reconciles NEEDS_REVIEW batch to READY_FOR_APPROVAL`() =
        SuiteEnvironment.runE2eTest(layer = Layers.SETTLEMENT) {
            val merchant = createUsdMerchant()
            val batchKey = SettlementDataFactory.uniqueToken("kafka-res")
            val matchRef = SettlementDataFactory.uniqueToken("kr-match")
            val misRef = SettlementDataFactory.uniqueToken("kr-mis")
            val baseTime = Instant.now().truncatedTo(ChronoUnit.SECONDS)
            val initialLedgers =
                listOf(
                    settlementLedger(merchant, matchRef, "100.00", updatedAt = baseTime),
                    settlementLedger(merchant, misRef, "75.00", updatedAt = baseTime),
                )
            val clearings =
                listOf(
                    settlementClearing(merchant, batchKey, matchRef, "100.00"),
                    settlementClearing(merchant, batchKey, misRef, "80.00"),
                )
            val initial = ingestAndAwaitBatch(merchant, batchKey, initialLedgers, clearings, BatchStatus.NEEDS_REVIEW)
            val initialOracle = evaluateSettlementOracle(merchant, clearings, initialLedgers)
            assertSoftly {
                assertBatchMatchesOracle(initial.api, initial.db, initialOracle)
                assertItemsMatchOracle(initial.items, initialOracle)
            }
            val correctiveLedger = settlementLedger(merchant, misRef, "80.00", updatedAt = baseTime.plusSeconds(60))
            val resolved =
                step("Publish corrective LedgerPostingEvent matching 80.00 and await READY_FOR_APPROVAL") {
                    publishLedgerPosting(correctiveLedger)
                    SuiteEnvironment.awaitLedgerAmount(misRef, BigDecimal("80.00"))
                    SuiteEnvironment.awaitBatchStatus(batchKey, BatchStatus.READY_FOR_APPROVAL)
                    loadSettlementState(batchKey)
                }
            val correctedLedgers = listOf(initialLedgers[0], correctiveLedger)
            val resolvedOracle = evaluateSettlementOracle(merchant, clearings, correctedLedgers)
            assertSoftly {
                assertBatchMatchesOracle(resolved.api, resolved.db, resolvedOracle)
                assertItemsMatchOracle(resolved.items, resolvedOracle)
            }
        }

    @Test
    @Feature(Features.DISPUTES_AND_RECALCULATION)
    @Story(Stories.CASE_EXCLUSION_RESOLUTION)
    @Severity(SeverityLevel.CRITICAL)
    @Description(SettlementDescriptions.DISPUTE_RECALCULATION)
    fun `dispute recalculation flips payoutDecision CARRIED_FORWARD to PAYOUT_SCHEDULED to DEBIT_REQUIRED`() =
        SuiteEnvironment.runE2eTest(layer = Layers.SETTLEMENT) {
            val fx = seedPayoutFlipFixture()
            val initialOracle = evaluateSettlementOracle(fx.merchant, fx.clearings, fx.ledgers)
            assertPayoutFlipState(
                stepLabel = "Verify initial CARRIED_FORWARD (netPayout 60.00)",
                batchKey = fx.batchKey,
                expectedDecision = OraclePayoutDecision.CARRIED_FORWARD,
                oracle = initialOracle,
            )
            step("ADJUST capture to 50.00 flipping decision to PAYOUT_SCHEDULED (netPayout 110.00)") {
                resolveAdjust(fx.batchId, fx.capItemId, "50.00")
                val midOracle =
                    evaluateSettlementOracle(
                        merchant = fx.merchant,
                        clearingEvents = fx.clearings,
                        ledgerPostings = fx.ledgers,
                        resolutions =
                            mapOf(
                                "${fx.capRef}:CAPTURE" to
                                    ItemResolution(OracleResolutionAction.ADJUST, BigDecimal("50.00")),
                            ),
                    )
                assertPayoutFlipState(
                    stepLabel = "Mid-dispute PAYOUT_SCHEDULED",
                    batchKey = fx.batchKey,
                    expectedDecision = OraclePayoutDecision.PAYOUT_SCHEDULED,
                    oracle = midOracle,
                )
            }
            step("ADJUST refund to 150.00 flipping decision to DEBIT_REQUIRED (netPayout -40.00)") {
                resolveAdjust(fx.batchId, fx.refundItemId, "150.00")
                val finalOracle =
                    evaluateSettlementOracle(
                        merchant = fx.merchant,
                        clearingEvents = fx.clearings,
                        ledgerPostings = fx.ledgers,
                        resolutions =
                            mapOf(
                                "${fx.capRef}:CAPTURE" to
                                    ItemResolution(OracleResolutionAction.ADJUST, BigDecimal("50.00")),
                                "${fx.refundRef}:REFUND" to
                                    ItemResolution(OracleResolutionAction.ADJUST, BigDecimal("150.00")),
                            ),
                    )
                assertPayoutFlipState(
                    stepLabel = "Final DEBIT_REQUIRED",
                    batchKey = fx.batchKey,
                    expectedDecision = OraclePayoutDecision.DEBIT_REQUIRED,
                    oracle = finalOracle,
                )
            }
        }

    private suspend fun FixtureScope.seedPayoutFlipFixture(): PayoutFlipFixture {
        val merchant =
            createMerchant(
                SettlementDataFactory.merchantRequest(
                    currency = Currency.USD,
                    interchangeBps = 0,
                    fixedFeeMinor = 0,
                    rollingReserveBps = 0,
                    payoutThreshold = "100.00",
                    highValueThreshold = "500.00",
                ),
            )
        val batchKey = SettlementDataFactory.uniqueToken("flip-dec")
        val matchRef = SettlementDataFactory.uniqueToken("fd-match")
        val capRef = SettlementDataFactory.uniqueToken("fd-cap")
        val refundRef = SettlementDataFactory.uniqueToken("fd-ref")
        val ledgers =
            listOf(
                settlementLedger(merchant, matchRef, "60.00"),
                settlementLedger(merchant, capRef, "100.00"),
                settlementLedger(merchant, refundRef, "140.00", EventType.REFUND),
            )
        val clearings =
            listOf(
                settlementClearing(merchant, batchKey, matchRef, "60.00"),
                settlementClearing(merchant, batchKey, capRef, "120.00"),
                settlementClearing(merchant, batchKey, refundRef, "150.00", EventType.REFUND),
            )
        val initial = ingestAndAwaitBatch(merchant, batchKey, ledgers, clearings, BatchStatus.NEEDS_REVIEW)
        val capItem =
            withClue("Expected item for $capRef") {
                initial.items.singleOrNull { it.paymentRef == capRef }.shouldNotBeNull()
            }
        val refundItem =
            withClue("Expected item for $refundRef") {
                initial.items.singleOrNull { it.paymentRef == refundRef }.shouldNotBeNull()
            }
        return PayoutFlipFixture(
            merchant = merchant,
            batchKey = batchKey,
            batchId = initial.db.id.toString(),
            capRef = capRef,
            refundRef = refundRef,
            capItemId = capItem.id,
            refundItemId = refundItem.id,
            ledgers = ledgers,
            clearings = clearings,
        )
    }

    private suspend fun assertPayoutFlipState(
        stepLabel: String,
        batchKey: String,
        expectedDecision: OraclePayoutDecision,
        oracle: OracleBatchExpectation,
    ) {
        val state = loadSettlementState(batchKey)
        assertSoftly {
            withClue(stepLabel) { oracle.control.payoutDecision shouldBe expectedDecision }
            assertBatchMatchesOracle(state.api, state.db, oracle)
            assertItemsMatchOracle(state.items, oracle)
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
            val settlementDate =
                withClue("Expected non-empty clearing list for batch '$batchKey'") {
                    clearings.firstOrNull().shouldNotBeNull()
                }.occurredAt
                    .atOffset(ZoneOffset.UTC)
                    .toLocalDate()
            verifyBatchAndExportContracts(
                batchId = state.db.id.toString(),
                batchKey = batchKey,
                oracle = oracle,
                currency = merchant.currency,
                settlementDate = settlementDate,
            )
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
        val adjustItem =
            withClue("Expected item for $adjustRef") {
                initial.items.singleOrNull { it.paymentRef == adjustRef }.shouldNotBeNull()
            }
        val writeOffItem =
            withClue("Expected item for $writeOffRef") {
                initial.items.singleOrNull { it.paymentRef == writeOffRef }.shouldNotBeNull()
            }
        return DisputeFixture(
            merchant = merchant,
            batchKey = batchKey,
            batchId = initial.db.id.toString(),
            adjustRef = adjustRef,
            writeOffRef = writeOffRef,
            adjustItemId = adjustItem.id,
            writeOffItemId = writeOffItem.id,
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
                    merchant = fx.merchant,
                    clearingEvents = fx.clearings,
                    ledgerPostings = fx.ledgers,
                    resolutions = mapOf("${fx.adjustRef}:CAPTURE" to resolution),
                )
            assertBatchMatchesOracle(adjustedBatch, loadSettlementState(fx.batchKey).db, oracle)
        }
        step("Open discrepancy case on ADJUSTED item and verify exclusion against full oracle totals") {
            val req = SettlementDataFactory.createCaseRequest("REOPENED_VARIANCE")
            val createdCase = WorkflowApiClient.openCase(fx.batchId, fx.adjustItemId, ANALYST, req).body()
            val afterCase = loadSettlementState(fx.batchKey)
            // DiscrepancyRecalculationOracle overrides openCaseRefs when ADJUST is passed, so evaluate totals
            // with openCaseRefs only and overlay the retained ADJUSTED item metadata for item assertions.
            val openCaseOracle =
                evaluateSettlementOracle(
                    merchant = fx.merchant,
                    clearingEvents = fx.clearings,
                    ledgerPostings = fx.ledgers,
                    openCaseRefs = setOf("${fx.adjustRef}:CAPTURE"),
                )
            val expectedItemsWhileOpen =
                openCaseOracle.copy(
                    items =
                        openCaseOracle.items.map { item ->
                            if (item.paymentRef == fx.adjustRef) {
                                item.copy(
                                    matchStatus = OracleMatchStatus.ADJUSTED,
                                    effectiveAmount = BigDecimal("75.00"),
                                    includedInTotals = false,
                                    hasOpenCase = true,
                                )
                            } else {
                                item
                            }
                        },
                )
            assertSoftly {
                withClue("Case status") { createdCase.status shouldBe CaseStatus.OPEN }
                withClue("Open case count") {
                    SuiteEnvironment.queries.countDiscrepancyCases(afterCase.db.id, "OPEN") shouldBe 1
                }
                withClue("Item with open case excluded") {
                    afterCase.items.singleOrNull { it.id == fx.adjustItemId }?.includedInTotals shouldBe false
                }
                assertBatchMatchesOracle(afterCase.api, afterCase.db, openCaseOracle)
                assertItemsMatchOracle(afterCase.items, expectedItemsWhileOpen)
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
            val finalOracle =
                evaluateSettlementOracle(
                    merchant = fx.merchant,
                    clearingEvents = fx.clearings,
                    ledgerPostings = fx.ledgers,
                    resolutions = resolutions,
                )
            assertSoftly {
                withClue("Open cases auto-closed on resolve") {
                    SuiteEnvironment.queries.countDiscrepancyCases(ready.db.id, "OPEN") shouldBe 0
                }
                withClue("Closed case count after auto-close") {
                    SuiteEnvironment.queries.countDiscrepancyCases(ready.db.id, "CLOSED") shouldBe 1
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
            val settledDb = loadSettlementState(fx.batchKey).db
            assertSoftly {
                withClue("Approved status") { approved.status shouldBe BatchStatus.APPROVED }
                withClue("Settled API status") { settled.status shouldBe BatchStatus.SETTLED }
                withClue("Settled DB status") { settledDb.status shouldBe BatchStatus.SETTLED.name }
                settled.netPayout.shouldEqualDecimalString(
                    approved.netPayout.toBigDecimal(),
                    "SETTLED API netPayout matches APPROVED",
                )
                settledDb.netPayout.shouldEqualDecimal(
                    approved.netPayout.toBigDecimal(),
                    "SETTLED DB netPayout matches APPROVED",
                )
            }
        }
    }

    private suspend fun verifyBatchAndExportContracts(
        batchId: String,
        batchKey: String,
        oracle: OracleBatchExpectation,
        currency: Currency,
        settlementDate: LocalDate,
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
            val contentType = withClue("XLSX download content-type") { downloadResp.contentType.shouldNotBeNull() }
            withClue("XLSX content-type must be OOXML spreadsheet, got '$contentType'") {
                contentType shouldStartWith XLSX_CONTENT_TYPE
            }
            assertXlsxMatchesOracle(downloadResp.body(), batchKey, oracle, expectedCurrency = currency)
        }
        step("Download, contract-check, and verify synchronous CSV summary") {
            val csvResp = ExportsApiClient.downloadSummaryCsv(batchId)
            validator.assertResponseValid("GET", "/api/v1/batches/$batchId/summary.csv", csvResp)
            assertCsvMatchesOracle(
                csv = csvResp.body(),
                batchKey = batchKey,
                oracle = oracle,
                expectedCurrency = currency,
                expectedSettlementDate = settlementDate,
            )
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

    private data class ReResolveContext(
        val merchant: MerchantDto,
        val batchKey: String,
        val batchId: String,
        val amtItemId: String,
        val amtRef: String,
        val clearings: List<AcquirerClearingMessage>,
        val ledgers: List<LedgerPostingMessage>,
        val approvedNetPayout: BigDecimal,
    )

    private data class PayoutFlipFixture(
        val merchant: MerchantDto,
        val batchKey: String,
        val batchId: String,
        val capRef: String,
        val refundRef: String,
        val capItemId: String,
        val refundItemId: String,
        val ledgers: List<LedgerPostingMessage>,
        val clearings: List<AcquirerClearingMessage>,
    )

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
        private const val XLSX_CONTENT_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    }
}
