package io.github.sufferhuj.settleflow.core

import java.net.URI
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

    override fun toString(): String =
        "EnvConfig(" +
            "settleflowBaseUrl=$settleflowBaseUrl, " +
            "wiremockAdminUrl=$wiremockAdminUrl, " +
            "postgresHost=$postgresHost, " +
            "postgresPort=$postgresPort, " +
            "postgresDb=$postgresDb, " +
            "postgresRoUser=$postgresRoUser, " +
            "postgresRoPassword=[REDACTED], " +
            "kafkaBootstrapServers=$kafkaBootstrapServers, " +
            "kafkaClientId=$kafkaClientId, " +
            "httpConnectTimeoutMs=$httpConnectTimeoutMs, " +
            "httpRequestTimeoutMs=$httpRequestTimeoutMs, " +
            "httpMaxResponseBytes=$httpMaxResponseBytes" +
            ")"

    companion object {
        private const val MIN_PORT = 1
        private const val MAX_PORT = 65_535
        private const val DEFAULT_PG_PORT = 5434
        private const val DEFAULT_CONNECT_TIMEOUT_MS = 5_000L
        private const val DEFAULT_REQUEST_TIMEOUT_MS = 15_000L
        private const val DEFAULT_MAX_RESPONSE_BYTES = 16L * 1024L * 1024L
        private val EXPORT_PREFIX_REGEX = Regex("""^export\s+""")

        val shared: EnvConfig by lazy { load() }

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
            val port = parsePort(portRaw)
            val connectMs =
                parsePositiveLong(
                    "HTTP_CONNECT_TIMEOUT_MS",
                    get("HTTP_CONNECT_TIMEOUT_MS", DEFAULT_CONNECT_TIMEOUT_MS.toString()),
                )
            val requestMs =
                parsePositiveLong(
                    "HTTP_REQUEST_TIMEOUT_MS",
                    get("HTTP_REQUEST_TIMEOUT_MS", DEFAULT_REQUEST_TIMEOUT_MS.toString()),
                )
            val maxBytes =
                parsePositiveLong(
                    "HTTP_MAX_RESPONSE_BYTES",
                    get("HTTP_MAX_RESPONSE_BYTES", DEFAULT_MAX_RESPONSE_BYTES.toString()),
                )
            return EnvConfig(
                settleflowBaseUrl =
                    endpoint("SETTLEFLOW_BASE_URL", get("SETTLEFLOW_BASE_URL", "http://localhost:8080")),
                wiremockAdminUrl = endpoint("WIREMOCK_ADMIN_URL", get("WIREMOCK_ADMIN_URL", "http://localhost:8089")),
                postgresHost = get("POSTGRES_HOST", "localhost"),
                postgresPort = port,
                postgresDb = get("POSTGRES_DB", "settleflow"),
                postgresRoUser = get("POSTGRES_RO_USER", "settleflow_ro"),
                postgresRoPassword = get("POSTGRES_RO_PASSWORD", "change_me_local_ro"),
                kafkaBootstrapServers = get("KAFKA_BOOTSTRAP_SERVERS", "localhost:9092"),
                kafkaClientId = get("KAFKA_CLIENT_ID", "settleflow-qa"),
                httpConnectTimeoutMs = connectMs,
                httpRequestTimeoutMs = requestMs,
                httpMaxResponseBytes = maxBytes,
            )
        }

        internal fun readDotEnv(path: Path): Map<String, String> {
            if (!Files.isRegularFile(path)) return emptyMap()
            return Files
                .readAllLines(path, Charsets.UTF_8)
                .asSequence()
                .map(String::trim)
                .filter { line -> line.isNotEmpty() && !line.startsWith('#') }
                .map { line -> EXPORT_PREFIX_REGEX.replaceFirst(line, "") }
                .filter { line -> '=' in line }
                .mapNotNull { line -> parseEnvEntry(line) }
                .toMap()
        }

        private fun endpoint(
            name: String,
            raw: String,
        ): String {
            val uri = runCatching { URI(raw.trim()) }.getOrNull()
            require(
                uri != null &&
                    uri.scheme?.lowercase() in setOf("http", "https") &&
                    uri.host != null &&
                    uri.userInfo == null &&
                    uri.query == null &&
                    uri.fragment == null &&
                    (uri.port == -1 || uri.port in MIN_PORT..MAX_PORT),
            ) { "$name must be an HTTP(S) base URL without credentials, query or fragment" }
            return uri.toString().trimEnd('/')
        }

        private fun parsePort(raw: String): Int {
            val port =
                raw.toIntOrNull()
                    ?: throw IllegalArgumentException("POSTGRES_PORT must be a valid integer, got '$raw'")
            require(port in MIN_PORT..MAX_PORT) {
                "POSTGRES_PORT must be in range $MIN_PORT..$MAX_PORT, got $port"
            }
            return port
        }

        private fun parsePositiveLong(
            name: String,
            raw: String,
        ): Long {
            val parsed =
                raw.toLongOrNull()
                    ?: throw IllegalArgumentException("$name must be a valid integer, got '$raw'")
            require(parsed > 0L) { "$name must be positive, got $parsed" }
            return parsed
        }

        private fun parseEnvEntry(line: String): Pair<String, String>? {
            val idx = line.indexOf('=')
            val key = line.substring(0, idx).trim()
            if (key.isEmpty()) return null
            val rawValue = line.substring(idx + 1).trim()
            val value =
                when {
                    rawValue.startsWith('"') -> extractQuoted(rawValue, '"')
                    rawValue.startsWith('\'') -> extractQuoted(rawValue, '\'')
                    else -> stripInlineComment(rawValue)
                }
            return key to value
        }

        private fun extractQuoted(
            rawValue: String,
            quote: Char,
        ): String {
            var i = 1
            val out = StringBuilder()
            while (i < rawValue.length) {
                val ch = rawValue[i]
                if (quote == '"' && ch == '\\' && i + 1 < rawValue.length) {
                    val escaped = rawValue[i + 1]
                    if (escaped == '"' || escaped == '\\') {
                        out.append(escaped)
                        i += 2
                        continue
                    }
                }
                if (ch == quote) {
                    return out.toString()
                }
                out.append(ch)
                i++
            }
            return rawValue
        }

        private fun stripInlineComment(rawValue: String): String {
            for (i in rawValue.indices) {
                if (rawValue[i] == '#' && (i == 0 || rawValue[i - 1].isWhitespace())) {
                    return rawValue.substring(0, i).trimEnd()
                }
            }
            return rawValue
        }
    }
}
