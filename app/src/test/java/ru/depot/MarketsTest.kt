package ru.depot

import org.junit.Assert.*
import org.junit.Test
import ru.depot.core.*
import java.time.LocalDate

class MarketsTest {
    @Test fun bankOfRussiaRatesDivideByNominalAndParseDecimalCommas() {
        val rates = MarketParsers.rates("""
            <ValCurs Date="28.03.2026">
              <Valute><CharCode>USD</CharCode><Nominal>1</Nominal><Value>90,25</Value></Valute>
              <Valute><CharCode>JPY</CharCode><Nominal>100</Nominal><Value>64,70</Value></Valute>
            </ValCurs>
        """.trimIndent().encodeToByteArray())
        assertEquals(LocalDate.parse("2026-03-28"), rates.day)
        assertEquals(0, "0.647".toBigDecimal().compareTo(rates.rubles.getValue(Fx.JPY)))
    }

    @Test fun moexSearchKeepsOnlyTheRequestedIsinAndItsOwnListing() {
        val response = """{"securities":{"columns":["secid","name","isin","primary_boardid","marketprice_boardid","group","is_traded"],"data":[
          ["SBER","Сбер","RU0009029540","TQBR","TQBR","stock_shares",1],
          ["SBERP","Сбер-п","RU0009029557","TQBR","TQBR","stock_shares",1]]}}"""
        val hit = MarketParsers.moexSearch(response, "RU0009029540").single()
        assertEquals("SBER", hit.symbol)
        assertEquals("TQBR", hit.board)
    }

    @Test fun moexBondsPriceTheRemainingFaceValueAndIncludeAccruedInterest() {
        val listing = Listing("SU123", "ОФЗ", "", Fx.RUB, Feed.MOEX, "TQOB", Category.BOND)
        val reply = """{"securities":{"columns":["SECID","BOARDID","CURRENCYID","PREVPRICE","FACEVALUE","ACCRUEDINT","FACEUNIT","PREVDATE"],
            "data":[["SU123","TQOB","SUR",95,800,11.55,"SUR","2026-03-26"]]},
            "marketdata":{"columns":["SECID","BOARDID","LAST","SYSTIME"],"data":[["SU123","TQOB",98.5,"2026-03-27 13:00:01"]]}}"""
        val quote = MarketParsers.moexQuote(reply, listing)!!
        assertEquals(0, "799.55".toBigDecimal().compareTo(quote.money.amount))
        assertEquals(LocalDate.parse("2026-03-27"), quote.day)
    }

    @Test fun twelveDataPenceUsePoundsAndMismatchedCurrencyIsRejected() {
        val listing = Listing("VOD", "Vodafone", "GB00BH4HKS39", Fx.GBP, Feed.TWELVE, "XLON", Category.STOCK)
        val reply = """{"symbol":"VOD","currency":"GBX","mic_code":"XLON","close":"106.31","datetime":"2026-03-27"}"""
        assertEquals(0, "1.0631".toBigDecimal().compareTo(MarketParsers.twelveQuote(reply, listing)!!.money.amount))
        val pounds = MarketParsers.twelveQuote(reply.replace("GBX", "GBP"), listing)!!
        assertEquals(0, "106.31".toBigDecimal().compareTo(pounds.money.amount))
        assertNull(MarketParsers.twelveQuote(reply.replace("GBX", "USD"), listing))
        assertNull(MarketParsers.twelveQuote(reply.replace("XLON", "XNYS"), listing))
    }
}
