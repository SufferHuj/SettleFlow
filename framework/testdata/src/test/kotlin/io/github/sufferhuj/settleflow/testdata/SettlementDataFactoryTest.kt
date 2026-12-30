package io.github.sufferhuj.settleflow.testdata

import io.github.sufferhuj.settleflow.models.AcquirerBatchClosedMessage
import io.github.sufferhuj.settleflow.models.Currency
import io.github.sufferhuj.settleflow.models.LedgerStatus
import io.github.sufferhuj.settleflow.models.ResolutionAction
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class SettlementDataFactoryTest {
    @Test
    @Suppress("InjectDispatcher")
    fun `uniqueToken enforces maxLength and stays distinct across concurrent calls`() =
        runTest {
            val oversized = SettlementDataFactory.uniqueToken("x".repeat(120), maxLength = 64)
            oversized.length shouldBeLessThanOrEqual 64

            val tiny = SettlementDataFactory.uniqueToken("prefix", maxLength = 8)
            tiny.length shouldBeLessThanOrEqual 8

            val tokens =
                (1..50)
                    .map {
                        async(Dispatchers.Default) {
                            SettlementDataFactory.uniqueToken("mch")
                        }
                    }.awaitAll()
            tokens.toSet().size shouldBe 50
            tokens.all { it.length <= 64 } shouldBe true
        }

    @Test
    fun `derives default thresholds from currency scale and supports seeded deterministic faker`() {
        val usd = SettlementDataFactory.merchantRequest(currency = Currency.USD, seed = 42L)
        val usdAgain = SettlementDataFactory.merchantRequest(currency = Currency.USD, seed = 42L)
        usd.payoutThreshold shouldBe "100.00"
        usd.highValueThreshold shouldBe "500.00"
        usd.name shouldBe usdAgain.name

        val eur = SettlementDataFactory.merchantRequest(currency = Currency.EUR)
        eur.payoutThreshold shouldBe "100.00"
        eur.highValueThreshold shouldBe "500.00"

        val jpy = SettlementDataFactory.merchantRequest(currency = Currency.JPY)
        jpy.payoutThreshold shouldBe "100"
        jpy.highValueThreshold shouldBe "500"
    }

    @Test
    fun `builds Kafka messages cases resolutions and idempotency keys with proper defaults`() {
        val clearingJpy = SettlementDataFactory.acquirerClearingMessage("m-1", currency = Currency.JPY)
        clearingJpy.amount.scale() shouldBe 0
        clearingJpy.amount.toPlainString() shouldBe "100"

        val closed = SettlementDataFactory.acquirerBatchClosedMessage("m-1", expectedEventCount = 3)
        closed.status shouldBe AcquirerBatchClosedMessage.STATUS_SEALED
        closed.expectedEventCount shouldBe 3

        val posting = SettlementDataFactory.ledgerPostingMessage("m-1", currency = Currency.USD)
        posting.status shouldBe LedgerStatus.POSTED
        posting.amount.toPlainString() shouldBe "100.00"

        val caseReq = SettlementDataFactory.createCaseRequest()
        caseReq.reasonCode shouldBe "AMOUNT_VARIANCE"

        val resolveReq = SettlementDataFactory.resolveItemRequest(ResolutionAction.WRITE_OFF)
        resolveReq.action shouldBe ResolutionAction.WRITE_OFF

        SettlementDataFactory.idempotencyKey().length shouldBeLessThanOrEqual 64
    }
}
