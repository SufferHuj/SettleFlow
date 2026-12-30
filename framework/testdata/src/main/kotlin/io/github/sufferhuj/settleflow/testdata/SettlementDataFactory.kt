package io.github.sufferhuj.settleflow.testdata

import io.github.sufferhuj.settleflow.models.CreateMerchantDto
import io.github.sufferhuj.settleflow.models.Currency
import net.datafaker.Faker
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

object SettlementDataFactory {
    private val faker = Faker()
    private val sequence = AtomicLong(0L)

    fun uniqueToken(prefix: String): String {
        val shortId =
            UUID
                .randomUUID()
                .toString()
                .replace("-", "")
                .take(TOKEN_LENGTH)
        return "$prefix-${sequence.incrementAndGet()}-$shortId"
    }

    fun merchantRequest(
        currency: Currency = Currency.USD,
        interchangeBps: Int = 250,
        fixedFeeMinor: Long = 30L,
        rollingReserveBps: Int = 500,
        payoutThreshold: String = "100.00",
        highValueThreshold: String = "500.00",
    ): CreateMerchantDto =
        CreateMerchantDto(
            code = uniqueToken("mch"),
            name = faker.company().name().take(MAX_NAME_LENGTH),
            currency = currency,
            interchangeBps = interchangeBps,
            fixedFeeMinor = fixedFeeMinor,
            rollingReserveBps = rollingReserveBps,
            payoutThreshold = payoutThreshold,
            highValueThreshold = highValueThreshold,
        )

    private const val TOKEN_LENGTH = 8
    private const val MAX_NAME_LENGTH = 100
}
