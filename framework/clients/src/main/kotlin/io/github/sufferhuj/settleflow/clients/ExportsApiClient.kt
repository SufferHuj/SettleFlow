package io.github.sufferhuj.settleflow.clients

import com.fasterxml.jackson.core.type.TypeReference
import io.github.sufferhuj.settleflow.core.ApiResponse
import io.github.sufferhuj.settleflow.models.ExportJobDto
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode

open class ExportsApi(
    clientProvider: () -> HttpClient,
    maxResponseBytesProvider: () -> Long,
) : SettleFlowApiBase(clientProvider, maxResponseBytesProvider) {
    suspend fun triggerXlsxExport(
        batchId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.Accepted,
    ): ApiResponse<ExportJobDto> =
        executePostJson(null, EXPORT_TYPE, expectedStatus) {
            appendEncodedSegments("api", "v1", "batches", batchId, "exports")
        }

    suspend fun getExportJob(
        exportId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<ExportJobDto> =
        executeGetJson(EXPORT_TYPE, expectedStatus) {
            url { appendEncodedSegments("api", "v1", "exports", exportId) }
        }

    suspend fun downloadExport(
        exportId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<ByteArray> =
        executeGetBytes(expectedStatus) {
            url { appendEncodedSegments("api", "v1", "exports", exportId, "download") }
            header(HttpHeaders.Accept, XLSX_CONTENT_TYPE)
        }

    suspend fun downloadSummaryCsv(
        batchId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<String> =
        executeGet(expectedStatus) {
            url { appendEncodedSegments("api", "v1", "batches", batchId, "summary.csv") }
            header(HttpHeaders.Accept, CSV_CONTENT_TYPE)
        }

    private companion object {
        private const val XLSX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        private const val CSV_CONTENT_TYPE = "text/csv"
        private val EXPORT_TYPE = object : TypeReference<ExportJobDto>() {}
    }
}

object ExportsApiClient : ExportsApi(
    clientProvider = { SettleFlowApiClientHolder.sharedClientRef },
    maxResponseBytesProvider = { SettleFlowApiClientHolder.sharedMaxResponseBytes },
)
