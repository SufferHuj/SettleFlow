package io.github.sufferhuj.settleflow.core

import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.registerKotlinModule

/**
 * Shared Jackson mappers configured for ISO-8601 timestamps and exact plain `BigDecimal` handling.
 *
 * Do NOT mutate [shared] or [strict] post-initialization; call [copy] or [strictCopy] if custom
 * configuration is needed for a specific caller or test.
 */
object JsonMapper {
    /**
     * Lenient mapper (`FAIL_ON_UNKNOWN_PROPERTIES` disabled) retained for general DTO/Kafka reads
     * where additive server fields should remain backwards-compatible.
     */
    val shared: ObjectMapper = createBaseMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)

    /**
     * Strict mapper (`FAIL_ON_UNKNOWN_PROPERTIES` enabled) for contract assertions that must reject
     * undocumented extra JSON properties.
     */
    val strict: ObjectMapper = createBaseMapper().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)

    fun copy(): ObjectMapper = shared.copy()

    fun strictCopy(): ObjectMapper = strict.copy()

    private fun createBaseMapper(): ObjectMapper =
        ObjectMapper()
            .registerKotlinModule()
            .registerModule(JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .configure(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES, false)
            .enable(JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN)
}
