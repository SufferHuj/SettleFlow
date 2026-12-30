package io.github.sufferhuj.settleflow.clients

import com.atlassian.oai.validator.OpenApiInteractionValidator
import com.atlassian.oai.validator.model.Request
import com.atlassian.oai.validator.model.SimpleRequest
import com.atlassian.oai.validator.model.SimpleResponse
import com.atlassian.oai.validator.report.ValidationReport
import io.github.sufferhuj.settleflow.core.ApiResponse
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URLDecoder

/**
 * Runtime OpenAPI 3.0.3 request/response contract verifier backed by Atlassian Swagger Request Validator.
 */
class OpenApiContractValidator(
    openApiYaml: String,
) {
    private val validator: OpenApiInteractionValidator =
        OpenApiInteractionValidator
            .createForInlineApiSpecification(openApiYaml)
            .build()

    fun assertResponseValid(
        method: String,
        path: String,
        statusCode: Int,
        contentType: String?,
        responseBody: String,
    ) {
        val cleanPath = stripQueryAndFragment(path)
        val hasBody = responseBody.isNotEmpty()
        assertContentTypePresentIfNeeded(method, cleanPath, statusCode, contentType, hasBody)
        val response = buildResponse(statusCode, contentType, responseBody, null)
        val report = validator.validateResponse(cleanPath, Request.Method.valueOf(method.uppercase()), response)
        throwIfErrors(report, "OpenAPI contract mismatch for $method $cleanPath (HTTP $statusCode)")
    }

    fun assertResponseValid(
        method: String,
        path: String,
        response: ApiResponse<*>,
    ) {
        val cleanPath = stripQueryAndFragment(path)
        val statusCode = response.status.value
        val contentType = response.contentType
        val isBinaryBody = response.rawBody.isEmpty() && response.rawBytes.isNotEmpty()
        val hasBody = response.rawBody.isNotEmpty() || response.rawBytes.isNotEmpty()
        assertContentTypePresentIfNeeded(method, cleanPath, statusCode, contentType, hasBody)
        val specResponse =
            buildResponse(
                statusCode = statusCode,
                contentType = contentType,
                textBody = if (isBinaryBody) null else response.rawBody,
                binaryBody = if (isBinaryBody) response.rawBytes else null,
            )
        val report = validator.validateResponse(cleanPath, Request.Method.valueOf(method.uppercase()), specResponse)
        throwIfErrors(report, "OpenAPI contract mismatch for $method $cleanPath (HTTP $statusCode)")
    }

    fun assertRequestValid(
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        contentType: String? = null,
        body: String? = null,
    ) {
        val request = buildRequest(method, path, headers, contentType, body)
        val report = validator.validateRequest(request)
        throwIfErrors(report, "OpenAPI request contract mismatch for $method $path")
    }

    fun assertExchangeValid(
        method: String,
        path: String,
        response: ApiResponse<*>,
        requestHeaders: Map<String, String> = emptyMap(),
        requestContentType: String? = null,
        requestBody: String? = null,
    ) {
        val cleanPath = stripQueryAndFragment(path)
        val statusCode = response.status.value
        val isBinaryBody = response.rawBody.isEmpty() && response.rawBytes.isNotEmpty()
        val hasBody = response.rawBody.isNotEmpty() || response.rawBytes.isNotEmpty()
        assertContentTypePresentIfNeeded(method, cleanPath, statusCode, response.contentType, hasBody)
        val specRequest = buildRequest(method, path, requestHeaders, requestContentType, requestBody)
        val specResponse =
            buildResponse(
                statusCode = statusCode,
                contentType = response.contentType,
                textBody = if (isBinaryBody) null else response.rawBody,
                binaryBody = if (isBinaryBody) response.rawBytes else null,
            )
        val report = validator.validate(specRequest, specResponse)
        throwIfErrors(report, "OpenAPI exchange contract mismatch for $method $path (HTTP $statusCode)")
    }

    private fun buildRequest(
        method: String,
        path: String,
        headers: Map<String, String>,
        contentType: String?,
        body: String?,
    ): SimpleRequest {
        val cleanPath = stripQueryAndFragment(path)
        val builder = SimpleRequest.Builder(method.uppercase(), cleanPath)
        headers.forEach { (name, value) -> builder.withHeader(name, value) }
        parseQueryParams(path).forEach { (name, values) -> builder.withQueryParam(name, values) }
        if (!contentType.isNullOrBlank()) {
            builder.withContentType(contentType)
        }
        if (body != null) {
            builder.withBody(body)
        }
        return builder.build()
    }

    private fun buildResponse(
        statusCode: Int,
        contentType: String?,
        textBody: String?,
        binaryBody: ByteArray?,
    ): SimpleResponse {
        val builder = SimpleResponse.Builder(statusCode)
        if (!contentType.isNullOrBlank()) {
            builder.withContentType(contentType)
        }
        when {
            binaryBody != null && binaryBody.isNotEmpty() -> builder.withBody(binaryBody)
            !textBody.isNullOrEmpty() -> builder.withBody(textBody)
        }
        return builder.build()
    }

    private fun assertContentTypePresentIfNeeded(
        method: String,
        cleanPath: String,
        statusCode: Int,
        contentType: String?,
        hasBody: Boolean,
    ) {
        if (statusCode != HTTP_NO_CONTENT && hasBody && contentType.isNullOrBlank()) {
            throw AssertionError(
                "OpenAPI contract mismatch for $method $cleanPath (HTTP $statusCode): " +
                    "missing Content-Type header for non-empty response body",
            )
        }
    }

    private fun throwIfErrors(
        report: ValidationReport,
        header: String,
    ) {
        if (report.hasErrors()) {
            val details = report.messages.joinToString("\n") { msg -> formatMessage(msg) }
            throw AssertionError("$header:\n$details")
        }
    }

    private fun formatMessage(
        msg: ValidationReport.Message,
        indent: String = "",
    ): String =
        buildString {
            append(indent).append("- [").append(msg.level).append("] ")
            if (!msg.key.isNullOrBlank()) {
                append('(').append(msg.key).append(") ")
            }
            append(msg.message)
            if (msg.additionalInfo.isNotEmpty()) {
                append(" | details=").append(msg.additionalInfo.joinToString("; "))
            }
            msg.nestedMessages.forEach { nested ->
                append('\n').append(formatMessage(nested, "$indent  "))
            }
        }

    private fun stripQueryAndFragment(rawPath: String): String {
        val stripped = rawPath.substringBefore('?').substringBefore('#')
        return if (stripped.startsWith('/')) stripped else "/$stripped"
    }

    private fun parseQueryParams(rawPath: String): Map<String, List<String>> {
        val query = rawPath.substringBefore('#').substringAfter('?', missingDelimiterValue = "")
        if (query.isBlank()) return emptyMap()
        val result = linkedMapOf<String, MutableList<String>>()
        query.split('&').filter(String::isNotBlank).forEach { pair ->
            val key = URLDecoder.decode(pair.substringBefore('='), Charsets.UTF_8)
            val value =
                if ('=' in pair) {
                    URLDecoder.decode(pair.substringAfter('='), Charsets.UTF_8)
                } else {
                    ""
                }
            result.getOrPut(key) { mutableListOf() }.add(value)
        }
        return result
    }

    companion object {
        private const val HTTP_NO_CONTENT = 204
        private val cacheMutex = Mutex()

        @Volatile
        private var cachedValidator: OpenApiContractValidator? = null

        suspend fun fromService(
            loader: suspend () -> String = { HealthApiClient.openApiYaml().rawBody },
        ): OpenApiContractValidator {
            cachedValidator?.let { return it }
            return cacheMutex.withLock {
                cachedValidator ?: OpenApiContractValidator(loader()).also { created ->
                    cachedValidator = created
                }
            }
        }

        fun clearCache() {
            cachedValidator = null
        }
    }
}
