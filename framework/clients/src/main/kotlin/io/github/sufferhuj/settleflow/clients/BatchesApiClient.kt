package io.github.sufferhuj.settleflow.clients

import com.fasterxml.jackson.core.type.TypeReference
import io.github.sufferhuj.settleflow.core.ApiResponse
import io.github.sufferhuj.settleflow.models.ActorRole
import io.github.sufferhuj.settleflow.models.BatchDto
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.CaseDto
import io.github.sufferhuj.settleflow.models.CreateCaseDto
import io.github.sufferhuj.settleflow.models.ExportJobDto
import io.github.sufferhuj.settleflow.models.ItemDto
import io.github.sufferhuj.settleflow.models.MatchStatus
import io.github.sufferhuj.settleflow.models.PageDto
import io.github.sufferhuj.settleflow.models.ResolveItemDto
import io.ktor.client.request.parameter
import io.ktor.http.HttpStatusCode

object BatchesApiClient : SettleFlowApiBase() {
    private const val PATH = "api/v1/batches"
    private val BATCH_TYPE = object : TypeReference<BatchDto>() {}
    private val BATCH_PAGE_TYPE = object : TypeReference<PageDto<BatchDto>>() {}
    private val ITEM_TYPE = object : TypeReference<ItemDto>() {}
    private val ITEM_PAGE_TYPE = object : TypeReference<PageDto<ItemDto>>() {}
    private val CASE_LIST_TYPE = object : TypeReference<List<CaseDto>>() {}

    suspend fun list(
        merchantId: String? = null,
        status: BatchStatus? = null,
        page: Int? = null,
        pageSize: Int? = null,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<PageDto<BatchDto>> =
        executeGetJson(PATH, BATCH_PAGE_TYPE, expectedStatus) {
            parameter("merchantId", merchantId)
            parameter("status", status?.name)
            parameter("page", page)
            parameter("pageSize", pageSize)
        }

    suspend fun getById(
        batchId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<BatchDto> = executeGetJson("$PATH/$batchId", BATCH_TYPE, expectedStatus)

    suspend fun delete(
        batchId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.NoContent,
    ): ApiResponse<Unit> = executeDelete("$PATH/$batchId", expectedStatus)

    suspend fun listItems(
        batchId: String,
        matchStatus: MatchStatus? = null,
        paymentRef: String? = null,
        page: Int? = null,
        pageSize: Int? = null,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<PageDto<ItemDto>> =
        executeGetJson("$PATH/$batchId/items", ITEM_PAGE_TYPE, expectedStatus) {
            parameter("matchStatus", matchStatus?.name)
            parameter("paymentRef", paymentRef)
            parameter("page", page)
            parameter("pageSize", pageSize)
        }

    suspend fun getItem(
        batchId: String,
        itemId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<ItemDto> = executeGetJson("$PATH/$batchId/items/$itemId", ITEM_TYPE, expectedStatus)

    suspend fun listCases(
        batchId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<List<CaseDto>> = executeGetJson("$PATH/$batchId/cases", CASE_LIST_TYPE, expectedStatus)
}

object WorkflowApiClient : SettleFlowApiBase() {
    private const val PATH = "api/v1/batches"
    private val CASE_TYPE = object : TypeReference<CaseDto>() {}
    private val BATCH_TYPE = object : TypeReference<BatchDto>() {}

    suspend fun openCase(
        batchId: String,
        itemId: String,
        actorId: String,
        request: CreateCaseDto,
        expectedStatus: HttpStatusCode? = HttpStatusCode.Created,
    ): ApiResponse<CaseDto> =
        executePostJson(
            path = "$PATH/$batchId/items/$itemId/cases",
            body = request,
            typeRef = CASE_TYPE,
            expectedStatus = expectedStatus,
            headers = mapOf("X-Actor-Id" to actorId),
        )

    suspend fun resolveItem(
        batchId: String,
        itemId: String,
        actorId: String,
        role: ActorRole,
        request: ResolveItemDto,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<BatchDto> =
        executePostJson(
            path = "$PATH/$batchId/items/$itemId/resolve",
            body = request,
            typeRef = BATCH_TYPE,
            expectedStatus = expectedStatus,
            headers = mapOf("X-Actor-Id" to actorId, "X-Actor-Role" to role.name),
        )

    suspend fun approveBatch(
        batchId: String,
        actorId: String,
        role: ActorRole,
        idempotencyKey: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<BatchDto> =
        executePostJson(
            path = "$PATH/$batchId/approve",
            body = null,
            typeRef = BATCH_TYPE,
            expectedStatus = expectedStatus,
            headers =
                mapOf(
                    "X-Actor-Id" to actorId,
                    "X-Actor-Role" to role.name,
                    "Idempotency-Key" to idempotencyKey,
                ),
        )

    suspend fun settleBatch(
        batchId: String,
        actorId: String,
        role: ActorRole,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<BatchDto> =
        executePostJson(
            path = "$PATH/$batchId/settle",
            body = null,
            typeRef = BATCH_TYPE,
            expectedStatus = expectedStatus,
            headers = mapOf("X-Actor-Id" to actorId, "X-Actor-Role" to role.name),
        )
}

object ExportsApiClient : SettleFlowApiBase() {
    private val EXPORT_TYPE = object : TypeReference<ExportJobDto>() {}

    suspend fun triggerXlsxExport(
        batchId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.Accepted,
    ): ApiResponse<ExportJobDto> = executePostJson("api/v1/batches/$batchId/exports", null, EXPORT_TYPE, expectedStatus)

    suspend fun getExportJob(
        exportId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<ExportJobDto> = executeGetJson("api/v1/exports/$exportId", EXPORT_TYPE, expectedStatus)

    suspend fun downloadExport(
        exportId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<String> = executeGet("api/v1/exports/$exportId/download", expectedStatus)

    suspend fun downloadSummaryCsv(
        batchId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<String> = executeGet("api/v1/batches/$batchId/summary.csv", expectedStatus)
}
