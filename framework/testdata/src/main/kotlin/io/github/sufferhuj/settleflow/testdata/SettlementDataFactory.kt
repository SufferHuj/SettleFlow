package io.github.sufferhuj.settleflow.testdata

import io.github.sufferhuj.settleflow.models.AcquirerBatchClosedMessage
import io.github.sufferhuj.settleflow.models.AcquirerClearingMessage
import io.github.sufferhuj.settleflow.models.CreateCaseDto
import io.github.sufferhuj.settleflow.models.CreateMerchantDto
import io.github.sufferhuj.settleflow.models.Currency
import io.github.sufferhuj.settleflow.models.EventType
import io.github.sufferhuj.settleflow.models.LedgerPostingMessage
import io.github.sufferhuj.settleflow.models.LedgerStatus
import io.github.sufferhuj.settleflow.models.ResolutionAction
import io.github.sufferhuj.settleflow.models.ResolveItemDto
import net.datafaker.Faker
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import java.util.Random
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

object SettlementDataFactory {
    private const val TOKEN_LENGTH = 8
    private const val MAX_CODE_LENGTH = 64
    private const val MAX_NAME_LENGTH = 100
    private const val DEFAULT_INTERCHANGE_BPS = 250
    private const val DEFAULT_FIXED_FEE_MINOR = 30L
    private const val DEFAULT_RESERVE_BPS = 500
    private const val DEFAULT_PAYOUT_THRESHOLD = 100L
    private const val DEFAULT_HIGH_VALUE_THRESHOLD = 500L
    private const val DEFAULT_AMOUNT = 100L

    private val threadLocalFaker: ThreadLocal<Faker> = ThreadLocal.withInitial { Faker(Locale.US) }
    private val sequence = AtomicLong(0L)

    fun faker(seed: Long? = null): Faker =
        if (seed != null) {
            Faker(Locale.US, Random(seed))
        } else {
            threadLocalFaker.get()
        }

    fun uniqueToken(
        prefix: String,
        maxLength: Int = MAX_CODE_LENGTH,
    ): String {
        require(maxLength > 0) { "maxLength must be positive, got $maxLength" }
        val shortId =
            UUID
                .randomUUID()
                .toString()
                .replace("-", "")
                .take(TOKEN_LENGTH)
        val suffix = "${sequence.incrementAndGet()}-$shortId"
        val allowedPrefixLength = (maxLength - suffix.length - 1).coerceAtLeast(0)
        return when {
            prefix.isEmpty() || allowedPrefixLength == 0 -> suffix.take(maxLength)
            else -> "${prefix.take(allowedPrefixLength)}-$suffix"
        }
    }

    fun idempotencyKey(prefix: String = "idem"): String = uniqueToken(prefix)

    fun defaultAmount(
        wholeUnits: Long = DEFAULT_AMOUNT,
        currency: Currency = Currency.USD,
    ): BigDecimal = BigDecimal.valueOf(wholeUnits).setScale(currency.scale)

    fun merchantRequest(
        currency: Currency = Currency.USD,
        interchangeBps: Int = DEFAULT_INTERCHANGE_BPS,
        fixedFeeMinor: Long = DEFAULT_FIXED_FEE_MINOR,
        rollingReserveBps: Int = DEFAULT_RESERVE_BPS,
        payoutThreshold: String = defaultAmount(DEFAULT_PAYOUT_THRESHOLD, currency).toPlainString(),
        highValueThreshold: String = defaultAmount(DEFAULT_HIGH_VALUE_THRESHOLD, currency).toPlainString(),
        code: String = uniqueToken("mch", MAX_CODE_LENGTH),
        seed: Long? = null,
    ): CreateMerchantDto =
        CreateMerchantDto(
            code = code,
            name = faker(seed).company().name().take(MAX_NAME_LENGTH),
            currency = currency,
            interchangeBps = interchangeBps,
            fixedFeeMinor = fixedFeeMinor,
            rollingReserveBps = rollingReserveBps,
            payoutThreshold = payoutThreshold,
            highValueThreshold = highValueThreshold,
        )

    fun acquirerClearingMessage(
        merchantId: String,
        batchKey: String = uniqueToken("batch"),
        paymentRef: String = uniqueToken("pay"),
        eventType: EventType = EventType.CAPTURE,
        currency: Currency = Currency.USD,
        amount: BigDecimal = defaultAmount(DEFAULT_AMOUNT, currency),
        occurredAt: Instant = Instant.now(),
    ): AcquirerClearingMessage =
        AcquirerClearingMessage(
            batchKey = batchKey,
            merchantId = merchantId,
            paymentRef = paymentRef,
            eventType = eventType,
            amount = amount,
            currency = currency,
            occurredAt = occurredAt,
        )

    fun acquirerBatchClosedMessage(
        merchantId: String,
        batchKey: String = uniqueToken("batch"),
        expectedEventCount: Int = 1,
        settlementDate: LocalDate = LocalDate.now(ZoneOffset.UTC),
        status: String = AcquirerBatchClosedMessage.STATUS_SEALED,
    ): AcquirerBatchClosedMessage =
        AcquirerBatchClosedMessage(
            batchKey = batchKey,
            merchantId = merchantId,
            settlementDate = settlementDate,
            expectedEventCount = expectedEventCount,
            status = status,
        )

    fun ledgerPostingMessage(
        merchantId: String,
        paymentRef: String = uniqueToken("pay"),
        postingType: EventType = EventType.CAPTURE,
        currency: Currency = Currency.USD,
        amount: BigDecimal = defaultAmount(DEFAULT_AMOUNT, currency),
        status: LedgerStatus = LedgerStatus.POSTED,
        updatedAt: Instant = Instant.now(),
    ): LedgerPostingMessage =
        LedgerPostingMessage(
            merchantId = merchantId,
            paymentRef = paymentRef,
            postingType = postingType,
            amount = amount,
            currency = currency,
            status = status,
            updatedAt = updatedAt,
        )

    fun createCaseRequest(
        reasonCode: String = "AMOUNT_VARIANCE",
        notes: String = "Automated QA discrepancy case",
    ): CreateCaseDto = CreateCaseDto(reasonCode = reasonCode, notes = notes)

    fun resolveItemRequest(
        action: ResolutionAction = ResolutionAction.ADJUST,
        adjustedAmount: String? = null,
        notes: String = "Automated QA resolution",
    ): ResolveItemDto = ResolveItemDto(action = action, adjustedAmount = adjustedAmount, notes = notes)
}
