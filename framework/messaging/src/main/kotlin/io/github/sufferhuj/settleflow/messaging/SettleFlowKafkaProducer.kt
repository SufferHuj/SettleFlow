package io.github.sufferhuj.settleflow.messaging

import io.github.sufferhuj.settleflow.core.EnvConfig
import io.github.sufferhuj.settleflow.core.JsonMapper
import io.github.sufferhuj.settleflow.models.AcquirerBatchClosedMessage
import io.github.sufferhuj.settleflow.models.AcquirerClearingMessage
import io.github.sufferhuj.settleflow.models.KafkaTopics
import io.github.sufferhuj.settleflow.models.LedgerPostingMessage
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.Producer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.clients.producer.RecordMetadata
import org.apache.kafka.common.KafkaException
import org.apache.kafka.common.serialization.StringSerializer
import org.slf4j.LoggerFactory
import java.io.Closeable
import java.time.Duration
import java.util.Properties
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Non-blocking Kafka producer with bounded metadata/request/delivery timeouts and unique client IDs.
 *
 * Prefer [shared] for parallel test suites so a single idempotent producer pool is reused and
 * cleanly closed via JVM shutdown hook.
 */
class SettleFlowKafkaProducer(
    private val producer: Producer<String, String>,
    private val sendTimeoutMs: Long = DEFAULT_SEND_TIMEOUT_MS,
    private val closeTimeout: Duration = Duration.ofSeconds(DEFAULT_CLOSE_TIMEOUT_SECONDS),
) : Closeable {
    constructor(config: EnvConfig = EnvConfig.load()) : this(
        producer = createKafkaProducer(config),
    )

    suspend fun publishClearing(event: AcquirerClearingMessage): RecordMetadata =
        sendJson(KafkaTopics.ACQUIRER_CLEARING, "${event.batchKey}:${event.paymentRef}", event)

    suspend fun publishBatchClosed(event: AcquirerBatchClosedMessage): RecordMetadata =
        sendJson(KafkaTopics.ACQUIRER_BATCH_CLOSED, event.batchKey, event)

    suspend fun publishLedgerPosting(event: LedgerPostingMessage): RecordMetadata =
        sendJson(KafkaTopics.LEDGER_POSTINGS, event.paymentRef, event)

    suspend fun publishRaw(
        topic: String,
        key: String,
        payload: String,
    ): RecordMetadata = sendRaw(topic, key, payload)

    fun flush() {
        producer.flush()
    }

    fun checkBrokerReady(topic: String = KafkaTopics.ACQUIRER_CLEARING): Boolean =
        try {
            producer.partitionsFor(topic).isNotEmpty()
        } catch (ex: KafkaException) {
            logger.warn("Kafka broker readiness check failed for topic {}: {}", topic, ex.message)
            false
        }

    private suspend fun sendJson(
        topic: String,
        key: String,
        payload: Any,
    ): RecordMetadata {
        val json = JsonMapper.shared.writeValueAsString(payload)
        return sendRaw(topic, key, json)
    }

    private suspend fun sendRaw(
        topic: String,
        key: String,
        payload: String,
    ): RecordMetadata =
        withTimeout(sendTimeoutMs) {
            suspendCancellableCoroutine { cont ->
                producer.send(ProducerRecord(topic, key, payload)) { metadata, exception ->
                    if (!cont.isActive) return@send
                    if (exception != null) {
                        cont.resumeWithException(exception)
                    } else {
                        cont.resume(metadata)
                    }
                }
            }
        }

    override fun close() {
        producer.close(closeTimeout)
    }

    companion object {
        private const val DEFAULT_SEND_TIMEOUT_MS = 10_000L
        private const val DEFAULT_CLOSE_TIMEOUT_SECONDS = 5L
        private const val MAX_BLOCK_MS = 5_000
        private const val REQUEST_TIMEOUT_MS = 5_000
        private const val DELIVERY_TIMEOUT_MS = 10_000
        private const val CLIENT_SUFFIX_LENGTH = 8

        private val logger = LoggerFactory.getLogger(SettleFlowKafkaProducer::class.java)
        private val instanceSequence = AtomicLong(0L)

        @Volatile
        private var sharedInitialized = false

        val shared: SettleFlowKafkaProducer by lazy {
            sharedInitialized = true
            SettleFlowKafkaProducer(EnvConfig.load())
        }

        init {
            Runtime.getRuntime().addShutdownHook(
                Thread(
                    {
                        if (sharedInitialized) {
                            closeQuietly(shared)
                        }
                    },
                    "settleflow-kafka-shutdown",
                ),
            )
        }

        internal fun createProducerProperties(config: EnvConfig): Properties {
            val suffix =
                UUID
                    .randomUUID()
                    .toString()
                    .replace("-", "")
                    .take(CLIENT_SUFFIX_LENGTH)
            val clientId = "${config.kafkaClientId}-${instanceSequence.incrementAndGet()}-$suffix"
            return Properties().apply {
                put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, config.kafkaBootstrapServers)
                put(ProducerConfig.CLIENT_ID_CONFIG, clientId)
                put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer::class.java.name)
                put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer::class.java.name)
                put(ProducerConfig.ACKS_CONFIG, "all")
                put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true")
                put(ProducerConfig.MAX_BLOCK_MS_CONFIG, MAX_BLOCK_MS)
                put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, REQUEST_TIMEOUT_MS)
                put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, DELIVERY_TIMEOUT_MS)
            }
        }

        private fun createKafkaProducer(config: EnvConfig): KafkaProducer<String, String> =
            KafkaProducer(createProducerProperties(config))

        private fun closeQuietly(instance: SettleFlowKafkaProducer) {
            try {
                instance.close()
            } catch (
                @Suppress("TooGenericExceptionCaught")
                ex: Exception,
            ) {
                logger.debug("Failed to close shared Kafka producer during shutdown", ex)
            }
        }
    }
}
