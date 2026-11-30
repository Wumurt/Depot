package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

class PortfolioHistoryTest {
    private val today = day("2024-04-12")
    private val sber = Listing("SBER", "Сбербанк", "RU0009029540", Fx.RUB, Feed.MOEX, "TQBR", Category.STOCK, "shares")
    private val aapl = Listing("AAPL", "Apple", "US0378331005", Fx.USD, Feed.TWELVE, "XNAS")

    @Test fun monthOverMonthChangeRequiresBothValuesAndAConsecutiveMonth() {
        val january = MonthlyPortfolioPoint(day("2024-01-31"), "100".toBigDecimal())
        val february = MonthlyPortfolioPoint(day("2024-02-29"), "125".toBigDecimal())
        val change = february.changeFrom(january)!!
        assertEquals("25", change.amount.toPlainString())
        assertEquals("25", change.percent!!.toPlainString())
        assertNull(february.changeFrom(january.copy(value = null)))
        assertNull(february.copy(value = null).changeFrom(january))
        assertNull(february.changeFrom(january.copy(date = day("2023-12-31"))))
        assertNull(february.changeFrom(null))
        val fromZero = february.changeFrom(january.copy(value = BigDecimal.ZERO))!!
        assertEquals("125", fromZero.amount.toPlainString())
        assertNull(fromZero.percent)
    }

    @Test fun frameDatesStartWithFirstHoldingAndUseOnlyTwelveMonthsThroughToday() {
        val old = lot("old", sber, "2023-01-01")
        val recent = lot("recent", sber, "2024-02-15")
        val longHistory = monthlyPortfolioFrames(Book(lots = listOf(old)), "p", today)
        assertEquals(12, longHistory.size)
        assertEquals(day("2023-05-31"), longHistory.first().date)
        assertEquals(today, longHistory.last().date)
        assertEquals(listOf(day("2024-02-29"), day("2024-03-31"), today),
            monthlyPortfolioFrames(Book(lots = listOf(recent)), "p", today).map { it.date })
        assertTrue(monthlyPortfolioFrames(Book(lots = listOf(recent.copy(portfolioId = "other"),
            recent.copy(id = "deleted", deleted = true), recent.copy(id = "future", purchased = today.plusDays(1)))),
            "p", today).isEmpty())
    }

    @Test fun frameUsesTheRemainingFifoLotsAfterSalesOnThePointDate() {
        val first = lot("first", sber, "2024-01-15", "8")
        val second = lot("second", sber, "2024-02-15", "6")
        val sell = sale("sale", sber, "2024-02-29", "9")
        val future = sale("future", sber, "2024-04-13", "5")
        val frames = monthlyPortfolioFrames(Book(lots = listOf(second, first), sales = listOf(sell, future)), "p", today)
        assertEquals(listOf("first"), frames.first().holdings.map { it.lot.id })
        assertEquals(listOf("second"), frames[1].holdings.map { it.lot.id })
        assertEquals("5".toBigDecimal(), frames[1].holdings.single().remainingQuantity)
        assertEquals("5".toBigDecimal(), frames.last().holdings.single().remainingQuantity)
    }

    @Test fun inventoryAheadOfImportedSnapshotIsNotExposedAsAPortfolioTotal() {
        val recorded = lot("recorded", aapl, "2024-01-15")
        val imported = lot("snapshot", sber, "2023-06-12", "12").copy(quantityAsOf = day("2024-03-20"))
        val frames = monthlyPortfolioFrames(Book(lots = listOf(recorded, imported)), "p", today)
        assertFalse(frames.first().inventoryKnown)
        assertFalse(frames[1].inventoryKnown)
        assertEquals(listOf("recorded"), frames[1].holdings.map { it.lot.id })
        assertTrue(frames[2].inventoryKnown)
        assertEquals(setOf("snapshot", "recorded"), frames[2].holdings.map { it.lot.id }.toSet())
        assertEquals(day("2024-03-31"),
            monthlyPortfolioFrames(Book(lots = listOf(imported)), "p", today).first().date)
    }

    @Test fun aLiquidatedPortfolioIsZeroWhileAnUnmatchedSaleLeavesAGap() {
        val holding = lot("lot", sber, "2024-03-15")
        val liquidation = sale("exit", sber, "2024-03-29", "2")
        val excess = liquidation.copy(quantity = BigDecimal("3"))
        fun values(sale: Sale) = valueMonthlyPortfolio(
            monthlyPortfolioFrames(Book(lots = listOf(holding), sales = listOf(sale)), "p", today),
            today, Fx.RUB, emptyMap(), MarketCache(), emptyMap()).map { it.value }
        assertEquals(listOf(BigDecimal.ZERO, BigDecimal.ZERO), values(liquidation))
        assertEquals(listOf(null, null), values(excess))
    }

    @Test fun mixedPortfolioUsesMonthEndRatesAndTheCurrentCacheOnlyForToday() {
        val frames = monthlyPortfolioFrames(Book(lots = listOf(
            lot("r", sber, "2024-02-01"), lot("u", aapl, "2024-02-01"))), "p", today)
        val market = MarketCache(mapOf(
            sber.key to Quote(Money("3".toBigDecimal(), Fx.RUB), today),
            aapl.key to Quote(Money("10".toBigDecimal(), Fx.USD), today.minusDays(1))),
            Rates(today, mapOf(Fx.USD to "90".toBigDecimal())))
        val feb = YearMonth.of(2024, 2)
        val mar = YearMonth.of(2024, 3)
        val closes = mapOf(
            sber.key to mapOf(feb to Money("100".toBigDecimal(), Fx.RUB), mar to Money("110".toBigDecimal(), Fx.RUB)),
            aapl.key to mapOf(feb to Money("5".toBigDecimal(), Fx.USD), mar to Money("6".toBigDecimal(), Fx.USD)))
        val rates = mapOf(feb.atEndOfMonth() to Rates(feb.atEndOfMonth(), mapOf(Fx.USD to "70".toBigDecimal())),
            mar.atEndOfMonth() to Rates(mar.atEndOfMonth().plusDays(1), mapOf(Fx.USD to "80".toBigDecimal())))
        assertEquals(Fx.RUB, portfolioHistoryCurrency(frames, Fx.RUB))
        assertEquals(Fx.USD, portfolioHistoryCurrency(frames.map { frame ->
            frame.copy(holdings = frame.holdings.filter { it.lot.listing == aapl })
        }, Fx.RUB))
        assertEquals(listOf("900".toBigDecimal(), null, "1806".toBigDecimal()),
            valueMonthlyPortfolio(frames, today, Fx.RUB, closes, market, rates).map { it.value })
        assertNull(valueMonthlyPortfolio(frames, today, Fx.RUB, closes - aapl.key, market, rates).first().value)
    }

    @Test fun aManualPriceAppliesOnlyTodayAndPurchaseCostCannotFillAGap() {
        val manual = lot("m", sber.copy(feed = Feed.MANUAL), "2024-03-01")
        val withPrice = manual.copy(manualPrice = Money("25".toBigDecimal(), Fx.RUB))
        fun values(lot: Lot) = valueMonthlyPortfolio(monthlyPortfolioFrames(Book(lots = listOf(lot)), "p", today),
            today, Fx.RUB, emptyMap(), MarketCache(), emptyMap()).map { it.value }
        assertEquals(listOf(null, "50".toBigDecimal()), values(withPrice))
        assertEquals(listOf(null, null), values(manual))
    }

    @Test fun theCurrentPointIgnoresFutureOrOutdatedQuotes() {
        val frames = monthlyPortfolioFrames(Book(lots = listOf(lot("lot", aapl, "2024-04-01"))), "p", today)
        fun value(quoteDay: LocalDate): BigDecimal? {
            val market = MarketCache(mapOf(aapl.key to Quote(Money("20".toBigDecimal(), Fx.USD), quoteDay)))
            return valueMonthlyPortfolio(frames, today, Fx.USD, emptyMap(), market, emptyMap()).single().value
        }
        assertEquals("40".toBigDecimal(), value(today.minusDays(3)))
        assertNull(value(today.plusDays(1)))
        assertNull(value(today.minusDays(31)))
    }

    @Test fun twelveRequestsOneUnadjustedMonthlySeriesAndValidatesSecurityAndMonth() {
        val gb = aapl.copy(symbol = "VOD", currency = Fx.GBP, board = "XLON")
        val response = """{"meta":{"symbol":"VOD","interval":"1month","mic_code":"XLON","currency":"GBp"},
            "values":[{"datetime":"2024-04-02","close":"90"},{"datetime":"2024-03-01","close":"72.1"},
            {"datetime":"2024-02-01","close":"75"},{"datetime":"2024-01-02","close":"80"}],"status":"ok"}"""
        val first = YearMonth.of(2024, 2)
        val last = YearMonth.of(2024, 3)
        fun closes(payload: String): Map<YearMonth, Money> {
            var requests = 0
            val source = QuoteSources(Http { request ->
                requests++
                assertTrue(request.url.contains("symbol=VOD&mic_code=XLON"))
                assertTrue(request.url.contains("interval=1month"))
                assertTrue(request.url.contains("start_date=2024-02-01"))
                assertTrue(request.url.contains("end_date=2024-03-31T23"))
                assertTrue(request.url.contains("adjust=none"))
                assertEquals("apikey key", request.headers["Authorization"])
                Reply(200, payload.encodeToByteArray())
            })
            return source.monthlyCloses(gb, first, last, "key").also { assertEquals(1, requests) }
        }
        assertEquals(mapOf(first to Money("0.75".toBigDecimal(), Fx.GBP), last to Money("0.721".toBigDecimal(), Fx.GBP)),
            closes(response))
        assertTrue(closes(response.replace("\"mic_code\":\"XLON\",", "")).isEmpty())
        assertTrue(closes(response.replace("\"GBp\"", "\"USD\"")).isEmpty())
        assertTrue(closes(response.replace("\"1month\"", "\"1day\"")).isEmpty())
    }

    @Test fun moexMonthlyCandlesVerifyListingMetadataBeforeAcceptingTheClose() {
        val first = YearMonth.of(2024, 2)
        val last = YearMonth.of(2024, 3)
        val security = """{"securities":{"columns":["SECID","BOARDID","CURRENCYID","ISIN"],"data":[
            ["SBER","TQBR","SUR","RU0009029540"]]}}"""
        val candle = """{"candles":{"columns":["close","begin","end"],"data":[
            [283.21,"2024-02-01 00:00:00","2024-02-29 23:59:59"],
            [290.45,"2024-03-01 00:00:00","2024-03-31 23:59:59"],
            [301.01,"2024-04-01 00:00:00","2024-04-30 23:59:59"]]}}"""
        val urls = mutableListOf<String>()
        val remote = QuoteSources(Http { request ->
            urls.add(request.url)
            val payload = when {
                "/candles.json" in request.url -> candle
                "iss.only=splits" in request.url -> """{"splits":{"columns":["tradedate","secid","before","after"],"data":[]}}"""
                else -> security
            }
            Reply(200, payload.encodeToByteArray())
        })
        assertEquals(mapOf(first to Money("283.21".toBigDecimal(), Fx.RUB), last to Money("290.45".toBigDecimal(), Fx.RUB)),
            remote.monthlyCloses(sber, first, last, ""))
        assertEquals(3, urls.size)
        assertTrue(urls.single { it.contains("candles") }.contains("/boards/TQBR/securities/SBER/candles.json?interval=31"))
        val wrong = QuoteSources(Http { request ->
            assertFalse(request.url.contains("candles"))
            Reply(200, security.replace("RU0009029540", "RU0009029557").encodeToByteArray())
        })
        assertTrue(wrong.monthlyCloses(sber, first, last, "").isEmpty())
    }

    @Test fun aVerifiedMoscowAliasGetsCandlesWithoutATwelveDataKey() {
        val alias = sber.copy(feed = Feed.TWELVE, board = "MISX", market = "")
        val february = YearMonth.of(2024, 2)
        val remote = QuoteSources(Http { request ->
            assertTrue(request.url.startsWith("https://iss.moex.com/"))
            val payload = when {
                "securities.json?q=RU0009029540" in request.url -> """{"securities":{
                    "columns":["SECID","SHORTNAME","ISIN","PRIMARY_BOARDID","GROUP","IS_TRADED"],
                    "data":[["SBER","Сбербанк","RU0009029540","TQBR","stock_shares",1]]}}"""
                "iss.only=boards" in request.url -> """{"boards":{
                    "columns":["ENGINE","BOARDID","CURRENCYID","MARKET","IS_TRADED"],"data":[["stock","TQBR","SUR","shares",1]]}}"""
                "iss.only=securities" in request.url -> """{"securities":{
                    "columns":["SECID","BOARDID","CURRENCYID","ISIN"],"data":[["SBER","TQBR","SUR","RU0009029540"]]}}"""
                "iss.only=splits" in request.url -> """{"splits":{"columns":["tradedate","secid","before","after"],"data":[]}}"""
                "iss.only=candles" in request.url -> """{"candles":{"columns":["close","begin","end"],
                    "data":[[292.19,"2024-02-01 00:00:00","2024-02-29 00:00:00"]]}}"""
                else -> error("Unexpected URL ${request.url}")
            }
            Reply(200, payload.encodeToByteArray())
        })
        assertEquals(mapOf(february to Money("292.19".toBigDecimal(), Fx.RUB)),
            remote.monthlyCloses(alias, february, february, ""))
    }

    @Test fun monthlySourcesSkipTheCurrentMonthEvenWhenRequested() {
        val remote = QuoteSources(Http { error("An unfinished month must not be fetched") })
        val currentMonth = YearMonth.now()
        assertTrue(remote.monthlyCloses(sber, currentMonth, currentMonth, "").isEmpty())
        assertTrue(remote.monthlyCloses(aapl, currentMonth, currentMonth.plusMonths(1), "key").isEmpty())
    }

    @Test fun monthlyBondCloseUsesTradingDatesNationalCurrencyNominalAndAccrual() {
        val bond = Listing("SU26238RMFS4", "ОФЗ", "RU000A1038V6", Fx.RUB, Feed.MOEX, "TQOB", Category.BOND, "bonds")
        val security = """{"securities":{"columns":["SECID","BOARDID","CURRENCYID","ISIN"],"data":[
            ["SU26238RMFS4","TQOB","SUR","RU000A1038V6"]]}}"""
        val response = """{"history":{"columns":["SECID","BOARDID","TRADEDATE","CURRENCYID","CLOSE","FACEVALUE","FACEUNIT","ACCINT"],"data":[
            ["SU26238RMFS4","TQOB","2024-03-29","SUR",50.624,800,"RUB",33.07]]}}"""
        val remote = QuoteSources(Http { request ->
            assertFalse(request.url.contains("candles"))
            val payload = if (request.url.contains("/history/")) {
                assertTrue(request.url.contains("till=2024-03-31"))
                response
            } else security
            Reply(200, payload.encodeToByteArray())
        })
        val march = YearMonth.of(2024, 3)
        assertEquals(0, "438.062".toBigDecimal().compareTo(remote.monthlyCloses(bond, march, march, "").getValue(march).amount))
    }

    @Test fun bondSeriesKeepsOtherMonthsWhenOneRequestFails() {
        val bond = Listing("SU26238RMFS4", "ОФЗ", "RU000A1038V6", Fx.RUB, Feed.MOEX, "TQOB", Category.BOND, "bonds")
        val january = YearMonth.of(2024, 1)
        val march = YearMonth.of(2024, 3)
        val remote = QuoteSources(Http { request ->
            val url = request.url
            if ("till=2024-02-29" in url) Reply(503, ByteArray(0))
            else {
                val payload = if ("/history/" in url) {
                    val trade = if ("till=2024-01-31" in url) "2024-01-31" else "2024-03-29"
                    """{"history":{"columns":["SECID","BOARDID","TRADEDATE","CURRENCYID","CLOSE","FACEVALUE","FACEUNIT","ACCINT"],
                        "data":[["SU26238RMFS4","TQOB","$trade","SUR",75,1000,"RUB",10]]}}"""
                } else """{"securities":{"columns":["SECID","BOARDID","CURRENCYID","ISIN"],
                    "data":[["SU26238RMFS4","TQOB","SUR","RU000A1038V6"]]}}"""
                Reply(200, payload.encodeToByteArray())
            }
        })
        assertEquals(setOf(january, march), remote.monthlyCloses(bond, january, march, "").keys)
    }

    @Test fun datedCbrRatesAcceptThePriorEffectiveDayAndRejectFutureOrUnrelatedResponses() {
        val requested = day("2024-03-31")
        fun get(effective: String): Rates {
            val remote = QuoteSources(Http { request ->
                assertEquals("https://www.cbr.ru/scripts/XML_daily.asp?date_req=31%2F03%2F2024", request.url)
                Reply(200, """<ValCurs Date="$effective"><Valute><CharCode>JPY</CharCode><Nominal>100</Nominal>
                    <Value>60,46</Value></Valute></ValCurs>""".encodeToByteArray())
            })
            return remote.rates(requested)
        }
        assertEquals(Rates(day("2024-03-30"), mapOf(Fx.JPY to "0.6046".toBigDecimal())), get("30.03.2024"))
        assertThrows(IllegalArgumentException::class.java) { get("01.04.2024") }
        assertThrows(IllegalArgumentException::class.java) { get("28.02.2024") }
    }

    private fun day(date: String) = LocalDate.parse(date)

    private fun lot(id: String, listing: Listing, date: String, quantity: String = "2") = Lot(
        id, "p", listing, quantity.toBigDecimal(), Money(BigDecimal.TEN, listing.currency), BigDecimal.ZERO, day(date), null,
    )

    private fun sale(id: String, listing: Listing, date: String, quantity: String) = Sale(
        id, "p", listing, quantity.toBigDecimal(), Money(BigDecimal.TEN, listing.currency), BigDecimal.ZERO, day(date),
    )
}
