package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.net.URI
import java.time.LocalDate
import java.time.YearMonth

class TiingoTest {
    private val aapl = Listing("AAPL", "Apple", "US0378331005", Fx.USD, Feed.TWELVE, "XNGS")
    private val day = LocalDate.parse("2026-10-30")

    @Test fun usPortfolioUsesOneRequestWithoutSendingTokenInTheUrl() {
        val symbols = listOf("AAPL", "NVDA", "MSFT", "AMZN", "GOOGL", "AVGO", "META", "GOOG", "LLY", "TSLA")
        val stocks = symbols.map { aapl.copy(symbol = it, isin = "") }
        val foreign = aapl.copy(board = "XETR")
        val requests = mutableListOf<Request>()
        val source = TiingoMarket(Http { request ->
            requests += request
            val rows = symbols.joinToString(",") {
                """{"ticker":"$it","tngoLast":120.5,"last":null,"timestamp":"2026-10-31T00:15:00Z"}"""
            }
            Reply(200, "[$rows]".encodeToByteArray())
        }, "personal")
        val prices = source.quotes(stocks + foreign)
        assertEquals(stocks.toSet(), prices.keys)
        assertEquals(Quote(Money("120.5".toBigDecimal(), Fx.USD), day, source = QuoteSource.TIINGO,
            quotedAt = java.time.Instant.parse("2026-10-31T00:15:00Z")), prices.getValue(stocks.first()))
        val request = requests.single()
        assertEquals("api.tiingo.com", URI(request.url).host)
        assertEquals("/iex/" + symbols.joinToString(","), URI(request.url).path)
        assertFalse(request.url.contains("personal"))
        assertEquals("Token personal", request.headers["Authorization"])
    }

    @Test fun historyUsesRawClosingPricesAndUsesLastTradeOnOrBeforePurchaseDay() {
        val source = TiingoMarket(Http { request ->
            val uri = URI(request.url)
            assertEquals("/tiingo/daily/AAPL/prices", uri.path)
            assertTrue(uri.query.contains("endDate=2026-10-30") || uri.query.contains("endDate=2026-10-31"))
            Reply(200, """[
                {"date":"2026-10-15T00:00:00Z","close":190,"adjClose":90,"splitFactor":1},
                {"date":"2026-10-30T00:00:00Z","close":110,"adjClose":105,"splitFactor":2},
                {"date":"2026-11-02T00:00:00Z","close":140,"adjClose":140,"splitFactor":1}
            ]""".encodeToByteArray())
        }, "personal")
        assertEquals(Money("110".toBigDecimal(), Fx.USD), source.historicalClose(aapl, day)?.money)
        val october = YearMonth.parse("2026-10")
        assertEquals(mapOf(october to Money("110".toBigDecimal(), Fx.USD)),
            source.monthlyCloses(aapl, october, october))
        assertEquals(listOf(SplitTerms(day, "1".toBigDecimal(), "2".toBigDecimal())),
            source.splits(aapl, day.minusDays(14), day))
    }

    @Test fun tickerLookupUsesExchangeMetadataAndCannotSubstituteUnrelatedInstrument() {
        val source = TiingoMarket(Http { request ->
            val path = URI(request.url).path
            if (path.endsWith("AAPL")) Reply(200, """
                {"ticker":"AAPL","name":"Apple Inc.","exchangeCode":"NASDAQ","startDate":"1980-12-12","endDate":"2026-10-30"}
            """.trimIndent().encodeToByteArray()) else Reply(404, byteArrayOf())
        }, "personal")
        val result = source.lookup("aapl").single()
        assertEquals("AAPL", result.symbol)
        assertEquals("XNAS", result.board)
        assertEquals(Fx.USD, result.currency)
        assertTrue(source.lookup(aapl.isin).isEmpty())
    }

    @Test fun ambiguousTickerIsExcludedFromBatch() {
        val differentUsListing = aapl.copy(board = "XNYS", isin = "")
        val source = TiingoMarket(Http { throw AssertionError("An ambiguous ticker must not be requested") }, "personal")
        assertTrue(source.quotes(listOf(aapl, differentUsListing)).isEmpty())
    }

    @Test fun booksWithUsListingsRoundTripAndMatchTheSameNasdaqInstrument() {
        val tiingoListing = aapl.copy(feed = Feed.TIINGO, board = "XNAS", isin = "")
        val book = Book(
            portfolios = listOf(Portfolio("p", "Portfolio")),
            lots = listOf(Lot("id", "p", aapl, "1".toBigDecimal(), null, "0".toBigDecimal(), day, null),
                Lot("new", "p", tiingoListing, "1".toBigDecimal(), null, "0".toBigDecimal(), day, null)),
        )
        val encoded = Codec.encodeBook(book)
        assertEquals(13, org.json.JSONObject(encoded.decodeToString()).getInt("version"))
        assertEquals(book, Codec.book(encoded))
        assertEquals(book.instrumentKey("p", aapl), book.instrumentKey("p", tiingoListing))
    }

    @Test fun apiFailureStopsRemainingBatches() {
        var requests = 0
        val source = TiingoMarket(Http {
            requests++
            Reply(429, byteArrayOf())
        }, "personal")
        val stocks = (1..40).map { aapl.copy(symbol = "T$it", isin = "") }
        assertTrue(source.quotes(stocks).isEmpty())
        assertEquals(1, requests)
    }
}
