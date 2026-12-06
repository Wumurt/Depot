package ru.depot.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.Locale

data class Reply(val code: Int, val body: ByteArray, val etag: String? = null, val location: String? = null)

fun interface Http {
    fun exchange(request: Request): Reply
}

data class Request(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
)

class HttpsClient(private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }) : Http {
    override fun exchange(request: Request): Reply {
        val connection = open(httpsUri(request.url).toURL())
        try {
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
            connection.instanceFollowRedirects = false
            connection.requestMethod = request.method
            connection.setRequestProperty("User-Agent", "Depot-Android/1.0")
            request.headers.forEach(connection::setRequestProperty)
            request.body?.let { bytes ->
                require(bytes.size <= Codec.maxFileSize + 256)
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val code = connection.responseCode
            val body = if (code in 200..299 && request.method in setOf("GET", "POST")) {
                connection.inputStream.use { it.readLimited() }
            } else ByteArray(0)
            return Reply(code, body, connection.getHeaderField("ETag"), connection.getHeaderField("Location"))
        } finally {
            connection.disconnect()
        }
    }
}

fun InputStream.readLimited(limit: Int = Codec.maxFileSize + 256): ByteArray {
    val output = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (true) {
        val size = read(chunk)
        if (size == -1) break
        if (output.size() + size > limit) throw IOException("Файл превышает допустимый размер")
        output.write(chunk, 0, size)
    }
    return output.toByteArray()
}

private fun httpsUri(url: String): URI = try {
    URI(url).also {
        require(it.scheme.equals("https", true) && it.host != null && it.userInfo == null && it.fragment == null)
    }
} catch (_: Exception) {
    throw IllegalArgumentException("Укажите действительный HTTPS-адрес без логина в ссылке")
}

data class CloudConfig(
    val folder: String,
    val username: String,
    val password: String,
    override val passphrase: String,
) : CloudConnection {
    val file: String
        get() {
            val uri = httpsUri(folder)
            require(uri.rawQuery == null) { "Укажите адрес папки WebDAV без параметров" }
            return folder.trimEnd('/') + "/depot-v1.encrypted"
        }

    init {
        require(username.isNotBlank() && ":" !in username && password.isNotBlank()) {
            "Введите логин и пароль приложения WebDAV"
        }
        require(passphrase.length >= 12) { "Фраза шифрования должна содержать минимум 12 символов" }
        file
    }
}

class WebDavRemote(private val http: Http, private val config: CloudConfig) : CloudRemote {
    private val authorization = "Basic " + Base64.getEncoder()
        .encodeToString("${config.username}:${config.password}".encodeToByteArray())

    override fun read(): CloudDocument? {
        val reply = http.exchange(Request(config.file, headers = mapOf("Authorization" to authorization)))
        return when (reply.code) {
            404 -> null
            200 -> {
                val tag = reply.etag?.trim()?.takeIf { it.length >= 2 && it.first() == '"' && it.last() == '"' }
                    ?: throw IOException("Сервер WebDAV не вернул сильный ETag")
                CloudDocument(reply.body, tag)
            }
            else -> throw cloudError(reply.code)
        }
    }

    override fun write(bytes: ByteArray, previousTag: String?): Boolean {
        val condition = if (previousTag == null) "If-None-Match" to "*" else "If-Match" to previousTag
        val headers = mapOf("Authorization" to authorization, "Content-Type" to "application/octet-stream", condition)
        val reply = http.exchange(Request(config.file, "PUT", headers, bytes))
        return when (reply.code) {
            200, 201, 204 -> true
            412 -> false
            else -> throw cloudError(reply.code)
        }
    }

    private fun cloudError(code: Int) = IOException(when (code) {
        401, 403 -> "Сервер WebDAV отклонил вход"
        404, 409 -> "Сервер WebDAV не нашёл папку. Проверьте адрес."
        else -> "Сервер WebDAV ответил HTTP $code"
    })
}

internal data class MoexQuoteBatch(val prices: Map<Listing, Quote>, val lookupCandidates: Set<Listing>)

class QuoteSources(private val http: Http, tiingoKey: String = "") {
    internal val tiingo = TiingoMarket(http, tiingoKey)
    private val moex = "https://iss.moex.com/iss"
    private val twelve = "https://api.twelvedata.com"
    private val alor = "https://api.alor.ru/md/v2"

    fun rates() = MarketParsers.rates(get("https://www.cbr.ru/scripts/XML_daily.asp"))

    fun rates(day: LocalDate): Rates {
        val date = day.format(DateTimeFormatter.ofPattern("dd/MM/uuuu", Locale.ROOT)).encoded()
        val rates = MarketParsers.rates(get("https://www.cbr.ru/scripts/XML_daily.asp?date_req=$date"))
        require(rates.isEffectiveOn(day)) { "Банк России вернул курсы за другую дату" }
        return rates
    }

    fun moexLookup(query: String): List<Listing> {
        val text = query.trim()
        if (text.isEmpty()) return emptyList()
        return try {
            issLookup(text)
        } catch (error: IOException) {
            val url = "$alor/Securities?query=${text.encoded()}&limit=12&format=Heavy"
            quoteResponse { MarketParsers.alorListings(get(url).decodeToString(), text) } ?: throw error
        }
    }

    private fun issLookup(text: String): List<Listing> {
        val payload = get("$moex/securities.json?q=${text.encoded()}&iss.meta=off&iss.only=securities").decodeToString()
        val hits = MarketParsers.moexSearch(payload, text)
        val exact = hits.filter { it.symbol.equals(text, true) }
        var failed: IOException? = null
        val listings = exact.ifEmpty { hits }.take(6).mapNotNull { hit ->
            try {
                val body = get("$moex/securities/${hit.symbol.encoded()}.json?iss.meta=off&iss.only=boards")
                MarketParsers.moexListing(body.decodeToString(), hit)
            } catch (error: IOException) {
                failed = error
                null
            }
        }
        if (listings.isEmpty()) failed?.let { throw it }
        return listings
    }

    fun moexEquivalent(listing: Listing): Listing? {
        if (!listing.canLookUpMoex) return null
        return moexLookup(listing.isin.ifBlank { listing.symbol }).singleOrNull(listing::canResolveToMoex)
    }

    fun resolveMoexQuote(listing: Listing): Pair<Listing, Quote>? {
        val direct = moexEquivalent(listing) ?: return null
        if (listing.feed == Feed.MOEX && listing.moexPath() == direct.moexPath()) return null
        val price = try {
            quote(direct, "")
        } catch (error: IOException) {
            if (!direct.alorQuoteSupported) throw error
            quoteResponse { alorQuotes(listOf(direct))[direct] } ?: throw error
        } ?: return null
        return direct to price
    }

    fun globalLookup(query: String, key: String): List<Listing> {
        if (key.isBlank()) return emptyList()
        val normalized = query.trim().uppercase(Locale.ROOT)
        val isin = normalized.takeIf(::validIsin).orEmpty()
        return twelveLookup(isin.ifEmpty { query }, key, isin).take(12)
    }

    fun stockSplits(listing: Listing, from: LocalDate, through: LocalDate, key: String): List<SplitTerms> {
        if (from > through) return emptyList()
        require(listing.category != Category.BOND) { "Сплиты доступны для акций и фондов" }
        val direct = if (listing.feed == Feed.MOEX) listing else if (listing.canLookUpMoex) moexEquivalent(listing) else null
        if (direct != null) {
            val security = get("$moex/${direct.moexPath()}?iss.meta=off&iss.only=securities").decodeToString()
            if (!MarketParsers.matchesMoexSecurity(security, direct)) throw IOException("Мосбиржа не подтвердила бумагу")
            return moexSplitTerms(direct, from, through)
        }
        if (tiingo.configured && listing.canUseTiingo) {
            if (listing.feed == Feed.TIINGO || key.isBlank()) return tiingo.splits(listing, from, through)
            quoteResponse { tiingo.splits(listing, from, through) }?.let { return it }
        }
        if (listing.feed == Feed.TIINGO) throw IOException("Для поиска сплитов укажите ключ Tiingo")
        if (listing.feed != Feed.TWELVE || listing.isMoexAlias || listing.board.isBlank()) {
            throw IOException("Источник сплитов для этой бумаги недоступен")
        }
        if (key.isBlank()) throw IOException("Для поиска сплитов укажите ключ Twelve Data")
        val url = "$twelve/splits?symbol=${listing.symbol.encoded()}&mic_code=${listing.board.encoded()}&start_date=$from&end_date=$through"
        return MarketParsers.twelveSplits(get(url, twelveHeaders(key)).decodeToString(), listing, from, through)
    }

    private fun moexSplitTerms(listing: Listing, from: LocalDate, through: LocalDate): List<SplitTerms> {
        val response = get("$moex/statistics/engines/stock/splits/${listing.symbol.encoded()}.json?iss.meta=off&iss.only=splits")
        return MarketParsers.moexSplits(response.decodeToString(), listing, from, through)
    }

    internal fun moexQuotes(listings: List<Listing>, freshSince: LocalDate): MoexQuoteBatch {
        val prices = mutableMapOf<Listing, Quote>()
        val lookup = mutableSetOf<Listing>()
        val eligible = listings.filter { it.alorQuoteSupported }
        for (batch in eligible.chunked(30)) {
            val quotes = quoteResponse { alorQuotes(batch) } ?: break
            prices.putAll(quotes)
        }
        val remaining = listings.filter { listing -> prices[listing]?.day?.let { it < freshSince } ?: true }
        for ((path, group) in remaining.groupBy { it.moexBoardPath() }) {
            for (batch in group.chunked(30)) {
                val symbols = batch.distinctBy(Listing::symbol).joinToString(",") { it.symbol.encoded() }
                val url = "$moex/$path.json?securities=$symbols&iss.meta=off&iss.only=securities,marketdata"
                val quotes = quoteResponse { MarketParsers.moexQuotes(get(url).decodeToString(), batch) } ?: break
                for (listing in batch) {
                    val current = prices[listing]
                    val next = quotes[listing]
                    if (next != null && (current == null || next.day > current.day)) prices[listing] = next
                    if (prices[listing]?.day?.let { it >= freshSince } != true) lookup += listing
                }
            }
        }
        return MoexQuoteBatch(prices, lookup)
    }

    private fun alorQuotes(batch: List<Listing>): Map<Listing, Quote> {
        val symbols = batch.distinctBy(Listing::symbol).joinToString(",") { "MOEX:${it.symbol.encoded()}" }
        return MarketParsers.alorQuotes(get("$alor/Securities/$symbols/quotes").decodeToString(), batch)
    }

    private inline fun <T> quoteResponse(load: () -> T): T? = try {
        load()
    } catch (_: IOException) {
        null
    } catch (_: org.json.JSONException) {
        null
    }

    fun quote(listing: Listing, key: String): Quote? = when (listing.feed) {
        Feed.MANUAL -> null
        Feed.TIINGO -> tiingo.quotes(listOf(listing))[listing]
        Feed.TWELVE -> if (key.isBlank()) null else {
            val response = get("$twelve/quote?symbol=${listing.symbol.encoded()}&mic_code=${listing.board.encoded()}",
                twelveHeaders(key))
            MarketParsers.twelveQuote(response.decodeToString(), listing)
        }
        Feed.MOEX -> {
            val url = "$moex/${listing.moexPath()}?iss.meta=off&iss.only=securities,marketdata"
            MarketParsers.moexQuote(get(url).decodeToString(), listing)
        }
    }

    fun historicalClose(listing: Listing, day: LocalDate, key: String): Quote? {
        val start = day.minusDays(purchaseHistoryDays)
        return when (listing.feed) {
            Feed.MANUAL -> null
            Feed.TIINGO -> tiingo.historicalClose(listing, day)
            Feed.MOEX -> {
                val url = "$moex/history/${listing.moexPath()}?from=$start&till=$day&iss.meta=off&iss.only=history"
                MarketParsers.moexHistoricalClose(get(url).decodeToString(), listing, day)
            }
            Feed.TWELVE -> {
                if (tiingo.configured && listing.canUseTiingo) {
                    if (key.isBlank()) return tiingo.historicalClose(listing, day)
                    quoteResponse { tiingo.historicalClose(listing, day) }?.let { return it }
                }
                if (key.isBlank() || listing.category == Category.BOND) return null
                val end = "${day}T23:59:59".encoded()
                val url = "$twelve/time_series?symbol=${listing.symbol.encoded()}&mic_code=${listing.board.encoded()}" +
                    "&interval=1day&start_date=$start&end_date=$end&outputsize=${purchaseHistoryDays + 1}&adjust=none"
                MarketParsers.twelveHistoricalClose(get(url, twelveHeaders(key)).decodeToString(), listing, day)
            }
        }
    }

    fun dailyCloses(
        listing: Listing, first: LocalDate, last: LocalDate, key: String, asOf: Instant = Instant.now(),
    ): List<Quote> {
        if (first > last || listing.board.isBlank()) return emptyList()
        return when (listing.feed) {
            Feed.MANUAL -> emptyList()
            Feed.MOEX -> {
                val closed = minOf(last, asOf.atZone(ZoneId.of("Europe/Moscow")).toLocalDate().minusDays(1))
                if (closed < first) return emptyList()
                val url = "$moex/history/${listing.moexPath()}?from=$first&till=$closed&iss.meta=off&iss.only=history"
                MarketParsers.moexDailyCloses(get(url).decodeToString(), listing, first, closed)
            }
            Feed.TIINGO -> tiingo.dailyCloses(listing, first, last, asOf)
            Feed.TWELVE -> {
                if (listing.isMoexAlias) {
                    moexEquivalent(listing)?.let { return dailyCloses(it, first, last, key, asOf) }
                }
                foreignCloses(listing, key, { tiingo.dailyCloses(listing, first, last, asOf) }) {
                    val end = "${last}T23:59:59".encoded()
                    twelveRange(listing, key, "1day", first.toString(), end, asOf = asOf).filter { it.day in first..last }
                }
            }
        }
    }

    fun intradayCloses(listing: Listing, first: Instant, last: Instant, key: String): List<Quote> {
        if (first >= last || listing.board.isBlank()) return emptyList()
        return when (listing.feed) {
            Feed.MANUAL -> emptyList()
            Feed.MOEX -> {
                if (listing.category !in setOf(Category.STOCK, Category.FUND)) return emptyList()
                val moscow = ZoneId.of("Europe/Moscow")
                val start = first.atZone(moscow).toLocalDate()
                val end = last.atZone(moscow).toLocalDate()
                val path = listing.moexPath().removeSuffix(".json")
                val url = "$moex/$path/candles.json?interval=60&from=$start&till=$end&iss.meta=off&iss.only=candles"
                MarketParsers.moexIntradayCloses(get(url).decodeToString(), listing)
                    .filter { it.quotedAt?.let { time -> time in first..last } == true }
            }
            Feed.TIINGO -> tiingo.intradayCloses(listing, first, last)
            Feed.TWELVE -> {
                if (listing.isMoexAlias) {
                    moexEquivalent(listing)?.let { return intradayCloses(it, first, last, key) }
                }
                foreignCloses(listing, key, { tiingo.intradayCloses(listing, first, last) }) {
                    val start = first.atOffset(ZoneOffset.UTC).toLocalDateTime().withNano(0).toString().encoded()
                    val end = last.atOffset(ZoneOffset.UTC).toLocalDateTime().withNano(0).toString().encoded()
                    twelveRange(listing, key, "1h", start, end, "&timezone=UTC").filter { it.quotedAt?.let { time -> time in first..last } == true }
                }
            }
        }
    }

    private inline fun foreignCloses(
        listing: Listing, key: String, loadTiingo: () -> List<Quote>, loadTwelve: () -> List<Quote>,
    ): List<Quote> {
        if (tiingo.configured && listing.canUseTiingo) {
            if (key.isBlank()) return loadTiingo()
            quoteResponse(loadTiingo)?.takeIf(List<Quote>::isNotEmpty)?.let { return it }
        }
        return if (key.isNotBlank() && listing.category != Category.BOND) loadTwelve() else emptyList()
    }

    private fun twelveRange(
        listing: Listing, key: String, interval: String, first: String, last: String, options: String = "",
        asOf: Instant? = null,
    ): List<Quote> {
        val url = "$twelve/time_series?symbol=${listing.symbol.encoded()}&mic_code=${listing.board.encoded()}" +
            "&interval=$interval&start_date=$first&end_date=$last&outputsize=100&adjust=none$options"
        return MarketParsers.twelveRangeCloses(get(url, twelveHeaders(key)).decodeToString(), listing, interval, asOf)
    }

    fun monthlyCloses(
        listing: Listing, first: YearMonth, last: YearMonth, apiKey: String, splitDates: Set<LocalDate> = emptySet(),
    ): Map<YearMonth, Money> {
        val lastClosed = minOf(last, YearMonth.now().minusMonths(1))
        if (first > lastClosed || listing.board.isBlank()) return emptyMap()
        return when (listing.feed) {
            Feed.MANUAL -> emptyMap()
            Feed.TIINGO -> tiingo.monthlyCloses(listing, first, lastClosed)
            Feed.MOEX -> moexMonthlyCloses(listing, first, lastClosed, splitDates)
            Feed.TWELVE -> {
                if (listing.isMoexAlias) {
                    val direct = moexEquivalent(listing)
                    if (direct != null) return moexMonthlyCloses(direct, first, lastClosed, splitDates)
                }
                if (tiingo.configured && listing.canUseTiingo) {
                    if (apiKey.isBlank()) return tiingo.monthlyCloses(listing, first, lastClosed)
                    val prices = quoteResponse { tiingo.monthlyCloses(listing, first, lastClosed) }
                    if (!prices.isNullOrEmpty()) return prices
                }
                if (apiKey.isBlank() || listing.category == Category.BOND) return emptyMap()
                val end = "${lastClosed.atEndOfMonth()}T23:59:59".encoded()
                val count = ChronoUnit.MONTHS.between(first, lastClosed) + 1
                val url = "$twelve/time_series?symbol=${listing.symbol.encoded()}&mic_code=${listing.board.encoded()}" +
                    "&interval=1month&start_date=${first.atDay(1)}&end_date=$end&outputsize=$count&adjust=none"
                val response = get(url, twelveHeaders(apiKey)).decodeToString()
                MarketParsers.twelveMonthlyCloses(response, listing, first, lastClosed)
            }
        }
    }

    private fun moexMonthlyCloses(
        listing: Listing, first: YearMonth, last: YearMonth, splitDates: Set<LocalDate>,
    ): Map<YearMonth, Money> = buildMap {
        if (listing.category !in setOf(Category.STOCK, Category.FUND, Category.BOND)) return emptyMap()
        val path = listing.moexPath()
        val security = this@QuoteSources.get("$moex/$path?iss.meta=off&iss.only=securities").decodeToString()
        if (!MarketParsers.matchesMoexSecurity(security, listing)) return emptyMap()
        // The price basis depends on exchange events even if the user has not entered them yet.
        val announced = if (listing.category == Category.BOND) emptyList() else try {
            moexSplitTerms(listing, first.atDay(1), LocalDate.now())
        } catch (_: IOException) {
            null
        }
        val knownSplits = splitDates + announced.orEmpty().map(SplitTerms::date)
        // The trade archive preserves the actual prices when candles are retrospectively adjusted.
        val rawThrough = if (listing.category == Category.BOND || announced == null) last
            else knownSplits.maxOrNull()?.let { minOf(last, YearMonth.from(it)) }
        var month = first
        while (rawThrough != null && month <= rawThrough) {
            val day = month.atEndOfMonth()
            val lastSplit = knownSplits.filter { it <= day }.maxOrNull()
            val close = try {
                historicalClose(listing, day, "")
            } catch (_: IOException) {
                null
            }
            if (close != null && (lastSplit == null || close.day >= lastSplit)) put(month, close.money)
            month = month.plusMonths(1)
        }
        if (month <= last) {
            val url = "$moex/${path.removeSuffix(".json")}/candles.json?interval=31" +
                "&from=${month.atDay(1)}&till=${last.atEndOfMonth()}&iss.meta=off&iss.only=candles"
            val candles = try {
                this@QuoteSources.get(url).decodeToString()
            } catch (error: IOException) {
                if (isEmpty()) throw error
                null
            }
            if (candles != null) putAll(MarketParsers.moexMonthlyCloses(candles, listing, month, last))
        }
    }

    private fun Listing.moexPath() = "${moexBoardPath()}/${symbol.encoded()}.json"

    private fun Listing.moexBoardPath(): String {
        val exchangeMarket = market.ifBlank { if (category == Category.BOND) "bonds" else "shares" }
        return "engines/stock/markets/${exchangeMarket.encoded()}/boards/${board.encoded()}/securities"
    }

    // Alor's snapshot identifies an exchange and ticker, but has no board or currency field.
    private val Listing.alorQuoteSupported: Boolean
        get() = feed == Feed.MOEX && currency == Fx.RUB && market in setOf("", "shares") && when (board) {
            "TQBR" -> category == Category.STOCK || category == Category.FUND
            "TQTF", "TQIF" -> category == Category.FUND
            else -> false
        }

    private fun twelveLookup(query: String, key: String, isin: String = ""): List<Listing> {
        val response = get("$twelve/symbol_search?symbol=${query.encoded()}&outputsize=50", twelveHeaders(key))
        return MarketParsers.twelveSearch(response.decodeToString(), isin)
    }

    private fun twelveHeaders(key: String) = mapOf("Authorization" to "apikey $key")

    private fun get(url: String, headers: Map<String, String> = emptyMap()): ByteArray =
        http.exchange(Request(url, headers = headers)).requireBody()

    private fun Reply.requireBody(): ByteArray {
        if (code !in 200..299) throw IOException("Источник данных ответил HTTP $code")
        return body
    }

    private fun String.encoded() = URLEncoder.encode(this, "UTF-8").replace("+", "%20")
}
