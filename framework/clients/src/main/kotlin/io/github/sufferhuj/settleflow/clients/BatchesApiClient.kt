package io.github.sufferhuj.settleflow.clients

import com.fasterxml.jackson.core.type.TypeReference
import io.github.sufferhuj.settleflow.core.ApiResponse
import io.github.sufferhuj.settleflow.models.BatchDto
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.CaseDto
import io.github.sufferhuj.settleflow.models.ItemDto
import io.github.sufferhuj.settleflow.models.MatchStatus
import io.github.sufferhuj.settleflow.models.PageDto
import io.ktor.client.HttpClient
import io.ktor.client.request.parameter
import io.ktor.http.HttpStatusCode

open class BatchesApi(
    clientProvider: () -> HttpClient,
    maxResponseBytesProvider: () -> Long,
) : SettleFlowApiBase(clientProvider, maxResponseBytesProvider) {
    suspend fun list(
        merchantId: String? = null,
        status: BatchStatus? = null,
        page: Int? = null,
        pageSize: Int? = null,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<PageDto<BatchDto>> =
        executeGetJson(BATCH_PAGE_TYPE, expectedStatus) {
            url { appendEncodedSegments("api", "v1", "batches") }
            parameter("merchantId", merchantId)
            parameter("status", status?.name)
            parameter("page", page)
            parameter("pageSize", pageSize)
        }

    suspend fun getById(
        batchId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<BatchDto> =
        executeGetJson(BATCH_TYPE, expectedStatus) {
            url { appendEncodedSegments("api", "v1", "batches", batchId) }
        }

    suspend fun delete(
        batchId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.NoContent,
    ): ApiResponse<Unit> =
        executeDelete(expectedStatus) {
            appendEncodedSegments("api", "v1", "batches", batchId)
        }

    suspend fun listItems(
        batchId: String,
        matchStatus: MatchStatus? = null,
        paymentRef: String? = null,
        page: Int? = null,
        pageSize: Int? = null,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<PageDto<ItemDto>> =
        executeGetJson(ITEM_PAGE_TYPE, expectedStatus) {
            url { appendEncodedSegments("api", "v1", "batches", batchId, "items") }
            parameter("matchStatus", matchStatus?.name)
            parameter("paymentRef", paymentRef)
            parameter("page", page)
            parameter("pageSize", pageSize)
        }

    suspend fun getItem(
        batchId: String,
        itemId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<ItemDto> =
        executeGetJson(ITEM_TYPE, expectedStatus) {
            url { appendEncodedSegments("api", "v1", "batches", batchId, "items", itemId) }
        }

    suspend fun listCases(
        batchId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<List<CaseDto>> =
        executeGetJson(CASE_LIST_TYPE, expectedStatus) {
            url { appendEncodedSegments("api", "v1", "batches", batchId, "cases") }
        }

    private companion object {
        private val BATCH_TYPE = object : TypeReference<BatchDto>() {}
        private val BATCH_PAGE_TYPE = object : TypeReference<PageDto<BatchDto>>() {}
        private val ITEM_TYPE = object : TypeReference<ItemDto>() {}
        private val ITEM_PAGE_TYPE = object : TypeReference<PageDto<ItemDto>>() {}
        private val CASE_LIST_TYPE = object : TypeReference<List<CaseDto>>() {}
    }
}

object BatchesApiClient : BatchesApi(
    clientProvider = { SettleFlowApiClientHolder.sharedClientRef },
    maxResponseBytesProvider = { SettleFlowApiClientHolder.sharedMaxResponseBytes },
)
