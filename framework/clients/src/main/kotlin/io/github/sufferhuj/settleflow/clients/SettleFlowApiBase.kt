package io.github.sufferhuj.settleflow.clients

import com.fasterxml.jackson.core.type.TypeReference
import io.github.sufferhuj.settleflow.core.ApiResponse
import io.github.sufferhuj.settleflow.core.EnvConfig
import io.github.sufferhuj.settleflow.core.JsonMapper
import io.github.sufferhuj.settleflow.core.KtorClientFactory
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import java.util.TreeMap

/**
 * Shared HTTP client base for the SettleFlow API host.
 *
 * Production `object` clients share a single CIO [HttpClient] pool managed by [KtorClientFactory]
 * (which registers a JVM shutdown hook for graceful release). Tests can pass a `MockEngine`-backed
 * client via the constructor providers without mutating global state.
 *
 * JSON deserialization uses [JsonMapper.shared] (lenient on unknown fields for forward-compatible
 * DTO reads); contract tests asserting strict schema compliance should use [OpenApiContractValidator]
 * or [JsonMapper.strict].
 */
open class SettleFlowApiBase(
    private val clientProvider: () -> HttpClient = { sharedClient },
    private val maxResponseBytesProvider: () -> Long = { sharedConfig.httpMaxResponseBytes },
) {
    protected val client: HttpClient
        get() = clientProvider()

    protected val maxResponseBytes: Long
        get() = maxResponseBytesProvider()

    protected fun URLBuilder.appendEncodedSegments(vararg segments: String) {
        appendPathSegments(segments.toList(), encodeSlash = true)
    }

    protected suspend fun executeGet(
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
        builder: HttpRequestBuilder.() -> Unit,
    ): ApiResponse<String> = execute(HttpMethod.Get, expectedStatus, { it }, builder)

    protected suspend fun executeGetBytes(
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
        builder: HttpRequestBuilder.() -> Unit,
    ): ApiResponse<ByteArray> {
        val (response, bytes, text) =
            KtorClientFactory.executePrepared(
                client = client,
                method = HttpMethod.Get,
                maxResponseBytes = maxResponseBytes,
                expectedStatus = expectedStatus,
                requestBuilder = builder,
            )
        return ApiResponse(response.status, caseInsensitiveHeaders(response), text, bytes) { bytes }
    }

    protected suspend fun <T> executeGetJson(
        typeRef: TypeReference<T>,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
        builder: HttpRequestBuilder.() -> Unit,
    ): ApiResponse<T> = execute(HttpMethod.Get, expectedStatus, { JsonMapper.shared.readValue(it, typeRef) }, builder)

    protected suspend fun <T> executePostJson(
        body: Any? = null,
        typeRef: TypeReference<T>,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
        headers: Map<String, String> = emptyMap(),
        urlBuilder: URLBuilder.() -> Unit,
    ): ApiResponse<T> =
        execute(HttpMethod.Post, expectedStatus, { JsonMapper.shared.readValue(it, typeRef) }) {
            url { urlBuilder() }
            headers.forEach { (k, v) -> header(k, v) }
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }

    protected suspend fun executeDelete(
        expectedStatus: HttpStatusCode? = HttpStatusCode.NoContent,
        urlBuilder: URLBuilder.() -> Unit,
    ): ApiResponse<Unit> =
        execute(HttpMethod.Delete, expectedStatus, { }) {
            url { urlBuilder() }
        }

    private suspend fun <T> execute(
        method: HttpMethod,
        expectedStatus: HttpStatusCode?,
        deserializer: (String) -> T,
        requestBuilder: HttpRequestBuilder.() -> Unit,
    ): ApiResponse<T> {
        val (response, bytes, text) =
            KtorClientFactory.executePrepared(
                client = client,
                method = method,
                maxResponseBytes = maxResponseBytes,
                expectedStatus = expectedStatus,
                requestBuilder = requestBuilder,
            )
        return ApiResponse(response.status, caseInsensitiveHeaders(response), text, bytes, deserializer)
    }

    private fun caseInsensitiveHeaders(response: io.ktor.client.statement.HttpResponse): Map<String, String> =
        TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER).apply {
            response.headers.entries().forEach { (k, v) ->
                put(k, v.joinToString(","))
            }
        }

    companion object {
        private val sharedConfig: EnvConfig by lazy { EnvConfig.load() }

        @Volatile
        private var sharedClientInitialized = false

        private val sharedClient: HttpClient by lazy {
            sharedClientInitialized = true
            KtorClientFactory.create(
                KtorClientFactory.ClientOptions(
                    baseUrl = sharedConfig.settleflowBaseUrl,
                    connectTimeoutMs = sharedConfig.httpConnectTimeoutMs,
                    requestTimeoutMs = sharedConfig.httpRequestTimeoutMs,
                    maxResponseBytes = sharedConfig.httpMaxResponseBytes,
                ),
            )
        }

        fun closeSharedClient() {
            if (sharedClientInitialized) {
                sharedClient.close()
            }
        }
    }
}
