package io.github.sufferhuj.settleflow.clients

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.JsonNode
import io.github.sufferhuj.settleflow.core.EnvConfig
import io.github.sufferhuj.settleflow.core.JsonMapper
import io.github.sufferhuj.settleflow.core.KtorClientFactory
import io.github.sufferhuj.settleflow.core.SecretRedactor
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType

/**
 * Host client for WireMock Admin API (:8089).
 * Intentionally decoupled from [SettleFlowApiBase] so each host owns one HttpClient pool.
 *
 * Production usage goes through [WireMockAdminClient]; tests can instantiate [WireMockAdminApi]
 * directly with a `MockEngine`-backed [HttpClient].
 */
open class WireMockAdminApi(
    private val clientProvider: () -> HttpClient,
    private val maxResponseBytesProvider: () -> Long,
) {
    suspend fun health(): String {
        val (_, _, body) =
            execute(HttpMethod.Get, HttpStatusCode.OK) {
                url { appendPathSegments("__admin", "health") }
            }
        return body
    }

    suspend fun stubCaseTrackerError(
        statusCode: Int,
        message: String = "Simulated upstream failure",
        batchKey: String? = null,
        paymentRef: String? = null,
        fixedDelayMilliseconds: Int? = null,
        priority: Int = STUB_PRIORITY_HIGH,
    ): String {
        require(statusCode in HTTP_MIN_STATUS..HTTP_MAX_STATUS) {
            "statusCode must be in $HTTP_MIN_STATUS..$HTTP_MAX_STATUS, got $statusCode"
        }
        if (fixedDelayMilliseconds != null) {
            require(fixedDelayMilliseconds > 0) {
                "fixedDelayMilliseconds must be positive, got $fixedDelayMilliseconds"
            }
        }
        return createCaseTrackerStub(
            priority = priority,
            batchKey = batchKey,
            paymentRef = paymentRef,
            response =
                StubResponseSpec(
                    status = statusCode,
                    headers = mapOf("Content-Type" to "application/json"),
                    body = JsonMapper.shared.writeValueAsString(ErrorPayload(message)),
                    fixedDelayMilliseconds = fixedDelayMilliseconds,
                ),
        )
    }

    suspend fun stubCaseTrackerDelay(
        delayMs: Int,
        statusCode: Int = HttpStatusCode.Created.value,
        batchKey: String? = null,
        paymentRef: String? = null,
        caseId: String = DEFAULT_DELAYED_CASE_ID,
        caseUrl: String = DEFAULT_DELAYED_CASE_URL,
    ): String {
        require(delayMs > 0) { "delayMs must be positive, got $delayMs" }
        require(statusCode in HTTP_MIN_STATUS..HTTP_MAX_STATUS) {
            "statusCode must be in $HTTP_MIN_STATUS..$HTTP_MAX_STATUS, got $statusCode"
        }
        return createCaseTrackerStub(
            priority = STUB_PRIORITY_HIGH,
            batchKey = batchKey,
            paymentRef = paymentRef,
            response =
                StubResponseSpec(
                    status = statusCode,
                    headers = mapOf("Content-Type" to "application/json"),
                    body = JsonMapper.shared.writeValueAsString(CaseCreatedPayload(caseId, caseUrl)),
                    fixedDelayMilliseconds = delayMs,
                ),
        )
    }

    suspend fun deleteStub(mappingId: String) {
        require(mappingId.isNotBlank()) { "mappingId must not be blank" }
        val (response, _, body) =
            execute(HttpMethod.Delete, expectedStatus = null) {
                url { appendPathSegments(listOf("__admin", "mappings", mappingId), encodeSlash = true) }
            }
        if (response.status != HttpStatusCode.OK && response.status != HttpStatusCode.NotFound) {
            throw AssertionError(
                "Expected HTTP 200 or 404 deleting WireMock stub '$mappingId' " +
                    "but got ${response.status.value}. Body: ${SecretRedactor.redactBody(body)}",
            )
        }
    }

    /**
     * Wipes the global WireMock request journal. Avoid calling this in parallel test suites;
     * prefer [countCaseTrackerCalls] and [findCaseTrackerRequests] filtered by `batchKey`/`paymentRef`.
     */
    suspend fun resetRequests() {
        execute(HttpMethod.Post, HttpStatusCode.OK) {
            url { appendPathSegments("__admin", "requests", "reset") }
        }
    }

    suspend fun countCaseTrackerCalls(
        batchKey: String? = null,
        paymentRef: String? = null,
    ): Int {
        val payload = buildRequestCriteria(batchKey, paymentRef)
        val (_, _, body) =
            execute(HttpMethod.Post, HttpStatusCode.OK) {
                url { appendPathSegments("__admin", "requests", "count") }
                contentType(ContentType.Application.Json)
                setBody(payload)
            }
        return JsonMapper.shared
            .readTree(body)
            .path("count")
            .asInt()
    }

    suspend fun findCaseTrackerRequests(
        batchKey: String? = null,
        paymentRef: String? = null,
    ): List<JsonNode> {
        val payload = buildRequestCriteria(batchKey, paymentRef)
        val (_, _, body) =
            execute(HttpMethod.Post, HttpStatusCode.OK) {
                url { appendPathSegments("__admin", "requests", "find") }
                contentType(ContentType.Application.Json)
                setBody(payload)
            }
        val requestsNode = JsonMapper.shared.readTree(body).path("requests")
        return requestsNode.map { entry ->
            val rawRequestBody = entry.path("body").asText("")
            if (rawRequestBody.isBlank()) {
                JsonMapper.shared.missingNode()
            } else {
                JsonMapper.shared.readTree(rawRequestBody)
            }
        }
    }

    private suspend fun createCaseTrackerStub(
        priority: Int,
        batchKey: String?,
        paymentRef: String?,
        response: StubResponseSpec,
    ): String {
        val payload =
            StubMappingRequest(
                priority = priority,
                request = buildRequestCriteria(batchKey, paymentRef),
                response = response,
            )
        val (_, _, body) =
            execute(HttpMethod.Post, HttpStatusCode.Created) {
                url { appendPathSegments("__admin", "mappings") }
                contentType(ContentType.Application.Json)
                setBody(payload)
            }
        val id =
            JsonMapper.shared
                .readTree(body)
                .path("id")
                .asText("")
        check(id.isNotBlank()) { "WireMock did not return a non-blank stub mapping id" }
        return id
    }

    private fun buildRequestCriteria(
        batchKey: String?,
        paymentRef: String?,
    ): RequestCriteria {
        val patterns =
            buildList {
                if (batchKey != null) {
                    add(BodyPattern(JsonPathMatcher("$.batchKey", batchKey)))
                }
                if (paymentRef != null) {
                    add(BodyPattern(JsonPathMatcher("$.paymentRef", paymentRef)))
                }
            }.ifEmpty { null }
        return RequestCriteria(
            method = "POST",
            urlPath = CASE_TRACKER_PATH,
            bodyPatterns = patterns,
        )
    }

    private suspend fun execute(
        method: HttpMethod,
        expectedStatus: HttpStatusCode?,
        requestBuilder: HttpRequestBuilder.() -> Unit,
    ) = KtorClientFactory.executePrepared(
        client = clientProvider(),
        method = method,
        maxResponseBytes = maxResponseBytesProvider(),
        expectedStatus = expectedStatus,
        requestBuilder = requestBuilder,
    )

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private data class StubMappingRequest(
        val priority: Int,
        val request: RequestCriteria,
        val response: StubResponseSpec,
    )

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private data class RequestCriteria(
        val method: String,
        val urlPath: String,
        val bodyPatterns: List<BodyPattern>? = null,
    )

    private data class BodyPattern(
        val matchesJsonPath: JsonPathMatcher,
    )

    private data class JsonPathMatcher(
        val expression: String,
        val equalTo: String,
    )

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private data class StubResponseSpec(
        val status: Int,
        val headers: Map<String, String>,
        val body: String,
        val fixedDelayMilliseconds: Int? = null,
    )

    private data class ErrorPayload(
        val error: String,
    )

    private data class CaseCreatedPayload(
        val caseId: String,
        val caseUrl: String,
    )

    companion object {
        const val STUB_PRIORITY_HIGH = 1
        private const val CASE_TRACKER_PATH = "/external/cases"
        private const val HTTP_MIN_STATUS = 100
        private const val HTTP_MAX_STATUS = 599
        private const val DEFAULT_DELAYED_CASE_ID = "SF-DELAYED"
        private const val DEFAULT_DELAYED_CASE_URL = "http://localhost:8089/cases/SF-DELAYED"
    }
}

object WireMockAdminClient : WireMockAdminApi(
    clientProvider = { WireMockClientHolder.client },
    maxResponseBytesProvider = { WireMockClientHolder.config.httpMaxResponseBytes },
)

private object WireMockClientHolder {
    val config: EnvConfig by lazy { EnvConfig.load() }

    val client: HttpClient by lazy {
        KtorClientFactory.create(
            KtorClientFactory.ClientOptions(
                baseUrl = config.wiremockAdminUrl,
                connectTimeoutMs = config.httpConnectTimeoutMs,
                requestTimeoutMs = config.httpRequestTimeoutMs,
                maxResponseBytes = config.httpMaxResponseBytes,
            ),
        )
    }
}
