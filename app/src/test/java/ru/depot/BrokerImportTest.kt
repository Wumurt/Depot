package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime

class BrokerImportTest {
    private val day = LocalDate.of(2024, 1, 12)
    private val security = BrokerInstrument("AAPL", "US0378331005", "Apple", Fx.USD)
    private val listing = Listing("AAPL", "Apple", "US0378331005", Fx.USD, Feed.TWELVE, "XNGS")
    private val book = Book(portfolios = listOf(Portfolio("other", "Second"), Portfolio("p", "Primary")))
    private val matches = mapOf(security.identity to listing)

    @Test fun atomicImportUsesBothTradeFeesAndKeepsCashSeparately() {
        val buy = trade("buy", BrokerKind.BUY, "4", "100", "4", LocalTime.of(9, 0))
        val sell = trade("sell", BrokerKind.SELL, "2", "120", "2", LocalTime.of(10, 0))
        val dividend = cash("div", BrokerKind.DIVIDEND, "3")
        val coupon = cash("cpn", BrokerKind.COUPON, "5")
        val fee = cash("fee", BrokerKind.FEE, "1").copy(instrument = null)
        val planned = book.planBrokerImport("p", report(sell, fee, buy, coupon, dividend), matches)
        assertEquals(5, planned.readyCount)
        assertFalse(planned.blocked)
        val saved = planned.result!!
        assertEquals("2", saved.tradeReport("p").openLots.single().remainingQuantity.toPlainString())
        assertMoney("202", saved.tradeReport("p").openLots.single().remainingBasis)
        assertMoney("36", saved.tradeReport("p").sales.single().realizedProfit)
        assertEquals(setOf(CashKind.DIVIDEND, CashKind.COUPON, CashKind.FEE), saved.activeCashOperations.map { it.kind }.toSet())
        assertEquals(saved, Codec.book(Codec.encodeBook(saved)))
        assertMoney("202", analyze(saved, MarketCache(), Fx.USD).cost)
    }

    @Test fun replayAndOverlappingFilesSkipKnownAndDeletedOperationsOnlyInTheTargetPortfolio() {
        val buy = trade("buy", BrokerKind.BUY, "1", "100", "0")
        val first = report(buy, cash("div1", BrokerKind.DIVIDEND, "4"))
        val saved = book.planBrokerImport("p", first, matches).result!!
        val removed = saved.withoutCashOperation(saved.activeCashOperations.single().id, Stamp(3, "d"))
        val overlap = report(cash("div2", BrokerKind.DIVIDEND, "4"), first.operations[1], buy)
        val preview = removed.planBrokerImport("p", overlap, emptyMap())
        assertEquals(2, preview.rows.count { it.status == BrokerRowStatus.DUPLICATE })
        assertEquals(1, preview.readyCount)
        assertEquals(1, preview.result!!.activeCashOperations.size)
        assertEquals(3, removed.planBrokerImport("other", overlap, matches).readyCount)
        assertEquals(0, saved.planBrokerImport("p", first, emptyMap()).readyCount)
    }

    @Test fun aSaleBeforeItsIntradayPurchaseBlocksSavingUntilExplicitlyExcluded() {
        val buy = trade("buy", BrokerKind.BUY, "1", "100", "0", LocalTime.of(12, 0))
        val sell = trade("sell", BrokerKind.SELL, "1", "120", "0", LocalTime.of(11, 0))
        val both = report(buy, sell)
        val invalid = book.planBrokerImport("p", both, matches)
        assertTrue(invalid.blocked)
        assertNull(invalid.result)
        assertEquals(BrokerRowStatus.CONFLICT, invalid.rows.find { it.operation.key == sell.key }!!.status)
        val fixed = book.planBrokerImport("p", both, matches, excluded = setOf(sell.key)).result!!
        assertTrue(fixed.activeSales.isEmpty())
        assertEquals(1, fixed.activeLots.size)
    }

    @Test fun anEarlierImportedSaleCannotConsumeSharesNeededByAStoredSale() {
        val existing = book.copy(lots = listOf(Lot("buy", "p", listing, bd("4"), Money(bd("100"), Fx.USD),
            bd("0"), day, null))).withSavedSale(Sale("stored", "p", listing, bd("4"), Money(bd("110"), Fx.USD),
            bd("0"), day.plusDays(2), Stamp(2, "d")))
        val imported = trade("early", BrokerKind.SELL, "1", "120", "0", LocalTime.of(11, 0)).copy(date = day.plusDays(1))
        val plan = existing.planBrokerImport("p", report(imported), emptyMap())
        assertEquals(BrokerRowStatus.CONFLICT, plan.rows.single().status)
        assertNull(plan.result)
    }

    @Test fun aNewTradeNeedsAnExactInstrumentButCashCanKeepItsReportedName() {
        val buy = trade("buy", BrokerKind.BUY, "1", "100", "0")
        val dividend = cash("div", BrokerKind.DIVIDEND, "3")
        val wrong = mapOf(security.identity to listing.copy(isin = "US67066G1040"))
        val planned = book.planBrokerImport("p", report(buy, dividend), wrong)
        assertEquals(BrokerRowStatus.NEEDS_LISTING, planned.rows[0].status)
        assertEquals(BrokerRowStatus.READY, planned.rows[1].status)
        assertNull(planned.result)
        val manual = book.planBrokerImport("p", report(buy), mapOf(security.identity to security.manualListing()))
        assertEquals(Feed.MANUAL, manual.result!!.activeLots.single().listing.feed)
    }

    @Test fun sameReferenceWithCorrectedValuesIsAConflictAcrossFilesAndBackups() {
        val buy = trade("ref", BrokerKind.BUY, "1", "100", "0").copy(sourceFingerprint = "original")
        val saved = Codec.book(Codec.encodeBook(book.planBrokerImport("p", report(buy), matches).result!!))
        val correction = buy.copy(quantity = bd("2"), sourceFingerprint = "corrected")
        val preview = saved.planBrokerImport("p", report(correction), matches)
        assertEquals(BrokerRowStatus.CONFLICT, preview.rows.single().status)
        assertTrue(preview.blocked)
        assertEquals(BrokerRowStatus.DUPLICATE, saved.planBrokerImport("p", report(buy), matches).rows.single().status)
    }

    @Test fun namedVenuesStayDistinctWhenTheSameTickerIsManuallyMapped() {
        val nyse = BrokerInstrument("ABC", "", "ABC New York", Fx.USD, board = "XNYS")
        val nasdaq = nyse.copy(board = "XNGS", name = "ABC Nasdaq")
        val buy = trade("buy", BrokerKind.BUY, "1", "100", "0").copy(instrument = nasdaq)
        val sell = trade("sell", BrokerKind.SELL, "1", "120", "0").copy(instrument = nyse)
        val mapping = listOf(nasdaq, nyse).associate { it.identity to it.manualListing() }
        val plan = book.planBrokerImport("p", report(buy, sell), mapping)
        assertEquals("XNGS", plan.rows.first().listing?.board)
        assertEquals(BrokerRowStatus.CONFLICT, plan.rows.last().status)
        assertTrue(plan.blocked)
    }

    @Test fun aPurchaseCannotMakeAnEarlierIsinLessSaleAmbiguous() {
        val moex = Listing("ABC", "ABC A", "RU0009029540", Fx.RUB, Feed.MOEX, "TQBR")
        val aliased = moex.copy(isin = "")
        val before = book.copy(lots = listOf(Lot("old", "p", moex, bd("1"), Money(bd("100"), Fx.RUB),
            bd("0"), day.minusDays(1), null))).withSavedSale(Sale("saved", "p", aliased, bd("1"), Money(bd("120"), Fx.RUB),
            bd("0"), day, Stamp(2, "d")))
        val second = BrokerInstrument("ABC", "RU0009029557", "ABC B", Fx.RUB, board = "TQBR", feed = Feed.MOEX)
        val imported = trade("new", BrokerKind.BUY, "1", "110", "0").copy(instrument = second, currency = Fx.RUB)
        val plan = before.planBrokerImport("p", report(imported), emptyMap())
        assertTrue(plan.blocked)
        assertEquals(BrokerRowStatus.CONFLICT, plan.rows.single().status)
    }

    private fun report(vararg operations: BrokerOperation) = BrokerReport(operations.toList(), emptyList())

    private fun trade(key: String, kind: BrokerKind, quantity: String, price: String, fee: String, time: LocalTime? = null) =
        BrokerOperation(key, "строка $key", kind, day, Fx.USD, security, bd(quantity), bd(price), bd(fee), null, time = time)

    private fun cash(key: String, kind: BrokerKind, amount: String) =
        BrokerOperation(key, "строка $key", kind, day, Fx.USD, security, null, null, BigDecimal.ZERO, bd(amount))

    private fun bd(value: String) = value.toBigDecimal()
    private fun assertMoney(value: String, actual: BigDecimal?) = assertEquals(0, bd(value).compareTo(requireNotNull(actual)))
}
