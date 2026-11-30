package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.time.LocalDate

class AssetOverviewTest {
    private val day = LocalDate.of(2024, 5, 14)
    private val fund = Listing("AKMM", "Денежный рынок", "RU000A104X08", Fx.RUB, Feed.MOEX, "TQBR", Category.FUND)
    private val foreign = Listing("AAPL", "Apple", "US0378331005", Fx.USD, Feed.TWELVE, "XNGS")
    private val portfolios = listOf(Portfolio("one", "Первый"), Portfolio("two", "Второй"))

    private fun money(value: String, currency: Fx = Fx.RUB) = Money(value.toBigDecimal(), currency)
    private fun purchase(id: String, portfolio: String, listing: Listing = fund, qty: String = "1", cost: String? = "100") =
        Lot(id, portfolio, listing, qty.toBigDecimal(), cost?.let { money(it, listing.currency) }, BigDecimal.ZERO, day, null)

    @Test fun eachPortfolioGroupsLotsIntoDistinctOpenSecurities() {
        val book = Book(portfolios = portfolios, lots = listOf(
            purchase("a", "one", qty = "2"), purchase("b", "one", qty = "3"), purchase("c", "two"),
        ))
        val market = MarketCache(quotes = mapOf(fund.key to Quote(money("120"), day)))
        val rows = overviewAssets(book, market, Fx.RUB).filterIsInstance<OverviewAsset.PortfolioRow>()
        assertEquals(setOf("one", "two"), rows.map { it.portfolio.id }.toSet())
        val first = rows.single { it.portfolio.id == "one" }
        assertEquals("AKMM", first.positions.single().holding.listing.symbol)
        assertEquals("5".toBigDecimal(), first.positions.single().holding.quantity)
        assertEquals(OverviewValue("600".toBigDecimal()), first.value)
        assertEquals(OverviewValue("120".toBigDecimal()), rows.single { it.portfolio.id == "two" }.value)
    }

    @Test fun sortingUsesReportingCurrencyAndKeepsUnknownValuesLastBothWays() {
        val book = Book(portfolios = portfolios, lots = listOf(purchase("a", "one"), purchase("b", "two", foreign, cost = null)),
            properties = listOf(Property("home", "Квартира", Category.HOME, money("20", Fx.USD), null, null)))
        val market = MarketCache(rates = Rates(rubles = mapOf(Fx.USD to "90".toBigDecimal())))
        val rows = overviewAssets(book, market, Fx.RUB)
        fun labels(order: AssetSort) = order.sorted(rows, OverviewAsset::title) { it.value.amount }.map { it.title }
        assertEquals(listOf("Квартира", "Первый", "Второй"), labels(AssetSort.VALUE_DESC))
        assertEquals(listOf("Первый", "Квартира", "Второй"), labels(AssetSort.VALUE_ASC))
        assertEquals(listOf("Второй", "Квартира", "Первый"), labels(AssetSort.NAME_ASC))
        assertEquals(listOf("Первый", "Квартира", "Второй"), labels(AssetSort.NAME_DESC))
    }

    @Test fun portfolioValueKeepsAvailableAmountsWhenAQuoteOrExchangeRateIsMissing() {
        val book = Book(portfolios = portfolios, lots = listOf(purchase("a", "one"), purchase("b", "one", foreign, cost = "180")))
        val row = overviewAssets(book, MarketCache(), Fx.RUB).single() as OverviewAsset.PortfolioRow
        assertEquals(OverviewValue("100".toBigDecimal(), approximate = true), row.value)
        val apple = row.positions.single { it.holding.listing == foreign }
        assertNull(apple.value.amount)
        assertEquals(OverviewValue("180".toBigDecimal(), approximate = true), apple.nativeValue)
    }

    @Test fun closedPositionsAndEmptyPortfoliosAreExcluded() {
        val bought = purchase("a", "one", qty = "3")
        val book = Book(portfolios = portfolios, lots = listOf(bought))
            .withSavedSale(Sale("sell", "one", fund, bought.quantity, money("110"), BigDecimal.ZERO, day, Stamp(1, "local")))
        assertTrue(overviewAssets(book, MarketCache(), Fx.RUB).isEmpty())
    }
}
