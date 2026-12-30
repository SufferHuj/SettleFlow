package io.github.sufferhuj.settleflow.core

import io.qameta.allure.Allure
import io.qameta.allure.AllureLifecycle
import io.qameta.allure.internal.AllureThreadContext
import io.qameta.allure.model.Parameter
import io.qameta.allure.model.Status
import io.qameta.allure.model.StepResult
import io.qameta.allure.util.ResultsUtils
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.lang.reflect.Field
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

private val STEP_PARAMETER_LOCK = Any()

/**
 * Propagates the active Allure step stack and root test case UUID across coroutine suspensions,
 * dispatcher switches, and parallel child coroutines by saving and restoring [AllureThreadContext]
 * on every thread hop.
 */
class CoroutineStepElement(
    val stepUuid: String,
    val rootTestCaseUuid: String? = null,
    internal val stepStack: List<String> = emptyList(),
) : AbstractCoroutineContextElement(Key),
    ThreadContextElement<CoroutineStepElement.SavedThreadState?> {
    data class SavedThreadState(
        val lifecycle: AllureLifecycle,
        val previousStack: List<String>,
    )

    override fun updateThreadContext(context: CoroutineContext): SavedThreadState? {
        if (stepStack.isEmpty()) return null
        val lifecycle = Allure.getLifecycle()
        val previous = AllureContextBridge.replaceStack(lifecycle, stepStack)
        return SavedThreadState(lifecycle, previous)
    }

    override fun restoreThreadContext(
        context: CoroutineContext,
        oldState: SavedThreadState?,
    ) {
        if (oldState == null) return
        AllureContextBridge.replaceStack(oldState.lifecycle, oldState.previousStack)
    }

    companion object Key : CoroutineContext.Key<CoroutineStepElement>
}

class StepScope(
    private val stepUuid: String,
) {
    fun parameter(
        name: String,
        value: String,
    ) {
        synchronized(STEP_PARAMETER_LOCK) {
            Allure.getLifecycle().updateStep(stepUuid) { step ->
                step.parameters.add(
                    Parameter().setName(name).setValue(SecretRedactor.redactParameterValue(name, value)),
                )
            }
        }
    }
}

/**
 * Captures the calling thread's active Allure test/step stack as a [CoroutineContext] element
 * so top-level `async { step(...) }` blocks launched on worker threads stay attached to the test.
 */
fun captureAllureContext(): CoroutineContext {
    val stack = AllureContextBridge.snapshot(Allure.getLifecycle())
    return if (stack.isNotEmpty()) {
        CoroutineStepElement(stepUuid = stack.first(), rootTestCaseUuid = stack.last(), stepStack = stack)
    } else {
        EmptyCoroutineContext
    }
}

suspend fun <T> step(
    name: String,
    parameters: Map<String, String> = emptyMap(),
    block: suspend StepScope.() -> T,
): T {
    val lifecycle = Allure.getLifecycle()
    val existing = currentCoroutineContext()[CoroutineStepElement]
    val allureStack = existing?.stepStack?.takeIf(List<String>::isNotEmpty) ?: AllureContextBridge.snapshot(lifecycle)
    val activeAllureParent = allureStack.firstOrNull()
    val rootUuid = existing?.rootTestCaseUuid ?: allureStack.lastOrNull()
    val uuid = UUID.randomUUID().toString()
    val result =
        StepResult()
            .setName(SecretRedactor.redactText(name))
            .setParameters(
                parameters.entries.map { (k, v) ->
                    Parameter().setName(k).setValue(SecretRedactor.redactParameterValue(k, v))
                },
            )
    if (activeAllureParent != null) {
        startStepPreservingThreadStack(lifecycle, activeAllureParent, uuid, result)
    }
    val nextStack = if (activeAllureParent != null) listOf(uuid) + allureStack else emptyList()
    return runStepBody(lifecycle, uuid, rootUuid, nextStack, activeAllureParent != null, block)
}

fun attachText(
    name: String,
    content: String,
    type: String = "text/plain",
) {
    val redacted = SecretRedactor.redactBody(content)
    Allure.addAttachment(name, type, redacted)
}

internal fun attachPreRedactedText(
    name: String,
    content: String,
    type: String = "text/plain",
) {
    Allure.addAttachment(name, type, content)
}

private suspend fun <T> runStepBody(
    lifecycle: AllureLifecycle,
    uuid: String,
    rootUuid: String?,
    nextStack: List<String>,
    startedInAllure: Boolean,
    block: suspend StepScope.() -> T,
): T =
    try {
        val outcome =
            withContext(CoroutineStepElement(uuid, rootUuid, nextStack)) {
                StepScope(uuid).block()
            }
        if (startedInAllure) {
            lifecycle.updateStep(uuid) { it.setStatus(Status.PASSED) }
        }
        outcome
    } catch (ex: AssertionError) {
        if (startedInAllure) {
            recordFailure(lifecycle, uuid, Status.FAILED, ex)
        }
        throw ex
    } catch (
        @Suppress("TooGenericExceptionCaught")
        ex: Throwable,
    ) {
        if (startedInAllure) {
            recordFailure(lifecycle, uuid, Status.BROKEN, ex)
        }
        throw ex
    } finally {
        if (startedInAllure) {
            stopStepPreservingThreadStack(lifecycle, uuid)
        }
    }

private fun recordFailure(
    lifecycle: AllureLifecycle,
    uuid: String,
    status: Status,
    ex: Throwable,
) {
    val details = ResultsUtils.getStatusDetails(ex).orElse(null)
    lifecycle.updateStep(uuid) { step ->
        step.setStatus(status)
        if (details != null) {
            step.setStatusDetails(details)
        }
    }
}

private fun startStepPreservingThreadStack(
    lifecycle: AllureLifecycle,
    parentUuid: String,
    uuid: String,
    result: StepResult,
) {
    val saved = AllureContextBridge.snapshot(lifecycle)
    try {
        lifecycle.startStep(parentUuid, uuid, result)
    } finally {
        AllureContextBridge.replaceStack(lifecycle, saved)
    }
}

private fun stopStepPreservingThreadStack(
    lifecycle: AllureLifecycle,
    uuid: String,
) {
    val saved = AllureContextBridge.replaceStack(lifecycle, listOf(uuid))
    try {
        lifecycle.stopStep(uuid)
    } finally {
        AllureContextBridge.replaceStack(lifecycle, saved)
    }
}

private object AllureContextBridge {
    private val logger = LoggerFactory.getLogger(AllureContextBridge::class.java)
    private val threadContextField: Field? =
        runCatching {
            AllureLifecycle::class.java.getDeclaredField("threadContext").apply { isAccessible = true }
        }.onFailure { ex ->
            logger.warn("Unable to access AllureLifecycle.threadContext; coroutine step propagation disabled", ex)
        }.getOrNull()

    fun snapshot(lifecycle: AllureLifecycle): List<String> {
        val ctx = resolveContext(lifecycle) ?: return emptyList()
        val captured = drain(ctx)
        pushAllReversed(ctx, captured)
        return captured
    }

    fun replaceStack(
        lifecycle: AllureLifecycle,
        newStackTopFirst: List<String>,
    ): List<String> {
        val ctx = resolveContext(lifecycle) ?: return emptyList()
        val previous = drain(ctx)
        if (newStackTopFirst.isEmpty()) {
            ctx.clear()
        } else {
            pushAllReversed(ctx, newStackTopFirst)
        }
        return previous
    }

    private fun resolveContext(lifecycle: AllureLifecycle): AllureThreadContext? =
        threadContextField?.get(lifecycle) as? AllureThreadContext

    private fun drain(ctx: AllureThreadContext): List<String> {
        val items = mutableListOf<String>()
        while (true) {
            val popped = ctx.stop()
            if (popped.isEmpty) break
            items.add(popped.get())
        }
        return items
    }

    private fun pushAllReversed(
        ctx: AllureThreadContext,
        topFirst: List<String>,
    ) {
        for (idx in topFirst.lastIndex downTo 0) {
            ctx.start(topFirst[idx])
        }
    }
}
