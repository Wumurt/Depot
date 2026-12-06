package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*

class RemoteTest {
    private val config = CloudConfig("https://cloud.example.org/dav/user/", "user", "password", "separate long phrase")

    @Test fun cloudPutUsesAtomicCreationAndDoesNotOverwriteConcurrentWrites() {
        val server = Http { request ->
            assertEquals("https://cloud.example.org/dav/user/depot-v1.encrypted", request.url)
            assertEquals("PUT", request.method)
            assertEquals("Basic dXNlcjpwYXNzd29yZA==", request.headers["Authorization"])
            assertEquals("*", request.headers["If-None-Match"])
            assertNull(request.headers["If-Match"])
            Reply(412, byteArrayOf())
        }
        assertFalse(WebDavRemote(server, config).write(byteArrayOf(1, 2), previousTag = null))
    }

    @Test fun serverWithWeakValidatorCannotBeUsedForCloudWrites() {
        val server = Http { Reply(200, byteArrayOf(1, 2), "W/\"old\"") }
        assertThrows(java.io.IOException::class.java) { WebDavRemote(server, config).read() }
    }

    @Test fun moexLookupResolvesTheQuoteBoardBeforeFetchingItsPrice() {
        val responses = mapOf(
            "/iss/securities.json" to """{"securities":{"columns":["SECID","NAME","ISIN","PRIMARY_BOARDID","GROUP"],"data":[
                ["TEST","Тест","RU0009029540","TQBR","stock_shares"]]}}""",
            "/iss/securities/TEST.json" to """{"boards":{"columns":["BOARDID","ENGINE","MARKET","CURRENCYID","IS_TRADED"],"data":[
                ["TQBR","stock","shares","SUR",1]]}}""",
            "/iss/engines/stock/markets/shares/boards/TQBR/securities/TEST.json" to
                """{"securities":{"columns":["SECID","BOARDID","ISIN","PREVPRICE","PREVDATE","CURRENCYID"],
                    "data":[["TEST","TQBR","RU0009029540",277.21,"2026-10-01","SUR"]]},
                    "marketdata":{"columns":["SECID","BOARDID","LAST"],"data":[["TEST","TQBR",null]]}}""",
        )
        val api = QuoteSources(Http { request ->
            val path = java.net.URI(request.url).path
            Reply(200, responses.getValue(path).encodeToByteArray())
        })
        val listing = api.moexLookup("RU0009029540").single()
        assertEquals(Fx.RUB, listing.currency)
        val quote = api.quote(listing, "")!!
        assertEquals("277.21".toBigDecimal(), quote.money.amount)
        assertTrue(quote.isPreviousClose)
        assertEquals(QuoteSource.MOEX_ISS, quote.source)
        assertNull(quote.quotedAt)
    }

    @Test fun moscowPortfolioUsesOneAnonymousAlorRequestForTenStocks() {
        val symbols = listOf("LKOH", "SBER", "GAZP", "YDEX", "TATN", "T", "NVTK", "GMKN", "OZON", "X5")
        val listings = symbols.map(::rubleStock)
        val requests = mutableListOf<Request>()
        val api = QuoteSources(Http { request ->
            requests += request
            val rows = symbols.joinToString(",") { symbol ->
                """{"symbol":"$symbol","exchange":"MOEX","last_price":283.02,"last_price_timestamp":1796485668}"""
            }
            Reply(200, "[$rows]".encodeToByteArray())
        })
        val result = api.moexQuotes(listings, java.time.LocalDate.parse("2026-12-01")).prices
        assertEquals(listings.toSet(), result.keys)
        assertEquals(1, requests.size)
        val request = requests.single()
        assertTrue(request.headers.isEmpty())
        val uri = java.net.URI(request.url)
        assertEquals("api.alor.ru", uri.host)
        assertEquals("/md/v2/Securities/" + symbols.joinToString(",") { "MOEX:$it" } + "/quotes", uri.path)
        val quote = result.getValue(listings.first())
        assertEquals(Money("283.02".toBigDecimal(), Fx.RUB), quote.money)
        assertEquals(QuoteSource.ALOR, quote.source)
        assertEquals(java.time.Instant.ofEpochSecond(1796485668), quote.quotedAt)
    }

    @Test fun issBatchReceivesOnlyMissingListingsAndKeepsTheirBoardAndCurrency() {
        val sber = rubleStock("SBER")
        val gazp = rubleStock("GAZP")
        val lkoh = rubleStock("LKOH")
        val requests = mutableListOf<java.net.URI>()
        val api = QuoteSources(Http { request ->
            val uri = java.net.URI(request.url)
            requests += uri
            val body = if (uri.host == "api.alor.ru") {
                """[{"symbol":"SBER","exchange":"MOEX","last_price":283.02,"last_price_timestamp":1796485668},
                    {"symbol":"GAZP","exchange":"SPBX","last_price":90,"last_price_timestamp":1796485668}]"""
            } else {
                """{"securities":{"columns":["SECID","BOARDID","CURRENCYID","PREVPRICE","PREVDATE"],
                    "data":[["GAZP","TQBR","SUR",120.4,"2026-12-04"],["LKOH","TQBR","USD",55,"2026-12-04"]]},
                    "marketdata":{"columns":["SECID","BOARDID","LAST","TRADEDATE"],
                    "data":[["GAZP","TQBR",122.55,"2026-12-05"],["LKOH","TQBR",56,"2026-12-05"]]}}"""
            }
            Reply(200, body.encodeToByteArray())
        })
        val result = api.moexQuotes(listOf(sber, gazp, lkoh), java.time.LocalDate.parse("2026-12-01")).prices
        assertEquals(listOf("api.alor.ru", "iss.moex.com"), requests.map { it.host })
        assertEquals("/iss/engines/stock/markets/shares/boards/TQBR/securities.json", requests.last().path)
        assertTrue(requests.last().query.contains("securities=GAZP,LKOH"))
        assertEquals(Money("122.55".toBigDecimal(), Fx.RUB), result.getValue(gazp).money)
        assertEquals(setOf(sber, gazp), result.keys)
    }

    @Test fun alorRateLimitDoesNotBlockIssOrUseAnUnverifiedCurrency() {
        val sber = rubleStock("SBER")
        val fund = Listing("AKMM", "AKMM", "RU000A104X08", Fx.USD, Feed.MOEX, "TQTD", Category.FUND, "shares")
        val requests = mutableListOf<java.net.URI>()
        val api = QuoteSources(Http { request ->
            val uri = java.net.URI(request.url)
            requests += uri
            Reply(if (uri.host == "api.alor.ru") 429 else 503, byteArrayOf())
        })
        val result = api.moexQuotes(listOf(sber, fund), java.time.LocalDate.parse("2026-12-01"))
        assertTrue(result.prices.isEmpty())
        assertTrue(result.lookupCandidates.isEmpty())
        assertFalse(requests.first().path.contains("AKMM"))
        assertEquals(listOf("api.alor.ru", "iss.moex.com", "iss.moex.com"), requests.map { it.host })
    }

    @Test fun lookupAndLinkUseAlorWhenIssIsUnreachable() {
        val listing = Listing("AKMM", "AKMM", "RU000A104X08", Fx.RUB, category = Category.FUND)
        val api = QuoteSources(Http { request ->
            val uri = java.net.URI(request.url)
            if (uri.host == "iss.moex.com") return@Http Reply(503, byteArrayOf())
            val data = when (uri.path) {
                "/md/v2/Securities" -> {
                    assertTrue(uri.query.contains("query=RU000A104X08"))
                    """[
                        {"symbol":"AKMM","exchange":"SPBX","market":"SPBX","type":"MF","currency":"RUB","ISIN":"RU000A104X08","board":"SPBX","primaryBoard":"SPBX"},
                        {"symbol":"AKMM","exchange":"MOEX","market":"FOND","type":"MF","currency":"RUB","ISIN":"RU000A104X08","board":"TQBR","primaryBoard":"TQBR"}
                    ]"""
                }
                "/md/v2/Securities/MOEX:AKMM/quotes" ->
                    """[{"symbol":"AKMM","exchange":"MOEX","last_price":183.04,"last_price_timestamp":1796485659}]"""
                else -> throw AssertionError("Unexpected path: ${uri.path}")
            }
            Reply(200, data.encodeToByteArray())
        })
        val (resolved, quote) = api.resolveMoexQuote(listing)!!
        assertEquals(listing.copy(feed = Feed.MOEX, board = "TQBR", market = "shares"), resolved)
        assertEquals(Money("183.04".toBigDecimal(), Fx.RUB), quote.money)
    }

    private fun rubleStock(symbol: String) = Listing(symbol, symbol, "", Fx.RUB, Feed.MOEX, "TQBR", market = "shares")

    @Test fun twelveDataUsesTheTimestampOfTheLatestQuoteInsteadOfTheBarOpening() {
        val listing = Listing("AAPL", "Apple", "", Fx.USD, Feed.TWELVE, "XNGS")
        val sources = QuoteSources(Http {
            Reply(200, """{"symbol":"AAPL","mic_code":"XNGS","currency":"USD","datetime":"2026-12-04",
                "timestamp":1796394600,"last_quote_at":1796417400,"close":245.5}""".encodeToByteArray())
        })
        val quote = sources.quote(listing, "personal")!!
        assertEquals(QuoteSource.TWELVE_DATA, quote.source)
        assertEquals(java.time.Instant.ofEpochSecond(1796417400), quote.quotedAt)
    }

    @Test fun foreignIsinQueriesTheExactIdentifierAndRejectsAnExplicitMismatch() {
        val api = QuoteSources(Http { request ->
            assertEquals("api.twelvedata.com", java.net.URI(request.url).host)
            assertEquals("apikey demo-key", request.headers["Authorization"])
            assertTrue(request.url.contains("symbol=US0378331005"))
            Reply(200, """
                {"data":[
                    {"symbol":"AAPL","instrument_name":"Apple","instrument_type":"Common Stock","currency":"USD","mic_code":"XNAS"},
                    {"symbol":"AAPL","instrument_name":"Wrong ISIN","isin":"US5949181045","instrument_type":"Common Stock","currency":"USD","mic_code":"XNYS"}
                ]}
            """.trimIndent().encodeToByteArray())
        })
        val listing = api.globalLookup("US0378331005", "demo-key").single()
        assertEquals("XNAS", listing.board)
        assertEquals("US0378331005", listing.isin)
    }
}
