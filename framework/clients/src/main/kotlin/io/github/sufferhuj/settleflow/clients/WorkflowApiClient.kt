package io.github.sufferhuj.settleflow.clients

import com.fasterxml.jackson.core.type.TypeReference
import io.github.sufferhuj.settleflow.core.ApiResponse
import io.github.sufferhuj.settleflow.models.ActorRole
import io.github.sufferhuj.settleflow.models.BatchDto
import io.github.sufferhuj.settleflow.models.CaseDto
import io.github.sufferhuj.settleflow.models.CreateCaseDto
import io.github.sufferhuj.settleflow.models.ResolveItemDto
import io.ktor.client.HttpClient
import io.ktor.http.HttpStatusCode

open class WorkflowApi(
    clientProvider: () -> HttpClient,
    maxResponseBytesProvider: () -> Long,
) : SettleFlowApiBase(clientProvider, maxResponseBytesProvider) {
    suspend fun openCase(
        batchId: String,
        itemId: String,
        actorId: String,
        request: CreateCaseDto,
        expectedStatus: HttpStatusCode? = HttpStatusCode.Created,
    ): ApiResponse<CaseDto> = openCaseWithHeaders(batchId, itemId, actorId, request, expectedStatus)

    suspend fun openCaseWithHeaders(
        batchId: String,
        itemId: String,
        actorId: String? = null,
        request: CreateCaseDto,
        expectedStatus: HttpStatusCode? = HttpStatusCode.Created,
    ): ApiResponse<CaseDto> =
        executePostJson(
            body = request,
            typeRef = CASE_TYPE,
            expectedStatus = expectedStatus,
            headers = headerMap("X-Actor-Id" to actorId),
        ) {
            appendEncodedSegments("api", "v1", "batches", batchId, "items", itemId, "cases")
        }

    suspend fun resolveItem(
        batchId: String,
        itemId: String,
        actorId: String,
        role: ActorRole,
        request: ResolveItemDto,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<BatchDto> = resolveItemWithHeaders(batchId, itemId, actorId, role.name, request, expectedStatus)

    suspend fun resolveItemWithHeaders(
        batchId: String,
        itemId: String,
        actorId: String? = null,
        role: String? = null,
        request: ResolveItemDto,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<BatchDto> =
        executePostJson(
            body = request,
            typeRef = BATCH_TYPE,
            expectedStatus = expectedStatus,
            headers = headerMap("X-Actor-Id" to actorId, "X-Actor-Role" to role),
        ) {
            appendEncodedSegments("api", "v1", "batches", batchId, "items", itemId, "resolve")
        }

    suspend fun approveBatch(
        batchId: String,
        actorId: String,
        role: ActorRole,
        idempotencyKey: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<BatchDto> = approveBatchWithHeaders(batchId, actorId, role.name, idempotencyKey, expectedStatus)

    suspend fun approveBatchWithHeaders(
        batchId: String,
        actorId: String? = null,
        role: String? = null,
        idempotencyKey: String? = null,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<BatchDto> =
        executePostJson(
            body = null,
            typeRef = BATCH_TYPE,
            expectedStatus = expectedStatus,
            headers =
                headerMap(
                    "X-Actor-Id" to actorId,
                    "X-Actor-Role" to role,
                    "Idempotency-Key" to idempotencyKey,
                ),
        ) {
            appendEncodedSegments("api", "v1", "batches", batchId, "approve")
        }

    suspend fun settleBatch(
        batchId: String,
        actorId: String,
        role: ActorRole,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<BatchDto> = settleBatchWithHeaders(batchId, actorId, role.name, expectedStatus)

    suspend fun settleBatchWithHeaders(
        batchId: String,
        actorId: String? = null,
        role: String? = null,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<BatchDto> =
        executePostJson(
            body = null,
            typeRef = BATCH_TYPE,
            expectedStatus = expectedStatus,
            headers = headerMap("X-Actor-Id" to actorId, "X-Actor-Role" to role),
        ) {
            appendEncodedSegments("api", "v1", "batches", batchId, "settle")
        }

    private fun headerMap(vararg entries: Pair<String, String?>): Map<String, String> =
        buildMap {
            entries.forEach { (key, value) ->
                if (value != null) {
                    put(key, value)
                }
            }
        }

    private companion object {
        private val CASE_TYPE = object : TypeReference<CaseDto>() {}
        private val BATCH_TYPE = object : TypeReference<BatchDto>() {}
    }
}

object WorkflowApiClient : WorkflowApi(
    clientProvider = { SettleFlowApiClientHolder.sharedClientRef },
    maxResponseBytesProvider = { SettleFlowApiClientHolder.sharedMaxResponseBytes },
)
