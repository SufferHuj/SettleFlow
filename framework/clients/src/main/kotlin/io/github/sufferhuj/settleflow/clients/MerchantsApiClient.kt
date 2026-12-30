package io.github.sufferhuj.settleflow.clients

import com.fasterxml.jackson.core.type.TypeReference
import io.github.sufferhuj.settleflow.core.ApiResponse
import io.github.sufferhuj.settleflow.models.CreateMerchantDto
import io.github.sufferhuj.settleflow.models.HealthDto
import io.github.sufferhuj.settleflow.models.MerchantDto
import io.github.sufferhuj.settleflow.models.PageDto
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode

open class HealthApi(
    clientProvider: () -> HttpClient,
    maxResponseBytesProvider: () -> Long,
) : SettleFlowApiBase(clientProvider, maxResponseBytesProvider) {
    suspend fun healthz(expectedStatus: HttpStatusCode? = HttpStatusCode.OK): ApiResponse<HealthDto> =
        executeGetJson(HEALTH_TYPE, expectedStatus) {
            url { appendEncodedSegments("healthz") }
        }

    suspend fun openApiYaml(expectedStatus: HttpStatusCode? = HttpStatusCode.OK): ApiResponse<String> =
        executeGet(expectedStatus) {
            url { appendEncodedSegments("openapi.yaml") }
            header(HttpHeaders.Accept, YAML_CONTENT_TYPE)
        }

    private companion object {
        private const val YAML_CONTENT_TYPE = "application/yaml"
        private val HEALTH_TYPE = object : TypeReference<HealthDto>() {}
    }
}

object HealthApiClient : HealthApi(
    clientProvider = { SettleFlowApiClientHolder.sharedClientRef },
    maxResponseBytesProvider = { SettleFlowApiClientHolder.sharedMaxResponseBytes },
)

open class MerchantsApi(
    clientProvider: () -> HttpClient,
    maxResponseBytesProvider: () -> Long,
) : SettleFlowApiBase(clientProvider, maxResponseBytesProvider) {
    suspend fun create(
        request: CreateMerchantDto,
        expectedStatus: HttpStatusCode? = HttpStatusCode.Created,
    ): ApiResponse<MerchantDto> =
        executePostJson(request, MERCHANT_TYPE, expectedStatus) {
            appendEncodedSegments("api", "v1", "merchants")
        }

    suspend fun getById(
        merchantId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<MerchantDto> =
        executeGetJson(MERCHANT_TYPE, expectedStatus) {
            url { appendEncodedSegments("api", "v1", "merchants", merchantId) }
        }

    suspend fun list(
        page: Int? = null,
        pageSize: Int? = null,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<PageDto<MerchantDto>> =
        executeGetJson(MERCHANT_PAGE_TYPE, expectedStatus) {
            url { appendEncodedSegments("api", "v1", "merchants") }
            parameter("page", page)
            parameter("pageSize", pageSize)
        }

    suspend fun delete(
        merchantId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.NoContent,
    ): ApiResponse<Unit> =
        executeDelete(expectedStatus) {
            appendEncodedSegments("api", "v1", "merchants", merchantId)
        }

    private companion object {
        private val MERCHANT_TYPE = object : TypeReference<MerchantDto>() {}
        private val MERCHANT_PAGE_TYPE = object : TypeReference<PageDto<MerchantDto>>() {}
    }
}

object MerchantsApiClient : MerchantsApi(
    clientProvider = { SettleFlowApiClientHolder.sharedClientRef },
    maxResponseBytesProvider = { SettleFlowApiClientHolder.sharedMaxResponseBytes },
)

internal object SettleFlowApiClientHolder : SettleFlowApiBase() {
    val sharedClientRef: HttpClient
        get() = client

    val sharedMaxResponseBytes: Long
        get() = maxResponseBytes
}
