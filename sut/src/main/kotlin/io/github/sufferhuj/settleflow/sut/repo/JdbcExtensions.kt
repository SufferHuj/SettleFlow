package io.github.sufferhuj.settleflow.sut.repo

import java.math.BigDecimal
import java.sql.PreparedStatement
import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** Explicit SQL wrapper for PostgreSQL JSONB string parameters. */
@JvmInline
value class JsonbValue(
    val raw: String,
)

/** Explicit SQL wrapper for nullable typed parameters (e.g. `Types.INTEGER`, `Types.NUMERIC`). */
class NullableSqlValue(
    val value: Any?,
    val sqlType: Int,
)

fun PreparedStatement.bind(vararg values: Any?): PreparedStatement = bindList(values.asList())

fun PreparedStatement.bindList(values: List<Any?>): PreparedStatement {
    values.forEachIndexed { zeroIdx, param ->
        val idx = zeroIdx + 1
        when (param) {
            null -> setObject(idx, null)
            is JsonbValue -> setObject(idx, param.raw, Types.OTHER)
            is NullableSqlValue -> bindNullable(idx, param)
            is UUID -> setObject(idx, param)
            is String -> setString(idx, param)
            is Int -> setInt(idx, param)
            is Long -> setLong(idx, param)
            is Boolean -> setBoolean(idx, param)
            is BigDecimal -> setBigDecimal(idx, param)
            is ByteArray -> setBytes(idx, param)
            is LocalDate -> setObject(idx, param)
            is Instant -> setObject(idx, param.atOffset(ZoneOffset.UTC))
            is Enum<*> -> setString(idx, param.name)
            else -> setObject(idx, param)
        }
    }
    return this
}

private fun PreparedStatement.bindNullable(
    idx: Int,
    param: NullableSqlValue,
) {
    when (val v = param.value) {
        null -> setNull(idx, param.sqlType)
        is Int -> setInt(idx, v)
        is BigDecimal -> setBigDecimal(idx, v)
        is String -> setString(idx, v)
        is Enum<*> -> setString(idx, v.name)
        else -> setObject(idx, v, param.sqlType)
    }
}
