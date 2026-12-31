package io.github.sufferhuj.settleflow.suites.support

import io.github.sufferhuj.settleflow.clients.ExportsApiClient
import io.github.sufferhuj.settleflow.clients.HealthApiClient
import io.github.sufferhuj.settleflow.clients.OpenApiContractValidator
import io.github.sufferhuj.settleflow.core.EnvConfig
import io.github.sufferhuj.settleflow.core.captureAllureContext
import io.github.sufferhuj.settleflow.database.BatchDbSnapshot
import io.github.sufferhuj.settleflow.database.ReadOnlyDatabase
import io.github.sufferhuj.settleflow.database.SettlementQueries
import io.github.sufferhuj.settleflow.messaging.SettleFlowKafkaProducer
import io.github.sufferhuj.settleflow.messaging.awaitUntil
import io.github.sufferhuj.settleflow.models.BatchStatus
import io.github.sufferhuj.settleflow.models.ExportJobDto
import io.github.sufferhuj.settleflow.models.ExportStatus
import io.github.sufferhuj.settleflow.testdata.FixtureScope
import io.github.sufferhuj.settleflow.testdata.withFixture
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import java.math.BigDecimal
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

object SuiteEnvironment {
    val defaultAwaitTimeout: Duration = 20.seconds
    val defaultPollInterval: Duration = 250.milliseconds

    val env: EnvConfig = EnvConfig.shared
    val roDb: ReadOnlyDatabase by lazy { ReadOnlyDatabase(env) }
    val queries: SettlementQueries by lazy { SettlementQueries(roDb) }
    val kafka: SettleFlowKafkaProducer
        get() = SettleFlowKafkaProducer.shared

    suspend fun openApiValidator(): OpenApiContractValidator =
        OpenApiContractValidator.fromService { HealthApiClient.openApiYaml().rawBody }

    fun runE2eTest(
        layer: String,
        block: suspend FixtureScope.() -> Unit,
    ) {
        AllureTestLabels.layer(layer)
        runBlocking(captureAllureContext()) {
            withFixture(block = block)
        }
    }

    suspend fun awaitBatch(
        batchKey: String,
        timeout: Duration = defaultAwaitTimeout,
        interval: Duration = defaultPollInterval,
    ): BatchDbSnapshot =
        awaitBatchSnapshot(
            description = "batch '$batchKey' to appear in settlement_batch",
            batchKey = batchKey,
            timeout = timeout,
            interval = interval,
            predicate = { true },
        )

    suspend fun awaitBatchStatus(
        batchKey: String,
        expectedStatus: BatchStatus,
        timeout: Duration = defaultAwaitTimeout,
        interval: Duration = defaultPollInterval,
    ): BatchDbSnapshot =
        awaitBatchSnapshot(
            description = "batch '$batchKey' to reach status $expectedStatus",
            batchKey = batchKey,
            timeout = timeout,
            interval = interval,
            predicate = { it.status == expectedStatus.name },
        )

    suspend fun awaitBatchSnapshot(
        description: String,
        batchKey: String,
        timeout: Duration = defaultAwaitTimeout,
        interval: Duration = defaultPollInterval,
        predicate: (BatchDbSnapshot) -> Boolean,
    ): BatchDbSnapshot {
        val snapshot =
            awaitUntil(
                description = description,
                timeout = timeout,
                interval = interval,
                producer = { queries.findBatchSnapshot(batchKey) },
                predicate = { it != null && predicate(it) },
            )
        return withClue("Expected non-null batch snapshot for batchKey='$batchKey'") {
            snapshot.shouldNotBeNull()
        }
    }

    suspend fun awaitAcquirerEventCount(
        batchKey: String,
        expectedCount: Int,
        timeout: Duration = defaultAwaitTimeout,
        interval: Duration = defaultPollInterval,
    ): Int =
        awaitUntil(
            description = "acquirer_event count for batch '$batchKey' to equal $expectedCount",
            timeout = timeout,
            interval = interval,
            producer = { queries.countAcquirerEvents(batchKey) },
            predicate = { it == expectedCount },
        )

    suspend fun awaitLedgerAmount(
        paymentRef: String,
        expectedAmount: BigDecimal,
        timeout: Duration = defaultAwaitTimeout,
        interval: Duration = defaultPollInterval,
    ): BigDecimal {
        val amount =
            awaitUntil(
                description = "ledger_posting '$paymentRef' amount to equal ${expectedAmount.toPlainString()}",
                timeout = timeout,
                interval = interval,
                producer = { queries.findLedgerAmount(paymentRef) },
                predicate = { it != null && it.compareTo(expectedAmount) == 0 },
            )
        return withClue("Expected non-null ledger amount for paymentRef='$paymentRef'") {
            amount.shouldNotBeNull()
        }
    }

    suspend fun awaitExportReady(
        exportId: String,
        timeout: Duration = defaultAwaitTimeout,
        interval: Duration = defaultPollInterval,
    ): ExportJobDto {
        val job =
            awaitUntil(
                description = "export job '$exportId' to complete (READY or FAILED)",
                timeout = timeout,
                interval = interval,
                producer = { ExportsApiClient.getExportJob(exportId).body() },
                predicate = { it.status == ExportStatus.READY || it.status == ExportStatus.FAILED },
            )
        withClue("Export job '$exportId' ended in status ${job.status} (error=${job.errorMessage})") {
            job.status shouldBe ExportStatus.READY
        }
        return job
    }
}
