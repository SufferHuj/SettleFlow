package io.github.sufferhuj.settleflow.sut.http

import io.github.sufferhuj.settleflow.sut.domain.ActorRole
import io.github.sufferhuj.settleflow.sut.domain.ApiException
import io.github.sufferhuj.settleflow.sut.domain.apiRequire
import io.ktor.server.application.ApplicationCall
import java.util.UUID

object RequestParams {
    const val HTTP_BAD_REQUEST = 400
    private const val DEFAULT_PAGE = 1
    private const val DEFAULT_PAGE_SIZE = 20
    private const val MAX_PAGE_SIZE = 50

    fun uuidParam(
        call: ApplicationCall,
        name: String,
    ): UUID {
        val raw =
            call.parameters[name]
                ?: throw ApiException(HTTP_BAD_REQUEST, "VALIDATION_ERROR", "Missing path parameter $name")
        return parseUuid(raw, name)
    }

    fun parseUuid(
        raw: String,
        name: String,
    ): UUID =
        try {
            UUID.fromString(raw)
        } catch (ex: IllegalArgumentException) {
            throw ApiException(HTTP_BAD_REQUEST, "VALIDATION_ERROR", "Invalid UUID for $name: $raw", ex)
        }

    fun pagination(call: ApplicationCall): Pair<Int, Int> {
        val page = parseIntParam(call.request.queryParameters["page"], "page", DEFAULT_PAGE)
        val pageSize = parseIntParam(call.request.queryParameters["pageSize"], "pageSize", DEFAULT_PAGE_SIZE)
        apiRequire(page >= 1, HTTP_BAD_REQUEST, "VALIDATION_ERROR", "page must be >= 1")
        apiRequire(
            pageSize in 1..MAX_PAGE_SIZE,
            HTTP_BAD_REQUEST,
            "VALIDATION_ERROR",
            "pageSize must be between 1 and $MAX_PAGE_SIZE",
        )
        return page to pageSize
    }

    fun requiredHeader(
        call: ApplicationCall,
        name: String,
    ): String {
        val value = call.request.headers[name]?.trim()
        apiRequire(!value.isNullOrEmpty(), HTTP_BAD_REQUEST, "VALIDATION_ERROR", "Missing required header $name")
        return value.orEmpty()
    }

    fun actorRole(call: ApplicationCall): ActorRole {
        val raw = requiredHeader(call, "X-Actor-Role")
        return try {
            ActorRole.valueOf(raw)
        } catch (ex: IllegalArgumentException) {
            throw ApiException(HTTP_BAD_REQUEST, "VALIDATION_ERROR", "Unknown X-Actor-Role: $raw", ex)
        }
    }

    inline fun <reified E : Enum<E>> optionalEnumQuery(
        call: ApplicationCall,
        name: String,
    ): E? {
        val raw = call.request.queryParameters[name] ?: return null
        return try {
            enumValueOf<E>(raw)
        } catch (ex: IllegalArgumentException) {
            throw ApiException(HTTP_BAD_REQUEST, "VALIDATION_ERROR", "Invalid $name: $raw", ex)
        }
    }

    private fun parseIntParam(
        raw: String?,
        name: String,
        defaultValue: Int,
    ): Int =
        if (raw == null) {
            defaultValue
        } else {
            raw.toIntOrNull()
                ?: throw ApiException(HTTP_BAD_REQUEST, "VALIDATION_ERROR", "$name must be an integer")
        }
}
