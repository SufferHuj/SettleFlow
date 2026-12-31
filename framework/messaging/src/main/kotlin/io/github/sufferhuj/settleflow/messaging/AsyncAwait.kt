package io.github.sufferhuj.settleflow.messaging

import io.github.sufferhuj.settleflow.core.SecretRedactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Deterministic coroutine-aware polling utility compatible with both real time and
 * `kotlinx.coroutines.test.runTest` virtual time (no wall-clock `TimeSource` mixed with `delay`).
 */
suspend fun <T> awaitUntil(
    description: String,
    timeout: Duration = 20.seconds,
    interval: Duration = 250.milliseconds,
    ignoreExceptions: Boolean = true,
    producer: suspend () -> T,
    predicate: (T) -> Boolean,
): T {
    require(timeout > Duration.ZERO) { "timeout must be positive, got $timeout" }
    require(interval > Duration.ZERO) { "interval must be positive, got $interval" }

    val state = PollState<T>()
    val result =
        withTimeoutOrNull(timeout) {
            pollLoop(state, interval, ignoreExceptions, producer, predicate)
        }
    if (result != null) {
        return result.value
    }
    throw AssertionError(
        buildTimeoutMessage(description, timeout, state),
        state.lastError?.let { error ->
            // Keep the failing call site without attaching the unredacted exception chain.
            IllegalStateException(error::class.simpleName).apply { stackTrace = error.stackTrace }
        },
    )
}

suspend fun <T> awaitAssertion(
    description: String,
    timeout: Duration = 20.seconds,
    interval: Duration = 250.milliseconds,
    block: suspend () -> T,
): T =
    awaitUntil(
        description = description,
        timeout = timeout,
        interval = interval,
        ignoreExceptions = true,
        producer = block,
        predicate = { true },
    )

private class PollResult<T>(
    val value: T,
)

private class PollState<T> {
    var attempts: Int = 0
    var hasValue: Boolean = false
    var lastValue: T? = null
    var lastError: Throwable? = null
}

private suspend fun <T> pollLoop(
    state: PollState<T>,
    interval: Duration,
    ignoreExceptions: Boolean,
    producer: suspend () -> T,
    predicate: (T) -> Boolean,
): PollResult<T> {
    while (true) {
        state.attempts++
        val produced = tryProduce(state, ignoreExceptions, producer)
        if (produced != null && predicate(produced.value)) {
            return produced
        }
        delay(interval)
    }
}

private suspend fun <T> tryProduce(
    state: PollState<T>,
    ignoreExceptions: Boolean,
    producer: suspend () -> T,
): PollResult<T>? =
    try {
        val value = producer()
        state.hasValue = true
        state.lastValue = value
        state.lastError = null
        PollResult(value)
    } catch (ex: CancellationException) {
        throw ex
    } catch (ex: AssertionError) {
        handlePollException(state, ignoreExceptions, ex)
    } catch (
        @Suppress("TooGenericExceptionCaught")
        ex: Exception,
    ) {
        handlePollException(state, ignoreExceptions, ex)
    }

private fun <T> handlePollException(
    state: PollState<T>,
    ignoreExceptions: Boolean,
    ex: Throwable,
): PollResult<T>? {
    state.lastError = ex
    if (!ignoreExceptions) {
        throw ex
    }
    return null
}

private fun <T> buildTimeoutMessage(
    description: String,
    timeout: Duration,
    state: PollState<T>,
): String =
    buildString {
        append("Timed out after $timeout (${state.attempts} attempt(s)) waiting for: ")
        append(SecretRedactor.redactText(description))
        if (state.hasValue) {
            append(" (last=${SecretRedactor.redactBody(state.lastValue.toString())})")
        }
        val err = state.lastError
        if (err != null) {
            val detail = err.message?.let { msg -> SecretRedactor.redactBody(msg) }.orEmpty()
            append(" (lastError=${err::class.simpleName}: $detail)")
        }
    }
