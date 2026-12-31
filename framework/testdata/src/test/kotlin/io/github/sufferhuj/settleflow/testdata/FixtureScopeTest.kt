package io.github.sufferhuj.settleflow.testdata

import io.github.sufferhuj.settleflow.clients.MerchantsApi
import io.github.sufferhuj.settleflow.clients.WireMockAdminApi
import io.github.sufferhuj.settleflow.core.KtorClientFactory
import io.github.sufferhuj.settleflow.core.captureAllureContext
import io.github.sufferhuj.settleflow.messaging.SettleFlowKafkaProducer
import io.github.sufferhuj.settleflow.models.Currency
import io.github.sufferhuj.settleflow.models.KafkaTopics
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.qameta.allure.Allure
import io.qameta.allure.AllureLifecycle
import io.qameta.allure.AllureResultsWriter
import io.qameta.allure.model.TestResult
import io.qameta.allure.model.TestResultContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.apache.kafka.clients.producer.MockProducer
import org.apache.kafka.common.serialization.StringSerializer
import org.junit.jupiter.api.Test
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class FixtureScopeTest {
    private class CapturingWriter : AllureResultsWriter {
        val results = ConcurrentHashMap<String, TestResult>()

        override fun write(testResult: TestResult) {
            results[testResult.uuid] = testResult
        }

        override fun write(testResultContainer: TestResultContainer) {
            // Unused in unit test
        }

        override fun write(
            source: String,
            attachment: InputStream,
        ) {
            attachment.close()
        }
    }

    @Test
    fun `runCleanups executes all actions in LIFO order suppresses secondary failures and clears in finally`() =
        runTest {
            val order = mutableListOf<String>()
            val scope = FixtureScope()
            scope.onCleanup {
                order.add("first")
                throw AssertionError("cleanup assertion failure")
            }
            scope.onCleanup {
                order.add("second")
                throw IOException("cleanup io failure")
            }
            scope.onCleanup { order.add("third") }

            val err = shouldThrow<IOException> { scope.runCleanups() }
            order.shouldContainExactly("third", "second", "first")
            err.suppressed.shouldHaveSize(1)
            (err.suppressed[0] is AssertionError) shouldBe true

            scope.runCleanups()
            order.shouldHaveSize(3)
        }

    @Test
    @Suppress("InjectDispatcher")
    fun `withFixture keeps body error and attaches cleanup error as suppressed and registers concurrently`() =
        runTest {
            val executed = CopyOnWriteArrayList<Int>()
            val bodyError =
                shouldThrow<IllegalStateException> {
                    withFixture(FixtureScope()) {
                        (1..20)
                            .map { idx ->
                                async(Dispatchers.Default) {
                                    onCleanup { executed.add(idx) }
                                }
                            }.awaitAll()
                        onCleanup { throw IOException("teardown error") }
                        error("body error")
                    }
                }
            executed.shouldHaveSize(20)
            bodyError.message shouldBe "body error"
            bodyError.suppressed.shouldHaveSize(1)
            (bodyError.suppressed[0] is IOException) shouldBe true
        }

    @Test
    @Suppress("InjectDispatcher")
    fun `createMerchant tolerates 404 cleanup fails on 500 records Allure parameters and cleans WireMock stubs`() =
        runTest {
            val merchantId = "11111111-1111-1111-1111-111111111111"
            val deletedIds = CopyOnWriteArrayList<String>()
            val deletedStubs = CopyOnWriteArrayList<String>()
            val deleteStatus = AtomicInteger(HttpStatusCode.NotFound.value)
            val mockEngine = fixtureMockEngine(merchantId, deleteStatus, deletedIds, deletedStubs)
            val mockKafka = MockProducer(true, null, StringSerializer(), StringSerializer())
            val testResult =
                withAllureTestCase("fixture-test") {
                    KtorClientFactory
                        .create(
                            KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = mockEngine),
                        ).use { httpClient ->
                            val scope =
                                FixtureScope(
                                    merchantsApi = MerchantsApi({ httpClient }, { 1024 * 1024L }),
                                    wireMockApi = WireMockAdminApi({ httpClient }, { 1024 * 1024L }),
                                    kafkaProducerProvider = { SettleFlowKafkaProducer(mockKafka) },
                                )
                            exerciseFixtureHappyPath(scope, merchantId)
                            deleteStatus.set(HttpStatusCode.InternalServerError.value)
                            shouldThrow<AssertionError> {
                                withFixture(scope) {
                                    createMerchant(SettlementDataFactory.merchantRequest(Currency.USD))
                                }
                            }
                        }
                }
            deletedIds.shouldContainExactly(merchantId, merchantId)
            deletedStubs.shouldContainExactly("stub-1", "stub-1")
            mockKafka.history().shouldHaveSize(4)
            val params = testResult.parameters.associate { it.name to it.value }
            params["merchantId"] shouldBe merchantId
            params["merchantCode"] shouldBe "mch-qa"
        }

    @Suppress("InjectDispatcher")
    private suspend fun exerciseFixtureHappyPath(
        scope: FixtureScope,
        merchantId: String,
    ) {
        withContext(captureAllureContext()) {
            withFixture(scope) {
                val merchant =
                    withContext(Dispatchers.Default) {
                        createMerchant(SettlementDataFactory.merchantRequest(Currency.USD))
                    }
                merchant.id shouldBe merchantId
                stubCaseTrackerError(503, batchKey = "bk-1") shouldBe "stub-1"
                stubCaseTrackerDelay(2_500, batchKey = "bk-2") shouldBe "stub-1"
                publishClearing(SettlementDataFactory.acquirerClearingMessage(merchant.id))
                publishBatchClosed(SettlementDataFactory.acquirerBatchClosedMessage(merchant.id))
                publishLedgerPosting(SettlementDataFactory.ledgerPostingMessage(merchant.id))
                publishRaw(KafkaTopics.ACQUIRER_CLEARING, "raw", "{bad")
            }
        }
    }

    private fun fixtureMockEngine(
        merchantId: String,
        deleteStatus: AtomicInteger,
        deletedIds: MutableList<String>,
        deletedStubs: MutableList<String>,
    ): MockEngine {
        val merchantJson =
            """
            {"id":"$merchantId","code":"mch-qa","name":"QA Corp","currency":"USD","interchangeBps":250,
            "fixedFeeMinor":30,"rollingReserveBps":500,"payoutThreshold":"100.00","highValueThreshold":"500.00",
            "createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z"}
            """.trimIndent()
        return MockEngine { req ->
            when {
                req.method == HttpMethod.Post && req.url.encodedPath == "/api/v1/merchants" ->
                    respond(
                        merchantJson,
                        HttpStatusCode.Created,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                req.method == HttpMethod.Delete && req.url.encodedPath.startsWith("/api/v1/merchants/") -> {
                    deletedIds.add(req.url.encodedPath.substringAfterLast('/'))
                    respond("", HttpStatusCode.fromValue(deleteStatus.get()))
                }
                req.method == HttpMethod.Post && req.url.encodedPath == "/__admin/mappings" ->
                    respond(
                        """{"id":"stub-1"}""",
                        HttpStatusCode.Created,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                req.method == HttpMethod.Delete && req.url.encodedPath.startsWith("/__admin/mappings/") -> {
                    deletedStubs.add(req.url.encodedPath.substringAfterLast('/'))
                    respond("", HttpStatusCode.OK)
                }
                else -> respond("", HttpStatusCode.NotFound)
            }
        }
    }

    private suspend fun withAllureTestCase(
        name: String,
        block: suspend () -> Unit,
    ): TestResult {
        val previousLifecycle = Allure.getLifecycle()
        val writer = CapturingWriter()
        val lifecycle = AllureLifecycle(writer)
        val testUuid = UUID.randomUUID().toString()
        Allure.setLifecycle(lifecycle)
        return try {
            lifecycle.scheduleTestCase(TestResult().setUuid(testUuid).setName(name))
            lifecycle.startTestCase(testUuid)
            block()
            lifecycle.stopTestCase(testUuid)
            lifecycle.writeTestCase(testUuid)
            checkNotNull(writer.results[testUuid]) { "Allure test result was not written for $testUuid" }
        } finally {
            Allure.setLifecycle(previousLifecycle)
        }
    }

    @Test
    fun `cleanup registered during teardown is never silently discarded`() =
        runTest {
            val scope = FixtureScope()
            val executed = mutableListOf<String>()
            scope.onCleanup { executed.add("first") }
            scope.onCleanup {
                executed.add("second")
                scope.onCleanup { executed.add("nested") }
            }
            scope.runCleanups()
            scope.runCleanups()
            executed.shouldContainExactly("second", "nested", "first")
        }
}
