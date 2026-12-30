package io.github.sufferhuj.settleflow.testdata

import io.github.sufferhuj.settleflow.clients.MerchantsApi
import io.github.sufferhuj.settleflow.clients.MerchantsApiClient
import io.github.sufferhuj.settleflow.clients.WireMockAdminApi
import io.github.sufferhuj.settleflow.clients.WireMockAdminClient
import io.github.sufferhuj.settleflow.core.CoroutineStepElement
import io.github.sufferhuj.settleflow.core.captureAllureContext
import io.github.sufferhuj.settleflow.messaging.SettleFlowKafkaProducer
import io.github.sufferhuj.settleflow.models.AcquirerBatchClosedMessage
import io.github.sufferhuj.settleflow.models.AcquirerClearingMessage
import io.github.sufferhuj.settleflow.models.CreateMerchantDto
import io.github.sufferhuj.settleflow.models.LedgerPostingMessage
import io.github.sufferhuj.settleflow.models.MerchantDto
import io.ktor.http.HttpStatusCode
import io.qameta.allure.Allure
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import org.apache.kafka.clients.producer.RecordMetadata
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Thread-safe lifecycle fixture ensuring every test creates isolated prerequisite data,
 * scoped WireMock stubs, and Kafka events, and executes all teardown actions in LIFO order
 * even when assertions, exceptions, or cancellations interrupt the test body.
 */
class FixtureScope(
    private val merchantsApi: MerchantsApi = MerchantsApiClient,
    private val wireMockApi: WireMockAdminApi = WireMockAdminClient,
    private val kafkaProducerProvider: () -> SettleFlowKafkaProducer = { SettleFlowKafkaProducer.shared },
) {
    private val cleanups = CopyOnWriteArrayList<suspend () -> Unit>()

    fun onCleanup(action: suspend () -> Unit) {
        cleanups.add(action)
    }

    suspend fun createMerchant(request: CreateMerchantDto = SettlementDataFactory.merchantRequest()): MerchantDto {
        val allureContext = currentCoroutineContext()[CoroutineStepElement] ?: captureAllureContext()
        val merchant = merchantsApi.create(request).body()
        withContext(allureContext) {
            Allure.parameter("merchantId", merchant.id)
            Allure.parameter("merchantCode", merchant.code)
        }
        onCleanup {
            val response = merchantsApi.delete(merchant.id, expectedStatus = null)
            if (response.status != HttpStatusCode.NoContent && response.status != HttpStatusCode.NotFound) {
                throw AssertionError(
                    "Expected HTTP 204 or 404 deleting fixture merchant '${merchant.id}' " +
                        "but got ${response.status.value}",
                )
            }
        }
        return merchant
    }

    suspend fun stubCaseTrackerError(
        statusCode: Int,
        message: String = "Simulated upstream failure",
        batchKey: String? = null,
        paymentRef: String? = null,
        fixedDelayMilliseconds: Int? = null,
    ): String {
        val stubId =
            wireMockApi.stubCaseTrackerError(
                statusCode = statusCode,
                message = message,
                batchKey = batchKey,
                paymentRef = paymentRef,
                fixedDelayMilliseconds = fixedDelayMilliseconds,
            )
        onCleanup { wireMockApi.deleteStub(stubId) }
        return stubId
    }

    suspend fun stubCaseTrackerDelay(
        delayMs: Int,
        statusCode: Int = HttpStatusCode.Created.value,
        batchKey: String? = null,
        paymentRef: String? = null,
    ): String {
        val stubId =
            wireMockApi.stubCaseTrackerDelay(
                delayMs = delayMs,
                statusCode = statusCode,
                batchKey = batchKey,
                paymentRef = paymentRef,
            )
        onCleanup { wireMockApi.deleteStub(stubId) }
        return stubId
    }

    suspend fun publishClearing(event: AcquirerClearingMessage): RecordMetadata =
        kafkaProducerProvider().publishClearing(event)

    suspend fun publishBatchClosed(event: AcquirerBatchClosedMessage): RecordMetadata =
        kafkaProducerProvider().publishBatchClosed(event)

    suspend fun publishLedgerPosting(event: LedgerPostingMessage): RecordMetadata =
        kafkaProducerProvider().publishLedgerPosting(event)

    suspend fun publishRaw(
        topic: String,
        key: String,
        payload: String,
    ): RecordMetadata = kafkaProducerProvider().publishRaw(topic, key, payload)

    suspend fun runCleanups() {
        val snapshot = cleanups.toList()
        var firstError: Throwable? = null
        try {
            withContext(NonCancellable) {
                snapshot.asReversed().forEach { cleanup ->
                    try {
                        cleanup()
                    } catch (ex: AssertionError) {
                        firstError = recordError(firstError, ex)
                    } catch (
                        @Suppress("TooGenericExceptionCaught")
                        ex: Exception,
                    ) {
                        firstError = recordError(firstError, ex)
                    }
                }
            }
        } finally {
            cleanups.clear()
        }
        firstError?.let { throw it }
    }

    private fun recordError(
        current: Throwable?,
        next: Throwable,
    ): Throwable {
        if (current == null) {
            return next
        }
        current.addSuppressed(next)
        return current
    }
}

suspend fun <T> withFixture(
    scope: FixtureScope = FixtureScope(),
    block: suspend FixtureScope.() -> T,
): T {
    val bodyResult = runCatching { scope.block() }
    val cleanupResult = runCatching { scope.runCleanups() }
    val bodyError = bodyResult.exceptionOrNull()
    val cleanupError = cleanupResult.exceptionOrNull()
    if (bodyError != null) {
        if (cleanupError != null) bodyError.addSuppressed(cleanupError)
        throw bodyError
    }
    if (cleanupError != null) {
        throw cleanupError
    }
    return bodyResult.getOrThrow()
}
