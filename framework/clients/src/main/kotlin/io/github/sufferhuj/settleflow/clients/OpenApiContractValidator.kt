package io.github.sufferhuj.settleflow.clients

import com.atlassian.oai.validator.OpenApiInteractionValidator
import com.atlassian.oai.validator.model.SimpleResponse

/**
 * Runtime OpenAPI 3.0.3 response contract verifier backed by Atlassian Swagger Request Validator.
 */
class OpenApiContractValidator(
    openApiYaml: String,
) {
    private val validator: OpenApiInteractionValidator =
        OpenApiInteractionValidator
            .createForInlineApiSpecification(openApiYaml)
            .build()

    fun assertResponseValid(
        method: String,
        path: String,
        statusCode: Int,
        contentType: String,
        responseBody: String,
    ) {
        val request =
            com.atlassian.oai.validator.model.Request.Method
                .valueOf(method.uppercase())
        val response =
            SimpleResponse
                .Builder(statusCode)
                .withContentType(contentType)
                .withBody(responseBody)
                .build()
        val report = validator.validateResponse(path, request, response)
        if (report.hasErrors()) {
            val details = report.messages.joinToString("\n") { msg -> "- [${msg.level}] ${msg.message}" }
            throw AssertionError("OpenAPI contract mismatch for $method $path (HTTP $statusCode):\n$details")
        }
    }
}
