package io.github.sufferhuj.settleflow.clients

import com.fasterxml.jackson.core.type.TypeReference
import io.github.sufferhuj.settleflow.core.ApiResponse
import io.github.sufferhuj.settleflow.core.EnvConfig
import io.github.sufferhuj.settleflow.core.JsonMapper
import io.github.sufferhuj.settleflow.core.KtorClientFactory
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

/**
 * Shared HTTP client base for the SettleFlow API host.
 * Strictly one HttpClient (and connection pool) lives in the companion object.
 */
open class SettleFlowApiBase {
    protected val client: HttpClient
        get() = sharedClient

    protected val maxResponseBytes: Long
        get() = sharedConfig.httpMaxResponseBytes

    protected suspend fun executeGet(
        path: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
        builder: HttpRequestBuilder.() -> Unit = {},
    ): ApiResponse<String> =
        execute(HttpMethod.Get, expectedStatus, { it }) {
            client.get {
                url(path)
                builder()
            }
        }

    protected suspend fun <T> executeGetJson(
        path: String,
        typeRef: TypeReference<T>,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
        builder: HttpRequestBuilder.() -> Unit = {},
    ): ApiResponse<T> =
        execute(HttpMethod.Get, expectedStatus, { JsonMapper.shared.readValue(it, typeRef) }) {
            client.get {
                url(path)
                builder()
            }
        }

    protected suspend fun <T> executePostJson(
        path: String,
        body: Any? = null,
        typeRef: TypeReference<T>,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
        headers: Map<String, String> = emptyMap(),
    ): ApiResponse<T> =
        execute(HttpMethod.Post, expectedStatus, { JsonMapper.shared.readValue(it, typeRef) }) {
            client.post {
                url(path)
                contentType(ContentType.Application.Json)
                headers.forEach { (k, v) -> header(k, v) }
                if (body != null) {
                    setBody(body)
                }
            }
        }

    protected suspend fun executeDelete(
        path: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.NoContent,
    ): ApiResponse<Unit> =
        execute(HttpMethod.Delete, expectedStatus, { }) {
            client.delete { url(path) }
        }

    private suspend fun <T> execute(
        method: HttpMethod,
        expectedStatus: HttpStatusCode?,
        deserializer: (String) -> T,
        block: suspend () -> io.ktor.client.statement.HttpResponse,
    ): ApiResponse<T> {
        val (response, bytes, text) =
            KtorClientFactory.executeWithPolicy(
                method = method,
                maxResponseBytes = maxResponseBytes,
                expectedStatus = expectedStatus,
                callBlock = block,
            )
        val headers =
            response.headers
                .entries()
                .associate { (k, v) -> k to v.joinToString(",") }
        return ApiResponse(response.status, headers, text, bytes, deserializer)
    }

    companion object {
        private val sharedConfig: EnvConfig by lazy { EnvConfig.load() }

        private val sharedClient: HttpClient by lazy {
            KtorClientFactory.create(
                KtorClientFactory.ClientOptions(
                    baseUrl = sharedConfig.settleflowBaseUrl,
                    connectTimeoutMs = sharedConfig.httpConnectTimeoutMs,
                    requestTimeoutMs = sharedConfig.httpRequestTimeoutMs,
                    maxResponseBytes = sharedConfig.httpMaxResponseBytes,
                ),
            )
        }
    }
}
