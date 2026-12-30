package io.github.sufferhuj.settleflow.sut.service

import io.github.sufferhuj.settleflow.sut.config.SutConfig
import io.github.sufferhuj.settleflow.sut.domain.ApiException
import io.github.sufferhuj.settleflow.sut.domain.JsonSupport
import io.github.sufferhuj.settleflow.sut.domain.apiRequire
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import java.io.Closeable
import java.io.IOException

data class ExternalCaseResult(
    val caseId: String,
    val caseUrl: String,
)

class CaseTrackerClient(
    private val config: SutConfig,
) : Closeable {
    private val client =
        HttpClient(CIO) {
            install(HttpTimeout) {
                requestTimeoutMillis = config.caseTrackerTimeoutMs
                connectTimeoutMillis = config.caseTrackerTimeoutMs
                socketTimeoutMillis = config.caseTrackerTimeoutMs
            }
        }

    suspend fun registerCase(
        batchKey: String,
        paymentRef: String,
        reasonCode: String,
        notes: String,
    ): ExternalCaseResult {
        val url = "${config.caseTrackerUrl.trimEnd('/')}/external/cases"
        val payload =
            JsonSupport.mapper.writeValueAsString(
                mapOf(
                    "batchKey" to batchKey,
                    "paymentRef" to paymentRef,
                    "reasonCode" to reasonCode,
                    "notes" to notes,
                ),
            )
        val response =
            try {
                client.post(url) {
                    contentType(ContentType.Application.Json)
                    setBody(payload)
                }
            } catch (ex: IOException) {
                throw ApiException(
                    HTTP_BAD_GATEWAY,
                    "UPSTREAM_UNAVAILABLE",
                    "Case tracker unreachable: ${ex.message}",
                    ex,
                )
            }

        apiRequire(
            response.status.isSuccess(),
            HTTP_BAD_GATEWAY,
            "UPSTREAM_UNAVAILABLE",
            "Case tracker returned HTTP ${response.status.value}",
        )
        val body = JsonSupport.mapper.readTree(response.bodyAsText())
        val caseId = body.path("caseId").asText("")
        val caseUrl = body.path("caseUrl").asText("")
        apiRequire(
            caseId.isNotBlank() && caseUrl.isNotBlank(),
            HTTP_BAD_GATEWAY,
            "UPSTREAM_UNAVAILABLE",
            "Invalid case tracker response payload",
        )
        return ExternalCaseResult(caseId, caseUrl)
    }

    override fun close() {
        client.close()
    }

    companion object {
        private const val HTTP_BAD_GATEWAY = 502
    }
}
