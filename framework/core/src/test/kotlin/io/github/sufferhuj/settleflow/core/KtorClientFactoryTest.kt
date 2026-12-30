package io.github.sufferhuj.settleflow.core

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class KtorClientFactoryTest {
    @Test
    fun `retries idempotent GET on 503 and succeeds on next attempt`() =
        runTest {
            val hits = AtomicInteger(0)
            val engine =
                MockEngine {
                    val count = hits.incrementAndGet()
                    if (count == 1) {
                        respond("down", HttpStatusCode.ServiceUnavailable)
                    } else {
                        respond(
                            """{"status":"UP"}""",
                            HttpStatusCode.OK,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                }
            val client =
                KtorClientFactory.create(
                    KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = engine),
                )
            val (_, _, body) =
                KtorClientFactory.executeWithPolicy(HttpMethod.Get, expectedStatus = HttpStatusCode.OK) {
                    client.get("healthz")
                }
            hits.get() shouldBe 2
            body shouldBe """{"status":"UP"}"""
        }

    @Test
    fun `never retries non-idempotent POST on 503 and never retries 500`() =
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
            val client =
                KtorClientFactory.create(
                    KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = engine),
                )
            shouldThrow<AssertionError> {
                KtorClientFactory.executeWithPolicy(HttpMethod.Post, expectedStatus = HttpStatusCode.Created) {
                    client.post("api/v1/merchants")
                }
            }
            shouldThrow<AssertionError> {
                KtorClientFactory.executeWithPolicy(HttpMethod.Get, expectedStatus = HttpStatusCode.OK) {
                    client.get("healthz")
                }
            }
            postHits.get() shouldBe 1
            getHits.get() shouldBe 1
        }

    @Test
    fun `fails fast when response body exceeds maxResponseBytes cap`() =
        runTest {
            val engine =
                MockEngine {
                    respond("x".repeat(200), HttpStatusCode.OK)
                }
            val client =
                KtorClientFactory.create(
                    KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = engine),
                )
            shouldThrow<AssertionError> {
                KtorClientFactory.executeWithPolicy(HttpMethod.Get, maxResponseBytes = 50L) {
                    client.get("large")
                }
            }
        }
}
