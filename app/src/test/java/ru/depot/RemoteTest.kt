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
