package io.github.sufferhuj.settleflow.testdata

import io.github.sufferhuj.settleflow.clients.MerchantsApiClient
import io.github.sufferhuj.settleflow.models.CreateMerchantDto
import io.github.sufferhuj.settleflow.models.MerchantDto
import io.qameta.allure.Allure
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Minimal lifecycle fixture ensuring every test creates isolated prerequisite data
 * and executes teardown even when assertions or cancellations interrupt the test body.
 */
class FixtureScope {
    private val cleanups = mutableListOf<suspend () -> Unit>()

    fun onCleanup(action: suspend () -> Unit) {
        cleanups.add(action)
    }

    suspend fun createMerchant(request: CreateMerchantDto = SettlementDataFactory.merchantRequest()): MerchantDto {
        val merchant = MerchantsApiClient.create(request).body()
        Allure.parameter("merchantId", merchant.id)
        Allure.parameter("merchantCode", merchant.code)
        onCleanup { MerchantsApiClient.delete(merchant.id) }
        return merchant
    }

    suspend fun runCleanups() {
        var firstError: Throwable? = null
        withContext(NonCancellable) {
            cleanups.asReversed().forEach { cleanup ->
                try {
                    cleanup()
                } catch (ex: AssertionError) {
                    if (firstError == null) firstError = ex
                }
            }
        }
        cleanups.clear()
        firstError?.let { throw it }
    }
}

suspend fun <T> withFixture(block: suspend FixtureScope.() -> T): T {
    val scope = FixtureScope()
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
