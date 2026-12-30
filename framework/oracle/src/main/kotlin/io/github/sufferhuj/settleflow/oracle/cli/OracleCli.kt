package io.github.sufferhuj.settleflow.oracle.cli

import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import io.github.sufferhuj.settleflow.oracle.OracleScenarioInput
import io.github.sufferhuj.settleflow.oracle.SettleFlowOracle
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.system.exitProcess

private const val UTF8_BOM = "\uFEFF"
private const val EXIT_OK = 0
private const val EXIT_ERROR = 1
private const val EXIT_INVALID_ARGS = 2

private val oracleMapper: ObjectMapper =
    ObjectMapper()
        .registerKotlinModule()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .enable(JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN)
        .enable(SerializationFeature.INDENT_OUTPUT)

internal data class CliResult(
    val exitCode: Int,
    val stdout: String? = null,
    val stderr: String? = null,
)

private sealed interface InputReadResult {
    data class Content(
        val text: String,
    ) : InputReadResult

    data class Failure(
        val exitCode: Int,
        val message: String,
    ) : InputReadResult
}

fun evaluateScenarioJson(rawJson: String): String {
    val sanitized = rawJson.removePrefix(UTF8_BOM)
    require(sanitized.isNotBlank()) { "Scenario JSON input must not be blank" }
    val input = oracleMapper.readValue(sanitized, OracleScenarioInput::class.java)
    val result = SettleFlowOracle.evaluate(input)
    return oracleMapper.writeValueAsString(result)
}

internal fun executeCli(
    args: Array<String>,
    stdinReader: () -> String = ::readStdinUtf8,
): CliResult =
    when (val readResult = readScenarioInput(args, stdinReader)) {
        is InputReadResult.Failure -> CliResult(exitCode = readResult.exitCode, stderr = readResult.message)
        is InputReadResult.Content -> evaluateSafely(readResult.text)
    }

private fun evaluateSafely(rawJson: String): CliResult =
    try {
        CliResult(exitCode = EXIT_OK, stdout = evaluateScenarioJson(rawJson))
    } catch (ex: JsonProcessingException) {
        CliResult(exitCode = EXIT_ERROR, stderr = "Error: invalid scenario JSON: ${ex.originalMessage}")
    } catch (ex: IllegalArgumentException) {
        CliResult(exitCode = EXIT_ERROR, stderr = "Error: invalid scenario input: ${ex.message}")
    }

private fun readScenarioInput(
    args: Array<String>,
    stdinReader: () -> String,
): InputReadResult =
    when {
        args.size > 1 ->
            InputReadResult.Failure(
                EXIT_INVALID_ARGS,
                "Error: expected at most 1 argument (file path or '-'), got ${args.size}. " +
                    "Quote paths containing spaces.",
            )
        args.isEmpty() || args[0] == "-" -> {
            val text = stdinReader()
            if (text.isBlank()) {
                InputReadResult.Failure(EXIT_INVALID_ARGS, "Error: stdin scenario JSON is empty.")
            } else {
                InputReadResult.Content(text)
            }
        }
        else -> readScenarioFile(args[0])
    }

private fun readScenarioFile(rawPath: String): InputReadResult =
    try {
        val path = Path.of(rawPath).toAbsolutePath().normalize()
        if (Files.notExists(path)) {
            InputReadResult.Failure(EXIT_ERROR, "Error: scenario file not found: $path")
        } else {
            try {
                InputReadResult.Content(Files.readString(path, Charsets.UTF_8))
            } catch (ex: IOException) {
                InputReadResult.Failure(EXIT_ERROR, "Error: failed to read scenario file $path: ${ex.message}")
            }
        }
    } catch (ex: InvalidPathException) {
        InputReadResult.Failure(EXIT_INVALID_ARGS, "Error: invalid scenario path '$rawPath': ${ex.reason}")
    }

private fun readStdinUtf8(): String = System.`in`.readBytes().toString(Charsets.UTF_8)

fun main(args: Array<String>) {
    val result = executeCli(args)
    result.stdout?.let(System.out::println)
    result.stderr?.let(System.err::println)
    if (result.exitCode != EXIT_OK) {
        exitProcess(result.exitCode)
    }
}
