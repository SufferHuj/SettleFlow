package io.github.sufferhuj.settleflow.sut.kafka

import com.fasterxml.jackson.core.JsonProcessingException
import io.github.sufferhuj.settleflow.sut.config.SutConfig
import io.github.sufferhuj.settleflow.sut.db.DatabaseFactory
import io.github.sufferhuj.settleflow.sut.domain.AcquirerBatchClosedEvent
import io.github.sufferhuj.settleflow.sut.domain.AcquirerClearingEvent
import io.github.sufferhuj.settleflow.sut.domain.JsonSupport
import io.github.sufferhuj.settleflow.sut.domain.LedgerPostingEvent
import io.github.sufferhuj.settleflow.sut.service.ReconciliationService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.common.KafkaException
import org.apache.kafka.common.serialization.StringDeserializer
import org.slf4j.LoggerFactory
import java.io.Closeable
import java.sql.SQLException
import java.time.Duration
import java.util.Properties

class KafkaConsumerRunner(
    private val config: SutConfig,
    private val db: DatabaseFactory,
    private val reconciliationService: ReconciliationService,
    ioDispatcher: CoroutineDispatcher,
) : Closeable {
    private val logger = LoggerFactory.getLogger(KafkaConsumerRunner::class.java)
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    fun start() {
        if (!config.kafkaEnabled) {
            logger.info("Kafka consumer disabled by configuration")
            return
        }
        scope.launch {
            while (isActive) {
                try {
                    runConsumerLoop()
                } catch (ex: KafkaException) {
                    logger.warn("Kafka consumer error, retrying in {}ms: {}", RETRY_DELAY_MS, ex.message)
                    delay(RETRY_DELAY_MS)
                }
            }
        }
    }

    private fun runConsumerLoop() {
        val props =
            Properties().apply {
                put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, config.kafkaBootstrapServers)
                put(ConsumerConfig.GROUP_ID_CONFIG, config.kafkaGroupId)
                put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer::class.java.name)
                put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer::class.java.name)
                put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest")
                put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false")
            }
        KafkaConsumer<String, String>(props).use { consumer ->
            consumer.subscribe(listOf(TOPIC_CLEARING, TOPIC_BATCH_CLOSED, TOPIC_LEDGER))
            logger.info("Subscribed to Kafka topics on {}", config.kafkaBootstrapServers)
            while (scope.isActive) {
                val records = consumer.poll(Duration.ofMillis(POLL_TIMEOUT_MS))
                if (!records.isEmpty) {
                    records.forEach(::processRecord)
                    consumer.commitSync()
                }
            }
        }
    }

    private fun processRecord(record: ConsumerRecord<String, String>) {
        try {
            when (record.topic()) {
                TOPIC_CLEARING -> {
                    val event = JsonSupport.mapper.readValue(record.value(), AcquirerClearingEvent::class.java)
                    db.inTransaction { conn -> reconciliationService.handleAcquirerEvent(conn, event) }
                }
                TOPIC_BATCH_CLOSED -> {
                    val event = JsonSupport.mapper.readValue(record.value(), AcquirerBatchClosedEvent::class.java)
                    db.inTransaction { conn -> reconciliationService.handleBatchClosed(conn, event) }
                }
                TOPIC_LEDGER -> {
                    val event = JsonSupport.mapper.readValue(record.value(), LedgerPostingEvent::class.java)
                    db.inTransaction { conn -> reconciliationService.handleLedgerPosting(conn, event) }
                }
            }
        } catch (ex: JsonProcessingException) {
            logger.error("Skipping malformed Kafka message on {}: {}", record.topic(), ex.message)
        } catch (ex: IllegalArgumentException) {
            logger.error("Skipping invalid Kafka payload on {}: {}", record.topic(), ex.message)
        } catch (ex: SQLException) {
            logger.error("Database failure processing Kafka record on {}: {}", record.topic(), ex.message)
            throw ex
        }
    }

    override fun close() {
        scope.cancel()
    }

    companion object {
        const val TOPIC_CLEARING = "settleflow.acquirer.clearing.v1"
        const val TOPIC_BATCH_CLOSED = "settleflow.acquirer.batch-closed.v1"
        const val TOPIC_LEDGER = "settleflow.ledger.postings.v1"
        private const val POLL_TIMEOUT_MS = 300L
        private const val RETRY_DELAY_MS = 2_000L
    }
}
