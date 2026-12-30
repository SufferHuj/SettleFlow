package io.github.sufferhuj.settleflow.core

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode
import org.slf4j.LoggerFactory

object SecretRedactor {
    private const val REDACTED = "[REDACTED]"
    private val logger = LoggerFactory.getLogger(SecretRedactor::class.java)

    private val SENSITIVE_HEADERS =
        setOf(
            "authorization",
            "proxy-authorization",
            "cookie",
            "set-cookie",
            "x-api-key",
            "api-key",
            "x-auth-token",
            "x-access-token",
            "x-refresh-token",
            "x-csrf-token",
            "x-xsrf-token",
            "x-secret-key",
        )

    private val SENSITIVE_HEADER_SEGMENTS =
        setOf(
            "authorization",
            "cookie",
            "password",
            "passwd",
            "passphrase",
            "secret",
            "token",
            "credential",
            "credentials",
        )

    private val SENSITIVE_KEY_SEGMENTS =
        setOf(
            "password",
            "passwd",
            "passphrase",
            "secret",
            "token",
            "authorization",
            "credential",
            "credentials",
        )

    private val SENSITIVE_COMPOUND_TERMS =
        setOf(
            "apikey",
            "privatekey",
            "secretkey",
            "accesskey",
            "clientsecret",
            "accesstoken",
            "refreshtoken",
            "idtoken",
            "authtoken",
            "jwttoken",
            "sessiontoken",
            "csrftoken",
            "xsrftoken",
        )

    private val WORD_SPLIT_REGEX = Regex("""(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|[_\-\s]+""")
    private val URL_CREDS_REGEX = Regex("""([a-zA-Z][a-zA-Z0-9+.-]*://)([^/@\s]+)@""")
    private val BEARER_OR_BASIC_REGEX = Regex("""(?i)\b(bearer|basic)\s+[A-Za-z0-9._~+/=-]+""")
    private val AUTH_TOKEN_SCHEME_REGEX =
        Regex("""(?i)(authorization["']?\s*[:=]\s*["']?token\s+)[A-Za-z0-9._~+/=-]+""")
    private val STANDALONE_TOKEN_SCHEME_REGEX =
        Regex("""(?i)\b(token)\s+(?=[A-Za-z0-9._~+/=-]*[0-9._~+/=-])[A-Za-z0-9._~+/=-]+""")
    private val KEY_VALUE_SECRET_REGEX =
        Regex(
            """(?i)\b([a-z0-9_-]*(?:password|passwd|passphrase|secret|api[_-]?key|private[_-]?key|secret[_-]?key|""" +
                """access[_-]?key|access[_-]?token|refresh[_-]?token|id[_-]?token|auth[_-]?token|""" +
                """jwt[_-]?token|credentials?|token))(["']?\s*[:=]\s*)""" +
                """(?:"([^"]*)"|'([^']*)'|(\[REDACTED\]|[^&\s#"'<>)\],}]+))""",
        )

    fun redactHeaders(headers: Map<String, String>): Map<String, String> =
        headers.mapValues { (key, value) ->
            if (isSensitiveHeader(key)) REDACTED else redactText(value)
        }

    fun redactText(input: String): String {
        val noUrlCreds = URL_CREDS_REGEX.replace(input, "$1$REDACTED@")
        val noBearer = BEARER_OR_BASIC_REGEX.replace(noUrlCreds) { match -> "${match.groupValues[1]} $REDACTED" }
        val noAuthToken = AUTH_TOKEN_SCHEME_REGEX.replace(noBearer) { match -> "${match.groupValues[1]}$REDACTED" }
        val noTokenScheme =
            STANDALONE_TOKEN_SCHEME_REGEX.replace(noAuthToken) { match -> "${match.groupValues[1]} $REDACTED" }
        return redactKeyValues(noTokenScheme)
    }

    fun redactBody(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return rawBody
        return if (trimmed.startsWith('{') || trimmed.startsWith('[')) {
            redactJson(trimmed)
        } else {
            redactText(rawBody)
        }
    }

    private fun redactKeyValues(text: String): String =
        KEY_VALUE_SECRET_REGEX.replace(text) { match ->
            val key = match.groupValues[1]
            val separator = match.groupValues[2]
            val doubleQuoted = match.groups[3]
            val singleQuoted = match.groups[4]
            val unquoted = match.groupValues[5]
            when {
                doubleQuoted != null -> "$key$separator\"$REDACTED\""
                singleQuoted != null -> "$key$separator'$REDACTED'"
                unquoted == REDACTED -> match.value
                else -> "$key$separator$REDACTED"
            }
        }

    private fun isSensitiveHeader(headerName: String): Boolean {
        val lower = headerName.lowercase()
        if (lower in SENSITIVE_HEADERS) return true
        val segments = lower.split('-', '_')
        if (segments.any { it in SENSITIVE_HEADER_SEGMENTS }) return true
        val normalized = lower.replace("-", "").replace("_", "")
        return SENSITIVE_COMPOUND_TERMS.any { term -> term in normalized }
    }

    internal fun redactParameterValue(
        name: String,
        value: String,
    ): String = if (isSensitiveKey(name)) REDACTED else redactText(value)

    private fun isSensitiveKey(fieldName: String): Boolean {
        val segments =
            fieldName
                .split(WORD_SPLIT_REGEX)
                .filter(String::isNotEmpty)
                .map(String::lowercase)
        if (segments.any { it in SENSITIVE_KEY_SEGMENTS }) return true
        val normalized = fieldName.lowercase().replace("_", "").replace("-", "")
        return SENSITIVE_COMPOUND_TERMS.any { term -> term in normalized }
    }

    private fun redactJson(rawJson: String): String =
        try {
            val tree = JsonMapper.shared.readTree(rawJson)
            val scrubbed = scrubNode(tree)
            JsonMapper.shared.writeValueAsString(scrubbed)
        } catch (ex: JsonProcessingException) {
            logger.debug("Body is not valid JSON during redaction: {}", ex.originalMessage)
            redactText(rawJson)
        }

    private fun scrubNode(node: JsonNode): JsonNode =
        when (node) {
            is ObjectNode -> {
                val copy = JsonMapper.shared.createObjectNode()
                node.properties().forEach { (field, value) ->
                    if (isSensitiveKey(field)) {
                        copy.put(field, REDACTED)
                    } else {
                        copy.set<JsonNode>(field, scrubNode(value))
                    }
                }
                copy
            }
            is ArrayNode -> {
                val copy = JsonMapper.shared.createArrayNode()
                node.forEach { element -> copy.add(scrubNode(element)) }
                copy
            }
            is TextNode -> TextNode.valueOf(redactText(node.asText()))
            else -> node
        }
}
