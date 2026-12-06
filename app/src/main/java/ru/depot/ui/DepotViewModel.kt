package ru.depot.ui

import android.app.Application
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.depot.DepotApp
import ru.depot.core.*
import ru.depot.data.SearchResult
import java.time.LocalDate
import java.io.IOException

enum class Tab(val title: String, val icon: IconId) {
    OVERVIEW("Обзор", IconId.OVERVIEW), PORTFOLIOS("Портфели", IconId.WALLET),
    PROPERTY("Имущество", IconId.HOME), ACCOUNTS("Счета", IconId.BANK),
}

enum class Page {
    TABS, ADD, PORTFOLIO, PORTFOLIO_FORM, PROPERTY_FORM, ACCOUNT_FORM, ACCOUNT_DETAILS, ACCOUNT_OPERATION, LOT_FORM, LOT_BATCH, LOT_IMPORT, BROKER_IMPORT,
    SETTINGS, APP_UPDATE, CLOUD, GOOGLE_DRIVE, KEY, CURRENCY, PROPERTY_CATEGORIES, PROPERTY_CATEGORY_FORM, ASSET_GROUPS, ASSET_GROUP, ASSET_GROUP_FORM, ASSET_GROUP_ADD,
    HOLDING, OPERATIONS, SALE_FORM, SPLITS, ANALYTICS, DEBT_DETAILS, QUOTE_ISSUES, PURCHASE_COSTS, MARKET_DATA,
}

data class Route(val page: Page = Page.TABS, val id: String? = null, val portfolio: String? = null,
                 val addLot: Boolean = false, val security: String? = null)

class DepotViewModel(app: Application, private val savedState: SavedStateHandle) : AndroidViewModel(app) {
    private val depot = app as DepotApp
    private val repo = depot.repository
    internal val releaseUpdates = depot.releaseUpdates
    private val savedImport = savedState.get<Bundle>("portfolioImport")
    val data = repo.state
    var tab by mutableStateOf(if (savedImport?.getBoolean("fromPortfolio") == true) Tab.PORTFOLIOS else Tab.OVERVIEW)
        private set
    var route by mutableStateOf(savedImport?.let {
        Route(if (it.getBoolean("broker")) Page.BROKER_IMPORT else Page.LOT_IMPORT, portfolio = it.getString("portfolio"))
    } ?: if (savedState.get<Boolean>("showUpdatePage") == true && releaseUpdates.update.value != null) {
        Route(Page.APP_UPDATE)
    } else Route())
        private set
    private val history = mutableListOf<Route>().apply {
        if (savedImport?.getBoolean("fromPortfolio") == true) {
            add(Route())
            add(Route(Page.PORTFOLIO, id = savedImport.getString("portfolio")))
        }
    }
    var working by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var checkingUpdates by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var portfolioImport by mutableStateOf<PortfolioImport?>(null)
        private set
    var portfolioImportError by mutableStateOf<String?>(null)
        private set
    internal var brokerReport by mutableStateOf<BrokerReport?>(null)
        private set
    internal var brokerReportError by mutableStateOf<String?>(null)
        private set

    internal var drivePhrase by mutableStateOf("")

    private var foreground: Job? = null
    private var priceJob: Job? = null
    private var updateDownload: Job? = null

    fun onForeground() {
        viewModelScope.launch { quietly { releaseUpdates.check() } }
        if (foreground?.isActive == true) return
        foreground = viewModelScope.launch {
            repo.initialize()
            launch { quietly { repo.refresh(false) } }
            launch { quietly { repo.sync() } }
        }
    }

    fun notificationPermissionChanged() {
        releaseUpdates.notificationPermissionAsked()
        viewModelScope.launch { quietly { releaseUpdates.check() } }
    }

    internal fun showReleaseUpdate() {
        if (route.page != Page.APP_UPDATE) go(Page.APP_UPDATE)
    }

    internal fun downloadRelease(release: ReleaseUpdate, cachedOnly: Boolean = false) {
        if (updateDownload?.isActive == true) return
        updateDownload = viewModelScope.launch {
            if (cachedOnly) releaseUpdates.restoreDownload(release)
            else releaseUpdates.download(release)
        }
    }

    internal fun cancelReleaseDownload() { updateDownload?.cancel() }

    fun checkForUpdate() {
        if (checkingUpdates) return
        checkingUpdates = true
        viewModelScope.launch {
            try {
                val update = releaseUpdates.check(force = true)
                message = if (update == null) "Обновлений нет" else "Доступна Depot ${update.version}"
            } catch (_: IOException) {
                message = "Не удалось проверить обновления на GitHub"
            } finally {
                checkingUpdates = false
            }
        }
    }

    fun switch(tab: Tab) {
        drivePhrase = ""
        clearPortfolioImport()
        this.tab = tab
        history.clear()
        route = Route()
        savedState["showUpdatePage"] = false
    }

    fun go(page: Page, id: String? = null, portfolio: String? = null, security: String? = null) {
        history.add(route)
        replace(page, id, portfolio, security = security)
    }

    fun replace(page: Page, id: String? = null, portfolio: String? = null, addLot: Boolean = false, security: String? = null) {
        if (route.page == Page.GOOGLE_DRIVE && page != Page.GOOGLE_DRIVE) drivePhrase = ""
        if (page.isFileImport || route.page.isFileImport) clearPortfolioImport()
        route = Route(page, id, portfolio, addLot, security)
        savedState["showUpdatePage"] = page == Page.APP_UPDATE
        if (page.isFileImport) {
            savedState["portfolioImport"] = Bundle().apply {
                putString("portfolio", portfolio)
                putBoolean("fromPortfolio", history.lastOrNull()?.page == Page.PORTFOLIO)
                putBoolean("broker", page == Page.BROKER_IMPORT)
            }
        }
    }

    fun back() {
        if (route.page == Page.GOOGLE_DRIVE) drivePhrase = ""
        if (route.page.isFileImport) clearPortfolioImport()
        val previous = history.removeLastOrNull() ?: Route()
        route = if (previous.page == Page.HOLDING && data.value.book.tradeReport(previous.portfolio).openLots.none {
                it.lot.id == previous.id || it.instrumentKey == previous.security
            }) history.removeLastOrNull() ?: Route() else previous
        savedState["showUpdatePage"] = route.page == Page.APP_UPDATE
    }

    private fun clearPortfolioImport() {
        savedState.remove<Bundle>("portfolioImport")
        portfolioImport = null
        portfolioImportError = null
        brokerReport = null
        brokerReportError = null
    }

    fun clearMessage() { message = null }

    fun refresh() {
        if (priceJob?.isActive == true) return
        priceJob = viewModelScope.launch {
            refreshing = true
            try {
                message = repo.refresh(true)?.status
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                message = "Обновление недоступно"
            } finally {
                refreshing = false
            }
        }
    }

    suspend fun search(query: String): SearchResult = repo.search(query)

    suspend fun historicalClose(listing: Listing, day: LocalDate): Quote? = repo.historicalClose(listing, day)

    suspend fun stockSplits(portfolioId: String, listing: Listing): List<SplitTerms> = repo.stockSplits(portfolioId, listing)

    fun saveStockSplit(portfolioId: String, listing: Listing, terms: SplitTerms, replacingId: String?) = action(
        if (replacingId == null) "Сплит применён" else "Сплит обновлён", true,
    ) {
        repo.saveStockSplit(portfolioId, listing, terms, replacingId)
    }

    fun deleteStockSplit(id: String) = action("Сплит удалён", true) { repo.removeStockSplit(id) }

    suspend fun portfolioHistory(portfolioId: String, fx: Fx, period: PortfolioPeriod, refresh: Boolean) =
        repo.portfolioHistory(portfolioId, fx, period, refresh)

    suspend fun linkMoex(listing: Listing): Listing? = repo.linkMoex(listing)

    fun portfolio(id: String?, name: String, addLot: Boolean = false, onCreated: ((String) -> Unit)? = null) =
        action(if (id == null) "Портфель создан" else "Портфель сохранён", true) {
            val key = id ?: ru.depot.data.newId()
            repo.savePortfolio(key, name)
            when {
                onCreated != null -> onCreated(key)
                addLot -> replace(Page.LOT_FORM, portfolio = key)
                else -> {
                    switch(Tab.PORTFOLIOS)
                    go(Page.PORTFOLIO, key)
                }
            }
        }

    fun purchases(items: List<Lot>) = action(if (items.size == 1) "Покупка сохранена" else "Покупки сохранены", true) {
        repo.saveLots(items)
        openSavedPortfolio(items)
    }

    fun sale(item: Sale) = action("Продажа сохранена", true) {
        val from = route
        repo.saveSale(item)
        if (route === from) back()
    }

    fun deleteSale(id: String) = action("Продажа удалена", true) {
        val from = route
        repo.removeSale(id)
        if (route === from) back()
    }

    fun deleteCashOperation(id: String) = action("Операция удалена", true) { repo.removeCashOperation(id) }

    internal suspend fun findBrokerListings(instrument: BrokerInstrument): SearchResult {
        val query = instrument.isin.ifBlank { instrument.symbol }
        val first = repo.search(query)
        val exact = first.listings.filter(instrument::matches)
        val alternative = instrument.symbol.takeIf { it.isNotBlank() && !it.equals(query, true) }
        if (exact.isNotEmpty() || alternative == null) return first.copy(listings = exact)
        val retry = repo.search(alternative)
        return retry.copy(listings = retry.listings.filter(instrument::matches))
    }

    fun readBrokerReport(uri: Uri) = action {
        val from = route
        if (from.page != Page.BROKER_IMPORT) return@action
        brokerReport = null
        brokerReportError = null
        try {
            val parsed = repo.readBrokerReport(uri)
            if (route === from) brokerReport = parsed
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            if (route === from) brokerReportError = userError(error, "Не удалось прочитать брокерский отчёт")
        }
    }

    fun saveBrokerReport(portfolio: String, bindings: Map<String, Listing>, excluded: Set<String>) = action("Операции импортированы", true) {
        val from = route
        val report = checkNotNull(brokerReport) { "Выберите файл брокерского отчёта" }
        check(from.page == Page.BROKER_IMPORT)
        repo.saveBrokerReport(portfolio, report, bindings, excluded)
        if (route === from) replace(Page.OPERATIONS, portfolio)
    }

    fun readPortfolioImport(uri: Uri) = action {
        if (route.page != Page.LOT_IMPORT) return@action
        portfolioImport = null
        portfolioImportError = null
        val requestedFrom = route
        try {
            val parsed = repo.readPortfolioImport(uri)
            if (route === requestedFrom) portfolioImport = parsed
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            if (route === requestedFrom) portfolioImportError = userError(error, "Не удалось прочитать файл покупок")
        }
    }

    fun saveImportedPurchases(portfolioId: String) = action("Импорт покупок завершён", true) {
        val file = checkNotNull(portfolioImport) { "Выберите файл покупок" }
        val items = file.lotsFor(portfolioId)
        repo.saveImportedLots(items)
        openSavedPortfolio(items)
    }

    private fun openSavedPortfolio(items: List<Lot>) {
        val portfolio = items.first().portfolioId
        val previous = history.lastOrNull()
        if (previous?.page in setOf(Page.OPERATIONS, Page.HOLDING, Page.QUOTE_ISSUES, Page.PURCHASE_COSTS, Page.DEBT_DETAILS) ||
            previous?.page == Page.TABS && tab == Tab.OVERVIEW && route.id != null) {
            back()
        } else if (previous?.page != Page.PORTFOLIO || previous.id != portfolio) {
            switch(Tab.PORTFOLIOS)
            go(Page.PORTFOLIO, portfolio)
        } else back()
        if (items.any { (it.listing.feed != Feed.MANUAL || it.listing.canLookUpMoex) && it.manualPrice == null }) {
            viewModelScope.launch { quietly { repo.refresh(true) } }
        }
    }

    fun propertyCategory(id: String?, name: String) = action("Категория сохранена", true) {
        val from = route
        repo.savePropertyCategory(id ?: ru.depot.data.newId(), name)
        if (route === from) back()
    }

    fun deletePropertyCategory(id: String) = action("Категория удалена", true) {
        val from = route
        repo.removePropertyCategory(id)
        if (route === from) back()
    }

    fun property(item: Property) = action("Имущество сохранено", true) {
        repo.saveProperty(item)
        switch(Tab.PROPERTY)
    }

    fun account(item: FinancialAccount, shownBalance: Money?, expectedStamp: Stamp?) = action("Счёт сохранён", true) {
        val from = route
        repo.saveAccount(item, shownBalance, expectedStamp)
        if (route === from) {
            if (from.id == null) {
                switch(Tab.ACCOUNTS)
                go(Page.ACCOUNT_DETAILS, item.id)
            } else back()
        }
    }

    fun saveAccountOperation(operation: AccountOperation, expectedStamp: Stamp?) = action("Операция сохранена", true) {
        val from = route
        repo.saveAccountOperation(operation, expectedStamp)
        if (route === from) back()
    }

    fun deleteAccountOperation(accountId: String, operationId: String) = action("Операция удалена", true) {
        val from = route
        repo.removeAccountOperation(accountId, operationId)
        if (route === from) back()
    }

    fun assetGroup(id: String?, name: String) = action("Группа сохранена", true) {
        val from = route
        val key = id ?: ru.depot.data.newId()
        repo.saveAssetGroup(key, name)
        check(data.value.book.activeAssetGroups.any { it.id == key }) { "Эта группа уже удалена" }
        if (route === from) {
            if (id == null) replace(Page.ASSET_GROUP, key) else back()
        }
    }

    fun deleteAssetGroup(id: String) = action("Группа удалена", true) {
        val from = route
        repo.removeAssetGroup(id)
        if (route === from) {
            back()
            if (route.page == Page.ASSET_GROUP && route.id == id) back()
        }
    }

    fun placeAssets(assets: List<AssetRef>, groupId: String?) = action("Группа активов обновлена", true) {
        val from = route
        repo.placeAssets(assets, groupId)
        if (route === from && from.page == Page.ASSET_GROUP_ADD) back()
    }

    fun moveGroupedAsset(groupId: String?, key: String, offset: Int) = action(changedBook = true) {
        repo.moveGroupedAsset(groupId, key, offset)
    }

    fun moveAssetGroup(id: String, offset: Int) = action(changedBook = true) { repo.moveAssetGroup(id, offset) }

    fun deletePortfolio(id: String) = action("Портфель удалён", true) {
        repo.removePortfolio(id)
        switch(Tab.PORTFOLIOS)
    }

    fun deleteLot(id: String) = action("Покупка удалена", true) {
        repo.removeLot(id)
        back()
    }

    fun deleteProperty(id: String) = action("Имущество удалено", true) {
        repo.removeProperty(id)
        switch(Tab.PROPERTY)
    }

    fun deleteAccount(id: String) = action("Счёт удалён", true) {
        repo.removeAccount(id)
        switch(Tab.ACCOUNTS)
    }

    fun currency(fx: Fx) = action {
        repo.currency(fx)
        back()
        viewModelScope.launch { quietly { repo.refresh(false) } }
    }

    fun marketKeys(tiingo: String, twelve: String) = action("Ключи котировок сохранены") {
        repo.marketKeys(tiingo, twelve)
        back()
        if (tiingo.isNotBlank() || twelve.isNotBlank()) viewModelScope.launch { quietly { repo.refresh(true) } }
    }

    fun propertySort(sort: PropertySort) = action { repo.propertySort(sort) }
    fun orderControl(control: OrderControl) = action { repo.orderControl(control) }
    fun moveProperty(id: String, offset: Int) = action(changedBook = true) { repo.moveProperty(id, offset) }
    fun theme(value: ThemeMode) = action { repo.theme(value) }

    fun cloud(config: CloudConfig?) = action(if (config != null) "Настройки WebDAV сохранены" else "Облако отключено") {
        repo.cloud(config)
        back()
        if (config != null) depot.scheduleSync()
    }

    internal fun connectDrive(config: GoogleDriveConfig, token: String) = action("Google Диск подключён") {
        repo.connectDrive(config, token)
        back()
    }

    fun sync() = action("Облако синхронизировано") {
        check(repo.sync()) { "Сначала подключите облако в настройках" }
    }

    fun export(uri: Uri) = action("Резервная копия сохранена") { repo.export(uri) }
    fun import(uri: Uri) = action("Данные из копии объединены", true) { repo.import(uri) }

    private fun action(success: String? = null, changedBook: Boolean = false, block: suspend () -> Unit) {
        if (working) return
        working = true
        viewModelScope.launch {
            try {
                block()
                if (changedBook && data.value.settings.cloud != null) depot.scheduleSync()
                message = success
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                message = userError(error, "Операция не выполнена. Проверьте данные или подключение.")
            } finally {
                working = false
            }
        }
    }

    private fun userError(error: Exception, fallback: String): String = error.message.orEmpty()
        .takeIf { it.any { char -> char in 'А'..'я' } && it.length < 180 } ?: fallback

    private suspend inline fun quietly(action: () -> Unit) {
        try {
            action()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Cached data stays available until the next refresh.
        }
    }
}

private val Page.isFileImport get() = this == Page.LOT_IMPORT || this == Page.BROKER_IMPORT
