package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.time.LocalDate

class PurchaseHistoryTest {
    private val purchaseDay = LocalDate.parse("2026-11-21")
    private val sber = Listing("SBER", "Сбербанк", "RU0009029540", Fx.RUB, Feed.MOEX, "TQBR", Category.STOCK, "shares")
    private val aapl = Listing("AAPL", "Apple", "US0378331005", Fx.USD, Feed.TWELVE, "XNAS")

    @Test fun moexHistoryUsesLatestActualCloseBeforeDateAndKeepsTradingDay() {
        val reply = """{"history":{"columns":["SECID","BOARDID","TRADEDATE","CURRENCYID","CLOSE","NUMTRADES"],"data":[
            ["SBER","TQBR","2026-11-23","SUR",285,100],
            ["SBER","TQBR","2026-11-21","SUR",290,0.0],
            ["SBER","TQBR","2026-11-19","SUR",293.87,100],
            ["SBER","TQBR","2026-11-20","SUR",287.74,100],
            ["SBERP","TQBR","2026-11-21","SUR",294,100]]}}"""
        val sources = QuoteSources(Http { request ->
            assertTrue(request.url.contains("/history/engines/stock/markets/shares/boards/TQBR/securities/SBER.json"))
            assertTrue(request.url.contains("from=2026-11-07"))
            assertTrue(request.url.contains("till=2026-11-21"))
            Reply(200, reply.encodeToByteArray())
        })
        val close = sources.historicalClose(sber, purchaseDay, "")!!
        assertEquals(LocalDate.parse("2026-11-20"), close.day)
        assertEquals("287.74".toBigDecimal(), close.money.amount)
    }

    @Test fun oldMoexStockRowsUseTradingBoardCurrencyWhenCurrencyIsOmitted() {
        val day = LocalDate.parse("2020-11-20")
        val reply = """{"history":{"columns":["SECID","BOARDID","TRADEDATE","CLOSE"],"data":[
            ["SBER","TQBR","2020-11-20",236.25]]}}"""
        val close = MarketParsers.moexHistoricalClose(reply, sber, day)!!
        assertEquals(Fx.RUB, close.money.currency)
        assertEquals("236.25".toBigDecimal(), close.money.amount)
    }

    @Test fun historicalBondPriceUsesThatDaysNominalAndAccruedInterest() {
        val bond = Listing("SU26238RMFS4", "ОФЗ", "", Fx.RUB, Feed.MOEX, "TQOB", Category.BOND, "bonds")
        val shape = """{"history":{"columns":["SECID","BOARDID","TRADEDATE","CURRENCYID","CLOSE","FACEVALUE","FACEUNIT","ACCINT"],"data":[
            ["SU26238RMFS4","TQOB","2026-11-20","SUR",50.624,800,"RUB",33.07]]}}"""
        val close = MarketParsers.moexHistoricalClose(shape, bond, purchaseDay)!!
        assertEquals(0, "438.062".toBigDecimal().compareTo(close.money.amount))
        assertNull(MarketParsers.moexHistoricalClose(shape.replace("\"RUB\"", "\"USD\""), bond, purchaseDay))
        assertNull(MarketParsers.moexHistoricalClose(shape.replace("33.07", "null"), bond, purchaseDay))
    }

    @Test fun aTradingDayWithMissingBondAccrualDoesNotSilentlyUseAnotherDaysPrice() {
        val bond = Listing("SU26238RMFS4", "ОФЗ", "", Fx.RUB, Feed.MOEX, "TQOB", Category.BOND, "bonds")
        val reply = """{"history":{"columns":["SECID","BOARDID","TRADEDATE","CURRENCYID","CLOSE","FACEVALUE","FACEUNIT","ACCINT","NUMTRADES"],"data":[
            ["SU26238RMFS4","TQOB","2026-11-20","SUR",50.624,800,"RUB",33.07,10],
            ["SU26238RMFS4","TQOB","2026-11-21","SUR",51.12,800,"RUB",null,12]]}}"""
        assertNull(MarketParsers.moexHistoricalClose(reply, bond, purchaseDay))
    }

    @Test fun twelveRequestsUnadjustedDailyPricesAndNeverUsesFutureTrades() {
        val reply = """{"meta":{"symbol":"AAPL","mic_code":"XNAS","currency":"USD"},"values":[
            {"datetime":"2026-11-22","close":"250"},{"datetime":"2026-11-21","close":"249.87"},
            {"datetime":"2026-11-20","close":"248"}],"status":"ok"}"""
        val client = QuoteSources(Http { request ->
            assertTrue(request.url.contains("interval=1day"))
            assertTrue(request.url.contains("adjust=none"))
            assertTrue(request.url.contains("end_date=2026-11-21T23"))
            assertEquals("apikey key", request.headers["Authorization"])
            Reply(200, reply.encodeToByteArray())
        })
        val close = client.historicalClose(aapl, purchaseDay, "key")!!
        assertEquals(purchaseDay, close.day)
        assertEquals("249.87".toBigDecimal(), close.money.amount)
        assertNull(MarketParsers.twelveHistoricalClose(reply.replace("XNAS", "XNYS"), aapl, purchaseDay))
        assertNull(MarketParsers.twelveHistoricalClose(reply.replace("2026-11-21","2026-10-21").replace("2026-11-20","2026-10-20"), aapl, purchaseDay))
    }

    @Test fun batchSavesEveryLotWithOneStampAndRejectsDifferentDatesAndDeletedRows() {
        val a = lot("a", sber)
        val b = lot("b", aapl)
        val stamp = Stamp(2, "device")
        val before = Book(portfolios = listOf(Portfolio("p", "Портфель")))
        val after = before.withSavedLots(listOf(b, a), stamp)
        assertEquals(listOf(a.copy(stamp = stamp), b.copy(stamp = stamp)), after.activeLots)
        assertEquals(after, Codec.book(Codec.encodeBook(after)))
        assertTrue(before.lots.isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            before.withSavedLots(listOf(a, b.copy(purchased = purchaseDay.minusDays(1))), stamp)
        }
        assertThrows(IllegalArgumentException::class.java) { before.withSavedLots(listOf(a, a), stamp) }
        assertThrows(IllegalArgumentException::class.java) {
            before.withSavedLots(listOf(a, b.copy(portfolioId = "other")), stamp)
        }
        val removed = after.copy(lots = listOf(a.copy(stamp = Stamp(3, "remote"), deleted = true), b))
        assertThrows(IllegalArgumentException::class.java) { removed.withSavedLots(listOf(a), Stamp(4, "local")) }
    }

    private fun lot(id: String, listing: Listing) = Lot(id, "p", listing, BigDecimal.ONE,
        Money(BigDecimal.TEN, listing.currency), BigDecimal.ZERO, purchaseDay, null)
}
