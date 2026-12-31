package io.github.sufferhuj.settleflow.core

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

class SecretRedactorTest {
    @Test
    fun `redacts sensitive headers case-insensitively while preserving Idempotency-Key`() {
        val headers =
            mapOf(
                "Authorization" to "Bearer eyJhbGciOiJIUzI1NiJ9.secret-token",
                "Cookie" to "session=abc123",
                "X-Api-Key" to "live-key-value",
                "x-access-token" to "acc-123",
                "X-Refresh-Token" to "ref-456",
                "X-Csrf-Token" to "csrf-789",
                "X-Secret-Key" to "sec-key",
                "Api-Key" to "plain-api-key",
                "Idempotency-Key" to "idem-visible-001",
                "Content-Type" to "application/json",
            )
        val redacted = SecretRedactor.redactHeaders(headers)
        redacted["Authorization"] shouldBe "[REDACTED]"
        redacted["Cookie"] shouldBe "[REDACTED]"
        redacted["X-Api-Key"] shouldBe "[REDACTED]"
        redacted["x-access-token"] shouldBe "[REDACTED]"
        redacted["X-Refresh-Token"] shouldBe "[REDACTED]"
        redacted["X-Csrf-Token"] shouldBe "[REDACTED]"
        redacted["X-Secret-Key"] shouldBe "[REDACTED]"
        redacted["Api-Key"] shouldBe "[REDACTED]"
        redacted["Idempotency-Key"] shouldBe "idem-visible-001"
        redacted["Content-Type"] shouldBe "application/json"
    }

    @Test
    fun `redacts url userinfo query parameters form payloads auth schemes and key values`() {
        val url = "postgres://admin:superpass@db.internal:5432/settleflow?token=xyz999&refresh_token=r1#frag"
        val cleanUrl = SecretRedactor.redactText(url)
        cleanUrl shouldNotContain "superpass"
        cleanUrl shouldNotContain "xyz999"
        cleanUrl shouldNotContain "r1"
        cleanUrl shouldContain "#frag"

        val tokenOnlyUrl = "https://ghp_tokenOnly123@github.com/org/repo"
        SecretRedactor.redactText(tokenOnlyUrl) shouldBe "https://[REDACTED]@github.com/org/repo"

        val form = "password=pw123&user=alice&client_secret=cs_999&api-key=ak_888"
        val cleanForm = SecretRedactor.redactText(form)
        cleanForm shouldBe "password=[REDACTED]&user=alice&client_secret=[REDACTED]&api-key=[REDACTED]"

        val kvText = "Authorization: Token abc_123\napi-key: live_99\nid_token=jwt_val"
        val cleanKv = SecretRedactor.redactText(kvText)
        cleanKv shouldNotContain "abc_123"
        cleanKv shouldNotContain "live_99"
        cleanKv shouldNotContain "jwt_val"
        cleanKv shouldContain "[REDACTED]"

        SecretRedactor.redactText("Token expired") shouldBe "Token expired"
        SecretRedactor.redactText(cleanForm) shouldBe cleanForm
    }

    @Test
    fun `scrubs nested json objects arrays compound keys and preserves trailing BigDecimal zeroes`() {
        val raw =
            """
            [
              {
                "merchant": "acme",
                "amount": 100.00,
                "precise": 123456789012345.123456,
                "dbPassword": "pw1",
                "postgres_ro_password": "pw2",
                "webhookSecret": "wh1",
                "authToken": "at1",
                "jwtToken": "jt1",
                "id_token": "it1",
                "x_api_key": "xk1",
                "passphrase": "pp1",
                "credentials": {"user": "a"},
                "idempotencyKey": "idem-keep",
                "note": "Bearer topsecret"
              }
            ]
            """.trimIndent()
        val scrubbed = SecretRedactor.redactBody(raw)
        listOf("pw1", "pw2", "wh1", "at1", "jt1", "it1", "xk1", "pp1", "topsecret").forEach { secret ->
            scrubbed shouldNotContain secret
        }
        scrubbed shouldContain "100.00"
        scrubbed shouldNotContain "1E+2"
        scrubbed shouldContain "123456789012345.123456"
        scrubbed shouldContain "idem-keep"
    }

    @Test
    fun `omits malformed JSON from reports`() {
        val broken = """{"password":"broken_secret","api_key":"ak_broken", "note":"Bearer b_tok"""
        val scrubbed = SecretRedactor.redactBody(broken)
        scrubbed shouldNotContain "broken_secret"
        scrubbed shouldNotContain "ak_broken"
        scrubbed shouldNotContain "b_tok"
        scrubbed shouldContain "[REDACTED]"
    }

    @Test
    fun `incomplete JSON strings never expose the unparsed secret prefix`() {
        val broken = """{"password":"unclosed-secret"""
        SecretRedactor.redactBody(broken) shouldBe "[REDACTED]"
    }
}
