package io.github.sufferhuj.settleflow.sut.service

import io.github.sufferhuj.settleflow.sut.db.DatabaseFactory
import io.github.sufferhuj.settleflow.sut.domain.ApiException
import io.github.sufferhuj.settleflow.sut.domain.BatchRecord
import io.github.sufferhuj.settleflow.sut.domain.BatchStatus
import io.github.sufferhuj.settleflow.sut.domain.ExportJobRecord
import io.github.sufferhuj.settleflow.sut.domain.ExportJobResponse
import io.github.sufferhuj.settleflow.sut.domain.ExportStatus
import io.github.sufferhuj.settleflow.sut.domain.ItemRecord
import io.github.sufferhuj.settleflow.sut.domain.SettlementCalculator
import io.github.sufferhuj.settleflow.sut.repo.BatchRepository
import io.github.sufferhuj.settleflow.sut.repo.CaseAndExportRepository
import io.github.sufferhuj.settleflow.sut.repo.EventAndItemRepository
import io.github.sufferhuj.settleflow.sut.repo.toResponse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.sql.SQLException
import java.time.Instant
import java.util.UUID

class ExportService(
    private val db: DatabaseFactory,
    ioDispatcher: CoroutineDispatcher,
) : Closeable {
    private val logger = LoggerFactory.getLogger(ExportService::class.java)
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    fun triggerXlsxExport(batchId: UUID): ExportJobResponse {
        val job =
            db.inTransaction { conn ->
                val batch =
                    BatchRepository.findById(conn, batchId)
                        ?: throw ApiException(HTTP_NOT_FOUND, "BATCH_NOT_FOUND", "Batch $batchId not found")
                ensureExportable(batch)
                CaseAndExportRepository.insertExportJob(
                    conn,
                    ExportJobRecord(
                        id = UUID.randomUUID(),
                        batchId = batchId,
                        status = ExportStatus.PENDING,
                        fileName = "settlement-${batch.batchKey}.xlsx",
                        contentType = XLSX_CONTENT_TYPE,
                        payload = null,
                        errorMessage = null,
                        createdAt = Instant.now(),
                        completedAt = null,
                    ),
                )
            }
        scope.launch { generateAsync(job.id, batchId) }
        return job.toResponse()
    }

    fun getExportJob(exportId: UUID): ExportJobResponse =
        db.inTransaction { conn ->
            CaseAndExportRepository.findExportJob(conn, exportId)?.toResponse()
                ?: throw ApiException(HTTP_NOT_FOUND, "EXPORT_NOT_FOUND", "Export $exportId not found")
        }

    fun downloadExport(exportId: UUID): Pair<ExportJobRecord, ByteArray> =
        db.inTransaction { conn ->
            val job =
                CaseAndExportRepository.findExportJob(conn, exportId)
                    ?: throw ApiException(HTTP_NOT_FOUND, "EXPORT_NOT_FOUND", "Export $exportId not found")
            val bytes = job.payload
            if (job.status != ExportStatus.READY || bytes == null) {
                throw ApiException(HTTP_CONFLICT, "EXPORT_NOT_READY", "Export $exportId is in status ${job.status}")
            }
            job to bytes
        }

    fun buildCsvSummary(batchId: UUID): Pair<String, String> =
        db.inTransaction { conn ->
            val batch =
                BatchRepository.findById(conn, batchId)
                    ?: throw ApiException(HTTP_NOT_FOUND, "BATCH_NOT_FOUND", "Batch $batchId not found")
            ensureExportable(batch)
            val s = batch.currency.scale
            val header =
                "batch_key,settlement_date,currency,status,gross_captured,total_refunds," +
                    "total_chargebacks,processing_fees,rolling_reserve,net_payout,payout_decision"
            val row =
                listOf(
                    batch.batchKey,
                    batch.settlementDate.toString(),
                    batch.currency.name,
                    batch.status.name,
                    SettlementCalculator.format(batch.grossCaptured, s),
                    SettlementCalculator.format(batch.totalRefunds, s),
                    SettlementCalculator.format(batch.totalChargebacks, s),
                    SettlementCalculator.format(batch.processingFees, s),
                    SettlementCalculator.format(batch.rollingReserve, s),
                    SettlementCalculator.format(batch.netPayout, s),
                    batch.payoutDecision?.name.orEmpty(),
                ).joinToString(",")
            "summary-${batch.batchKey}.csv" to "$header\n$row\n"
        }

    private fun generateAsync(
        jobId: UUID,
        batchId: UUID,
    ) {
        try {
            val (batch, items) =
                db.inTransaction { conn ->
                    val b = BatchRepository.findById(conn, batchId) ?: error("Batch $batchId disappeared")
                    b to EventAndItemRepository.listAllItemsForBatch(conn, batchId)
                }
            val bytes = buildXlsx(batch, items)
            db.inTransaction { conn -> CaseAndExportRepository.completeExportJob(conn, jobId, bytes) }
        } catch (ex: SQLException) {
            logger.error("Export {} failed with SQL error", jobId, ex)
            db.inTransaction { conn -> CaseAndExportRepository.failExportJob(conn, jobId, ex.message ?: "SQL error") }
        } catch (ex: IllegalStateException) {
            logger.error("Export {} failed", jobId, ex)
            db.inTransaction { conn ->
                CaseAndExportRepository.failExportJob(conn, jobId, ex.message ?: "Export error")
            }
        }
    }

    private fun buildXlsx(
        batch: BatchRecord,
        items: List<ItemRecord>,
    ): ByteArray {
        val scale = batch.currency.scale
        return XSSFWorkbook().use { wb ->
            val summary = wb.createSheet("Summary")
            val pairs =
                listOf(
                    "batchKey" to batch.batchKey,
                    "currency" to batch.currency.name,
                    "status" to batch.status.name,
                    "grossCaptured" to SettlementCalculator.format(batch.grossCaptured, scale),
                    "totalRefunds" to SettlementCalculator.format(batch.totalRefunds, scale),
                    "totalChargebacks" to SettlementCalculator.format(batch.totalChargebacks, scale),
                    "processingFees" to SettlementCalculator.format(batch.processingFees, scale),
                    "rollingReserve" to SettlementCalculator.format(batch.rollingReserve, scale),
                    "netPayout" to SettlementCalculator.format(batch.netPayout, scale),
                    "payoutDecision" to batch.payoutDecision?.name.orEmpty(),
                )
            pairs.forEachIndexed { idx, (k, v) ->
                val row = summary.createRow(idx)
                row.createCell(0).setCellValue(k)
                row.createCell(1).setCellValue(v)
            }

            val itemsSheet = wb.createSheet("Items")
            val headers = listOf("paymentRef", "eventType", "matchStatus", "effectiveAmount", "includedInTotals")
            val headerRow = itemsSheet.createRow(0)
            headers.forEachIndexed { idx, name -> headerRow.createCell(idx).setCellValue(name) }
            items.forEachIndexed { idx, item ->
                val row = itemsSheet.createRow(idx + 1)
                val formattedAmount = item.effectiveAmount?.let { SettlementCalculator.format(it, scale) }.orEmpty()
                val cells =
                    listOf(
                        item.paymentRef,
                        item.eventType.name,
                        item.matchStatus.name,
                        formattedAmount,
                    )
                cells.forEachIndexed { colIdx, text -> row.createCell(colIdx).setCellValue(text) }
                row.createCell(cells.size).setCellValue(item.includedInTotals)
            }
            ByteArrayOutputStream().use { out ->
                wb.write(out)
                out.toByteArray()
            }
        }
    }

    private fun ensureExportable(batch: BatchRecord) {
        if (batch.status in NON_EXPORTABLE_STATUSES) {
            throw ApiException(HTTP_CONFLICT, "EXPORT_NOT_AVAILABLE", "Export unavailable for status ${batch.status}")
        }
    }

    override fun close() {
        scope.cancel()
    }

    companion object {
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_CONFLICT = 409
        private const val XLSX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        private val NON_EXPORTABLE_STATUSES = setOf(BatchStatus.INGESTING, BatchStatus.GATE_FAILED)
    }
}
