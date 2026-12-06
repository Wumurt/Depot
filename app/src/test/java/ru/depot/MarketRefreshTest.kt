package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

class MarketRefreshTest {
    private val day = LocalDate.parse("2026-12-04")
    private val checked = Instant.parse("2026-12-04T20:00:00Z").toEpochMilli()
    private val sber = stock("SBER")
    private val gazp = stock("GAZP")
    private val vk = stock("VKCO")
    private val lukoil = stock("LKOH")
    private val local = Listing("ABC", "ABC", "", Fx.RUB)
    private val close = Quote(rubles("280"), day, source = QuoteSource.ALOR,
        quotedAt = Instant.parse("2026-12-04T18:00:00Z"))

    @Test fun refreshDistinguishesReceivedPricesFromFailedPricesAndNeverKeepsAnOlderTick() {
        val saved = MarketCache(quotes = mapOf(sber.key to close, gazp.key to close))
        val earlier = close.copy(money = rubles("1"), quotedAt = close.quotedAt!!.minusSeconds(1))
        val result = saved.recordRefresh(
            retainedKeys = setOf(sber.key, gazp.key, vk.key, lukoil.key),
            requestedKeys = setOf(sber.key, gazp.key, vk.key, lukoil.key),
            received = mapOf(sber.key to earlier, lukoil.key to close),
            rates = null,
            completedAt = checked,
        )
        assertEquals(close, result.quotes[sber.key])
        assertEquals(close, result.quotes[gazp.key])
        assertFalse(result.quotes.containsKey(vk.key))
        assertEquals(mapOf(
            sber.key to QuoteCheck.OLDER, gazp.key to QuoteCheck.UNAVAILABLE,
            vk.key to QuoteCheck.UNAVAILABLE, lukoil.key to QuoteCheck.RECEIVED,
        ), result.lastCheck?.quotes)
        assertEquals(QuoteCheck.UNAVAILABLE, result.lastCheck?.rates)
    }

    @Test fun aRepeatedPriceCountsAsReceivedWithoutChangingTheDateOfThePrice() {
        val rates = Rates(day, mapOf(Fx.USD to "95".toBigDecimal()))
        val saved = MarketCache(quotes = mapOf(sber.key to close), rates = rates)
        val result = saved.recordRefresh(setOf(sber.key), setOf(sber.key), mapOf(sber.key to close),
            rates.copy(day = day.minusDays(1)), checked)
        assertEquals(QuoteCheck.RECEIVED, result.lastCheck?.quotes?.get(sber.key))
        assertEquals(close, result.quotes[sber.key])
        assertEquals(checked, result.refreshedAt)
        assertEquals(QuoteCheck.OLDER, result.lastCheck?.rates)
        assertEquals(rates, result.rates)
    }

    @Test fun reportUsesCachedMissingAndManualStatusesAndSupportsPortfolioFiltering() {
        val first = Portfolio("one", "Первый")
        val second = Portfolio("two", "Второй")
        val book = Book(portfolios = listOf(first, second), lots = listOf(
            lot("1", sber, first.id), lot("2", sber, second.id),
            lot("3", gazp, first.id), lot("4", vk, second.id),
            lot("5", local, first.id).copy(manualPrice = rubles("32")),
        ))
        val cache = MarketCache(quotes = mapOf(sber.key to close, gazp.key to close),
            lastCheck = MarketCheck(mapOf(sber.key to QuoteCheck.RECEIVED,
                gazp.key to QuoteCheck.UNAVAILABLE, vk.key to QuoteCheck.UNAVAILABLE), QuoteCheck.RECEIVED))
        val all = quoteReport(book, cache, asOf = day).associateBy { it.listing.symbol }
        assertEquals(4, all.size)
        assertEquals(QuoteStatus.RECEIVED, all.getValue("SBER").status)
        assertEquals(QuoteStatus.CACHED, all.getValue("GAZP").status)
        assertEquals(QuoteStatus.MISSING, all.getValue("VKCO").status)
        assertEquals(QuoteStatus.MANUAL, all.getValue("ABC").status)
        assertEquals(rubles("32"), all.getValue("ABC").manualPrice)
        assertEquals(setOf("SBER", "VKCO"), quoteReport(book, cache, second.id, day).map { it.listing.symbol }.toSet())
    }

    @Test fun priceBeforeAnAppliedSplitCannotBeReportedAsUsable() {
        val next = day.plusDays(1)
        val purchase = lot("1", sber, "p")
        val book = Book(portfolios = listOf(Portfolio("p", "Portfolio")), lots = listOf(purchase),
            splits = listOf(StockSplit("split", "p", sber, SplitTerms(next, BigDecimal.ONE, BigDecimal.TEN))))
        val cache = MarketCache(quotes = mapOf(sber.key to close),
            lastCheck = MarketCheck(mapOf(sber.key to QuoteCheck.RECEIVED), QuoteCheck.RECEIVED))
        val row = quoteReport(book, cache, asOf = next).single()
        assertEquals(QuoteStatus.MISSING, row.status)
        assertNull(row.quote)
    }

    @Test fun cacheKeepsProviderTimestampAndLastCheckWhileReadingEarlierApkCaches() {
        val rates = Rates(day, mapOf(Fx.USD to "95".toBigDecimal()))
        val cache = MarketCache(mapOf(sber.key to close), rates, checked,
            MarketCheck(mapOf(sber.key to QuoteCheck.RECEIVED), QuoteCheck.OLDER))
        assertEquals(cache, Codec.market(Codec.encodeMarket(cache)))

        val legacy = Codec.market("""{"quotes":{"${sber.key}":{"money":{"amount":"280","currency":"RUB"},
            "day":"2026-12-04","close":true}},"rates":{},"updated":$checked}""".encodeToByteArray())
        assertNull(legacy.lastCheck)
        assertNull(legacy.quotes.getValue(sber.key).source)
        assertNull(legacy.quotes.getValue(sber.key).quotedAt)
        assertTrue(legacy.quotes.getValue(sber.key).isPreviousClose)
    }

    private fun stock(symbol: String) = Listing(symbol, symbol, "", Fx.RUB, Feed.MOEX, "TQBR")
    private fun rubles(price: String) = Money(price.toBigDecimal(), Fx.RUB)
    private fun lot(id: String, listing: Listing, portfolio: String) =
        Lot(id, portfolio, listing, BigDecimal.ONE, rubles("100"), BigDecimal.ZERO, day.minusDays(1), null)
}
