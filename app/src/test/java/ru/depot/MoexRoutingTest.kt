package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.math.BigDecimal
import java.time.LocalDate

class MoexRoutingTest {
    private val issuer = "Сбербанк"
    private val isin = "RU0009029540"
    private val direct = Listing("SBER", issuer, isin, Fx.RUB, Feed.MOEX, "TQBR", market = "shares")
    private val alias = Listing("SBER", issuer, "", Fx.RUB, Feed.TWELVE, "MISX")
    private val foreign = Listing("SBER", issuer, "", Fx.RUB, Feed.TWELVE, "XETR")

    @Test fun exactTickerWinsBeforeIssuerNameCandidatesHitRequestLimit() {
        val unrelatedRows = (1..6).joinToString(",") {
            """["SBERBOND$it","Сбербанк",null,"TQCB","stock_bonds",1]"""
        }
        val index = """{"securities":{"columns":["secid","name","isin","primary_boardid","group","is_traded"],"data":[
            $unrelatedRows, ["SBER","Сбербанк","RU0009029540","TQBR","stock_shares",1]]}}"""
        val boards = """{"boards":{"columns":["BOARDID","ENGINE","MARKET","CURRENCYID","IS_TRADED"],"data":[
            ["TQBR","stock","shares","RUB",1]]}}"""
        val sources = QuoteSources(Http { req ->
            val path = java.net.URI(req.url).path
            val response = when (path) {
                "/iss/securities.json" -> index
                "/iss/securities/SBER.json" -> boards
                else -> error("Issuer candidates should not consume the exact ticker request: $path")
            }
            Reply(200, response.encodeToByteArray())
        })
        assertEquals(listOf(direct), sources.moexLookup("sber"))
        assertEquals(direct, sources.moexEquivalent(alias))
    }

    @Test fun directMoexSearchResultReplacesOnlyItsDuplicate() {
        val mismatched = alias.copy(isin = "RU0009029557")
        val otherCurrency = alias.copy(currency = Fx.USD)
        val menu = combineListingResults(listOf(direct), listOf(alias, foreign, mismatched, otherCurrency))
        assertEquals(listOf(direct, foreign, mismatched, otherCurrency), menu)
    }

    @Test fun refreshUpgradesLegacyMoscowLotsInPlaceIncludingTheirCostBasis() {
        val original = Lot("buy", "p", alias, "5".toBigDecimal(), Money("300".toBigDecimal(), Fx.RUB),
            BigDecimal.ONE, LocalDate.parse("2026-11-20"), Money("50".toBigDecimal(), Fx.RUB),
            stamp = Stamp(3, "first"))
        val removed = original.copy(id = "removed", deleted = true, stamp = Stamp(5, "remote"))
        val unrelated = original.copy(id = "foreign", listing = foreign)
        val book = Book(lots = listOf(original, removed, unrelated))
        val upgraded = book.withResolvedMoexListings(mapOf(alias to direct, foreign to direct), "local")
        val changed = upgraded.lots.first { it.id == original.id }
        assertEquals(original.copy(listing = direct, quoteLink = QuoteLink(alias.key, Stamp(6, "local"))), changed)
        assertEquals(Stamp(7, "next"), upgraded.nextStamp("next"))
        assertEquals(removed, upgraded.lots.first { it.id == removed.id })
        assertEquals(unrelated, upgraded.lots.first { it.id == unrelated.id })
        assertEquals(upgraded, upgraded.withResolvedMoexListings(mapOf(alias to direct), "local"))
    }
}
