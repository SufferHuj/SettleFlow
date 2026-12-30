package io.github.sufferhuj.settleflow.clients

import com.fasterxml.jackson.core.type.TypeReference
import io.github.sufferhuj.settleflow.core.ApiResponse
import io.github.sufferhuj.settleflow.models.CreateMerchantDto
import io.github.sufferhuj.settleflow.models.HealthDto
import io.github.sufferhuj.settleflow.models.MerchantDto
import io.github.sufferhuj.settleflow.models.PageDto
import io.ktor.client.request.parameter
import io.ktor.http.HttpStatusCode

object HealthApiClient : SettleFlowApiBase() {
    private val HEALTH_TYPE = object : TypeReference<HealthDto>() {}

    suspend fun healthz(expectedStatus: HttpStatusCode? = HttpStatusCode.OK): ApiResponse<HealthDto> =
        executeGetJson("healthz", HEALTH_TYPE, expectedStatus)

    suspend fun openApiYaml(expectedStatus: HttpStatusCode? = HttpStatusCode.OK): ApiResponse<String> =
        executeGet("openapi.yaml", expectedStatus)
}

object MerchantsApiClient : SettleFlowApiBase() {
    private const val PATH = "api/v1/merchants"
    private val MERCHANT_TYPE = object : TypeReference<MerchantDto>() {}
    private val MERCHANT_PAGE_TYPE = object : TypeReference<PageDto<MerchantDto>>() {}

    suspend fun create(
        request: CreateMerchantDto,
        expectedStatus: HttpStatusCode? = HttpStatusCode.Created,
    ): ApiResponse<MerchantDto> = executePostJson(PATH, request, MERCHANT_TYPE, expectedStatus)

    suspend fun getById(
        merchantId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<MerchantDto> = executeGetJson("$PATH/$merchantId", MERCHANT_TYPE, expectedStatus)

    suspend fun list(
        page: Int? = null,
        pageSize: Int? = null,
        expectedStatus: HttpStatusCode? = HttpStatusCode.OK,
    ): ApiResponse<PageDto<MerchantDto>> =
        executeGetJson(PATH, MERCHANT_PAGE_TYPE, expectedStatus) {
            parameter("page", page)
            parameter("pageSize", pageSize)
        }

    suspend fun delete(
        merchantId: String,
        expectedStatus: HttpStatusCode? = HttpStatusCode.NoContent,
    ): ApiResponse<Unit> = executeDelete("$PATH/$merchantId", expectedStatus)
}
