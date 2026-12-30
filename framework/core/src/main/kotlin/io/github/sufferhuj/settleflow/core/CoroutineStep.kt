package io.github.sufferhuj.settleflow.core

import io.qameta.allure.Allure
import io.qameta.allure.model.Parameter
import io.qameta.allure.model.Status
import io.qameta.allure.model.StepResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Holds the active Allure step UUID inside the coroutine context so nested steps
 * and parameters stay attached even across dispatcher switches.
 */
class CoroutineStepElement(
    val stepUuid: String,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CoroutineStepElement>
}

class StepScope(
    private val stepUuid: String,
) {
    fun parameter(
        name: String,
        value: String,
    ) {
        Allure.getLifecycle().updateStep(stepUuid) { step ->
            step.parameters.add(Parameter().setName(name).setValue(SecretRedactor.redactText(value)))
        }
    }
}

suspend fun <T> step(
    name: String,
    parameters: Map<String, String> = emptyMap(),
    block: suspend StepScope.() -> T,
): T {
    val lifecycle = Allure.getLifecycle()
    val parentUuid = currentCoroutineContext()[CoroutineStepElement]?.stepUuid
    val uuid = UUID.randomUUID().toString()
    val result =
        StepResult()
            .setName(SecretRedactor.redactText(name))
            .setParameters(
                parameters.entries.map { (k, v) ->
                    Parameter().setName(k).setValue(SecretRedactor.redactText(v))
                },
            )
    if (parentUuid != null) {
        lifecycle.startStep(parentUuid, uuid, result)
    } else {
        lifecycle.startStep(uuid, result)
    }
    return try {
        val outcome =
            withContext(CoroutineStepElement(uuid)) {
                StepScope(uuid).block()
            }
        lifecycle.updateStep(uuid) { it.setStatus(Status.PASSED) }
        outcome
    } catch (ex: AssertionError) {
        lifecycle.updateStep(uuid) { it.setStatus(Status.FAILED) }
        throw ex
    } catch (
        @Suppress("TooGenericExceptionCaught")
        ex: Throwable,
    ) {
        lifecycle.updateStep(uuid) { it.setStatus(Status.BROKEN) }
        throw ex
    } finally {
        lifecycle.stopStep(uuid)
    }
}

fun attachText(
    name: String,
    content: String,
    type: String = "text/plain",
) {
    val redacted = SecretRedactor.redactBody(content)
    Allure.addAttachment(name, type, redacted)
}
