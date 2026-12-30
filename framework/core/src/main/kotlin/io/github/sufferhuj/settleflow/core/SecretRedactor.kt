package io.github.sufferhuj.settleflow.core

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode

object SecretRedactor {
    private const val REDACTED = "[REDACTED]"

    private val SENSITIVE_HEADERS =
        setOf(
            "authorization",
            "proxy-authorization",
            "cookie",
            "set-cookie",
            "x-api-key",
            "x-auth-token",
        )

    private val SENSITIVE_KEYS =
        setOf(
            "password",
            "secret",
            "token",
            "accesstoken",
            "refreshtoken",
            "apikey",
            "authorization",
            "privatekey",
            "clientsecret",
        )

    private val URL_CREDS_REGEX = Regex("([a-zA-Z][a-zA-Z0-9+.-]*://)([^/@\\s:]+):([^/@\\s]+)@")
    private val BEARER_OR_BASIC_REGEX = Regex("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]+")
    private val QUERY_SECRET_REGEX =
        Regex("(?i)([?&](?:token|api_key|apikey|password|secret|access_token)=)[^&\\s]+")

    fun redactHeaders(headers: Map<String, String>): Map<String, String> =
        headers.mapValues { (key, value) ->
            if (key.lowercase() in SENSITIVE_HEADERS) REDACTED else redactText(value)
        }

    fun redactText(input: String): String {
        val noUrlCreds = URL_CREDS_REGEX.replace(input, "$1$REDACTED@")
        val noAuthSchemes = BEARER_OR_BASIC_REGEX.replace(noUrlCreds) { match -> "${match.groupValues[1]} $REDACTED" }
        return QUERY_SECRET_REGEX.replace(noAuthSchemes, "$1$REDACTED")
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

    private fun redactJson(rawJson: String): String =
        try {
            val tree = JsonMapper.shared.readTree(rawJson)
            val scrubbed = scrubNode(tree)
            JsonMapper.shared.writeValueAsString(scrubbed)
        } catch (ex: JsonProcessingException) {
            redactText(rawJson).also {
                org.slf4j.LoggerFactory
                    .getLogger(SecretRedactor::class.java)
                    .debug("Body is not valid JSON during redaction: {}", ex.originalMessage)
            }
        }

    private fun scrubNode(node: JsonNode): JsonNode =
        when (node) {
            is ObjectNode -> {
                val copy = JsonMapper.shared.createObjectNode()
                node.properties().forEach { (field, value) ->
                    val normalized = field.lowercase().replace("_", "").replace("-", "")
                    if (normalized in SENSITIVE_KEYS) {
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
