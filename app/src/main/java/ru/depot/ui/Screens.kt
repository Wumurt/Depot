package ru.depot.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.depot.R
import ru.depot.core.*
import ru.depot.data.DepotData
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun DepotScreen(model: DepotViewModel, setDarkSystemBars: (Boolean) -> Unit) {
    val data by model.data.collectAsStateWithLifecycle()
    val mode = data.settings.theme.resolve(isSystemInDarkTheme())
    val dark = mode.isDark
    LaunchedEffect(dark) { setDarkSystemBars(dark) }
    DepotTheme(mode) { DepotContent(data, model) }
}

@Composable
private fun DepotContent(data: DepotData, model: DepotViewModel) {
    val route = model.route
    val pageState = rememberSaveableStateHolder()
    val portfolioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::readPortfolioImport)
    }
    val brokerPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::readBrokerReport)
    }
    var batchRow by rememberSaveable(route) { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val message = model.message
    LaunchedEffect(message) {
        if (message != null) {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            model.clearMessage()
        }
    }
    val navigateBack: () -> Unit = {
        when {
            route.page == Page.LOT_BATCH && batchRow != null -> batchRow = null
            route.page != Page.TABS -> model.back()
            else -> model.switch(Tab.OVERVIEW)
        }
    }
    BackHandler(route.page != Page.TABS || model.tab != Tab.OVERVIEW, onBack = navigateBack)

    Box(Modifier.fillMaxSize().background(Paper).safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            if (!data.ready) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Copy("Открываем ${stringResource(R.string.app_name)}…", 18, Muted) }
                return@Column
            }
            if (data.error != null) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Copy(data.error.orEmpty(), 16, Rust)
                }
                return@Column
            }
            val scroll = key(route, model.tab) { rememberScrollState() }
            val reorder = remember(route, model.tab) { OrderDrag() }
            if (data.settings.orderControl == OrderControl.DRAG) ScrollWhileReordering(reorder, scroll)
            if (route.page == Page.TABS) TopBar(data.settings.currency, model)
            else PageBar(titleFor(route), navigateBack)
            if (route.page == Page.ASSET_GROUP || route.page == Page.ASSET_GROUP_ADD) {
                key(route) {
                    AssetGroupScreen(data, route.id, adding = route.page == Page.ASSET_GROUP_ADD,
                        model, Modifier.weight(1f))
                }
            } else key(route, model.tab) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().orderViewport(reorder).verticalScroll(scroll).padding(horizontal = 20.dp)
                        .padding(top = 12.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    when (route.page) {
                        Page.TABS -> when (model.tab) {
                            Tab.OVERVIEW -> pageState.SaveableStateProvider(Tab.OVERVIEW.name) { Overview(data, model) }
                            Tab.PORTFOLIOS -> Portfolios(data, model)
                            Tab.PROPERTY -> PropertyPage(data, model, reorder)
                            Tab.ACCOUNTS -> AccountsPage(data, model)
                        }
                        Page.ADD -> AddPage(data, model)
                        Page.PORTFOLIO -> PortfolioPage(data, model, route.id)
                        Page.HOLDING -> HoldingPage(data, route.portfolio, route.id, route.security, model)
                        Page.OPERATIONS -> OperationsPage(data, route.id, route.security, model)
                        Page.SALE_FORM -> SaleForm(data, route.id, route.portfolio, route.security, model)
                        Page.SPLITS -> SplitManagementPage(data, route.portfolio, route.id, route.security, model)
                        Page.ANALYTICS -> pageState.SaveableStateProvider(route.id?.let { "analytics:$it" } ?: "analytics") {
                            CapitalAnalysisPage(data, route.id, model)
                        }
                        Page.QUOTE_ISSUES -> QuoteIssuesPage(data, route.id, model)
                        Page.MARKET_DATA -> MarketDataPage(data, model, route.id)
                        Page.PURCHASE_COSTS -> QuoteIssuesPage(data, route.id, model, missingCosts = true)
                        Page.DEBT_DETAILS -> {
                            val parts = remember(data.book, data.market) { balanceParts(data.book, data.market) }
                            DebtBreakdown(parts.debts, data, model)
                        }
                        Page.PORTFOLIO_FORM -> PortfolioForm(data.book.activePortfolios.find { it.id == route.id }, route.addLot, model)
                        Page.PROPERTY_FORM -> {
                            val property = data.book.activeProperties.find { it.id == route.id }
                            if (route.id != null && property == null) Copy("Имущество недоступно", 20, bold = true)
                            else PropertyForm(property, data.book, data.settings.currency, model)
                        }
                        Page.ACCOUNT_DETAILS -> AccountDetailsPage(data, route.id, model)
                        Page.ACCOUNT_OPERATION -> AccountOperationPage(data.book, route, model)
                        Page.ACCOUNT_FORM -> {
                            val ledger = route.id?.let(data.book::accountLedger)
                            if (route.id != null && ledger == null) Copy("Счёт недоступен", 20, bold = true)
                            else AccountForm(ledger, data.settings.currency, model)
                        }
                        Page.LOT_FORM -> {
                            val purchase = data.book.activeLots.find { it.id == route.id }
                            if (route.id != null && purchase == null) Copy("Покупка недоступна", 20, bold = true)
                            else LotForm(data, purchase, route.portfolio, model)
                        }
                        Page.LOT_BATCH -> PurchaseBatch(data, route.portfolio, scroll, batchRow, { batchRow = it }, model)
                        Page.LOT_IMPORT -> PortfolioImportPage(data, route.portfolio, model) {
                            portfolioPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                        }
                        Page.BROKER_IMPORT -> BrokerImportPage(data, route.portfolio, model) {
                            // Document providers can label the same CSV differently. Validate the selected bytes.
                            brokerPicker.launch(arrayOf("*/*"))
                        }
                        Page.SETTINGS -> SettingsPage(data, model)
                        Page.APP_UPDATE -> AppUpdatePage(model)
                        Page.PROPERTY_CATEGORIES -> PropertyCategoriesPage(data.book, model)
                        Page.PROPERTY_CATEGORY_FORM -> {
                            val category = data.book.activePropertyCategories.find { it.id == route.id }
                            if (route.id != null && category == null) Copy("Категория недоступна", 20, bold = true)
                            else PropertyCategoryForm(category, model)
                        }
                        Page.CLOUD -> CloudForm(data.settings.cloud as? CloudConfig, model)
                        Page.GOOGLE_DRIVE -> GoogleDriveForm(data.settings.cloud as? GoogleDriveConfig, model)
                        Page.KEY -> KeyForm(data.settings.tiingoKey, data.settings.marketKey, model)
                        Page.CURRENCY -> CurrencyPage(data.settings.currency, model)
                        Page.ASSET_GROUPS -> AssetGroupsList(data.book, data.settings.orderControl, model, reorder)
                        Page.ASSET_GROUP_FORM -> AssetGroupForm(data.book, route.id, model)
                        Page.ASSET_GROUP, Page.ASSET_GROUP_ADD -> Unit
                    }
                }
            }
            if (route.page == Page.TABS) Navigation(model)
        }
    }
}

private fun titleFor(route: Route) = when (route.page) {
    Page.ADD -> "Добавить"
    Page.PORTFOLIO -> "Портфель"
    Page.HOLDING -> "Позиция"
    Page.OPERATIONS -> "История операций"
    Page.SALE_FORM -> if (route.id == null) "Продажа бумаги" else "Редактирование продажи"
    Page.SPLITS -> "Сплиты и консолидации"
    Page.ANALYTICS -> "Аналитика"
    Page.QUOTE_ISSUES -> "Бумаги без текущей цены"
    Page.MARKET_DATA -> "Котировки и курсы"
    Page.PURCHASE_COSTS -> "Покупки без цены"
    Page.DEBT_DETAILS -> "Долги"
    Page.PORTFOLIO_FORM -> if (route.id == null) "Новый портфель" else "Настройки портфеля"
    Page.PROPERTY_FORM -> if (route.id == null) "Новый актив" else "Редактирование актива"
    Page.ACCOUNT_DETAILS -> "Счёт"
    Page.ACCOUNT_OPERATION -> if (route.security == null) "Новая операция" else "Редактирование операции"
    Page.ACCOUNT_FORM -> if (route.id == null) "Новый счёт" else "Редактирование счёта"
    Page.LOT_FORM -> if (route.id == null) "Добавить покупку" else "Редактирование покупки"
    Page.LOT_BATCH -> "Несколько покупок"
    Page.LOT_IMPORT -> "Импорт покупок"
    Page.BROKER_IMPORT -> "Брокерский отчёт"
    Page.SETTINGS -> "Настройки"
    Page.APP_UPDATE -> "Обновление Depot"
    Page.PROPERTY_CATEGORIES -> "Категории имущества"
    Page.PROPERTY_CATEGORY_FORM -> if (route.id == null) "Новая категория" else "Редактирование категории"
    Page.CLOUD -> "Синхронизация WebDAV"
    Page.GOOGLE_DRIVE -> "Google Диск"
    Page.KEY -> "Зарубежные котировки"
    Page.CURRENCY -> "Валюта отображения"
    Page.ASSET_GROUPS -> "Группы активов"
    Page.ASSET_GROUP -> "Активы группы"
    Page.ASSET_GROUP_FORM -> if (route.id == null) "Новая группа" else "Настройки группы"
    Page.ASSET_GROUP_ADD -> "Добавить активы"
    Page.TABS -> "Обзор"
}

@Composable
private fun TopBar(fx: Fx, model: DepotViewModel) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(Deep),
            contentAlignment = Alignment.Center,
        ) { Mark(IconId.LOGO, Lime, 24) }
        Spacer(Modifier.width(8.dp))
        Copy(stringResource(R.string.app_name), 22, bold = true, modifier = Modifier.weight(1f))
        Row(
            Modifier.height(48.dp).clip(RoundedCornerShape(16.dp)).background(Surface)
                .border(1.dp, Line, RoundedCornerShape(16.dp))
                .clickable(role = Role.Button) { model.go(Page.CURRENCY) }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Copy(fx.name, 13, bold = true)
            Mark(IconId.DOWN, Muted, 16)
        }
        Spacer(Modifier.width(8.dp))
        IconPress(IconId.SETTINGS, "Настройки") { model.go(Page.SETTINGS) }
    }
}

@Composable
private fun PageBar(title: String, back: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    IconPress(IconId.BACK, "Назад", onClick = back)
        Spacer(Modifier.width(12.dp))
        Copy(title, 20, bold = true)
    }
}

@Composable
private fun Navigation(model: DepotViewModel) {
    Column(Modifier.fillMaxWidth().background(Surface)) {
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(Line))
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 16.dp, top = 5.dp, bottom = 5.dp).selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (tab in Tab.entries) {
                val active = model.tab == tab
                Column(
                    Modifier.weight(1f).heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp))
                        .selectable(active, role = Role.Tab) { model.switch(tab) }.padding(vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        Modifier.size(width = 44.dp, height = 26.dp).clip(RoundedCornerShape(12.dp))
                            .background(if (active) Tint else Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) { Mark(tab.icon, if (active) Moss else Muted, 19) }
                    Copy(tab.title, 11, if (active) Ink else Muted, bold = active, maxLines = 1)
                }
            }
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).background(Deep)
                    .semantics { contentDescription = "Добавить актив" }
                    .clickable(role = Role.Button) { model.go(Page.ADD) },
                contentAlignment = Alignment.Center,
            ) { Mark(IconId.PLUS, Lime, 24) }
        }
    }
}

@Composable
private fun Overview(data: DepotData, model: DepotViewModel) {
    val fx = data.settings.currency
    val result = remember(data.book, data.market, fx) { analyze(data.book, data.market, fx) }
    var expandedDebt by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var sort by rememberSaveable { mutableStateOf(AssetSort.VALUE_DESC) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Copy(LocalDate.now().format(DateTimeFormatter.ofPattern("d MMMM · EEEE", Russian)).uppercase(Russian), 11, Moss, bold = true)
            Copy("Мой капитал", 34, bold = true)
        }
        if (model.refreshing) Tag("Обновляем")
        else IconPress(IconId.REFRESH, "Обновить котировки и курсы", onClick = model::refresh)
    }
    AvailableRelease(model, offerNotifications = true)
    Hero(result, fx)
    ValuePair(result, fx, expandedDebt) { debt -> expandedDebt = if (expandedDebt == debt) null else debt }
    MarketDataLink(data, model)
    when (expandedDebt) {
        true -> {
            val debts = remember(data.book, data.market) { balanceParts(data.book, data.market).debts }
            DebtBreakdown(debts, data, model)
        }
        false -> AssetBreakdown(data, sort, { sort = it }, model)
        null -> Unit
    }
    Press("Аналитика", Modifier.fillMaxWidth(), IconId.CHART, secondary = true) { model.go(Page.ANALYTICS) }
    if (result.assetItems > 0) OverviewAllocation(data, result, SummaryScope.ALL, previewSize = 0)
    Press("Группы активов", Modifier.fillMaxWidth(), IconId.GROUP, secondary = true) {
        model.go(Page.ASSET_GROUPS)
    }
    Coverage(result, data) { model.go(Page.QUOTE_ISSUES) }
    if (result.items == 0) {
        Empty("Добавьте первую запись", "Здесь появятся портфели, имущество и счета.", IconId.PLUS, "Добавить актив") {
            model.go(Page.ADD)
        }
    } else {
        val portfolioCount = data.book.activePortfolios.size
        if (portfolioCount > 0) {
            val investments = data.book.activePortfolios.map { analyze(data.book, data.market, fx, it.id) }
            val total = investments.fold(BigDecimal.ZERO) { acc, row -> acc + row.gross }
            AssetRow("Фондовые портфели", "$portfolioCount ${plural(portfolioCount, "портфель", "портфеля", "портфелей")}",
                valuation(total, fx, investments.sumOf { it.missingValues }, investments.sumOf { it.items }), null, IconId.WALLET) { model.switch(Tab.PORTFOLIOS) }
        }
        val propertyCount = data.book.activeProperties.size
        if (propertyCount > 0) {
            val property = analyze(data.book, data.market, fx, scope = SummaryScope.PROPERTY)
            AssetRow("Имущество", "$propertyCount ${plural(propertyCount, "актив", "актива", "активов")}",
                valuation(property.gross, fx, property.missingValues, property.items), null, IconId.HOME) { model.switch(Tab.PROPERTY) }
        }
        val accounts = data.book.activeAccounts.size
        if (accounts > 0) {
            val summary = analyze(data.book, data.market, fx, scope = SummaryScope.ACCOUNTS)
            AssetRow("Счета", "$accounts ${plural(accounts, "счёт", "счёта", "счетов")}",
                valuation(summary.net, fx, summary.missingValues + summary.missingDebts, summary.items, net = true),
                null, IconId.BANK) { model.switch(Tab.ACCOUNTS) }
        }
    }
}

@Composable
private fun Hero(result: Summary, fx: Fx) {
    val shape = RoundedCornerShape(28.dp)
    val colors = capitalCardColors
    Box(Modifier.fillMaxWidth().heightIn(min = 176.dp).clip(shape)
        .background(Brush.linearGradient(listOf(colors.start, colors.end)))) {
        Canvas(Modifier.matchParentSize()) {
            val center = Offset(size.width * .94f, size.height * .54f)
            for (i in 0..7) {
                val radius = size.height * (.205f + i * .13f)
                drawArc(colors.arcs.copy(alpha = if (i % 3 == 2) .16f else .105f), 0f, 360f, false,
                    topLeft = center - Offset(radius, radius), size = Size(radius * 2, radius * 2), style = Stroke(1.dp.toPx()))
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(7.dp).clip(RoundedCornerShape(9.dp)).background(Lime))
                Copy("ЧИСТЫЙ КАПИТАЛ", 11, Lime, bold = true)
            }
            FittedAmount(
                valuation(result.net, fx, result.missingValues + result.missingDebts, result.items, net = true),
                preferredSize = 36, color = Color.White, minimumSize = 18,
            )
            Copy("Стоимость активов за вычетом долгов", 13, colors.caption)
            if (result.items > 0) {
                Copy("${result.items} ${plural(result.items, "запись", "записи", "записей")}", 12, Lime, bold = true)
            }
        }
    }
}

@Composable
private fun ValuePair(result: Summary, fx: Fx, expandedDebt: Boolean? = null, toggle: ((Boolean) -> Unit)? = null) {
    val assets = valuation(result.gross, fx, result.missingValues, result.assetItems)
    val debts = valuation(result.debt, fx, result.missingDebts, 0, net = true)
    val spacing = 10.dp
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val tileWidth = with(density) { (constraints.maxWidth - spacing.roundToPx()) / 2 - 2 * PanelPadding.roundToPx() }
        val sharedSize = remember(measurer, assets, debts, tileWidth) {
            fittingAmountSize(20, 12, tileWidth) { size ->
                maxOf(measurer.amountWidth(assets, size), measurer.amountWidth(debts, size))
            }
        }
        val cards: @Composable (Modifier, Int?) -> Unit = { modifier, size ->
            Metric("Активы", assets, IconId.BOX, modifier, numberSize = size, expanded = expandedDebt == false,
                onTap = toggle?.let { { it(false) } })
            Metric("Долги", debts, IconId.DOCUMENT, modifier, numberSize = size, warm = true, expanded = expandedDebt == true,
                onTap = toggle?.let { { it(true) } })
        }
        if (sharedSize == null) {
            Column(verticalArrangement = Arrangement.spacedBy(spacing)) { cards(Modifier.fillMaxWidth(), null) }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                cards(Modifier.weight(1f), sharedSize)
            }
        }
    }
}

@Composable
private fun Metric(title: String, value: String, icon: IconId, modifier: Modifier, numberSize: Int?, warm: Boolean = false,
                   expanded: Boolean = false, onTap: (() -> Unit)? = null) {
    Panel(modifier, color = if (warm) WarmSurface else Surface, onClick = onTap) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Mark(icon, if (warm) WarmAccent else Moss, 17)
            Copy(title, 12, Muted, bold = true, modifier = Modifier.weight(1f))
            if (onTap != null) Mark(if (expanded) IconId.UP else IconId.DOWN, Muted, 16)
        }
        if (numberSize == null) FittedAmount(value, preferredSize = 20)
        else Copy(value, numberSize, bold = true, mono = true, maxLines = 1)
    }
}

@Composable
internal fun Coverage(result: Summary, data: DepotData, onIssues: (() -> Unit)? = null) {
    val warnings = buildList {
        val missing = result.missingValues + result.missingDebts - result.unpricedLots
        if (missing > 0) add("Итоги неполные. Не удалось пересчитать суммы: $missing.")
        if (result.unpricedLots > 0) add("Без оценки · ${result.unpricedLots}")
        if (result.purchaseEstimates > 0) add("Оценка по цене покупки · ${result.purchaseEstimates}")
        val old = data.market.rates.day
        if (old != null && old.isBefore(LocalDate.now().minusDays(4))) add("Курсы ЦБ за ${old.label()}.")
    }
    if (warnings.isNotEmpty()) {
        val click = onIssues.takeIf { result.unpricedLots + result.purchaseEstimates > 0 }
        Panel(Modifier.fillMaxWidth(), color = Sand, onClick = click) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Mark(IconId.ALERT, Rust, 17)
                Copy(warnings.joinToString("\n"), 12, Rust, modifier = Modifier.weight(1f))
                if (click != null) Mark(IconId.RIGHT, Rust, 16)
            }
            if (click != null) Copy("Показать бумаги", 13, Rust, bold = true)
        }
    }
}

@Composable
private fun Portfolios(data: DepotData, model: DepotViewModel) {
    val fx = data.settings.currency
    val portfolios = data.book.activePortfolios
    Column {
        Copy("Инвестиции", 11, Moss, bold = true)
        Copy("Портфели", 34, bold = true)
    }
    if (portfolios.isEmpty()) {
        Empty("Первый портфель", "Создайте портфель и добавьте в него покупки по тикеру или ISIN.",
            IconId.WALLET, "Создать портфель") { model.go(Page.PORTFOLIO_FORM) }
    } else {
        Press("Новый портфель", Modifier.fillMaxWidth(), IconId.PLUS, secondary = true) { model.go(Page.PORTFOLIO_FORM) }
        for (portfolio in portfolios) {
            val stats = remember(data.book, data.market, fx, portfolio.id) { analyze(data.book, data.market, fx, portfolio.id) }
            val report = remember(data.book, portfolio.id) { data.book.tradeReport(portfolio.id) }
            val holdings = remember(report) { report.openLots.map { it.instrumentKey }.distinct().size }
            val performance = remember(report, data.market, fx) { portfolioReturn(report, data.market, fx) }
            val sub = "$holdings ${plural(holdings, "бумага", "бумаги", "бумаг")}"
            AssetRow(portfolio.name, sub, valuation(stats.gross, fx, stats.missingValues, stats.assetItems),
                performance.percent?.let {
                    val total = signedPercent(it)
                    if (performance.covered < performance.total) "$total · ${performance.covered}/${performance.total}" else total
                }, IconId.WALLET, detailColor = performance.gain?.let { changeColor(it) }) { model.go(Page.PORTFOLIO, portfolio.id) }
        }
    }
}

@Composable
private fun PropertyPage(data: DepotData, model: DepotViewModel, drag: OrderDrag) {
    val fx = data.settings.currency
    val sort = data.settings.propertySort
    val control = data.settings.orderControl
    val assets = remember(data.book, data.market.rates, sort, fx) { data.book.sortedProperties(sort, data.market.rates, fx) }
    val result = remember(data.book, data.market, fx) { analyze(data.book, data.market, fx, scope = SummaryScope.PROPERTY) }
    Column {
        Copy("Личные активы", 11, Moss, bold = true)
        Copy("Имущество", 34, bold = true)
    }
    Hero(result, fx)
    ValuePair(result, fx)
    Coverage(result, data)
    if (assets.isEmpty()) {
        Empty("Ваше имущество", "Добавьте квартиру, машину, деньги или другой актив с текущей оценкой.",
            IconId.HOME, "Добавить имущество") { model.go(Page.PROPERTY_FORM) }
    } else {
        OverviewAllocation(data, result, SummaryScope.PROPERTY)
        Press("Добавить имущество", Modifier.fillMaxWidth(), IconId.PLUS, secondary = true) { model.go(Page.PROPERTY_FORM) }
        Choice("Сортировка имущества", sort, PropertySort.entries, PropertySort::title, model::propertySort)
        for ((index, asset) in assets.withIndex()) key(asset.id) {
            val order = if (sort == PropertySort.MANUAL) Modifier.orderRow(drag, index, control) else Modifier
            Column(order, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val converted = data.market.rates.convert(asset.value, fx)
                val price = converted?.let { amount(it, fx) } ?: amount(asset.value.amount, asset.value.currency)
                AssetRow(asset.name, data.book.propertyCategoryTitle(asset), price,
                    asset.debt?.let { "Долг ${amount(it.amount, it.currency)}" },
                    asset.category.icon(), asset.category.tone()) { model.go(Page.PROPERTY_FORM, asset.id) }
                if (sort == PropertySort.MANUAL) {
                    OrderControls(asset.name, index, assets.lastIndex, model.working, control, drag) {
                        model.moveProperty(asset.id, it)
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountsPage(data: DepotData, model: DepotViewModel) {
    val fx = data.settings.currency
    val accounts = data.book.activeAccounts.sortedBy { it.name.lowercase(Russian) }
    val result = remember(data.book, data.market, fx) { analyze(data.book, data.market, fx, scope = SummaryScope.ACCOUNTS) }
    Copy("Счета", 34, bold = true)
    if (accounts.isEmpty()) {
        Empty("Добавьте первый счёт", "Ведите накопительные счета, вклады, займы и кредиты с историей операций.",
            IconId.BANK, "Добавить счёт") { model.go(Page.ACCOUNT_FORM) }
        return
    }

    Hero(result, fx)
    ValuePair(result, fx)
    Coverage(result, data)
    Press("Добавить счёт", Modifier.fillMaxWidth(), IconId.PLUS, secondary = true) { model.go(Page.ACCOUNT_FORM) }
    val (debts, assets) = accounts.partition { it.type.isDebt }
    AccountRows("Накопления и выданные займы", assets, data, model)
    AccountRows("Кредиты и полученные займы", debts, data, model)
}

@Composable
private fun AccountRows(title: String, accounts: List<FinancialAccount>, data: DepotData, model: DepotViewModel) {
    if (accounts.isEmpty()) return
    val fx = data.settings.currency
    Copy(title, 20, bold = true)
    for (account in accounts) {
        val balance = account.balance
        val converted = data.market.rates.convert(balance, fx)
        val shown = converted?.let { amount(it, fx) } ?: amount(balance.amount, balance.currency)
        val details = buildList {
            add(account.type.title)
            account.annualRate?.let { add("${decimal(it, 8)}% годовых") }
            account.opened?.let { add("с ${it.label()}") }
            account.maturity?.let { add("до ${it.label()}") }
        }.joinToString(" · ")
        val forecast = account.depositForecast(LocalDate.now())
        val subtitle = buildString {
            append(details)
            forecast?.let {
                append("\nЗа ближайший месяц · ").append(amount(it.monthlyInterest, balance.currency))
            }
            val contract = account.contractInterest()
            if (contract != null) {
                append(if (account.termInterestOverride == null) "\nЗа весь срок · " else "\nПо договору · ")
                    .append(amount(contract, balance.currency))
            } else forecast?.termInterest?.let { append("\nДо окончания · ").append(amount(it, balance.currency)) }
        }
        val original = amount(balance.amount, balance.currency).takeIf { converted != null && fx != balance.currency }
        val tint = if (account.type.isDebt) Rust else account.type.assetCategory?.tone() ?: Moss
        val icon = account.type.assetCategory?.icon() ?: IconId.DOCUMENT
        val shownBalance = if (account.type.isDebt && balance.amount.signum() > 0) "−$shown" else shown
        AssetRow(account.name, subtitle, shownBalance, original, icon, tint) { model.go(Page.ACCOUNT_DETAILS, account.id) }
    }
}

@Composable
private fun AddPage(data: DepotData, model: DepotViewModel) {
    Copy("Что добавим?", 30, bold = true)
    AssetRow("Покупка в портфель", "Акции, облигации, фонды, криптовалюта", "", null, IconId.CHART) {
        val portfolio = data.book.activePortfolios.singleOrNull()
        if (data.book.activePortfolios.isEmpty()) model.replace(Page.PORTFOLIO_FORM, addLot = true)
        else model.replace(Page.LOT_FORM, portfolio = portfolio?.id)
    }
    AssetRow("Несколько бумаг", "Один портфель и одна дата покупки", "", null, IconId.DOCUMENT) {
        model.replace(Page.LOT_BATCH, portfolio = data.book.activePortfolios.singleOrNull()?.id)
    }
    AssetRow("Импорт из файла", "Загрузите список бумаг Depot", "", null, IconId.DOWNLOAD) {
        model.replace(Page.LOT_IMPORT, portfolio = data.book.activePortfolios.singleOrNull()?.id)
    }
    AssetRow("Импорт брокерского отчёта", "Сделки и выплаты из CSV или XLSX", "", null, IconId.DOCUMENT) {
        model.replace(Page.BROKER_IMPORT, portfolio = data.book.activePortfolios.singleOrNull()?.id)
    }
    AssetRow("Имущество", "Недвижимость, транспорт, деньги", "", null, IconId.HOME) {
        model.replace(Page.PROPERTY_FORM)
    }
    AssetRow("Счёт", "Накопительный счёт, вклад, заём или кредит", "", null, IconId.BANK) {
        model.replace(Page.ACCOUNT_FORM)
    }
    AssetRow("Портфель", "Сгруппируйте покупки бумаг", "", null, IconId.WALLET) {
        model.replace(Page.PORTFOLIO_FORM)
    }
}

@Composable
private fun SettingsPage(data: DepotData, model: DepotViewModel) {
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(model::export)
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::import)
    }
    val config = data.settings.cloud
    val synced = data.settings.syncedAt
    Panel(Modifier.fillMaxWidth()) {
        Choice("Тема", data.settings.theme, ThemeMode.entries, ThemeMode::title, model::theme)
        Choice("Изменение порядка", data.settings.orderControl, OrderControl.entries, OrderControl::title, model::orderControl)
    }
    AssetRow("Категории имущества", "Создание и редактирование категорий", "", null, IconId.GROUP) {
        model.go(Page.PROPERTY_CATEGORIES)
    }
    Copy("Данные и валюта", 26, bold = true)
    AssetRow("Валюта отображения", "Курсы Банка России", data.settings.currency.name, null, IconId.REFRESH) {
        model.go(Page.CURRENCY)
    }
    val providers = listOfNotNull(
        "Tiingo".takeIf { data.settings.tiingoKey.isNotBlank() },
        "Twelve Data".takeIf { data.settings.marketKey.isNotBlank() },
    )
    AssetRow("Зарубежные котировки", providers.joinToString(" · ").ifBlank { "Подключить Tiingo или Twelve Data" },
        "", null, IconId.KEY) { model.go(Page.KEY) }
    val cloudStatus = if (synced == 0L) "Ожидается первая синхронизация"
        else "Обновлено ${Instant.ofEpochMilli(synced).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, HH:mm", Russian))}"
    AssetRow("Google Диск", if (config is GoogleDriveConfig) cloudStatus else "Подключите аккаунт Google",
        "", null, IconId.CLOUD) { model.go(Page.GOOGLE_DRIVE) }
    AssetRow("Синхронизация WebDAV", if (config is CloudConfig) cloudStatus else "Подключите своё облако",
        "", null, IconId.CLOUD) { model.go(Page.CLOUD) }
    if (config != null) Press("Синхронизировать сейчас", Modifier.fillMaxWidth(), IconId.REFRESH,
        secondary = true, enabled = !model.working, onClick = model::sync)
    Copy("Резервная копия", 20, bold = true)
    Copy("Файл JSON содержит активы и долги открытым текстом. Импорт объединяет записи по их идентификаторам.", 13, Muted)
    Press("Экспортировать", Modifier.fillMaxWidth(), IconId.DOWNLOAD, secondary = true, enabled = !model.working) {
        export.launch("depot-${LocalDate.now()}.json")
    }
    Press("Восстановить из файла", Modifier.fillMaxWidth(), IconId.UPLOAD, secondary = true, enabled = !model.working) {
        import.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
    }
    data.market.rates.day?.let { Copy("Дата курсов ЦБ · ${it.label()}", 12, Muted) }
    ReleaseUpdateSettings(model)
}

@Composable
private fun CurrencyPage(active: Fx, model: DepotViewModel) {
    for (fx in Fx.entries) {
        AssetRow(fx.name, runCatching { java.util.Currency.getInstance(fx.name).getDisplayName(Russian) }.getOrDefault(fx.name),
            fx.sign, null, if (fx == active) IconId.CHECK else IconId.WALLET) { model.currency(fx) }
    }
}

@Composable
internal fun AssetRow(
    title: String,
    subtitle: String,
    price: String,
    detail: String?,
    icon: IconId,
    tint: Color = Moss,
    detailColor: Color? = null,
    extraDetail: String? = null,
    extraDetailColor: Color = Muted,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(Surface).border(1.dp, Line, shape)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Tile(icon, tint, tint.copy(alpha = .12f))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Copy(title, 15, bold = true)
            if (subtitle.isNotBlank()) Copy(subtitle, 12, Muted)
        }
        if (price.isNotBlank() || detail != null || extraDetail != null) {
            Column(horizontalAlignment = Alignment.End) {
                if (price.isNotBlank()) Copy(price, 13, bold = true, mono = true)
                if (detail != null) Copy(detail, 11, detailColor ?: if (detail.startsWith("-")) Rust else Muted)
                if (extraDetail != null) Copy(extraDetail, 11, extraDetailColor)
            }
        }
        Mark(IconId.RIGHT, Muted, 15)
    }
}

@Composable
internal fun KeyValue(label: String, value: String, tint: Color = Ink) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Copy(label, 13, Muted, modifier = Modifier.weight(1f))
        Copy(value, 13, tint, bold = true)
    }
}

@Composable
private fun Empty(title: String, details: String, icon: IconId, action: String, onClick: () -> Unit) {
    Panel(Modifier.fillMaxWidth()) {
        Tile(icon)
        Copy(title, 20, bold = true)
        Copy(details, 14, Muted)
        Spacer(Modifier.height(2.dp))
        Press(action, Modifier.fillMaxWidth(), icon = IconId.PLUS, onClick = onClick)
    }
}

internal fun feedName(feed: Feed): String = when (feed) {
    Feed.MOEX -> "Мосбиржа"
    Feed.TWELVE -> "Twelve Data"
    Feed.TIINGO -> "Tiingo"
    Feed.MANUAL -> "Ручная бумага"
}

internal fun valuation(value: BigDecimal, fx: Fx, missing: Int, count: Int, net: Boolean = false): String =
    if (missing == 0) amount(value, fx)
    else if (net || missing >= count) "—"
    else "≈ ${amount(value, fx)}"

internal fun plural(n: Int, one: String, few: String, many: String): String = when {
    n % 100 in 11..14 -> many
    n % 10 == 1 -> one
    n % 10 in 2..4 -> few
    else -> many
}
