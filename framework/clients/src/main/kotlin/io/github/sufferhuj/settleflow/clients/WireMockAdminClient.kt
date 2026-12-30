package io.github.sufferhuj.settleflow.clients

import io.github.sufferhuj.settleflow.core.EnvConfig
import io.github.sufferhuj.settleflow.core.JsonMapper
import io.github.sufferhuj.settleflow.core.KtorClientFactory
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

/**
 * Separate host client for WireMock Admin API (:8089).
 * Intentionally decoupled from SettleFlowApiBase so each host owns one HttpClient pool.
 */
object WireMockAdminClient {
    private const val STUB_PRIORITY_HIGH = 1

    private val config: EnvConfig by lazy { EnvConfig.load() }

    private val client by lazy {
        KtorClientFactory.create(
            KtorClientFactory.ClientOptions(
                baseUrl = config.wiremockAdminUrl,
                connectTimeoutMs = config.httpConnectTimeoutMs,
                requestTimeoutMs = config.httpRequestTimeoutMs,
            ),
        )
    }

    suspend fun health(): String {
        val (_, _, body) =
            KtorClientFactory.executeWithPolicy(HttpMethod.Get, expectedStatus = HttpStatusCode.OK) {
                client.get { url("__admin/health") }
            }
        return body
    }

    suspend fun stubCaseTrackerError(
        statusCode: Int,
        message: String = "Simulated upstream failure",
    ): String {
        val payload =
            mapOf(
                "priority" to STUB_PRIORITY_HIGH,
                "request" to mapOf("method" to "POST", "urlPath" to "/external/cases"),
                "response" to
                    mapOf(
                        "status" to statusCode,
                        "headers" to mapOf("Content-Type" to "application/json"),
                        "body" to JsonMapper.shared.writeValueAsString(mapOf("error" to message)),
                    ),
            )
        val (_, _, body) =
            KtorClientFactory.executeWithPolicy(HttpMethod.Post, expectedStatus = HttpStatusCode.Created) {
                client.post {
                    url("__admin/mappings")
                    contentType(ContentType.Application.Json)
                    setBody(payload)
                }
            }
        return JsonMapper.shared
            .readTree(body)
            .path("id")
            .asText()
    }

    suspend fun deleteStub(mappingId: String) {
        KtorClientFactory.executeWithPolicy(HttpMethod.Delete, expectedStatus = HttpStatusCode.OK) {
            client.delete { url("__admin/mappings/$mappingId") }
        }
    }

    suspend fun resetRequests() {
        KtorClientFactory.executeWithPolicy(HttpMethod.Post, expectedStatus = HttpStatusCode.OK) {
            client.post { url("__admin/requests/reset") }
        }
    }

    suspend fun countCaseTrackerCalls(): Int {
        val payload = mapOf("method" to "POST", "urlPath" to "/external/cases")
        val (_, _, body) =
            KtorClientFactory.executeWithPolicy(HttpMethod.Post, expectedStatus = HttpStatusCode.OK) {
                client.post {
                    url("__admin/requests/count")
                    contentType(ContentType.Application.Json)
                    setBody(payload)
                }
            }
        return JsonMapper.shared
            .readTree(body)
            .path("count")
            .asInt()
    }
}
