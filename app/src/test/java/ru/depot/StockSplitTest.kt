package ru.depot

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth

class StockSplitTest {
    private val day = LocalDate.of(2024, 2, 5)
    private val stock = Listing("TEST", "Test", "US0378331005", Fx.USD, Feed.TWELVE, "XNGS")
    private val book = Book(portfolios = listOf(Portfolio("p", "Основной"), Portfolio("q", "Второй")))

    @Test fun splitRebasesRemainingSharesAndUnitCostWithoutRewritingTheOriginalPurchase() {
        val original = lot("first", "5", "100", "5", day.minusMonths(1))
        val secondPortfolio = original.copy(id = "other", portfolioId = "q")
        val after = book.copy(lots = listOf(original, secondPortfolio)).record(day, "1", "4")
        val open = after.tradeReport("p").openLots.single()
        assertDecimal("20", open.remainingQuantity)
        assertDecimal("505", open.remainingBasis)
        assertDecimal("25", open.unitCost)
        assertEquals(original, open.lot)
        assertDecimal("5", after.tradeReport("q").openLots.single().remainingQuantity)
    }

    @Test fun fifoUsesOldSharesBeforeTheSplitAndNewSharesOnTheSplitDate() {
        val old = lot("old", "10", "50", "10", day.minusMonths(1))
        val new = lot("new", "10", "18", "0", day)
        val before = book.copy(lots = listOf(old, new)).withSavedSale(sale("before", "2", day.minusDays(1)))
        val after = before.record(day, "1", "4").withSavedSale(sale("after", "35", day, 3))
        val report = after.tradeReport("p")
        assertDecimal("102", report.sales.first().costBasis)
        assertDecimal("462", report.sales.last().costBasis)
        assertEquals(new, report.openLots.single().lot)
        assertDecimal("7", report.openLots.single().remainingQuantity)
        assertDecimal("126", report.openLots.single().remainingBasis)
        assertThrows(IllegalArgumentException::class.java) { after.withoutSplit(after.splitsFor("p", stock).single().id, Stamp(4, "d")) }
    }

    @Test fun anImportedBalanceOnTheEffectiveDateAlreadyUsesTheNewUnits() {
        val old = lot("old", "10", "20", "0", day.minusMonths(1))
        val imported = old.copy(id = "snapshot", quantity = bd("30"), quantityAsOf = day)
        val nextDay = old.copy(id = "later", quantity = bd("2"), purchased = day.plusDays(1))
        val after = book.copy(lots = listOf(old, imported, nextDay)).record(day, "1", "3")
        val amounts = after.tradeReport("p").openLots.associate { it.lot.id to it.remainingQuantity }
        assertDecimal("30", amounts.getValue("old"))
        assertDecimal("30", amounts.getValue("snapshot"))
        assertDecimal("2", amounts.getValue("later"))
        assertThrows(IllegalArgumentException::class.java) { book.copy(lots = listOf(imported)).record(day, "1", "3") }
    }

    @Test fun reverseSplitsSupportFractionalBalancesAndChainedEventsDoNotRoundShares() {
        val original = lot("old", "1", "100", "1", day.minusMonths(1))
        val reduced = book.copy(lots = listOf(original)).record(day, "3", "1")
        val open = reduced.tradeReport("p").openLots.single()
        assertTrue(open.remainingQuantity.toPlainString().startsWith("0.333333"))
        assertDecimal("101", open.remainingBasis)
        assertDecimal("300", open.unitCost)
        val restored = reduced.record(day.plusDays(1), "1", "3", 2)
        val sold = restored.withSavedSale(sale("all", "1", day.plusDays(1), 3)).tradeReport("p")
        assertTrue(sold.openLots.isEmpty())
        assertDecimal("101", sold.sales.single().costBasis)
        assertDecimal("0", sold.sales.single().unmatchedQuantity)
    }

    @Test fun purchaseEstimateIsStableAndAnOldQuoteCannotBeAppliedToNewShareUnits() {
        val original = lot("old", "10", "100", "0", day.minusMonths(1))
        val after = book.copy(lots = listOf(original)).record(day, "1", "2")
        val beforeQuote = MarketCache(quotes = mapOf(stock.key to Quote(usd("100"), day.minusDays(1))))
        val estimated = analyze(after, beforeQuote, Fx.USD, "p")
        assertDecimal("1000", estimated.gross)
        assertEquals(1, estimated.purchaseEstimates)
        assertNull(portfolioReturn(after.tradeReport("p"), beforeQuote, Fx.USD, day).gain)
        val current = beforeQuote.copy(quotes = mapOf(stock.key to Quote(usd("52"), day)))
        assertDecimal("1040", analyze(after, current, Fx.USD, "p").gross)
        assertDecimal("40", portfolioReturn(after.tradeReport("p"), current, Fx.USD, day).gain)
    }

    @Test fun monthlyGraphUsesTheApplicableUnitsWithoutChangingHistoryBeforeTheSplit() {
        val asOf = LocalDate.of(2024, 3, 15)
        val original = lot("old", "2", "100", "0", day.minusMonths(1))
        val after = book.copy(lots = listOf(original)).record(day, "1", "4")
        val frames = monthlyPortfolioFrames(after, "p", asOf)
        assertEquals(listOf("2", "8", "8"), frames.map { it.holdings.single().remainingQuantity.stripTrailingZeros().toPlainString() })
        val closes = mapOf(stock.key to mapOf(YearMonth.of(2024, 1) to usd("100"), YearMonth.of(2024, 2) to usd("25")))
        val market = MarketCache(quotes = mapOf(stock.key to Quote(usd("25"), asOf)))
        val values = valueMonthlyPortfolio(frames, asOf, Fx.USD, closes, market, emptyMap())
        for (point in values) assertDecimal("200", point.value)
    }

    @Test fun backupAndSyncKeepOneEventAndDeletionDoesNotResurrectAnOldSplit() {
        val original = lot("old", "5", "100", "0", day.minusMonths(1))
        val left = book.copy(lots = listOf(original)).record(day, "1", "4", 1, "a")
        val before = book.copy(lots = listOf(original))
        val right = before.record(day, "1", "4", 1, "b")
        assertThrows(IllegalArgumentException::class.java) { right.record(day, "1", "4", 2) }
        val merged = left.merge(right)
        assertEquals(right.merge(left), merged)
        assertEquals(1, merged.splitsFor("p", stock).size)
        assertDecimal("20", merged.tradeReport("p").openLots.single().remainingQuantity)
        val removed = merged.withoutSplit(merged.splitsFor("p", stock).single().id, Stamp(3, "b"))
        val bytes = Codec.encodeBook(removed)
        assertEquals(6, JSONObject(bytes.decodeToString()).getInt("version"))
        val restored = Codec.book(bytes).merge(left)
        assertEquals(Stamp(4, "next"), restored.nextStamp("next"))
        assertTrue(restored.splitsFor("p", stock).isEmpty())
        assertDecimal("5", restored.tradeReport("p").openLots.single().remainingQuantity)
        assertDecimal("10", restored.record(day, "1", "2", 4).tradeReport("p").openLots.single().remainingQuantity)
    }

    @Test fun badTermsAndInconsistentConsolidationsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { SplitTerms(day, bd("0"), bd("3")) }
        assertThrows(IllegalArgumentException::class.java) { SplitTerms(day, bd("1.5"), bd("3")) }
        assertThrows(IllegalArgumentException::class.java) { SplitTerms(day, bd("2"), bd("2.0")) }
        val original = lot("old", "5", "100", "0", day.minusMonths(1))
        val before = book.copy(lots = listOf(original)).withSavedSale(sale("sale", "4", day.plusDays(1)))
        assertThrows(IllegalArgumentException::class.java) { before.record(day, "2", "1") }
        assertThrows(IllegalArgumentException::class.java) { before.record(LocalDate.now().plusDays(1), "1", "2") }
    }

    @Test fun editingAnAppliedRatioValidatesOnlyTheFinalInventory() {
        val before = book.copy(lots = listOf(lot("old", "10", "100", "0", day.minusMonths(1))))
            .record(day, "1", "4").withSavedSale(sale("after", "15", day.plusDays(1), 3))
        val id = before.splitsFor("p", stock).single().id
        assertThrows(IllegalArgumentException::class.java) { before.withoutSplit(id, Stamp(4, "d")) }
        val corrected = before.withSavedSplit("p", stock, SplitTerms(day, bd("1"), bd("2")), Stamp(4, "d"), id)
        assertEquals(id, corrected.splitsFor("p", stock).single().id)
        assertDecimal("5", corrected.tradeReport("p").openLots.single().remainingQuantity)
        val newDay = day.plusDays(1)
        val moved = corrected.withSavedSplit("p", stock, SplitTerms(newDay, bd("1"), bd("2")), Stamp(5, "d"), id)
        assertEquals(listOf(newDay), moved.merge(before).splitsFor("p", stock).map { it.terms.date })
        assertDecimal("5", moved.tradeReport("p").openLots.single().remainingQuantity)
    }

    @Test fun aRelinkConcurrentWithAConfirmedSplitPreservesTheEvent() {
        val moex = Listing("TEST", "Test", "RU0009029540", Fx.RUB, Feed.MOEX, "TQBR", market = "shares")
        val manual = moex.copy(feed = Feed.MANUAL, board = "", isin = "", market = "")
        val original = lot("old", "3", "100", "0", day.minusMonths(1)).copy(listing = manual, unitCost = Money(bd("100"), Fx.RUB))
        val base = book.copy(lots = listOf(original))
        val applied = base.withSavedSplit("p", manual, SplitTerms(day, bd("1"), bd("4")), Stamp(1, "a"))
        val relinked = base.withResolvedMoexListings(mapOf(manual to moex), "b")
        val merged = relinked.merge(applied)
        assertEquals(merged, applied.merge(relinked))
        assertEquals(moex, merged.activeLots.single().listing)
        assertEquals(1, merged.splitsFor("p", moex).size)
        assertDecimal("12", merged.tradeReport("p").openLots.single().remainingQuantity)
        val withDirect = merged.withSavedLots(listOf(original.copy(id = "direct", listing = moex)), Stamp(3, "d"))
        val removed = withDirect.withoutLot(original.id, Stamp(4, "d"))
        assertDecimal("12", removed.tradeReport("p").openLots.single().remainingQuantity)
    }

    @Test fun anUndatedManualPriceIsPausedUntilConfirmedInNewUnits() {
        val original = lot("old", "10", "100", "0", day.minusMonths(1)).copy(manualPrice = usd("110"))
        val after = book.copy(lots = listOf(original)).record(day, "1", "2")
        val market = MarketCache()
        assertDecimal("1000", analyze(after, market, Fx.USD).gross)
        assertNull(portfolioReturn(after.tradeReport("p"), market, Fx.USD, day).gain)
        val verified = original.copy(manualPrice = usd("55"), manualPriceUnitsDate = day)
        val updated = Codec.book(Codec.encodeBook(after.withSavedLots(listOf(verified), Stamp(3, "d"))))
        assertDecimal("1100", analyze(updated, market, Fx.USD).gross)
        assertDecimal("100", portfolioReturn(updated.tradeReport("p"), market, Fx.USD, day).gain)
    }

    @Test fun sellingTheDisplayedFractionRemovesAnExactConsolidationResidual() {
        val original = lot("old", "1", "100", "1", day.minusMonths(1))
        val reduced = book.copy(lots = listOf(original)).record(day, "3", "1")
        val report = reduced.withSavedSale(sale("finish", "0.333333333333", day.plusDays(1), 3)).tradeReport("p")
        assertTrue(report.openLots.isEmpty())
        assertDecimal("101", report.sales.single().costBasis)
    }

    @Test fun roundingDoesNotChangeTheCashProceedsOfClosingAnExactFraction() {
        val original = lot("old", "1", "100", "0", day.minusMonths(1))
        val tiny = book.copy(lots = listOf(original)).record(day, "100000000", "1")
            .record(day.plusDays(1), "100000000", "1", 3)
        val sale = sale("finish", "0.000000000001", day.plusDays(2), 4).copy(unitPrice = usd("1000000000000000000"))
        val report = tiny.withSavedSale(sale).tradeReport()
        assertTrue(report.openLots.isEmpty())
        assertDecimal("100", report.sales.single().netProceeds)
        assertDecimal("0", report.sales.single().realizedProfit)
    }

    @Test fun roundingIsAppliedAfterSummingExactBalancesAcrossLots() {
        val first = lot("small", "0.000000000002", "100", "0", day.minusMonths(1))
        val second = lot("large", "6.000000000001", "100", "0", day.minusMonths(1))
        val reduced = book.copy(lots = listOf(first, second)).record(day, "6", "1")
        val exact = portfolioHoldings(reduced.tradeReport(), MarketCache()).single().quantity
        assertDecimal("1.0000000000005", exact)
        val reported = exact.setScale(12, RoundingMode.HALF_EVEN).toPlainString()
        val report = reduced.withSavedSale(sale("finish", reported, day.plusDays(1), 3)).tradeReport()
        assertTrue(report.openLots.isEmpty())
        assertDecimal("600.0000000003", report.sales.single().costBasis)
    }

    @Test fun twoDevicesMovingTheSameSplitKeepOneEvent() {
        val before = book.copy(lots = listOf(lot("old", "3", "100", "0", day.minusMonths(1))))
            .record(day, "1", "4")
        val id = before.splitsFor("p", stock).single().id
        fun move(next: LocalDate, device: String) = before.withSavedSplit("p", stock,
            SplitTerms(next, bd("1"), bd("4")), Stamp(3, device), id)
        val merged = move(day.plusDays(1), "a").merge(move(day.plusDays(2), "b"))
        assertEquals(listOf(day.plusDays(2)), merged.splitsFor("p", stock).map { it.terms.date })
        val reapplied = merged.record(day, "1", "2", 4)
        assertEquals(2, reapplied.splitsFor("p", stock).size)
        assertDecimal("24", reapplied.tradeReport().openLots.single().remainingQuantity)
    }

    private fun Book.record(date: LocalDate, before: String, after: String, stamp: Long = 2, device: String = "d") =
        withSavedSplit("p", stock, SplitTerms(date, bd(before), bd(after)), Stamp(stamp, device))

    private fun lot(id: String, quantity: String, price: String, fee: String, date: LocalDate) =
        Lot(id, "p", stock, bd(quantity), usd(price), bd(fee), date, null)

    private fun sale(id: String, quantity: String, date: LocalDate, stamp: Long = 1) =
        Sale(id, "p", stock, bd(quantity), usd("50"), BigDecimal.ZERO, date, Stamp(stamp, "d"))

    private fun usd(value: String) = Money(bd(value), Fx.USD)
    private fun bd(value: String) = value.toBigDecimal()
    private fun assertDecimal(expected: String, actual: BigDecimal?) = assertEquals(0, bd(expected).compareTo(requireNotNull(actual)))
}
