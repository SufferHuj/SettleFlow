package io.github.sufferhuj.settleflow.clients

import io.github.sufferhuj.settleflow.core.JsonMapper
import io.github.sufferhuj.settleflow.core.KtorClientFactory
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.toByteArray
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class WireMockAdminApiTest {
    private suspend fun HttpRequestData.readBodyText(): String? =
        when (val content = body) {
            is OutgoingContent.NoContent -> null
            is TextContent -> content.text
            is OutgoingContent.ByteArrayContent -> content.bytes().toString(Charsets.UTF_8)
            is OutgoingContent.WriteChannelContent -> {
                val channel = ByteChannel(autoFlush = true)
                content.writeTo(channel)
                channel.close()
                channel.toByteArray().toString(Charsets.UTF_8)
            }
            else -> null
        }

    private fun HttpRequestData.effectiveContentType(): String? =
        body.contentType?.toString() ?: headers[HttpHeaders.ContentType]

    @Test
    fun `registers scoped error and delay stubs with jsonPath filters`() =
        runTest {
            val captured = mutableListOf<Triple<String, String?, String?>>()
            val engine =
                MockEngine { req ->
                    captured.add(Triple(req.url.encodedPath, req.effectiveContentType(), req.readBodyText()))
                    when {
                        req.url.encodedPath == "/__admin/health" ->
                            respond(
                                """{"status":"healthy"}""",
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        req.url.encodedPath == "/__admin/mappings" && req.method == HttpMethod.Post ->
                            respond(
                                """{"id":"stub-123"}""",
                                HttpStatusCode.Created,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        else -> respond("", HttpStatusCode.OK)
                    }
                }
            KtorClientFactory
                .create(KtorClientFactory.ClientOptions("http://localhost:8089", 1_000, 2_000, engine = engine))
                .use { client ->
                    val api = WireMockAdminApi({ client }, { 1024 * 1024L })
                    api.health() shouldBe """{"status":"healthy"}"""
                    api.stubCaseTrackerError(503, "down", "B1", "P1", 250) shouldBe "stub-123"
                    api.stubCaseTrackerDelay(delayMs = 2_500, batchKey = "B2") shouldBe "stub-123"
                    api.resetRequests()
                }
            captured[0].second.shouldBeNull()
            captured[3].second.shouldBeNull()
            val errPayload = JsonMapper.shared.readTree(captured[1].third)
            errPayload.path("priority").asInt() shouldBe 1
            errPayload.path("request").path("bodyPatterns").size() shouldBe 2
            errPayload.path("response").path("fixedDelayMilliseconds").asInt() shouldBe 250
            val delayPayload = JsonMapper.shared.readTree(captured[2].third)
            delayPayload.path("response").path("fixedDelayMilliseconds").asInt() shouldBe 2_500
            delayPayload.path("request").path("bodyPatterns").size() shouldBe 1
        }

    @Test
    fun `deletes stubs idempotently counts calls and parses found request bodies`() =
        runTest {
            val engine =
                MockEngine { req ->
                    when (req.url.encodedPath) {
                        "/__admin/mappings/stub-123" -> respond("", HttpStatusCode.OK)
                        "/__admin/mappings/missing%2Fid" -> respond("", HttpStatusCode.NotFound)
                        "/__admin/mappings/boom" -> respond("internal", HttpStatusCode.InternalServerError)
                        "/__admin/requests/count" ->
                            respond(
                                """{"count":3}""",
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        "/__admin/requests/find" ->
                            respond(
                                """{"requests":[{"body":"{\"batchKey\":\"B1\",\"paymentRef\":\"P1\"}"},{"body":""}]}""",
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        else -> respond("", HttpStatusCode.NotFound)
                    }
                }
            KtorClientFactory
                .create(KtorClientFactory.ClientOptions("http://localhost:8089", 1_000, 2_000, engine = engine))
                .use { client ->
                    val api = WireMockAdminApi({ client }, { 1024 * 1024L })
                    api.deleteStub("stub-123")
                    api.deleteStub("missing/id")
                    shouldThrow<AssertionError> { api.deleteStub("boom") }
                    api.countCaseTrackerCalls(batchKey = "B1", paymentRef = "P1") shouldBe 3
                    val found = api.findCaseTrackerRequests(batchKey = "B1", paymentRef = "P1")
                    found.shouldHaveSize(2)
                    found[0].path("batchKey").asText() shouldBe "B1"
                    found[0].path("paymentRef").asText() shouldBe "P1"
                    found[1].isMissingNode shouldBe true
                }
        }

    @Test
    fun `rejects blank returned mapping id invalid inputs and enforces maxResponseBytes`() =
        runTest {
            val engine =
                MockEngine { req ->
                    when (req.url.encodedPath) {
                        "/__admin/mappings" ->
                            respond(
                                """{"id":""}""",
                                HttpStatusCode.Created,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        else ->
                            respond(
                                "x".repeat(200),
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "text/plain"),
                            )
                    }
                }
            KtorClientFactory
                .create(KtorClientFactory.ClientOptions("http://localhost:8089", 1_000, 2_000, engine = engine))
                .use { client ->
                    val api = WireMockAdminApi({ client }, { 64L })
                    shouldThrow<IllegalStateException> { api.stubCaseTrackerError(500) }
                    shouldThrow<IllegalArgumentException> { api.stubCaseTrackerError(99) }
                    shouldThrow<IllegalArgumentException> { api.stubCaseTrackerDelay(0) }
                    shouldThrow<IllegalArgumentException> { api.deleteStub("   ") }
                    shouldThrow<AssertionError> { api.health() }
                }
        }
}
