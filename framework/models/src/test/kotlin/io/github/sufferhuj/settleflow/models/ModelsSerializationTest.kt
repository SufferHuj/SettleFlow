package io.github.sufferhuj.settleflow.models

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.exc.InvalidFormatException
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

class ModelsSerializationTest {
    private val mapper =
        ObjectMapper()
            .registerKotlinModule()
            .registerModule(JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)

    @Test
    fun `round-trips ItemDto with typed enum fields and JsonNode mismatchDetails`() {
        val details = mapper.readTree("""{"delta":"10.00"}""")
        val dto =
            ItemDto(
                id = "item-1",
                batchId = "batch-1",
                paymentRef = "pay-1",
                eventType = EventType.CAPTURE,
                currency = Currency.USD,
                matchStatus = MatchStatus.AMOUNT_MISMATCH,
                acquirerAmount = "100.00",
                ledgerAmount = "90.00",
                ledgerType = EventType.CAPTURE,
                ledgerStatus = LedgerStatus.POSTED,
                effectiveAmount = "100.00",
                effectiveType = EventType.REFUND,
                mismatchDetails = details,
                includedInTotals = true,
                resolutionAction = ResolutionAction.ADJUST,
                resolvedBy = "analyst-1",
                resolvedAt = "2026-01-02T03:04:05Z",
                createdAt = "2026-01-02T03:00:00Z",
                updatedAt = "2026-01-02T03:04:05Z",
            )
        val json = mapper.writeValueAsString(dto)
        val parsed = mapper.readValue(json, ItemDto::class.java)
        parsed shouldBe dto
        parsed.ledgerType shouldBe EventType.CAPTURE
        parsed.ledgerStatus shouldBe LedgerStatus.POSTED
        parsed.effectiveType shouldBe EventType.REFUND
        parsed.resolutionAction shouldBe ResolutionAction.ADJUST
    }

    @Test
    fun `rejects invalid enum string in ItemDto`() {
        val badJson =
            """
            {
              "id": "i1",
              "batchId": "b1",
              "paymentRef": "p1",
              "eventType": "CAPTURE",
              "currency": "USD",
              "matchStatus": "MATCHED",
              "acquirerAmount": "10.00",
              "ledgerAmount": "10.00",
              "ledgerType": "UNKNOWN_TYPE",
              "ledgerStatus": "POSTED",
              "effectiveAmount": "10.00",
              "effectiveType": "CAPTURE",
              "mismatchDetails": {},
              "includedInTotals": true,
              "resolutionAction": null,
              "resolvedBy": null,
              "resolvedAt": null,
              "createdAt": "2026-01-01T00:00:00Z",
              "updatedAt": "2026-01-01T00:00:00Z"
            }
            """.trimIndent()
        shouldThrow<InvalidFormatException> {
            mapper.readValue(badJson, ItemDto::class.java)
        }
    }

    @Test
    fun `round-trips Kafka messages with BigDecimal Instant LocalDate and topic constants`() {
        val clearing =
            AcquirerClearingMessage(
                batchKey = "BK-1",
                merchantId = "m-1",
                paymentRef = "p-1",
                eventType = EventType.CHARGEBACK,
                amount = BigDecimal("42.50"),
                currency = Currency.EUR,
                occurredAt = Instant.parse("2026-02-03T04:05:06Z"),
            )
        mapper.readValue(mapper.writeValueAsString(clearing), AcquirerClearingMessage::class.java) shouldBe clearing

        val closed =
            AcquirerBatchClosedMessage(
                batchKey = "BK-1",
                merchantId = "m-1",
                settlementDate = LocalDate.of(2026, 2, 3),
                expectedEventCount = 5,
                status = AcquirerBatchClosedMessage.STATUS_SEALED,
            )
        mapper.readValue(mapper.writeValueAsString(closed), AcquirerBatchClosedMessage::class.java) shouldBe closed
        AcquirerBatchClosedMessage.STATUS_ABORTED shouldBe "ABORTED"

        val posting =
            LedgerPostingMessage(
                merchantId = "m-1",
                paymentRef = "p-1",
                postingType = EventType.REFUND,
                amount = BigDecimal("100"),
                currency = Currency.JPY,
                status = LedgerStatus.REVERSED,
                updatedAt = Instant.parse("2026-02-03T04:05:07Z"),
            )
        mapper.readValue(mapper.writeValueAsString(posting), LedgerPostingMessage::class.java) shouldBe posting

        KafkaTopics.ACQUIRER_CLEARING shouldBe "settleflow.acquirer.clearing.v1"
        KafkaTopics.ACQUIRER_BATCH_CLOSED shouldBe "settleflow.acquirer.batch-closed.v1"
        KafkaTopics.LEDGER_POSTINGS shouldBe "settleflow.ledger.postings.v1"
    }

    @Test
    fun `verifies enum scale metadata`() {
        Currency.USD.scale shouldBe 2
        Currency.EUR.scale shouldBe 2
        Currency.JPY.scale shouldBe 0
    }
}
