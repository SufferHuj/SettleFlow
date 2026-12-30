package io.github.sufferhuj.settleflow.suites.assertions

import io.github.sufferhuj.settleflow.core.ApiResponse
import io.github.sufferhuj.settleflow.database.BatchDbSnapshot
import io.github.sufferhuj.settleflow.models.BatchDto
import io.github.sufferhuj.settleflow.models.Currency
import io.github.sufferhuj.settleflow.models.ErrorDto
import io.github.sufferhuj.settleflow.models.ItemDto
import io.github.sufferhuj.settleflow.oracle.MatchedItemExpectation
import io.github.sufferhuj.settleflow.oracle.OracleBatchExpectation
import io.github.sufferhuj.settleflow.oracle.TotalsExpectation
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.inspectors.forAll
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotBeBlank
import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.time.LocalDate

private val EXPECTED_XLSX_ITEM_HEADERS =
    listOf("paymentRef", "eventType", "matchStatus", "effectiveAmount", "includedInTotals")

private const val EXPECTED_CSV_HEADER =
    "batch_key,settlement_date,currency,status,gross_captured,total_refunds," +
        "total_chargebacks,processing_fees,rolling_reserve,net_payout,payout_decision"

private const val CSV_COLUMN_COUNT = 11
private const val CSV_COL_BATCH_KEY = 0
private const val CSV_COL_SETTLEMENT_DATE = 1
private const val CSV_COL_CURRENCY = 2
private const val CSV_COL_STATUS = 3
private const val CSV_COL_GROSS = 4
private const val CSV_COL_REFUNDS = 5
private const val CSV_COL_CHARGEBACKS = 6
private const val CSV_COL_FEES = 7
private const val CSV_COL_RESERVE = 8
private const val CSV_COL_NET = 9
private const val CSV_COL_PAYOUT_DECISION = 10

private const val XLSX_COL_PAYMENT_REF = 0
private const val XLSX_COL_EVENT_TYPE = 1
private const val XLSX_COL_MATCH_STATUS = 2
private const val XLSX_COL_EFFECTIVE_AMOUNT = 3
private const val XLSX_COL_INCLUDED = 4

private data class XlsxItemRow(
    val paymentRef: String,
    val eventType: String,
    val matchStatus: String,
    val effectiveAmount: String,
    val includedInTotals: Boolean?,
    val includedInTotalsRaw: String,
)

fun BigDecimal.shouldEqualDecimal(
    expected: BigDecimal,
    label: String,
) {
    withClue("$label: expected ${expected.toPlainString()} but got ${this.toPlainString()}") {
        this.compareTo(expected) shouldBe 0
    }
}

fun String.shouldEqualDecimalString(
    expected: BigDecimal,
    label: String,
    checkScale: Boolean = true,
) {
    val parsed =
        withClue("$label: '$this' must be a valid decimal string") {
            this.toBigDecimalOrNull().shouldNotBeNull()
        }
    parsed.shouldEqualDecimal(expected, label)
    if (checkScale) {
        withClue(
            "$label scale: expected '${expected.toPlainString()}' (scale ${expected.scale()}) " +
                "but got '$this' (scale ${parsed.scale()})",
        ) {
            parsed.scale() shouldBe expected.scale()
        }
    }
}

fun assertProblem(
    response: ApiResponse<*>,
    expectedStatus: Int,
    expectedCode: String,
): ErrorDto {
    val parsed = runCatching { response.bodyAs(ErrorDto::class.java) }.getOrNull()
    return assertSoftly {
        withClue("HTTP status mismatch; rawBody=${response.rawBody}") {
            response.status.value shouldBe expectedStatus
        }
        val error =
            withClue("Response body must be valid ErrorDto JSON; rawBody=${response.rawBody}") {
                parsed.shouldNotBeNull()
            }
        withClue("ErrorDto.code mismatch; rawBody=${response.rawBody}") {
            error.code shouldBe expectedCode
        }
        withClue("ErrorDto.message must not be blank; rawBody=${response.rawBody}") {
            error.message.shouldNotBeBlank()
        }
        error
    }
}

fun assertBatchMatchesOracle(
    batch: BatchDto,
    db: BatchDbSnapshot,
    oracle: OracleBatchExpectation,
) {
    assertSoftly {
        withClue("API batch.id must match DB id") { batch.id shouldBe db.id.toString() }
        withClue("API batch.status") { batch.status.name shouldBe oracle.expectedBatchStatus.name }
        withClue("DB batch.status") { db.status shouldBe oracle.expectedBatchStatus.name }
        assertApiTotalsMatch(batch, oracle.totals)
        assertDbTotalsMatch(db, oracle.totals)
        withClue("API batch.payoutDecision") {
            batch.payoutDecision?.name shouldBe oracle.control.payoutDecision.name
        }
        withClue("DB batch.payoutDecision") {
            db.payoutDecision shouldBe oracle.control.payoutDecision.name
        }
    }
}

fun assertItemsMatchOracle(
    items: List<ItemDto>,
    oracle: OracleBatchExpectation,
) {
    val actualByKey = items.associateBy { item -> item.paymentRef to item.eventType.name }
    assertSoftly {
        withClue("Duplicate (paymentRef, eventType) rows returned by API") {
            actualByKey.size shouldBe items.size
        }
        withClue("Item count mismatch against oracle") {
            items.size shouldBe oracle.items.size
        }
        oracle.items.forAll { expected ->
            val key = expected.paymentRef to expected.eventType.name
            val actual =
                withClue("Missing API item for $key") {
                    actualByKey[key].shouldNotBeNull()
                }
            assertSingleItemMatches(actual, expected, key.toString())
        }
    }
}

fun assertXlsxMatchesOracle(
    bytes: ByteArray,
    batchKey: String,
    oracle: OracleBatchExpectation,
    expectedCurrency: Currency? = null,
) {
    withClue("XLSX payload must not be empty for batchKey='$batchKey'") {
        bytes.shouldNotBeEmpty()
    }
    XSSFWorkbook(ByteArrayInputStream(bytes)).use { workbook ->
        val summarySheet =
            withClue("XLSX must contain 'Summary' sheet") {
                workbook.getSheet("Summary").shouldNotBeNull()
            }
        val itemsSheet =
            withClue("XLSX must contain 'Items' sheet") {
                workbook.getSheet("Items").shouldNotBeNull()
            }
        assertXlsxSummary(summarySheet, batchKey, oracle, expectedCurrency)
        assertXlsxItems(itemsSheet, oracle.items)
    }
}

fun assertCsvMatchesOracle(
    csv: String,
    batchKey: String,
    oracle: OracleBatchExpectation,
    expectedCurrency: Currency? = null,
    expectedSettlementDate: LocalDate? = null,
) {
    val lines =
        csv
            .lineSequence()
            .map(String::trimEnd)
            .filter(String::isNotBlank)
            .toList()
    withClue("CSV must contain header + 1 summary row, got ${lines.size} line(s)") {
        lines.size shouldBe 2
    }
    val columns = lines[1].split(',')
    withClue("CSV row column count; row='${lines[1]}'") {
        columns.size shouldBe CSV_COLUMN_COUNT
    }
    assertSoftly {
        withClue("CSV header mismatch") {
            lines[0] shouldBe EXPECTED_CSV_HEADER
        }
        withClue("CSV batch_key") { columns[CSV_COL_BATCH_KEY] shouldBe batchKey }
        if (expectedSettlementDate != null) {
            withClue("CSV settlement_date") {
                columns[CSV_COL_SETTLEMENT_DATE] shouldBe expectedSettlementDate.toString()
            }
        } else {
            withClue("CSV settlement_date must not be blank") {
                columns[CSV_COL_SETTLEMENT_DATE].shouldNotBeBlank()
            }
        }
        if (expectedCurrency != null) {
            withClue("CSV currency") { columns[CSV_COL_CURRENCY] shouldBe expectedCurrency.name }
        } else {
            withClue("CSV currency must not be blank") {
                columns[CSV_COL_CURRENCY].shouldNotBeBlank()
            }
        }
        withClue("CSV status") { columns[CSV_COL_STATUS] shouldBe oracle.expectedBatchStatus.name }
        assertCsvTotals(columns, oracle.totals)
        withClue("CSV payout_decision") {
            columns[CSV_COL_PAYOUT_DECISION] shouldBe oracle.control.payoutDecision.name
        }
    }
}

private fun assertApiTotalsMatch(
    batch: BatchDto,
    totals: TotalsExpectation,
) {
    batch.grossCaptured.shouldEqualDecimalString(totals.grossCaptured, "API grossCaptured")
    batch.totalRefunds.shouldEqualDecimalString(totals.totalRefunds, "API totalRefunds")
    batch.totalChargebacks.shouldEqualDecimalString(totals.totalChargebacks, "API totalChargebacks")
    batch.processingFees.shouldEqualDecimalString(totals.processingFees, "API processingFees")
    batch.rollingReserve.shouldEqualDecimalString(totals.rollingReserve, "API rollingReserve")
    batch.netPayout.shouldEqualDecimalString(totals.netPayout, "API netPayout")
}

private fun assertDbTotalsMatch(
    db: BatchDbSnapshot,
    totals: TotalsExpectation,
) {
    db.grossCaptured.shouldEqualDecimal(totals.grossCaptured, "DB grossCaptured")
    db.totalRefunds.shouldEqualDecimal(totals.totalRefunds, "DB totalRefunds")
    db.totalChargebacks.shouldEqualDecimal(totals.totalChargebacks, "DB totalChargebacks")
    db.processingFees.shouldEqualDecimal(totals.processingFees, "DB processingFees")
    db.rollingReserve.shouldEqualDecimal(totals.rollingReserve, "DB rollingReserve")
    db.netPayout.shouldEqualDecimal(totals.netPayout, "DB netPayout")
}

private fun assertCsvTotals(
    columns: List<String>,
    totals: TotalsExpectation,
) {
    columns[CSV_COL_GROSS].shouldEqualDecimalString(totals.grossCaptured, "CSV gross_captured")
    columns[CSV_COL_REFUNDS].shouldEqualDecimalString(totals.totalRefunds, "CSV total_refunds")
    columns[CSV_COL_CHARGEBACKS].shouldEqualDecimalString(totals.totalChargebacks, "CSV total_chargebacks")
    columns[CSV_COL_FEES].shouldEqualDecimalString(totals.processingFees, "CSV processing_fees")
    columns[CSV_COL_RESERVE].shouldEqualDecimalString(totals.rollingReserve, "CSV rolling_reserve")
    columns[CSV_COL_NET].shouldEqualDecimalString(totals.netPayout, "CSV net_payout")
}

private fun assertSingleItemMatches(
    actual: ItemDto,
    expected: MatchedItemExpectation,
    label: String,
) {
    withClue("$label matchStatus") { actual.matchStatus.name shouldBe expected.matchStatus.name }
    withClue("$label includedInTotals") { actual.includedInTotals shouldBe expected.includedInTotals }
    val expectedAmount = expected.effectiveAmount
    if (expectedAmount == null) {
        withClue("$label effectiveAmount must be null") { actual.effectiveAmount.shouldBeNull() }
    } else {
        val raw = withClue("$label effectiveAmount must not be null") { actual.effectiveAmount.shouldNotBeNull() }
        // API ItemResponse.effectiveAmount calls stripTrailingZeros().toPlainString() in EventAndItemRepository
        raw.shouldEqualDecimalString(expectedAmount, "$label effectiveAmount", checkScale = false)
    }
}

private fun assertXlsxSummary(
    sheet: Sheet,
    batchKey: String,
    oracle: OracleBatchExpectation,
    expectedCurrency: Currency?,
) {
    val entries =
        (0..sheet.lastRowNum)
            .mapNotNull { idx -> sheet.getRow(idx) }
            .map { row -> readCellAsString(row.getCell(0)) to readCellAsString(row.getCell(1)) }
    val duplicateKeys =
        entries
            .groupingBy { it.first }
            .eachCount()
            .filterValues { it > 1 }
            .keys
    withClue("XLSX Summary contains duplicate key(s): $duplicateKeys") {
        duplicateKeys.shouldBeEmpty()
    }
    val summary = entries.toMap()
    assertSoftly {
        withClue("XLSX Summary batchKey") { summary["batchKey"] shouldBe batchKey }
        if (expectedCurrency != null) {
            withClue("XLSX Summary currency") { summary["currency"] shouldBe expectedCurrency.name }
        }
        withClue("XLSX Summary status") { summary["status"] shouldBe oracle.expectedBatchStatus.name }
        withClue("XLSX Summary payoutDecision") {
            summary["payoutDecision"] shouldBe oracle.control.payoutDecision.name
        }
        assertSummaryDecimal(summary, "grossCaptured", oracle.totals.grossCaptured)
        assertSummaryDecimal(summary, "totalRefunds", oracle.totals.totalRefunds)
        assertSummaryDecimal(summary, "totalChargebacks", oracle.totals.totalChargebacks)
        assertSummaryDecimal(summary, "processingFees", oracle.totals.processingFees)
        assertSummaryDecimal(summary, "rollingReserve", oracle.totals.rollingReserve)
        assertSummaryDecimal(summary, "netPayout", oracle.totals.netPayout)
    }
}

private fun assertSummaryDecimal(
    summary: Map<String, String>,
    key: String,
    expected: BigDecimal,
) {
    val raw = withClue("XLSX Summary missing key '$key'") { summary[key].shouldNotBeNull() }
    raw.shouldEqualDecimalString(expected, "XLSX Summary $key")
}

private fun assertXlsxItems(
    sheet: Sheet,
    expectedItems: List<MatchedItemExpectation>,
) {
    val headerRow = withClue("XLSX Items header row missing") { sheet.getRow(0).shouldNotBeNull() }
    val headers = EXPECTED_XLSX_ITEM_HEADERS.indices.map { idx -> readCellAsString(headerRow.getCell(idx)) }
    val rows =
        (1..sheet.lastRowNum)
            .mapNotNull { idx -> sheet.getRow(idx) }
            .map { row ->
                val includedCell = row.getCell(XLSX_COL_INCLUDED)
                XlsxItemRow(
                    paymentRef = readCellAsString(row.getCell(XLSX_COL_PAYMENT_REF)),
                    eventType = readCellAsString(row.getCell(XLSX_COL_EVENT_TYPE)),
                    matchStatus = readCellAsString(row.getCell(XLSX_COL_MATCH_STATUS)),
                    effectiveAmount = readCellAsString(row.getCell(XLSX_COL_EFFECTIVE_AMOUNT)),
                    includedInTotals = readCellAsBoolean(includedCell),
                    includedInTotalsRaw = readCellAsString(includedCell),
                )
            }
    val rowsByKey = rows.associateBy { row -> row.paymentRef to row.eventType }
    assertSoftly {
        withClue("XLSX Items header mismatch") { headers shouldBe EXPECTED_XLSX_ITEM_HEADERS }
        withClue("XLSX Items duplicate (paymentRef, eventType) rows") { rowsByKey.size shouldBe rows.size }
        withClue("XLSX Items row count mismatch") { rows.size shouldBe expectedItems.size }
        expectedItems.forAll { expected ->
            val key = expected.paymentRef to expected.eventType.name
            val actual = withClue("XLSX Items missing row for $key") { rowsByKey[key].shouldNotBeNull() }
            assertSingleXlsxItemMatches(actual, expected, key.toString())
        }
    }
}

private fun assertSingleXlsxItemMatches(
    actual: XlsxItemRow,
    expected: MatchedItemExpectation,
    label: String,
) {
    withClue("XLSX $label matchStatus") { actual.matchStatus shouldBe expected.matchStatus.name }
    withClue("XLSX $label includedInTotals must be valid boolean, got '${actual.includedInTotalsRaw}'") {
        val parsed = actual.includedInTotals.shouldNotBeNull()
        parsed shouldBe expected.includedInTotals
    }
    val expectedAmount = expected.effectiveAmount
    if (expectedAmount == null) {
        withClue("XLSX $label effectiveAmount must be empty") { actual.effectiveAmount shouldBe "" }
    } else {
        actual.effectiveAmount.shouldEqualDecimalString(expectedAmount, "XLSX $label effectiveAmount")
    }
}

private fun readCellAsString(cell: Cell?): String =
    when (cell?.cellType) {
        CellType.STRING -> cell.stringCellValue
        CellType.NUMERIC -> BigDecimal.valueOf(cell.numericCellValue).stripTrailingZeros().toPlainString()
        CellType.BOOLEAN -> cell.booleanCellValue.toString()
        CellType.BLANK, null -> ""
        else -> cell.toString()
    }

private fun readCellAsBoolean(cell: Cell?): Boolean? =
    when (cell?.cellType) {
        CellType.BOOLEAN -> cell.booleanCellValue
        CellType.STRING -> cell.stringCellValue.toBooleanStrictOrNull()
        else -> null
    }
