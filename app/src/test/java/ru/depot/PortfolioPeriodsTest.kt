package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class PortfolioPeriodsTest {
    private val now = Instant.parse("2026-04-15T13:40:00Z").atZone(ZoneOffset.UTC)
    private val apple = Listing("AAPL", "Apple", "", Fx.USD, Feed.TIINGO, "XNAS")
    private val sber = Listing("SBER", "Сбер", "", Fx.RUB, Feed.MOEX, "TQBR")
    private val purchase = Lot("lot", "p", apple, "2".toBigDecimal(), Money("100".toBigDecimal(), Fx.USD),
        "0".toBigDecimal(), LocalDate.parse("2026-01-02"), null)

    @Test fun dayUsesHourlyInstantsAndEndsAtCurrentTime() {
        val times = portfolioTimes(PortfolioPeriod.DAY, now)
        assertEquals(26, times.size)
        assertEquals(now.minusDays(1), times.first())
        assertEquals(now, times.last())
        assertEquals(0, times[1].minute)
    }

    @Test fun monthCoversThirtyDaysAndYearUsesMonthEndPoints() {
        val month = portfolioTimes(PortfolioPeriod.MONTH, now)
        val year = portfolioTimes(PortfolioPeriod.YEAR, now)
        assertEquals(31, month.size)
        assertEquals(now.toLocalDate().minusDays(30), month.first().toLocalDate())
        assertEquals(12, year.size)
        assertEquals(LocalDate.parse("2025-05-31"), year.first().toLocalDate())
        assertEquals(LocalDate.parse("2026-02-28"), year[9].toLocalDate())
        assertEquals(now, month.last())
        assertEquals(now, year.last())
    }

    @Test fun intradayUsesNoFutureQuotesAndRespectsRecordedTradeTimes() {
        val acquiredAt = now.toLocalDateTime().minusHours(2)
        val lot = purchase.copy(purchased = acquiredAt.toLocalDate(), time = acquiredAt.toLocalTime())
        val frames = portfolioFrames(Book(lots = listOf(lot)), "p", PortfolioPeriod.DAY, now)
        val before = frames.first { it.time.hour == 12 && it.time.dayOfMonth == 15 }
        val close = Quote(Money("120".toBigDecimal(), Fx.USD), now.toLocalDate(),
            quotedAt = Instant.parse("2026-04-15T12:05:00Z"))
        val prices = mapOf(apple.key to listOf(close))
        val values = valueRangePortfolio(frames, PortfolioPeriod.DAY, Fx.USD, prices, MarketCache(), emptyMap())
        assertEquals(null, values.first { it.time == before.time }.value)
        assertEquals("240".toBigDecimal(), values.last().value)
        assertFalse(frames.any { it.time.toLocalDate() < acquiredAt.toLocalDate() })
    }

    @Test fun timedTradeAfterNowDoesNotChangeTheDayEndpoint() {
        val futurePurchase = purchase.copy(id = "later", purchased = now.toLocalDate(), time = now.toLocalTime().plusHours(1))
        val futureSale = Sale("sell", "p", apple, "2".toBigDecimal(), Money("100".toBigDecimal(), Fx.USD),
            "0".toBigDecimal(), now.toLocalDate(), time = now.toLocalTime().plusMinutes(25))
        val book = Book(lots = listOf(purchase, futurePurchase), sales = listOf(futureSale))
        val frames = portfolioFrames(book, "p", PortfolioPeriod.DAY, now)
        assertEquals(listOf(purchase.id), frames.last().holdings.map { it.lot.id })
    }

    @Test fun cachedExchangeRatesApplyToEveryIntradayPointOnTheirDate() {
        val rub = purchase.copy(id = "rub", listing = sber, unitCost = Money("100".toBigDecimal(), Fx.RUB))
        val frames = portfolioFrames(Book(lots = listOf(purchase, rub)), "p", PortfolioPeriod.DAY, now)
        val timestamp = Instant.parse("2026-04-15T12:05:00Z")
        val prices = mapOf(
            apple.key to listOf(Quote(Money("100".toBigDecimal(), Fx.USD), now.toLocalDate(), quotedAt = timestamp)),
            sber.key to listOf(Quote(Money("50".toBigDecimal(), Fx.RUB), now.toLocalDate(), quotedAt = timestamp)),
        )
        val market = MarketCache(rates = Rates(now.toLocalDate(), mapOf(Fx.USD to "90".toBigDecimal())))
        val values = valueRangePortfolio(frames, PortfolioPeriod.DAY, Fx.RUB, prices, market, emptyMap())
        assertEquals("18100".toBigDecimal(), values.first { it.time == now.withMinute(0) }.value)
    }

    @Test fun importedSnapshotDoesNotConfirmEarlierHoursOfItsDate() {
        val imported = purchase.copy(quantityAsOf = now.toLocalDate())
        val frames = portfolioFrames(Book(lots = listOf(imported)), "p", PortfolioPeriod.DAY, now)
        assertTrue(frames.dropLast(1).all { !it.inventoryKnown })
        assertEquals(listOf(imported.id), frames.last().holdings.map { it.lot.id })
    }

    @Test fun dailyTiingoBarsDoNotIncludeTheCurrentNewYorkSession() {
        val requests = mutableListOf<String>()
        val remote = QuoteSources(Http { request ->
            requests += request.url
            Reply(200, """[{"date":"2026-04-14T00:00:00.000Z","close":118},
                {"date":"2026-04-15T00:00:00.000Z","close":119}]""".encodeToByteArray())
        }, "test-key")
        val asOf = Instant.parse("2026-04-15T17:00:00Z")
        val prices = remote.dailyCloses(apple, now.toLocalDate().minusDays(3), now.toLocalDate(), "", asOf)
        assertEquals(listOf(now.toLocalDate().minusDays(1)), prices.map(Quote::day))
        assertTrue(requests.single().contains("endDate=2026-04-14"))
    }

    @Test fun monthlySeriesCarriesARecentCloseOverWeekendWithoutUsingFutureData() {
        val friday = LocalDate.parse("2026-04-10")
        val prices = mapOf(apple.key to listOf(Quote(Money("120".toBigDecimal(), Fx.USD), friday),
            Quote(Money("140".toBigDecimal(), Fx.USD), friday.plusDays(3))))
        val frames = portfolioFrames(Book(lots = listOf(purchase)), "p", PortfolioPeriod.MONTH, now)
        val values = valueRangePortfolio(frames, PortfolioPeriod.MONTH, Fx.USD, prices, MarketCache(), emptyMap())
        assertNull(values.first { it.time.toLocalDate() == friday.minusDays(1) }.value)
        assertEquals("240".toBigDecimal(), values.first { it.time.toLocalDate() == friday.plusDays(2) }.value)
        assertEquals("280".toBigDecimal(), values.first { it.time.toLocalDate() == friday.plusDays(3) }.value)
    }

    @Test fun periodChangeRequiresBothBoundaryValues() {
        val first = PortfolioPoint(now.minusDays(1), "100".toBigDecimal())
        val end = PortfolioPoint(now, "125".toBigDecimal())
        assertEquals("25".toBigDecimal(), listOf(first, end).periodChange()?.amount)
        assertEquals("25".toBigDecimal(), listOf(first, end).periodChange()?.percent)
        assertNull(listOf(first.copy(value = null), end).periodChange())
        assertNull(listOf(first, end.copy(value = null)).periodChange())
    }

    @Test fun moexIntradayUsesMoscowBarEndAndChecksInstrument() {
        val sample = """{"candles":{"columns":["begin","end","close"],"data":[
            ["2026-04-15 12:00:00","2026-04-15 12:59:59",321.45]]}}"""
        val parsed = MarketParsers.moexIntradayCloses(sample, sber)
        assertEquals(Instant.parse("2026-04-15T09:59:59Z"), parsed.single().quotedAt)
        assertEquals(Money("321.45".toBigDecimal(), Fx.RUB), parsed.single().money)
        val urlLog = mutableListOf<String>()
        val remote = QuoteSources(Http { request ->
            urlLog += request.url
            Reply(200, sample.encodeToByteArray())
        })
        remote.intradayCloses(sber, now.minusDays(1).toInstant(), now.toInstant(), "")
        assertTrue(urlLog.single().contains("/boards/TQBR/securities/SBER/candles.json?interval=60"))
    }
}
