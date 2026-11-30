package ru.depot

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.time.LocalDate

class TradingTest {
    private val day = LocalDate.parse("2020-01-10")
    private val stock = Listing("SBER", "Сбербанк", "RU0009029540", Fx.RUB, Feed.MOEX, "TQBR", market = "shares")
    private val alias = stock.copy(isin = "", feed = Feed.TWELVE, board = "MISX", market = "")
    private val empty = Book(portfolios = listOf(Portfolio("p", "Портфель"), Portfolio("q", "Второй")))

    @Test fun fifoAllocatesBuyFeesAndKeepsOriginalDebtOnThePurchase() {
        val debt = Money("30".toBigDecimal(), Fx.USD)
        val older = lot("first", "4", "10", "4").copy(debt = debt)
        val newer = lot("second", "6", "12", "6").copy(purchased = day.plusDays(1))
        val sold = sale("sell", "7", "15", "2")
        val after = empty.copy(lots = listOf(newer, older)).withSavedSale(sold)
        val result = after.tradeReport("p")
        val remaining = result.openLots.single()
        assertEquals(newer, remaining.lot)
        assertDecimal("3", remaining.remainingQuantity)
        assertDecimal("39", remaining.remainingBasis)
        assertDecimal("0", result.sales.single().unmatchedQuantity)
        assertDecimal("103", result.sales.single().netProceeds)
        assertDecimal("83", result.sales.single().costBasis)
        assertDecimal("20", result.sales.single().realizedProfit)
        assertEquals(debt, after.activeLots.first { it.id == older.id }.debt)
        assertEquals(listOf(sold), after.activeSales)
    }

    @Test fun feeRoundingIsReconciledWhenTheWholeLotIsSold() {
        val purchase = lot("buy", "3", "0", "1")
        val after = (1..3).fold(empty.copy(lots = listOf(purchase))) { book, n ->
            book.withSavedSale(sale("sale-$n", "1", "1").copy(stamp = Stamp(n.toLong(), "device")))
        }
        assertDecimal("1", after.tradeReport().sales.sumOf { it.costBasis!! })
        assertDecimal("2", after.tradeReport().sales.sumOf { it.realizedProfit!! })
    }

    @Test fun editingSalePriceKeepsFifoOrderForSalesOnTheSameDay() {
        val before = empty.copy(lots = listOf(lot("a", "1", "10"), lot("b", "1", "20")))
        val first = sale("a", "1", "30")
        val second = sale("b", "1", "30").copy(stamp = Stamp(2, "device"))
        val saved = before.withSavedSale(first).withSavedSale(second)
        val edited = saved.withSavedSale(first.copy(unitPrice = Money("31".toBigDecimal(), Fx.RUB), stamp = Stamp(3, "device")))
        val results = edited.tradeReport().sales.associateBy { it.sale.id }
        assertDecimal("21", results.getValue(first.id).realizedProfit)
        assertDecimal("10", results.getValue(second.id).realizedProfit)
    }

    @Test fun unknownPurchasePriceDoesNotTurnIntoFreeUnits() {
        val unknown = lot("a", "2", null)
        val free = lot("b", "2", "0")
        val soldUnknown = sale("first", "1", "10")
        val soldFree = sale("second", "1", "10")
        val before = empty.copy(lots = listOf(unknown, free))
        val first = before.withSavedSale(soldUnknown).tradeReport()
        assertNull(first.openLots.first().remainingBasis)
        assertDecimal("0", first.openLots.last().remainingBasis)
        assertNull(first.sales.single().costBasis)
        assertNull(first.sales.single().realizedProfit)

        val onlyFree = before.copy(lots = listOf(free)).withSavedSale(soldFree).tradeReport()
        assertDecimal("0", onlyFree.sales.single().costBasis)
        assertDecimal("10", onlyFree.sales.single().realizedProfit)
    }

    @Test fun localSalesCanOnlyUseAvailableUnitsOfTheirOwnPortfolio() {
        val purchase = lot("buy", "2", "10").copy(quantityAsOf = day.plusDays(1))
        val other = lot("other", "100", "10").copy(portfolioId = "q")
        val before = empty.copy(lots = listOf(purchase, other))
        assertThrows(IllegalArgumentException::class.java) { before.withSavedSale(sale("early", "1", "20").copy(date = day)) }
        assertThrows(IllegalArgumentException::class.java) { before.withSavedSale(sale("too-much", "3", "20")) }
        assertThrows(IllegalArgumentException::class.java) {
            before.withSavedSale(sale("future", "1", "20").copy(date = LocalDate.now().plusDays(1)))
        }
        val onSnapshot = sale("sell", "2", "20").copy(date = purchase.quantityAsOf!!)
        val after = before.withSavedSale(onSnapshot)
        assertTrue(after.tradeReport("p").openLots.isEmpty())
        assertDecimal("100", after.tradeReport("q").openLots.single().remainingQuantity)
    }

    @Test fun editingPurchaseOrSaleCannotInvalidateAnExistingSale() {
        val purchase = lot("buy", "4", "10")
        val later = sale("later", "3", "15")
        val before = empty.copy(lots = listOf(purchase)).withSavedSale(later)
        val next = Stamp(2, "device")
        assertThrows(IllegalArgumentException::class.java) { before.withoutLot(purchase.id, next) }
        assertThrows(IllegalArgumentException::class.java) {
            before.withSavedLots(listOf(purchase.copy(purchased = later.date.plusDays(1))), next)
        }
        assertThrows(IllegalArgumentException::class.java) {
            before.withSavedLots(listOf(purchase.copy(quantity = BigDecimal.ONE)), next)
        }
        assertThrows(IllegalArgumentException::class.java) { before.withSavedSale(sale("earlier", "2", "15").copy(date = day)) }
        val edited = before.withSavedSale(later.copy(quantity = BigDecimal.ONE, stamp = next))
        assertDecimal("3", edited.tradeReport().openLots.single().remainingQuantity)
        val reversed = edited.withoutSale(later.id, Stamp(3, "device"))
        assertDecimal("4", reversed.tradeReport().openLots.single().remainingQuantity)
        assertTrue(reversed.withoutLot(purchase.id, Stamp(4, "device")).activeLots.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { reversed.withSavedSale(later.copy(stamp = Stamp(4, "device"))) }
    }

    @Test fun mergeRetainsConcurrentSalesAndReportsTheShortageDeterministically() {
        val purchase = lot("buy", "5", "10")
        val base = empty.copy(lots = listOf(purchase))
        val first = sale("a", "4", "15").copy(stamp = Stamp(1, "a"))
        val second = sale("b", "4", "15").copy(stamp = Stamp(1, "b"))
        val left = base.withSavedSale(first)
        val right = base.withSavedSale(second)
        val merged = left.merge(right)
        assertEquals(right.merge(left), merged)
        assertEquals(listOf(first, second), merged.activeSales)
        val report = merged.tradeReport()
        assertTrue(report.openLots.isEmpty())
        assertDecimal("0", report.sales.first().unmatchedQuantity)
        assertDecimal("3", report.sales.last().unmatchedQuantity)
        assertNull(report.sales.last().realizedProfit)
        val removed = merged.withoutSale(first.id, Stamp(2, "a"))
        assertDecimal("0", removed.tradeReport().sales.single().unmatchedQuantity)
    }

    @Test fun aSaleMergedWithAnIndependentPurchaseDeletionRemainsVisible() {
        val purchase = lot("buy", "1", "10")
        val base = empty.copy(lots = listOf(purchase))
        val sold = base.withSavedSale(sale("sell", "1", "20"))
        val removed = base.withoutLot(purchase.id, Stamp(1, "remote")).copy(
            portfolios = listOf(empty.portfolios.first().copy(stamp = Stamp(2, "remote"), deleted = true)),
        )
        val merged = sold.merge(removed)
        assertEquals("Портфель", merged.activePortfolios.first { it.id == "p" }.name)
        assertTrue(merged.tradeReport("p").openLots.isEmpty())
        assertDecimal("1", merged.tradeReport("p").sales.single().unmatchedQuantity)
    }

    @Test fun moexUpgradeKeepsOldSalesWithTheirLots() {
        val purchase = lot("buy", "5", "10").copy(listing = alias)
        val sold = sale("sell", "2", "15").copy(listing = alias)
        val before = empty.copy(lots = listOf(purchase)).withSavedSale(sold)
        val upgraded = before.withResolvedMoexListings(mapOf(alias to stock), "local")
        val report = upgraded.tradeReport("p")
        assertEquals(stock, report.openLots.single().lot.listing)
        assertEquals(report.openLots.single().instrumentKey, report.sales.single().instrumentKey)
        assertEquals(upgraded.instrumentKey("p", stock), upgraded.instrumentKey("p", alias))
        assertDecimal("3", report.openLots.single().remainingQuantity)
        assertDecimal("10", report.sales.single().realizedProfit)
    }

    @Test fun moexAliasesNeverBridgeTwoDifferentKnownSecurities() {
        val other = stock.copy(isin = "RU0009029557")
        val first = lot("buy", "1", "10")
        val second = lot("other", "10", "20").copy(listing = other)
        val ambiguous = sale("unknown", "1", "30").copy(listing = alias)
        val before = empty.copy(lots = listOf(first, second))
        assertNotEquals(before.instrumentKey("p", stock), before.instrumentKey("p", other))
        assertThrows(IllegalArgumentException::class.java) { before.withSavedSale(ambiguous) }
        assertThrows(IllegalArgumentException::class.java) { before.withSavedSale(sale("too-much", "2", "30")) }
        val correct = before.withSavedSale(sale("sell", "1", "30").copy(listing = alias.copy(isin = stock.isin)))
        assertEquals(other, correct.tradeReport().openLots.single().lot.listing)
    }

    @Test fun codecKeepsSalesAndTombstonesWithoutChangingLegacyBooks() {
        val before = empty.copy(lots = listOf(lot("buy", "5", "10")))
        val legacy = Codec.encodeBook(before)
        assertEquals(1, JSONObject(legacy.decodeToString()).getInt("version"))
        assertEquals(before, Codec.book(legacy))
        val first = sale("a", "1", "15")
        val second = sale("b", "2", "12").copy(stamp = Stamp(5, "device"))
        val after = before.withSavedSale(first).withSavedSale(second).withoutSale(first.id, Stamp(8, "device"))
        val bytes = Codec.encodeBook(after)
        assertEquals(5, JSONObject(bytes.decodeToString()).getInt("version"))
        val decoded = Codec.book(bytes)
        assertEquals(after, decoded)
        assertEquals(listOf(second), decoded.activeSales)
        assertEquals(Stamp(9, "next"), decoded.nextStamp("next"))
        assertEquals(listOf(second), decoded.merge(before.withSavedSale(first)).activeSales)
    }

    private fun lot(id: String, quantity: String, price: String?, fee: String = "0") = Lot(
        id, "p", stock, quantity.toBigDecimal(), price?.let { Money(it.toBigDecimal(), stock.currency) },
        fee.toBigDecimal(), day, null,
    )

    private fun sale(id: String, quantity: String, price: String, fee: String = "0") = Sale(
        id, "p", stock, quantity.toBigDecimal(), Money(price.toBigDecimal(), stock.currency),
        fee.toBigDecimal(), day.plusDays(2), Stamp(1, "device"),
    )

    private fun assertDecimal(expected: String, actual: BigDecimal?) {
        assertNotNull(actual)
        assertEquals(0, expected.toBigDecimal().compareTo(actual))
    }
}
