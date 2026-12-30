package io.github.sufferhuj.settleflow.messaging

import io.github.sufferhuj.settleflow.core.EnvConfig
import io.github.sufferhuj.settleflow.core.JsonMapper
import io.github.sufferhuj.settleflow.models.AcquirerBatchClosedMessage
import io.github.sufferhuj.settleflow.models.AcquirerClearingMessage
import io.github.sufferhuj.settleflow.models.Currency
import io.github.sufferhuj.settleflow.models.EventType
import io.github.sufferhuj.settleflow.models.KafkaTopics
import io.github.sufferhuj.settleflow.models.LedgerPostingMessage
import io.github.sufferhuj.settleflow.models.LedgerStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.runTest
import org.apache.kafka.clients.producer.MockProducer
import org.apache.kafka.clients.producer.Producer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.common.KafkaException
import org.apache.kafka.common.PartitionInfo
import org.apache.kafka.common.serialization.StringSerializer
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class SettleFlowKafkaProducerTest {
    @Test
    fun `publishes clearing batchClosed ledger and raw records asynchronously with exact JSON parity`() =
        runTest {
            val mockProducer = MockProducer(false, null, StringSerializer(), StringSerializer())
            SettleFlowKafkaProducer(mockProducer, sendTimeoutMs = 5_000L).use { producer ->
                publishAllSamples(producer, mockProducer) { testScheduler.runCurrent() }
                producer.flush()
            }
            mockProducer.closed() shouldBe true
            assertPublishedHistory(mockProducer)
        }

    private suspend fun publishAllSamples(
        producer: SettleFlowKafkaProducer,
        mockProducer: MockProducer<String, String>,
        runCurrent: () -> Unit,
    ) = supervisorScope {
        val clearing =
            async {
                producer.publishClearing(
                    AcquirerClearingMessage(
                        batchKey = "bk-1",
                        merchantId = "m-1",
                        paymentRef = "p-1",
                        eventType = EventType.CAPTURE,
                        amount = BigDecimal("100.00"),
                        currency = Currency.USD,
                        occurredAt = Instant.parse("2026-01-01T10:15:30Z"),
                    ),
                )
            }
        runCurrent()
        mockProducer.completeNext() shouldBe true
        clearing.await().topic() shouldBe KafkaTopics.ACQUIRER_CLEARING

        val closed =
            async {
                producer.publishBatchClosed(
                    AcquirerBatchClosedMessage(
                        batchKey = "bk-1",
                        merchantId = "m-1",
                        settlementDate = LocalDate.parse("2026-01-01"),
                        expectedEventCount = 2,
                        status = AcquirerBatchClosedMessage.STATUS_SEALED,
                    ),
                )
            }
        runCurrent()
        mockProducer.completeNext() shouldBe true
        closed.await().topic() shouldBe KafkaTopics.ACQUIRER_BATCH_CLOSED

        val ledger =
            async {
                producer.publishLedgerPosting(
                    LedgerPostingMessage(
                        merchantId = "m-1",
                        paymentRef = "p-1",
                        postingType = EventType.CAPTURE,
                        amount = BigDecimal("100.00"),
                        currency = Currency.USD,
                        status = LedgerStatus.POSTED,
                        updatedAt = Instant.parse("2026-01-01T10:16:00Z"),
                    ),
                )
            }
        runCurrent()
        mockProducer.completeNext() shouldBe true
        ledger.await().topic() shouldBe KafkaTopics.LEDGER_POSTINGS

        val raw = async { producer.publishRaw(KafkaTopics.ACQUIRER_CLEARING, "bad", "{not-json") }
        runCurrent()
        mockProducer.completeNext() shouldBe true
        raw.await().topic() shouldBe KafkaTopics.ACQUIRER_CLEARING
    }

    private fun assertPublishedHistory(mockProducer: MockProducer<String, String>) {
        val history = mockProducer.history()
        history.shouldHaveSize(4)
        history[0].key() shouldBe "bk-1:p-1"
        val clearingTree = JsonMapper.shared.readTree(history[0].value())
        clearingTree
            .path("amount")
            .decimalValue()
            .toPlainString() shouldBe "100.00"
        clearingTree.path("occurredAt").asText() shouldBe "2026-01-01T10:15:30Z"
        history[1].key() shouldBe "bk-1"
        JsonMapper.shared
            .readTree(history[1].value())
            .path("settlementDate")
            .asText() shouldBe "2026-01-01"
        history[2].key() shouldBe "p-1"
        history[3].value() shouldBe "{not-json"
    }

    @Test
    fun `propagates broker errors times out under virtual time and supports cancellation`() =
        runTest {
            val mockProducer = MockProducer(false, null, StringSerializer(), StringSerializer())
            SettleFlowKafkaProducer(mockProducer, sendTimeoutMs = 500L).use { producer ->
                supervisorScope {
                    val failing = async { producer.publishRaw(KafkaTopics.ACQUIRER_CLEARING, "k1", "{}") }
                    testScheduler.runCurrent()
                    mockProducer.errorNext(KafkaException("broker down")) shouldBe true
                    shouldThrow<KafkaException> { failing.await() }
                }
                supervisorScope {
                    val timedOut = async { producer.publishRaw(KafkaTopics.ACQUIRER_CLEARING, "k2", "{}") }
                    testScheduler.advanceTimeBy(600L)
                    shouldThrow<TimeoutCancellationException> { timedOut.await() }
                }
                val cancelled = launch { producer.publishRaw(KafkaTopics.ACQUIRER_CLEARING, "k3", "{}") }
                testScheduler.runCurrent()
                cancelled.cancel()
                cancelled.isCancelled shouldBe true
            }
        }

    @Test
    fun `checks broker readiness and builds bounded unique producer properties`() {
        val mockProducer = MockProducer(true, null, StringSerializer(), StringSerializer())
        val partitionedProducer =
            object : Producer<String, String> by mockProducer {
                override fun partitionsFor(topic: String): List<PartitionInfo> =
                    when (topic) {
                        KafkaTopics.ACQUIRER_CLEARING ->
                            listOf(PartitionInfo(topic, 0, null, emptyArray(), emptyArray()))
                        "error.topic" -> throw KafkaException("metadata unavailable")
                        else -> emptyList()
                    }
            }
        SettleFlowKafkaProducer(partitionedProducer).use { producer ->
            producer.checkBrokerReady(KafkaTopics.ACQUIRER_CLEARING) shouldBe true
            producer.checkBrokerReady("missing.topic") shouldBe false
            producer.checkBrokerReady("error.topic") shouldBe false
        }

        val config =
            EnvConfig(
                settleflowBaseUrl = "http://localhost:8080",
                wiremockAdminUrl = "http://localhost:8089",
                postgresHost = "localhost",
                postgresPort = 5434,
                postgresDb = "settleflow",
                postgresRoUser = "ro",
                postgresRoPassword = "secret",
                kafkaBootstrapServers = "localhost:9092",
                kafkaClientId = "qa-test",
                httpConnectTimeoutMs = 1_000,
                httpRequestTimeoutMs = 2_000,
                httpMaxResponseBytes = 1024,
            )
        val first = SettleFlowKafkaProducer.createProducerProperties(config)
        val second = SettleFlowKafkaProducer.createProducerProperties(config)
        val firstId = first.getProperty(ProducerConfig.CLIENT_ID_CONFIG)
        val secondId = second.getProperty(ProducerConfig.CLIENT_ID_CONFIG)
        firstId shouldStartWith "qa-test-"
        (firstId != secondId) shouldBe true
        first[ProducerConfig.ACKS_CONFIG] shouldBe "all"
        first[ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG] shouldBe "true"
        first[ProducerConfig.MAX_BLOCK_MS_CONFIG] shouldBe 5_000
        first[ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG] shouldBe 5_000
        first[ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG] shouldBe 10_000
    }
}
