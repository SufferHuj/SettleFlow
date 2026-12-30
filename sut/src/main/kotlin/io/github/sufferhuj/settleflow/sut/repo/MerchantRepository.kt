package io.github.sufferhuj.settleflow.sut.repo

import io.github.sufferhuj.settleflow.sut.domain.Currency
import io.github.sufferhuj.settleflow.sut.domain.MerchantRecord
import io.github.sufferhuj.settleflow.sut.domain.MerchantResponse
import io.github.sufferhuj.settleflow.sut.domain.PageResponse
import io.github.sufferhuj.settleflow.sut.domain.SettlementCalculator
import java.sql.Connection
import java.sql.ResultSet
import java.util.UUID

object MerchantRepository {
    private const val SELECT_COLS =
        "id, code, name, currency, interchange_bps, fixed_fee_minor, rolling_reserve_bps, " +
            "payout_threshold, high_value_threshold, created_at, updated_at"

    fun insert(
        conn: Connection,
        merchant: MerchantRecord,
    ): MerchantRecord {
        val sql =
            """
            INSERT INTO merchant (
                id, code, name, currency, interchange_bps, fixed_fee_minor,
                rolling_reserve_bps, payout_threshold, high_value_threshold, created_at, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent()
        conn.prepareStatement(sql).use { stmt ->
            stmt.bind(
                merchant.id,
                merchant.code,
                merchant.name,
                merchant.currency,
                merchant.interchangeBps,
                merchant.fixedFeeMinor,
                merchant.rollingReserveBps,
                merchant.payoutThreshold,
                merchant.highValueThreshold,
                merchant.createdAt,
                merchant.updatedAt,
            )
            stmt.executeUpdate()
        }
        return merchant
    }

    fun findById(
        conn: Connection,
        id: UUID,
    ): MerchantRecord? =
        conn.prepareStatement("SELECT $SELECT_COLS FROM merchant WHERE id = ?").use { stmt ->
            stmt.bind(id)
            stmt.executeQuery().use { rs -> if (rs.next()) mapRow(rs) else null }
        }

    fun list(
        conn: Connection,
        page: Int,
        pageSize: Int,
    ): PageResponse<MerchantResponse> {
        val total =
            conn.prepareStatement("SELECT COUNT(*) FROM merchant").use { stmt ->
                stmt.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
            }
        val offset = (page - 1) * pageSize
        val sql = "SELECT $SELECT_COLS FROM merchant ORDER BY created_at DESC, code ASC LIMIT ? OFFSET ?"
        val items =
            conn.prepareStatement(sql).use { stmt ->
                stmt.bind(pageSize, offset)
                stmt.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            add(mapRow(rs).toResponse())
                        }
                    }
                }
            }
        val totalPages = if (total == 0) 0 else (total + pageSize - 1) / pageSize
        return PageResponse(items, page, pageSize, total, totalPages)
    }

    fun deleteById(
        conn: Connection,
        id: UUID,
    ): Boolean {
        val deleteIdempotencySql =
            "DELETE FROM idempotency_record " +
                "WHERE scope IN (SELECT 'approve:' || id::text FROM settlement_batch WHERE merchant_id = ?)"
        conn.prepareStatement(deleteIdempotencySql).use { stmt ->
            stmt.bind(id)
            stmt.executeUpdate()
        }
        return conn.prepareStatement("DELETE FROM merchant WHERE id = ?").use { stmt ->
            stmt.bind(id)
            stmt.executeUpdate() > 0
        }
    }

    private fun mapRow(rs: ResultSet): MerchantRecord =
        MerchantRecord(
            id = rs.getObject("id", UUID::class.java),
            code = rs.getString("code"),
            name = rs.getString("name"),
            currency = Currency.valueOf(rs.getString("currency")),
            interchangeBps = rs.getInt("interchange_bps"),
            fixedFeeMinor = rs.getLong("fixed_fee_minor"),
            rollingReserveBps = rs.getInt("rolling_reserve_bps"),
            payoutThreshold = rs.getBigDecimal("payout_threshold"),
            highValueThreshold = rs.getBigDecimal("high_value_threshold"),
            createdAt = rs.getTimestamp("created_at").toInstant(),
            updatedAt = rs.getTimestamp("updated_at").toInstant(),
        )
}

fun MerchantRecord.toResponse(): MerchantResponse =
    MerchantResponse(
        id = id.toString(),
        code = code,
        name = name,
        currency = currency,
        interchangeBps = interchangeBps,
        fixedFeeMinor = fixedFeeMinor,
        rollingReserveBps = rollingReserveBps,
        payoutThreshold = SettlementCalculator.format(payoutThreshold, currency.scale),
        highValueThreshold = SettlementCalculator.format(highValueThreshold, currency.scale),
        createdAt = createdAt.toString(),
        updatedAt = updatedAt.toString(),
    )
