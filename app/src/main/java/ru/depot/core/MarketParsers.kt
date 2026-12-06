package ru.depot.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.IOException
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZoneId
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader

data class MoexHit(
    val symbol: String, val name: String, val isin: String, val board: String, val category: Category
)

internal const val purchaseHistoryDays = 14L

internal val Listing.canLookUpMoex: Boolean
    get() = feed == Feed.MOEX || isMoexAlias ||
        feed == Feed.MANUAL && category != Category.CRYPTO && (currency == Fx.RUB || isin.startsWith("RU", ignoreCase = true))

internal fun Listing.canResolveToMoex(candidate: Listing): Boolean {
    if (!canLookUpMoex || candidate.feed != Feed.MOEX || candidate.board.isBlank() || currency != candidate.currency) return false
    if (isMoexAlias) return matchesMoex(candidate)
    val sameInstrument = if (isin.isBlank()) symbol.equals(candidate.symbol, ignoreCase = true)
        else isin.equals(candidate.isin, ignoreCase = true)
    if (!sameInstrument) return false
    if (feed == Feed.MOEX) return category == candidate.category
    if (board.isNotBlank() && !board.equals(candidate.board, ignoreCase = true)) return false
    if (market.isNotBlank() && !market.equals(candidate.market, ignoreCase = true)) return false
    // Manual records default to STOCK even when the exact instrument is an exchange-traded fund.
    return category == candidate.category || category == Category.STOCK && candidate.category == Category.FUND
}

object MarketParsers {
    fun rates(bytes: ByteArray): Rates {
        val ascii = bytes.toString(Charsets.ISO_8859_1)
        require(!ascii.contains("<!DOCTYPE", ignoreCase = true) && !ascii.contains("<!ENTITY", ignoreCase = true))
        require(!bytes.contains(0.toByte()))
        val factory = DocumentBuilderFactory.newInstance().apply { isExpandEntityReferences = false }
        val document = factory.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> InputSource(StringReader("")) }
        }.parse(ByteArrayInputStream(bytes))
        val root = document.documentElement
        require(root.tagName == "ValCurs")
        val day = LocalDate.parse(root.getAttribute("Date"), DateTimeFormatter.ofPattern("dd.MM.uuuu"))
        val nodes = root.getElementsByTagName("Valute")
        val values = buildMap {
            for (index in 0 until nodes.length) {
                val row = nodes.item(index) as Element
                fun text(tag: String) = row.getElementsByTagName(tag).item(0)?.textContent?.trim().orEmpty()
                val currency = Fx.parse(text("CharCode")) ?: continue
                val nominal = text("Nominal").decimal() ?: continue
                val value = text("Value").decimal() ?: continue
                if (nominal.signum() > 0 && value.signum() > 0) put(currency, value.divide(nominal, precision))
            }
        }
        require(values.isNotEmpty())
        return Rates(day, values)
    }

    fun moexSearch(response: String, query: String): List<MoexHit> {
        val byIsin = validIsin(query)
        return JSONObject(response).table("securities").mapNotNull { data ->
            if (data["IS_TRADED"] == "0") return@mapNotNull null
            val symbol = data["SECID"] ?: return@mapNotNull null
            val isin = data["ISIN"].orEmpty().takeIf(::validIsin).orEmpty()
            if (byIsin && !isin.equals(query.trim(), true)) return@mapNotNull null
            val board = data["PRIMARY_BOARDID"] ?: data["MARKETPRICE_BOARDID"] ?: return@mapNotNull null
            val group = data["GROUP"].orEmpty().lowercase(Locale.ROOT)
            val category = when {
                group.startsWith("stock_index") -> return@mapNotNull null
                "bond" in group -> Category.BOND
                listOf("etf", "fund", "pif").any { it in group } -> Category.FUND
                "share" in group || "dr" in group -> Category.STOCK
                group.startsWith("stock_") -> Category.SECURITY
                else -> return@mapNotNull null
            }
            MoexHit(symbol, data["SHORTNAME"] ?: data["NAME"] ?: symbol, isin, board, category)
        }.distinct()
    }

    fun moexListing(response: String, hit: MoexHit): Listing? {
        val boards = JSONObject(response).table("boards").filter { it["ENGINE"] == "stock" && it["IS_TRADED"] != "0" }
        val board = boards.firstOrNull { it["BOARDID"] == hit.board }
            ?: boards.firstOrNull { it["IS_PRIMARY"] == "1" } ?: return null
        val boardId = board["BOARDID"] ?: return null
        val currency = board["CURRENCYID"]?.let(Fx::parse) ?: return null
        return Listing(hit.symbol, hit.name, hit.isin, currency, Feed.MOEX, boardId, hit.category, market = board["MARKET"].orEmpty())
    }

    internal fun alorListings(response: String, query: String): List<Listing> {
        val rows = JSONArray(response)
        val byIsin = validIsin(query)
        val candidates = (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            if (row.optString("exchange") != "MOEX" || row.optString("market") != "FOND") return@mapNotNull null
            val board = row.optString("board")
            if (board !in setOf("TQBR", "TQTF", "TQIF") || row.optString("primaryBoard") != board) return@mapNotNull null
            val currency = Fx.parse(row.optString("currency"))
            if (currency != Fx.RUB) return@mapNotNull null
            val symbol = row.optString("symbol").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val isin = row.optString("ISIN").takeIf(::validIsin).orEmpty()
            if (byIsin && !isin.equals(query, true)) return@mapNotNull null
            val category = when (row.optString("type")) {
                "CS", "PS", "DR" -> Category.STOCK.takeIf { board == "TQBR" }
                "MF", "ETF" -> Category.FUND
                else -> null
            } ?: return@mapNotNull null
            val name = row.optString("description").ifBlank { row.optString("shortName").ifBlank { symbol } }
            Listing(symbol, name, isin, currency, Feed.MOEX, board, category, market = "shares")
        }.distinctBy(Listing::key)
        return candidates.filter { it.symbol.equals(query, true) }.ifEmpty { candidates }.take(6)
    }

    internal fun alorQuotes(response: String, listings: List<Listing>): Map<Listing, Quote> {
        val rows = JSONArray(response)
        val bySymbol = (0 until rows.length()).mapNotNull(rows::optJSONObject)
            .filter { it.optString("exchange") == "MOEX" }.groupBy { it.optString("symbol") }
        val moscow = ZoneId.of("Europe/Moscow")
        return buildMap {
            for (listing in listings) {
                val row = bySymbol[listing.symbol]?.singleOrNull() ?: continue
                val price = row.optString("last_price").decimal() ?: continue
                val timestamp = row.optLong("last_price_timestamp").takeIf { it in 1..253402300799 } ?: continue
                val instant = Instant.ofEpochSecond(timestamp)
                val day = instant.atZone(moscow).toLocalDate()
                price.asHistoricalQuote(listing.currency, day)?.let {
                    put(listing, it.copy(source = QuoteSource.ALOR, quotedAt = instant))
                }
            }
        }
    }

    fun moexQuote(response: String, listing: Listing): Quote? = moexQuotes(response, listOf(listing))[listing]

    internal fun moexQuotes(response: String, listings: List<Listing>): Map<Listing, Quote> {
        val obj = JSONObject(response)
        val securities = obj.table("securities").groupBy { it["SECID"]?.uppercase(Locale.ROOT) }
        val marketData = obj.table("marketdata").groupBy { it["SECID"]?.uppercase(Locale.ROOT) }
        return buildMap {
            for (listing in listings) {
                val symbol = listing.symbol.uppercase(Locale.ROOT)
                val info = securities[symbol].orEmpty().findMoexSecurity(listing) ?: continue
                val data = marketData[symbol].orEmpty().singleOrNull { it.matchesMoexRoute(listing) }.orEmpty()
                moexQuote(info, data, listing)?.let { put(listing, it) }
            }
        }
    }

    private fun moexQuote(info: Map<String, String>, data: Map<String, String>, listing: Listing): Quote? {
        val price = data["LAST"]?.decimal()?.takeIf { it.signum() > 0 }
        val liveDay = (data["TRADEDATE"] ?: data["SYSTIME"]).asDay()
        val live = price != null && liveDay != null
        val amount = if (live) price else
            (info["PREVLEGALCLOSEPRICE"]?.decimal() ?: info["PREVPRICE"]?.decimal())?.takeIf { it.signum() > 0 }
        val day = if (live) liveDay else info["PREVDATE"].asDay()
        if (day == null || amount == null) return null
        val monetary = if (listing.category == Category.BOND) {
            val face = info["FACEVALUE"]?.decimal()?.takeIf { it.signum() > 0 } ?: return null
            val faceUnit = info["FACEUNIT"]?.let(Fx::parse) ?: return null
            if (faceUnit != listing.currency) return null
            amount.movePointLeft(2).multiply(face).add(info["ACCRUEDINT"]?.decimal() ?: BigDecimal.ZERO)
        } else amount
        return monetary.asHistoricalQuote(listing.currency, day)
            ?.copy(isPreviousClose = !live, source = QuoteSource.MOEX_ISS)
    }

    internal fun matchesMoexSecurity(response: String, listing: Listing): Boolean =
        JSONObject(response).moexSecurity(listing) != null

    internal fun moexSplits(response: String, listing: Listing, from: LocalDate, through: LocalDate): List<SplitTerms> {
        val payload = JSONObject(response)
        if (payload.optJSONObject("splits")?.optJSONArray("data") == null) throw IOException("Мосбиржа не вернула список сплитов")
        val events = payload.table("splits").mapNotNull { row ->
            if (!listing.symbol.equals(row["SECID"], true)) return@mapNotNull null
            val date = row["TRADEDATE"].asDay() ?: throw IOException("Мосбиржа вернула сплит без даты")
            if (date !in from..through) null else splitTerms(date, row["BEFORE"], row["AFTER"])
        }
        return events.distinctSplits()
    }

    internal fun twelveSplits(response: String, listing: Listing, from: LocalDate, through: LocalDate): List<SplitTerms> {
        val payload = JSONObject(response)
        if (payload.optString("status") == "error") throw IOException("Twelve Data отклонил запрос сплитов. Проверьте ключ и тариф.")
        val meta = payload.optJSONObject("meta") ?: throw IOException("Twelve Data не вернул данные о бумаге")
        if (!meta.optString("symbol").equals(listing.symbol, true) || !meta.optString("mic_code").equals(listing.board, true) ||
            Fx.parse(meta.optString("currency")) != listing.currency ||
            meta.optString("isin").let { it.isNotBlank() && listing.isin.isNotBlank() && !it.equals(listing.isin, true) }) {
            throw IOException("Twelve Data вернул сплиты для другой бумаги")
        }
        val rows = payload.optJSONArray("splits") ?: throw IOException("Twelve Data не вернул список сплитов")
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.getJSONObject(index)
            val date = row.optString("date").asDay() ?: throw IOException("Twelve Data вернул сплит без даты")
            if (date !in from..through) return@mapNotNull null
            // The provider's factors describe the price conversion. Share counts move in the opposite direction.
            val terms = splitTerms(date, row.optString("to_factor"), row.optString("from_factor"))
            val ratio = row.optString("ratio").decimal()?.takeIf { it.signum() > 0 }
                ?: throw IOException("Twelve Data не вернул коэффициент сплита")
            if ((ratio * terms.after - terms.before).abs() > terms.before.movePointLeft(4)) {
                throw IOException("Коэффициенты сплита Twelve Data не совпадают")
            }
            terms
        }.distinctSplits()
    }

    private fun splitTerms(date: LocalDate, before: String?, after: String?): SplitTerms = try {
        SplitTerms(date, requireNotNull(before?.decimal()).setScale(0), requireNotNull(after?.decimal()).setScale(0))
    } catch (_: IllegalArgumentException) {
        throw IOException("Источник вернул неверное соотношение сплита")
    } catch (_: ArithmeticException) {
        throw IOException("Источник вернул дробное соотношение сплита")
    }

    private fun List<SplitTerms>.distinctSplits() = groupBy(SplitTerms::date).values.map { events ->
        events.distinct().singleOrNull() ?: throw IOException("Источник вернул разные сплиты на одну дату")
    }.sortedBy(SplitTerms::date)

    private fun JSONObject.moexSecurity(listing: Listing): Map<String, String>? =
        table("securities").findMoexSecurity(listing)

    private fun List<Map<String, String>>.findMoexSecurity(listing: Listing): Map<String, String>? =
        singleOrNull { it.matchesMoexRoute(listing) }?.takeIf { row ->
            row["CURRENCYID"]?.let(Fx::parse) == listing.currency &&
                (listing.isin.isBlank() || listing.isin.equals(row["ISIN"], ignoreCase = true))
        }

    private fun Map<String, String>.matchesMoexRoute(listing: Listing): Boolean =
        listing.symbol.equals(this["SECID"], ignoreCase = true) && listing.board.equals(this["BOARDID"], ignoreCase = true)

    internal fun moexMonthlyCloses(response: String, listing: Listing, first: YearMonth, last: YearMonth): Map<YearMonth, Money> =
        JSONObject(response).table("candles").mapNotNull { row ->
            val begin = row["BEGIN"].asDay() ?: return@mapNotNull null
            val end = row["END"].asDay() ?: return@mapNotNull null
            val month = YearMonth.from(begin)
            if (month !in first..last || end !in begin..month.atEndOfMonth()) return@mapNotNull null
            row["CLOSE"]?.decimal()?.asHistoricalQuote(listing.currency, end)
        }.monthlyMoney()

    fun twelveSearch(response: String, isin: String = ""): List<Listing> {
        val payload = JSONObject(response)
        if (payload.optString("status") == "error") throw IllegalStateException("Twelve Data отклонил запрос. Проверьте ключ и тариф.")
        val results = payload.optJSONArray("data") ?: return emptyList()
        return (0 until results.length()).mapNotNull { index ->
            val row = results.optJSONObject(index) ?: return@mapNotNull null
            val currencyCode = row.optString("currency")
            val currency = Fx.parse(currencyCode) ?: return@mapNotNull null
            val symbol = row.optString("symbol").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val board = row.optString("mic_code").ifBlank { return@mapNotNull null }
            val type = row.optString("instrument_type", row.optString("type")).lowercase(Locale.ROOT)
            val category = when {
                "fund" in type || "etf" in type || "trust" in type -> Category.FUND
                "bond" in type -> Category.BOND
                "stock" in type || "receipt" in type || "reit" in type -> Category.STOCK
                "note" in type -> Category.SECURITY
                else -> return@mapNotNull null
            }
            val exactIsin = row.optString("isin").takeIf(::validIsin) ?: isin
            if (isin.isNotEmpty() && !exactIsin.equals(isin, true)) return@mapNotNull null
            Listing(symbol, row.optString("instrument_name", row.optString("name", symbol)).ifBlank { symbol },
                exactIsin, currency, Feed.TWELVE, board, category)
        }.distinctBy { it.key }
    }

    fun twelveQuote(response: String, listing: Listing): Quote? {
        val payload = JSONObject(response)
        if (payload.optString("status") == "error") return null
        if (!payload.optString("symbol").equals(listing.symbol, true)) return null
        val mic = payload.optString("mic_code")
        if (mic.isNotBlank() && !mic.equals(listing.board, true)) return null
        val raw = payload.optString("currency")
        val currency = Fx.parse(raw) ?: return null
        if (currency != listing.currency) return null
        val price = payload.optString("close").decimal()?.takeIf { it.signum() > 0 } ?: return null
        val day = payload.optString("datetime").asDay() ?: return null
        val instant = payload.optLong("last_quote_at").takeIf { it in 1..253402300799 }?.let(Instant::ofEpochSecond)
        return price.divide(BigDecimal(scale(raw))).asHistoricalQuote(currency, day)
            ?.copy(source = QuoteSource.TWELVE_DATA, quotedAt = instant)
    }

    fun moexHistoricalClose(response: String, listing: Listing, target: LocalDate): Quote? {
        val (day, row) = JSONObject(response).table("history").mapNotNull { row ->
            if (row["SECID"] != listing.symbol || row["BOARDID"] != listing.board) return@mapNotNull null
            if (row["NUMTRADES"]?.decimal()?.signum() == 0) return@mapNotNull null
            val day = row["TRADEDATE"].inPurchaseWindow(target) ?: return@mapNotNull null
            day to row
        }.maxByOrNull { it.first } ?: return null

        return moexHistoryPrice(row, listing, day)
    }

    internal fun moexDailyCloses(response: String, listing: Listing, first: LocalDate, last: LocalDate): List<Quote> =
        JSONObject(response).table("history").mapNotNull { row ->
            if (row["SECID"] != listing.symbol || row["BOARDID"] != listing.board ||
                row["NUMTRADES"]?.decimal()?.signum() == 0) return@mapNotNull null
            val date = row["TRADEDATE"].asDay()?.takeIf { it in first..last } ?: return@mapNotNull null
            moexHistoryPrice(row, listing, date)
        }

    internal fun moexIntradayCloses(response: String, listing: Listing): List<Quote> {
        val moscow = ZoneId.of("Europe/Moscow")
        return JSONObject(response).table("candles").mapNotNull { row ->
            val start = row["BEGIN"].asDateTime() ?: return@mapNotNull null
            val end = row["END"].asDateTime()?.takeIf { it >= start && it <= start.plusHours(1) } ?: return@mapNotNull null
            row["CLOSE"]?.decimal()?.asHistoricalQuote(listing.currency, end.toLocalDate())
                ?.copy(quotedAt = end.atZone(moscow).toInstant())
        }
    }

    private fun moexHistoryPrice(row: Map<String, String>, listing: Listing, day: LocalDate): Quote? {
        val currency = row["CURRENCYID"]
        if (currency != null && Fx.parse(currency) != listing.currency) return null
        val close = row["CLOSE"]?.decimal()?.takeIf { it.signum() > 0 } ?: return null
        val price = if (listing.category == Category.BOND) {
            if (currency == null || row["FACEUNIT"]?.let(Fx::parse) != listing.currency) return null
            val face = row["FACEVALUE"]?.decimal()?.takeIf { it.signum() > 0 } ?: return null
            val accrued = row["ACCINT"]?.decimal() ?: return null
            close.movePointLeft(2).multiply(face).add(accrued)
        } else close
        return price.asHistoricalQuote(listing.currency, day)
    }

    fun twelveHistoricalClose(response: String, listing: Listing, target: LocalDate): Quote? {
        val payload = JSONObject(response)
        val meta = payload.optJSONObject("meta") ?: return null
        if (!meta.optString("symbol").equals(listing.symbol, true)) return null
        val mic = meta.optString("mic_code")
        if (mic.isNotEmpty() && !mic.equals(listing.board, true)) return null
        val rawCurrency = meta.optString("currency")
        if (Fx.parse(rawCurrency) != listing.currency) return null
        val values = payload.optJSONArray("values") ?: return null
        return (0 until values.length()).mapNotNull { index ->
            val bar = values.optJSONObject(index) ?: return@mapNotNull null
            val day = bar.optString("datetime").inPurchaseWindow(target) ?: return@mapNotNull null
            val close = bar.optString("close").decimal() ?: return@mapNotNull null
            close.divide(BigDecimal(scale(rawCurrency))).asHistoricalQuote(listing.currency, day)
        }.maxByOrNull { it.day }
    }

    internal fun twelveMonthlyCloses(response: String, listing: Listing, first: YearMonth, last: YearMonth): Map<YearMonth, Money> {
        val payload = JSONObject(response)
        if (payload.optString("status") == "error") return emptyMap()
        val meta = payload.optJSONObject("meta") ?: return emptyMap()
        if (!meta.optString("symbol").equals(listing.symbol, true) ||
            !meta.optString("mic_code").equals(listing.board, true) || meta.optString("interval") != "1month") return emptyMap()
        val isin = meta.optString("isin")
        if (listing.isin.isNotBlank() && isin.isNotBlank() && !listing.isin.equals(isin, true)) return emptyMap()
        val rawCurrency = meta.optString("currency")
        if (Fx.parse(rawCurrency) != listing.currency) return emptyMap()
        val values = payload.optJSONArray("values") ?: return emptyMap()
        return (0 until values.length()).mapNotNull { index ->
            val bar = values.optJSONObject(index) ?: return@mapNotNull null
            val day = bar.optString("datetime").asDay() ?: return@mapNotNull null
            if (YearMonth.from(day) !in first..last) return@mapNotNull null
            val close = bar.optString("close").decimal() ?: return@mapNotNull null
            close.divide(BigDecimal(scale(rawCurrency))).asHistoricalQuote(listing.currency, day)
        }.monthlyMoney()
    }

    internal fun twelveRangeCloses(
        response: String, listing: Listing, interval: String, asOf: Instant?,
    ): List<Quote> {
        val payload = JSONObject(response)
        if (payload.optString("status") == "error") return emptyList()
        val meta = payload.optJSONObject("meta") ?: return emptyList()
        val rawCurrency = meta.optString("currency")
        if (!meta.optString("symbol").equals(listing.symbol, true) ||
            !meta.optString("mic_code").equals(listing.board, true) ||
            meta.optString("interval") != interval || Fx.parse(rawCurrency) != listing.currency) return emptyList()
        val isin = meta.optString("isin")
        if (listing.isin.isNotBlank() && isin.isNotBlank() && !listing.isin.equals(isin, true)) return emptyList()
        val rows = payload.optJSONArray("values") ?: return emptyList()
        val exchangeZone = runCatching { ZoneId.of(meta.optString("exchange_timezone")) }.getOrNull()
            ?: ZoneOffset.ofHours(-12)
        val currentDate = asOf?.atZone(exchangeZone)?.toLocalDate()
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val date = row.optString("datetime").asDay() ?: return@mapNotNull null
            val close = row.optString("close").decimal()?.divide(BigDecimal(scale(rawCurrency))) ?: return@mapNotNull null
            val quote = close.asHistoricalQuote(listing.currency, date) ?: return@mapNotNull null
            if (interval == "1day") quote.takeIf { currentDate == null || date < currentDate } else {
                val start = row.optString("datetime").asDateTime() ?: return@mapNotNull null
                quote.copy(quotedAt = start.plusHours(1).toInstant(ZoneOffset.UTC))
            }
        }
    }

    private fun String?.asDateTime() = this?.let { runCatching { LocalDateTime.parse(it.replace(' ', 'T')) }.getOrNull() }

    private fun List<Quote>.monthlyMoney(): Map<YearMonth, Money> = sortedBy(Quote::day)
        .associate { YearMonth.from(it.day) to it.money }

    private fun BigDecimal.asHistoricalQuote(currency: Fx, day: LocalDate): Quote? =
        takeIf { it.signum() > 0 && it.precision() <= 32 && it.scale() in -16..24 }
            ?.let { Quote(Money(it, currency), day) }

    private fun String?.inPurchaseWindow(target: LocalDate): LocalDate? =
        asDay()?.takeIf { it in target.minusDays(purchaseHistoryDays)..target }

    private fun scale(code: String) = if (code in setOf("GBp", "GBX", "ZAc", "ZAC", "ILA")) 100 else 1
    private fun String.decimal() = replace(",", ".").toBigDecimalOrNull()
    private fun String?.asDay() = this?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    private fun JSONObject.table(name: String): List<Map<String, String>> {
        val table = optJSONObject(name) ?: return emptyList()
        val columns = table.optJSONArray("columns") ?: return emptyList()
        val data = table.optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).map { index ->
            val row = data.getJSONArray(index)
            buildMap {
                for (i in 0 until columns.length()) {
                    if (!row.isNull(i)) put(columns.getString(i).uppercase(Locale.ROOT), row.get(i).toString())
                }
            }
        }
    }
}
