package io.github.sufferhuj.settleflow.oracle

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException
import com.fasterxml.jackson.databind.json.JsonMapper
import io.github.sufferhuj.settleflow.oracle.cli.evaluateScenarioJson
import io.github.sufferhuj.settleflow.oracle.cli.executeCli
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path

/**
 * Contract tests for OracleCli JSON formatting (plain decimal numbers preserving currency scale,
 * no scientific notation, BOM stripping, strict unknown-field rejection) and ai-qa examples.
 */
class OracleCliTest {
    private val jsonParser =
        JsonMapper
            .builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
            .build()

    @Test
    fun `serializes plain JSON numbers, strips UTF-8 BOM, and rejects unknown fields`() {
        val bomJson =
            "\uFEFF" +
                """
                {
                  "policy": {
                    "currency": "USD",
                    "interchangeBps": 0,
                    "fixedFeeMinor": 0,
                    "rollingReserveBps": 0,
                    "payoutThreshold": "50.00",
                    "highValueThreshold": "10000000.00"
                  },
                  "acquirerEvents": [
                    {"paymentRef": "P-1", "eventType": "CAPTURE", "amount": 1000000.00}
                  ],
                  "ledgerPostings": [
                    {"paymentRef": "P-1", "postingType": "CAPTURE", "amount": 1000000.00}
                  ]
                }
                """.trimIndent()
        val output = evaluateScenarioJson(bomJson)
        val tree = jsonParser.readTree(output)
        assertSoftly {
            output shouldNotContain "E+"
            tree.path("totals").path("grossCaptured").isNumber shouldBe true
            tree.path("totals").path("grossCaptured").decimalValue() shouldBe BigDecimal("1000000.00")
            tree.path("totals").path("netPayout").decimalValue() shouldBe BigDecimal("1000000.00")
            tree.path("control").path("payoutDecision").asText() shouldBe "PAYOUT_SCHEDULED"
            tree.path("expectedBatchStatus").asText() shouldBe "READY_FOR_APPROVAL"
        }

        val unknownFieldJson = bomJson.replace(""""policy": {""", """"unknownKey": 1, "policy": {""")
        shouldThrow<UnrecognizedPropertyException> {
            evaluateScenarioJson(unknownFieldJson)
        }
        shouldThrow<JsonProcessingException> {
            evaluateScenarioJson("{not valid json")
        }
    }

    private val validCliJson =
        """
        {
          "policy": {
            "currency": "USD",
            "interchangeBps": 200,
            "fixedFeeMinor": 25,
            "rollingReserveBps": 0,
            "payoutThreshold": "50.00",
            "highValueThreshold": "1000.00"
          },
          "acquirerEvents": [
            {"paymentRef": "P-1", "eventType": "CAPTURE", "amount": 10.00}
          ],
          "ledgerPostings": [
            {"paymentRef": "P-1", "postingType": "CAPTURE", "amount": 10.00}
          ]
        }
        """.trimIndent()

    @Test
    fun `handles CLI file, stdin, and structured error exit codes`(
        @TempDir tempDir: Path,
    ) {
        val scenarioFile = tempDir.resolve("scenario.json")
        Files.writeString(scenarioFile, validCliJson, Charsets.UTF_8)

        val fileRes = executeCli(arrayOf(scenarioFile.toString()))
        val stdinRes = executeCli(arrayOf("-")) { validCliJson }
        val extraArgsRes = executeCli(arrayOf("a.json", "b.json"))
        val emptyStdinRes = executeCli(arrayOf("-")) { "   " }
        val missingPath = tempDir.resolve("does-not-exist.json")
        val missingRes = executeCli(arrayOf(missingPath.toString()))
        val badJsonRes = executeCli(arrayOf("-")) { "{" }
        val invalidDomainRes =
            executeCli(arrayOf("-")) {
                validCliJson.replace(
                    """"ledgerPostings": [""",
                    """"resolutions": {"P-1": {"action": "WRITE_OFF"}}, "ledgerPostings": [""",
                )
            }
        assertSoftly {
            fileRes.exitCode shouldBe 0
            val fileNetPayout =
                jsonParser
                    .readTree(fileRes.stdout)
                    .path("totals")
                    .path("netPayout")
                    .decimalValue()
            fileNetPayout shouldBe BigDecimal("9.55")
            stdinRes.exitCode shouldBe 0
            val stdinDecision =
                jsonParser
                    .readTree(stdinRes.stdout)
                    .path("control")
                    .path("payoutDecision")
                    .asText()
            stdinDecision shouldBe "CARRIED_FORWARD"
            extraArgsRes.exitCode shouldBe 2
            emptyStdinRes.exitCode shouldBe 2
            missingRes.exitCode shouldBe 1
            missingRes.stderr.orEmpty() shouldContain missingPath.toAbsolutePath().normalize().toString()
            badJsonRes.exitCode shouldBe 1
            invalidDomainRes.exitCode shouldBe 1
            invalidDomainRes.stderr.orEmpty() shouldContain "MATCHED"
        }
    }

    @Test
    fun `validates and evaluates all ai-qa example scenarios`() {
        val examplesDir = findRepoRoot().resolve("ai-qa/examples")
        val exampleFiles = Files.list(examplesDir).use { stream -> stream.sorted().toList() }
        assertSoftly {
            exampleFiles.map { it.fileName.toString() } shouldBe
                listOf(
                    "dispute-recalc.json",
                    "jpy-rounding.json",
                    "mixed-batch-usd.json",
                    "open-case-and-debit.json",
                )
        }
        val outputs =
            exampleFiles.associate { file ->
                val raw = Files.readString(file, Charsets.UTF_8)
                file.fileName.toString() to jsonParser.readTree(evaluateScenarioJson(raw))
            }
        assertSoftly {
            val usd = outputs.getValue("mixed-batch-usd.json")
            usd.path("totals").path("netPayout").decimalValue() shouldBe BigDecimal("684.70")
            usd.path("control").path("requiresDualControl").asBoolean() shouldBe true
            usd.path("control").path("canSelfApprove").asBoolean() shouldBe false
            usd.path("control").path("approvalAllowed").asBoolean() shouldBe false
            usd.path("expectedBatchStatus").asText() shouldBe "READY_FOR_APPROVAL"

            val jpy = outputs.getValue("jpy-rounding.json")
            jpy.path("totals").path("processingFees").decimalValue() shouldBe BigDecimal("376")
            jpy.path("totals").path("netPayout").decimalValue() shouldBe BigDecimal("10644")

            val eur = outputs.getValue("dispute-recalc.json")
            eur.path("totals").path("netPayout").decimalValue() shouldBe BigDecimal("721.10")
            eur.path("control").path("requiresDualControl").asBoolean() shouldBe true
            eur.path("control").path("approvalAllowed").asBoolean() shouldBe true
            eur.path("expectedBatchStatus").asText() shouldBe "READY_FOR_APPROVAL"

            val openDebit = outputs.getValue("open-case-and-debit.json")
            openDebit.path("totals").path("netPayout").decimalValue() shouldBe BigDecimal("-157.80")
            openDebit.path("control").path("payoutDecision").asText() shouldBe "DEBIT_REQUIRED"
            openDebit.path("hasUnresolvedItems").asBoolean() shouldBe true
            openDebit.path("expectedBatchStatus").asText() shouldBe "NEEDS_REVIEW"
        }
    }

    private fun findRepoRoot(): Path {
        var dir: Path? = Path.of("").toAbsolutePath().normalize()
        while (dir != null) {
            if (Files.isDirectory(dir.resolve("ai-qa/examples"))) {
                return dir
            }
            dir = dir.parent
        }
        error("Could not locate repository root containing ai-qa/examples")
    }
}
