package io.github.sufferhuj.settleflow.messaging

import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Deterministic coroutine-friendly polling utility replacing Thread.sleep in async checks.
 */
suspend fun <T> awaitUntil(
    description: String,
    timeout: Duration = 20.seconds,
    interval: Duration = 250.milliseconds,
    producer: suspend () -> T,
    predicate: (T) -> Boolean,
): T {
    val deadline = TimeSource.Monotonic.markNow() + timeout
    var lastValue = producer()
    while (!predicate(lastValue)) {
        if (deadline.hasPassedNow()) {
            throw AssertionError("Timed out after $timeout waiting for: $description (last=$lastValue)")
        }
        delay(interval)
        lastValue = producer()
    }
    return lastValue
}
