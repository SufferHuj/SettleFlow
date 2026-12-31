package io.github.sufferhuj.settleflow.suites.support

import io.github.sufferhuj.settleflow.models.AcquirerClearingMessage
import io.github.sufferhuj.settleflow.models.EventType
import io.github.sufferhuj.settleflow.models.LedgerPostingMessage
import io.github.sufferhuj.settleflow.models.LedgerStatus
import io.github.sufferhuj.settleflow.models.MerchantDto
import io.github.sufferhuj.settleflow.oracle.AcquirerLeg
import io.github.sufferhuj.settleflow.oracle.LedgerLeg
import io.github.sufferhuj.settleflow.oracle.MerchantPolicy
import io.github.sufferhuj.settleflow.oracle.OracleCurrency
import io.github.sufferhuj.settleflow.oracle.OracleEventType
import io.github.sufferhuj.settleflow.oracle.OracleLedgerStatus

fun MerchantDto.toMerchantPolicy(): MerchantPolicy =
    MerchantPolicy(
        currency = OracleCurrency.valueOf(currency.name),
        interchangeBps = interchangeBps,
        fixedFeeMinor = fixedFeeMinor,
        rollingReserveBps = rollingReserveBps,
        payoutThreshold = payoutThreshold.toBigDecimal(),
        highValueThreshold = highValueThreshold.toBigDecimal(),
    )

fun AcquirerClearingMessage.toAcquirerLeg(): AcquirerLeg =
    AcquirerLeg(
        paymentRef = paymentRef,
        eventType = eventType.toOracleEventType(),
        amount = amount,
    )

fun LedgerPostingMessage.toLedgerLeg(): LedgerLeg =
    LedgerLeg(
        paymentRef = paymentRef,
        postingType = postingType.toOracleEventType(),
        amount = amount,
        status = status.toOracleLedgerStatus(),
    )

fun EventType.toOracleEventType(): OracleEventType = OracleEventType.valueOf(name)

fun LedgerStatus.toOracleLedgerStatus(): OracleLedgerStatus = OracleLedgerStatus.valueOf(name)
