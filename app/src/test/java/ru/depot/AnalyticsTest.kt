package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.time.LocalDate

private val date = LocalDate.parse("2026-10-01")
private fun money(amount: String, currency: Fx = Fx.RUB) = Money(amount.toBigDecimal(), currency)
private fun assertMoney(expected: String, actual: java.math.BigDecimal) =
    assertEquals(0, expected.toBigDecimal().compareTo(actual))

class AnalyticsTest {
    @Test fun houseMortgageIsSubtractedOnlyFromEquity() {
        val home = Property("home", "Квартира", Category.HOME, money("10000000"), money("2000000"), date)
        val result = analyze(Book(properties = listOf(home)), MarketCache(), Fx.RUB)
        assertMoney("10000000", result.gross)
        assertMoney("2000000", result.debt)
        assertMoney("8000000", result.net)
    }

    @Test fun lotsUseCurrentQuotesAndIncludeFeesInCost() {
        val listing = Listing("AAPL", "Apple", "US0378331005", Fx.USD, Feed.TWELVE, "XNAS", Category.STOCK)
        val first = Lot("1", "p", listing, "2.5".toBigDecimal(), money("100", Fx.USD), "2".toBigDecimal(), date, null)
        val second = first.copy(id = "2", portfolioId = "other", quantity = "10".toBigDecimal())
        val cache = MarketCache(
            quotes = mapOf(listing.key to Quote(money("110", Fx.USD), date)),
            rates = Rates(date, mapOf(Fx.USD to "90".toBigDecimal()))
        )
        val book = Book(lots = listOf(first, second))
        val portfolio = analyze(book, cache, Fx.RUB, "p")
        assertMoney("24750", portfolio.gross)
        assertMoney("22680", portfolio.cost)
        assertMoney("2070", portfolio.gain)
        assertMoney("123750", analyze(book, cache, Fx.RUB).gross)
    }

    @Test fun missingConversionAndEstimatedPurchaseValueHaveSeparateIndicators() {
        val l = Listing("ABC", "ABC", "", Fx.USD)
        val lot = Lot("1", "p", l, "2".toBigDecimal(), money("10", Fx.USD), "0".toBigDecimal(), date, money("100", Fx.RUB))
        val result = analyze(Book(lots = listOf(lot)), MarketCache(), Fx.RUB)
        assertEquals(1, result.missingValues)
        assertEquals(1, result.purchaseEstimates)
        assertMoney("100", result.debt)
        assertMoney("-100", result.net)
    }

    @Test fun cashAndDebtUseIndependentCurrenciesIncludingWhenUnderwater() {
        val home = Property("home", "Дом", Category.HOME, money("50", Fx.EUR), money("75", Fx.USD), date)
        val rates = Rates(date, mapOf(Fx.EUR to "100".toBigDecimal(), Fx.USD to "80".toBigDecimal()))
        val result = analyze(Book(properties = listOf(home)), MarketCache(rates = rates), Fx.EUR)
        assertMoney("50", result.gross)
        assertMoney("60", result.debt)
        assertMoney("-10", result.net)
    }

    @Test fun largeValidLotsStillProduceExactTotals() {
        val listing = Listing("TEST", "Test", "", Fx.RUB)
        val lot = Lot("1", "p", listing, "1234567890123456.1234".toBigDecimal(),
            money("9876543210987654.12345678"), "0".toBigDecimal(), date, null)
        val result = analyze(Book(lots = listOf(lot)), MarketCache(), Fx.RUB, "p")
        assertMoney("12193263113702172704666960454136.199066246652", result.gross)
        assertMoney("12193263113702172704666960454136.199066246652", result.cost)
        assertMoney("0", result.gain)
    }

    @Test fun isinHasARealCheckDigit() {
        assertTrue(validIsin("US0378331005"))
        assertTrue(validIsin("ru0009029540"))
        assertFalse(validIsin("US0378331004"))
        assertFalse(validIsin("AAPL"))
    }
}
