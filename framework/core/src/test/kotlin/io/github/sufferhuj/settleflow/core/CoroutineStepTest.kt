package io.github.sufferhuj.settleflow.core

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

class CoroutineStepTest {
    @Test
    @Suppress("InjectDispatcher")
    fun `preserves coroutine step context across nested steps and dispatcher switches`() =
        runTest {
            var outerUuid: String? = null
            val result =
                step("Outer verification", mapOf("scenario" to "context-propagation")) {
                    parameter("phase", "start")
                    outerUuid = currentCoroutineContext()[CoroutineStepElement]?.stepUuid
                    withContext(Dispatchers.Default) {
                        val inherited = currentCoroutineContext()[CoroutineStepElement]?.stepUuid
                        inherited shouldBe outerUuid
                        step("Inner nested check") {
                            val innerUuid = currentCoroutineContext()[CoroutineStepElement]?.stepUuid
                            innerUuid.shouldNotBeNull()
                            (innerUuid != outerUuid) shouldBe true
                            "ok"
                        }
                    }
                }
            result shouldBe "ok"
            outerUuid.shouldNotBeNull()
        }

    @Test
    fun `propagates AssertionError intact from failing step`() =
        runTest {
            val ex =
                shouldThrow<AssertionError> {
                    step("Failing check") {
                        throw AssertionError("expected red failure")
                    }
                }
            ex.message shouldBe "expected red failure"
        }
}
