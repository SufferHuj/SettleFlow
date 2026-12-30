package io.github.sufferhuj.settleflow.core

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant

class JsonMapperTest {
    private data class Sample(
        val amount: BigDecimal,
        val at: Instant,
    )

    @Test
    fun `preserves BigDecimal trailing zeroes and plain formatting with ISO-8601 timestamps`() {
        val tree = JsonMapper.shared.readTree("""{"amount":100.00}""")
        JsonMapper.shared.writeValueAsString(tree) shouldBe """{"amount":100.00}"""

        val sample = Sample(amount = BigDecimal("100.00"), at = Instant.parse("2026-01-02T03:04:05Z"))
        val json = JsonMapper.shared.writeValueAsString(sample)
        json shouldBe """{"amount":100.00,"at":"2026-01-02T03:04:05Z"}"""
    }

    @Test
    fun `shared ignores unknown properties while strict rejects them and copy isolates mutation`() {
        val withExtra = """{"amount":10.50,"at":"2026-01-02T03:04:05Z","extra":true}"""
        JsonMapper.shared.readValue(withExtra, Sample::class.java).amount shouldBe BigDecimal("10.50")

        shouldThrow<UnrecognizedPropertyException> {
            JsonMapper.strict.readValue(withExtra, Sample::class.java)
        }

        val custom = JsonMapper.copy().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        shouldThrow<UnrecognizedPropertyException> {
            custom.readValue(withExtra, Sample::class.java)
        }
        JsonMapper.shared.isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES) shouldBe false
    }
}
