package io.github.sufferhuj.settleflow.core

import com.fasterxml.jackson.core.type.TypeReference
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class ApiResponseTest {
    private data class Payload(
        val id: String,
        val count: Int,
    )

    @Test
    fun `memoizes body deserialization supports bodyAs and exposes case-insensitive contentType`() {
        val calls = AtomicInteger(0)
        val raw = """{"id":"p-1","count":3}"""
        val response =
            ApiResponse(
                status = HttpStatusCode.OK,
                headers = mapOf("content-type" to "application/json; charset=utf-8"),
                rawBody = raw,
                rawBytes = raw.toByteArray(Charsets.UTF_8),
                bodyDeserializer = { json ->
                    calls.incrementAndGet()
                    JsonMapper.shared.readValue(json, Payload::class.java)
                },
            )
        response.contentType shouldBe "application/json; charset=utf-8"
        response.body() shouldBe Payload("p-1", 3)
        response.body() shouldBe Payload("p-1", 3)
        calls.get() shouldBe 1

        response.bodyAs(Payload::class.java) shouldBe Payload("p-1", 3)
        response.bodyAs(object : TypeReference<Map<String, Any>>() {})["id"] shouldBe "p-1"
    }
}
