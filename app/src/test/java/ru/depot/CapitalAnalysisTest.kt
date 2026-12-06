package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.time.LocalDate

class CapitalAnalysisTest {
    private val day = LocalDate.of(2024, 6, 12)
    private val fund = Listing("AKMM", "Денежный рынок", "RU000A104X08", Fx.RUB, Feed.MOEX, "TQBR", Category.FUND)
    private fun rub(value: String) = Money(value.toBigDecimal(), Fx.RUB)
    private val first = Lot("a", "p", fund, "5".toBigDecimal(), rub("100"), BigDecimal.ZERO, day, rub("50"))
    private val second = first.copy(id = "b", quantity = "3".toBigDecimal(), unitCost = rub("110"), debt = null)
    private val book = Book(portfolios = listOf(Portfolio("p", "Тест")), lots = listOf(first, second))

    @Test fun distributionSumsConvertedValuesByKeyAndTracksUnvaluedEntries() {
        val rubFund = balanceParts(book, MarketCache()).assets.first()
        val aapl = rubFund.copy(amount = "10".toBigDecimal(), currency = Fx.USD, category = Category.STOCK)
        val rows = listOf(rubFund, rubFund.copy(amount = "100".toBigDecimal()), aapl,
            aapl.copy(currency = Fx.EUR), aapl.copy(amount = null), aapl.copy(amount = BigDecimal.ZERO))
        val result = capitalDistribution(rows, Rates(day, mapOf(Fx.USD to "90".toBigDecimal())), Fx.RUB, ValuationLine::category)
        assertEquals(listOf(Category.STOCK, Category.FUND), result.slices.map { it.key })
        assertEquals(listOf("900", "600"), result.slices.map { it.amount.toPlainString() })
        assertEquals("1500", result.total.toPlainString())
        assertEquals(2, result.missing)
    }

    @Test fun distributionsInOnePortfolioIncludeItsClosedLotDebtButNoOtherItems() {
        val foreign = first.copy(id = "foreign", portfolioId = "other")
        val closed = Sale("close", "p", fund, first.quantity, rub("110"), BigDecimal.ZERO, day, Stamp(2, "dev"))
        val scoped = book.copy(lots = listOf(first, foreign), accounts = listOf(
            FinancialAccount("credit", "Кредит", AccountType.CREDIT, rub("200"))), sales = listOf(closed))
        val parts = balanceParts(scoped, MarketCache(), "p")
        assertTrue(parts.assets.isEmpty())
        assertEquals(listOf(first.id), parts.debts.map { it.ref.id })
        assertEquals("50", capitalDistribution(parts.debts, Rates(), Fx.RUB, { it.ref.kind }).total.toPlainString())
    }

    @Test fun analyticsKeepsTheRequestedCurrencyUnlessOneNativeCurrencyCanReplaceMissingRates() {
        val holding = balanceParts(book, MarketCache()).assets.first().copy(currency = Fx.USD)
        val onlyUsd = listOf(holding)
        assertEquals(Fx.USD, analyticsCurrency(onlyUsd, Rates(), Fx.RUB))
        val alsoUnpriced = onlyUsd + holding.copy(amount = null, currency = Fx.EUR)
        assertEquals(Fx.USD, analyticsCurrency(alsoUnpriced, Rates(), Fx.RUB))
        assertEquals(Fx.RUB, analyticsCurrency(onlyUsd, Rates(day, mapOf(Fx.USD to "90".toBigDecimal())), Fx.RUB))
        val mixed = onlyUsd + holding.copy(currency = Fx.RUB)
        assertEquals(Fx.RUB, analyticsCurrency(mixed, Rates(), Fx.RUB))
    }

    @Test fun oneHoldingWithTwoLotsShowsItsMarketValueAndCostBasis() {
        val cache = MarketCache(mapOf(fund.key to Quote(rub("125"), day)))
        val holding = portfolioHoldings(book.tradeReport("p"), cache).single()
        assertEquals("8".toBigDecimal(), holding.quantity)
        assertEquals("1000".toBigDecimal(), holding.value)
        assertEquals("830".toBigDecimal(), holding.cost)
        assertEquals("170".toBigDecimal(), holding.gain)
    }

    @Test fun foreignHoldingShowsGainInTheSelectedCurrencyAndKeepsItsPercentage() {
        val holding = foreignHolding("125")
        val rates = Rates(day, mapOf(Fx.USD to "90".toBigDecimal()))
        val result = holding.returnIn(rates, Fx.RUB)!!
        assertEquals("15300".toBigDecimal(), result.amount)
        assertEquals("20.48".toBigDecimal(), result.percent!!.setScale(2, java.math.RoundingMode.HALF_UP))
        assertEquals(result.percent, holding.returnIn(rates, Fx.USD)!!.percent)
    }

    @Test fun convertedLossKeepsItsNegativeSignAndPercentage() {
        val holding = foreignHolding("95")
        val rates = Rates(day, mapOf(Fx.USD to "90".toBigDecimal()))
        val result = holding.returnIn(rates, Fx.RUB)!!
        assertEquals("-6300".toBigDecimal(), result.amount)
        assertEquals("-8.43".toBigDecimal(), result.percent!!.setScale(2, java.math.RoundingMode.HALF_UP))
    }

    @Test fun aMissingExchangeRateLeavesThePercentageAvailable() {
        val holding = foreignHolding("125")
        val result = holding.returnIn(Rates(), Fx.RUB)!!
        assertNull(result.amount)
        assertEquals(holding.returnIn(Rates(), Fx.USD)!!.percent, result.percent)
        assertNotNull(result.percent)
    }

    @Test fun positiveGainWithZeroBasisHasNoPercentage() {
        val result = foreignHolding("125").copy(cost = BigDecimal.ZERO).returnIn(Rates(), Fx.USD)!!
        assertEquals("1000".toBigDecimal(), result.amount)
        assertNull(result.percent)
    }

    private fun foreignHolding(quote: String): Holding {
        val listing = Listing("ABC", "ABC", "", Fx.USD, Feed.TIINGO, "XNAS")
        val lots = book.lots.map { it.copy(listing = listing, unitCost = Money(it.unitCost!!.amount, Fx.USD)) }
        val market = MarketCache(mapOf(listing.key to Quote(Money(quote.toBigDecimal(), Fx.USD), day)))
        return portfolioHoldings(book.copy(lots = lots).tradeReport("p"), market).single()
    }

    @Test fun aFallbackIsTraceableToTheAffectedLotsAndIsNotAMarketGain() {
        val data = portfolioHoldings(book.tradeReport("p"), MarketCache()).single()
        assertEquals("830".toBigDecimal(), data.value)
        assertNull(data.gain)
        assertNull(data.returnIn(Rates(), Fx.RUB))
        assertEquals(setOf("a", "b"), quoteIssues(book.tradeReport(), MarketCache()).map { it.open.lot.id }.toSet())
    }

    @Test fun expandedBalancesIncludeLinkedAndStandaloneDebtSeparately() {
        val home = Property("home", "Квартира", Category.HOME, rub("1000"), rub("400"), null)
        val credit = FinancialAccount("credit", "Кредит", AccountType.CREDIT, rub("75"))
        val deposit = FinancialAccount("deposit", "Вклад", AccountType.DEPOSIT, rub("100"))
        val data = book.copy(properties = listOf(home), accounts = listOf(credit, deposit))
        val parts = balanceParts(data, MarketCache())
        assertEquals(setOf("a", "home", "credit"), parts.debts.map { it.ref.id }.toSet())
        assertEquals(setOf("a", "b", "home", "deposit"), parts.assets.map { it.ref.id }.toSet())
        val summary = analyze(data, MarketCache(), Fx.RUB)
        assertEquals(summary.gross, parts.assets.sumOf { it.amount ?: BigDecimal.ZERO })
        assertEquals(summary.debt, parts.debts.sumOf { it.amount ?: BigDecimal.ZERO })
    }

    @Test fun closingThePositionLeavesAnOutstandingDebtInTheBalance() {
        val only = book.copy(lots = listOf(first))
        val closed = only.withSavedSale(Sale("sale", "p", fund, first.quantity, rub("125"), BigDecimal.ONE, day, Stamp(1, "dev")))
        val parts = balanceParts(closed, MarketCache())
        assertTrue(parts.assets.isEmpty())
        assertEquals("50".toBigDecimal(), parts.debts.single().amount)
        assertEquals("50".toBigDecimal(), analyze(closed, MarketCache(), Fx.RUB).debt)
    }

    @Test fun linkingAnExistingManualLotPreservesItsSalesAndBasis() {
        val manual = fund.copy(isin = "", feed = Feed.MANUAL, board = "", category = Category.STOCK)
        val existing = book.copy(lots = listOf(first.copy(listing = manual)))
            .withSavedSale(Sale("sale", "p", manual, "2".toBigDecimal(), rub("125"), BigDecimal.ONE, day, Stamp(2, "dev")))
        val migrated = existing.withResolvedMoexListings(mapOf(manual to fund), "dev")
        assertEquals(fund, migrated.activeLots.single().listing)
        assertEquals(fund, migrated.activeSales.single().listing)
        assertEquals(existing.tradeReport().sales.single().realizedProfit, migrated.tradeReport().sales.single().realizedProfit)
        assertEquals("3".toBigDecimal(), migrated.tradeReport().openLots.single().remainingQuantity)
    }

    @Test fun capitalizationSurvivesBackupWithoutRequiringAnySales() {
        val deposit = FinancialAccount("deposit", "Вклад", AccountType.DEPOSIT, rub("100000"),
            "9".toBigDecimal(), day.plusMonths(8), capitalization = Capitalization.MONTHLY)
        val original = Book(accounts = listOf(deposit))
        val restored = Codec.book(Codec.encodeBook(original))
        assertEquals(original, restored)
        assertNotNull(restored.activeAccounts.single().depositForecast(day)?.termInterest)
    }

    @Test fun explicitQuoteLinkWithAnOverrideKeepsTheSaleAndOverride() {
        val manual = fund.copy(isin = "", feed = Feed.MANUAL, board = "", category = Category.STOCK)
        val old = first.copy(listing = manual, manualPrice = rub("101"))
        val before = book.copy(lots = listOf(old))
            .withSavedSale(Sale("sale", "p", manual, BigDecimal.ONE, rub("125"), BigDecimal.ZERO, day, Stamp(2, "dev")))
        val updated = before.withSavedLots(listOf(old.copy(listing = fund)), Stamp(3, "dev"))
        assertEquals(fund, updated.activeSales.single().listing)
        assertEquals(rub("101"), updated.activeLots.single().manualPrice)
        assertEquals(BigDecimal.ZERO, updated.tradeReport().sales.single().unmatchedQuantity)
    }

    @Test fun verifiedQuoteRoutingMergesWithoutOverwritingAnIndependentSaleOrDebtEdit() {
        val manual = fund.copy(isin = "", feed = Feed.MANUAL, board = "", category = Category.STOCK)
        val old = first.copy(listing = manual)
        val sale = Sale("sale", "p", manual, BigDecimal.ONE, rub("125"), BigDecimal.ZERO, day, Stamp(2, "dev"))
        val before = book.copy(lots = listOf(old)).withSavedSale(sale)
        val routed = before.withResolvedMoexListings(mapOf(manual to fund), "quotes")
        val edited = before.withSavedSale(sale.copy(unitPrice = rub("135"), stamp = Stamp(3, "edit")))
            .withSavedLots(listOf(old.copy(debt = rub("30"))), Stamp(4, "edit"))
        val merged = Codec.book(Codec.encodeBook(routed)).merge(edited)
        assertEquals(fund, merged.activeLots.single().listing)
        assertEquals(fund, merged.activeSales.single().listing)
        assertEquals(rub("30"), merged.activeLots.single().debt)
        assertEquals(rub("135"), merged.activeSales.single().unitPrice)
        assertEquals("35".toBigDecimal(), merged.tradeReport().sales.single().realizedProfit)
        assertEquals(merged, edited.merge(routed))
    }

    @Test fun legacyQuoteKeysAreRelabeledOnlyForAnUnambiguousInstrument() {
        val conflicting = fund.copy(isin = "RU0009029540")
        val cache = MarketCache(mapOf(fund.legacyKey to Quote(rub("125"), day)))
        assertNotEquals(fund.key, conflicting.key)
        assertNotNull(cache.matchListingKeys(listOf(fund)).quotes[fund.key])
        assertTrue(cache.matchListingKeys(listOf(fund, conflicting)).quotes.isEmpty())
    }
}
