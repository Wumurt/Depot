package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal

class DemoBookTest {
    private val book = Codec.book(resource("holdings.json"))
    private val market = Codec.market(resource("market.json"))

    @Test fun demoBookRoundTripsWithTheSameAccountsGroupsAndLedger() {
        assertEquals(book, Codec.book(Codec.encodeBook(book)))
        assertEquals(2, book.activePortfolios.size)
        assertEquals(9, book.activeProperties.size)
        assertEquals(5, book.activeAccounts.size)
        assertEquals(20, book.assetRefs("demo-group-equities").size)
        assertEquals(3, book.assetRefs("demo-group-real-estate").size)
        assertEquals(2, book.assetRefs("demo-group-alternatives").size)
        assertEquals(2, book.activeCashOperations.count { it.kind == CashKind.DIVIDEND })

        val sales = book.tradeReport().sales
        assertEquals(2, sales.size)
        assertTrue(sales.all { it.unmatchedQuantity.signum() == 0 })
        val deposit = book.activeAccounts.single { it.capitalization == Capitalization.MONTHLY }
        assertTrue(requireNotNull(deposit.depositForecast(checkNotNull(market.rates.day))).monthlyInterest.signum() > 0)
    }

    @Test fun demoMarketPricesAllTwentyPositionsAndBalancesThreeCurrencies() {
        val asOf = checkNotNull(market.rates.day)
        val moex = book.tradeReport("demo-moex")
        val sp500 = book.tradeReport("demo-sp500")
        assertEquals(10, portfolioHoldings(moex, market).size)
        assertEquals(10, portfolioHoldings(sp500, market).size)
        assertEquals(10, portfolioReturn(moex, market, Fx.RUB, asOf).covered)
        assertEquals(10, portfolioReturn(sp500, market, Fx.USD, asOf).covered)
        assertMoney("2679640.00", analyze(book, market, Fx.RUB, "demo-moex").gross)
        assertMoney("2487347.00", analyze(book, market, Fx.RUB, "demo-sp500").gross)

        val summary = analyze(book, market, Fx.RUB)
        assertEquals(0, summary.missingValues)
        assertEquals(0, summary.missingDebts)
        assertEquals(0, summary.purchaseEstimates)
        assertMoney("59374621.00", summary.gross)
        assertMoney("7765000.00", summary.debt)
        assertMoney("51609621.00", summary.net)
        val parts = balanceParts(book, market)
        assertEquals(setOf(Fx.RUB, Fx.USD, Fx.EUR), parts.assets.map { it.currency }.toSet())
        assertEquals(setOf("demo-home-ramenki", "demo-parking", "demo-credit"), parts.debts.map { it.ref.id }.toSet())
    }

    private fun assertMoney(expected: String, actual: BigDecimal) {
        assertEquals(expected, actual.setScale(2).toPlainString())
    }

    private fun resource(file: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/demo/$file")) { "Missing demo fixture: $file" }.use { it.readBytes() }
}
