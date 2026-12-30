package io.github.sufferhuj.settleflow.core

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.qameta.allure.Allure
import io.qameta.allure.AllureLifecycle
import io.qameta.allure.AllureResultsWriter
import io.qameta.allure.model.Status
import io.qameta.allure.model.TestResult
import io.qameta.allure.model.TestResultContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class CoroutineStepTest {
    private class InMemoryResultsWriter : AllureResultsWriter {
        val testResults = ConcurrentHashMap<String, TestResult>()
        val attachments = ConcurrentHashMap<String, String>()

        override fun write(testResult: TestResult) {
            testResults[testResult.uuid] = testResult
        }

        override fun write(testResultContainer: TestResultContainer) {
            // Not needed for step assertions
        }

        override fun write(
            source: String,
            attachment: InputStream,
        ) {
            attachments[source] = attachment.readBytes().toString(Charsets.UTF_8)
        }
    }

    private suspend fun withRecordedTest(
        block: suspend (InMemoryResultsWriter, String) -> Unit,
    ): Pair<TestResult, Map<String, String>> {
        val previous = Allure.getLifecycle()
        val writer = InMemoryResultsWriter()
        val lifecycle = AllureLifecycle(writer)
        val testUuid = UUID.randomUUID().toString()
        Allure.setLifecycle(lifecycle)
        return try {
            lifecycle.scheduleTestCase(TestResult().setUuid(testUuid).setName("coroutine-step-test"))
            lifecycle.startTestCase(testUuid)
            block(writer, testUuid)
            lifecycle.stopTestCase(testUuid)
            lifecycle.writeTestCase(testUuid)
            val result = writer.testResults[testUuid].shouldNotBeNull()
            result to writer.attachments.toMap()
        } finally {
            Allure.setLifecycle(previous)
        }
    }

    @Test
    @Suppress("InjectDispatcher")
    fun `keeps step tree and attachments intact across dispatcher switches and sequential steps`() =
        runTest {
            var outerUuid: String? = null
            val (result, attachments) =
                withRecordedTest { _, _ ->
                    step("First top-level", mapOf("token" to "secret-param-123")) {
                        outerUuid = currentCoroutineContext()[CoroutineStepElement]?.stepUuid
                        withContext(Dispatchers.Default) {
                            currentCoroutineContext()[CoroutineStepElement]?.stepUuid shouldBe outerUuid
                            attachText("worker-note", "password=worker-secret")
                            step("Nested on default") {
                                parameter("phase", "inner")
                                attachText("nested-note", "ok-payload")
                            }
                        }
                    }
                    step("Second top-level") {
                        attachText("second-note", "after-suspension")
                    }
                }

            outerUuid.shouldNotBeNull()
            result.steps.shouldHaveSize(2)
            val first = result.steps[0]
            val second = result.steps[1]
            first.name shouldBe "First top-level"
            first.status shouldBe Status.PASSED
            first.parameters[0].value shouldBe "[REDACTED]"
            first.attachments.shouldHaveSize(1)
            attachments[first.attachments[0].source].shouldNotContain("worker-secret")
            attachments[first.attachments[0].source].shouldContain("[REDACTED]")
            first.steps.shouldHaveSize(1)
            first.steps[0].name shouldBe "Nested on default"
            first.steps[0].attachments.shouldHaveSize(1)
            attachments[first.steps[0].attachments[0].source] shouldBe "ok-payload"

            second.name shouldBe "Second top-level"
            second.status shouldBe Status.PASSED
            second.attachments.shouldHaveSize(1)
            attachments[second.attachments[0].source] shouldBe "after-suspension"
        }

    @Test
    @Suppress("InjectDispatcher")
    fun `isolates parallel async child steps and parameters`() =
        runTest {
            val (result, attachments) =
                withRecordedTest { _, _ ->
                    val allureCtx = captureAllureContext()
                    withContext(allureCtx) {
                        val jobs =
                            (1..4).map { idx ->
                                async(Dispatchers.Default) {
                                    step("Worker $idx") {
                                        parameter("index", idx.toString())
                                        delay(10L)
                                        attachText("payload-$idx", "worker-data-$idx")
                                    }
                                }
                            }
                        jobs.awaitAll()
                    }
                }

            result.steps.shouldHaveSize(4)
            result.steps.forEach { step ->
                step.status shouldBe Status.PASSED
                step.parameters.shouldHaveSize(1)
                step.attachments.shouldHaveSize(1)
                val idx = step.parameters[0].value
                step.name shouldBe "Worker $idx"
                attachments[step.attachments[0].source] shouldBe "worker-data-$idx"
            }
        }

    @Test
    fun `records FAILED and BROKEN statuses with statusDetails`() =
        runTest {
            val (result, _) =
                withRecordedTest { _, _ ->
                    shouldThrow<AssertionError> {
                        step("Assertion step") {
                            throw AssertionError("expected red failure")
                        }
                    }
                    shouldThrow<IllegalStateException> {
                        step("Broken step") {
                            throw IllegalStateException("unexpected boom")
                        }
                    }
                }

            result.steps.shouldHaveSize(2)
            result.steps[0].status shouldBe Status.FAILED
            result.steps[0]
                .statusDetails
                ?.message shouldContain "expected red failure"
            result.steps[0]
                .statusDetails
                ?.trace
                .shouldNotBeNull()
            result.steps[1].status shouldBe Status.BROKEN
            result.steps[1]
                .statusDetails
                ?.message shouldContain "unexpected boom"
            result.steps[1]
                .statusDetails
                ?.trace
                .shouldNotBeNull()
        }

    @Test
    fun `works gracefully outside an active Allure test case`() =
        runTest {
            var innerUuid: String? = null
            var outerUuid: String? = null
            step("Standalone outer") {
                outerUuid = currentCoroutineContext()[CoroutineStepElement]?.stepUuid
                step("Standalone inner") {
                    innerUuid = currentCoroutineContext()[CoroutineStepElement]?.stepUuid
                }
            }
            outerUuid.shouldNotBeNull()
            innerUuid.shouldNotBeNull()
            (outerUuid != innerUuid) shouldBe true
        }
}
