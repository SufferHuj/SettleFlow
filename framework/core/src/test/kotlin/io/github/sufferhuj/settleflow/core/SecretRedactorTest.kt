package io.github.sufferhuj.settleflow.core

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

class SecretRedactorTest {
    @Test
    fun `redacts sensitive headers, inline schemes, and url credentials`() {
        val headers =
            mapOf(
                "Authorization" to "Bearer eyJhbGciOiJIUzI1NiJ9.secret-token",
                "Cookie" to "session=abc123",
                "X-Api-Key" to "live-key-value",
                "Content-Type" to "application/json",
            )
        val redacted = SecretRedactor.redactHeaders(headers)
        redacted["Authorization"] shouldBe "[REDACTED]"
        redacted["Cookie"] shouldBe "[REDACTED]"
        redacted["X-Api-Key"] shouldBe "[REDACTED]"
        redacted["Content-Type"] shouldBe "application/json"

        val url = "postgres://admin:superpass@db.internal:5432/settleflow?token=xyz999"
        val cleanUrl = SecretRedactor.redactText(url)
        cleanUrl shouldNotContain "superpass"
        cleanUrl shouldNotContain "xyz999"
        cleanUrl shouldContain "[REDACTED]"
    }

    @Test
    fun `recursively scrubs json secrets while preserving exact decimal precision`() {
        val raw =
            """
            {
              "merchant": "acme",
              "api_key": "sk_live_123",
              "nested": {
                "password": "pw!",
                "amount": 123456789012345.123456,
                "note": "Bearer topsecret"
              }
            }
            """.trimIndent()
        val scrubbed = SecretRedactor.redactBody(raw)
        scrubbed shouldNotContain "sk_live_123"
        scrubbed shouldNotContain "pw!"
        scrubbed shouldNotContain "topsecret"
        scrubbed shouldContain "123456789012345.123456"
    }
}
