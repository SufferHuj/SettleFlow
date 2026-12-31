package io.github.sufferhuj.settleflow.messaging

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AsyncAwaitTest {
    @Test
    fun `retries transient IOException and AssertionError and returns on match`() =
        runTest {
            val attempts = AtomicInteger(0)
            val value =
                awaitUntil(
                    description = "batch ready",
                    timeout = 5.seconds,
                    interval = 250.milliseconds,
                    producer = {
                        when (attempts.incrementAndGet()) {
                            1 -> throw IOException("transient network glitch")
                            2 -> throw AssertionError("404 while Kafka catches up")
                            3 -> "INGESTING"
                            else -> "READY"
                        }
                    },
                    predicate = { it == "READY" },
                )
            value shouldBe "READY"
            attempts.get() shouldBe 4
        }

    @Test
    fun `uses virtual time under runTest and reports redacted diagnostics and cause on timeout`() =
        runTest {
            val attempts = AtomicInteger(0)
            val ex =
                shouldThrow<AssertionError> {
                    awaitUntil(
                        description = "never ready",
                        timeout = 20.seconds,
                        interval = 1.seconds,
                        producer = {
                            if (attempts.incrementAndGet() % 2 == 0) {
                                throw IOException("boom token=super_secret_999")
                            }
                            """{"api_key":"top_secret_123","state":"PENDING"}"""
                        },
                        predicate = { false },
                    )
                }
            ex.message shouldContain "20s"
            ex.message shouldContain "attempt(s)"
            ex.message shouldNotContain "top_secret_123"
            ex.message shouldNotContain "super_secret_999"
            ex.message shouldContain "[REDACTED]"
            ex.cause.shouldNotBeNull()
            ex.stackTraceToString() shouldNotContain "super_secret_999"
            attempts.get() shouldBe 20
        }

    @Test
    fun `fails fast when ignoreExceptions is false and always rethrows CancellationException`() =
        runTest {
            val attempts = AtomicInteger(0)
            shouldThrow<IOException> {
                awaitUntil(
                    description = "strict poll",
                    timeout = 5.seconds,
                    interval = 100.milliseconds,
                    ignoreExceptions = false,
                    producer = {
                        attempts.incrementAndGet()
                        throw IOException("hard fail")
                    },
                    predicate = { true },
                )
            }
            attempts.get() shouldBe 1

            shouldThrow<CancellationException> {
                awaitUntil(
                    description = "cancelled poll",
                    timeout = 5.seconds,
                    interval = 100.milliseconds,
                    producer = { throw CancellationException("cancelled") },
                    predicate = { true },
                )
            }
        }

    @Test
    fun `awaitAssertion retries until block passes and validates positive durations`() =
        runTest {
            val attempts = AtomicInteger(0)
            val result =
                awaitAssertion("eventual assertion", timeout = 2.seconds, interval = 100.milliseconds) {
                    if (attempts.incrementAndGet() < 3) {
                        throw AssertionError("not yet")
                    }
                    "ok"
                }
            result shouldBe "ok"
            attempts.get() shouldBe 3

            shouldThrow<IllegalArgumentException> {
                awaitUntil("bad timeout", timeout = Duration.ZERO, producer = { 1 }, predicate = { true })
            }
            shouldThrow<IllegalArgumentException> {
                awaitUntil("bad interval", interval = Duration.ZERO, producer = { 1 }, predicate = { true })
            }
        }
}
