package ru.depot

import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ru.depot.core.Book
import ru.depot.core.Feed
import ru.depot.core.Fx
import ru.depot.core.Listing
import ru.depot.core.Lot
import ru.depot.core.MarketCache
import ru.depot.core.Money
import ru.depot.core.Quote
import ru.depot.core.Rates
import ru.depot.core.Sale
import ru.depot.core.portfolioReturn

class PortfolioReturnTest {
    private val date = LocalDate.of(2025, 10, 1)

    @Test fun dollarLotsHaveFullReturnWithoutRublesExchangeRate() {
        val quoted = purchase("aapl", Fx.USD, cost = "100")
        val manual = purchase("msft", Fx.USD, cost = "100", manual = "110")
        val market = MarketCache(quotes = mapOf(quoted.listing.key to Quote(Money(decimal("130"), Fx.USD), date)))

        val result = portfolioReturn(Book(lots = listOf(quoted, manual)).tradeReport(), market, Fx.RUB, asOf = date)

        assertEquals(Fx.USD, result.currency)
        assertEquals(2, result.total)
        assertEquals(2, result.covered)
        assertEquals(0, result.missingExchange)
        assertDecimal("40", result.gain)
        assertDecimal("20", result.percent)
    }

    @Test fun mixedCurrencyReturnWeightsGainsByConvertedBasis() {
        val usd = purchase("usd", Fx.USD, cost = "100", manual = "120")
        val rub = purchase("rub", Fx.RUB, cost = "8000", manual = "8800")
        val eur = purchase("eur", Fx.EUR, cost = "40", manual = "40")
        val market = MarketCache(rates = Rates(date, mapOf(Fx.USD to decimal("80"), Fx.EUR to decimal("100"))))

        val result = portfolioReturn(Book(lots = listOf(usd, rub, eur)).tradeReport(), market, Fx.RUB)

        assertEquals(Fx.RUB, result.currency)
        assertEquals(3, result.covered)
        assertEquals(3, result.total)
        assertDecimal("2400", result.gain)
        assertDecimal("12", result.percent)
    }

    @Test fun staleAndFutureQuotesDoNotProduceAnApparentlyCurrentGain() {
        val lot = purchase("aapl", Fx.USD, cost = "100")
        val report = Book(lots = listOf(lot)).tradeReport()
        for (day in listOf(date.minusDays(15), date.plusDays(1))) {
            val market = MarketCache(quotes = mapOf(lot.listing.key to Quote(Money(decimal("150"), Fx.USD), day)))
            val result = portfolioReturn(report, market, Fx.USD, asOf = date)
            assertEquals(1, result.missingPrice)
            assertNull(result.gain)
        }
    }

    @Test fun partialReturnExcludesBothSidesOfUncoveredLots() {
        val covered = purchase("covered", Fx.USD, cost = "100", manual = "130")
        val noBasis = purchase("no-basis", Fx.USD, cost = null, manual = "500")
        val costFallback = purchase("cost-fallback", Fx.USD, cost = "1000")
        val neither = purchase("neither", Fx.USD, cost = null)

        val result = portfolioReturn(
            Book(lots = listOf(covered, noBasis, costFallback, neither)).tradeReport(), MarketCache(), Fx.USD,
        )

        assertEquals(4, result.total)
        assertEquals(1, result.covered)
        assertEquals(2, result.missingBasis)
        assertEquals(2, result.missingPrice)
        assertEquals(0, result.missingExchange)
        assertDecimal("30", result.gain)
        assertDecimal("30", result.percent)
    }

    @Test fun missingExchangeUsesTheCurrencyThatCoversMoreLots() {
        val dollars = listOf(purchase("aapl", Fx.USD, cost = "100", manual = "130"),
            purchase("msft", Fx.USD, cost = "100", manual = "110"))
        val rubles = purchase("rub", Fx.RUB, cost = "1000", manual = "1800")

        val result = portfolioReturn(Book(lots = dollars + rubles).tradeReport(), MarketCache(), Fx.RUB)

        assertEquals(Fx.USD, result.currency)
        assertEquals(3, result.total)
        assertEquals(2, result.covered)
        assertEquals(1, result.missingExchange)
        assertDecimal("40", result.gain)
        assertDecimal("20", result.percent)
    }

    @Test fun equalCoverageKeepsThePreferredCurrency() {
        val usd = purchase("usd", Fx.USD, cost = "100", manual = "110")
        val rub = purchase("rub", Fx.RUB, cost = "1000", manual = "1500")

        val result = portfolioReturn(Book(lots = listOf(usd, rub)).tradeReport(), MarketCache(), Fx.RUB)

        assertEquals(Fx.RUB, result.currency)
        assertEquals(1, result.covered)
        assertEquals(1, result.missingExchange)
        assertDecimal("500", result.gain)
        assertDecimal("50", result.percent)
    }

    @Test fun fifoReturnUsesOnlyTheRemainingQuantityAndPurchaseFee() {
        val first = purchase("first", Fx.USD, cost = "100", manual = "200").copy(
            quantity = decimal("2"), fee = decimal("20"),
        )
        val second = first.copy(id = "second", quantity = decimal("1"), fee = decimal("0"),
            unitCost = Money(decimal("170"), Fx.USD), purchased = date.plusDays(1))
        val sale = Sale("sale", first.portfolioId, first.listing, decimal("1"), Money(decimal("220"), Fx.USD),
            decimal("0"), date.plusDays(2))

        val result = portfolioReturn(Book(lots = listOf(first, second), sales = listOf(sale)).tradeReport(),
            MarketCache(), Fx.USD)

        assertEquals(2, result.covered)
        assertDecimal("120", result.gain)
        assertDecimal("42.85714285714285714285714285714286", result.percent)
    }

    @Test fun noKnownBasisLeavesGainAndPercentUnavailable() {
        val uncosted = purchase("uncosted", Fx.USD, cost = null, manual = "500")

        val result = portfolioReturn(Book(lots = listOf(uncosted)).tradeReport(), MarketCache(), Fx.USD)

        assertEquals(1, result.missingBasis)
        assertEquals(0, result.covered)
        assertNull(result.gain)
        assertNull(result.percent)
    }

    @Test fun knownZeroBasisCanProduceGainWithUndefinedPercent() {
        val gifted = purchase("gifted", Fx.USD, cost = "0", manual = "120")

        val result = portfolioReturn(Book(lots = listOf(gifted)).tradeReport(), MarketCache(), Fx.USD)

        assertEquals(1, result.covered)
        assertEquals(0, result.missingBasis)
        assertDecimal("120", result.gain)
        assertNull(result.percent)
    }

    private fun purchase(id: String, fx: Fx, cost: String?, manual: String? = null) = Lot(
        id, "p", Listing(id, id, "", fx, Feed.TWELVE), BigDecimal.ONE,
        cost?.let { Money(decimal(it), fx) }, BigDecimal.ZERO, date, null,
        manual?.let { Money(decimal(it), fx) },
    )

    private fun decimal(value: String) = value.toBigDecimal()

    private fun assertDecimal(expected: String, actual: BigDecimal?) =
        assertEquals(decimal(expected).stripTrailingZeros(), actual?.stripTrailingZeros())
}
