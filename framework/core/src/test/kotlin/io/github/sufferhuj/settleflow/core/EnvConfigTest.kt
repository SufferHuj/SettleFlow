package io.github.sufferhuj.settleflow.core

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class EnvConfigTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `loads defaults when env file is missing and redacts password in toString`() {
        val config = EnvConfig.load(envFile = tempDir.resolve("missing.env"), systemEnv = emptyMap())
        config.postgresPort shouldBe 5434
        config.settleflowBaseUrl shouldBe "http://localhost:8080"
        config.wiremockAdminUrl shouldBe "http://localhost:8089"
        config.httpMaxResponseBytes shouldBe 16L * 1024L * 1024L
        config.toString() shouldNotContain config.postgresRoPassword
        config.toString() shouldContain "[REDACTED]"
    }

    @Test
    fun `parses export prefix quotes and inline comments with system env precedence`() {
        val envFile = tempDir.resolve(".env")
        Files.writeString(
            envFile,
            """
            # comment line
            export SETTLEFLOW_BASE_URL=http://file-host:9090/ # inline comment
            POSTGRES_PORT=5439 # db port
            POSTGRES_RO_PASSWORD="pa#ss\"word" # keep hash inside quotes
            KAFKA_CLIENT_ID='single # quoted' # trailing comment
            """.trimIndent(),
        )
        val config =
            EnvConfig.load(
                envFile = envFile,
                systemEnv = mapOf("POSTGRES_PORT" to "5500"),
            )
        config.settleflowBaseUrl shouldBe "http://file-host:9090"
        config.postgresPort shouldBe 5500
        config.postgresRoPassword shouldBe "pa#ss\"word"
        config.kafkaClientId shouldBe "single # quoted"
    }

    @Test
    fun `rejects invalid ports and non-positive or non-numeric http timeouts naming variable`() {
        val missing = tempDir.resolve("none.env")
        shouldThrow<IllegalArgumentException> {
            EnvConfig.load(missing, mapOf("POSTGRES_PORT" to "0"))
        }.message shouldContain "POSTGRES_PORT"

        shouldThrow<IllegalArgumentException> {
            EnvConfig.load(missing, mapOf("POSTGRES_PORT" to "70000"))
        }.message shouldContain "POSTGRES_PORT"

        shouldThrow<IllegalArgumentException> {
            EnvConfig.load(missing, mapOf("HTTP_CONNECT_TIMEOUT_MS" to "abc"))
        }.message shouldContain "HTTP_CONNECT_TIMEOUT_MS"

        shouldThrow<IllegalArgumentException> {
            EnvConfig.load(missing, mapOf("HTTP_REQUEST_TIMEOUT_MS" to "-5"))
        }.message shouldContain "HTTP_REQUEST_TIMEOUT_MS"

        shouldThrow<IllegalArgumentException> {
            EnvConfig.load(missing, mapOf("HTTP_MAX_RESPONSE_BYTES" to "0"))
        }.message shouldContain "HTTP_MAX_RESPONSE_BYTES"
    }

    @Test
    fun `rejects unsafe endpoints without echoing the supplied value`() {
        val missing = tempDir.resolve("none.env")
        mapOf(
            "SETTLEFLOW_BASE_URL" to "https://user:private-value@localhost",
            "WIREMOCK_ADMIN_URL" to "http://localhost?token=private-value",
        ).forEach { (key, endpoint) ->
            val error = shouldThrow<IllegalArgumentException> { EnvConfig.load(missing, mapOf(key to endpoint)) }
            error.message shouldContain key
            error.message shouldNotContain "private-value"
        }
    }
}
