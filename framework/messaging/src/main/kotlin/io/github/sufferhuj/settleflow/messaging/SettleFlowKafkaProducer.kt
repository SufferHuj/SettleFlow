package io.github.sufferhuj.settleflow.messaging

import io.github.sufferhuj.settleflow.core.EnvConfig
import io.github.sufferhuj.settleflow.core.JsonMapper
import io.github.sufferhuj.settleflow.models.AcquirerBatchClosedMessage
import io.github.sufferhuj.settleflow.models.AcquirerClearingMessage
import io.github.sufferhuj.settleflow.models.KafkaTopics
import io.github.sufferhuj.settleflow.models.LedgerPostingMessage
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.serialization.StringSerializer
import java.io.Closeable
import java.util.Properties
import java.util.concurrent.TimeUnit

class SettleFlowKafkaProducer(
    config: EnvConfig = EnvConfig.load(),
) : Closeable {
    private val producer: KafkaProducer<String, String> =
        KafkaProducer(
            Properties().apply {
                put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, config.kafkaBootstrapServers)
                put(ProducerConfig.CLIENT_ID_CONFIG, config.kafkaClientId)
                put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer::class.java.name)
                put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer::class.java.name)
                put(ProducerConfig.ACKS_CONFIG, "all")
                put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true")
            },
        )

    fun publishClearing(event: AcquirerClearingMessage) {
        send(KafkaTopics.ACQUIRER_CLEARING, "${event.batchKey}:${event.paymentRef}", event)
    }

    fun publishBatchClosed(event: AcquirerBatchClosedMessage) {
        send(KafkaTopics.ACQUIRER_BATCH_CLOSED, event.batchKey, event)
    }

    fun publishLedgerPosting(event: LedgerPostingMessage) {
        send(KafkaTopics.LEDGER_POSTINGS, event.paymentRef, event)
    }

    private fun send(
        topic: String,
        key: String,
        payload: Any,
    ) {
        val json = JsonMapper.shared.writeValueAsString(payload)
        producer.send(ProducerRecord(topic, key, json)).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    override fun close() {
        producer.close()
    }

    companion object {
        private const val SEND_TIMEOUT_SECONDS = 10L
    }
}
