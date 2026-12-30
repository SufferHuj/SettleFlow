package io.github.sufferhuj.settleflow.core

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.serialization.jackson.JacksonConverter
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.delay
import kotlinx.io.readByteArray
import org.slf4j.LoggerFactory
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList

object KtorClientFactory {
    private const val DEFAULT_MAX_RETRIES = 2
    private const val RETRY_DELAY_MS = 200L
    private const val BYTES_PER_MIB = 1024L * 1024L
    private const val DEFAULT_MAX_BYTES = 16L * BYTES_PER_MIB
    private const val BAD_GATEWAY = 502
    private const val SERVICE_UNAVAILABLE = 503
    private const val GATEWAY_TIMEOUT = 504
    private const val MAX_REQUEST_BODY_LOG_BYTES = 64 * 1024

    val IDEMPOTENT_METHODS: Set<HttpMethod> = setOf(HttpMethod.Get, HttpMethod.Head, HttpMethod.Options)
    val TRANSIENT_STATUSES: Set<Int> = setOf(BAD_GATEWAY, SERVICE_UNAVAILABLE, GATEWAY_TIMEOUT)
    private val TEXTUAL_EXACT_MEDIA_TYPES =
        setOf(
            "application/json",
            "application/xml",
            "application/yaml",
            "application/x-yaml",
            "application/x-www-form-urlencoded",
            "application/csv",
        )

    private val logger = LoggerFactory.getLogger(KtorClientFactory::class.java)
    private val managedClients = CopyOnWriteArrayList<WeakReference<HttpClient>>()

    init {
        Runtime.getRuntime().addShutdownHook(
            Thread(
                {
                    managedClients.forEach { ref ->
                        ref.get()?.let(::closeQuietly)
                    }
                    managedClients.clear()
                },
                "settleflow-ktor-shutdown",
            ),
        )
    }

    private fun closeQuietly(client: HttpClient) {
        try {
            client.close()
        } catch (
            @Suppress("TooGenericExceptionCaught")
            ex: Exception,
        ) {
            logger.debug("Failed to close managed HttpClient during shutdown", ex)
        }
    }

    data class ClientOptions(
        val baseUrl: String,
        val connectTimeoutMs: Long,
        val requestTimeoutMs: Long,
        val maxResponseBytes: Long = DEFAULT_MAX_BYTES,
        val defaultHeaders: Map<String, String> = emptyMap(),
        val engine: HttpClientEngine? = null,
    )

    private class ResponseSizeGuardConfig {
        var maxResponseBytes: Long = DEFAULT_MAX_BYTES
    }

    private val responseSizeGuard =
        createClientPlugin("ResponseSizeGuard", ::ResponseSizeGuardConfig) {
            val maxBytes = pluginConfig.maxResponseBytes
            onResponse { response ->
                enforceContentLengthCap(response, maxBytes)
            }
        }

    fun create(options: ClientOptions): HttpClient {
        require(options.maxResponseBytes > 0L) {
            "maxResponseBytes must be positive, got ${options.maxResponseBytes}"
        }
        val configure: HttpClientConfig<*>.() -> Unit = {
            expectSuccess = false
            install(ContentNegotiation) {
                register(ContentType.Application.Json, JacksonConverter(JsonMapper.shared))
            }
            install(HttpTimeout) {
                connectTimeoutMillis = options.connectTimeoutMs
                requestTimeoutMillis = options.requestTimeoutMs
                socketTimeoutMillis = options.requestTimeoutMs
            }
            install(responseSizeGuard) {
                maxResponseBytes = options.maxResponseBytes
            }
            defaultRequest {
                url(options.baseUrl.trimEnd('/') + "/")
                options.defaultHeaders.forEach { (name, value) -> header(name, value) }
            }
        }
        return if (options.engine != null) {
            HttpClient(options.engine, configure)
        } else {
            HttpClient(CIO, configure).also(::registerManagedClient)
        }
    }

    fun shouldRetry(
        method: HttpMethod,
        statusCode: Int,
    ): Boolean = method in IDEMPOTENT_METHODS && statusCode in TRANSIENT_STATUSES

    /**
     * Streaming request execution using Ktor's `prepareRequest(...).execute { ... }` so response
     * bodies are NEVER fully buffered into `SavedHttpCall` before [maxResponseBytes] is enforced.
     */
    suspend fun executePrepared(
        client: HttpClient,
        method: HttpMethod,
        maxResponseBytes: Long = DEFAULT_MAX_BYTES,
        expectedStatus: HttpStatusCode? = null,
        maxRetries: Int = DEFAULT_MAX_RETRIES,
        requestBuilder: HttpRequestBuilder.() -> Unit,
    ): Triple<HttpResponse, ByteArray, String> {
        require(maxResponseBytes > 0L) { "maxResponseBytes must be positive, got $maxResponseBytes" }
        require(maxRetries >= 0) { "maxRetries must be non-negative, got $maxRetries" }
        val attempts = if (method in IDEMPOTENT_METHODS) maxRetries + 1 else 1
        var lastIoError: IOException? = null
        var attempt = 0
        while (attempt < attempts) {
            attempt++
            try {
                val result =
                    client
                        .prepareRequest {
                            this.method = method
                            requestBuilder()
                        }.execute { response ->
                            if (shouldRetry(method, response.status.value) && attempt < attempts) {
                                response.bodyAsChannel().cancel()
                                null
                            } else {
                                finalizeResponse(method, response, maxResponseBytes, expectedStatus)
                            }
                        }
                if (result != null) return result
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

    /**
     * Policy wrapper retained for callers passing a custom `callBlock`. Prefer [executePrepared]
     * for streaming safety against unbounded chunked responses without `Content-Length`.
     */
    suspend fun executeWithPolicy(
        method: HttpMethod,
        maxResponseBytes: Long = DEFAULT_MAX_BYTES,
        expectedStatus: HttpStatusCode? = null,
        maxRetries: Int = DEFAULT_MAX_RETRIES,
        callBlock: suspend () -> HttpResponse,
    ): Triple<HttpResponse, ByteArray, String> {
        require(maxResponseBytes > 0L) { "maxResponseBytes must be positive, got $maxResponseBytes" }
        require(maxRetries >= 0) { "maxRetries must be non-negative, got $maxRetries" }
        val attempts = if (method in IDEMPOTENT_METHODS) maxRetries + 1 else 1
        val response = executeWithRetries(method, attempts, callBlock)
        return finalizeResponse(method, response, maxResponseBytes, expectedStatus)
    }

    private suspend fun finalizeResponse(
        method: HttpMethod,
        response: HttpResponse,
        maxResponseBytes: Long,
        expectedStatus: HttpStatusCode?,
    ): Triple<HttpResponse, ByteArray, String> {
        val bytes = readBoundedBytes(response, maxResponseBytes)
        val cType = response.headers[HttpHeaders.ContentType].orEmpty()
        val isTextual = isTextualPayload(cType, bytes)
        val text = if (isTextual) bytes.toString(Charsets.UTF_8) else ""
        attachExchange(method, response, bytes, text, isTextual, cType)
        if (expectedStatus != null && response.status != expectedStatus) {
            val renderedBody =
                if (isTextual) {
                    SecretRedactor.redactBody(text)
                } else {
                    "<binary ${bytes.size} bytes, ${SecretRedactor.redactText(cType)}>"
                }
            val redactedUrl =
                SecretRedactor.redactText(
                    response.call.request.url
                        .toString(),
                )
            throw AssertionError(
                "Expected HTTP ${expectedStatus.value} for ${method.value} $redactedUrl " +
                    "but got ${response.status.value}. Body: $renderedBody",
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
                response.bodyAsChannel().cancel()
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

    private suspend fun enforceContentLengthCap(
        response: HttpResponse,
        maxResponseBytes: Long,
    ) {
        val contentLength = response.headers[HttpHeaders.ContentLength]?.trim()?.toLongOrNull() ?: return
        if (contentLength > maxResponseBytes) {
            response.bodyAsChannel().cancel(IllegalStateException("Response exceeded $maxResponseBytes bytes"))
            throw AssertionError(
                "Response Content-Length $contentLength bytes exceeds safety cap $maxResponseBytes bytes",
            )
        }
    }

    private suspend fun readBoundedBytes(
        response: HttpResponse,
        maxResponseBytes: Long,
    ): ByteArray {
        enforceContentLengthCap(response, maxResponseBytes)
        val channel = response.bodyAsChannel()
        val limit = if (maxResponseBytes == Long.MAX_VALUE) Long.MAX_VALUE else maxResponseBytes + 1L
        val bytes = channel.readBuffer(limit).readByteArray()
        if (bytes.size.toLong() > maxResponseBytes) {
            channel.cancel(IllegalStateException("Response exceeded $maxResponseBytes bytes"))
            throw AssertionError(
                "Response body size exceeds safety cap $maxResponseBytes bytes (read ${bytes.size} bytes)",
            )
        }
        return bytes
    }

    private fun isTextualPayload(
        contentType: String,
        bytes: ByteArray,
    ): Boolean {
        val mimeType = contentType.substringBefore(';').trim().lowercase()
        return if (mimeType.isNotEmpty()) {
            mimeType.startsWith("text/") ||
                mimeType in TEXTUAL_EXACT_MEDIA_TYPES ||
                mimeType.endsWith("+json") ||
                mimeType.endsWith("+xml")
        } else {
            bytes.none { byte -> byte == 0.toByte() }
        }
    }

    private fun attachExchange(
        method: HttpMethod,
        response: HttpResponse,
        bytes: ByteArray,
        responseText: String,
        isTextual: Boolean,
        contentType: String,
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
        val reqBody = formatRequestBody(response.call.request.content)
        val redactedContentType = SecretRedactor.redactText(contentType)
        val summary =
            buildString {
                appendLine("${method.value} $url -> ${response.status.value}")
                appendLine("Request Headers: $reqHeaders")
                if (reqBody != null) {
                    appendLine("Request Body: $reqBody")
                }
                appendLine("Response Headers: $resHeaders")
                if (isTextual) {
                    appendLine("Response Body: ${SecretRedactor.redactBody(responseText)}")
                } else {
                    appendLine("Response Body: <binary ${bytes.size} bytes, $redactedContentType>")
                }
            }
        attachPreRedactedText("HTTP ${method.value} ${response.status.value}", summary)
    }

    private fun formatRequestBody(content: OutgoingContent): String? =
        when (content) {
            is OutgoingContent.NoContent -> null
            is TextContent -> redactClippedBody(content.text)
            is ByteArrayContent -> formatByteArrayRequestBody(content)
            else -> null
        }

    private fun formatByteArrayRequestBody(content: ByteArrayContent): String {
        val cType = content.contentType?.toString().orEmpty()
        val bodyBytes = content.bytes()
        return if (!isTextualPayload(cType, bodyBytes)) {
            "<binary ${bodyBytes.size} bytes, ${SecretRedactor.redactText(cType)}>"
        } else {
            redactClippedBody(bodyBytes.toString(Charsets.UTF_8))
        }
    }

    private fun redactClippedBody(raw: String): String {
        val clipped =
            if (raw.length > MAX_REQUEST_BODY_LOG_BYTES) {
                raw.substring(0, MAX_REQUEST_BODY_LOG_BYTES) + "...<truncated>"
            } else {
                raw
            }
        return SecretRedactor.redactBody(clipped)
    }

    private fun registerManagedClient(client: HttpClient) {
        managedClients.removeIf { ref -> ref.get() == null }
        managedClients.add(WeakReference(client))
    }
}
