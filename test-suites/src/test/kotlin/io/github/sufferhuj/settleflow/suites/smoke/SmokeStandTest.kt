package io.github.sufferhuj.settleflow.suites.smoke

import io.github.sufferhuj.settleflow.clients.HealthApiClient
import io.github.sufferhuj.settleflow.clients.OpenApiContractValidator
import io.github.sufferhuj.settleflow.clients.WireMockAdminClient
import io.github.sufferhuj.settleflow.core.JsonMapper
import io.github.sufferhuj.settleflow.core.step
import io.github.sufferhuj.settleflow.database.ReadOnlySqlGuard
import io.github.sufferhuj.settleflow.models.KafkaTopics
import io.github.sufferhuj.settleflow.suites.allure.Epics
import io.github.sufferhuj.settleflow.suites.allure.Features
import io.github.sufferhuj.settleflow.suites.allure.Layers
import io.github.sufferhuj.settleflow.suites.allure.Owners
import io.github.sufferhuj.settleflow.suites.allure.Stories
import io.github.sufferhuj.settleflow.suites.allure.SuiteTags
import io.github.sufferhuj.settleflow.suites.allure.descriptions.SmokeDescriptions
import io.github.sufferhuj.settleflow.suites.support.SuiteEnvironment
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.inspectors.forAll
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.longs.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.qameta.allure.Description
import io.qameta.allure.Epic
import io.qameta.allure.Feature
import io.qameta.allure.Owner
import io.qameta.allure.Severity
import io.qameta.allure.SeverityLevel
import io.qameta.allure.Story
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.sql.SQLException
import java.util.UUID

@Epic(Epics.PLATFORM_INFRA)
@Owner(Owners.SETTLEFLOW_QA)
@Tag(SuiteTags.SMOKE)
class SmokeStandTest {
    @Test
    @DisplayName("GET /healthz returns UP with database UP, Kafka configured, and valid OpenAPI schema")
    @Feature(Features.HEALTH_AND_READINESS)
    @Story(Stories.SMOKE_PROBES)
    @Severity(SeverityLevel.BLOCKER)
    @Description(SmokeDescriptions.HEALTH_CHECK)
    fun healthzReturnsUpAndMatchesOpenApi() =
        SuiteEnvironment.runE2eTest(layer = Layers.SMOKE) {
            val response = step("Call GET /healthz") { HealthApiClient.healthz() }
            val validator = step("Load cached OpenAPI validator") { SuiteEnvironment.openApiValidator() }

            step("Verify health payload and OpenAPI contract") {
                val health = response.body()
                assertSoftly {
                    withClue("GET /healthz HTTP status") { response.status.value shouldBe HTTP_OK }
                    withClue("health.status") { health.status shouldBe "UP" }
                    withClue("health.database") { health.database shouldBe "UP" }
                    withClue("health.kafkaConfigured") { health.kafkaConfigured shouldBe true }
                }
                validator.assertResponseValid("GET", "/healthz", response)
            }
        }

    @Test
    @DisplayName("GET /openapi.yaml serves a valid OpenAPI 3.0.3 document")
    @Feature(Features.HEALTH_AND_READINESS)
    @Story(Stories.SMOKE_PROBES)
    @Severity(SeverityLevel.BLOCKER)
    @Description(SmokeDescriptions.OPENAPI_SPEC)
    fun openApiYamlReturnsValid303Specification() =
        SuiteEnvironment.runE2eTest(layer = Layers.SMOKE) {
            val response = step("Call GET /openapi.yaml") { HealthApiClient.openApiYaml() }

            step("Parse OpenAPI 3.0.3 specification and validate response contract") {
                val parsed = OpenApiContractValidator(response.rawBody)
                assertSoftly {
                    withClue("GET /openapi.yaml HTTP status") { response.status.value shouldBe HTTP_OK }
                    withClue("GET /openapi.yaml must declare OpenAPI 3.0.3") {
                        response.rawBody shouldContain "openapi: 3.0.3"
                    }
                    withClue("GET /openapi.yaml Content-Type must be YAML") {
                        response.contentType.orEmpty() shouldContain "yaml"
                    }
                }
                parsed.assertResponseValid("GET", "/openapi.yaml", response)
            }
        }

    @Test
    @DisplayName("Kafka broker metadata and WireMock Admin health endpoint are ready")
    @Feature(Features.HEALTH_AND_READINESS)
    @Story(Stories.SMOKE_PROBES)
    @Severity(SeverityLevel.BLOCKER)
    @Description(SmokeDescriptions.INFRA_DEPENDENCIES)
    fun kafkaBrokerAndWireMockAdminAreReady() =
        SuiteEnvironment.runE2eTest(layer = Layers.SMOKE) {
            val topics =
                listOf(
                    KafkaTopics.ACQUIRER_CLEARING,
                    KafkaTopics.ACQUIRER_BATCH_CLOSED,
                    KafkaTopics.LEDGER_POSTINGS,
                )
            step("Verify Kafka broker metadata readiness for all 3 topics") {
                topics.forAll { topic ->
                    val ready = SuiteEnvironment.kafka.checkBrokerReady(topic)
                    withClue("Kafka broker must report partitions for topic '$topic'") {
                        ready shouldBe true
                    }
                }
            }

            step("Verify WireMock Admin /__admin/health reports healthy") {
                val rawHealth = WireMockAdminClient.health()
                val status =
                    JsonMapper.shared
                        .readTree(rawHealth)
                        .path("status")
                        .asText("")
                withClue("WireMock /__admin/health status mismatch; rawBody=$rawHealth") {
                    status.lowercase() shouldBe "healthy"
                }
            }
        }

    @Test
    @DisplayName("Read-only PostgreSQL pool permits SELECT queries")
    @Feature(Features.READ_ONLY_DB_GUARD)
    @Story(Stories.RO_GUARD_NEGATIVE)
    @Severity(SeverityLevel.CRITICAL)
    @Description(SmokeDescriptions.RO_DB_GUARD)
    fun readOnlyDatabaseSelectSucceeds() =
        SuiteEnvironment.runE2eTest(layer = Layers.SMOKE) {
            step("Execute positive SELECT queries via roDb and SettlementQueries") {
                val totalMerchants = SuiteEnvironment.roDb.queryCount("SELECT COUNT(*) FROM merchant")
                val unknownCount = SuiteEnvironment.queries.countMerchantsById(UUID.randomUUID())
                assertSoftly {
                    withClue("merchant row count must be non-negative") {
                        totalMerchants shouldBeGreaterThanOrEqual 0L
                    }
                    withClue("unknown merchant UUID count must be 0") {
                        unknownCount shouldBe 0
                    }
                }
            }
        }

    @Test
    @DisplayName("ReadOnlySqlGuard blocks mutating SQL, data-modifying CTEs, and locking clauses")
    @Feature(Features.READ_ONLY_DB_GUARD)
    @Story(Stories.RO_GUARD_NEGATIVE)
    @Severity(SeverityLevel.CRITICAL)
    @Description(SmokeDescriptions.RO_DB_GUARD)
    fun readOnlySqlGuardBlocksMutatingStatements() =
        SuiteEnvironment.runE2eTest(layer = Layers.SMOKE) {
            val forbiddenQueries =
                listOf(
                    "INSERT INTO merchant (id) VALUES ('${UUID.randomUUID()}')",
                    "DELETE FROM merchant",
                    "DROP TABLE merchant",
                    "WITH d AS (DELETE FROM merchant RETURNING *) SELECT * FROM d",
                    "SELECT * FROM merchant FOR UPDATE",
                )
            step("Verify ReadOnlySqlGuard rejects every mutating query") {
                forbiddenQueries.forAll { sql ->
                    withClue("ReadOnlySqlGuard must block: $sql") {
                        shouldThrow<IllegalArgumentException> {
                            ReadOnlySqlGuard.validate(sql)
                        }
                    }
                }
            }
        }

    @Test
    @DisplayName("PostgreSQL settleflow_ro role rejects CREATE TABLE and INSERT with SQLSTATE 25006 or 42501")
    @Feature(Features.READ_ONLY_DB_GUARD)
    @Story(Stories.RO_GUARD_NEGATIVE)
    @Severity(SeverityLevel.CRITICAL)
    @Description(SmokeDescriptions.RO_DB_GUARD)
    fun readOnlyPostgresRoleRejectsCreateTableAndInsert() =
        SuiteEnvironment.runE2eTest(layer = Layers.SMOKE) {
            val probeId = UUID.randomUUID()
            val mutatingStatements =
                listOf(
                    "CREATE TABLE qa_ro_guard_probe (id INT)",
                    "INSERT INTO merchant (id, code, name, currency, interchange_bps, fixed_fee_minor, " +
                        "rolling_reserve_bps, payout_threshold, high_value_threshold) " +
                        "VALUES ('$probeId', 'qa-ro-$probeId', 'Probe', 'USD', 100, 0, 0, 0, 0)",
                )
            step("Verify connected PostgreSQL role matches RO user without merchant INSERT privilege") {
                val roleInfo = SuiteEnvironment.queries.readRoleSecurityInfo()
                assertSoftly {
                    withClue("Connected PostgreSQL current_user must match configured RO user") {
                        roleInfo.currentUser shouldBe SuiteEnvironment.env.postgresRoUser
                    }
                    withClue("Connected PostgreSQL role '${roleInfo.currentUser}' must not have INSERT on merchant") {
                        roleInfo.canInsertMerchant shouldBe false
                    }
                }
            }
            step("Execute mutating DDL/DML bypassing lexical guard against live read-only pool") {
                mutatingStatements.forAll { sql ->
                    val ex =
                        withClue("Live PostgreSQL must reject: $sql") {
                            shouldThrow<SQLException> {
                                SuiteEnvironment.roDb.executeRawBypassingGuardForNegativeTest(sql)
                            }
                        }
                    withClue("Expected SQLSTATE 25006 or 42501 for '$sql', got '${ex.sqlState}': ${ex.message}") {
                        READ_ONLY_SQL_STATES shouldContain ex.sqlState
                    }
                }
            }
        }

    private companion object {
        private const val HTTP_OK = 200
        private val READ_ONLY_SQL_STATES = setOf("25006", "42501")
    }
}
