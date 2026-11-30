package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.io.IOException
import java.math.BigDecimal
import java.time.LocalDate

class StockSplitSourceTest {
    private val apple = Listing("AAPL", "Apple", "US0378331005", Fx.USD, Feed.TWELVE, "XNGS")
    private val gmkn = Listing("GMKN", "Норникель", "RU0007288411", Fx.RUB, Feed.MOEX, "TQBR")

    @Test fun twelveDataUsesShareCountsInTheCorrectDirectionAndVerifiesListing() {
        val from = LocalDate.of(2020, 1, 1)
        val through = LocalDate.of(2024, 1, 1)
        val body = """{"meta":{"symbol":"AAPL","mic_code":"XNGS","currency":"USD"},"splits":[
            {"date":"2014-06-09","ratio":0.142857,"from_factor":7,"to_factor":1},
            {"date":"2020-08-31","ratio":0.25,"from_factor":4,"to_factor":1},
            {"date":"2022-01-10","ratio":8,"from_factor":1,"to_factor":8},
            {"date":"2024-02-01","ratio":0.5,"from_factor":2,"to_factor":1}
        ]}"""
        val service = QuoteSources(Http { request ->
            assertTrue(request.url.startsWith("https://api.twelvedata.com/splits?symbol=AAPL&mic_code=XNGS"))
            assertTrue(request.url.contains("start_date=2020-01-01&end_date=2024-01-01"))
            assertEquals("apikey example", request.headers["Authorization"])
            Reply(200, body.encodeToByteArray())
        })
        assertEquals(listOf(terms("2020-08-31", 1, 4), terms("2022-01-10", 8, 1)),
            service.stockSplits(apple, from, through, "example"))
        assertThrows(IOException::class.java) {
            service.stockSplits(apple.copy(currency = Fx.EUR), from, through, "example")
        }
    }

    @Test fun moexSplitsAreFilteredByExactTickerAndKnownTradingIdentity() {
        val security = """{"securities":{"columns":["SECID","BOARDID","ISIN","CURRENCYID"],
            "data":[["GMKN","TQBR","RU0007288411","SUR"]]}}"""
        val splits = """{"splits":{"columns":["tradedate","secid","before","after"],"data":[
            ["2024-04-08","GMKN",1,100],["2024-04-08","FIXGMKN",1,100],
            ["2024-04-08","GMKN",1,100],["2024-07-15","VTBR",5000,1]]}}"""
        val service = QuoteSources(Http { request ->
            val body = when {
                "/boards/TQBR/securities/GMKN.json" in request.url -> security
                "/statistics/engines/stock/splits/GMKN.json" in request.url -> splits
                else -> error("Unexpected source ${request.url}")
            }
            Reply(200, body.encodeToByteArray())
        })
        val from = LocalDate.of(2024, 1, 1)
        val through = LocalDate.of(2024, 12, 31)
        assertEquals(listOf(terms("2024-04-08", 1, 100)), service.stockSplits(gmkn, from, through, ""))
        assertThrows(IOException::class.java) { service.stockSplits(gmkn.copy(isin = "RU0009029540"), from, through, "") }
    }

    @Test fun conflictingFactorsAndAnUnavailablePlanNeverBecomeSuggestions() {
        val day = LocalDate.of(2020, 8, 31)
        val bad = """{"meta":{"symbol":"AAPL","mic_code":"XNGS","currency":"USD"},"splits":[
            {"date":"2020-08-31","ratio":4,"from_factor":4,"to_factor":1}]}"""
        val error = """{"status":"error","code":403,"message":"Upgrade required"}"""
        for (response in listOf(bad, error)) {
            assertThrows(IOException::class.java) {
                QuoteSources(Http { Reply(200, response.encodeToByteArray()) }).stockSplits(apple, day, day, "abc")
            }
        }
    }

    @Test fun moexUsesUnadjustedTradePricesThroughTheSplitMonth() {
        val security = """{"securities":{"columns":["SECID","BOARDID","ISIN","CURRENCYID"],
            "data":[["GMKN","TQBR","RU0007288411","SUR"]]}}"""
        val called = mutableListOf<String>()
        val source = QuoteSources(Http { request ->
            called += request.url
            val response = when {
                "history/" in request.url && "till=2024-03-31" in request.url -> history("2024-03-29", "12300")
                "history/" in request.url && "till=2024-04-30" in request.url -> history("2024-04-30", "125")
                "iss.only=splits" in request.url -> """{"splits":{"columns":["tradedate","secid","before","after"],
                    "data":[["2024-04-08","GMKN",1,100]]}}"""
                "/candles.json" in request.url -> """{"candles":{"columns":["begin","end","close"],
                    "data":[["2024-05-01","2024-05-31",130]]}}"""
                "iss.only=securities" in request.url -> security
                else -> error("Unexpected request ${request.url}")
            }
            Reply(200, response.encodeToByteArray())
        })
        val points = source.monthlyCloses(gmkn, java.time.YearMonth.of(2024, 3), java.time.YearMonth.of(2024, 5), "")
        assertEquals(listOf("12300", "125", "130"), points.values.map { it.amount.toPlainString() })
        assertTrue(called.single { "/candles.json" in it }.contains("from=2024-05-01"))
    }

    private fun history(day: String, close: String) = """{"history":{"columns":["TRADEDATE","CLOSE","SECID","BOARDID","NUMTRADES","CURRENCYID"],
        "data":[["$day",$close,"GMKN","TQBR",100,"SUR"]]}}"""

    private fun terms(day: String, before: Int, after: Int) = SplitTerms(LocalDate.parse(day), BigDecimal(before), BigDecimal(after))
}
