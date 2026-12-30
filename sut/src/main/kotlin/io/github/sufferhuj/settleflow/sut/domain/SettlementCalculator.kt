package io.github.sufferhuj.settleflow.sut.domain

import java.math.BigDecimal
import java.math.RoundingMode

data class SettlementTotals(
    val grossCaptured: BigDecimal,
    val totalRefunds: BigDecimal,
    val totalChargebacks: BigDecimal,
    val processingFees: BigDecimal,
    val rollingReserve: BigDecimal,
    val netPayout: BigDecimal,
    val payoutDecision: PayoutDecision,
)

object SettlementCalculator {
    private const val INTERMEDIATE_SCALE = 6
    private val BPS_DIVISOR = BigDecimal("10000")
    private val ZERO_INTERMEDIATE = BigDecimal.ZERO.setScale(INTERMEDIATE_SCALE)

    fun calculate(
        merchant: MerchantRecord,
        eligibleItems: List<ItemRecord>,
    ): SettlementTotals {
        val scale = merchant.currency.scale
        val fixedFee = BigDecimal.valueOf(merchant.fixedFeeMinor).movePointLeft(scale)
        var gross = ZERO_INTERMEDIATE
        var refunds = ZERO_INTERMEDIATE
        var chargebacks = ZERO_INTERMEDIATE
        var fees = ZERO_INTERMEDIATE

        for (item in eligibleItems) {
            val amount = item.effectiveAmount ?: continue
            val type = item.effectiveType ?: item.eventType
            when (type) {
                EventType.CAPTURE -> {
                    gross += amount
                    val pctFee =
                        amount
                            .multiply(BigDecimal.valueOf(merchant.interchangeBps.toLong()))
                            .divide(BPS_DIVISOR, INTERMEDIATE_SCALE, RoundingMode.HALF_EVEN)
                    fees += pctFee + fixedFee
                }
                EventType.REFUND -> refunds += amount
                EventType.CHARGEBACK -> chargebacks += amount
            }
        }

        val reserveBase = (gross - refunds).max(BigDecimal.ZERO)
        val reserve =
            reserveBase
                .multiply(BigDecimal.valueOf(merchant.rollingReserveBps.toLong()))
                .divide(BPS_DIVISOR, INTERMEDIATE_SCALE, RoundingMode.HALF_EVEN)

        val roundGross = round(gross, scale)
        val roundRefunds = round(refunds, scale)
        val roundChargebacks = round(chargebacks, scale)
        val roundFees = round(fees, scale)
        val roundReserve = round(reserve, scale)
        val roundNet = round(gross - refunds - chargebacks - fees - reserve, scale)

        val decision =
            when {
                roundNet >= merchant.payoutThreshold -> PayoutDecision.PAYOUT_SCHEDULED
                roundNet >= BigDecimal.ZERO -> PayoutDecision.CARRIED_FORWARD
                else -> PayoutDecision.DEBIT_REQUIRED
            }

        return SettlementTotals(
            grossCaptured = roundGross,
            totalRefunds = roundRefunds,
            totalChargebacks = roundChargebacks,
            processingFees = roundFees,
            rollingReserve = roundReserve,
            netPayout = roundNet,
            payoutDecision = decision,
        )
    }

    fun round(
        value: BigDecimal,
        scale: Int,
    ): BigDecimal = value.setScale(scale, RoundingMode.HALF_EVEN)

    fun format(
        value: BigDecimal,
        scale: Int,
    ): String = round(value, scale).toPlainString()
}
