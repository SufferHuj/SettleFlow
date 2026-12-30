package io.github.sufferhuj.settleflow.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.jackson.JacksonConverter
import kotlinx.coroutines.delay
import java.io.IOException

object KtorClientFactory {
    private const val DEFAULT_MAX_RETRIES = 2
    private const val RETRY_DELAY_MS = 200L
    private const val BYTES_PER_MIB = 1024L * 1024L
    private const val DEFAULT_MAX_BYTES = 16L * BYTES_PER_MIB
    private const val BAD_GATEWAY = 502
    private const val SERVICE_UNAVAILABLE = 503
    private const val GATEWAY_TIMEOUT = 504

    val IDEMPOTENT_METHODS: Set<HttpMethod> = setOf(HttpMethod.Get, HttpMethod.Head, HttpMethod.Options)
    val TRANSIENT_STATUSES: Set<Int> = setOf(BAD_GATEWAY, SERVICE_UNAVAILABLE, GATEWAY_TIMEOUT)
    private val TEXTUAL_MEDIA_MARKERS = listOf("json", "text", "yaml", "csv")

    data class ClientOptions(
        val baseUrl: String,
        val connectTimeoutMs: Long,
        val requestTimeoutMs: Long,
        val maxResponseBytes: Long = DEFAULT_MAX_BYTES,
        val defaultHeaders: Map<String, String> = emptyMap(),
        val engine: HttpClientEngine? = null,
    )

    fun create(options: ClientOptions): HttpClient {
        val configure: io.ktor.client.HttpClientConfig<*>.() -> Unit = {
            expectSuccess = false
            install(ContentNegotiation) {
                register(ContentType.Application.Json, JacksonConverter(JsonMapper.shared))
            }
            install(HttpTimeout) {
                connectTimeoutMillis = options.connectTimeoutMs
                requestTimeoutMillis = options.requestTimeoutMs
                socketTimeoutMillis = options.requestTimeoutMs
            }
            defaultRequest {
                url(options.baseUrl.trimEnd('/') + "/")
                contentType(ContentType.Application.Json)
                options.defaultHeaders.forEach { (name, value) -> header(name, value) }
            }
        }
        return if (options.engine != null) {
            HttpClient(options.engine, configure)
        } else {
            HttpClient(CIO, configure)
        }
    }

    fun shouldRetry(
        method: HttpMethod,
        statusCode: Int,
    ): Boolean = method in IDEMPOTENT_METHODS && statusCode in TRANSIENT_STATUSES

    suspend fun executeWithPolicy(
        method: HttpMethod,
        maxResponseBytes: Long = DEFAULT_MAX_BYTES,
        expectedStatus: HttpStatusCode? = null,
        maxRetries: Int = DEFAULT_MAX_RETRIES,
        callBlock: suspend () -> HttpResponse,
    ): Triple<HttpResponse, ByteArray, String> {
        val attempts = if (method in IDEMPOTENT_METHODS) maxRetries + 1 else 1
        val response = executeWithRetries(method, attempts, callBlock)
        val bytes = response.readRawBytes()
        if (bytes.size.toLong() > maxResponseBytes) {
            throw AssertionError(
                "Response body size ${bytes.size} bytes exceeds safety cap $maxResponseBytes bytes",
            )
        }
        val text = bytes.toString(Charsets.UTF_8)
        attachExchange(method, response, text)
        if (expectedStatus != null && response.status != expectedStatus) {
            throw AssertionError(
                "Expected HTTP ${expectedStatus.value} for ${method.value} ${response.call.request.url} " +
                    "but got ${response.status.value}. Body: ${SecretRedactor.redactBody(text)}",
            )
        }
        return Triple(response, bytes, text)
    }

    private suspend fun executeWithRetries(
        method: HttpMethod,
        attempts: Int,
        callBlock: suspend () -> HttpResponse,
    ): HttpResponse {
        var lastIoError: IOException? = null
        var attempt = 0
        while (attempt < attempts) {
            attempt++
            try {
                val response = callBlock()
                if (!shouldRetry(method, response.status.value) || attempt >= attempts) {
                    return response
                }
                delay(RETRY_DELAY_MS * attempt)
            } catch (ex: IOException) {
                lastIoError = ex
                if (method !in IDEMPOTENT_METHODS || attempt >= attempts) {
                    throw ex
                }
                delay(RETRY_DELAY_MS * attempt)
            }
        }
        throw lastIoError ?: IOException("Request failed after $attempts attempt(s)")
    }

    private fun attachExchange(
        method: HttpMethod,
        response: HttpResponse,
        responseText: String,
    ) {
        val reqHeaders =
            SecretRedactor.redactHeaders(
                response.call.request.headers
                    .entries()
                    .associate { (k, v) -> k to v.joinToString(",") },
            )
        val resHeaders =
            SecretRedactor.redactHeaders(
                response.headers
                    .entries()
                    .associate { (k, v) -> k to v.joinToString(",") },
            )
        val url =
            SecretRedactor.redactText(
                response.call.request.url
                    .toString(),
            )
        val summary =
            buildString {
                appendLine("${method.value} $url -> ${response.status.value}")
                appendLine("Request Headers: $reqHeaders")
                appendLine("Response Headers: $resHeaders")
                val cType = response.headers[HttpHeaders.ContentType].orEmpty()
                val isTextual = TEXTUAL_MEDIA_MARKERS.any { marker -> marker in cType }
                if (isTextual) {
                    appendLine("Response Body: ${SecretRedactor.redactBody(responseText)}")
                } else {
                    appendLine("Response Body: <binary ${responseText.length} chars, $cType>")
                }
            }
        attachText("HTTP ${method.value} ${response.status.value}", summary)
    }
}
