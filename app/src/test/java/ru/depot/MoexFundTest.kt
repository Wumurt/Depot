package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.net.URI
import java.time.LocalDate

class MoexFundTest {
    private val fund = Listing("AKMM", "AKMM ETF", "RU000A104X08", Fx.RUB, Feed.MOEX, "TQBR", Category.FUND, "shares")
    private val manual = fund.copy(isin = "", feed = Feed.MANUAL, board = "", market = "")

    @Test fun findsTheAkmmFundByTickerAndIsinOnItsActiveBoard() {
        assertEquals(listOf(fund), sources().moexLookup("AKMM"))
        assertEquals(listOf(fund), sources().moexLookup("RU000A104X08"))
    }

    @Test fun indicativeNavIndexIsNotAnInvestableFund() {
        assertTrue(sources().moexLookup("AKMMA").isEmpty())
    }

    @Test fun sameFundCanMoveFromItsRetiredTradingBoard() {
        val old = fund.copy(board = "TQTF")
        val api = sources()
        assertNull(api.quote(old, ""))
        val (resolved, quote) = api.resolveMoexQuote(old)!!
        assertEquals(fund, resolved)
        assertEquals(Money("182.27".toBigDecimal(), Fx.RUB), quote.money)
    }

    @Test fun manualFundLinksByExactTickerOrIsin() {
        assertEquals(fund, sources().moexEquivalent(manual))
        assertEquals(fund, sources().moexEquivalent(manual.copy(symbol = "OLD", isin = "RU000A104X08")))
        assertEquals(fund, sources().moexEquivalent(manual.copy(category = Category.STOCK)))
    }

    @Test fun manualFundKeepsItsIdentityWhenASearchResultDisagrees() {
        assertNull(sources().moexEquivalent(manual.copy(symbol = "AKM")))
        assertNull(sources().moexEquivalent(manual.copy(isin = "RU0009029540")))
        assertNull(sources().moexEquivalent(manual.copy(currency = Fx.USD, isin = "RU000A104X08")))
        assertNull(sources().moexEquivalent(manual.copy(category = Category.BOND, isin = "RU000A104X08")))
        assertNull(sources().moexEquivalent(manual.copy(board = "XETR", isin = "RU000A104X08")))
        assertNull(sources().moexEquivalent(manual.copy(feed = Feed.TWELVE, board = "XETR", isin = "RU000A104X08")))
        assertNull(sources(ambiguousTicker = true).moexEquivalent(manual))
        assertEquals(fund, sources(ambiguousTicker = true).moexEquivalent(manual.copy(isin = fund.isin)))
    }

    @Test fun linkRequiresAQuoteWithVerifiedIdentity() {
        assertNull(sources(quoteResponse.replace("RU000A104X08", "RU0009029540")).resolveMoexQuote(manual))
        assertEquals(fund, sources().resolveMoexQuote(manual)?.first)
    }

    @Test fun quoteUsesOnlySecurityAndMarketRowsForTheRequestedTradingBoard() {
        val quote = MarketParsers.moexQuote(quoteResponse, fund)!!
        assertEquals(Money("182.27".toBigDecimal(), Fx.RUB), quote.money)
        assertEquals(LocalDate.parse("2026-11-25"), quote.day)
        assertFalse(quote.isPreviousClose)
    }

    @Test fun currentPriceMustConfirmCurrencyAndIsin() {
        assertNull(MarketParsers.moexQuote(quoteResponse.replace("SUR", "XXX"), fund))
        assertNull(MarketParsers.moexQuote(quoteResponse.replace("RU000A104X08", "RU0009029540"), fund))
    }

    private fun sources(currentQuote: String = quoteResponse, ambiguousTicker: Boolean = false) = QuoteSources(Http { request ->
        val uri = URI(request.url)
        val payload = when (uri.path) {
            "/iss/securities.json" -> searchResponse(uri.query.startsWith("q=AKMMA&"), ambiguousTicker)
            "/iss/securities/AKMM.json" -> """{"boards":{"columns":["secid","boardid","market","engine","is_traded","is_primary","currencyid"],"data":[
                ["AKMM","TQTF","shares","stock",0,0,"RUB"], ["AKMM","TQBR","shares","stock",1,1,"RUB"],
                ["AKMM","RPEY","repo","stock",1,0,"CNY"]]}}"""
            "/iss/securities/AKMMA.json" -> """{"boards":{"columns":["secid","boardid","market","engine","is_traded","is_primary","currencyid"],
                "data":[["AKMMA","INAV","index","stock",1,1,"RUB"]]}}"""
            "/iss/engines/stock/markets/shares/boards/TQTF/securities/AKMM.json" ->
                """{"securities":{"columns":["SECID","BOARDID"],"data":[]},"marketdata":{"columns":["SECID","BOARDID"],"data":[]}}"""
            "/iss/engines/stock/markets/shares/boards/TQBR/securities/AKMM.json" -> currentQuote
            else -> error("Unexpected MOEX request ${uri.path}")
        }
        Reply(200, payload.encodeToByteArray())
    })

    private fun searchResponse(navOnly: Boolean, ambiguousTicker: Boolean): String {
        val nav = """["AKMMA","iNAV Альфа Денежный рынок",null,1,"stock_index_if","stock_index","INAV",null]"""
        val traded = """["AKMM","AKMM ETF","RU000A104X08",1,"exchange_ppif","stock_ppif","TQBR","TQBR"]"""
        val rows = when {
            navOnly -> nav
            ambiguousTicker -> "$nav,$traded,${traded.replace("RU000A104X08", "RU0009029540")}"
            else -> "$nav,$traded"
        }
        return """{"securities":{"columns":["secid","shortname","isin","is_traded","type","group","primary_boardid","marketprice_boardid"],"data":[$rows]}}"""
    }

    private val quoteResponse = """{"securities":{"columns":["SECID","BOARDID","ISIN","PREVLEGALCLOSEPRICE","PREVDATE","CURRENCYID"],"data":[
        ["AKMM","TQTF","RU000A104X08",172.45,"2026-06-19","SUR"],
        ["AKMM","TQBR","RU000A104X08",182.18,"2026-11-24","SUR"]]},
        "marketdata":{"columns":["SECID","BOARDID","LAST","SYSTIME"],"data":[
        ["AKMM","TQTF",172.45,"2026-06-19 23:35:53"], ["AKMM","TQBR",182.27,"2026-11-25 23:35:53"]]}}"""
}
