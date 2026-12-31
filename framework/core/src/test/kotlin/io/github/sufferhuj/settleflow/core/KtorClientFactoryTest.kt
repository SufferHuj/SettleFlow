package io.github.sufferhuj.settleflow.core

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import io.qameta.allure.Allure
import io.qameta.allure.AllureLifecycle
import io.qameta.allure.AllureResultsWriter
import io.qameta.allure.model.TestResult
import io.qameta.allure.model.TestResultContainer
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class KtorClientFactoryTest {
    private class CapturingResultsWriter : AllureResultsWriter {
        val results = ConcurrentHashMap<String, TestResult>()
        val attachments = ConcurrentHashMap<String, String>()

        override fun write(testResult: TestResult) {
            results[testResult.uuid] = testResult
        }

        override fun write(testResultContainer: TestResultContainer) {
            // Unused in unit test
        }

        override fun write(
            source: String,
            attachment: InputStream,
        ) {
            attachments[source] = attachment.readBytes().toString(Charsets.UTF_8)
        }
    }

    private suspend fun withAllureCapture(block: suspend () -> Unit): Pair<TestResult, Map<String, String>> {
        val previous = Allure.getLifecycle()
        val writer = CapturingResultsWriter()
        val lifecycle = AllureLifecycle(writer)
        val uuid = UUID.randomUUID().toString()
        Allure.setLifecycle(lifecycle)
        return try {
            lifecycle.scheduleTestCase(TestResult().setUuid(uuid).setName("ktor-test"))
            lifecycle.startTestCase(uuid)
            block()
            lifecycle.stopTestCase(uuid)
            lifecycle.writeTestCase(uuid)
            writer.results[uuid].shouldNotBeNull() to writer.attachments.toMap()
        } finally {
            Allure.setLifecycle(previous)
        }
    }

    @Test
    fun `GET retries an IOException and then a 502 response`() =
        runTest {
            val hits = AtomicInteger(0)
            val engine =
                MockEngine {
                    when (hits.incrementAndGet()) {
                        1 -> throw IOException("transient reset")
                        2 -> respond("gw", HttpStatusCode.BadGateway)
                        else ->
                            respond(
                                """{"status":"UP"}""",
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                    }
                }
            KtorClientFactory
                .create(KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = engine))
                .use { client ->
                    val (_, _, body) =
                        KtorClientFactory.executePrepared(client, HttpMethod.Get, expectedStatus = HttpStatusCode.OK) {
                            url("healthz")
                        }
                    hits.get() shouldBe 3
                    body shouldBe """{"status":"UP"}"""
                }
        }

    @Test
    fun `HEAD retries a 504 response`() =
        runTest {
            val headHits = AtomicInteger(0)
            val headEngine =
                MockEngine {
                    if (headHits.incrementAndGet() == 1) {
                        respond("", HttpStatusCode.GatewayTimeout)
                    } else {
                        respond("", HttpStatusCode.OK)
                    }
                }
            KtorClientFactory
                .create(KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = headEngine))
                .use { client ->
                    KtorClientFactory.executePrepared(client, HttpMethod.Head, expectedStatus = HttpStatusCode.OK) {
                        url("healthz")
                    }
                    headHits.get() shouldBe 2
                }
        }

    @Test
    fun `OPTIONS retries a 503 response`() =
        runTest {
            val optHits = AtomicInteger(0)
            val optEngine =
                MockEngine {
                    if (optHits.incrementAndGet() == 1) {
                        respond("", HttpStatusCode.ServiceUnavailable)
                    } else {
                        respond("", HttpStatusCode.NoContent)
                    }
                }
            KtorClientFactory
                .create(KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = optEngine))
                .use { client ->
                    KtorClientFactory.executePrepared(
                        client,
                        HttpMethod.Options,
                        expectedStatus = HttpStatusCode.NoContent,
                    ) {
                        url("healthz")
                    }
                    optHits.get() shouldBe 2
                }
        }

    @Test
    fun `never retries non-idempotent POST on 503 never retries 500 and supports null expectedStatus`() =
        runTest {
            val postHits = AtomicInteger(0)
            val getHits = AtomicInteger(0)
            val engine =
                MockEngine { req ->
                    if (req.method == HttpMethod.Post) {
                        postHits.incrementAndGet()
                        respond("error", HttpStatusCode.ServiceUnavailable)
                    } else {
                        getHits.incrementAndGet()
                        respond("boom", HttpStatusCode.InternalServerError)
                    }
                }
            KtorClientFactory
                .create(KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = engine))
                .use { client ->
                    shouldThrow<AssertionError> {
                        KtorClientFactory.executePrepared(
                            client,
                            HttpMethod.Post,
                            expectedStatus = HttpStatusCode.Created,
                        ) {
                            url("api/v1/merchants")
                        }
                    }
                    val (res, _, body) =
                        KtorClientFactory.executePrepared(client, HttpMethod.Get, expectedStatus = null) {
                            url("healthz")
                        }
                    res.status shouldBe HttpStatusCode.InternalServerError
                    body shouldBe "boom"
                    postHits.get() shouldBe 1
                    getHits.get() shouldBe 1
                }
        }

    @Test
    fun `stops retrying after maxRetries exhaustion`() =
        runTest {
            val hits = AtomicInteger(0)
            val engine =
                MockEngine {
                    hits.incrementAndGet()
                    respond("still down", HttpStatusCode.ServiceUnavailable)
                }
            KtorClientFactory
                .create(KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = engine))
                .use { client ->
                    shouldThrow<AssertionError> {
                        KtorClientFactory.executePrepared(
                            client,
                            HttpMethod.Get,
                            expectedStatus = HttpStatusCode.OK,
                            maxRetries = 1,
                        ) {
                            url("healthz")
                        }
                    }
                    hits.get() shouldBe 2
                }
        }

    @Test
    fun `omits Content-Type header on bodyless GET and DELETE requests`() =
        runTest {
            val seen = mutableListOf<Pair<HttpMethod, String?>>()
            val engine =
                MockEngine { req ->
                    seen.add(req.method to req.headers[HttpHeaders.ContentType])
                    respond("", HttpStatusCode.OK)
                }
            KtorClientFactory
                .create(KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = engine))
                .use { client ->
                    client.get("items")
                    client.delete("items/1")
                }
            seen[0].first shouldBe HttpMethod.Get
            seen[0].second.shouldBeNull()
            seen[1].first shouldBe HttpMethod.Delete
            seen[1].second.shouldBeNull()
        }

    @Test
    fun `enforces maxResponseBytes via ClientOptions Content-Length and streaming body cap`() =
        runTest {
            val headerEngine =
                MockEngine {
                    respond(
                        content = "x".repeat(200),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentLength, "200"),
                    )
                }
            KtorClientFactory
                .create(
                    KtorClientFactory.ClientOptions(
                        "http://localhost:8080",
                        1_000,
                        2_000,
                        maxResponseBytes = 50L,
                        engine = headerEngine,
                    ),
                ).use { client ->
                    shouldThrow<AssertionError> {
                        client.get("large-header")
                    }
                }

            val streamEngine =
                MockEngine {
                    respond(
                        content = ByteReadChannel("y".repeat(200).toByteArray()),
                        status = HttpStatusCode.OK,
                    )
                }
            KtorClientFactory
                .create(
                    KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = streamEngine),
                ).use { client ->
                    shouldThrow<AssertionError> {
                        KtorClientFactory.executePrepared(client, HttpMethod.Get, maxResponseBytes = 50L) {
                            url("large-stream")
                        }
                    }
                }
        }

    @Test
    fun `skips UTF-8 decoding for binary responses and attaches redacted POST exchanges`() =
        runTest {
            val binaryBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x7F, -1)
            val engine =
                MockEngine { req ->
                    if (req.method == HttpMethod.Get) {
                        respond(
                            content = binaryBytes,
                            status = HttpStatusCode.OK,
                            headers =
                                headersOf(
                                    HttpHeaders.ContentType,
                                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                ),
                        )
                    } else {
                        respond(
                            content = """{"api_key":"res_secret","amount":100.00}""",
                            status = HttpStatusCode.Created,
                            headers = headersOf(HttpHeaders.ContentType, "Application/JSON; charset=utf-8"),
                        )
                    }
                }
            val (result, attachments) =
                withAllureCapture {
                    KtorClientFactory
                        .create(KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = engine))
                        .use { client ->
                            val (_, bytes, text) =
                                KtorClientFactory.executePrepared(
                                    client,
                                    HttpMethod.Get,
                                    expectedStatus = HttpStatusCode.OK,
                                ) {
                                    url("export.xlsx")
                                }
                            bytes shouldBe binaryBytes
                            text shouldBe ""

                            KtorClientFactory.executePrepared(
                                client,
                                HttpMethod.Post,
                                expectedStatus = HttpStatusCode.Created,
                            ) {
                                url("api/v1/merchants")
                                contentType(ContentType.Application.Json)
                                setBody("""{"password":"req_secret","amount":50.00}""")
                            }
                        }
                }

            result.attachments.shouldHaveSize(2)
            val binaryLog = attachments[result.attachments[0].source].shouldNotBeNull()
            binaryLog shouldContain "<binary 7 bytes,"

            val postLog = attachments[result.attachments[1].source].shouldNotBeNull()
            postLog shouldNotContain "req_secret"
            postLog shouldNotContain "res_secret"
            postLog shouldContain "50.00"
            postLog shouldContain "100.00"
        }

    @Test
    fun `returns the first redirect without sending a second request`() =
        runTest {
            val hits = AtomicInteger()
            val engine =
                MockEngine {
                    if (hits.incrementAndGet() == 1) {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/next"))
                    } else {
                        respond("unexpected")
                    }
                }
            KtorClientFactory
                .create(KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = engine))
                .use { client ->
                    val (response) = KtorClientFactory.executePrepared(client, HttpMethod.Get) { url("start") }
                    response.status shouldBe HttpStatusCode.Found
                    hits.get() shouldBe 1
                }
        }
}
