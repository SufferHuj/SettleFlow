package io.github.sufferhuj.settleflow.oracle

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Sub-oracle 2: interchange fee, fixed fee, rolling reserve, and single-pass HALF_EVEN rounding.
 */
object FeeAndReserveOracle {
    private const val INTERMEDIATE_SCALE = 6
    private val BPS_DIVISOR = BigDecimal("10000")
    private val ZERO_INTERMEDIATE = BigDecimal.ZERO.setScale(INTERMEDIATE_SCALE)

    fun calculate(
        policy: MerchantPolicy,
        items: List<MatchedItemExpectation>,
    ): TotalsExpectation {
        val scale = policy.currency.scale
        val fixedFee = BigDecimal.valueOf(policy.fixedFeeMinor).movePointLeft(scale)
        var gross = ZERO_INTERMEDIATE
        var refunds = ZERO_INTERMEDIATE
        var chargebacks = ZERO_INTERMEDIATE
        var fees = ZERO_INTERMEDIATE

        items.filter(MatchedItemExpectation::includedInTotals).forEach { item ->
            val amount = item.effectiveAmount ?: return@forEach
            when (item.eventType) {
                OracleEventType.CAPTURE -> {
                    gross += amount
                    val pctFee =
                        amount
                            .multiply(BigDecimal.valueOf(policy.interchangeBps.toLong()))
                            .divide(BPS_DIVISOR, INTERMEDIATE_SCALE, RoundingMode.HALF_EVEN)
                    fees += pctFee + fixedFee
                }
                OracleEventType.REFUND -> refunds += amount
                OracleEventType.CHARGEBACK -> chargebacks += amount
            }
        }

        val reserveBase = (gross - refunds).max(BigDecimal.ZERO)
        val reserve =
            reserveBase
                .multiply(BigDecimal.valueOf(policy.rollingReserveBps.toLong()))
                .divide(BPS_DIVISOR, INTERMEDIATE_SCALE, RoundingMode.HALF_EVEN)

        return TotalsExpectation(
            grossCaptured = roundHalfEven(gross, scale),
            totalRefunds = roundHalfEven(refunds, scale),
            totalChargebacks = roundHalfEven(chargebacks, scale),
            processingFees = roundHalfEven(fees, scale),
            rollingReserve = roundHalfEven(reserve, scale),
            netPayout = roundHalfEven(gross - refunds - chargebacks - fees - reserve, scale),
        )
    }

    fun roundHalfEven(
        value: BigDecimal,
        scale: Int,
    ): BigDecimal = value.setScale(scale, RoundingMode.HALF_EVEN)
}
