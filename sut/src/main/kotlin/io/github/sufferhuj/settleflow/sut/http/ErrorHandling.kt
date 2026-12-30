package io.github.sufferhuj.settleflow.sut.http

import com.fasterxml.jackson.core.JsonProcessingException
import io.github.sufferhuj.settleflow.sut.domain.ApiException
import io.github.sufferhuj.settleflow.sut.domain.ErrorResponse
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("SettleFlowErrorHandling")

fun Application.configureErrorHandling() {
    install(StatusPages) {
        exception<ApiException> { call, cause ->
            call.respond(HttpStatusCode.fromValue(cause.httpStatus), ErrorResponse(cause.code, cause.message))
        }
        exception<BadRequestException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("VALIDATION_ERROR", cause.message ?: "Malformed request body"),
            )
        }
        exception<JsonProcessingException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("VALIDATION_ERROR", cause.originalMessage ?: "Invalid JSON payload"),
            )
        }
        exception<IllegalArgumentException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ErrorResponse("VALIDATION_ERROR", cause.message ?: "Invalid argument"),
            )
        }
        exception<Throwable> { call, cause ->
            logger.error("Unhandled server error", cause)
            call.respond(
                HttpStatusCode.InternalServerError,
                ErrorResponse("INTERNAL_ERROR", "Unexpected server error"),
            )
        }
    }
}
