package io.github.sufferhuj.settleflow.clients

import io.github.sufferhuj.settleflow.core.KtorClientFactory
import io.github.sufferhuj.settleflow.models.ActorRole
import io.github.sufferhuj.settleflow.models.CreateCaseDto
import io.github.sufferhuj.settleflow.models.CreateMerchantDto
import io.github.sufferhuj.settleflow.models.Currency
import io.github.sufferhuj.settleflow.models.ResolutionAction
import io.github.sufferhuj.settleflow.models.ResolveItemDto
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class SettleFlowApiClientsTest {
    private val sampleMerchantJson =
        """
        {
          "id":"11111111-1111-1111-1111-111111111111",
          "code":"mch-1",
          "name":"Acme",
          "currency":"USD",
          "interchangeBps":250,
          "fixedFeeMinor":30,
          "rollingReserveBps":500,
          "payoutThreshold":"100.00",
          "highValueThreshold":"500.00",
          "createdAt":"2026-01-01T00:00:00Z",
          "updatedAt":"2026-01-01T00:00:00Z"
        }
        """.trimIndent()

    private val sampleBatchJson =
        """
        {
          "id":"22222222-2222-2222-2222-222222222222",
          "batchKey":"bk-1",
          "merchantId":"11111111-1111-1111-1111-111111111111",
          "settlementDate":"2026-01-01",
          "currency":"USD",
          "status":"APPROVED",
          "expectedEventCount":1,
          "receivedEventCount":1,
          "grossCaptured":"100.00",
          "totalRefunds":"0.00",
          "totalChargebacks":"0.00",
          "processingFees":"2.80",
          "rollingReserve":"5.00",
          "netPayout":"92.20",
          "payoutDecision":"PAYOUT_SCHEDULED",
          "lastAdjustedBy":null,
          "approvedBy":"approver-1",
          "approvedAt":"2026-01-01T01:00:00Z",
          "settledAt":null,
          "createdAt":"2026-01-01T00:00:00Z",
          "updatedAt":"2026-01-01T01:00:00Z"
        }
        """.trimIndent()

    private fun HttpRequestData.effectiveContentType(): String? =
        body.contentType?.toString() ?: headers[HttpHeaders.ContentType]

    @Test
    fun `exposes case-insensitive headers sets Content-Type only with body and encodes path segments`() =
        runTest {
            val captured = mutableListOf<Triple<HttpMethod, String, Map<String, String?>>>()
            val engine = merchantMockEngine(captured)
            KtorClientFactory
                .create(KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = engine))
                .use { client ->
                    val merchants = MerchantsApi({ client }, { 1024 * 1024L })
                    val health = HealthApi({ client }, { 1024 * 1024L })
                    val created =
                        merchants.create(
                            CreateMerchantDto("mch-1", "Acme", Currency.USD, 250, 30L, 500, "100.00", "500.00"),
                        )
                    created.headers["content-type"] shouldBe "application/json"
                    created.headers["CONTENT-TYPE"] shouldBe "application/json"
                    created.headers["content-disposition"] shouldBe "inline"
                    merchants.getById("a/b c?x=1")
                    merchants.delete("../admin")
                    health.openApiYaml()
                }
            captured[0].third[HttpHeaders.ContentType] shouldContain "application/json"
            captured[1].second shouldBe "/api/v1/merchants/a%2Fb%20c%3Fx=1"
            captured[1].third[HttpHeaders.ContentType].shouldBeNull()
            captured[2].second shouldBe "/api/v1/merchants/..%2Fadmin"
            captured[2].third[HttpHeaders.ContentType].shouldBeNull()
            captured[3].third[HttpHeaders.Accept] shouldBe "application/yaml"
        }

    @Test
    fun `ExportsApi returns uncorrupted binary ByteArray and sets Accept headers`() =
        runTest {
            val xlsxBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x7F, -1, -2)
            val seenAccept = mutableMapOf<String, String?>()
            val engine = exportsMockEngine(xlsxBytes, seenAccept)
            KtorClientFactory
                .create(KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = engine))
                .use { client ->
                    val exports = ExportsApi({ client }, { 1024 * 1024L })
                    exports.triggerXlsxExport("b1").status shouldBe HttpStatusCode.Accepted
                    val dl = exports.downloadExport("e1")
                    dl.rawBody shouldBe ""
                    dl.rawBytes shouldBe xlsxBytes
                    dl.body() shouldBe xlsxBytes
                    dl.headers["content-disposition"] shouldBe "attachment; filename=\"r.xlsx\""
                    exports.downloadSummaryCsv("b1").body() shouldBe "a,b\n1,2"
                }
            seenAccept["/api/v1/exports/e1/download"] shouldBe
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            seenAccept["/api/v1/batches/b1/summary.csv"] shouldBe "text/csv"
        }

    @Test
    fun `WorkflowApi supports nullable raw headers and omits Content-Type on bodyless POST`() =
        runTest {
            val seen = mutableListOf<Triple<String, Map<String, String?>, String?>>()
            val engine = workflowMockEngine(seen)
            KtorClientFactory
                .create(KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = engine))
                .use { client ->
                    val wf = WorkflowApi({ client }, { 1024 * 1024L })
                    wf.approveBatchWithHeaders("b1", actorId = null, role = "UNKNOWN_ROLE", idempotencyKey = null)
                    wf.approveBatch("b1", "approver", ActorRole.FINANCE_APPROVER, "idem-1")
                    wf.settleBatchWithHeaders("b1", actorId = "approver", role = null)
                    wf.openCaseWithHeaders("b1", "i1", actorId = null, request = CreateCaseDto("AMT"))
                    wf.resolveItemWithHeaders(
                        "b1",
                        "i1",
                        actorId = "analyst",
                        role = "BAD",
                        request = ResolveItemDto(ResolutionAction.WRITE_OFF),
                    )
                }
            assertWorkflowHeaders(seen)
        }

    @Test
    fun `BatchesApi routes and streaming maxResponseBytes cap work via executePrepared`() =
        runTest {
            val engine =
                MockEngine { req ->
                    when {
                        req.url.encodedPath == "/api/v1/batches" ->
                            respond(
                                """
                                {"items":[$sampleBatchJson],"page":1,"pageSize":20,
                                "totalElements":1,"totalPages":1}
                                """.trimIndent(),
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        req.url.encodedPath.endsWith("/oversized") ->
                            respond(ByteReadChannel("z".repeat(128).toByteArray()), HttpStatusCode.OK)
                        else ->
                            respond(
                                sampleBatchJson,
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                    }
                }
            KtorClientFactory
                .create(KtorClientFactory.ClientOptions("http://localhost:8080", 1_000, 2_000, engine = engine))
                .use { client ->
                    val batches = BatchesApi({ client }, { 64L })
                    shouldThrow<AssertionError> { batches.getById("oversized") }
                    val okBatches = BatchesApi({ client }, { 1024 * 1024L })
                    okBatches.list(page = 1, pageSize = 20).body().totalElements shouldBe 1
                    okBatches.getById("b1").body().batchKey shouldBe "bk-1"
                }
        }

    private fun merchantMockEngine(
        captured: MutableList<Triple<HttpMethod, String, Map<String, String?>>>,
    ): MockEngine =
        MockEngine { req ->
            captured.add(
                Triple(
                    req.method,
                    req.url.encodedPathAndQuery,
                    mapOf(
                        HttpHeaders.ContentType to req.effectiveContentType(),
                        HttpHeaders.Accept to req.headers[HttpHeaders.Accept],
                    ),
                ),
            )
            when {
                req.method == HttpMethod.Delete -> respond("", HttpStatusCode.NoContent)
                req.url.encodedPath.endsWith("/merchants") && req.method == HttpMethod.Post ->
                    respond(
                        sampleMerchantJson,
                        HttpStatusCode.Created,
                        headersOf(
                            HttpHeaders.ContentType to listOf("application/json"),
                            HttpHeaders.ContentDisposition to listOf("inline"),
                        ),
                    )
                req.url.encodedPath.endsWith("openapi.yaml") ->
                    respond("openapi: 3.0.3", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/yaml"))
                else ->
                    respond(
                        sampleMerchantJson,
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
            }
        }

    private fun exportsMockEngine(
        xlsxBytes: ByteArray,
        seenAccept: MutableMap<String, String?>,
    ): MockEngine =
        MockEngine { req ->
            seenAccept[req.url.encodedPath] = req.headers[HttpHeaders.Accept]
            when {
                req.url.encodedPath.endsWith("/download") ->
                    respond(
                        content = xlsxBytes,
                        status = HttpStatusCode.OK,
                        headers =
                            headersOf(
                                HttpHeaders.ContentType to
                                    listOf("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
                                HttpHeaders.ContentDisposition to listOf("attachment; filename=\"r.xlsx\""),
                            ),
                    )
                req.url.encodedPath.endsWith("/summary.csv") ->
                    respond("a,b\n1,2", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/csv"))
                else ->
                    respond(
                        """
                        {"id":"33333333-3333-3333-3333-333333333333",
                        "batchId":"22222222-2222-2222-2222-222222222222",
                        "status":"PENDING","fileName":"r.xlsx",
                        "contentType":"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        "errorMessage":null,"createdAt":"2026-01-01T00:00:00Z","completedAt":null}
                        """.trimIndent(),
                        HttpStatusCode.Accepted,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
            }
        }

    private fun workflowMockEngine(seen: MutableList<Triple<String, Map<String, String?>, String?>>): MockEngine =
        MockEngine { req ->
            seen.add(
                Triple(
                    req.url.encodedPath,
                    mapOf(
                        "X-Actor-Id" to req.headers["X-Actor-Id"],
                        "X-Actor-Role" to req.headers["X-Actor-Role"],
                        "Idempotency-Key" to req.headers["Idempotency-Key"],
                    ),
                    req.effectiveContentType(),
                ),
            )
            if (req.url.encodedPath.endsWith("/cases")) {
                respond(
                    """
                    {"id":"44444444-4444-4444-4444-444444444444","batchId":"b","itemId":"i",
                    "reasonCode":"AMT","status":"OPEN","externalCaseId":"SF-1","externalCaseUrl":"u",
                    "notes":"","openedBy":"u1","closedBy":null,"createdAt":"2026-01-01T00:00:00Z",
                    "closedAt":null}
                    """.trimIndent(),
                    HttpStatusCode.Created,
                    headersOf(HttpHeaders.ContentType, "application/json"),
                )
            } else {
                respond(sampleBatchJson, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }

    private fun assertWorkflowHeaders(seen: List<Triple<String, Map<String, String?>, String?>>) {
        seen[0].second["X-Actor-Id"].shouldBeNull()
        seen[0].second["X-Actor-Role"] shouldBe "UNKNOWN_ROLE"
        seen[0].second["Idempotency-Key"].shouldBeNull()
        seen[0].third.shouldBeNull()
        seen[1].second["X-Actor-Role"] shouldBe "FINANCE_APPROVER"
        seen[1].second["Idempotency-Key"] shouldBe "idem-1"
        seen[1].third.shouldBeNull()
        seen[2].second["X-Actor-Role"].shouldBeNull()
        seen[2].third.shouldBeNull()
        seen[3].second["X-Actor-Id"].shouldBeNull()
        seen[3].third shouldContain "application/json"
        seen[4].second["X-Actor-Role"] shouldBe "BAD"
        seen[4].third shouldContain "application/json"
    }
}
