package io.github.sufferhuj.settleflow.clients

import io.github.sufferhuj.settleflow.core.ApiResponse
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class OpenApiContractValidatorTest {
    private val openApiYaml: String =
        Files.readString(Path.of("sut/src/main/resources/openapi/openapi.yaml"), Charsets.UTF_8)
    private val validator = OpenApiContractValidator(openApiYaml)

    @AfterEach
    fun tearDown() {
        OpenApiContractValidator.clearCache()
    }

    @Test
    fun `validates 200 201 503 and 204 responses including paths with query strings`() {
        validator.assertResponseValid(
            method = "GET",
            path = "/healthz",
            statusCode = 200,
            contentType = "application/json",
            responseBody = """{"status":"UP","database":"UP","kafkaConfigured":true}""",
        )
        validator.assertResponseValid(
            method = "GET",
            path = "/healthz",
            statusCode = 503,
            contentType = "application/json",
            responseBody = """{"status":"DOWN","database":"DOWN","kafkaConfigured":true}""",
        )
        validator.assertResponseValid(
            method = "GET",
            path = "/api/v1/merchants?page=1&pageSize=20",
            statusCode = 200,
            contentType = "application/json",
            responseBody = """{"items":[],"page":1,"pageSize":20,"totalElements":0,"totalPages":0}""",
        )
        val merchantId = UUID.randomUUID().toString()
        val batchId = UUID.randomUUID().toString()
        validator.assertResponseValid(
            method = "DELETE",
            path = "/api/v1/merchants/$merchantId",
            statusCode = 204,
            contentType = null,
            responseBody = "",
        )
        validator.assertResponseValid(
            method = "DELETE",
            path = "/api/v1/batches/$batchId",
            statusCode = 204,
            contentType = "",
            responseBody = "",
        )
    }

    @Test
    fun `validates ApiResponse overloads for JSON empty 204 and binary XLSX payloads`() {
        val id = UUID.randomUUID().toString()
        val deleteResponse =
            ApiResponse(HttpStatusCode.NoContent, emptyMap(), "", ByteArray(0)) { }
        validator.assertResponseValid("DELETE", "/api/v1/merchants/$id", deleteResponse)

        val xlsxBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x7F, -1)
        val xlsxResponse =
            ApiResponse(
                HttpStatusCode.OK,
                mapOf("content-type" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
                "",
                xlsxBytes,
            ) { xlsxBytes }
        validator.assertResponseValid("GET", "/api/v1/exports/$id/download", xlsxResponse)

        val jsonBody = """{"status":"UP","database":"UP","kafkaConfigured":false}"""
        val healthResponse =
            ApiResponse(
                HttpStatusCode.OK,
                mapOf("CONTENT-TYPE" to "application/json"),
                jsonBody,
                jsonBody.toByteArray(),
            ) { jsonBody }
        validator.assertResponseValid("GET", "/healthz", healthResponse)
    }

    @Test
    fun `validates 400 responses on all 10 routes added to OpenAPI spec`() {
        val id = UUID.randomUUID().toString()
        val errorBody = """{"code":"VALIDATION_ERROR","message":"Invalid UUID"}"""
        val routes =
            listOf(
                "DELETE" to "/api/v1/merchants/$id",
                "GET" to "/api/v1/batches/$id",
                "DELETE" to "/api/v1/batches/$id",
                "GET" to "/api/v1/batches/$id/items/$id",
                "GET" to "/api/v1/batches/$id/cases",
                "POST" to "/api/v1/batches/$id/settle",
                "POST" to "/api/v1/batches/$id/exports",
                "GET" to "/api/v1/exports/$id",
                "GET" to "/api/v1/exports/$id/download",
                "GET" to "/api/v1/batches/$id/summary.csv",
            )
        routes.forEach { (method, path) ->
            validator.assertResponseValid(method, path, 400, "application/json", errorBody)
        }
    }

    @Test
    fun `rejects missing Content-Type on non-empty JSON body and reports key details for schema mismatch`() {
        val missingCt =
            shouldThrow<AssertionError> {
                validator.assertResponseValid(
                    method = "GET",
                    path = "/healthz",
                    statusCode = 200,
                    contentType = null,
                    responseBody = """{"status":"UP","database":"UP","kafkaConfigured":true}""",
                )
            }
        missingCt.message shouldContain "missing Content-Type"

        val invalidSchema =
            shouldThrow<AssertionError> {
                validator.assertResponseValid(
                    method = "GET",
                    path = "/healthz",
                    statusCode = 200,
                    contentType = "application/json",
                    responseBody = """{"status":"UP","kafkaConfigured":"not-a-bool"}""",
                )
            }
        invalidSchema.message shouldContain "validation.response.body.schema"
    }

    @Test
    fun `validates request headers and full exchange`() {
        val batchId = UUID.randomUUID().toString()
        shouldThrow<AssertionError> {
            validator.assertRequestValid("POST", "/api/v1/batches/$batchId/approve")
        }

        val healthBody = """{"status":"UP","database":"UP","kafkaConfigured":true}"""
        val response =
            ApiResponse(
                HttpStatusCode.OK,
                mapOf("Content-Type" to "application/json"),
                healthBody,
                healthBody.toByteArray(),
            ) { healthBody }
        validator.assertExchangeValid("GET", "/healthz", response)

        validator.assertRequestValid(
            method = "POST",
            path = "/api/v1/batches/$batchId/approve",
            headers =
                mapOf(
                    "X-Actor-Id" to "approver-1",
                    "X-Actor-Role" to "FINANCE_APPROVER",
                    "Idempotency-Key" to "idem-1",
                ),
        )
    }

    @Test
    fun `fromService caches spec under concurrent access and retries after failure`() =
        runTest {
            val attempts = AtomicInteger(0)
            shouldThrow<IllegalStateException> {
                OpenApiContractValidator.fromService {
                    attempts.incrementAndGet()
                    error("temporary load failure")
                }
            }
            attempts.get() shouldBe 1

            val loaded = AtomicInteger(0)
            val instances =
                (1..6)
                    .map {
                        async {
                            OpenApiContractValidator.fromService {
                                loaded.incrementAndGet()
                                delay(20)
                                openApiYaml
                            }
                        }
                    }.awaitAll()
            loaded.get() shouldBe 1
            instances.all { it === instances.first() } shouldBe true
        }
}
