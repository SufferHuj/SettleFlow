package io.github.sufferhuj.settleflow.core

import java.nio.file.Files
import java.nio.file.Path

data class EnvConfig(
    val settleflowBaseUrl: String,
    val wiremockAdminUrl: String,
    val postgresHost: String,
    val postgresPort: Int,
    val postgresDb: String,
    val postgresRoUser: String,
    val postgresRoPassword: String,
    val kafkaBootstrapServers: String,
    val kafkaClientId: String,
    val httpConnectTimeoutMs: Long,
    val httpRequestTimeoutMs: Long,
    val httpMaxResponseBytes: Long,
) {
    val postgresJdbcUrl: String
        get() = "jdbc:postgresql://$postgresHost:$postgresPort/$postgresDb"

    companion object {
        private const val DEFAULT_PG_PORT = 5434
        private const val DEFAULT_CONNECT_TIMEOUT_MS = 5_000L
        private const val DEFAULT_REQUEST_TIMEOUT_MS = 15_000L
        private const val DEFAULT_MAX_RESPONSE_BYTES = 16L * 1024L * 1024L

        fun load(
            envFile: Path = Path.of(".env"),
            systemEnv: Map<String, String> = System.getenv(),
        ): EnvConfig {
            val fileValues = readDotEnv(envFile)

            fun get(
                key: String,
                default: String,
            ): String =
                systemEnv[key]?.takeIf(String::isNotBlank) ?: fileValues[key]?.takeIf(String::isNotBlank) ?: default

            val portRaw = get("POSTGRES_PORT", DEFAULT_PG_PORT.toString())
            val port =
                portRaw.toIntOrNull()
                    ?: throw IllegalArgumentException("POSTGRES_PORT must be a valid integer, got '$portRaw'")
            val connectRaw = get("HTTP_CONNECT_TIMEOUT_MS", DEFAULT_CONNECT_TIMEOUT_MS.toString())
            val requestRaw = get("HTTP_REQUEST_TIMEOUT_MS", DEFAULT_REQUEST_TIMEOUT_MS.toString())
            val maxBytesRaw = get("HTTP_MAX_RESPONSE_BYTES", DEFAULT_MAX_RESPONSE_BYTES.toString())
            return EnvConfig(
                settleflowBaseUrl = get("SETTLEFLOW_BASE_URL", "http://localhost:8080").trimEnd('/'),
                wiremockAdminUrl = get("WIREMOCK_ADMIN_URL", "http://localhost:8089").trimEnd('/'),
                postgresHost = get("POSTGRES_HOST", "localhost"),
                postgresPort = port,
                postgresDb = get("POSTGRES_DB", "settleflow"),
                postgresRoUser = get("POSTGRES_RO_USER", "settleflow_ro"),
                postgresRoPassword = get("POSTGRES_RO_PASSWORD", "change_me_local_ro"),
                kafkaBootstrapServers = get("KAFKA_BOOTSTRAP_SERVERS", "localhost:9092"),
                kafkaClientId = get("KAFKA_CLIENT_ID", "settleflow-qa"),
                httpConnectTimeoutMs = connectRaw.toLong(),
                httpRequestTimeoutMs = requestRaw.toLong(),
                httpMaxResponseBytes = maxBytesRaw.toLong(),
            )
        }

        internal fun readDotEnv(path: Path): Map<String, String> {
            if (!Files.isRegularFile(path)) return emptyMap()
            return Files
                .readAllLines(path, Charsets.UTF_8)
                .asSequence()
                .map(String::trim)
                .filter { line -> line.isNotEmpty() && !line.startsWith('#') && '=' in line }
                .associate { line ->
                    val idx = line.indexOf('=')
                    val key = line.substring(0, idx).trim()
                    val value =
                        line
                            .substring(idx + 1)
                            .trim()
                            .removeSurrounding("\"")
                            .removeSurrounding("'")
                    key to value
                }
        }
    }
}
