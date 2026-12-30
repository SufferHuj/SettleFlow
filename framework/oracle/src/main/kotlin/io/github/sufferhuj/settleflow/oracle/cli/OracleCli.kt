package io.github.sufferhuj.settleflow.oracle.cli

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import io.github.sufferhuj.settleflow.oracle.OracleScenarioInput
import io.github.sufferhuj.settleflow.oracle.SettleFlowOracle
import java.nio.file.Files
import java.nio.file.Path

private val oracleMapper: ObjectMapper =
    ObjectMapper()
        .registerKotlinModule()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .enable(SerializationFeature.INDENT_OUTPUT)

fun evaluateScenarioJson(rawJson: String): String {
    val input = oracleMapper.readValue(rawJson, OracleScenarioInput::class.java)
    val result = SettleFlowOracle.evaluate(input)
    return oracleMapper.writeValueAsString(result)
}

fun main(args: Array<String>) {
    val rawJson =
        if (args.isNotEmpty() && args[0] != "-") {
            Files.readString(Path.of(args[0]), Charsets.UTF_8)
        } else {
            generateSequence(::readlnOrNull).joinToString("\n")
        }
    val output = evaluateScenarioJson(rawJson)
    System.out.println(output)
}
