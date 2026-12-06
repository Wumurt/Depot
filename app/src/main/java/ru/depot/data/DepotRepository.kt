package ru.depot.data

import android.content.Context
import android.net.Network
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.depot.core.*
import java.net.HttpURLConnection
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZonedDateTime
import java.util.UUID

data class DepotData(
    val ready: Boolean = false,
    val error: String? = null,
    val book: Book = Book(),
    val market: MarketCache = MarketCache(),
    val settings: Settings = Settings(),
)

data class RefreshResult(val ratesUpdated: Boolean, val quotesUpdated: Int, val quotesUnavailable: Int) {
    val status get() = if (ratesUpdated || quotesUpdated > 0) {
        if (quotesUnavailable > 0) "Данные обновлены. Недоступно котировок: $quotesUnavailable"
        else "Рыночные данные обновлены"
    } else "Обновление недоступно. Сохранённые данные на месте."
}

data class SearchResult(val listings: List<Listing>, val failedSources: Int, val globalConfigured: Boolean)

data class PortfolioHistory(val currency: Fx, val points: List<PortfolioPoint>)

private data class MonthlyRequest(val listingKey: String, val first: YearMonth, val last: YearMonth, val splits: Set<LocalDate>)
private data class RangeRequest(val listingKey: String, val period: PortfolioPeriod, val first: LocalDate, val last: LocalDate)
private data class CachedRange(val atMillis: Long, val quotes: List<Quote>)

class DepotRepository(private val context: Context) {
    private val vault = DeviceVault(context)
    private val local = Mutex()
    private val refreshing = Mutex()
    private val syncing = Mutex()
    private val loadingHistory = Mutex()
    private val monthlyPrices = linkedMapOf<MonthlyRequest, Map<YearMonth, Money>>()
    private val historyRates = linkedMapOf<LocalDate, Rates>()
    private val rangePrices = linkedMapOf<RangeRequest, CachedRange>()
    private var historyKeys: Pair<String, String>? = null
    private val mutable = MutableStateFlow(DepotData())
    val state = mutable.asStateFlow()

    suspend fun initialize() = withContext(Dispatchers.IO) {
        local.withLock {
            if (mutable.value.ready) return@withLock
            try {
                val book = vault.book()
                val market = runCatching { vault.market().matchListingKeys(book.activeLots.map(Lot::listing)) }.getOrDefault(MarketCache())
                val settings = runCatching { vault.settings() }.getOrDefault(Settings())
                mutable.value = DepotData(ready = true, book = book, market = market, settings = settings)
            } catch (_: Exception) {
                mutable.value = DepotData(ready = true, error = "Не удалось прочитать локальное хранилище.")
            }
        }
    }

    suspend fun savePortfolio(id: String?, name: String) = changeBook { book, stamp ->
        val entry = Portfolio(id ?: newId(), name.trim(), stamp)
        book.copy(portfolios = book.portfolios.replace(entry))
    }

    suspend fun saveLots(lots: List<Lot>) = changeBook { book, stamp ->
        book.withSavedLots(lots, stamp)
    }

    suspend fun saveSale(sale: Sale) = changeBook { book, stamp ->
        book.withSavedSale(sale.copy(stamp = stamp, deleted = false))
    }

    suspend fun removeSale(id: String) = changeBook { book, stamp -> book.withoutSale(id, stamp) }

    suspend fun removeCashOperation(id: String) = changeBook { book, stamp -> book.withoutCashOperation(id, stamp) }

    suspend fun saveStockSplit(portfolioId: String, listing: Listing, terms: SplitTerms, replacingId: String?) = changeBook { book, stamp ->
        book.withSavedSplit(portfolioId, listing, terms, stamp, replacingId)
    }

    suspend fun removeStockSplit(id: String) = changeBook { book, stamp -> book.withoutSplit(id, stamp) }

    suspend fun saveImportedLots(lots: List<Lot>) = changeBook { book, _ ->
        book.withImportedLots(lots)
    }

    suspend fun savePropertyCategory(id: String, name: String) = changeBook { book, stamp ->
        book.withPropertyCategory(id, name, stamp)
    }

    suspend fun removePropertyCategory(id: String) = changeBook { book, stamp ->
        book.withoutPropertyCategory(id, stamp)
    }

    suspend fun saveProperty(property: Property) = changeBook { book, stamp ->
        require(property.customCategoryId == null || book.activePropertyCategories.any { it.id == property.customCategoryId }) {
            "Категория уже удалена. Выберите другую категорию."
        }
        book.copy(properties = book.properties.replace(property.copy(stamp = stamp, deleted = false)))
    }

    suspend fun saveAccount(account: FinancialAccount, shownBalance: Money?, expectedStamp: Stamp?) = changeBook { book, stamp ->
        val today = LocalDate.now()
        require(account.balanceSince == null || account.balanceSince <= today) { "Дата начала учёта ещё не наступила" }
        book.withEditedAccount(account.copy(stamp = stamp, deleted = false), shownBalance, today, newId(), expectedStamp)
    }

    suspend fun saveAccountOperation(operation: AccountOperation, expectedStamp: Stamp?) = changeBook { book, stamp ->
        require(operation.date <= LocalDate.now()) { "Дата операции ещё не наступила" }
        book.withAccountOperation(operation.copy(stamp = stamp), expectedStamp)
    }

    suspend fun removeAccountOperation(accountId: String, id: String) = changeBook { book, stamp ->
        book.withoutAccountOperation(accountId, id, stamp)
    }

    suspend fun saveAssetGroup(id: String, name: String) = changeBook { book, stamp ->
        book.withAssetGroup(id, name, stamp)
    }

    suspend fun removeAssetGroup(id: String) = changeBook { book, stamp ->
        book.withoutAssetGroup(id, stamp)
    }

    suspend fun placeAssets(assets: List<AssetRef>, groupId: String?) = changeBook { book, stamp ->
        require(groupId == null || book.activeAssetGroups.any { it.id == groupId }) { "Эта группа уже удалена" }
        assets.fold(book) { changed, asset -> changed.withAssetPlaced(asset, groupId, stamp) }
    }

    suspend fun moveGroupedAsset(groupId: String?, key: String, offset: Int) = changeBook { book, stamp ->
        book.withGroupedAssetMoved(groupId, key, offset, stamp)
    }

    suspend fun moveAssetGroup(id: String, offset: Int) = changeBook { book, stamp ->
        book.withAssetGroupMoved(id, offset, stamp)
    }

    suspend fun removePortfolio(id: String) = changeBook { book, stamp ->
        require(book.activeLots.none { it.portfolioId == id } && book.activeSales.none { it.portfolioId == id } &&
            book.activeCashOperations.none { it.portfolioId == id }) {
            "Сначала удалите или перенесите операции портфеля"
        }
        val entry = book.portfolios.firstOrNull { it.id == id }
        if (entry == null) book else book.copy(portfolios = book.portfolios.replace(entry.copy(stamp = stamp, deleted = true)))
    }

    suspend fun removeLot(id: String) = changeBook { book, stamp ->
        book.withoutLot(id, stamp)
    }

    suspend fun moveProperty(id: String, offset: Int) = changeBook { book, stamp ->
        book.withPropertyMoved(id, offset, stamp)
    }

    suspend fun removeProperty(id: String) = changeBook { book, stamp ->
        val entry = book.properties.firstOrNull { it.id == id }
        if (entry == null) book else book.copy(properties = book.properties.replace(entry.copy(stamp = stamp, deleted = true)))
    }

    suspend fun removeAccount(id: String) = changeBook { book, stamp ->
        val entry = book.accounts.firstOrNull { it.id == id }
        if (entry == null) book else book.copy(accounts = book.accounts.replace(entry.copy(stamp = stamp, deleted = true)))
    }

    private suspend fun changeBook(change: (Book, Stamp) -> Book) = withContext(Dispatchers.IO) {
        initialize()
        local.withLock {
            val previous = mutable.value
            check(previous.error == null) { previous.error.orEmpty() }
            val next = change(previous.book, previous.book.nextStamp(vault.device))
            if (next != previous.book) {
                vault.saveBook(next)
                mutable.value = previous.copy(book = next)
            }
        }
    }

    suspend fun currency(currency: Fx) = changeSettings { it.copy(currency = currency) }
    suspend fun propertySort(sort: PropertySort) = changeSettings { it.copy(propertySort = sort) }
    suspend fun orderControl(control: OrderControl) = changeSettings { it.copy(orderControl = control) }
    suspend fun theme(theme: ThemeMode) = changeSettings { it.copy(theme = theme) }
    suspend fun marketKeys(tiingo: String, twelve: String) {
        changeSettings { it.copy(tiingoKey = tiingo.trim(), marketKey = twelve.trim()) }
    }
    suspend fun cloud(config: CloudConfig?) = syncing.withLock {
        changeSettings { it.copy(cloud = config, syncedAt = 0) }
    }

    internal suspend fun connectDrive(config: GoogleDriveConfig, token: String) {
        syncToCloud(null, config, token)
    }

    private suspend fun changeSettings(change: (Settings) -> Settings) = withContext(Dispatchers.IO) {
        initialize()
        local.withLock {
            val next = change(mutable.value.settings)
            vault.saveSettings(next)
            mutable.value = mutable.value.copy(settings = next)
        }
    }

    suspend fun search(query: String): SearchResult = withContext(Dispatchers.IO) {
        initialize()
        val settings = mutable.value.settings
        val sources = QuoteSources(HttpsClient(), settings.tiingoKey)
        val moex = async { networkResult { sources.moexLookup(query) } }
        val global = async {
            val us = networkResult { sources.tiingo.lookup(query) }
            if (us.getOrNull().isNullOrEmpty() && settings.marketKey.isNotBlank()) {
                networkResult { sources.globalLookup(query, settings.marketKey) }
            } else us
        }
        val localResult = moex.await()
        val globalResult = global.await()
        SearchResult(combineListingResults(localResult.getOrDefault(emptyList()), globalResult.getOrDefault(emptyList())),
            listOf(localResult, globalResult).count { it.isFailure },
            settings.marketKey.isNotBlank() || settings.tiingoKey.isNotBlank())
    }

    suspend fun stockSplits(portfolioId: String, listing: Listing): List<SplitTerms> = withContext(Dispatchers.IO) {
        initialize()
        val snapshot = mutable.value
        val book = snapshot.book
        val key = book.instrumentKey(portfolioId, listing)
        val earliest = book.activeLots.filter {
            it.portfolioId == portfolioId && book.instrumentKey(portfolioId, it.listing) == key
        }.minOfOrNull(Lot::availableOn) ?: return@withContext emptyList()
        val today = LocalDate.now()
        if (earliest >= today) return@withContext emptyList()
        QuoteSources(HttpsClient(), snapshot.settings.tiingoKey)
            .stockSplits(listing, earliest.plusDays(1), today, snapshot.settings.marketKey)
    }

    suspend fun historicalClose(listing: Listing, day: LocalDate): Quote? = withContext(Dispatchers.IO) {
        initialize()
        val settings = mutable.value.settings
        val sources = QuoteSources(HttpsClient(), settings.tiingoKey)
        val key = settings.marketKey
        val original = if (listing.feed == Feed.MOEX) networkResult { sources.historicalClose(listing, day, key) } else null
        original?.getOrNull()?.let { return@withContext it }
        val direct = networkResult { sources.moexEquivalent(listing) }.getOrNull()
        if (direct != null && (original == null || direct.key != listing.key || direct.market != listing.market)) {
            return@withContext sources.historicalClose(direct, day, key)
        }
        if (original == null) sources.historicalClose(listing, day, key) else original.getOrThrow()
    }

    suspend fun portfolioHistory(
        portfolioId: String, currency: Fx, period: PortfolioPeriod, refresh: Boolean,
    ): PortfolioHistory = withContext(Dispatchers.IO) {
        initialize()
        loadingHistory.withLock {
            val snapshot = mutable.value
            val keys = snapshot.settings.tiingoKey to snapshot.settings.marketKey
            if (keys != historyKeys) {
                historyKeys = keys
                rangePrices.clear()
                monthlyPrices.clear()
            }
            val now = ZonedDateTime.now()
            val today = now.toLocalDate()
            val sources = QuoteSources(HttpsClient(), snapshot.settings.tiingoKey)
            val key = snapshot.settings.marketKey
            if (period != PortfolioPeriod.YEAR) {
                return@withLock rangeHistory(snapshot, portfolioId, currency, period, now, sources, refresh)
            }
            val frames = monthlyPortfolioFrames(snapshot.book, portfolioId, today)
            val target = portfolioHistoryCurrency(frames, currency)
            val closed = frames.filter { it.inventoryKnown && it.date < today }
            val requests = closed.flatMap { frame ->
                frame.holdings.map { it.lot.listing to YearMonth.from(frame.date) }
            }.groupBy { it.first.key }.values.mapNotNull { series ->
                val listing = series.first().first
                if (!listing.hasHistorySource(sources, key)) null
                else {
                    val splits = snapshot.book.splitsFor(portfolioId, listing).mapTo(hashSetOf()) { it.terms.date }
                    MonthlyRequest(listing.key, series.minOf { it.second }, series.maxOf { it.second }, splits) to listing
                }
            }
            val historicalRates = async {
                loadHistoryRates(snapshot, frames.map { Triple(it.date, it.holdings, it.inventoryKnown) }, target, today, sources, refresh)
            }
            val closes = mutableMapOf<String, Map<YearMonth, Money>>()
            for (batch in requests.chunked(4)) {
                val loaded = batch.map { (request, listing) ->
                    val cached = monthlyPrices[request]
                    async {
                        val newer = if (cached == null || refresh) networkResult {
                            sources.monthlyCloses(listing, request.first, request.last, key, request.splits)
                        }.getOrDefault(emptyMap()) else emptyMap()
                        request to (cached.orEmpty() + newer)
                    }
                }.awaitAll()
                for ((request, points) in loaded) {
                    if (points.isNotEmpty()) monthlyPrices[request] = points
                    closes[request.listingKey] = points
                }
            }
            val times = portfolioTimes(period, now).associateBy { it.toLocalDate() }
            val points = valueMonthlyPortfolio(frames, today, target, closes, snapshot.market, historicalRates.await())
                .map { PortfolioPoint(times.getValue(it.date), it.value) }
            while (monthlyPrices.size > 512) monthlyPrices.remove(monthlyPrices.keys.first())
            PortfolioHistory(target, points)
        }
    }

    private suspend fun rangeHistory(
        snapshot: DepotData, portfolioId: String, currency: Fx, period: PortfolioPeriod,
        now: ZonedDateTime, sources: QuoteSources, refresh: Boolean,
    ): PortfolioHistory = coroutineScope {
        val frames = portfolioFrames(snapshot.book, portfolioId, period, now)
        val target = rangePortfolioCurrency(frames, currency)
        if (frames.isEmpty()) return@coroutineScope PortfolioHistory(target, emptyList())
        val today = now.toLocalDate()
        val key = snapshot.settings.marketKey
        val listings = frames.filter(PortfolioFrame::inventoryKnown).flatMap { frame -> frame.holdings.map { it.lot.listing } }
            .distinctBy(Listing::key).filter { it.hasHistorySource(sources, key) }
        val rates = async {
            loadHistoryRates(snapshot, frames.map { Triple(it.date, it.holdings, it.inventoryKnown) }, target, today, sources, refresh)
        }
        val first = if (period == PortfolioPeriod.DAY) frames.first().time.minusHours(8).toLocalDate()
            else frames.first().date.minusDays(7)
        val last = if (period == PortfolioPeriod.DAY) today else today.minusDays(1)
        val quotes = mutableMapOf<String, List<Quote>>()
        val nowMillis = now.toInstant().toEpochMilli()
        for (batch in listings.chunked(4)) {
            val loaded = batch.map { listing ->
                val request = RangeRequest(listing.key, period, first, last)
                val cached = rangePrices[request]
                async {
                    val expiration = when {
                        cached?.quotes?.isNotEmpty() != true -> 2 * 60_000L
                        period == PortfolioPeriod.DAY -> 15 * 60_000L
                        else -> 60 * 60_000L
                    }
                    val value = if (!refresh && cached != null && nowMillis - cached.atMillis in 0..expiration) cached else {
                        val result = networkResult {
                            if (period == PortfolioPeriod.DAY) {
                                sources.intradayCloses(listing, first.atStartOfDay(now.zone).toInstant(), now.toInstant(), key)
                            } else sources.dailyCloses(listing, first, last, key, now.toInstant())
                        }
                        val reply = result.getOrDefault(emptyList()).ifEmpty { cached?.quotes.orEmpty() }
                        CachedRange(nowMillis, reply)
                    }
                    request to value
                }
            }.awaitAll()
            for ((request, cached) in loaded) {
                rangePrices[request] = cached
                quotes[request.listingKey] = cached.quotes
            }
        }
        while (rangePrices.size > 512) rangePrices.remove(rangePrices.keys.first())
        PortfolioHistory(target, valueRangePortfolio(frames, period, target, quotes, snapshot.market, rates.await()))
    }

    private suspend fun loadHistoryRates(
        snapshot: DepotData, frames: List<Triple<LocalDate, List<OpenLot>, Boolean>>, target: Fx, today: LocalDate,
        sources: QuoteSources, refresh: Boolean,
    ): Map<LocalDate, Rates> = coroutineScope {
        val needed = frames.filter { (date, holdings, known) ->
            known && holdings.any { it.lot.listing.currency != target } &&
                (date != today || !snapshot.market.rates.isEffectiveOn(today))
        }.map { it.first }.toSet()
        for (batch in needed.filter { refresh || it !in historyRates }.chunked(4)) {
            val loaded = batch.map { day -> async { day to networkResult { sources.rates(day) }.getOrNull() } }.awaitAll()
            for ((day, rate) in loaded) if (rate != null) historyRates[day] = rate
        }
        val result = historyRates.filterKeys { it in needed }
        while (historyRates.size > 96) historyRates.remove(historyRates.keys.first())
        result
    }

    private fun Listing.hasHistorySource(sources: QuoteSources, key: String) = when (feed) {
        Feed.MANUAL -> false
        Feed.MOEX -> true
        Feed.TIINGO -> sources.tiingo.configured
        Feed.TWELVE -> isMoexAlias || key.isNotBlank() || (sources.tiingo.configured && canUseTiingo)
    }

    suspend fun linkMoex(listing: Listing): Listing? = withContext(Dispatchers.IO) {
        QuoteSources(HttpsClient()).resolveMoexQuote(listing)?.first
    }

    suspend fun refresh(force: Boolean, network: Network? = null): RefreshResult? = withContext(Dispatchers.IO) {
        initialize()
        refreshing.withLock {
            val snapshot = mutable.value
            val now = System.currentTimeMillis()
            if (!force && now - snapshot.market.refreshedAt < 30 * 60_000L) return@withLock null
            val sources = QuoteSources(connection(network), snapshot.settings.tiingoKey)
            val key = snapshot.settings.marketKey
            val staleBefore = LocalDate.now().minusDays(4)
            val fx = async { networkResult(sources::rates).getOrNull() }
            val listings = snapshot.book.tradeReport().openLots.filter { it.lot.matchingManualPrice(it.lastSplitDate) == null }.map { it.lot.listing }
                .filter { it.feed != Feed.MANUAL || it.canLookUpMoex }.distinct()
                .sortedWith(compareBy(nullsFirst()) { snapshot.market.quotes[it.key]?.day })
            val priced = coroutineScope {
                listings.groupBy { listing ->
                    when {
                        listing.canUseTiingo -> Feed.TIINGO
                        else -> listing.feed
                    }
                }.map { (feed, group) ->
                    async {
                        val batch = if (feed == Feed.MOEX) sources.moexQuotes(group, staleBefore) else null
                        val usa = if (feed == Feed.TIINGO) sources.tiingo.quotes(group) else emptyMap()
                        group.mapNotNull { listing ->
                            ensureActive()
                            val direct = batch?.prices?.get(listing) ?: usa[listing]
                            val shouldResolve = batch?.lookupCandidates?.contains(listing) ?: listing.canLookUpMoex
                            val resolved = if (shouldResolve) {
                                networkResult { sources.resolveMoexQuote(listing) }.getOrNull()
                                    ?.takeIf { direct == null || it.second.day > direct.day }
                            } else null
                            val quote = resolved?.second ?: direct ?: if (listing.feed == Feed.TWELVE) {
                                networkResult { sources.quote(listing, key) }.getOrNull()
                            } else null
                            quote?.let { listing to ((resolved?.first ?: listing) to it) }
                        }
                    }
                }.awaitAll().flatten().toMap()
            }
            val marketPrices = mutableMapOf<String, Quote>()
            for ((listing, quote) in priced.values) {
                if (quote.canReplace(marketPrices[listing.key])) marketPrices[listing.key] = quote
            }
            val rates = fx.await()
            val verified = priced.mapNotNull { (original, result) -> result.first.takeIf { it != original }?.let { original to it } }.toMap()
            val requestedKeys = listings.mapTo(hashSetOf()) { (verified[it] ?: it).key }
            local.withLock {
                val current = mutable.value
                val book = if (verified.isEmpty()) current.book else current.book.withResolvedMoexListings(verified, vault.device)
                if (book != current.book) {
                    vault.saveBook(book)
                    mutable.value = current.copy(book = book)
                }
                val currentKeys = book.activeLots.mapTo(hashSetOf()) { it.listing.key }
                val next = current.market.recordRefresh(currentKeys, requestedKeys, marketPrices, rates, System.currentTimeMillis())
                vault.saveMarket(next)
                mutable.value = current.copy(book = book, market = next)
                val report = checkNotNull(next.lastCheck)
                RefreshResult(report.rates == QuoteCheck.RECEIVED, report.received, report.missed)
            }
        }
    }

    suspend fun sync(network: Network? = null): Boolean = syncToCloud(network, null, null)

    private suspend fun syncToCloud(network: Network?, newDrive: GoogleDriveConfig?, token: String?): Boolean = withContext(Dispatchers.IO) {
        initialize()
        syncing.withLock {
            val snapshot = mutable.value
            check(snapshot.error == null) { snapshot.error.orEmpty() }
            val config = newDrive ?: snapshot.settings.cloud ?: return@withLock false
            val http = connection(network)
            val merged = try {
                when (config) {
                    is CloudConfig -> synchronize(WebDavRemote(http, config), snapshot.book, config.passphrase)
                    is GoogleDriveConfig -> syncDrive(config, http, snapshot.book, token)
                }
            } catch (_: javax.crypto.AEADBadTagException) {
                throw IllegalArgumentException("Фраза шифрования не подходит к файлу в облаке")
            }
            local.withLock {
                val current = mutable.value
                val book = current.book.merge(merged)
                if (book != current.book) {
                    vault.saveBook(book)
                    mutable.value = current.copy(book = book)
                }
                val settings = current.settings.copy(cloud = config, syncedAt = System.currentTimeMillis())
                vault.saveSettings(settings)
                mutable.value = mutable.value.copy(settings = settings)
                true
            }
        }
    }

    private suspend fun syncDrive(config: GoogleDriveConfig, http: Http, book: Book, token: String?): Book {
        val access = GoogleDriveAccess(context)
        suspend fun authorize() = access.token(access.authorize(config.account))
        val authorized = token ?: authorize()
        return try {
            GoogleDriveRemote(http, authorized, vault.device).sync(book, config.passphrase)
        } catch (_: DriveTokenExpired) {
            access.forgetToken(authorized)
            GoogleDriveRemote(http, authorize(), vault.device).sync(book, config.passphrase)
        }
    }

    suspend fun export(uri: Uri) = withContext(Dispatchers.IO) {
        initialize()
        val snapshot = mutable.value
        check(snapshot.error == null) { snapshot.error.orEmpty() }
        val stream = checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
        stream.use { it.write(Codec.encodeBook(snapshot.book)) }
    }

    suspend fun import(uri: Uri) = withContext(Dispatchers.IO) {
        val source = checkNotNull(context.contentResolver.openInputStream(uri))
        val imported = source.use { Codec.book(it.readLimited(Codec.maxFileSize)) }
        changeBook { book, _ -> book.merge(imported) }
    }

    suspend fun readPortfolioImport(uri: Uri): PortfolioImport = withContext(Dispatchers.IO) {
        val source = checkNotNull(context.contentResolver.openInputStream(uri)) { "Не удалось открыть файл покупок" }
        source.use { PortfolioImport.read(it.readLimited(PortfolioImport.maxBytes)) }
    }

    internal suspend fun readBrokerReport(uri: Uri): BrokerReport = withContext(Dispatchers.IO) {
        val source = requireNotNull(context.contentResolver.openInputStream(uri)) { "Не удалось открыть брокерский отчёт" }
        source.use { BrokerReport.read(it.readLimited(BrokerTables.maxBytes)) }
    }

    internal suspend fun saveBrokerReport(portfolio: String, report: BrokerReport, resolved: Map<String, Listing>, excluded: Set<String>) =
        changeBook { book, stamp ->
            val plan = book.planBrokerImport(portfolio, report, resolved, excluded, stamp)
            requireNotNull(plan.result) { "Данные портфеля изменились. Проверьте строки перед импортом." }
        }

    private fun connection(network: Network?) = HttpsClient { url ->
        (network?.openConnection(url) ?: url.openConnection()) as HttpURLConnection
    }
}

fun newId(): String = UUID.randomUUID().toString()

private fun <T : Entry> List<T>.replace(entry: T): List<T> = (filterNot { it.id == entry.id } + entry).sortedBy { it.id }

private inline fun <T> networkResult(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancel: CancellationException) {
    throw cancel
} catch (error: Exception) {
    Result.failure(error)
}
