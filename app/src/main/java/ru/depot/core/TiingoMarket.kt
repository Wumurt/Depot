package ru.depot.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

private val usListingBoards = setOf("XNAS", "XNGS", "XNMS", "XNCM", "XNYS", "ARCX", "XASE", "BATS", "IEXG")
private val tiingoTicker = Regex("[A-Z][A-Z0-9]{0,9}(-[A-Z0-9]{1,5})?")
private val newYork = ZoneId.of("America/New_York")

internal fun Listing.usTicker() = symbol.uppercase(Locale.ROOT).replace('.', '-')

internal val Listing.canUseTiingo: Boolean
    get() = feed in setOf(Feed.TIINGO, Feed.TWELVE) && currency == Fx.USD &&
        board.uppercase(Locale.ROOT) in usListingBoards &&
        category in setOf(Category.STOCK, Category.FUND, Category.SECURITY) && tiingoTicker.matches(usTicker())

internal fun Listing.usListingBoard() = when (val mic = board.uppercase(Locale.ROOT)) {
    "XNGS", "XNMS", "XNCM" -> "XNAS"
    else -> mic
}

internal class TiingoMarket(private val http: Http, private val token: String) {
    val configured get() = token.isNotBlank()

    fun lookup(query: String): List<Listing> {
        val ticker = query.trim().uppercase(Locale.ROOT).replace('.', '-')
        if (!configured || !tiingoTicker.matches(ticker)) return emptyList()
        val reply = request("/tiingo/daily/$ticker")
        if (reply.code == 404) return emptyList()
        val row = JSONObject(reply.data())
        if (!row.optString("ticker").equals(ticker, ignoreCase = true)) return emptyList()
        val board = when (val exchange = row.optString("exchangeCode").uppercase(Locale.ROOT).trim()) {
            "NASDAQ", "NASDAQ GLOBAL SELECT", "NASDAQ GLOBAL MARKET", "NASDAQ CAPITAL MARKET" -> "XNAS"
            "NYSE" -> "XNYS"
            "NYSE ARCA", "NYSEARCA", "AMEX ARCA", "ARCA" -> "ARCX"
            "NYSE AMERICAN", "NYSE MKT", "AMEX" -> "XASE"
            "CBOE BZX" -> "BATS"
            in usListingBoards -> exchange
            else -> return emptyList()
        }
        val currency = row.optString("priceCurrency").ifBlank { row.optString("currency") }
        if (currency.isNotBlank() && !currency.equals("USD", ignoreCase = true)) return emptyList()
        val category = when (row.optString("assetType").uppercase(Locale.ROOT)) {
            "ETF", "ETP", "FUND" -> Category.FUND
            else -> Category.STOCK
        }
        return listOf(Listing(ticker, row.optString("name").ifBlank { ticker }, "", Fx.USD, Feed.TIINGO, board, category))
    }

    fun quotes(listings: List<Listing>): Map<Listing, Quote> {
        if (!configured) return emptyMap()
        val tickers = listings.filter(Listing::canUseTiingo).groupBy(Listing::usTicker)
            .filterValues { sameSymbol ->
                sameSymbol.map(Listing::usListingBoard).distinct().size == 1 &&
                    sameSymbol.map { it.isin.uppercase(Locale.ROOT) }.filter(String::isNotEmpty).distinct().size <= 1
            }
        return buildMap {
            for (batch in tickers.keys.chunked(30)) {
                val rows = try {
                    JSONArray(request("/iex/${batch.joinToString(",")}").data()).objects()
                } catch (_: IOException) {
                    break
                } catch (_: JSONException) {
                    break
                }
                val prices = rows.groupBy { it.optString("ticker").uppercase(Locale.ROOT) }
                for (symbol in batch) {
                    val row = prices[symbol]?.singleOrNull() ?: continue
                    val price = row.optString("tngoLast").toBigDecimalOrNull()?.asUsdPrice() ?: continue
                    val instant = runCatching { Instant.parse(row.optString("timestamp")) }.getOrNull() ?: continue
                    val day = instant.atZone(newYork).toLocalDate()
                    for (listing in tickers.getValue(symbol)) put(listing, Quote(price, day, source = QuoteSource.TIINGO, quotedAt = instant))
                }
            }
        }
    }

    fun historicalClose(listing: Listing, day: LocalDate): Quote? =
        history(listing, day.minusDays(purchaseHistoryDays), day)
            .mapNotNull { bar -> bar.close?.let { Quote(it, bar.day) } }.maxByOrNull(Quote::day)

    fun dailyCloses(listing: Listing, first: LocalDate, last: LocalDate, asOf: Instant): List<Quote> {
        val closed = minOf(last, asOf.atZone(newYork).toLocalDate().minusDays(1))
        return history(listing, first, closed).mapNotNull { bar -> bar.close?.let { Quote(it, bar.day) } }
    }

    fun intradayCloses(listing: Listing, first: Instant, last: Instant): List<Quote> {
        if (!configured || !listing.canUseTiingo || first >= last) return emptyList()
        val start = first.atZone(newYork).toLocalDate()
        val end = last.atZone(newYork).toLocalDate()
        val reply = request("/iex/${listing.usTicker()}/prices?startDate=$start&endDate=$end&resampleFreq=5min")
        return JSONArray(reply.data()).objects().mapNotNull { row ->
            val timestamp = runCatching { Instant.parse(row.optString("date")) }.getOrNull() ?: return@mapNotNull null
            val endOfBar = timestamp.plusSeconds(5 * 60)
            if (endOfBar !in first..last) return@mapNotNull null
            val close = row.optString("close").toBigDecimalOrNull()?.asUsdPrice() ?: return@mapNotNull null
            Quote(close, timestamp.atZone(newYork).toLocalDate(), quotedAt = endOfBar)
        }
    }

    fun monthlyCloses(listing: Listing, first: YearMonth, last: YearMonth): Map<YearMonth, Money> =
        history(listing, first.atDay(1), last.atEndOfMonth()).sortedBy(Day::day)
            .mapNotNull { bar -> bar.close?.let { YearMonth.from(bar.day) to it } }.toMap()

    fun splits(listing: Listing, first: LocalDate, last: LocalDate): List<SplitTerms> =
        history(listing, first, last).mapNotNull { bar ->
            val ratio = bar.splitFactor?.stripTrailingZeros() ?: return@mapNotNull null
            if (ratio.compareTo(BigDecimal.ONE) == 0) return@mapNotNull null
            if (ratio.signum() <= 0 || ratio.scale() > 8) throw IOException("Tiingo вернул неточное соотношение сплита")
            val before = BigDecimal.TEN.pow(maxOf(0, ratio.scale()))
            val after = ratio.multiply(before).setScale(0)
            val divisor = before.toBigIntegerExact().gcd(after.toBigIntegerExact()).toBigDecimal()
            SplitTerms(bar.day, before.divide(divisor), after.divide(divisor))
        }.distinct().sortedBy(SplitTerms::date)

    private data class Day(val day: LocalDate, val close: Money?, val splitFactor: BigDecimal?)

    private fun history(listing: Listing, first: LocalDate, last: LocalDate): List<Day> {
        if (!configured || !listing.canUseTiingo || first > last) return emptyList()
        val reply = request("/tiingo/daily/${listing.usTicker()}/prices?startDate=$first&endDate=$last")
        return JSONArray(reply.data()).objects().mapNotNull { row ->
            val day = runCatching { LocalDate.parse(row.optString("date").take(10)) }.getOrNull()
                ?.takeIf { it in first..last } ?: return@mapNotNull null
            Day(day, row.optString("close").toBigDecimalOrNull()?.asUsdPrice(), row.optString("splitFactor").toBigDecimalOrNull())
        }
    }

    private fun BigDecimal.asUsdPrice(): Money? =
        takeIf { it.signum() > 0 && it.precision() <= 32 && it.scale() in -16..24 }?.let { Money(it, Fx.USD) }

    private fun JSONArray.objects() = (0 until length()).mapNotNull(::optJSONObject)
    private fun request(path: String) = http.exchange(Request("https://api.tiingo.com$path", headers = mapOf("Authorization" to "Token $token")))
    private fun Reply.data(): String {
        if (code !in 200..299) throw IOException("Tiingo ответил HTTP $code")
        return body.decodeToString()
    }
}
